package Zeze.Services;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.locks.ReentrantLock;
import Zeze.Transaction.Database;
import Zeze.Transaction.LeaseFence;

/**
 * 内存版 {@link LeaseControlPlane}：供未配置持久化业务库或使用匿名默认内存库的隔离测试使用。
 * 可选持有 {@code fenceDatabases} 以继续执行真实的 D-Direct {@code _ZezeLeaseFence_} 吊销。
 */
public final class InMemoryLeaseControlPlane implements LeaseControlPlane {
	private final Collection<Database> fenceDatabases;
	private final ReentrantLock lock = new ReentrantLock();
	private final Map<String, DeploymentState> deployments = new HashMap<>();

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

	private static final class DeploymentState {
		long nextEpoch;
		String topologyHash = "";
		int shardCount;
		final Map<Integer, Long> shardTerms = new HashMap<>();
		final Map<Long, ActiveLeaseRecord> activeLeases = new HashMap<>();
		final Set<Long> revokedEpochs = new HashSet<>();
	}

	private DeploymentState getOrCreate(String deploymentId) {
		return deployments.computeIfAbsent(deploymentId, __ -> new DeploymentState());
	}

	@Override
	public LeaderSnapshot electLeaderAndBumpTerm(String deploymentId, int shardIndex,
												 String topologyHash, int shardCount, int maxSlots) {
		lock.lock();
		try {
			var state = getOrCreate(deploymentId);
			long newTerm = state.shardTerms.getOrDefault(shardIndex, 0L) + 1L;
			state.shardTerms.put(shardIndex, newTerm);
			boolean topologyChanged = !state.topologyHash.isEmpty()
					&& (!state.topologyHash.equals(topologyHash) || state.shardCount != shardCount);
			if (topologyChanged) {
				for (var ep : new ArrayList<>(state.activeLeases.keySet())) {
					state.activeLeases.remove(ep);
					state.revokedEpochs.add(ep);
				}
			}
			state.topologyHash = topologyHash;
			state.shardCount = shardCount;
			var shardActive = new ArrayList<ActiveLeaseRecord>();
			for (var r : state.activeLeases.values()) {
				if (r.shardIndex() == shardIndex)
					shardActive.add(r);
			}
			return new LeaderSnapshot(newTerm, state.topologyHash, state.shardCount,
					List.copyOf(shardActive), Set.copyOf(state.revokedEpochs));
		} finally {
			lock.unlock();
		}
	}

	@Override
	public long allocateEpochAndRegisterLease(String deploymentId, int shardIndex, long expectedGcmTerm,
											  int serverId, long instanceId) {
		lock.lock();
		try {
			var state = getOrCreate(deploymentId);
			long curTerm = state.shardTerms.getOrDefault(shardIndex, 0L);
			if (curTerm != expectedGcmTerm)
				throw new IllegalStateException("GCM term preempted: shard=" + shardIndex);
			long epoch = ++state.nextEpoch;
			state.activeLeases.put(epoch, new ActiveLeaseRecord(epoch, serverId, instanceId, shardIndex, expectedGcmTerm));
			return epoch;
		} finally {
			lock.unlock();
		}
	}

	@Override
	public long allocateEpochWithoutTermCheck(String deploymentId, int shardIndex, int serverId, long instanceId) {
		lock.lock();
		try {
			var state = getOrCreate(deploymentId);
			long epoch = ++state.nextEpoch;
			long curTerm = state.shardTerms.getOrDefault(shardIndex, 0L);
			state.activeLeases.put(epoch, new ActiveLeaseRecord(epoch, serverId, instanceId, shardIndex, curTerm));
			return epoch;
		} finally {
			lock.unlock();
		}
	}

	@Override
	public void markLeaseRevokedAndFence(String deploymentId, long permissionEpoch, int maxSlots) {
		if (permissionEpoch <= 0)
			return;
		lock.lock();
		try {
			var state = getOrCreate(deploymentId);
			state.activeLeases.remove(permissionEpoch);
			state.revokedEpochs.add(permissionEpoch);
		} finally {
			lock.unlock();
		}
		int slots = maxSlots > 0 ? maxSlots : LeaseFence.DEFAULT_SLOT_COUNT;
		for (var db : fenceDatabases) {
			if (db.supportsLeaseFence())
				db.revokeFenceEpoch(deploymentId, permissionEpoch, slots);
		}
	}

	@Override
	public void markLeaseClosedCleanly(String deploymentId, long permissionEpoch) {
		if (permissionEpoch <= 0)
			return;
		lock.lock();
		try {
			getOrCreate(deploymentId).activeLeases.remove(permissionEpoch);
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
			var state = getOrCreate(deploymentId);
			return !state.activeLeases.containsKey(permissionEpoch) && state.revokedEpochs.contains(permissionEpoch);
		} finally {
			lock.unlock();
		}
	}

	@Override
	public long getCurrentTerm(String deploymentId, int shardIndex) {
		lock.lock();
		try {
			return getOrCreate(deploymentId).shardTerms.getOrDefault(shardIndex, 0L);
		} finally {
			lock.unlock();
		}
	}

	@Override
	public boolean hasPersistentFence() {
		return false;
	}
}
