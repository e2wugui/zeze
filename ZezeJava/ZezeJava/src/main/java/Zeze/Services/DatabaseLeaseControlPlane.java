package Zeze.Services;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.locks.ReentrantLock;
import Zeze.Serialize.ByteBuffer;
import Zeze.Transaction.Database;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

/**
 * 基于共享业务库的 {@link LeaseControlPlane} 实现（范式 D · D-Direct）：
 * <ul>
 *     <li>复用 {@link LeaseControlState} 唯一状态机，通过主业务库 {@link Database.Operates#saveDataWithSameVersion} 做乐观 CAS 持久化；</li>
 *     <li>首次建键先写入幂等空哨兵（version=0）再重读，消除各后端首插不递增版本导致的并发 CAS 丢失更新风险；</li>
 *     <li>所有写库栅栏副作用均在控制面状态 CAS 提交成功后执行，绝不在 CAS 重试中重复写库。</li>
 * </ul>
 */
public final class DatabaseLeaseControlPlane implements LeaseControlPlane {
	private static final Logger logger = LogManager.getLogger(DatabaseLeaseControlPlane.class);
	private static final int MAX_CAS_ATTEMPTS = 128;
	// 单台超长寿 GS 钉死 minActiveEpoch 超过该代次跨度时打印运维告警
	private static final long FENCE_GC_LAG_WARN_EPOCHS = 2000L;
	// 进程级唯一 nonce 种子 + 单调序号，用于模糊提交精确归属识别（杜绝并发 Login 误认他方活代次）
	private static final long PROCESS_NONCE_SEED = ThreadLocalRandom.current().nextLong() ^ System.nanoTime();
	private static final java.util.concurrent.atomic.AtomicLong ALLOC_NONCE_SEQ =
			new java.util.concurrent.atomic.AtomicLong(1L);

	private static long nextAllocNonce() {
		long n = ALLOC_NONCE_SEQ.getAndIncrement() ^ PROCESS_NONCE_SEED;
		return n != 0L ? n : 1L;
	}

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
		if (primaryDatabase.isLocalSingleProcess() || !primaryDatabase.supportsLeaseFence()) {
			throw new IllegalStateException(
					"Primary database must be a shared database supporting Paradigm-D lease fence: "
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
		if (!list.contains(primaryDatabase)) {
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

	@FunctionalInterface
	private interface StateMutator<R> {
		R mutate(LeaseControlState state);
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
					new LeaseControlState().encode(sentinel);
					ops.saveDataWithSameVersion(key, sentinel, 0L);
					backoffCas(attempt);
					continue;
				}
				var state = new LeaseControlState();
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
			throw new IllegalStateException("LeaseControlPlane CAS interrupted", ie);
		}
	}

	private LeaseControlState readControl(String deploymentId) {
		var ops = primaryDatabase.requireDirectOperates();
		var existing = ops.getDataWithVersion(controlKey(deploymentId));
		var state = new LeaseControlState();
		if (existing != null && existing.data != null && !existing.data.isEmpty())
			state.decode(ByteBuffer.Wrap(existing.data.CopyIf()));
		return state;
	}

	@Override
	public LeaderSnapshot electLeaderAndBumpTerm(String deploymentId, int shardIndex,
												 String topologyHash, int shardCount, int maxSlots) {
		var outcome = updateControl(deploymentId,
				state -> state.electLeader(shardIndex, topologyHash, shardCount, maxSlots));
		drainEpochsInFenceDatabases(deploymentId, outcome.pendingToRevoke(), outcome.effectiveSlots());
		return outcome.snapshot();
	}

	@Override
	public RaftLeaderSnapshot electRaftLeader(String deploymentId, int shardIndex, long raftTerm, int maxSlots) {
		var outcome = updateControl(deploymentId,
				state -> state.electRaftLeader(shardIndex, raftTerm, maxSlots));
		drainEpochsInFenceDatabases(deploymentId, outcome.pendingToRevoke(), outcome.effectiveSlots());
		return outcome.snapshot();
	}

	@Override
	public List<ActiveLeaseRecord> listShardActiveLeases(String deploymentId, int shardIndex) {
		return readControl(deploymentId).listShardActiveLeases(shardIndex);
	}

	@Override
	public long allocateEpochAndRegisterLease(String deploymentId, int shardIndex, long expectedGcmTerm,
											  int serverId, long instanceId, int maxSlots) {
		return allocateEpochWithAmbiguousRecovery(deploymentId, shardIndex, expectedGcmTerm, true,
				serverId, instanceId, maxSlots);
	}

	@Override
	public long allocateEpochWithoutTermCheck(String deploymentId, int shardIndex,
											  int serverId, long instanceId, int maxSlots) {
		return allocateEpochWithAmbiguousRecovery(deploymentId, shardIndex, 0L, false,
				serverId, instanceId, maxSlots);
	}

	private long allocateEpochWithAmbiguousRecovery(String deploymentId, int shardIndex, long expectedGcmTerm,
													boolean checkTerm, int serverId, long instanceId, int maxSlots) {
		var ops = primaryDatabase.requireDirectOperates();
		var key = controlKey(deploymentId);
		long allocNonce = nextAllocNonce();
		var localLock = localDeploymentLocks.computeIfAbsent(deploymentId, __ -> new ReentrantLock());
		localLock.lock();
		try {
			for (int attempt = 0; attempt < MAX_CAS_ATTEMPTS; attempt++) {
				var existing = ops.getDataWithVersion(key);
				if (existing == null || existing.data == null || existing.data.isEmpty()) {
					var sentinel = ByteBuffer.Allocate(64);
					new LeaseControlState().encode(sentinel);
					ops.saveDataWithSameVersion(key, sentinel, 0L);
					backoffCas(attempt);
					continue;
				}
				var state = new LeaseControlState();
				state.decode(ByteBuffer.Wrap(existing.data.CopyIf()));
				long expectedVersion = existing.version;
				long allocated = state.allocateEpoch(shardIndex, expectedGcmTerm, checkTerm,
						serverId, instanceId, maxSlots, allocNonce);
				state.trimRevokedIfNeeded();
				var encoded = ByteBuffer.Allocate(256);
				state.encode(encoded);
				Zeze.Util.KV<Long, Boolean> saved;
				try {
					saved = ops.saveDataWithSameVersion(key, encoded, expectedVersion);
				} catch (Throwable saveEx) {
					// 仅当 saveDataWithSameVersion 自身抛异常且仍在 localLock 保护下，按本次唯一 allocNonce 精确核验是否实际已落盘，
					// 彻底杜绝解锁后并发 Login 复用同 epoch 被误认并遭 markClosedCleanlySync 删掉活代次！
					try {
						var latest = readControl(deploymentId);
						if (Long.valueOf(allocNonce).equals(latest.activeLeaseNonces.get(allocated))) {
							logger.warn("Recovered ambiguously committed lease epoch={} nonce={} for deployment={} shard={} serverId={}",
									allocated, allocNonce, deploymentId, shardIndex, serverId, saveEx);
							return allocated;
						}
					} catch (Throwable diagEx) {
						saveEx.addSuppressed(diagEx);
					}
					throw saveEx;
				}
				if (saved != null && Boolean.TRUE.equals(saved.getValue()))
					return allocated;
				backoffCas(attempt);
			}
			throw new IllegalStateException("LeaseControlPlane CAS exhausted for deployment=" + deploymentId);
		} finally {
			localLock.unlock();
		}
	}

	@Override
	public void markLeaseRevokedAndFence(String deploymentId, long permissionEpoch, int maxSlots) {
		markLeaseRevokedAndFenceInternal(deploymentId, -1, 0L, false, permissionEpoch, maxSlots, false);
	}

	@Override
	public void markLeaseRevokedAndFence(String deploymentId, int shardIndex, long expectedGcmTerm,
										 long permissionEpoch, int maxSlots, boolean keepQuarantine) {
		markLeaseRevokedAndFenceInternal(deploymentId, shardIndex, expectedGcmTerm, true,
				permissionEpoch, maxSlots, keepQuarantine);
	}

	private void markLeaseRevokedAndFenceInternal(String deploymentId, int shardIndex, long expectedGcmTerm,
												  boolean checkTerm, long permissionEpoch, int maxSlots,
												  boolean keepQuarantine) {
		if (permissionEpoch <= 0)
			return;
		int effectiveSlots = updateControl(deploymentId, state -> state.markRevoked(
				shardIndex, expectedGcmTerm, checkTerm, permissionEpoch, maxSlots, keepQuarantine));
		revokeInAllFenceDatabases(deploymentId, permissionEpoch, effectiveSlots);
		clearPendingFenceRevokes(deploymentId, List.of(permissionEpoch));
	}

	@Override
	public void clearQuarantineEpochs(String deploymentId, int shardIndex, long expectedGcmTerm,
									  Collection<Long> epochs) {
		if (epochs.isEmpty())
			return;
		updateControl(deploymentId, state -> {
			state.clearQuarantine(shardIndex, expectedGcmTerm, epochs);
			return null;
		});
	}

	@Override
	public void drainPendingRevokes(String deploymentId, int maxSlots) {
		var state = readControl(deploymentId);
		if (state.pendingFenceRevokeEpochs.isEmpty())
			return;
		drainEpochsInFenceDatabases(deploymentId, List.copyOf(state.pendingFenceRevokeEpochs),
				state.effectiveSlots(maxSlots));
	}

	private void drainEpochsInFenceDatabases(String deploymentId, List<Long> pending, int effectiveSlots) {
		if (pending.isEmpty())
			return;
		var completed = new ArrayList<Long>(pending.size());
		try {
			for (long ep : pending) {
				revokeInAllFenceDatabases(deploymentId, ep, effectiveSlots);
				completed.add(ep);
			}
		} finally {
			// 中途某个 epoch 失败时仍核销已完成项，避免下次重试重复全库重写已完成墓碑
			if (!completed.isEmpty())
				clearPendingFenceRevokes(deploymentId, completed);
		}
	}

	private void clearPendingFenceRevokes(String deploymentId, Collection<Long> epochs) {
		if (epochs.isEmpty())
			return;
		try {
			updateControl(deploymentId, state -> {
				state.clearPendingFenceRevokes(epochs);
				return null;
			});
		} catch (Throwable ex) {
			// 墓碑已落库成功，清理待补写集合失败仅会造成下次切主幂等重写一次墓碑，不影响安全。
			logger.warn("clearPendingFenceRevokes failed for deployment={}, epochs={}", deploymentId, epochs, ex);
		}
	}

	private void revokeInAllFenceDatabases(String deploymentId, long permissionEpoch, int effectiveSlots) {
		for (var db : fenceDatabases)
			db.revokeFenceEpoch(deploymentId, permissionEpoch, effectiveSlots);
		logger.info("D-Direct revoked fence epoch={} slots={} across {} database(s)",
				permissionEpoch, effectiveSlots, fenceDatabases.size());
	}

	@Override
	public void markLeaseClosedCleanly(String deploymentId, long permissionEpoch) {
		if (permissionEpoch <= 0)
			return;
		updateControl(deploymentId, state -> {
			state.markClosedCleanly(-1, 0L, false, permissionEpoch);
			return null;
		});
	}

	@Override
	public void markLeaseClosedCleanly(String deploymentId, int shardIndex, long expectedGcmTerm,
									   long permissionEpoch) {
		if (permissionEpoch <= 0)
			return;
		updateControl(deploymentId, state -> {
			state.markClosedCleanly(shardIndex, expectedGcmTerm, true, permissionEpoch);
			return null;
		});
	}

	@Override
	public void markLeasesClosedCleanly(String deploymentId, Collection<Long> permissionEpochs) {
		if (permissionEpochs.isEmpty())
			return;
		updateControl(deploymentId, state -> {
			state.markClosedCleanly(-1, 0L, false, permissionEpochs);
			return null;
		});
	}

	@Override
	public void markLeasesClosedCleanly(String deploymentId, int shardIndex, long expectedGcmTerm,
										Collection<Long> permissionEpochs) {
		if (permissionEpochs.isEmpty())
			return;
		updateControl(deploymentId, state -> {
			state.markClosedCleanly(shardIndex, expectedGcmTerm, true, permissionEpochs);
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
		var ops = primaryDatabase.requireDirectOperates();
		var existing = ops.getDataWithVersion(controlKey(deploymentId));
		if (existing == null || existing.data == null || existing.data.isEmpty())
			return 0L;
		return LeaseControlState.decodeShardTerm(ByteBuffer.Wrap(existing.data.CopyIf()), shardIndex);
	}

	@Override
	public long gcRevokedFencesAndGetWatermark(String deploymentId, int maxSlots) {
		return gcRevokedFencesInternal(deploymentId, -1, 0L, false, maxSlots);
	}

	@Override
	public long gcRevokedFences(String deploymentId, int shardIndex, long expectedGcmTerm, int maxSlots) {
		return gcRevokedFencesInternal(deploymentId, shardIndex, expectedGcmTerm, true, maxSlots);
	}

	private long gcRevokedFencesInternal(String deploymentId, int shardIndex, long expectedGcmTerm,
										 boolean checkTerm, int maxSlots) {
		var plan = readControl(deploymentId).planGc(shardIndex, expectedGcmTerm, checkTerm, maxSlots);
		if (fenceDatabases.isEmpty())
			return plan.watermark();
		if (!plan.pendingToRevoke().isEmpty()) {
			drainEpochsInFenceDatabases(deploymentId, plan.pendingToRevoke(), plan.effectiveSlots());
			plan = readControl(deploymentId).planGc(shardIndex, expectedGcmTerm, checkTerm, maxSlots);
		}
		var oldestActive = plan.oldestActive();
		if (oldestActive != null && plan.nextEpoch() - oldestActive.permissionEpoch() >= FENCE_GC_LAG_WARN_EPOCHS) {
			logger.warn("LeaseFence GC watermark pinned by long-lived active session: deployment={} serverId={} "
							+ "instanceId={} shard={} oldestActiveEpoch={} nextEpoch={} lagEpochs={} activeCount={}",
					deploymentId, oldestActive.serverId(), oldestActive.instanceId(), oldestActive.shardIndex(),
					oldestActive.permissionEpoch(), plan.nextEpoch(),
					plan.nextEpoch() - oldestActive.permissionEpoch(), plan.activeCount());
		}
		if (plan.cutoff() <= 1)
			return plan.watermark();
		for (var db : fenceDatabases)
			db.gcRevokedFences(deploymentId, plan.cutoff());
		if (plan.watermark() > plan.persistedWatermark()) {
			long newWatermark = plan.watermark();
			try {
				updateControl(deploymentId, state -> {
					if (checkTerm)
						state.requireTerm(shardIndex, expectedGcmTerm, "GC");
					state.advanceWatermark(newWatermark);
					return null;
				});
			} catch (TermPreemptedException preempted) {
				throw preempted;
			} catch (Throwable ex) {
				logger.warn("persist revokedWatermark={} failed for deployment={}", newWatermark, deploymentId, ex);
			}
		}
		return plan.watermark();
	}
}
