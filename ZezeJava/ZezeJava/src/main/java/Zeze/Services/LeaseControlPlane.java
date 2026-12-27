package Zeze.Services;

import java.util.Collection;
import java.util.List;
import java.util.Set;
import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import Zeze.Serialize.Serializable;

/**
 * 范式 D 控制面抽象（C3）：持久化部署级单调 {@code nextEpoch}、各分片 {@code gcmTerm}、
 * 活跃租约表 {@code activeLeases}、已吊销代次集合 {@code revokedEpochs} 及分片拓扑；
 * 并负责 D-Direct 路径向所有受管业务库原子写入 {@code _ZezeLeaseFence_ = REVOKED} 墓碑。
 * <p>
 * 默认实现 {@link DatabaseLeaseControlPlane} 直接复用共享主业务库的框架表与全库栅栏表（零独立 Raft 运维），
 * 后续可按需替换为外部 Raft/etcd 实现。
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

	/**
	 * 分片 GCM 启动/切主时推进 {@code gcmTerm}；若检测到分片拓扑变更（扩缩容），
	 * 自动把旧拓扑中尚未关闭的全部旧租约（含缩容裁撤的孤儿分片）持久置为 REVOKED 并写库吊销。
	 */
	LeaderSnapshot electLeaderAndBumpTerm(String deploymentId, int shardIndex,
										  String topologyHash, int shardCount, int maxSlots);

	/**
	 * 在 {@code expectedGcmTerm} 仍为本分片权威任期的前提下，原子递增部署级 {@code nextEpoch}
	 * 并登记新的活跃租约；若任期已被新主抢占则抛出 {@link IllegalStateException}。
	 */
	long allocateEpochAndRegisterLease(String deploymentId, int shardIndex, long expectedGcmTerm,
									   int serverId, long instanceId);

	/**
	 * Raft GCM 专用全局单调发号（不校验 gcmTerm，因为主从选举已由 Raft 共识保证），
	 * 仍保持跨分片、跨重启全局单调递增并登记活跃租约。
	 */
	default long allocateEpochWithoutTermCheck(String deploymentId, int shardIndex, int serverId, long instanceId) {
		return allocateEpochAndRegisterLease(deploymentId, shardIndex, getCurrentTerm(deploymentId, shardIndex),
				serverId, instanceId);
	}

	/**
	 * 范式 D 关键不变量：<b>先在控制面持久化将 {@code permissionEpoch} 记入 {@code revokedEpochs} 并移出活跃表，
	 * 再向所有受管持久化业务库写入全槽位 {@code REVOKED} 墓碑</b>，全部落库成功后返回。
	 */
	void markLeaseRevokedAndFence(String deploymentId, long permissionEpoch, int maxSlots);

	/** 带分片任期围栏的 D-Direct 吊销：仅当 {@code expectedGcmTerm} 仍为权威任期时才允许吊销，否则抛 {@link TermPreemptedException}。 */
	default void markLeaseRevokedAndFence(String deploymentId, int shardIndex, long expectedGcmTerm,
										  long permissionEpoch, int maxSlots) {
		markLeaseRevokedAndFence(deploymentId, permissionEpoch, maxSlots);
	}

	/**
	 * 带分片任期围栏与读租约隔离标记的 D-Direct 吊销：
	 * 当 {@code keepQuarantine == true}（无死亡证明且旧读租约尚未到期）时，同步在控制面持久化该分片隔离标记，
	 * 防止当前 GCM 在延迟放权到期前崩溃后新主 0ms 退出 RECLAIM 放行写锁。
	 */
	default void markLeaseRevokedAndFence(String deploymentId, int shardIndex, long expectedGcmTerm,
										  long permissionEpoch, int maxSlots, boolean keepQuarantine) {
		markLeaseRevokedAndFence(deploymentId, shardIndex, expectedGcmTerm, permissionEpoch, maxSlots);
	}

	/** 读租约隔离窗口走完后清理控制面持久化的分片隔离标记（任期不匹配时抛 {@link TermPreemptedException}）。 */
	default void clearQuarantineEpochs(String deploymentId, int shardIndex, long expectedGcmTerm,
									   Collection<Long> epochs) {
	}

	/** 正常停机 {@code NormalClose} 干净释放后从控制面活跃表移除该租约。 */
	void markLeaseClosedCleanly(String deploymentId, long permissionEpoch);

	/** 带分片任期围栏的干净注销：仅当 {@code expectedGcmTerm} 仍为权威任期时才允许移除。 */
	default void markLeaseClosedCleanly(String deploymentId, int shardIndex, long expectedGcmTerm,
										long permissionEpoch) {
		markLeaseClosedCleanly(deploymentId, permissionEpoch);
	}

	/** 批量干净注销多个租约（单次 CAS 排空故障期积压队列）。 */
	default void markLeasesClosedCleanly(String deploymentId, Collection<Long> permissionEpochs) {
		for (long ep : permissionEpochs)
			markLeaseClosedCleanly(deploymentId, ep);
	}

	/** 带分片任期围栏的批量干净注销（单次 CAS 排空故障期积压队列）。 */
	default void markLeasesClosedCleanly(String deploymentId, int shardIndex, long expectedGcmTerm,
										 Collection<Long> permissionEpochs) {
		for (long ep : permissionEpochs)
			markLeaseClosedCleanly(deploymentId, shardIndex, expectedGcmTerm, ep);
	}

	/** 是否已在控制面登记为已吊销。 */
	boolean isEpochRevoked(String deploymentId, long permissionEpoch);

	/** 查询当前分片权威任期（用于检测双主脑裂）。 */
	long getCurrentTerm(String deploymentId, int shardIndex);

	/** 排空控制面残留的未完成待补写墓碑集合（供 Raft GCM 选主恢复等不走 electLeaderAndBumpTerm 的场景调用）。 */
	default void drainPendingRevokes(String deploymentId, int maxSlots) {
	}

	/** 按活跃水位清理全部受管库中小于 {@code minActiveEpoch} 的历史已吊销栅栏墓碑。 */
	default void gcRevokedFences(String deploymentId) {
	}

	/** 按活跃水位清理历史已吊销栅栏墓碑，并按 {@code maxSlots} 排空残留未完成待补写墓碑。 */
	default void gcRevokedFences(String deploymentId, int maxSlots) {
		gcRevokedFences(deploymentId);
	}

	/** 按活跃水位清理历史已吊销栅栏墓碑，并按 {@code maxSlots} 排空残留未完成待补写墓碑，返回当前水位。 */
	default long gcRevokedFencesAndGetWatermark(String deploymentId, int maxSlots) {
		gcRevokedFences(deploymentId, maxSlots);
		return 0L;
	}

	/** 带分片任期围栏的墓碑 GC，返回当前控制面 {@code revokedWatermark}（供 GCM 同步清理本地已吊销缓存）。 */
	default long gcRevokedFences(String deploymentId, int shardIndex, long expectedGcmTerm) {
		gcRevokedFences(deploymentId);
		return 0L;
	}

	/** 带分片任期围栏与自定义槽位数的墓碑 GC。 */
	default long gcRevokedFences(String deploymentId, int shardIndex, long expectedGcmTerm, int maxSlots) {
		return gcRevokedFences(deploymentId, shardIndex, expectedGcmTerm);
	}
}
