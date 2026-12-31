package Zeze.Services;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantLock;
import Zeze.Serialize.ByteBuffer;
import Zeze.Transaction.Database;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

/**
 * 基于共享业务库的 {@link LeaseControlPlane} 实现（范式 D · D-Direct）：
 * 复用 {@link LeaseControlState} 唯一状态机，通过主业务库 {@code saveDataWithSameVersion} 乐观 CAS 持久化。
 */
public final class DatabaseLeaseControlPlane implements LeaseControlPlane {
	private static final Logger logger = LogManager.getLogger(DatabaseLeaseControlPlane.class);
	private static final int MAX_CAS_ATTEMPTS = 128;
	private static final long FENCE_GC_LAG_WARN_EPOCHS = 2000L;
	private static final long PROCESS_NONCE_SEED = ThreadLocalRandom.current().nextLong() ^ System.nanoTime();
	private static final AtomicLong ALLOC_NONCE_SEQ = new AtomicLong(1L);

	private static long nextAllocNonce() {
		long n = ALLOC_NONCE_SEQ.getAndIncrement() ^ PROCESS_NONCE_SEED;
		return n != 0L ? n : 1L;
	}

	private final Database primaryDatabase;
	private final List<Database> fenceDatabases;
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
						"Database backend does not support Paradigm-D lease fence: "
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
		var raw = ("Zeze.LeaseControlPlane.v2." + deploymentId).getBytes(StandardCharsets.UTF_8);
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
	public int bindDeployment(String deploymentId, int leaseDurationMs, int reclaimTimeoutMs, int keyBytes) {
		return updateControl(deploymentId, state -> state.bindDeployment(leaseDurationMs, reclaimTimeoutMs, keyBytes));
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
	public RaftLeaderSnapshot electRaftLeader(String deploymentId, int shardIndex, int shardCount, long raftTerm, int maxSlots) {
		var outcome = updateControl(deploymentId,
				state -> state.electRaftLeader(shardIndex, shardCount, raftTerm, maxSlots));
		drainEpochsInFenceDatabases(deploymentId, outcome.pendingToRevoke(), outcome.effectiveSlots());
		return outcome.snapshot();
	}

	@Override
	public List<ActiveLeaseRecord> listShardActiveLeases(String deploymentId, int shardIndex) {
		return readControl(deploymentId).listShardActiveLeases(shardIndex);
	}

	@Override
	public long allocateEpochAndRegisterLease(String deploymentId, int shardIndex, long expectedGlobalTerm,
											  int serverId, long instanceId, int maxSlots) {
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
				long allocated = state.allocateEpoch(shardIndex, expectedGlobalTerm,
						serverId, instanceId, maxSlots, allocNonce);
				state.trimRevokedIfNeeded();
				var encoded = ByteBuffer.Allocate(256);
				state.encode(encoded);
				Zeze.Util.KV<Long, Boolean> saved;
				try {
					saved = ops.saveDataWithSameVersion(key, encoded, expectedVersion);
				} catch (Throwable saveEx) {
					try {
						var latest = readControl(deploymentId);
						if (Long.valueOf(allocNonce).equals(latest.activeLeaseNonces.get(allocated))) {
							latest.requireTerm(shardIndex, expectedGlobalTerm, "allocate");
							logger.warn("Recovered ambiguously committed lease epoch={} nonce={} for deployment={} shard={} serverId={}",
									allocated, allocNonce, deploymentId, shardIndex, serverId, saveEx);
							return allocated;
						}
					} catch (TermPreemptedException preempted) {
						throw preempted;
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
	public void markLeaseRevokedAndFence(String deploymentId, int shardIndex, long expectedGlobalTerm,
										 long permissionEpoch, int maxSlots, boolean keepQuarantine) {
		if (permissionEpoch <= 0)
			return;
		int effectiveSlots = updateControl(deploymentId, state -> state.markRevoked(
				shardIndex, expectedGlobalTerm, permissionEpoch, maxSlots, keepQuarantine));
		revokeInAllFenceDatabases(deploymentId, permissionEpoch, effectiveSlots);
		clearPendingFenceRevokes(deploymentId, List.of(permissionEpoch));
	}

	@Override
	public void clearShardQuarantine(String deploymentId, int shardIndex, long expectedGlobalTerm) {
		updateControl(deploymentId, state -> {
			state.clearShardQuarantine(shardIndex, expectedGlobalTerm);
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
	public void markLeaseClosedCleanly(String deploymentId, int shardIndex, long expectedGlobalTerm,
									   long permissionEpoch) {
		if (permissionEpoch <= 0)
			return;
		updateControl(deploymentId, state -> {
			state.markClosedCleanly(shardIndex, expectedGlobalTerm, permissionEpoch);
			return null;
		});
	}

	@Override
	public void markLeasesClosedCleanly(String deploymentId, int shardIndex, long expectedGlobalTerm,
										Collection<Long> permissionEpochs) {
		if (permissionEpochs.isEmpty())
			return;
		updateControl(deploymentId, state -> {
			state.markClosedCleanly(shardIndex, expectedGlobalTerm, permissionEpochs);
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
	public Set<Long> findRevokedEpochs(String deploymentId, Collection<Long> permissionEpochs) {
		if (permissionEpochs.isEmpty())
			return Set.of();
		var state = readControl(deploymentId);
		var revoked = new HashSet<Long>();
		for (long ep : permissionEpochs)
			if (ep <= 0 || state.isRevoked(ep))
				revoked.add(ep);
		return revoked;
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
	public long gcRevokedFences(String deploymentId, int shardIndex, long expectedGlobalTerm, int maxSlots) {
		var plan = readControl(deploymentId).planGc(shardIndex, expectedGlobalTerm, maxSlots);
		if (fenceDatabases.isEmpty())
			return plan.watermark();
		if (!plan.pendingToRevoke().isEmpty()) {
			drainEpochsInFenceDatabases(deploymentId, plan.pendingToRevoke(), plan.effectiveSlots());
			plan = readControl(deploymentId).planGc(shardIndex, expectedGlobalTerm, maxSlots);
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
					state.requireTerm(shardIndex, expectedGlobalTerm, "GC");
					state.advanceWatermark(newWatermark);
					return null;
				});
			} catch (TermPreemptedException preempted) {
				throw preempted;
			} catch (Throwable ex) {
				logger.warn("advance revokedWatermark failed after fence GC for deployment={}", deploymentId, ex);
			}
		}
		return plan.watermark();
	}
}
