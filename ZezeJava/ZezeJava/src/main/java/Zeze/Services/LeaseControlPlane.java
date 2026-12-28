package Zeze.Services;

import java.util.Collection;
import java.util.List;
import java.util.Set;
import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import Zeze.Serialize.Serializable;

/**
 * 范式 D 控制面抽象（C3）：持久化部署级单调 {@code nextEpoch}、各分片 {@code gcmTerm}、
 * 部署级单调槽位上限 {@code maxFenceSlotCount}、活跃租约表 {@code activeLeases}、
 * 已吊销代次集合 {@code revokedEpochs} 及分片拓扑；
 * 并负责 D-Direct 路径向所有受管业务库原子写入 {@code _ZezeLeaseFence_ = REVOKED} 墓碑。
 * <p>
 * 核心一致性操作均为显式抽象方法（绝不提供静默丢弃任期/隔离/槽位参数的降级默认实现）。
 */
public interface LeaseControlPlane {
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
			long gcmTerm) implements Serializable {
		@Override
		public void encode(ByteBuffer bb) {
			bb.WriteLong(permissionEpoch);
			bb.WriteInt(serverId);
			bb.WriteLong8(instanceId);
			bb.WriteInt(shardIndex);
			bb.WriteLong(gcmTerm);
		}

		@Override
		public void decode(IByteBuffer bb) {
			throw new UnsupportedOperationException("use decodeRecord");
		}

		public static ActiveLeaseRecord decodeRecord(IByteBuffer bb) {
			long epoch = bb.ReadLong();
			int sid = bb.ReadInt();
			long inst = bb.ReadLong8();
			int shard = bb.ReadInt();
			long term = bb.ReadLong();
			return new ActiveLeaseRecord(epoch, sid, inst, shard, term);
		}
	}

	/** GCM 启动或热备切主选举成功后从控制面取得的权威状态快照。 */
	record LeaderSnapshot(
			long gcmTerm,
			String topologyHash,
			int shardCount,
			List<ActiveLeaseRecord> shardActiveLeases,
			Set<Long> revokedEpochs,
			long revokedWatermark,
			Set<Long> shardQuarantineEpochs) {
		public LeaderSnapshot(long gcmTerm, String topologyHash, int shardCount,
							  List<ActiveLeaseRecord> shardActiveLeases,
							  Set<Long> revokedEpochs, long revokedWatermark) {
			this(gcmTerm, topologyHash, shardCount, shardActiveLeases, revokedEpochs, revokedWatermark, Set.of());
		}
	}

	/** Raft GCM 选主就绪后向控制面抢占任期得到的快照（阻断失权旧 Raft Leader 外部写库与 Non-Raft 混部脑裂）。 */
	record RaftLeaderSnapshot(
			long gcmTerm,
			List<ActiveLeaseRecord> shardActiveLeases,
			long revokedWatermark,
			boolean revokedLegacyNonRaftLeases) {
		public RaftLeaderSnapshot(long gcmTerm, List<ActiveLeaseRecord> shardActiveLeases, long revokedWatermark) {
			this(gcmTerm, shardActiveLeases, revokedWatermark, false);
		}
	}

	/**
	 * 分片 GCM 启动/切主时推进 {@code gcmTerm} 并单调记录 {@code maxSlots}；
	 * 若检测到分片拓扑变更（扩缩容），自动把旧拓扑中尚未关闭的全部旧租约与已有隔离期传播至新拓扑全分片并写库吊销。
	 */
	LeaderSnapshot electLeaderAndBumpTerm(String deploymentId, int shardIndex,
										  String topologyHash, int shardCount, int maxSlots);

	/**
	 * Raft GCM 选主就绪时按单调 {@code raftTerm} 推进本分片控制面任期：
	 * <ul>
	 *     <li>若 {@code raftTerm < currentShardRaftTerm}，立即抛 {@link TermPreemptedException}，杜绝停顿旧 Raft 主晚到覆盖新主；</li>
	 *     <li>若 {@code raftTerm == currentShardRaftTerm}，幂等返回当前 {@code gcmTerm}；</li>
	 *     <li>若从 Non-Raft 切入 Raft，同步递增全部 Non-Raft 分片任期、清空 {@code topologyHash} 并将全部遗留 Non-Raft 活跃租约写库吊销封禁。</li>
	 * </ul>
	 */
	RaftLeaderSnapshot electRaftLeader(String deploymentId, int shardIndex, long raftTerm, int maxSlots);

	default RaftLeaderSnapshot electRaftLeader(String deploymentId, int shardIndex, int maxSlots) {
		return electRaftLeader(deploymentId, shardIndex, 0L, maxSlots);
	}

	/** 查询控制面中本分片当前登记的活跃租约列表（供周期性孤儿代次对账清理）。 */
	List<ActiveLeaseRecord> listShardActiveLeases(String deploymentId, int shardIndex);

	/**
	 * 在 {@code expectedGcmTerm} 仍为本分片权威任期的前提下，原子递增部署级 {@code nextEpoch}、
	 * 单调记录 {@code maxSlots} 并登记新的活跃租约；任期被抢占时抛 {@link TermPreemptedException}。
	 */
	long allocateEpochAndRegisterLease(String deploymentId, int shardIndex, long expectedGcmTerm,
									   int serverId, long instanceId, int maxSlots);

	default long allocateEpochAndRegisterLease(String deploymentId, int shardIndex, long expectedGcmTerm,
											   int serverId, long instanceId) {
		return allocateEpochAndRegisterLease(deploymentId, shardIndex, expectedGcmTerm, serverId, instanceId, 0);
	}

	/**
	 * Raft GCM 专用全局单调发号（不校验 gcmTerm，由 Raft 共识保证主节点唯一性），
	 * 同步单调记录 {@code maxSlots} 并登记活跃租约。
	 */
	long allocateEpochWithoutTermCheck(String deploymentId, int shardIndex,
									   int serverId, long instanceId, int maxSlots);

	default long allocateEpochWithoutTermCheck(String deploymentId, int shardIndex, int serverId, long instanceId) {
		return allocateEpochWithoutTermCheck(deploymentId, shardIndex, serverId, instanceId, 0);
	}

	/**
	 * Raft 路径 D-Direct 吊销（无外部 gcmTerm 校验）：先持久化 {@code REVOKED}，再按控制面持久化槽位上限写库墓碑。
	 */
	void markLeaseRevokedAndFence(String deploymentId, long permissionEpoch, int maxSlots);

	/**
	 * 非 Raft 路径带任期围栏与读租约隔离标记的 D-Direct 吊销：
	 * 仅当 {@code expectedGcmTerm} 仍为权威任期时才允许吊销，否则抛 {@link TermPreemptedException}；
	 * {@code keepQuarantine == true} 时同步持久化分片读租约隔离标记。
	 */
	void markLeaseRevokedAndFence(String deploymentId, int shardIndex, long expectedGcmTerm,
								  long permissionEpoch, int maxSlots, boolean keepQuarantine);

	default void markLeaseRevokedAndFence(String deploymentId, int shardIndex, long expectedGcmTerm,
										  long permissionEpoch, int maxSlots) {
		markLeaseRevokedAndFence(deploymentId, shardIndex, expectedGcmTerm, permissionEpoch, maxSlots, false);
	}

	/** 读租约隔离窗口走完后清理控制面持久化的分片隔离标记（任期不匹配时抛 {@link TermPreemptedException}）。 */
	void clearQuarantineEpochs(String deploymentId, int shardIndex, long expectedGcmTerm, Collection<Long> epochs);

	/** Raft 路径正常停机干净注销（无外部 gcmTerm 校验）。 */
	void markLeaseClosedCleanly(String deploymentId, long permissionEpoch);

	/** 非 Raft 路径带任期围栏的干净注销（任期不匹配时抛 {@link TermPreemptedException}）。 */
	void markLeaseClosedCleanly(String deploymentId, int shardIndex, long expectedGcmTerm, long permissionEpoch);

	/** Raft 路径批量干净注销（单次 CAS 排空故障期积压队列）。 */
	void markLeasesClosedCleanly(String deploymentId, Collection<Long> permissionEpochs);

	/** 非 Raft 路径带任期围栏的批量干净注销（单次 CAS 排空故障期积压队列）。 */
	void markLeasesClosedCleanly(String deploymentId, int shardIndex, long expectedGcmTerm,
								 Collection<Long> permissionEpochs);

	/** 是否已在控制面登记为已吊销或已结束。 */
	boolean isEpochRevoked(String deploymentId, long permissionEpoch);

	/** 查询当前分片权威任期（用于检测双主脑裂）。 */
	long getCurrentTerm(String deploymentId, int shardIndex);

	/** 排空控制面残留的未完成待补写墓碑集合（供 Raft GCM 选主恢复等不走 electLeaderAndBumpTerm 的场景调用）。 */
	void drainPendingRevokes(String deploymentId, int maxSlots);

	/** Raft 路径按活跃水位清理历史已吊销栅栏墓碑并排空残留待补写墓碑，返回当前水位。 */
	long gcRevokedFencesAndGetWatermark(String deploymentId, int maxSlots);

	/** 非 Raft 路径带分片任期围栏的墓碑 GC，返回当前控制面 {@code revokedWatermark}。 */
	long gcRevokedFences(String deploymentId, int shardIndex, long expectedGcmTerm, int maxSlots);
}
