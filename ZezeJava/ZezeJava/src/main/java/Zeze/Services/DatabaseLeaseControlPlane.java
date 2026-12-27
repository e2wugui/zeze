package Zeze.Services;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.locks.ReentrantLock;
import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import Zeze.Serialize.Serializable;
import Zeze.Transaction.Database;
import Zeze.Transaction.LeaseFence;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

/**
 * 基于共享业务库的 {@link LeaseControlPlane} 实现（范式 D · D-Direct）：
 * <ul>
 *     <li>控制面元数据通过主业务库 {@link Database.Operates#saveDataWithSameVersion} 做乐观 CAS 持久化，
 *     天然兼容 Memory / MySQL / PostgreSQL / SqlServer / TiKV(distTxn) / MongoDB / Dbh2，零独立 Raft 运维；</li>
 *     <li>首次建键先写入幂等空哨兵（version=0）再重读，消除各后端首插不递增版本导致的并发 CAS 丢失更新风险；</li>
 *     <li>持久化 {@code pendingFenceRevokeEpochs} 集合：即使拓扑变更或吊销中途崩溃，新主选举时也会自动补齐全部未完成墓碑；</li>
 *     <li>仅在低频控制路径（启动/切主、Login、吊销、NormalClose、后台 GC）访问数据库，热路径 0 DB I/O。</li>
 * </ul>
 */
public final class DatabaseLeaseControlPlane implements LeaseControlPlane {
	private static final Logger logger = LogManager.getLogger(DatabaseLeaseControlPlane.class);
	private static final int MAX_CAS_ATTEMPTS = 128;
	// 控制面保留的最近已吊销代次上限（更早的通过 revokedWatermark 以下一概视为已吊销）
	private static final int MAX_RETAINED_REVOKED_EPOCHS = 4096;
	// 单台超长寿 GS 钉死 minActiveEpoch 超过该代次跨度时打印运维告警
	private static final long FENCE_GC_LAG_WARN_EPOCHS = 2000L;

	private final Database primaryDatabase;
	private final List<Database> fenceDatabases;
	// 进程内每部署局部锁，消除同 JVM 多分片/多 GS 启动时的无谓 DB CAS 冲突。
	private final ConcurrentHashMap<String, ReentrantLock> localDeploymentLocks = new ConcurrentHashMap<>();

	public DatabaseLeaseControlPlane(Database primaryDatabase, Collection<Database> allDatabases) {
		this.primaryDatabase = primaryDatabase;
		if (primaryDatabase.getDirectOperates() instanceof Database.NullOperates) {
			throw new IllegalStateException(
					"Primary database for LeaseControlPlane has DisableOperates=true (NullOperates): "
							+ primaryDatabase.getClass().getSimpleName() + " url=" + primaryDatabase.getDatabaseUrl());
		}
		if (!primaryDatabase.isLocalSingleProcess() && !primaryDatabase.supportsLeaseFence()) {
			throw new IllegalStateException(
					"Primary database does not support Paradigm-D lease fence: "
							+ primaryDatabase.getClass().getSimpleName() + " url=" + primaryDatabase.getDatabaseUrl());
		}
		var list = new ArrayList<Database>();
		for (var db : allDatabases) {
			if (db.isLocalSingleProcess())
				continue;
			if (!db.supportsLeaseFence()) {
				throw new IllegalStateException(
						"Database backend does not support Paradigm-D lease fence (e.g. TiKV Raw / Redis): "
								+ db.getClass().getSimpleName() + " url=" + db.getDatabaseUrl());
			}
			db.ensureLeaseFenceTable();
			list.add(db);
		}
		if (list.isEmpty() && !primaryDatabase.isLocalSingleProcess()) {
			primaryDatabase.ensureLeaseFenceTable();
			list.add(primaryDatabase);
		}
		if (primaryDatabase.getConf().getDatabaseType() == Zeze.Config.DbType.Memory) {
			for (var db : list) {
				if (db.getConf().getDatabaseType() != Zeze.Config.DbType.Memory) {
					throw new IllegalStateException(
							"LeaseControlPlane refuses Memory primaryDatabase alongside persistent fence database: "
									+ db.getClass().getSimpleName() + " url=" + db.getDatabaseUrl());
				}
			}
		}
		this.fenceDatabases = List.copyOf(list);
	}

	private static ByteBuffer controlKey(String deploymentId) {
		var raw = ("Zeze.LeaseControlPlane.v1." + deploymentId).getBytes(StandardCharsets.UTF_8);
		return ByteBuffer.Wrap(raw);
	}

	private static final class ControlData implements Serializable {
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

		void addQuarantineEpoch(int targetShard, long epoch) {
			if (epoch > 0)
				shardQuarantineEpochs.computeIfAbsent(targetShard, __ -> new HashSet<>()).add(epoch);
		}

		void addQuarantineEpochAllShards(int count, int fallbackShard, long epoch) {
			if (epoch <= 0)
				return;
			int n = Math.max(count, 1);
			for (int s = 0; s < n; s++)
				addQuarantineEpoch(s, epoch);
			addQuarantineEpoch(fallbackShard, epoch);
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
		}

		long minActiveEpoch() {
			long minActive = Long.MAX_VALUE;
			for (var ep : activeLeases.keySet())
				minActive = Math.min(minActive, ep);
			return minActive;
		}

		void trimRevokedIfNeeded() {
			if (revokedEpochs.size() <= MAX_RETAINED_REVOKED_EPOCHS)
				return;
			long minActive = minActiveEpoch();
			long newWatermark = minActive == Long.MAX_VALUE ? nextEpoch : minActive - 1;
			if (newWatermark > revokedWatermark) {
				revokedWatermark = newWatermark;
				revokedEpochs.removeIf(ep -> ep <= revokedWatermark);
			}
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

		boolean isRevoked(long epoch) {
			if (activeLeases.containsKey(epoch))
				return false;
			// 凡已分配（<= nextEpoch）且不在 activeLeases 的代次均为已结束或已吊销，严禁被任何路径复活
			return epoch <= nextEpoch || epoch <= revokedWatermark
					|| revokedEpochs.contains(epoch) || pendingFenceRevokeEpochs.contains(epoch);
		}
	}

	@FunctionalInterface
	private interface StateMutator<R> {
		R mutate(ControlData state);
	}

	private <R> R updateControl(String deploymentId, StateMutator<R> mutator) {
		var ops = primaryDatabase.requireDirectOperates();
		var key = controlKey(deploymentId);
		var localLock = localDeploymentLocks.computeIfAbsent(deploymentId, __ -> new ReentrantLock());
		localLock.lock();
		try {
			for (int attempt = 0; attempt < MAX_CAS_ATTEMPTS; attempt++) {
				var existing = ops.getDataWithVersion(key);
				if (existing == null || existing.data == null || existing.data.isEmpty()) {
					// 首次建键先写入幂等空哨兵（version=0）并立即重读：
					// 防止各后端首插存 version=0 导致并发写入者双双命中 version=0 覆盖丢失更新（双主同 term 脑裂）。
					var sentinel = ByteBuffer.Allocate(64);
					new ControlData().encode(sentinel);
					ops.saveDataWithSameVersion(key, sentinel, 0L);
					backoffCas(attempt);
					continue;
				}
				var state = new ControlData();
				state.decode(ByteBuffer.Wrap(existing.data.CopyIf()));
				long expectedVersion = existing.version;
				R result = mutator.mutate(state);
				state.trimRevokedIfNeeded();
				var encoded = ByteBuffer.Allocate(256);
				state.encode(encoded);
				var saved = ops.saveDataWithSameVersion(key, encoded, expectedVersion);
				if (saved != null && Boolean.TRUE.equals(saved.getValue()))
					return result;
				backoffCas(attempt);
			}
			throw new IllegalStateException("LeaseControlPlane CAS exhausted for deployment=" + deploymentId);
		} finally {
			localLock.unlock();
		}
	}

	private static void backoffCas(int attempt) {
		if (attempt < 4) {
			Thread.yield();
			return;
		}
		long sleepMs = Math.min(50L, 1L << Math.min(5, attempt - 3));
		long jitterMs = ThreadLocalRandom.current().nextLong(1L, sleepMs + 1L);
		try {
			Thread.sleep(jitterMs);
		} catch (InterruptedException ie) {
			Thread.currentThread().interrupt();
		}
	}

	private ControlData readControl(String deploymentId) {
		var ops = primaryDatabase.requireDirectOperates();
		var existing = ops.getDataWithVersion(controlKey(deploymentId));
		var state = new ControlData();
		if (existing != null && existing.data != null && !existing.data.isEmpty())
			state.decode(ByteBuffer.Wrap(existing.data.CopyIf()));
		return state;
	}

	@Override
	public LeaderSnapshot electLeaderAndBumpTerm(String deploymentId, int shardIndex,
												 String topologyHash, int shardCount, int maxSlots) {
		record ElectResult(LeaderSnapshot snapshot, List<Long> pendingToRevoke) {
		}
		var res = updateControl(deploymentId, state -> {
			long newTerm = state.shardTerms.getOrDefault(shardIndex, 0L) + 1L;
			state.shardTerms.put(shardIndex, newTerm);

			boolean topologyChanged = !state.topologyHash.isEmpty()
					&& (!state.topologyHash.equals(topologyHash) || state.shardCount != shardCount);
			if (topologyChanged) {
				// 扩缩容/拓扑变更：同步递增所有已知分片任期，强迫旧环残留分片立即自检退位，杜绝双环脑裂；
				// 并将旧拓扑下残留的所有未关闭活跃租约及已处于隔离期的旧代次一律广播至新拓扑全分片读租约隔离。
				for (var sid : new ArrayList<>(state.shardTerms.keySet())) {
					if (sid != shardIndex)
						state.shardTerms.merge(sid, 1L, Long::sum);
				}
				var inheritedQuarantine = new HashSet<Long>();
				for (var eps : state.shardQuarantineEpochs.values())
					inheritedQuarantine.addAll(eps);
				state.shardQuarantineEpochs.clear();
				for (long ep : inheritedQuarantine)
					state.addQuarantineEpochAllShards(shardCount, shardIndex, ep);
				for (var ep : new ArrayList<>(state.activeLeases.keySet())) {
					state.activeLeases.remove(ep);
					state.revokedEpochs.add(ep);
					state.pendingFenceRevokeEpochs.add(ep);
					state.addQuarantineEpochAllShards(shardCount, shardIndex, ep);
				}
			} else if (shardCount > 0) {
				// 防御性清理任何 shardIndex >= shardCount 的残留活跃租约与已隔离代次，并全部传播给存活分片保留读租约隔离期
				for (var it = state.activeLeases.entrySet().iterator(); it.hasNext(); ) {
					var e = it.next();
					if (e.getValue().shardIndex() >= shardCount) {
						it.remove();
						state.revokedEpochs.add(e.getKey());
						state.pendingFenceRevokeEpochs.add(e.getKey());
						state.addQuarantineEpochAllShards(shardCount, shardIndex, e.getKey());
					}
				}
				var orphanQuarantine = new HashSet<Long>();
				for (var it = state.shardQuarantineEpochs.entrySet().iterator(); it.hasNext(); ) {
					var e = it.next();
					if (e.getKey() >= shardCount) {
						orphanQuarantine.addAll(e.getValue());
						it.remove();
					}
				}
				for (long ep : orphanQuarantine)
					state.addQuarantineEpochAllShards(shardCount, shardIndex, ep);
			}
			// 若同 (shardIndex, serverId) 存在多条活跃租约（如旧主在异步吊销落盘前崩溃），仅保留最新 epoch，
			// 将更旧 epoch 标为 REVOKED + pendingFenceRevokeEpochs + 读租约隔离，防止 RECLAIM 误接受旧代次或 0ms 放行写锁。
			var latestByServer = new HashMap<Integer, Long>();
			for (var r : state.activeLeases.values()) {
				if (r.shardIndex() == shardIndex) {
					latestByServer.merge(r.serverId(), r.permissionEpoch(), Math::max);
				}
			}
			for (var it = state.activeLeases.entrySet().iterator(); it.hasNext(); ) {
				var e = it.next();
				var r = e.getValue();
				if (r.shardIndex() == shardIndex) {
					Long latest = latestByServer.get(r.serverId());
					if (latest != null && r.permissionEpoch() < latest) {
						it.remove();
						if (r.permissionEpoch() > state.revokedWatermark)
							state.revokedEpochs.add(r.permissionEpoch());
						state.pendingFenceRevokeEpochs.add(r.permissionEpoch());
						state.addQuarantineEpoch(shardIndex, r.permissionEpoch());
					}
				}
			}
			state.topologyHash = topologyHash;
			state.shardCount = shardCount;
			if (shardCount > 0)
				state.shardQuarantineEpochs.keySet().removeIf(sid -> sid >= shardCount);

			var shardActive = new ArrayList<ActiveLeaseRecord>();
			for (var r : state.activeLeases.values()) {
				if (r.shardIndex() == shardIndex)
					shardActive.add(r);
			}
			var revokedCopy = Set.copyOf(state.revokedEpochs);
			var pendingCopy = List.copyOf(state.pendingFenceRevokeEpochs);
			var quarantineCopy = Set.copyOf(state.shardQuarantineEpochs.getOrDefault(shardIndex, Set.of()));
			return new ElectResult(
					new LeaderSnapshot(newTerm, state.topologyHash, state.shardCount,
							List.copyOf(shardActive), revokedCopy, state.revokedWatermark, quarantineCopy),
					pendingCopy);
		});

		// D-Direct：排空所有尚未完成落库墓碑的待吊销代次（含上次拓扑变更/吊销崩溃残留）
		if (!res.pendingToRevoke().isEmpty()) {
			var completed = new ArrayList<Long>(res.pendingToRevoke().size());
			for (long ep : res.pendingToRevoke()) {
				revokeInAllFenceDatabases(deploymentId, ep, maxSlots);
				completed.add(ep);
			}
			clearPendingFenceRevokes(deploymentId, completed);
		}
		return res.snapshot();
	}

	@Override
	public long allocateEpochAndRegisterLease(String deploymentId, int shardIndex, long expectedGcmTerm,
											  int serverId, long instanceId) {
		return updateControl(deploymentId, state -> {
			long curTerm = state.shardTerms.getOrDefault(shardIndex, 0L);
			if (curTerm != expectedGcmTerm) {
				throw new TermPreemptedException("GCM term preempted: shard=" + shardIndex
						+ ", expected=" + expectedGcmTerm + ", current=" + curTerm);
			}
			long epoch = ++state.nextEpoch;
			var rec = new ActiveLeaseRecord(epoch, serverId, instanceId, shardIndex, expectedGcmTerm);
			state.activeLeases.put(epoch, rec);
			return epoch;
		});
	}

	@Override
	public long allocateEpochWithoutTermCheck(String deploymentId, int shardIndex, int serverId, long instanceId) {
		return updateControl(deploymentId, state -> {
			long epoch = ++state.nextEpoch;
			long curTerm = state.shardTerms.getOrDefault(shardIndex, 0L);
			var rec = new ActiveLeaseRecord(epoch, serverId, instanceId, shardIndex, curTerm);
			state.activeLeases.put(epoch, rec);
			return epoch;
		});
	}

	@Override
	public void markLeaseRevokedAndFence(String deploymentId, long permissionEpoch, int maxSlots) {
		markLeaseRevokedAndFenceInternal(deploymentId, -1, 0L, false, permissionEpoch, maxSlots, false);
	}

	@Override
	public void markLeaseRevokedAndFence(String deploymentId, int shardIndex, long expectedGcmTerm,
										 long permissionEpoch, int maxSlots) {
		markLeaseRevokedAndFenceInternal(deploymentId, shardIndex, expectedGcmTerm, true, permissionEpoch, maxSlots, false);
	}

	@Override
	public void markLeaseRevokedAndFence(String deploymentId, int shardIndex, long expectedGcmTerm,
										 long permissionEpoch, int maxSlots, boolean keepQuarantine) {
		markLeaseRevokedAndFenceInternal(deploymentId, shardIndex, expectedGcmTerm, true, permissionEpoch, maxSlots, keepQuarantine);
	}

	private void markLeaseRevokedAndFenceInternal(String deploymentId, int shardIndex, long expectedGcmTerm,
												  boolean checkTerm, long permissionEpoch, int maxSlots,
												  boolean keepQuarantine) {
		if (permissionEpoch <= 0)
			return;
		// 1. 先在控制面持久化 REVOKED + pendingFenceRevokeEpochs（非 Raft 同步校验 gcmTerm 严防旧主反向吊销新主活跃会话）。
		updateControl(deploymentId, state -> {
			if (checkTerm) {
				long curTerm = state.shardTerms.getOrDefault(shardIndex, 0L);
				if (curTerm != expectedGcmTerm) {
					throw new TermPreemptedException("GCM term preempted on revoke: shard=" + shardIndex
							+ ", expected=" + expectedGcmTerm + ", current=" + curTerm);
				}
			}
			state.activeLeases.remove(permissionEpoch);
			if (permissionEpoch > state.revokedWatermark)
				state.revokedEpochs.add(permissionEpoch);
			state.pendingFenceRevokeEpochs.add(permissionEpoch);
			if (keepQuarantine && shardIndex >= 0)
				state.addQuarantineEpoch(shardIndex, permissionEpoch);
			return null;
		});
		// 2. D-Direct：向全部持久化业务库写入全槽位 REVOKED 墓碑。
		revokeInAllFenceDatabases(deploymentId, permissionEpoch, maxSlots);
		// 3. 全部库墓碑落盘成功后移除待补写标记。
		clearPendingFenceRevokes(deploymentId, List.of(permissionEpoch));
	}

	@Override
	public void clearQuarantineEpochs(String deploymentId, int shardIndex, long expectedGcmTerm,
									  Collection<Long> epochs) {
		if (epochs.isEmpty())
			return;
		updateControl(deploymentId, state -> {
			long curTerm = state.shardTerms.getOrDefault(shardIndex, 0L);
			if (curTerm != expectedGcmTerm) {
				throw new TermPreemptedException("GCM term preempted on clearQuarantine: shard=" + shardIndex
						+ ", expected=" + expectedGcmTerm + ", current=" + curTerm);
			}
			var set = state.shardQuarantineEpochs.get(shardIndex);
			if (set != null) {
				set.removeAll(epochs);
				if (set.isEmpty())
					state.shardQuarantineEpochs.remove(shardIndex);
			}
			return null;
		});
	}

	@Override
	public void drainPendingRevokes(String deploymentId, int maxSlots) {
		var state = readControl(deploymentId);
		if (state.pendingFenceRevokeEpochs.isEmpty())
			return;
		var pending = List.copyOf(state.pendingFenceRevokeEpochs);
		var completed = new ArrayList<Long>(pending.size());
		for (long ep : pending) {
			revokeInAllFenceDatabases(deploymentId, ep, maxSlots);
			completed.add(ep);
		}
		clearPendingFenceRevokes(deploymentId, completed);
	}

	private void clearPendingFenceRevokes(String deploymentId, Collection<Long> epochs) {
		if (epochs.isEmpty())
			return;
		try {
			updateControl(deploymentId, state -> {
				state.pendingFenceRevokeEpochs.removeAll(epochs);
				return null;
			});
		} catch (Throwable ex) {
			// 墓碑已落库成功，清理待补写集合失败仅会造成下次切主幂等重写一次墓碑，不影响安全。
			logger.warn("clearPendingFenceRevokes failed for deployment={}, epochs={}", deploymentId, epochs, ex);
		}
	}

	private void revokeInAllFenceDatabases(String deploymentId, long permissionEpoch, int maxSlots) {
		int slots = maxSlots > 0 ? maxSlots : LeaseFence.DEFAULT_SLOT_COUNT;
		for (var db : fenceDatabases) {
			db.revokeFenceEpoch(deploymentId, permissionEpoch, slots);
		}
		logger.info("D-Direct revoked fence epoch={} slots={} across {} database(s)",
				permissionEpoch, slots, fenceDatabases.size());
	}

	@Override
	public void markLeaseClosedCleanly(String deploymentId, long permissionEpoch) {
		if (permissionEpoch <= 0)
			return;
		updateControl(deploymentId, state -> {
			state.activeLeases.remove(permissionEpoch);
			return null;
		});
	}

	@Override
	public void markLeasesClosedCleanly(String deploymentId, Collection<Long> permissionEpochs) {
		if (permissionEpochs.isEmpty())
			return;
		updateControl(deploymentId, state -> {
			for (long ep : permissionEpochs) {
				if (ep > 0)
					state.activeLeases.remove(ep);
			}
			return null;
		});
	}

	@Override
	public void markLeasesClosedCleanly(String deploymentId, int shardIndex, long expectedGcmTerm,
										Collection<Long> permissionEpochs) {
		if (permissionEpochs.isEmpty())
			return;
		updateControl(deploymentId, state -> {
			long curTerm = state.shardTerms.getOrDefault(shardIndex, 0L);
			if (curTerm != expectedGcmTerm) {
				throw new TermPreemptedException("GCM term preempted on batch clean close: shard=" + shardIndex
						+ ", expected=" + expectedGcmTerm + ", current=" + curTerm);
			}
			for (long ep : permissionEpochs) {
				if (ep > 0)
					state.activeLeases.remove(ep);
			}
			return null;
		});
	}

	@Override
	public void markLeaseClosedCleanly(String deploymentId, int shardIndex, long expectedGcmTerm,
									   long permissionEpoch) {
		if (permissionEpoch <= 0)
			return;
		updateControl(deploymentId, state -> {
			long curTerm = state.shardTerms.getOrDefault(shardIndex, 0L);
			if (curTerm != expectedGcmTerm) {
				throw new TermPreemptedException("GCM term preempted on clean close: shard=" + shardIndex
						+ ", expected=" + expectedGcmTerm + ", current=" + curTerm);
			}
			state.activeLeases.remove(permissionEpoch);
			return null;
		});
	}

	@Override
	public boolean isEpochRevoked(String deploymentId, long permissionEpoch) {
		if (permissionEpoch <= 0)
			return true;
		return readControl(deploymentId).isRevoked(permissionEpoch);
	}

	@Override
	public long getCurrentTerm(String deploymentId, int shardIndex) {
		return readControl(deploymentId).shardTerms.getOrDefault(shardIndex, 0L);
	}

	@Override
	public void gcRevokedFences(String deploymentId) {
		gcRevokedFencesInternal(deploymentId, -1, 0L, false, LeaseFence.DEFAULT_SLOT_COUNT);
	}

	@Override
	public void gcRevokedFences(String deploymentId, int maxSlots) {
		gcRevokedFencesInternal(deploymentId, -1, 0L, false, maxSlots);
	}

	@Override
	public long gcRevokedFencesAndGetWatermark(String deploymentId, int maxSlots) {
		return gcRevokedFencesInternal(deploymentId, -1, 0L, false, maxSlots);
	}

	@Override
	public long gcRevokedFences(String deploymentId, int shardIndex, long expectedGcmTerm) {
		return gcRevokedFencesInternal(deploymentId, shardIndex, expectedGcmTerm, true, LeaseFence.DEFAULT_SLOT_COUNT);
	}

	@Override
	public long gcRevokedFences(String deploymentId, int shardIndex, long expectedGcmTerm, int maxSlots) {
		return gcRevokedFencesInternal(deploymentId, shardIndex, expectedGcmTerm, true, maxSlots);
	}

	private long gcRevokedFencesInternal(String deploymentId, int shardIndex, long expectedGcmTerm,
										 boolean checkTerm, int maxSlots) {
		var state = readControl(deploymentId);
		if (checkTerm) {
			long curTerm = state.shardTerms.getOrDefault(shardIndex, 0L);
			if (curTerm != expectedGcmTerm) {
				throw new TermPreemptedException("GCM term preempted on GC: shard=" + shardIndex
						+ ", expected=" + expectedGcmTerm + ", current=" + curTerm);
			}
		}
		if (fenceDatabases.isEmpty())
			return state.revokedWatermark;
		// 若存在因瞬时故障残留的 pendingFenceRevokeEpochs，在周期 GC 前按真实 maxSlots 主动排空补写并清理，避免永久钉死 GC 水位
		if (!state.pendingFenceRevokeEpochs.isEmpty()) {
			var pending = List.copyOf(state.pendingFenceRevokeEpochs);
			var completed = new ArrayList<Long>(pending.size());
			for (long ep : pending) {
				revokeInAllFenceDatabases(deploymentId, ep, maxSlots);
				completed.add(ep);
			}
			clearPendingFenceRevokes(deploymentId, completed);
			state = readControl(deploymentId);
		}
		// 仅清理严格小于所有活跃租约且不在 pendingFenceRevokeEpochs 中的历史已吊销墓碑
		ActiveLeaseRecord oldestActive = null;
		for (var rec : state.activeLeases.values()) {
			if (oldestActive == null || rec.permissionEpoch() < oldestActive.permissionEpoch())
				oldestActive = rec;
		}
		if (oldestActive != null && state.nextEpoch - oldestActive.permissionEpoch() >= FENCE_GC_LAG_WARN_EPOCHS) {
			logger.warn("LeaseFence GC watermark pinned by long-lived active session: deployment={} serverId={} "
							+ "instanceId={} shard={} oldestActiveEpoch={} nextEpoch={} lagEpochs={} activeCount={}",
					deploymentId, oldestActive.serverId(), oldestActive.instanceId(), oldestActive.shardIndex(),
					oldestActive.permissionEpoch(), state.nextEpoch,
					state.nextEpoch - oldestActive.permissionEpoch(), state.activeLeases.size());
		}
		long minActive = oldestActive != null ? oldestActive.permissionEpoch() : Long.MAX_VALUE;
		long cutoff = minActive == Long.MAX_VALUE ? state.nextEpoch + 1 : minActive;
		for (long pending : state.pendingFenceRevokeEpochs)
			cutoff = Math.min(cutoff, pending);
		if (cutoff <= 1)
			return state.revokedWatermark;
		for (var db : fenceDatabases)
			db.gcRevokedFences(deploymentId, cutoff);
		return Math.max(state.revokedWatermark, cutoff - 1);
	}
}
