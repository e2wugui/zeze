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
	/** 标准 Zeze Bean Tag 线格式魔数首字节（旧裸格式首字节恒为 ControlMode.ordinal() ∈ {0, 1, 2}）。 */
	static final byte FORMAT_BEAN_V1 = (byte)0xFE;

	private static final int TAG_MODE = 1;
	private static final int TAG_NEXT_EPOCH = 2;
	private static final int TAG_TOPOLOGY_HASH = 3;
	private static final int TAG_SHARD_COUNT = 4;
	private static final int TAG_REVOKED_WATERMARK = 5;
	private static final int TAG_MAX_FENCE_SLOT_COUNT = 6;
	private static final int TAG_SHARD_TERMS = 7;
	private static final int TAG_SHARD_RAFT_TERMS = 8;
	private static final int TAG_ACTIVE_LEASES = 9;
	private static final int TAG_ACTIVE_LEASE_NONCES = 10;
	private static final int TAG_REVOKED_EPOCHS = 11;
	private static final int TAG_PENDING_FENCE_REVOKE_EPOCHS = 12;
	private static final int TAG_QUARANTINED_SHARDS = 13;
	private static final int TAG_LEASE_DURATION_MS = 14;
	private static final int TAG_RECLAIM_TIMEOUT_MS = 15;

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
	// 仅当本次对象从无 leaseDurationMs/reclaimTimeoutMs 字段的历史裸格式解码时为 true，
	// 防止未排空旧部署在升级瞬间用短于默认值的窗口提前回收未知租期的历史活跃读租约。
	private transient boolean legacyMissingLeaseTimeouts;

	void bindLeaseTimeouts(int lease, int reclaim) {
		if (lease <= 0 || reclaim <= 0)
			throw new IllegalArgumentException("Invalid lease timeouts");
		if (leaseDurationMs != 0 && (leaseDurationMs != lease || reclaimTimeoutMs != reclaim))
			throw new IllegalStateException("GlobalCoordinator lease configuration mismatch: deployment lease/reclaim="
					+ leaseDurationMs + "/" + reclaimTimeoutMs + " ms, requested=" + lease + "/" + reclaim + " ms");
		if (legacyMissingLeaseTimeouts && (!activeLeases.isEmpty() || !quarantinedShards.isEmpty())) {
			if (lease < AchillesHeelConfig.DEFAULT_LEASE_DURATION_MS
					|| reclaim < AchillesHeelConfig.DEFAULT_GLOBAL_LEASE_RECLAIM_MS) {
				throw new IllegalStateException(
						"Cannot shrink lease/reclaim timeouts below defaults while upgrading legacy control state"
								+ " with active leases or quarantined shards: requested=" + lease + "/" + reclaim
								+ " ms, minimum=" + AchillesHeelConfig.DEFAULT_LEASE_DURATION_MS
								+ "/" + AchillesHeelConfig.DEFAULT_GLOBAL_LEASE_RECLAIM_MS + " ms");
			}
		}
		leaseDurationMs = lease;
		reclaimTimeoutMs = reclaim;
		legacyMissingLeaseTimeouts = false;
	}

	int getLeaseDurationMs() {
		return leaseDurationMs;
	}

	int getReclaimTimeoutMs() {
		return reclaimTimeoutMs;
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

	private void resetFields() {
		mode = ControlMode.UNSET;
		nextEpoch = 0L;
		topologyHash = "";
		shardCount = 0;
		revokedWatermark = 0L;
		maxFenceSlotCount = 0;
		shardTerms.clear();
		shardRaftTerms.clear();
		activeLeases.clear();
		activeLeaseNonces.clear();
		revokedEpochs.clear();
		pendingFenceRevokeEpochs.clear();
		quarantinedShards.clear();
		leaseDurationMs = 0;
		reclaimTimeoutMs = 0;
		legacyMissingLeaseTimeouts = false;
	}

	@Override
	public void encode(ByteBuffer bb) {
		bb.WriteByte(FORMAT_BEAN_V1);
		int lastId = 0;
		int modeOrdinal = mode.ordinal();
		if (modeOrdinal != 0) {
			lastId = bb.WriteTag(lastId, TAG_MODE, ByteBuffer.INTEGER);
			bb.WriteInt(modeOrdinal);
		}
		if (nextEpoch != 0L) {
			lastId = bb.WriteTag(lastId, TAG_NEXT_EPOCH, ByteBuffer.INTEGER);
			bb.WriteLong(nextEpoch);
		}
		if (!topologyHash.isEmpty()) {
			lastId = bb.WriteTag(lastId, TAG_TOPOLOGY_HASH, ByteBuffer.BYTES);
			bb.WriteString(topologyHash);
		}
		if (shardCount != 0) {
			lastId = bb.WriteTag(lastId, TAG_SHARD_COUNT, ByteBuffer.INTEGER);
			bb.WriteInt(shardCount);
		}
		if (revokedWatermark != 0L) {
			lastId = bb.WriteTag(lastId, TAG_REVOKED_WATERMARK, ByteBuffer.INTEGER);
			bb.WriteLong(revokedWatermark);
		}
		if (maxFenceSlotCount != 0) {
			lastId = bb.WriteTag(lastId, TAG_MAX_FENCE_SLOT_COUNT, ByteBuffer.INTEGER);
			bb.WriteInt(maxFenceSlotCount);
		}
		if (!shardTerms.isEmpty()) {
			lastId = bb.WriteTag(lastId, TAG_SHARD_TERMS, ByteBuffer.MAP);
			bb.WriteMapType(shardTerms.size(), ByteBuffer.INTEGER, ByteBuffer.INTEGER);
			for (var e : shardTerms.entrySet()) {
				bb.WriteInt(e.getKey());
				bb.WriteLong(e.getValue());
			}
		}
		if (!shardRaftTerms.isEmpty()) {
			lastId = bb.WriteTag(lastId, TAG_SHARD_RAFT_TERMS, ByteBuffer.MAP);
			bb.WriteMapType(shardRaftTerms.size(), ByteBuffer.INTEGER, ByteBuffer.INTEGER);
			for (var e : shardRaftTerms.entrySet()) {
				bb.WriteInt(e.getKey());
				bb.WriteLong(e.getValue());
			}
		}
		if (!activeLeases.isEmpty()) {
			lastId = bb.WriteTag(lastId, TAG_ACTIVE_LEASES, ByteBuffer.MAP);
			bb.WriteMapType(activeLeases.size(), ByteBuffer.INTEGER, ByteBuffer.BEAN);
			for (var e : activeLeases.entrySet()) {
				bb.WriteLong(e.getKey());
				e.getValue().encodeBean(bb);
			}
		}
		if (!activeLeaseNonces.isEmpty()) {
			lastId = bb.WriteTag(lastId, TAG_ACTIVE_LEASE_NONCES, ByteBuffer.MAP);
			bb.WriteMapType(activeLeaseNonces.size(), ByteBuffer.INTEGER, ByteBuffer.INTEGER);
			for (var e : activeLeaseNonces.entrySet()) {
				bb.WriteLong(e.getKey());
				bb.WriteLong(e.getValue());
			}
		}
		if (!revokedEpochs.isEmpty()) {
			lastId = bb.WriteTag(lastId, TAG_REVOKED_EPOCHS, ByteBuffer.LIST);
			bb.WriteListType(revokedEpochs.size(), ByteBuffer.INTEGER);
			for (var ep : revokedEpochs)
				bb.WriteLong(ep);
		}
		if (!pendingFenceRevokeEpochs.isEmpty()) {
			lastId = bb.WriteTag(lastId, TAG_PENDING_FENCE_REVOKE_EPOCHS, ByteBuffer.LIST);
			bb.WriteListType(pendingFenceRevokeEpochs.size(), ByteBuffer.INTEGER);
			for (var ep : pendingFenceRevokeEpochs)
				bb.WriteLong(ep);
		}
		if (!quarantinedShards.isEmpty()) {
			lastId = bb.WriteTag(lastId, TAG_QUARANTINED_SHARDS, ByteBuffer.LIST);
			bb.WriteListType(quarantinedShards.size(), ByteBuffer.INTEGER);
			for (var sid : quarantinedShards)
				bb.WriteInt(sid);
		}
		if (leaseDurationMs != 0) {
			lastId = bb.WriteTag(lastId, TAG_LEASE_DURATION_MS, ByteBuffer.INTEGER);
			bb.WriteInt(leaseDurationMs);
		}
		if (reclaimTimeoutMs != 0) {
			bb.WriteTag(lastId, TAG_RECLAIM_TIMEOUT_MS, ByteBuffer.INTEGER);
			bb.WriteInt(reclaimTimeoutMs);
		}
		bb.WriteByte(0);
	}

	@Override
	public void decode(IByteBuffer bb) {
		resetFields();
		if (bb.size() == 0)
			return;
		byte first = bb.ReadByte();
		if (first == FORMAT_BEAN_V1) {
			decodeBean(bb);
			return;
		}
		int modeOrdinal = first & 0xff;
		if (modeOrdinal >= ControlMode.values().length) {
			throw new IllegalStateException(
					"Unsupported LeaseControlState format header: 0x" + Integer.toHexString(modeOrdinal));
		}
		decodeLegacy(bb, modeOrdinal);
	}

	private void decodeBean(IByteBuffer bb) {
		int t = bb.ReadByte();
		int id = bb.ReadTagSize(t);
		while (t != 0) {
			switch (id) {
			case TAG_MODE -> {
				int modeOrdinal = bb.ReadInt(t);
				mode = (modeOrdinal >= 0 && modeOrdinal < ControlMode.values().length)
						? ControlMode.values()[modeOrdinal] : ControlMode.UNSET;
			}
			case TAG_NEXT_EPOCH -> nextEpoch = bb.ReadLong(t);
			case TAG_TOPOLOGY_HASH -> topologyHash = bb.ReadString(t);
			case TAG_SHARD_COUNT -> shardCount = bb.ReadInt(t);
			case TAG_REVOKED_WATERMARK -> revokedWatermark = bb.ReadLong(t);
			case TAG_MAX_FENCE_SLOT_COUNT -> maxFenceSlotCount = Math.max(0, bb.ReadInt(t));
			case TAG_SHARD_TERMS -> {
				if ((t & ByteBuffer.TAG_MASK) == ByteBuffer.MAP) {
					int s = (t = bb.ReadByte()) >> ByteBuffer.TAG_SHIFT;
					for (int n = bb.ReadUInt(); n > 0; n--)
						shardTerms.put(bb.ReadInt(s), bb.ReadLong(t));
				} else {
					bb.SkipUnknownFieldOrThrow(t, "Map");
				}
			}
			case TAG_SHARD_RAFT_TERMS -> {
				if ((t & ByteBuffer.TAG_MASK) == ByteBuffer.MAP) {
					int s = (t = bb.ReadByte()) >> ByteBuffer.TAG_SHIFT;
					for (int n = bb.ReadUInt(); n > 0; n--)
						shardRaftTerms.put(bb.ReadInt(s), bb.ReadLong(t));
				} else {
					bb.SkipUnknownFieldOrThrow(t, "Map");
				}
			}
			case TAG_ACTIVE_LEASES -> {
				if ((t & ByteBuffer.TAG_MASK) == ByteBuffer.MAP) {
					int s = (t = bb.ReadByte()) >> ByteBuffer.TAG_SHIFT;
					for (int n = bb.ReadUInt(); n > 0; n--) {
						long key = bb.ReadLong(s);
						if ((t & ByteBuffer.TAG_MASK) == ByteBuffer.BEAN) {
							var r = ActiveLeaseRecord.decodeBean(bb);
							activeLeases.put(key != 0L ? key : r.permissionEpoch(), r);
						} else {
							bb.SkipUnknownFieldOrThrow(t, "Bean");
						}
					}
				} else {
					bb.SkipUnknownFieldOrThrow(t, "Map");
				}
			}
			case TAG_ACTIVE_LEASE_NONCES -> {
				if ((t & ByteBuffer.TAG_MASK) == ByteBuffer.MAP) {
					int s = (t = bb.ReadByte()) >> ByteBuffer.TAG_SHIFT;
					for (int n = bb.ReadUInt(); n > 0; n--)
						activeLeaseNonces.put(bb.ReadLong(s), bb.ReadLong(t));
				} else {
					bb.SkipUnknownFieldOrThrow(t, "Map");
				}
			}
			case TAG_REVOKED_EPOCHS -> {
				if ((t & ByteBuffer.TAG_MASK) == ByteBuffer.LIST) {
					for (int n = bb.ReadTagSize(t = bb.ReadByte()); n > 0; n--)
						revokedEpochs.add(bb.ReadLong(t));
				} else {
					bb.SkipUnknownFieldOrThrow(t, "Collection");
				}
			}
			case TAG_PENDING_FENCE_REVOKE_EPOCHS -> {
				if ((t & ByteBuffer.TAG_MASK) == ByteBuffer.LIST) {
					for (int n = bb.ReadTagSize(t = bb.ReadByte()); n > 0; n--)
						pendingFenceRevokeEpochs.add(bb.ReadLong(t));
				} else {
					bb.SkipUnknownFieldOrThrow(t, "Collection");
				}
			}
			case TAG_QUARANTINED_SHARDS -> {
				if ((t & ByteBuffer.TAG_MASK) == ByteBuffer.LIST) {
					for (int n = bb.ReadTagSize(t = bb.ReadByte()); n > 0; n--)
						quarantinedShards.add(bb.ReadInt(t));
				} else {
					bb.SkipUnknownFieldOrThrow(t, "Collection");
				}
			}
			case TAG_LEASE_DURATION_MS -> leaseDurationMs = bb.ReadInt(t);
			case TAG_RECLAIM_TIMEOUT_MS -> reclaimTimeoutMs = bb.ReadInt(t);
			default -> bb.SkipUnknownField(t);
			}
			id += bb.ReadTagSize(t = bb.ReadByte());
		}
	}

	/** 向后兼容历史裸顺序编码（含无租期字段与带租期字段两个旧子版本）。 */
	private void decodeLegacy(IByteBuffer bb, int modeOrdinal) {
		mode = ControlMode.values()[modeOrdinal];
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
		if (bb.size() > 0) {
			leaseDurationMs = bb.ReadInt();
			reclaimTimeoutMs = bb.size() > 0 ? bb.ReadInt() : 0;
		} else {
			leaseDurationMs = 0;
			reclaimTimeoutMs = 0;
			legacyMissingLeaseTimeouts = true;
		}
	}

	/** 仅用于测试构造旧裸顺序编码的历史数据库记录。 */
	void encodeLegacyForTest(ByteBuffer bb, boolean includeLeaseTimeouts) {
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
		if (includeLeaseTimeouts) {
			bb.WriteInt(leaseDurationMs);
			bb.WriteInt(reclaimTimeoutMs);
		}
	}

	/** 局部解码：仅读取头部与 shardTerms 跳过后续全部集合，降低周期性任期检查的分配与 CPU 开销。 */
	static long decodeShardTerm(IByteBuffer bb, int shardIndex) {
		if (bb.size() == 0)
			return 0L;
		byte first = bb.ReadByte();
		if (first == FORMAT_BEAN_V1) {
			int t = bb.ReadByte();
			int id = bb.ReadTagSize(t);
			while (t != 0 && id < TAG_SHARD_TERMS) {
				bb.SkipUnknownField(t);
				id += bb.ReadTagSize(t = bb.ReadByte());
			}
			if (t != 0 && id == TAG_SHARD_TERMS) {
				if ((t & ByteBuffer.TAG_MASK) == ByteBuffer.MAP) {
					int s = (t = bb.ReadByte()) >> ByteBuffer.TAG_SHIFT;
					for (int n = bb.ReadUInt(); n > 0; n--) {
						int sid = bb.ReadInt(s);
						long term = bb.ReadLong(t);
						if (sid == shardIndex)
							return term;
					}
				} else {
					bb.SkipUnknownFieldOrThrow(t, "Map");
				}
			}
			return 0L;
		}
		int modeOrdinal = first & 0xff;
		if (modeOrdinal >= ControlMode.values().length) {
			throw new IllegalStateException(
					"Unsupported LeaseControlState format header: 0x" + Integer.toHexString(modeOrdinal));
		}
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
