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
import Zeze.Services.LeaseControlPlane.LeaderSnapshot;
import Zeze.Services.LeaseControlPlane.RaftLeaderSnapshot;
import Zeze.Services.LeaseControlPlane.TermPreemptedException;
import Zeze.Transaction.LeaseFence;
import org.jspecify.annotations.Nullable;

/**
 * 范式 D 控制面核心状态机（唯一真源）：
 * 由 {@link DatabaseLeaseControlPlane}（数据库 CAS 持久化）与 {@link InMemoryLeaseControlPlane}（内存锁）共同复用，
 * 避免两套实现各自演进导致一致性规则漂移。
 * <p>
 * 持久化部署级单调 {@code maxFenceSlotCount}，确保切主缩小 {@code FenceSlotCount} 时
 * 吊销、补写与 GC 仍覆盖旧代次曾允许使用的全部槽位（消除跨配置缩槽栅栏逃逸）。
 */
final class LeaseControlState implements Serializable {
	// 控制面保留的最近已吊销代次上限（更早的通过 revokedWatermark 以下一概视为已吊销）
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

	long nextEpoch;
	String topologyHash = "";
	int shardCount;
	long revokedWatermark; // <= 该水位的历史未活跃 epoch 一律视为已吊销，防止集合无限增长
	final Map<Integer, Long> shardTerms = new HashMap<>();
	final Map<Long, ActiveLeaseRecord> activeLeases = new HashMap<>();
	final Set<Long> revokedEpochs = new HashSet<>();
	// 尚未确认全部业务库写完 _ZezeLeaseFence_=REVOKED 墓碑的待落盘吊销集（崩溃恢复时自动补写）
	final Set<Long> pendingFenceRevokeEpochs = new HashSet<>();
	// 各分片仍处于读租约隔离窗口的已吊销代次集合（跨 GCM 崩溃/拓扑变更持久化，防止新主 0ms 跳过隔离放行写锁）
	final Map<Integer, Set<Long>> shardQuarantineEpochs = new HashMap<>();
	// 部署级单调槽位上限：任一历史/当前 GCM 实例曾配置过的最大栅栏槽位数，吊销与补写永不缩小该上界
	int maxFenceSlotCount;
	// 当前是否处于 Raft GCM 模式（用于检测 Raft↔Non-Raft 混部与往返迁移，确保双向任期驱逐与全分片隔离）
	boolean raftModeActive;
	// 各 Raft 分片在控制面已登记的最高单调 Raft 任期，阻断停顿旧 Raft 主晚到覆盖新主 shardTerms
	final Map<Integer, Long> shardRaftTerms = new HashMap<>();
	// 活跃代次的调用方唯一分配 nonce（epoch -> nonce），仅用于同进程锁内模糊提交精确归属识别，移除活跃代次时同步清理
	final Map<Long, Long> activeLeaseNonces = new HashMap<>();

	int effectiveSlots(int requestedMaxSlots) {
		int req = requestedMaxSlots > 0 ? requestedMaxSlots : LeaseFence.DEFAULT_SLOT_COUNT;
		return Math.max(maxFenceSlotCount, req);
	}

	void recordSlotCount(int requestedMaxSlots) {
		int normalized = requestedMaxSlots > 0 ? requestedMaxSlots : LeaseFence.DEFAULT_SLOT_COUNT;
		if (normalized > maxFenceSlotCount)
			maxFenceSlotCount = normalized;
	}

	private void addQuarantineEpoch(int targetShard, long epoch) {
		if (epoch > 0)
			shardQuarantineEpochs.computeIfAbsent(targetShard, __ -> new HashSet<>()).add(epoch);
	}

	private void addQuarantineEpochAllShards(int count, int fallbackShard, long epoch) {
		if (epoch <= 0)
			return;
		int n = Math.max(count, 1);
		for (int s = 0; s < n; s++)
			addQuarantineEpoch(s, epoch);
		addQuarantineEpoch(fallbackShard, epoch);
	}

	void requireTerm(int shardIndex, long expectedGcmTerm, String op) {
		long curTerm = shardTerms.getOrDefault(shardIndex, 0L);
		if (expectedGcmTerm <= 0L || curTerm != expectedGcmTerm) {
			throw new TermPreemptedException("GCM term preempted on " + op + ": shard=" + shardIndex
					+ ", expected=" + expectedGcmTerm + ", current=" + curTerm);
		}
	}

	long currentTerm(int shardIndex) {
		return shardTerms.getOrDefault(shardIndex, 0L);
	}

	long minActiveEpoch() {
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

	ElectOutcome electLeader(int shardIndex, String newTopologyHash, int newShardCount, int maxSlots) {
		validateShardIndexRange(shardIndex, newShardCount);
		recordSlotCount(maxSlots);
		long newTerm = shardTerms.getOrDefault(shardIndex, 0L) + 1L;
		shardTerms.put(shardIndex, newTerm);

		// Raft GCM 切换到 Non-Raft（无论历史是否曾有过同 topologyHash 的 Non-Raft 运行）一律视为拓扑变更，
		// 同步递增全部已知分片任期驱逐残留 Raft 主，并将全部遗留活跃租约广播隔离至新拓扑全分片！
		boolean fromRaft = raftModeActive;
		raftModeActive = false;
		if (fromRaft)
			shardRaftTerms.clear();
		boolean topologyChanged = fromRaft
				|| (!topologyHash.isEmpty()
				&& (!topologyHash.equals(newTopologyHash) || shardCount != newShardCount))
				|| (topologyHash.isEmpty() && (!activeLeases.isEmpty() || !shardQuarantineEpochs.isEmpty()));
		if (topologyChanged) {
			// 扩缩容/拓扑变更：同步递增所有已知分片任期，强迫旧环残留分片立即自检退位，杜绝双环脑裂；
			// 并将旧拓扑下残留的所有未关闭活跃租约及已处于隔离期的旧代次一律广播至新拓扑全分片读租约隔离。
			for (var sid : new ArrayList<>(shardTerms.keySet())) {
				if (sid != shardIndex)
					shardTerms.merge(sid, 1L, Long::sum);
			}
			var inheritedQuarantine = new HashSet<Long>();
			for (var eps : shardQuarantineEpochs.values())
				inheritedQuarantine.addAll(eps);
			shardQuarantineEpochs.clear();
			for (long ep : inheritedQuarantine)
				addQuarantineEpochAllShards(newShardCount, shardIndex, ep);
			for (var ep : new ArrayList<>(activeLeases.keySet())) {
				activeLeases.remove(ep);
				activeLeaseNonces.remove(ep);
				revokedEpochs.add(ep);
				pendingFenceRevokeEpochs.add(ep);
				addQuarantineEpochAllShards(newShardCount, shardIndex, ep);
			}
		} else if (newShardCount > 0) {
			// 防御性清理任何 shardIndex >= shardCount 的残留活跃租约与已隔离代次，并全部传播给存活分片保留读租约隔离期
			for (var it = activeLeases.entrySet().iterator(); it.hasNext(); ) {
				var e = it.next();
				if (e.getValue().shardIndex() >= newShardCount) {
					it.remove();
					activeLeaseNonces.remove(e.getKey());
					revokedEpochs.add(e.getKey());
					pendingFenceRevokeEpochs.add(e.getKey());
					addQuarantineEpochAllShards(newShardCount, shardIndex, e.getKey());
				}
			}
			var orphanQuarantine = new HashSet<Long>();
			for (var it = shardQuarantineEpochs.entrySet().iterator(); it.hasNext(); ) {
				var e = it.next();
				if (e.getKey() >= newShardCount) {
					orphanQuarantine.addAll(e.getValue());
					it.remove();
				}
			}
			for (long ep : orphanQuarantine)
				addQuarantineEpochAllShards(newShardCount, shardIndex, ep);
		}

		// 若同 (shardIndex, serverId) 存在多条活跃租约（如旧主在异步吊销落盘前崩溃），仅保留最新 epoch，
		// 将更旧 epoch 标为 REVOKED + pendingFenceRevokeEpochs + 读租约隔离，防止 RECLAIM 误接受旧代次或 0ms 放行写锁。
		var latestByServer = new HashMap<Integer, Long>();
		for (var r : activeLeases.values()) {
			if (r.shardIndex() == shardIndex)
				latestByServer.merge(r.serverId(), r.permissionEpoch(), Math::max);
		}
		for (var it = activeLeases.entrySet().iterator(); it.hasNext(); ) {
			var e = it.next();
			var r = e.getValue();
			if (r.shardIndex() == shardIndex) {
				Long latest = latestByServer.get(r.serverId());
				if (latest != null && r.permissionEpoch() < latest) {
					it.remove();
					activeLeaseNonces.remove(r.permissionEpoch());
					if (r.permissionEpoch() > revokedWatermark)
						revokedEpochs.add(r.permissionEpoch());
					pendingFenceRevokeEpochs.add(r.permissionEpoch());
					addQuarantineEpoch(shardIndex, r.permissionEpoch());
				}
			}
		}

		topologyHash = newTopologyHash;
		shardCount = newShardCount;
		if (newShardCount > 0)
			shardQuarantineEpochs.keySet().removeIf(sid -> sid >= newShardCount);

		trimRevokedIfNeeded();

		var shardActive = new ArrayList<ActiveLeaseRecord>();
		for (var r : activeLeases.values()) {
			if (r.shardIndex() == shardIndex)
				shardActive.add(r);
		}
		var revokedCopy = Set.copyOf(revokedEpochs);
		var pendingCopy = List.copyOf(pendingFenceRevokeEpochs);
		var quarantineCopy = Set.copyOf(shardQuarantineEpochs.getOrDefault(shardIndex, Set.of()));
		return new ElectOutcome(
				new LeaderSnapshot(newTerm, topologyHash, shardCount,
						List.copyOf(shardActive), revokedCopy, revokedWatermark, quarantineCopy),
				pendingCopy,
				effectiveSlots(maxSlots));
	}

	RaftElectOutcome electRaftLeader(int shardIndex, long raftTerm, int maxSlots) {
		if (shardIndex < 0)
			throw new IllegalArgumentException("LeaseControlState electRaftLeader shardIndex (" + shardIndex + ") must be >= 0");
		recordSlotCount(maxSlots);
		boolean revokedLegacyNonRaft = false;
		if (!raftModeActive) {
			boolean fromNonRaft = !topologyHash.isEmpty() || shardCount > 0;
			// 从 Non-Raft 切入 Raft：递增全部已知 Non-Raft 分片任期强制其退位，清空 topologyHash/shardCount，
			// 并将全部遗留 Non-Raft 活跃租约移入 revokedEpochs + pendingFenceRevokeEpochs 立即落盘封禁，防空锁表 Raft 0ms 放权写写脑裂！
			for (var sid : new ArrayList<>(shardTerms.keySet())) {
				if (sid != shardIndex)
					shardTerms.merge(sid, 1L, Long::sum);
			}
			if (fromNonRaft) {
				if (!activeLeases.isEmpty()) {
					revokedLegacyNonRaft = true;
					for (var ep : new ArrayList<>(activeLeases.keySet())) {
						activeLeases.remove(ep);
						activeLeaseNonces.remove(ep);
						if (ep > revokedWatermark)
							revokedEpochs.add(ep);
						pendingFenceRevokeEpochs.add(ep);
					}
				}
				shardQuarantineEpochs.clear();
			}
			topologyHash = "";
			shardCount = 0;
			raftModeActive = true;
			shardRaftTerms.clear();
		}

		long newTerm;
		if (raftTerm > 0L) {
			long curRaftTerm = shardRaftTerms.getOrDefault(shardIndex, 0L);
			if (raftTerm < curRaftTerm) {
				throw new TermPreemptedException("Raft leader term stale on electRaftLeader: shard=" + shardIndex
						+ ", requested=" + raftTerm + ", current=" + curRaftTerm);
			}
			long existingControlTerm = shardTerms.getOrDefault(shardIndex, 0L);
			if (raftTerm == curRaftTerm && existingControlTerm > 0L) {
				// 同一 Raft 任期幂等重入：不递增 shardTerms，防止同任期重试自我抢占
				newTerm = existingControlTerm;
			} else {
				shardRaftTerms.put(shardIndex, raftTerm);
				newTerm = existingControlTerm + 1L;
				shardTerms.put(shardIndex, newTerm);
			}
		} else {
			newTerm = shardTerms.getOrDefault(shardIndex, 0L) + 1L;
			shardTerms.put(shardIndex, newTerm);
		}
		trimRevokedIfNeeded();
		var shardActive = listShardActiveLeases(shardIndex);
		var pendingCopy = List.copyOf(pendingFenceRevokeEpochs);
		return new RaftElectOutcome(
				new RaftLeaderSnapshot(newTerm, shardActive, revokedWatermark, revokedLegacyNonRaft),
				pendingCopy,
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

	long allocateEpoch(int shardIndex, long expectedGcmTerm, boolean checkTerm,
					   int serverId, long instanceId, int maxSlots) {
		return allocateEpoch(shardIndex, expectedGcmTerm, checkTerm, serverId, instanceId, maxSlots, 0L);
	}

	long allocateEpoch(int shardIndex, long expectedGcmTerm, boolean checkTerm,
					   int serverId, long instanceId, int maxSlots, long allocNonce) {
		if (shardIndex < 0)
			throw new IllegalArgumentException(
					"LeaseControlState allocateEpoch shardIndex (" + shardIndex + ") must be >= 0");
		// 缩容后旧分片必须先经 requireTerm 收到 TermPreemptedException 触发 markDeposed，不可先抛 IAE 逃逸退位；
		// 且 Raft 模式不维护 Non-Raft shardCount，不得被历史 Non-Raft shardCount 拦截。
		if (checkTerm) {
			requireTerm(shardIndex, expectedGcmTerm, "allocate");
			if (!raftModeActive && shardCount > 0 && shardIndex >= shardCount)
				throw new IllegalArgumentException(
						"LeaseControlState allocateEpoch shardIndex (" + shardIndex + ") out of range for shardCount=" + shardCount);
		}
		recordSlotCount(maxSlots);
		long term = checkTerm ? expectedGcmTerm : shardTerms.getOrDefault(shardIndex, 0L);
		long epoch = ++nextEpoch;
		activeLeases.put(epoch, new ActiveLeaseRecord(epoch, serverId, instanceId, shardIndex, term));
		if (allocNonce != 0L)
			activeLeaseNonces.put(epoch, allocNonce);
		return epoch;
	}

	int markRevoked(int shardIndex, long expectedGcmTerm, boolean checkTerm,
					long permissionEpoch, int maxSlots, boolean keepQuarantine) {
		if (keepQuarantine && shardIndex < 0)
			throw new IllegalArgumentException(
					"LeaseControlState markRevoked quarantine shardIndex (" + shardIndex + ") must be >= 0");
		if (checkTerm) {
			requireTerm(shardIndex, expectedGcmTerm, "revoke");
			if (keepQuarantine && !raftModeActive && shardCount > 0 && shardIndex >= shardCount)
				throw new IllegalArgumentException(
						"LeaseControlState markRevoked quarantine shardIndex (" + shardIndex + ") out of range for shardCount=" + shardCount);
		}
		recordSlotCount(maxSlots);
		activeLeases.remove(permissionEpoch);
		activeLeaseNonces.remove(permissionEpoch);
		if (permissionEpoch > revokedWatermark)
			revokedEpochs.add(permissionEpoch);
		pendingFenceRevokeEpochs.add(permissionEpoch);
		if (keepQuarantine && shardIndex >= 0)
			addQuarantineEpoch(shardIndex, permissionEpoch);
		trimRevokedIfNeeded();
		return effectiveSlots(maxSlots);
	}

	void clearQuarantine(int shardIndex, long expectedGcmTerm, Collection<Long> epochs) {
		requireTerm(shardIndex, expectedGcmTerm, "clearQuarantine");
		var set = shardQuarantineEpochs.get(shardIndex);
		if (set != null) {
			set.removeAll(epochs);
			if (set.isEmpty())
				shardQuarantineEpochs.remove(shardIndex);
		}
	}

	void clearPendingFenceRevokes(Collection<Long> epochs) {
		pendingFenceRevokeEpochs.removeAll(epochs);
	}

	void markClosedCleanly(int shardIndex, long expectedGcmTerm, boolean checkTerm,
						   Collection<Long> permissionEpochs) {
		if (checkTerm)
			requireTerm(shardIndex, expectedGcmTerm, "cleanClose");
		for (long ep : permissionEpochs) {
			if (ep > 0) {
				activeLeases.remove(ep);
				activeLeaseNonces.remove(ep);
			}
		}
	}

	void markClosedCleanly(int shardIndex, long expectedGcmTerm, boolean checkTerm, long permissionEpoch) {
		if (checkTerm)
			requireTerm(shardIndex, expectedGcmTerm, "cleanClose");
		if (permissionEpoch > 0) {
			activeLeases.remove(permissionEpoch);
			activeLeaseNonces.remove(permissionEpoch);
		}
	}

	boolean isRevoked(long epoch) {
		if (activeLeases.containsKey(epoch))
			return false;
		// 凡已分配（<= nextEpoch）且不在 activeLeases 的代次均为已结束或已吊销，严禁被任何路径复活
		return epoch <= nextEpoch || epoch <= revokedWatermark
				|| revokedEpochs.contains(epoch) || pendingFenceRevokeEpochs.contains(epoch);
	}

	GcPlan planGc(int shardIndex, long expectedGcmTerm, boolean checkTerm, int maxSlots) {
		if (checkTerm)
			requireTerm(shardIndex, expectedGcmTerm, "GC");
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
		// 与 planGc 保持同一核心不变量：revokedWatermark 必须严格小于 min(activeLeases ∪ pendingFenceRevokeEpochs)
		long cutoff = minActive == Long.MAX_VALUE ? nextEpoch + 1 : minActive;
		for (long pending : pendingFenceRevokeEpochs)
			cutoff = Math.min(cutoff, pending);
		long newWatermark = cutoff <= 1 ? 0L : cutoff - 1;
		advanceWatermark(newWatermark);
		// 若长存活 GS 钉死 minActive 导致 revokedEpochs 仍超上限，保留最近 MAX_RETAINED_REVOKED_EPOCHS 条
		// 及全部 pendingFenceRevokeEpochs；其余已落墓碑的历史代次既不在 activeLeases 中也已被 DB 墓碑封堵。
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
		bb.WriteLong(nextEpoch);
		bb.WriteString(topologyHash);
		bb.WriteInt(shardCount);
		bb.WriteLong(revokedWatermark);
		bb.WriteUInt(shardTerms.size());
		for (var e : shardTerms.entrySet()) {
			bb.WriteInt(e.getKey());
			bb.WriteLong(e.getValue());
		}
		bb.WriteUInt(activeLeases.size());
		for (var r : activeLeases.values())
			r.encode(bb);
		bb.WriteUInt(revokedEpochs.size());
		for (var ep : revokedEpochs)
			bb.WriteLong(ep);
		bb.WriteUInt(pendingFenceRevokeEpochs.size());
		for (var ep : pendingFenceRevokeEpochs)
			bb.WriteLong(ep);
		bb.WriteUInt(shardQuarantineEpochs.size());
		for (var e : shardQuarantineEpochs.entrySet()) {
			bb.WriteInt(e.getKey());
			bb.WriteUInt(e.getValue().size());
			for (var ep : e.getValue())
				bb.WriteLong(ep);
		}
		bb.WriteInt(maxFenceSlotCount);
		bb.WriteBool(raftModeActive);
		bb.WriteUInt(shardRaftTerms.size());
		for (var e : shardRaftTerms.entrySet()) {
			bb.WriteInt(e.getKey());
			bb.WriteLong(e.getValue());
		}
		bb.WriteUInt(activeLeaseNonces.size());
		for (var e : activeLeaseNonces.entrySet()) {
			bb.WriteLong(e.getKey());
			bb.WriteLong8(e.getValue());
		}
	}

	@Override
	public void decode(IByteBuffer bb) {
		nextEpoch = bb.ReadLong();
		topologyHash = bb.ReadString();
		shardCount = bb.ReadInt();
		revokedWatermark = bb.ReadLong();
		int termCount = bb.ReadUInt();
		for (int i = 0; i < termCount; i++)
			shardTerms.put(bb.ReadInt(), bb.ReadLong());
		int activeCount = bb.ReadUInt();
		for (int i = 0; i < activeCount; i++) {
			var r = ActiveLeaseRecord.decodeRecord(bb);
			activeLeases.put(r.permissionEpoch(), r);
		}
		int revokedCount = bb.ReadUInt();
		for (int i = 0; i < revokedCount; i++)
			revokedEpochs.add(bb.ReadLong());
		if (!bb.isEmpty()) {
			int pendingCount = bb.ReadUInt();
			for (int i = 0; i < pendingCount; i++)
				pendingFenceRevokeEpochs.add(bb.ReadLong());
		}
		if (!bb.isEmpty()) {
			int qShardCount = bb.ReadUInt();
			for (int i = 0; i < qShardCount; i++) {
				int sid = bb.ReadInt();
				int epCount = bb.ReadUInt();
				var set = new HashSet<Long>(Math.max(4, epCount * 2));
				for (int j = 0; j < epCount; j++)
					set.add(bb.ReadLong());
				if (!set.isEmpty())
					shardQuarantineEpochs.put(sid, set);
			}
		}
		if (!bb.isEmpty()) {
			maxFenceSlotCount = Math.max(0, bb.ReadInt());
		} else if (nextEpoch > 0 || !activeLeases.isEmpty() || !pendingFenceRevokeEpochs.isEmpty()) {
			// 兼容旧版持久化控制面（无 maxFenceSlotCount 尾部字段）：非空历史部署至少按默认槽位上限吊销，防升级同时缩槽漏封
			maxFenceSlotCount = LeaseFence.DEFAULT_SLOT_COUNT;
		}
		if (!bb.isEmpty())
			raftModeActive = bb.ReadBool();
		if (!bb.isEmpty()) {
			int rtCount = bb.ReadUInt();
			for (int i = 0; i < rtCount; i++)
				shardRaftTerms.put(bb.ReadInt(), bb.ReadLong());
		}
		if (!bb.isEmpty()) {
			int nonceCount = bb.ReadUInt();
			for (int i = 0; i < nonceCount; i++)
				activeLeaseNonces.put(bb.ReadLong(), bb.ReadLong8());
		}
	}

	/** 局部解码：仅读取头部与 shardTerms 跳过后续全部集合，降低周期性任期检查的分配与 CPU 开销。 */
	static long decodeShardTerm(IByteBuffer bb, int shardIndex) {
		bb.ReadLong(); // nextEpoch
		bb.SkipBytes(); // topologyHash
		bb.ReadInt(); // shardCount
		bb.ReadLong(); // revokedWatermark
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
