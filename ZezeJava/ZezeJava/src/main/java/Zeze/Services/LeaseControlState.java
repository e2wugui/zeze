package Zeze.Services;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import Zeze.Serialize.Serializable;
import Zeze.Services.LeaseControlPlane.ActiveLeaseRecord;
import Zeze.Services.LeaseControlPlane.ControlMode;
import Zeze.Services.LeaseControlPlane.LeaderSnapshot;
import Zeze.Services.LeaseControlPlane.RaftLeaderSnapshot;
import Zeze.Services.LeaseControlPlane.TermPreemptedException;
import Zeze.Transaction.LeaseFence;
import org.jspecify.annotations.Nullable;

/**
 * 范式 D 控制面唯一状态机：由 {@link DatabaseLeaseControlPlane} 与 {@link InMemoryLeaseControlPlane} 共用。
 * <p>
 * 简化设计不变量：
 * <ul>
 *     <li>首次选主永久锁定 {@link ControlMode}（NON_RAFT 或 RAFT），禁止同 deploymentId 跨模式混部或热迁；</li>
 *     <li>全部写路径与 GC 均强制校验分片 {@code globalTerm} 围栏，零无任期降级分支；</li>
 *     <li>分片读租约隔离状态收敛为单集合 {@code quarantinedShards}（每分片 1 bit），彻底取代按 epoch 追踪与异步逐条清理。</li>
 * </ul>
 */
final class LeaseControlState implements Serializable {
	static final int MAX_RETAINED_REVOKED_EPOCHS = 4096;

	record ElectOutcome(LeaderSnapshot snapshot, List<Long> pendingToRevoke, int effectiveSlots) {
	}

	record RaftElectOutcome(RaftLeaderSnapshot snapshot, List<Long> pendingToRevoke, int effectiveSlots) {
	}

	record GcPlan(
			List<Long> pendingToRevoke,
			int effectiveSlots,
			long cutoff,
			long watermark,
			long persistedWatermark,
			@Nullable ActiveLeaseRecord oldestActive,
			long nextEpoch,
			int activeCount) {
	}

	ControlMode mode = ControlMode.UNSET;
	long nextEpoch;
	String topologyHash = "";
	private int leaseDurationMs;
	private int reclaimTimeoutMs;

	void bindLeaseTimeouts(int lease, int reclaim) {
		if (lease <= 0 || reclaim <= 0)
			throw new IllegalArgumentException("Invalid lease timeouts");
		if (leaseDurationMs != 0 && (leaseDurationMs != lease || reclaimTimeoutMs != reclaim))
			throw new IllegalStateException("GlobalCoordinator lease configuration mismatch: deployment lease/reclaim="
					+ leaseDurationMs + "/" + reclaimTimeoutMs + " ms, requested=" + lease + "/" + reclaim + " ms");
		leaseDurationMs = lease;
		reclaimTimeoutMs = reclaim;
	}

	int shardCount;
	long revokedWatermark;
	int maxFenceSlotCount;
	final Map<Integer, Long> shardTerms = new HashMap<>();
	final Map<Integer, Long> shardRaftTerms = new HashMap<>();
	final Map<Long, ActiveLeaseRecord> activeLeases = new HashMap<>();
	final Map<Long, Long> activeLeaseNonces = new HashMap<>();
	final Set<Long> revokedEpochs = new HashSet<>();
	final Set<Long> pendingFenceRevokeEpochs = new HashSet<>();
	final Set<Integer> quarantinedShards = new HashSet<>();

	int effectiveSlots(int requestedMaxSlots) {
		int req = requestedMaxSlots > 0 ? requestedMaxSlots : LeaseFence.DEFAULT_SLOT_COUNT;
		return Math.max(maxFenceSlotCount, req);
	}

	void recordSlotCount(int requestedMaxSlots) {
		int normalized = requestedMaxSlots > 0 ? requestedMaxSlots : LeaseFence.DEFAULT_SLOT_COUNT;
		if (normalized > maxFenceSlotCount)
			maxFenceSlotCount = normalized;
	}

	void requireTerm(int shardIndex, long expectedGlobalTerm, String op) {
		long curTerm = shardTerms.getOrDefault(shardIndex, 0L);
		if (expectedGlobalTerm <= 0L || curTerm != expectedGlobalTerm) {
			throw new TermPreemptedException("GlobalCoordinator term preempted on " + op + ": shard=" + shardIndex
					+ ", expected=" + expectedGlobalTerm + ", current=" + curTerm);
		}
	}

	long currentTerm(int shardIndex) {
		return shardTerms.getOrDefault(shardIndex, 0L);
	}

	private long minActiveEpoch() {
		long minActive = Long.MAX_VALUE;
		for (var ep : activeLeases.keySet())
			minActive = Math.min(minActive, ep);
		return minActive;
	}

	private static void validateShardIndexRange(int shardIndex, int shardCount) {
		if (shardCount < 1)
			throw new IllegalArgumentException("LeaseControlState shardCount (" + shardCount + ") must be >= 1");
		if (shardIndex < 0 || shardIndex >= shardCount)
			throw new IllegalArgumentException(
					"LeaseControlState shardIndex (" + shardIndex + ") must be in [0, " + shardCount + ")");
	}

	private void quarantineAllShards(int count, int fallbackShard) {
		int n = Math.max(count, 1);
		for (int s = 0; s < n; s++)
			quarantinedShards.add(s);
		if (fallbackShard >= 0)
			quarantinedShards.add(fallbackShard);
	}

	ElectOutcome electLeader(int shardIndex, String newTopologyHash, int newShardCount, int maxSlots) {
		validateShardIndexRange(shardIndex, newShardCount);
		if (mode == ControlMode.RAFT) {
			throw new IllegalStateException(
					"LeaseControlPlane deployment is locked in RAFT mode; NON_RAFT leader election is forbidden");
		}
		mode = ControlMode.NON_RAFT;
		recordSlotCount(maxSlots);
		long newTerm = shardTerms.getOrDefault(shardIndex, 0L) + 1L;
		shardTerms.put(shardIndex, newTerm);

		boolean topologyChanged = !topologyHash.isEmpty()
				&& (!topologyHash.equals(newTopologyHash) || shardCount != newShardCount);
		if (topologyChanged) {
			// 扩缩容/拓扑变更：驱逐全部旧环分片任期，吊销所有残留活跃代次，并对新拓扑全分片置位读租约隔离
			for (var sid : new ArrayList<>(shardTerms.keySet())) {
				if (sid != shardIndex)
					shardTerms.merge(sid, 1L, Long::sum);
			}
			boolean hadActiveOrQuarantine = !activeLeases.isEmpty() || !quarantinedShards.isEmpty();
			quarantinedShards.clear();
			for (var ep : new ArrayList<>(activeLeases.keySet())) {
				activeLeases.remove(ep);
				activeLeaseNonces.remove(ep);
				if (ep > revokedWatermark)
					revokedEpochs.add(ep);
				pendingFenceRevokeEpochs.add(ep);
			}
			if (hadActiveOrQuarantine)
				quarantineAllShards(newShardCount, shardIndex);
		}

		// 若同 (shardIndex, serverId) 存在多条活跃租约（如旧主在异步吊销落盘前崩溃），仅保留最新 epoch 并吊销旧代
		var latestByServer = new HashMap<Integer, Long>();
		for (var r : activeLeases.values()) {
			if (r.shardIndex() == shardIndex)
				latestByServer.merge(r.serverId(), r.permissionEpoch(), Math::max);
		}
		for (var it = activeLeases.entrySet().iterator(); it.hasNext(); ) {
			var r = it.next().getValue();
			if (r.shardIndex() == shardIndex) {
				Long latest = latestByServer.get(r.serverId());
				if (latest != null && r.permissionEpoch() < latest) {
					it.remove();
					activeLeaseNonces.remove(r.permissionEpoch());
					if (r.permissionEpoch() > revokedWatermark)
						revokedEpochs.add(r.permissionEpoch());
					pendingFenceRevokeEpochs.add(r.permissionEpoch());
					quarantinedShards.add(shardIndex);
				}
			}
		}

		topologyHash = newTopologyHash;
		shardCount = newShardCount;
		quarantinedShards.removeIf(sid -> sid >= newShardCount);
		trimRevokedIfNeeded();

		return new ElectOutcome(
				new LeaderSnapshot(newTerm, topologyHash, shardCount,
						listShardActiveLeases(shardIndex), Set.copyOf(revokedEpochs),
						revokedWatermark, quarantinedShards.contains(shardIndex)),
				List.copyOf(pendingFenceRevokeEpochs),
				effectiveSlots(maxSlots));
	}

	RaftElectOutcome electRaftLeader(int shardIndex, int newShardCount, long raftTerm, int maxSlots) {
		validateShardIndexRange(shardIndex, newShardCount);
		if (raftTerm <= 0L)
			throw new IllegalArgumentException("LeaseControlState electRaftLeader raftTerm (" + raftTerm + ") must be > 0");
		if (mode == ControlMode.NON_RAFT) {
			throw new IllegalStateException(
					"LeaseControlPlane deployment is locked in NON_RAFT mode; RAFT leader election is forbidden");
		}
		if (shardCount > 0 && shardCount != newShardCount) {
			throw new IllegalStateException("LeaseControlState electRaftLeader shardCount mismatch: bound="
					+ shardCount + ", requested=" + newShardCount + " (shardIndex=" + shardIndex + ")");
		}
		mode = ControlMode.RAFT;
		shardCount = newShardCount;
		recordSlotCount(maxSlots);

		long curRaftTerm = shardRaftTerms.getOrDefault(shardIndex, 0L);
		if (raftTerm < curRaftTerm) {
			throw new TermPreemptedException("Raft leader term stale on electRaftLeader: shard=" + shardIndex
					+ ", requested=" + raftTerm + ", current=" + curRaftTerm);
		}
		long existingControlTerm = shardTerms.getOrDefault(shardIndex, 0L);
		long newTerm;
		if (raftTerm == curRaftTerm && existingControlTerm > 0L) {
			newTerm = existingControlTerm; // 同任期幂等重入
		} else {
			shardRaftTerms.put(shardIndex, raftTerm);
			newTerm = existingControlTerm + 1L;
			shardTerms.put(shardIndex, newTerm);
		}
		trimRevokedIfNeeded();
		return new RaftElectOutcome(
				new RaftLeaderSnapshot(newTerm, listShardActiveLeases(shardIndex), revokedWatermark),
				List.copyOf(pendingFenceRevokeEpochs),
				effectiveSlots(maxSlots));
	}

	List<ActiveLeaseRecord> listShardActiveLeases(int shardIndex) {
		var shardActive = new ArrayList<ActiveLeaseRecord>();
		for (var r : activeLeases.values()) {
			if (r.shardIndex() == shardIndex)
				shardActive.add(r);
		}
		return List.copyOf(shardActive);
	}

	long allocateEpoch(int shardIndex, long expectedGlobalTerm, int serverId, long instanceId,
					   int maxSlots, long allocNonce) {
		if (shardIndex < 0)
			throw new IllegalArgumentException("LeaseControlState allocateEpoch shardIndex (" + shardIndex + ") must be >= 0");
		requireTerm(shardIndex, expectedGlobalTerm, "allocate");
		if (shardCount > 0 && shardIndex >= shardCount) {
			throw new IllegalArgumentException(
					"LeaseControlState allocateEpoch shardIndex (" + shardIndex + ") out of range for shardCount=" + shardCount);
		}
		recordSlotCount(maxSlots);
		long epoch = ++nextEpoch;
		activeLeases.put(epoch, new ActiveLeaseRecord(epoch, serverId, instanceId, shardIndex, expectedGlobalTerm));
		if (allocNonce != 0L)
			activeLeaseNonces.put(epoch, allocNonce);
		return epoch;
	}

	int markRevoked(int shardIndex, long expectedGlobalTerm, long permissionEpoch, int maxSlots, boolean keepQuarantine) {
		if (shardIndex < 0)
			throw new IllegalArgumentException("LeaseControlState markRevoked shardIndex (" + shardIndex + ") must be >= 0");
		requireTerm(shardIndex, expectedGlobalTerm, "revoke");
		if (keepQuarantine && mode == ControlMode.NON_RAFT && shardCount > 0 && shardIndex >= shardCount) {
			throw new IllegalArgumentException(
					"LeaseControlState markRevoked quarantine shardIndex (" + shardIndex + ") out of range for shardCount=" + shardCount);
		}
		recordSlotCount(maxSlots);
		activeLeases.remove(permissionEpoch);
		activeLeaseNonces.remove(permissionEpoch);
		if (permissionEpoch > revokedWatermark)
			revokedEpochs.add(permissionEpoch);
		pendingFenceRevokeEpochs.add(permissionEpoch);
		if (keepQuarantine && mode == ControlMode.NON_RAFT)
			quarantinedShards.add(shardIndex);
		trimRevokedIfNeeded();
		return effectiveSlots(maxSlots);
	}

	void clearShardQuarantine(int shardIndex, long expectedGlobalTerm) {
		requireTerm(shardIndex, expectedGlobalTerm, "clearShardQuarantine");
		quarantinedShards.remove(shardIndex);
	}

	void clearPendingFenceRevokes(Collection<Long> epochs) {
		pendingFenceRevokeEpochs.removeAll(epochs);
	}

	void markClosedCleanly(int shardIndex, long expectedGlobalTerm, Collection<Long> permissionEpochs) {
		requireTerm(shardIndex, expectedGlobalTerm, "cleanClose");
		for (long ep : permissionEpochs) {
			if (ep > 0) {
				activeLeases.remove(ep);
				activeLeaseNonces.remove(ep);
			}
		}
	}

	void markClosedCleanly(int shardIndex, long expectedGlobalTerm, long permissionEpoch) {
		requireTerm(shardIndex, expectedGlobalTerm, "cleanClose");
		if (permissionEpoch > 0) {
			activeLeases.remove(permissionEpoch);
			activeLeaseNonces.remove(permissionEpoch);
		}
	}

	boolean isRevoked(long epoch) {
		if (activeLeases.containsKey(epoch))
			return false;
		return epoch <= nextEpoch || epoch <= revokedWatermark
				|| revokedEpochs.contains(epoch) || pendingFenceRevokeEpochs.contains(epoch);
	}

	GcPlan planGc(int shardIndex, long expectedGlobalTerm, int maxSlots) {
		requireTerm(shardIndex, expectedGlobalTerm, "GC");
		ActiveLeaseRecord oldestActive = null;
		for (var rec : activeLeases.values()) {
			if (oldestActive == null || rec.permissionEpoch() < oldestActive.permissionEpoch())
				oldestActive = rec;
		}
		long minActive = oldestActive != null ? oldestActive.permissionEpoch() : Long.MAX_VALUE;
		long cutoff = minActive == Long.MAX_VALUE ? nextEpoch + 1 : minActive;
		for (long pending : pendingFenceRevokeEpochs)
			cutoff = Math.min(cutoff, pending);
		long watermark = cutoff <= 1 ? revokedWatermark : Math.max(revokedWatermark, cutoff - 1);
		return new GcPlan(
				List.copyOf(pendingFenceRevokeEpochs),
				effectiveSlots(maxSlots),
				cutoff,
				watermark,
				revokedWatermark,
				oldestActive,
				nextEpoch,
				activeLeases.size());
	}

	void advanceWatermark(long newWatermark) {
		if (newWatermark > revokedWatermark) {
			revokedWatermark = newWatermark;
			revokedEpochs.removeIf(ep -> ep <= revokedWatermark);
		}
	}

	void trimRevokedIfNeeded() {
		if (revokedEpochs.size() <= MAX_RETAINED_REVOKED_EPOCHS)
			return;
		long minActive = minActiveEpoch();
		long cutoff = minActive == Long.MAX_VALUE ? nextEpoch + 1 : minActive;
		for (long pending : pendingFenceRevokeEpochs)
			cutoff = Math.min(cutoff, pending);
		long newWatermark = cutoff <= 1 ? 0L : cutoff - 1;
		advanceWatermark(newWatermark);
		if (revokedEpochs.size() > MAX_RETAINED_REVOKED_EPOCHS) {
			var sorted = new ArrayList<Long>(revokedEpochs);
			sorted.sort(Long::compareTo);
			int toDrop = sorted.size() - MAX_RETAINED_REVOKED_EPOCHS;
			for (int i = 0; i < sorted.size() && toDrop > 0; i++) {
				long ep = sorted.get(i);
				if (!pendingFenceRevokeEpochs.contains(ep)) {
					revokedEpochs.remove(ep);
					toDrop--;
				}
			}
		}
	}

	@Override
	public void encode(ByteBuffer bb) {
		bb.WriteInt(mode.ordinal());
		bb.WriteLong(nextEpoch);
		bb.WriteString(topologyHash);
		bb.WriteInt(shardCount);
		bb.WriteLong(revokedWatermark);
		bb.WriteInt(maxFenceSlotCount);
		bb.WriteUInt(shardTerms.size());
		for (var e : shardTerms.entrySet()) {
			bb.WriteInt(e.getKey());
			bb.WriteLong(e.getValue());
		}
		bb.WriteUInt(shardRaftTerms.size());
		for (var e : shardRaftTerms.entrySet()) {
			bb.WriteInt(e.getKey());
			bb.WriteLong(e.getValue());
		}
		bb.WriteUInt(activeLeases.size());
		for (var r : activeLeases.values())
			r.encode(bb);
		bb.WriteUInt(activeLeaseNonces.size());
		for (var e : activeLeaseNonces.entrySet()) {
			bb.WriteLong(e.getKey());
			bb.WriteLong8(e.getValue());
		}
		bb.WriteUInt(revokedEpochs.size());
		for (var ep : revokedEpochs)
			bb.WriteLong(ep);
		bb.WriteUInt(pendingFenceRevokeEpochs.size());
		for (var ep : pendingFenceRevokeEpochs)
			bb.WriteLong(ep);
		bb.WriteUInt(quarantinedShards.size());
		for (var sid : quarantinedShards)
			bb.WriteInt(sid);
		bb.WriteInt(leaseDurationMs);
		bb.WriteInt(reclaimTimeoutMs);
	}

	@Override
	public void decode(IByteBuffer bb) {
		int modeOrdinal = bb.ReadInt();
		mode = (modeOrdinal >= 0 && modeOrdinal < ControlMode.values().length)
				? ControlMode.values()[modeOrdinal] : ControlMode.UNSET;
		nextEpoch = bb.ReadLong();
		topologyHash = bb.ReadString();
		shardCount = bb.ReadInt();
		revokedWatermark = bb.ReadLong();
		maxFenceSlotCount = Math.max(0, bb.ReadInt());
		int termCount = bb.ReadUInt();
		for (int i = 0; i < termCount; i++)
			shardTerms.put(bb.ReadInt(), bb.ReadLong());
		int rtCount = bb.ReadUInt();
		for (int i = 0; i < rtCount; i++)
			shardRaftTerms.put(bb.ReadInt(), bb.ReadLong());
		int activeCount = bb.ReadUInt();
		for (int i = 0; i < activeCount; i++) {
			var r = ActiveLeaseRecord.decodeRecord(bb);
			activeLeases.put(r.permissionEpoch(), r);
		}
		int nonceCount = bb.ReadUInt();
		for (int i = 0; i < nonceCount; i++)
			activeLeaseNonces.put(bb.ReadLong(), bb.ReadLong8());
		int revokedCount = bb.ReadUInt();
		for (int i = 0; i < revokedCount; i++)
			revokedEpochs.add(bb.ReadLong());
		int pendingCount = bb.ReadUInt();
		for (int i = 0; i < pendingCount; i++)
			pendingFenceRevokeEpochs.add(bb.ReadLong());
		int qCount = bb.ReadUInt();
		for (int i = 0; i < qCount; i++)
			quarantinedShards.add(bb.ReadInt());
		leaseDurationMs = bb.ReadInt();
		reclaimTimeoutMs = bb.ReadInt();
	}

	/** 局部解码：仅读取头部与 shardTerms 跳过后续全部集合，降低周期性任期检查的分配与 CPU 开销。 */
	static long decodeShardTerm(IByteBuffer bb, int shardIndex) {
		bb.ReadInt(); // mode
		bb.ReadLong(); // nextEpoch
		bb.SkipBytes(); // topologyHash
		bb.ReadInt(); // shardCount
		bb.ReadLong(); // revokedWatermark
		bb.ReadInt(); // maxFenceSlotCount
		int termCount = bb.ReadUInt();
		for (int i = 0; i < termCount; i++) {
			int sid = bb.ReadInt();
			long term = bb.ReadLong();
			if (sid == shardIndex)
				return term;
		}
		return 0L;
	}
}
