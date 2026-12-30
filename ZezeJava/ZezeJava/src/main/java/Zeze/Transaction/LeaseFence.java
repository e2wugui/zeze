package Zeze.Transaction;

import java.io.Serial;
import java.util.ArrayDeque;
import java.util.IdentityHashMap;
import Zeze.Serialize.ByteBuffer;

/**
 * 范式 D 框架级存储栅栏（_ZezeLeaseFence_）公共模型与动态独占槽位池（SlotTokenPool）。
 * <p>
 * 每个活跃租约（permission_epoch）按需分配独占的 {@link SlotToken}（上限 {@link #DEFAULT_SLOT_COUNT}），
 * 同一时刻一个 slot_id 至多被单个在途 {@code Checkpoint.flushInternal} 独占：
 * <ul>
 *     <li>同 GS 并发刷盘各持独立槽位，零锁竞争、零串行化；</li>
 *     <li>单库提交遇瞬时超时/未决时，可在持有 RRS 锁与独占槽位的前提下用 {@code seq + 1} 原地重试，
 *     由数据库在槽位行上的排他冲突严格串行旧未决与重试事务；</li>
 *     <li>故障交接时控制面/GlobalCoordinator 直接向各库写入全槽位 {@code STATE_REVOKED} 墓碑，100% 确定性阻断滞留旧写。</li>
 * </ul>
 */
public final class LeaseFence {
	public static final String TABLE_NAME = "_ZezeLeaseFence_";
	public static final int STATE_FLOOR = 0;
	public static final int STATE_ACTIVE = 1;
	public static final int STATE_REVOKED = 2;
	public static final long FLOOR_SENTINEL_EPOCH = 0L;
	public static final int FLOOR_SENTINEL_SLOT_ID = -1;
	public static final int DEFAULT_SLOT_COUNT = 64;

	private LeaseFence() {
	}

	/** 存储侧明确拒绝当前栅栏校验（已被吊销或被更新的 seq 覆盖）。 */
	public static final class FenceRejectedException extends RuntimeException {
		@Serial
		private static final long serialVersionUID = 1L;

		public final long permissionEpoch;
		public final int slotId;
		public final long seq;

		public FenceRejectedException(long permissionEpoch, int slotId, long seq, String message) {
			super(message);
			this.permissionEpoch = permissionEpoch;
			this.slotId = slotId;
			this.seq = seq;
		}
	}

	/**
	 * 独占刷盘槽位句柄：仅由当前借用线程访问，归还后才可由下一个刷盘线程复用。
	 */
	public static final class SlotToken {
		public final int slotId;
		private long seq;
		private final IdentityHashMap<Database, Boolean> activatedDbs = new IdentityHashMap<>();

		SlotToken(int slotId) {
			this.slotId = slotId;
		}

		/** 递增并返回本次尝试使用的严格单调 seq（从 1 开始）。 */
		public long nextSeq() {
			return ++seq;
		}

		public long currentSeq() {
			return seq;
		}

		public boolean isActivated(Database db) {
			return activatedDbs.containsKey(db);
		}

		public void markActivated(Database db) {
			activatedDbs.put(db, Boolean.TRUE);
		}
	}

	/**
	 * 动态独占槽位池：按需懒创建至 {@code maxSlots}，保证同一时刻每个 {@code slotId} 至多被一个刷盘事务持有。
	 */
	public static final class SlotTokenPool {
		private final int maxSlots;
		private final ArrayDeque<SlotToken> idle = new ArrayDeque<>();
		private int allocated;

		public SlotTokenPool(int maxSlots) {
			if (maxSlots < 1)
				throw new IllegalArgumentException("maxSlots < 1: " + maxSlots);
			this.maxSlots = maxSlots;
		}

		public int getMaxSlots() {
			return maxSlots;
		}

		public SlotToken acquire() {
			boolean interrupted = false;
			try {
				synchronized (this) {
					while (true) {
						var token = idle.pollFirst();
						if (token != null)
							return token;
						if (allocated < maxSlots)
							return new SlotToken(allocated++);
						try {
							wait();
						} catch (InterruptedException e) {
							interrupted = true;
						}
					}
				}
			} finally {
				if (interrupted)
					Thread.currentThread().interrupt();
			}
		}

		public void release(SlotToken token) {
			synchronized (this) {
				idle.addFirst(token);
				notify();
			}
		}
	}

	/** 供 KV 后端（TiKV/Memory/Dbh2）编码栅栏键：deploymentId + epoch + slotId。 */
	public static ByteBuffer encodeKvFenceKey(String deploymentId, long permissionEpoch, int slotId) {
		var bb = ByteBuffer.Allocate(deploymentId.length() + 16);
		bb.WriteString(deploymentId);
		bb.WriteLong8(permissionEpoch);
		bb.WriteInt4(slotId);
		return bb;
	}

	/** 供 KV 后端编码每部署单调 GC 水位底线哨兵键（epoch=0, slotId=-1），防止墓碑 GC 后复活旧代次。 */
	public static ByteBuffer encodeKvFloorKey(String deploymentId) {
		return encodeKvFenceKey(deploymentId, FLOOR_SENTINEL_EPOCH, FLOOR_SENTINEL_SLOT_ID);
	}

	/** 供 KV 后端编码栅栏值：[state:1B][seq:8B]。 */
	public static ByteBuffer encodeKvFenceValue(int state, long seq) {
		var bb = ByteBuffer.Allocate(9);
		bb.WriteByte(state);
		bb.WriteLong8(seq);
		return bb;
	}

	public static int decodeKvFenceState(ByteBuffer bb) {
		return bb.Bytes[bb.ReadIndex] & 0xff;
	}

	public static long decodeKvFenceSeq(ByteBuffer bb) {
		return ByteBuffer.ToLong(bb.Bytes, bb.ReadIndex + 1);
	}
}
