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

	private static final int MAX_RETAINED_REVOKED_EPOCHS = 4096;

	private static final class DeploymentState {
		long nextEpoch;
		String topologyHash = "";
		int shardCount;
		long revokedWatermark;
		final Map<Integer, Long> shardTerms = new HashMap<>();
		final Map<Long, ActiveLeaseRecord> activeLeases = new HashMap<>();
		final Set<Long> revokedEpochs = new HashSet<>();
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
			if (revokedEpochs.size() > MAX_RETAINED_REVOKED_EPOCHS) {
				var sorted = new ArrayList<Long>(revokedEpochs);
				sorted.sort(Long::compareTo);
				int toDrop = sorted.size() - MAX_RETAINED_REVOKED_EPOCHS;
				for (int i = 0; i < toDrop; i++)
					revokedEpochs.remove(sorted.get(i));
			}
		}
	}

	private DeploymentState getOrCreate(String deploymentId) {
		return deployments.computeIfAbsent(deploymentId, __ -> new DeploymentState());
	}

	@Override
	public LeaderSnapshot electLeaderAndBumpTerm(String deploymentId, int shardIndex,
												 String topologyHash, int shardCount, int maxSlots) {
		List<Long> orphansToRevoke = Collections.emptyList();
		LeaderSnapshot snapshot;
		lock.lock();
		try {
			var state = getOrCreate(deploymentId);
			long newTerm = state.shardTerms.getOrDefault(shardIndex, 0L) + 1L;
			state.shardTerms.put(shardIndex, newTerm);
			var orphans = new ArrayList<Long>();
			boolean topologyChanged = !state.topologyHash.isEmpty()
					&& (!state.topologyHash.equals(topologyHash) || state.shardCount != shardCount);
			if (topologyChanged) {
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
					state.addQuarantineEpochAllShards(shardCount, shardIndex, ep);
					orphans.add(ep);
				}
			} else if (shardCount > 0) {
				for (var it = state.activeLeases.entrySet().iterator(); it.hasNext(); ) {
					var e = it.next();
					if (e.getValue().shardIndex() >= shardCount) {
						it.remove();
						state.revokedEpochs.add(e.getKey());
						state.addQuarantineEpochAllShards(shardCount, shardIndex, e.getKey());
						orphans.add(e.getKey());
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
			var latestByServer = new HashMap<Integer, Long>();
			for (var r : state.activeLeases.values()) {
				if (r.shardIndex() == shardIndex)
					latestByServer.merge(r.serverId(), r.permissionEpoch(), Math::max);
			}
			for (var it = state.activeLeases.entrySet().iterator(); it.hasNext(); ) {
				var e = it.next();
				var r = e.getValue();
				if (r.shardIndex() == shardIndex) {
					Long latest = latestByServer.get(r.serverId());
					if (latest != null && r.permissionEpoch() < latest) {
						it.remove();
						state.revokedEpochs.add(r.permissionEpoch());
						state.addQuarantineEpoch(shardIndex, r.permissionEpoch());
						orphans.add(r.permissionEpoch());
					}
				}
			}
			state.topologyHash = topologyHash;
			state.shardCount = shardCount;
			if (shardCount > 0)
				state.shardQuarantineEpochs.keySet().removeIf(sid -> sid >= shardCount);
			state.trimRevokedIfNeeded();
			var shardActive = new ArrayList<ActiveLeaseRecord>();
			for (var r : state.activeLeases.values()) {
				if (r.shardIndex() == shardIndex)
					shardActive.add(r);
			}
			var quarantineCopy = Set.copyOf(state.shardQuarantineEpochs.getOrDefault(shardIndex, Set.of()));
			orphansToRevoke = orphans;
			snapshot = new LeaderSnapshot(newTerm, state.topologyHash, state.shardCount,
					List.copyOf(shardActive), Set.copyOf(state.revokedEpochs), state.revokedWatermark, quarantineCopy);
		} finally {
			lock.unlock();
		}
		if (!orphansToRevoke.isEmpty()) {
			int slots = maxSlots > 0 ? maxSlots : LeaseFence.DEFAULT_SLOT_COUNT;
			for (long ep : orphansToRevoke) {
				for (var db : fenceDatabases) {
					if (db.supportsLeaseFence())
						db.revokeFenceEpoch(deploymentId, ep, slots);
				}
			}
		}
		return snapshot;
	}

	@Override
	public long allocateEpochAndRegisterLease(String deploymentId, int shardIndex, long expectedGcmTerm,
											  int serverId, long instanceId) {
		lock.lock();
		try {
			var state = getOrCreate(deploymentId);
			long curTerm = state.shardTerms.getOrDefault(shardIndex, 0L);
			if (curTerm != expectedGcmTerm)
				throw new TermPreemptedException("GCM term preempted: shard=" + shardIndex);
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
		markLeaseRevokedInternal(deploymentId, -1, 0L, false, permissionEpoch, maxSlots, false);
	}

	@Override
	public void markLeaseRevokedAndFence(String deploymentId, int shardIndex, long expectedGcmTerm,
										 long permissionEpoch, int maxSlots) {
		markLeaseRevokedInternal(deploymentId, shardIndex, expectedGcmTerm, true, permissionEpoch, maxSlots, false);
	}

	@Override
	public void markLeaseRevokedAndFence(String deploymentId, int shardIndex, long expectedGcmTerm,
										 long permissionEpoch, int maxSlots, boolean keepQuarantine) {
		markLeaseRevokedInternal(deploymentId, shardIndex, expectedGcmTerm, true, permissionEpoch, maxSlots, keepQuarantine);
	}

	private void markLeaseRevokedInternal(String deploymentId, int shardIndex, long expectedGcmTerm,
										  boolean checkTerm, long permissionEpoch, int maxSlots, boolean keepQuarantine) {
		if (permissionEpoch <= 0)
			return;
		lock.lock();
		try {
			var state = getOrCreate(deploymentId);
			if (checkTerm) {
				long curTerm = state.shardTerms.getOrDefault(shardIndex, 0L);
				if (curTerm != expectedGcmTerm)
					throw new TermPreemptedException("GCM term preempted on revoke: shard=" + shardIndex);
			}
			state.activeLeases.remove(permissionEpoch);
			if (permissionEpoch > state.revokedWatermark)
				state.revokedEpochs.add(permissionEpoch);
			if (keepQuarantine && shardIndex >= 0)
				state.addQuarantineEpoch(shardIndex, permissionEpoch);
			state.trimRevokedIfNeeded();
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
	public void clearQuarantineEpochs(String deploymentId, int shardIndex, long expectedGcmTerm,
									  Collection<Long> epochs) {
		if (epochs.isEmpty())
			return;
		lock.lock();
		try {
			var state = getOrCreate(deploymentId);
			long curTerm = state.shardTerms.getOrDefault(shardIndex, 0L);
			if (curTerm != expectedGcmTerm)
				throw new TermPreemptedException("GCM term preempted on clearQuarantine: shard=" + shardIndex);
			var set = state.shardQuarantineEpochs.get(shardIndex);
			if (set != null) {
				set.removeAll(epochs);
				if (set.isEmpty())
					state.shardQuarantineEpochs.remove(shardIndex);
			}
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
			getOrCreate(deploymentId).activeLeases.remove(permissionEpoch);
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
			var state = getOrCreate(deploymentId);
			long curTerm = state.shardTerms.getOrDefault(shardIndex, 0L);
			if (curTerm != expectedGcmTerm)
				throw new TermPreemptedException("GCM term preempted on clean close: shard=" + shardIndex);
			state.activeLeases.remove(permissionEpoch);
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
			var state = getOrCreate(deploymentId);
			for (long ep : permissionEpochs) {
				if (ep > 0)
					state.activeLeases.remove(ep);
			}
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
			var state = getOrCreate(deploymentId);
			long curTerm = state.shardTerms.getOrDefault(shardIndex, 0L);
			if (curTerm != expectedGcmTerm)
				throw new TermPreemptedException("GCM term preempted on batch clean close: shard=" + shardIndex);
			for (long ep : permissionEpochs) {
				if (ep > 0)
					state.activeLeases.remove(ep);
			}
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
			if (state.activeLeases.containsKey(permissionEpoch))
				return false;
			return permissionEpoch <= state.nextEpoch || permissionEpoch <= state.revokedWatermark
					|| state.revokedEpochs.contains(permissionEpoch);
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
	public void gcRevokedFences(String deploymentId) {
		gcRevokedFencesInternal(deploymentId, -1, 0L, false);
	}

	@Override
	public long gcRevokedFencesAndGetWatermark(String deploymentId, int maxSlots) {
		return gcRevokedFencesInternal(deploymentId, -1, 0L, false);
	}

	@Override
	public long gcRevokedFences(String deploymentId, int shardIndex, long expectedGcmTerm) {
		return gcRevokedFencesInternal(deploymentId, shardIndex, expectedGcmTerm, true);
	}

	private long gcRevokedFencesInternal(String deploymentId, int shardIndex, long expectedGcmTerm, boolean checkTerm) {
		long cutoff;
		long watermark;
		lock.lock();
		try {
			var state = deployments.get(deploymentId);
			if (state == null)
				return 0L;
			if (checkTerm) {
				long curTerm = state.shardTerms.getOrDefault(shardIndex, 0L);
				if (curTerm != expectedGcmTerm)
					throw new TermPreemptedException("GCM term preempted on GC: shard=" + shardIndex);
			}
			long minActive = state.minActiveEpoch();
			cutoff = minActive == Long.MAX_VALUE ? state.nextEpoch + 1 : minActive;
			watermark = Math.max(state.revokedWatermark, cutoff - 1);
			state.revokedWatermark = watermark;
			state.revokedEpochs.removeIf(ep -> ep <= watermark);
		} finally {
			lock.unlock();
		}
		if (cutoff <= 1 || fenceDatabases.isEmpty())
			return watermark;
		for (var db : fenceDatabases) {
			if (db.supportsLeaseFence())
				db.gcRevokedFences(deploymentId, cutoff);
		}
		return watermark;
	}
}
