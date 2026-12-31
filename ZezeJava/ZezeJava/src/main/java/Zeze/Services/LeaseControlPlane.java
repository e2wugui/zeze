package Zeze.Services;

import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import Zeze.Serialize.Serializable;

/**
 * 范式 D 控制面抽象（C3）：持久化部署级运行模式（{@link ControlMode}，首次选主锁定不可混部）、
 * 单调 {@code nextEpoch}、各分片 {@code globalTerm}、部署级单调槽位上限 {@code maxFenceSlotCount}、
 * 活跃租约表 {@code activeLeases}、已吊销代次集合 {@code revokedEpochs} 及分片拓扑；
 * 并负责 D-Direct 路径向所有受管业务库原子写入 {@code _ZezeLeaseFence_ = REVOKED} 墓碑。
 * <p>
 * 全量强契约：所有变更接口均强制校验分片任期围栏，不提供任何无任期校验或兼容降级重载。
 */
public interface LeaseControlPlane {
	/** 部署级控制面模式：首次选主即锁定，严禁同 deploymentId 混部或跨模式热切换。 */
	enum ControlMode {
		UNSET,
		NON_RAFT,
		RAFT
	}

	/** 分片任期已被新主抢占（双主脑裂防护）。 */
	final class TermPreemptedException extends IllegalStateException {
		public TermPreemptedException(String message) {
			super(message);
		}
	}

	/** 控制面记录的一条活跃租约。 */
	record ActiveLeaseRecord(
			long permissionEpoch,
			int serverId,
			long instanceId,
			int shardIndex,
			long globalTerm) implements Serializable {
		private static final int TAG_PERMISSION_EPOCH = 1;
		private static final int TAG_SERVER_ID = 2;
		private static final int TAG_INSTANCE_ID = 3;
		private static final int TAG_SHARD_INDEX = 4;
		private static final int TAG_GLOBAL_TERM = 5;

		@Override
		public void encode(ByteBuffer bb) {
			int lastId = 0;
			if (permissionEpoch != 0L) {
				lastId = bb.WriteTag(lastId, TAG_PERMISSION_EPOCH, ByteBuffer.INTEGER);
				bb.WriteLong(permissionEpoch);
			}
			if (serverId != 0) {
				lastId = bb.WriteTag(lastId, TAG_SERVER_ID, ByteBuffer.INTEGER);
				bb.WriteInt(serverId);
			}
			if (instanceId != 0L) {
				lastId = bb.WriteTag(lastId, TAG_INSTANCE_ID, ByteBuffer.INTEGER);
				bb.WriteLong(instanceId);
			}
			if (shardIndex != 0) {
				lastId = bb.WriteTag(lastId, TAG_SHARD_INDEX, ByteBuffer.INTEGER);
				bb.WriteInt(shardIndex);
			}
			if (globalTerm != 0L) {
				bb.WriteTag(lastId, TAG_GLOBAL_TERM, ByteBuffer.INTEGER);
				bb.WriteLong(globalTerm);
			}
			bb.WriteByte(0);
		}

		public static ActiveLeaseRecord decodeRecord(IByteBuffer bb) {
			long epoch = 0L;
			int sid = 0;
			long inst = 0L;
			int shard = 0;
			long term = 0L;
			int t = bb.ReadByte();
			int id = bb.ReadTagSize(t);
			while (t != 0) {
				switch (id) {
				case TAG_PERMISSION_EPOCH -> epoch = bb.ReadLong(t);
				case TAG_SERVER_ID -> sid = bb.ReadInt(t);
				case TAG_INSTANCE_ID -> inst = bb.ReadLong(t);
				case TAG_SHARD_INDEX -> shard = bb.ReadInt(t);
				case TAG_GLOBAL_TERM -> term = bb.ReadLong(t);
				default -> bb.SkipUnknownField(t);
				}
				id += bb.ReadTagSize(t = bb.ReadByte());
			}
			return new ActiveLeaseRecord(epoch, sid, inst, shard, term);
		}

		@Override
		public void decode(IByteBuffer bb) {
			throw new UnsupportedOperationException("use decodeRecord");
		}
	}

	/** 非 Raft GlobalCoordinator 启动或热备切主选举成功后从控制面取得的权威状态快照。 */
	record LeaderSnapshot(
			long globalTerm,
			String topologyHash,
			int shardCount,
			List<ActiveLeaseRecord> shardActiveLeases,
			Set<Long> revokedEpochs,
			long revokedWatermark,
			boolean shardQuarantined) {
	}

	/** Raft GlobalCoordinator 选主就绪后按单调 Raft 任期向控制面抢占任期得到的快照。 */
	record RaftLeaderSnapshot(
			long globalTerm,
			List<ActiveLeaseRecord> shardActiveLeases,
			long revokedWatermark) {
	}

	/** 首次启动原子绑定部署的租约参数。后续节点必须在选主或启动 Raft 之前验证一致。 */
	default void bindLeaseTimeouts(String deploymentId, int leaseDurationMs, int reclaimTimeoutMs) {
		bindDeployment(deploymentId, leaseDurationMs, reclaimTimeoutMs, 0);
	}

	/** 同时绑定租期和普通版单键预算，返回部署的授权上限。无 Reclaim 协议的调用传 0。 */
	int bindDeployment(String deploymentId, int leaseDurationMs, int reclaimTimeoutMs, int keyBytes);

	/**
	 * 非 Raft 分片 GlobalCoordinator 启动/切主时推进 {@code globalTerm} 并单调记录 {@code maxSlots}；
	 * 若检测到分片拓扑变更（扩缩容），自动吊销全部旧租约并在新拓扑全分片置位读租约隔离标记。
	 */
	LeaderSnapshot electLeaderAndBumpTerm(String deploymentId, int shardIndex,
										  String topologyHash, int shardCount, int maxSlots);

	/**
	 * Raft GlobalCoordinator 选主就绪时按单调 {@code raftTerm (> 0)} 推进本分片控制面任期，并绑定校验部署级 {@code shardCount}：
	 * 低任期抛 {@link TermPreemptedException}，同任期幂等返回当前 {@code globalTerm}，分片总数不一致或越界直接拒绝。
	 */
	RaftLeaderSnapshot electRaftLeader(String deploymentId, int shardIndex, int shardCount, long raftTerm, int maxSlots);

	/** 查询控制面中本分片当前登记的活跃租约列表（供周期性孤儿代次对账清理）。 */
	List<ActiveLeaseRecord> listShardActiveLeases(String deploymentId, int shardIndex);

	/**
	 * 在 {@code expectedGlobalTerm} 仍为本分片权威任期的前提下，原子递增部署级 {@code nextEpoch}、
	 * 单调记录 {@code maxSlots} 并登记新的活跃租约；任期被抢占时抛 {@link TermPreemptedException}。
	 */
	long allocateEpochAndRegisterLease(String deploymentId, int shardIndex, long expectedGlobalTerm,
									   int serverId, long instanceId, int maxSlots);

	/**
	 * 带任期围栏与可选读租约隔离标记的 D-Direct 吊销：
	 * 先持久化 {@code REVOKED}，再向全部业务库写入 {@code _ZezeLeaseFence_ = REVOKED} 墓碑；
	 * {@code keepQuarantine == true} 时同步置位本分片隔离标记。
	 */
	void markLeaseRevokedAndFence(String deploymentId, int shardIndex, long expectedGlobalTerm,
								  long permissionEpoch, int maxSlots, boolean keepQuarantine);

	/** 本分片读租约隔离期全部结束后清除控制面分片隔离标记（任期不匹配抛 {@link TermPreemptedException}）。 */
	void clearShardQuarantine(String deploymentId, int shardIndex, long expectedGlobalTerm);

	/** 正常停机干净注销单个活跃代次（任期不匹配抛 {@link TermPreemptedException}）。 */
	void markLeaseClosedCleanly(String deploymentId, int shardIndex, long expectedGlobalTerm, long permissionEpoch);

	/** 批量干净注销活跃代次（任期不匹配抛 {@link TermPreemptedException}）。 */
	void markLeasesClosedCleanly(String deploymentId, int shardIndex, long expectedGlobalTerm,
								 Collection<Long> permissionEpochs);

	/** 是否已在控制面登记为已吊销或已结束。 */
	boolean isEpochRevoked(String deploymentId, long permissionEpoch);

	/** 返回输入中已经吊销或结束的代次，仅用于预热。未命中的代次仍须在授权时实时校验。 */
	default Set<Long> findRevokedEpochs(String deploymentId, Collection<Long> permissionEpochs) {
		var revoked = new HashSet<Long>();
		for (long ep : permissionEpochs)
			if (isEpochRevoked(deploymentId, ep))
				revoked.add(ep);
		return revoked;
	}

	/** 查询当前分片权威任期（用于检测双主脑裂）。 */
	long getCurrentTerm(String deploymentId, int shardIndex);

	/** 排空控制面残留的未完成待补写墓碑集合。 */
	void drainPendingRevokes(String deploymentId, int maxSlots);

	/** 带分片任期围栏的历史已吊销栅栏墓碑 GC，返回当前控制面 {@code revokedWatermark}。 */
	long gcRevokedFences(String deploymentId, int shardIndex, long expectedGlobalTerm, int maxSlots);
}
