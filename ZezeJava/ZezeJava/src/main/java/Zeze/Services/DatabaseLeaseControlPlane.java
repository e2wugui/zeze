package Zeze.Services;

import java.nio.charset.StandardCharsets;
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
import Zeze.Transaction.Database;
import Zeze.Transaction.LeaseFence;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

/**
 * 基于共享业务库的 {@link LeaseControlPlane} 实现（范式 D · D-Direct）：
 * <ul>
 *     <li>控制面元数据通过主业务库 {@link Database.Operates#saveDataWithSameVersion} 做乐观 CAS 持久化，
 *     天然兼容 Memory / MySQL / PostgreSQL / SqlServer / TiKV(distTxn) / MongoDB / Dbh2，零独立 Raft 运维；</li>
 *     <li>吊销时先持久化控制面 {@code REVOKED}，再逐库调用 {@link Database#revokeFenceEpoch} 写入全槽位墓碑；</li>
 *     <li>仅在低频控制路径（启动/切主、Login、吊销、NormalClose）访问数据库，Acquire/Reduce/KeepAlive 热路径 0 DB I/O。</li>
 * </ul>
 */
public final class DatabaseLeaseControlPlane implements LeaseControlPlane {
	private static final Logger logger = LogManager.getLogger(DatabaseLeaseControlPlane.class);
	private static final int MAX_CAS_ATTEMPTS = 128;
	// 控制面保留的最近已吊销代次上限（更早的通过 minRevokedWatermark 以下一概视为已吊销）
	private static final int MAX_RETAINED_REVOKED_EPOCHS = 4096;

	private final Database primaryDatabase;
	private final List<Database> fenceDatabases;

	public DatabaseLeaseControlPlane(Database primaryDatabase, Collection<Database> allDatabases) {
		this.primaryDatabase = primaryDatabase;
		var list = new ArrayList<Database>();
		for (var db : allDatabases) {
			if (db.isLocalSingleProcess())
				continue;
			if (!db.supportsLeaseFence()) {
				throw new IllegalStateException(
						"Database backend does not support Paradigm-D lease fence (e.g. TiKV Raw): "
								+ db.getClass().getSimpleName() + " url=" + db.getDatabaseUrl());
			}
			db.ensureLeaseFenceTable();
			list.add(db);
		}
		if (list.isEmpty()) {
			if (!primaryDatabase.isLocalSingleProcess() && primaryDatabase.supportsLeaseFence()) {
				primaryDatabase.ensureLeaseFenceTable();
				list.add(primaryDatabase);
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
		}

		void trimRevokedIfNeeded() {
			if (revokedEpochs.size() <= MAX_RETAINED_REVOKED_EPOCHS)
				return;
			long minActive = Long.MAX_VALUE;
			for (var ep : activeLeases.keySet())
				minActive = Math.min(minActive, ep);
			long newWatermark = minActive == Long.MAX_VALUE ? nextEpoch : minActive - 1;
			if (newWatermark > revokedWatermark) {
				revokedWatermark = newWatermark;
				revokedEpochs.removeIf(ep -> ep <= revokedWatermark);
			}
		}

		boolean isRevoked(long epoch) {
			if (activeLeases.containsKey(epoch))
				return false;
			return epoch <= revokedWatermark || revokedEpochs.contains(epoch);
		}
	}

	@FunctionalInterface
	private interface StateMutator<R> {
		R mutate(ControlData state);
	}

	private <R> R updateControl(String deploymentId, StateMutator<R> mutator) {
		var ops = primaryDatabase.requireDirectOperates();
		var key = controlKey(deploymentId);
		for (int attempt = 0; attempt < MAX_CAS_ATTEMPTS; attempt++) {
			var existing = ops.getDataWithVersion(key);
			var state = new ControlData();
			long expectedVersion = 0;
			if (existing != null && existing.data != null && !existing.data.isEmpty()) {
				state.decode(ByteBuffer.Wrap(existing.data.CopyIf()));
				expectedVersion = existing.version;
			}
			R result = mutator.mutate(state);
			state.trimRevokedIfNeeded();
			var encoded = ByteBuffer.Allocate(256);
			state.encode(encoded);
			var saved = ops.saveDataWithSameVersion(key, encoded, expectedVersion);
			if (saved != null && Boolean.TRUE.equals(saved.getValue()))
				return result;
			Thread.yield();
		}
		throw new IllegalStateException("LeaseControlPlane CAS exhausted for deployment=" + deploymentId);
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
		record ElectResult(LeaderSnapshot snapshot, List<Long> orphanEpochsToRevoke) {
		}
		var res = updateControl(deploymentId, state -> {
			long newTerm = state.shardTerms.getOrDefault(shardIndex, 0L) + 1L;
			state.shardTerms.put(shardIndex, newTerm);

			var orphans = new ArrayList<Long>();
			boolean topologyChanged = !state.topologyHash.isEmpty()
					&& (!state.topologyHash.equals(topologyHash) || state.shardCount != shardCount);
			if (topologyChanged) {
				// 扩缩容/拓扑变更：将旧拓扑下残留的所有未关闭活跃租约（含缩容裁撤的孤儿分片）一律标为 REVOKED。
				for (var ep : new ArrayList<>(state.activeLeases.keySet())) {
					state.activeLeases.remove(ep);
					state.revokedEpochs.add(ep);
					orphans.add(ep);
				}
			} else if (shardCount > 0) {
				// 防御性清理任何 shardIndex >= shardCount 的残留活跃租约
				for (var it = state.activeLeases.entrySet().iterator(); it.hasNext(); ) {
					var e = it.next();
					if (e.getValue().shardIndex() >= shardCount) {
						it.remove();
						state.revokedEpochs.add(e.getKey());
						orphans.add(e.getKey());
					}
				}
			}
			state.topologyHash = topologyHash;
			state.shardCount = shardCount;

			var shardActive = new ArrayList<ActiveLeaseRecord>();
			for (var r : state.activeLeases.values()) {
				if (r.shardIndex() == shardIndex)
					shardActive.add(r);
			}
			var revokedCopy = Set.copyOf(state.revokedEpochs);
			return new ElectResult(
					new LeaderSnapshot(newTerm, state.topologyHash, state.shardCount, List.copyOf(shardActive), revokedCopy),
					orphans);
		});

		// D-Direct：将拓扑变更产生的旧活跃租约全部落库吊销墓碑
		for (long orphanEpoch : res.orphanEpochsToRevoke()) {
			revokeInAllFenceDatabases(deploymentId, orphanEpoch, maxSlots);
		}
		return res.snapshot();
	}

	@Override
	public long allocateEpochAndRegisterLease(String deploymentId, int shardIndex, long expectedGcmTerm,
											  int serverId, long instanceId) {
		return updateControl(deploymentId, state -> {
			long curTerm = state.shardTerms.getOrDefault(shardIndex, 0L);
			if (curTerm != expectedGcmTerm) {
				throw new IllegalStateException("GCM term preempted: shard=" + shardIndex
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
		if (permissionEpoch <= 0)
			return;
		// 1. 先在控制面持久化 REVOKED，再写各业务库墓碑（严防切主 RECLAIM 误接纳已吊销会话）。
		updateControl(deploymentId, state -> {
			state.activeLeases.remove(permissionEpoch);
			if (permissionEpoch > state.revokedWatermark)
				state.revokedEpochs.add(permissionEpoch);
			return null;
		});
		// 2. D-Direct：向全部持久化业务库写入全槽位 REVOKED 墓碑。
		revokeInAllFenceDatabases(deploymentId, permissionEpoch, maxSlots);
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
	public boolean hasPersistentFence() {
		return !fenceDatabases.isEmpty();
	}
}
