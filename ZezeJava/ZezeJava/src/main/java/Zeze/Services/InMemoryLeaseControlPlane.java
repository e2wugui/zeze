package Zeze.Services;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.locks.ReentrantLock;
import Zeze.Transaction.Database;

/**
 * 内存版 {@link LeaseControlPlane}：供未配置持久化业务库或使用匿名默认内存库的隔离测试使用。
 * 与 {@link DatabaseLeaseControlPlane} 共用同一 {@link LeaseControlState} 状态机，
 * 可选持有 {@code fenceDatabases} 以继续执行真实的 D-Direct {@code _ZezeLeaseFence_} 吊销。
 */
public final class InMemoryLeaseControlPlane implements LeaseControlPlane {
	private final List<Database> fenceDatabases;
	private final ReentrantLock lock = new ReentrantLock();
	private final Map<String, LeaseControlState> deployments = new HashMap<>();

	public InMemoryLeaseControlPlane() {
		this(Collections.emptyList());
	}

	public InMemoryLeaseControlPlane(Collection<Database> fenceDatabases) {
		this.fenceDatabases = List.copyOf(fenceDatabases);
		for (var db : this.fenceDatabases) {
			if (db.supportsLeaseFence())
				db.ensureLeaseFenceTable();
		}
	}

	private LeaseControlState getOrCreate(String deploymentId) {
		return deployments.computeIfAbsent(deploymentId, __ -> new LeaseControlState());
	}

	@Override
	public LeaderSnapshot electLeaderAndBumpTerm(String deploymentId, int shardIndex,
												 String topologyHash, int shardCount, int maxSlots) {
		LeaseControlState.ElectOutcome outcome;
		lock.lock();
		try {
			outcome = getOrCreate(deploymentId).electLeader(shardIndex, topologyHash, shardCount, maxSlots);
		} finally {
			lock.unlock();
		}
		drainEpochsInFenceDatabases(deploymentId, outcome.pendingToRevoke(), outcome.effectiveSlots());
		return outcome.snapshot();
	}

	@Override
	public RaftLeaderSnapshot electRaftLeader(String deploymentId, int shardIndex, long raftTerm, int maxSlots) {
		LeaseControlState.RaftElectOutcome outcome;
		lock.lock();
		try {
			outcome = getOrCreate(deploymentId).electRaftLeader(shardIndex, raftTerm, maxSlots);
		} finally {
			lock.unlock();
		}
		drainEpochsInFenceDatabases(deploymentId, outcome.pendingToRevoke(), outcome.effectiveSlots());
		return outcome.snapshot();
	}

	@Override
	public List<ActiveLeaseRecord> listShardActiveLeases(String deploymentId, int shardIndex) {
		lock.lock();
		try {
			var state = deployments.get(deploymentId);
			return state != null ? state.listShardActiveLeases(shardIndex) : List.of();
		} finally {
			lock.unlock();
		}
	}

	@Override
	public long allocateEpochAndRegisterLease(String deploymentId, int shardIndex, long expectedGcmTerm,
											  int serverId, long instanceId, int maxSlots) {
		lock.lock();
		try {
			return getOrCreate(deploymentId).allocateEpoch(
					shardIndex, expectedGcmTerm, true, serverId, instanceId, maxSlots);
		} finally {
			lock.unlock();
		}
	}

	@Override
	public long allocateEpochWithoutTermCheck(String deploymentId, int shardIndex,
											  int serverId, long instanceId, int maxSlots) {
		lock.lock();
		try {
			return getOrCreate(deploymentId).allocateEpoch(shardIndex, 0L, false, serverId, instanceId, maxSlots);
		} finally {
			lock.unlock();
		}
	}

	@Override
	public void markLeaseRevokedAndFence(String deploymentId, long permissionEpoch, int maxSlots) {
		markLeaseRevokedInternal(deploymentId, -1, 0L, false, permissionEpoch, maxSlots, false);
	}

	@Override
	public void markLeaseRevokedAndFence(String deploymentId, int shardIndex, long expectedGcmTerm,
										 long permissionEpoch, int maxSlots, boolean keepQuarantine) {
		markLeaseRevokedInternal(deploymentId, shardIndex, expectedGcmTerm, true,
				permissionEpoch, maxSlots, keepQuarantine);
	}

	private void markLeaseRevokedInternal(String deploymentId, int shardIndex, long expectedGcmTerm,
										  boolean checkTerm, long permissionEpoch, int maxSlots,
										  boolean keepQuarantine) {
		if (permissionEpoch <= 0)
			return;
		int effectiveSlots;
		lock.lock();
		try {
			effectiveSlots = getOrCreate(deploymentId).markRevoked(
					shardIndex, expectedGcmTerm, checkTerm, permissionEpoch, maxSlots, keepQuarantine);
		} finally {
			lock.unlock();
		}
		revokeInAllFenceDatabases(deploymentId, permissionEpoch, effectiveSlots);
		clearPendingFenceRevokes(deploymentId, List.of(permissionEpoch));
	}

	@Override
	public void clearQuarantineEpochs(String deploymentId, int shardIndex, long expectedGcmTerm,
									  Collection<Long> epochs) {
		if (epochs.isEmpty())
			return;
		lock.lock();
		try {
			getOrCreate(deploymentId).clearQuarantine(shardIndex, expectedGcmTerm, epochs);
		} finally {
			lock.unlock();
		}
	}

	@Override
	public void markLeaseClosedCleanly(String deploymentId, long permissionEpoch) {
		if (permissionEpoch <= 0)
			return;
		lock.lock();
		try {
			getOrCreate(deploymentId).markClosedCleanly(-1, 0L, false, permissionEpoch);
		} finally {
			lock.unlock();
		}
	}

	@Override
	public void markLeaseClosedCleanly(String deploymentId, int shardIndex, long expectedGcmTerm,
									   long permissionEpoch) {
		if (permissionEpoch <= 0)
			return;
		lock.lock();
		try {
			getOrCreate(deploymentId).markClosedCleanly(shardIndex, expectedGcmTerm, true, permissionEpoch);
		} finally {
			lock.unlock();
		}
	}

	@Override
	public void markLeasesClosedCleanly(String deploymentId, Collection<Long> permissionEpochs) {
		if (permissionEpochs.isEmpty())
			return;
		lock.lock();
		try {
			getOrCreate(deploymentId).markClosedCleanly(-1, 0L, false, permissionEpochs);
		} finally {
			lock.unlock();
		}
	}

	@Override
	public void markLeasesClosedCleanly(String deploymentId, int shardIndex, long expectedGcmTerm,
										Collection<Long> permissionEpochs) {
		if (permissionEpochs.isEmpty())
			return;
		lock.lock();
		try {
			getOrCreate(deploymentId).markClosedCleanly(shardIndex, expectedGcmTerm, true, permissionEpochs);
		} finally {
			lock.unlock();
		}
	}

	@Override
	public boolean isEpochRevoked(String deploymentId, long permissionEpoch) {
		if (permissionEpoch <= 0)
			return true;
		lock.lock();
		try {
			return getOrCreate(deploymentId).isRevoked(permissionEpoch);
		} finally {
			lock.unlock();
		}
	}

	@Override
	public long getCurrentTerm(String deploymentId, int shardIndex) {
		lock.lock();
		try {
			return getOrCreate(deploymentId).currentTerm(shardIndex);
		} finally {
			lock.unlock();
		}
	}

	@Override
	public void drainPendingRevokes(String deploymentId, int maxSlots) {
		List<Long> pending;
		int effectiveSlots;
		lock.lock();
		try {
			var state = deployments.get(deploymentId);
			if (state == null || state.pendingFenceRevokeEpochs.isEmpty())
				return;
			pending = List.copyOf(state.pendingFenceRevokeEpochs);
			effectiveSlots = state.effectiveSlots(maxSlots);
		} finally {
			lock.unlock();
		}
		drainEpochsInFenceDatabases(deploymentId, pending, effectiveSlots);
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
		LeaseControlState.GcPlan plan;
		lock.lock();
		try {
			var state = deployments.get(deploymentId);
			if (state == null)
				return 0L;
			plan = state.planGc(shardIndex, expectedGcmTerm, checkTerm, maxSlots);
		} finally {
			lock.unlock();
		}
		if (!plan.pendingToRevoke().isEmpty()) {
			drainEpochsInFenceDatabases(deploymentId, plan.pendingToRevoke(), plan.effectiveSlots());
			lock.lock();
			try {
				var state = deployments.get(deploymentId);
				if (state == null)
					return 0L;
				plan = state.planGc(shardIndex, expectedGcmTerm, checkTerm, maxSlots);
			} finally {
				lock.unlock();
			}
		}
		if (plan.cutoff() <= 1 || fenceDatabases.isEmpty()) {
			lock.lock();
			try {
				var state = deployments.get(deploymentId);
				if (state != null) {
					if (checkTerm)
						state.requireTerm(shardIndex, expectedGcmTerm, "GC");
					state.advanceWatermark(plan.watermark());
				}
			} finally {
				lock.unlock();
			}
			return plan.watermark();
		}
		for (var db : fenceDatabases) {
			if (db.supportsLeaseFence())
				db.gcRevokedFences(deploymentId, plan.cutoff());
		}
		lock.lock();
		try {
			var state = deployments.get(deploymentId);
			if (state != null) {
				if (checkTerm)
					state.requireTerm(shardIndex, expectedGcmTerm, "GC");
				state.advanceWatermark(plan.watermark());
			}
		} finally {
			lock.unlock();
		}
		return plan.watermark();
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

	private void revokeInAllFenceDatabases(String deploymentId, long permissionEpoch, int effectiveSlots) {
		for (var db : fenceDatabases) {
			if (db.supportsLeaseFence())
				db.revokeFenceEpoch(deploymentId, permissionEpoch, effectiveSlots);
		}
	}

	private void clearPendingFenceRevokes(String deploymentId, Collection<Long> epochs) {
		if (epochs.isEmpty())
			return;
		lock.lock();
		try {
			var state = deployments.get(deploymentId);
			if (state != null)
				state.clearPendingFenceRevokes(epochs);
		} finally {
			lock.unlock();
		}
	}
}
