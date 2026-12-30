package Zeze.Dbh2.Master;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import Zeze.Builtin.Dbh2.BBucketMeta;
import Zeze.Builtin.Dbh2.Master.AbortMigration;
import Zeze.Builtin.Dbh2.Master.BeginMigration;
import Zeze.Builtin.Dbh2.Master.BMigrationPlan;
import Zeze.Builtin.Dbh2.Master.CommitMigration;
import Zeze.Builtin.Dbh2.Master.CreateBucket;
import Zeze.Builtin.Dbh2.Master.DestroyBucket;
import Zeze.Builtin.Dbh2.Master.QueryMigration;
import Zeze.Dbh2.Dbh2Agent;
import Zeze.Dbh2.Master.MasterTable.ActiveMigration;
import Zeze.Dbh2.Master.MasterTable.Data;
import Zeze.IModule;
import Zeze.Net.Binary;
import Zeze.Serialize.ByteBuffer;
import Zeze.Util.OutObject;
import Zeze.Util.RocksDatabase;
import Zeze.Util.Task;
import Zeze.Util.TaskCompletionSource;
import Zeze.Util.TaskSpec;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.jspecify.annotations.Nullable;
import org.rocksdb.RocksDBException;

/**
 * Master 单数据库元数据存储：仅维护一份权威主表（含单槽位在途迁移与已提交历史），彻底消除影子表与乱序结算问题。
 */
public class MasterDatabase {
	private static final Logger logger = LogManager.getLogger(MasterDatabase.class);
	private static final class RefLock extends ReentrantLock {
		int refs;
	}

	private final String databaseName;
	private final RocksDatabase rocksDb;
	private final ConcurrentHashMap<String, MasterTable.Data> tables = new ConcurrentHashMap<>();
	// 按表名引用计数串行化首次建表流程（与 tables 隔离，成功/失败路径归零自动回收零泄漏）
	private final ConcurrentHashMap<String, RefLock> creatingTableLocks = new ConcurrentHashMap<>();
	// WAL 同步失败时，本实例仍可能读到旧值。重新打开数据库前禁止覆盖该表的发布结果。
	private final Set<String> uncertainPublications = ConcurrentHashMap.newKeySet();
	private final RocksDatabase.Table rocksTables;
	// 独立列族精确记录 (tableName, sourceBucketId, sourceEpoch) -> committedMigrationId（无淘汰上限，精确区分同 epoch 中止/提交）
	private final RocksDatabase.Table rocksCommittedMigrations;
	private final RocksDatabase.Table rocksPendingDestroy;
	private final RocksDatabase.Table rocksRetiredMoveSources;

	// destroying 保证同桶串行执行。确认按 Manager 身份跨轮次保留，Master 重启后从空集合重新确认。
	record DestroyTask(BBucketMeta.Data bucket, boolean retired, long queuedNanos, Set<String> confirmedManagers) {
		DestroyTask(BBucketMeta.Data bucket, boolean retired, long queuedNanos) {
			this(bucket, retired, queuedNanos, new HashSet<>());
		}

		boolean isDue(long nowNanos, long bucketMaxTimeMs) {
			return !retired || nowNanos - queuedNanos >= TimeUnit.MILLISECONDS.toNanos(
					Math.max(bucketMaxTimeMs, 30 * 60_000L));
		}
	}

	// 未发布桶在创建失败或重启后立即回收；已提交 Move 的源桶从提交或重启时起等待宽限期。
	private final ConcurrentHashMap<Long, DestroyTask> pendingDestroy = new ConcurrentHashMap<>();
	private final Set<Long> destroying = ConcurrentHashMap.newKeySet();
	private volatile boolean closed;
	// 正在锁外建目标桶的 sourceBucketId 预占位集合，避免持 table.lock() 跨 30s CreateBucket/InitBucket RPC
	private final ConcurrentHashMap<String, Set<Long>> inFlightMigrations = new ConcurrentHashMap<>();
	private final Master master;

	// Zeze.Dbh2.Master.SyncWrite=true 时为新建桶生成的 raft.xml 启用 SyncWrite
	private static final boolean SYNC_WRITE_RAFT = Boolean.parseBoolean(
			System.getProperty("Zeze.Dbh2.Master.SyncWrite", "false"));

	public MasterDatabase(Master master, String databaseName) {
		RocksDatabase opening = null;
		try {
			this.master = master;
			this.databaseName = databaseName;
			opening = new RocksDatabase(Path.of(master.getHome(), databaseName).toString());
			rocksDb = opening;
			rocksTables = rocksDb.getOrAddTable("tables");
			rocksCommittedMigrations = rocksDb.getOrAddTable("committed_migrations");

			rocksPendingDestroy = rocksDb.getOrAddTable("pending_destroy_buckets");
			rocksRetiredMoveSources = rocksDb.getOrAddTable("retired_move_sources");
			loadDestroyTasks(rocksPendingDestroy, false);
			loadDestroyTasks(rocksRetiredMoveSources, true);
			try (var it = rocksTables.iterator()) {
				long loadNowMs = System.currentTimeMillis();
				for (it.seekToFirst(); RocksDatabase.isValidOrThrow(it); it.next()) {
					var tableName = new String(it.key(), StandardCharsets.UTF_8);
					var bTable = new MasterTable.Data();
					bTable.decodeFromRocks(ByteBuffer.Wrap(it.value()), loadNowMs);
					tables.put(tableName, bTable);
					logger.info("table loaded: {}.{} buckets={}", databaseName, tableName, bTable.buckets.size());
				}
			}
		} catch (Throwable ex) {
			if (opening != null) {
				try {
					opening.close();
				} catch (Throwable cleanup) {
					ex.addSuppressed(cleanup);
				}
			}
			throw Task.forceThrow(ex);
		}
	}

	public String getDatabaseName() {
		return databaseName;
	}

	public @Nullable Data getTable(String tableName) {
		return tables.get(tableName);
	}

	public BBucketMeta.@Nullable Data locateBucket(String tableName, Binary key) {
		var bTable = getTable(tableName);
		return null != bTable ? bTable.locate(key) : null;
	}

	public void close() {
		closed = true;
		logger.info("closeDb: {}, {}", master.getHome(), databaseName);
		rocksDb.close();
	}

	public ConcurrentHashMap<String, MasterTable.Data> getTables() {
		return tables;
	}

	private Set<Long> inFlightMigrationSet(String tableName) {
		return inFlightMigrations.computeIfAbsent(tableName, __ -> new HashSet<>());
	}

	public @Nullable Data createTable(String tableName, OutObject<Boolean> outIsNew) throws Exception {
		if (!Master.isValidTableName(tableName))
			throw new IllegalArgumentException("invalid table name: " + tableName);
		outIsNew.value = false;
		var existing = tables.get(tableName);
		if (existing != null && existing.created) {
			logger.info("create table exist: {}.{}", databaseName, tableName);
			return existing;
		}

		var createLock = creatingTableLocks.compute(tableName, (k, existingLock) -> {
			var rl = existingLock != null ? existingLock : new RefLock();
			rl.refs++;
			return rl;
		});
		createLock.lock();
		try {
			requirePublicationCertain(tableName);
			existing = tables.get(tableName);
			if (existing != null && existing.created) {
				logger.info("create table exist: {}.{}", databaseName, tableName);
				return existing;
			}

			var managers = master.choiceManagers();
			if (managers.size() < master.getDbh2Config().getRaftClusterCount()) {
				logger.warn("managers.size({}) < raftClusterCount({})",
						managers.size(), master.getDbh2Config().getRaftClusterCount());
				return null;
			}

			var table = new MasterTable.Data();
			var bucket = new BBucketMeta.Data();
			bucket.setBucketId(master.nextBucketId());
			bucket.setEpoch(1L);
			bucket.setDatabaseName(databaseName);
			bucket.setTableName(tableName);
			bucket.setKeyFirst(Binary.Empty);
			bucket.setKeyLast(Binary.Empty);

			var raftNames = buildRaftConfig(bucket, managers);
			table.buckets.put(bucket.getKeyFirst(), bucket);
			saveDestroyIntent(bucket);
			try {
				createBucketRafts(managers, bucket, raftNames);
				initBucket(bucket, 0L);
			} catch (Throwable t) {
				queueDestroy(bucket);
				throw Task.forceThrow(t);
			}
			table.created = true;
			try {
				saveTableAndDestroyIntents(tableName, table, bucket, List.of());
			} catch (Throwable t) {
				uncertainPublications.add(tableName);
				throw Task.forceThrow(t);
			}
			tables.put(tableName, table);
			outIsNew.value = true;
			logger.info("create table new: {}.{}", databaseName, tableName);
			return table;
		} finally {
			createLock.unlock();
			creatingTableLocks.computeIfPresent(tableName, (k, rl) -> --rl.refs == 0 ? null : rl);
		}
	}

	/**
	 * 阶段 1：为源桶创建目标桶（初始态 IMPORTING(migrationId)）并登记在途迁移计划。
	 * 幂等：若同 sourceBucketId + sourceEpoch 已有在途迁移，直接返回既有计划。
	 */
	public long beginMigration(BeginMigration r) throws Exception {
		var arg = r.Argument;
		var tableName = arg.getTableName();
		var table = tables.get(tableName);
		if (null == table)
			return master.errorCode(Master.eTableNotFound);

		var inFlight = inFlightMigrationSet(tableName);
		BBucketMeta.Data srcSnapshot;
		table.lock();
		try {
			requirePublicationCertain(tableName);
			var src = table.findByBucketId(arg.getSourceBucketId());
			if (src == null)
				return master.errorCode(Master.eEpochMismatch);
			if (src.getEpoch() != arg.getSourceEpoch())
				return master.errorCode(Master.eEpochMismatch);

			var existing = table.activeMigrations.get(src.getBucketId());
			if (existing != null) {
				r.Result = existing.plan.copy();
				r.SendResult();
				return 0;
			}

			if (!arg.isIsMove()) {
				var splitKey = arg.getSplitKey();
				if (splitKey.size() == 0
						|| splitKey.compareTo(src.getKeyFirst()) <= 0
						|| (src.getKeyLast().size() > 0 && splitKey.compareTo(src.getKeyLast()) >= 0)) {
					logger.warn("beginMigration invalid splitKey={} for src=[{},{})",
							splitKey, src.getKeyFirst(), src.getKeyLast());
					return master.errorCode(Master.eEpochMismatch);
				}
			}
			if (!inFlight.add(src.getBucketId()))
				return master.errorCode(Master.eMigrationActive);
			srcSnapshot = src.copy();
		} finally {
			table.unlock();
		}

		// 锁外建目标桶 Raft 并初始化为 IMPORTING(migrationId)
		BBucketMeta.Data pending = null;
		try {
			boolean balance = arg.isIsMove() && arg.getBalanceMoveLoad() != 0;
			var managers = balance
					? master.choiceBalanceMoveManagers(r.getSender(), srcSnapshot.getHost2Raft().keySet(),
							arg.getBalanceMoveLoad())
					: master.choiceSmallLoadManagers();
			if (managers.size() < master.getDbh2Config().getRaftClusterCount()) {
				if (balance)
					return master.errorCode(Master.eNoBalanceBenefit);
				logger.info("beginMigration too few managers: {}.{}", databaseName, tableName);
				return master.errorCode(Master.eTooFewManager);
			}
			long migrationId = master.nextMigrationId();
			long targetBucketId = master.nextBucketId();
			long newEpoch = srcSnapshot.getEpoch() + 1;

			var target = new BBucketMeta.Data();
			target.setBucketId(targetBucketId);
			target.setEpoch(newEpoch);
			target.setDatabaseName(databaseName);
			target.setTableName(tableName);
			target.setKeyFirst(arg.isIsMove() ? srcSnapshot.getKeyFirst() : arg.getSplitKey());
			target.setKeyLast(srcSnapshot.getKeyLast());

			var raftNames = buildRaftConfig(target, managers);
			saveDestroyIntent(target);
			pending = target;
			createBucketRafts(managers, target, raftNames);
			initBucket(target, migrationId);

			var plan = new BMigrationPlan.Data();
			plan.setMigrationId(migrationId);
			plan.setSourceBucketId(srcSnapshot.getBucketId());
			plan.setSourceEpoch(srcSnapshot.getEpoch());
			plan.setIsMove(arg.isIsMove());
			plan.setSplitKey(arg.isIsMove() ? Binary.Empty : arg.getSplitKey());
			plan.setTargetBucket(target);
			plan.setNewSourceEpoch(newEpoch);

			table.lock();
			try {
				requirePublicationCertain(tableName);
				var srcNow = table.findByBucketId(srcSnapshot.getBucketId());
				if (srcNow == null || srcNow.getEpoch() != srcSnapshot.getEpoch())
					return master.errorCode(Master.eEpochMismatch);
				if (table.activeMigrations.containsKey(srcNow.getBucketId()))
					return master.errorCode(Master.eMigrationActive);

				var active = new ActiveMigration(plan, System.currentTimeMillis());
				table.activeMigrations.put(srcNow.getBucketId(), active);
				// 从尝试发布开始，只能由重启恢复后的持久化意图决定失败时是否回收。
				pending = null;
				try {
					saveTableAndDestroyIntents(tableName, table, target, List.of());
				} catch (Throwable ex) {
					uncertainPublications.add(tableName);
					table.activeMigrations.remove(srcNow.getBucketId());
					throw ex;
				}
			} finally {
				table.unlock();
			}

			r.Result = plan.copy();
			r.SendResult();
			return 0;
		} finally {
			try {
				if (pending != null)
					queueDestroy(pending);
			} finally {
				table.lock();
				try {
					inFlight.remove(srcSnapshot.getBucketId());
				} finally {
					table.unlock();
				}
			}
		}
	}

	private static byte[] committedMigrationKey(String tableName, long sourceBucketId, long sourceEpoch) {
		var nameBytes = tableName.getBytes(StandardCharsets.UTF_8);
		var out = new byte[nameBytes.length + 1 + 16];
		System.arraycopy(nameBytes, 0, out, 0, nameBytes.length);
		out[nameBytes.length] = 0;
		ByteBuffer.longBeHandler.set(out, nameBytes.length + 1, sourceBucketId);
		ByteBuffer.longBeHandler.set(out, nameBytes.length + 9, sourceEpoch);
		return out;
	}

	/**
	 * 基于持久化独立列族 committed_migrations 精确判定非活跃迁移终局：
	 * 仅当 (tableName, sourceBucketId, sourceEpoch) 实际提交的 migrationId 精确等于查询 migrationId 时返 COMMITTED；
	 * 彻底解决同 epoch 中止 A 后提交 B 误判 A 为 COMMITTED、及未知 sourceBucketId 误判问题，且无 256 淘汰上限。
	 */
	private int resolveInactiveMigrationStatus(String tableName, long sourceBucketId,
											   long sourceEpoch, long migrationId) throws RocksDBException {
		if (sourceEpoch <= 0 || migrationId <= 0)
			return Master.eMigrationAborted;
		var raw = rocksCommittedMigrations.get(committedMigrationKey(tableName, sourceBucketId, sourceEpoch));
		if (raw != null && raw.length == 8 && ByteBuffer.ToLongBE(raw, 0) == migrationId)
			return Master.eMigrationCommitted;
		return Master.eMigrationAborted;
	}

	/**
	 * 阶段 3（唯一拓扑原子提交点）：单批次更新主表区间、递增 Epoch 并持久化已提交 migrationId。
	 */
	public long commitMigration(CommitMigration r) throws Exception {
		var arg = r.Argument;
		var tableName = arg.getTableName();
		var table = tables.get(tableName);
		if (null == table)
			return master.errorCode(Master.eTableNotFound);

		table.lock();
		try {
			requirePublicationCertain(tableName);
			var active = table.activeMigrations.get(arg.getSourceBucketId());
			if (active == null || active.plan.getMigrationId() != arg.getMigrationId()) {
				r.Result.setStatus(resolveInactiveMigrationStatus(
						tableName, arg.getSourceBucketId(), arg.getSourceEpoch(), arg.getMigrationId()));
				r.SendResult();
				return 0;
			}

			var plan = active.plan;
			var src = table.findByBucketId(plan.getSourceBucketId());
			if (src == null || src.getEpoch() != plan.getSourceEpoch()) {
				r.Result.setStatus(resolveInactiveMigrationStatus(
						tableName, plan.getSourceBucketId(), plan.getSourceEpoch(), plan.getMigrationId()));
				r.SendResult();
				return 0;
			}

			// 主拓扑、提交历史及 Move 旧源桶回收记录同批提交。Split 保留源桶。
			var retired = plan.isIsMove() ? src.copy() : null;
			var oldAtSrcKey = table.buckets.get(src.getKeyFirst());
			var target = plan.getTargetBucket();
			var oldAtTargetKey = table.buckets.get(target.getKeyFirst());
			var write = new MigrationWrite();
			try {
				if (plan.isIsMove()) {
					table.buckets.put(src.getKeyFirst(), target);
				} else {
					var newSrc = src.copy();
					newSrc.setKeyLast(plan.getSplitKey());
					newSrc.setEpoch(plan.getNewSourceEpoch());
					table.buckets.put(newSrc.getKeyFirst(), newSrc);
					table.buckets.put(target.getKeyFirst(), target);
				}
				table.activeMigrations.remove(plan.getSourceBucketId());
				saveTableAndCommittedMigrationRocks(tableName, table, plan, retired, write);
			} finally {
				if (!write.committed) {
					if (oldAtSrcKey != null)
						table.buckets.put(src.getKeyFirst(), oldAtSrcKey);
					if (!plan.isIsMove()) {
						if (oldAtTargetKey != null)
							table.buckets.put(target.getKeyFirst(), oldAtTargetKey);
						else
							table.buckets.remove(target.getKeyFirst());
					}
					table.activeMigrations.put(plan.getSourceBucketId(), active);
				} else if (retired != null)
					pendingDestroy.put(retired.getBucketId(), new DestroyTask(retired, true, System.nanoTime()));
			}

			logger.info("commitMigration ok: {}.{} migrationId={} isMove={} srcBucket={} targetBucket={} newEpoch={}",
					databaseName, tableName, plan.getMigrationId(), plan.isIsMove(),
					plan.getSourceBucketId(), target.getBucketId(), plan.getNewSourceEpoch());
			r.Result.setStatus(Master.eMigrationCommitted);
			r.Result.setPlan(plan.copy());
			r.SendResult();
			return 0;
		} finally {
			table.unlock();
		}
	}

	/** 中止尚未提交的在途迁移并异步销毁未暴露的孤儿目标桶。 */
	public long abortMigration(AbortMigration r) throws Exception {
		var arg = r.Argument;
		var tableName = arg.getTableName();
		var table = tables.get(tableName);
		if (null == table)
			return master.errorCode(Master.eTableNotFound);

		var write = new MigrationWrite();
		BBucketMeta.Data orphanTarget = null;
		table.lock();
		try {
			requirePublicationCertain(tableName);
			var active = table.activeMigrations.get(arg.getSourceBucketId());
			if (active != null && active.plan.getMigrationId() == arg.getMigrationId()) {
				orphanTarget = active.plan.getTargetBucket().copy();
				abortPlans(tableName, table, List.of(active), List.of(orphanTarget), write);
			}
		} finally {
			table.unlock();
			if (write.committed && orphanTarget != null)
				queueDestroy(orphanTarget);
		}
		r.SendResult();
		return 0;
	}

	private void abortPlans(String tableName, Data table, List<ActiveMigration> plans,
							List<BBucketMeta.Data> orphans, MigrationWrite write) throws RocksDBException {
		try {
			for (var m : plans)
				table.activeMigrations.remove(m.plan.getSourceBucketId());
			saveTableAndDestroyIntents(tableName, table, null, orphans, write);
		} finally {
			if (!write.committed) {
				for (var m : plans)
					table.activeMigrations.put(m.plan.getSourceBucketId(), m);
			}
		}
	}

	/** 供源桶换主/重启后查询迁移终态（IN_PROGRESS / COMMITTED / ABORTED）。 */
	public long queryMigration(QueryMigration r) throws Exception {
		var arg = r.Argument;
		var table = tables.get(arg.getTableName());
		if (null == table)
			return master.errorCode(Master.eTableNotFound);

		table.lock();
		try {
			var active = table.activeMigrations.get(arg.getSourceBucketId());
			if (active != null && active.plan.getMigrationId() == arg.getMigrationId()) {
				if (arg.getSourceEpoch() == active.plan.getSourceEpoch())
					active.reportProgress(arg.getImportFenceToken(), arg.getProgressSeq());
				r.Result.setStatus(Master.eMigrationInProgress);
				r.Result.setPlan(active.plan.copy());
				r.SendResult();
				return 0;
			}
			r.Result.setStatus(resolveInactiveMigrationStatus(
					arg.getTableName(), arg.getSourceBucketId(), arg.getSourceEpoch(), arg.getMigrationId()));
			r.SendResult();
			return 0;
		} finally {
			table.unlock();
		}
	}

	/** 周期中止连续无导入进展的在途迁移，绝不触碰主表在役桶。 */
	public int abortStaleMigrations() {
		long nowNanos = System.nanoTime();
		long timeoutNanos = TimeUnit.MILLISECONDS.toNanos(master.getDbh2Config().getMigrationTimeoutMs());
		int aborted = 0;
		for (var e : tables.entrySet()) {
			var tableName = e.getKey();
			var table = e.getValue();
			var orphans = new ArrayList<BBucketMeta.Data>();
			var write = new MigrationWrite();
			table.lock();
			try {
				if (uncertainPublications.contains(tableName))
					continue;
				var stale = new ArrayList<ActiveMigration>();
				for (var m : table.activeMigrations.values()) {
					if ((nowNanos - m.lastProgressNanos) >= timeoutNanos) {
						stale.add(m);
						orphans.add(m.plan.getTargetBucket().copy());
					}
				}
				if (!stale.isEmpty()) {
					abortPlans(tableName, table, stale, orphans, write);
					for (var m : stale) {
						logger.warn("abortStaleMigrations aborted stale migrationId={} table={}.{} ageMs={} idleMs={}",
								m.plan.getMigrationId(), databaseName, tableName,
								TimeUnit.NANOSECONDS.toMillis(nowNanos - m.createTimeNanos),
								TimeUnit.NANOSECONDS.toMillis(nowNanos - m.lastProgressNanos));
					}
				}
			} catch (Exception ex) {
				logger.error("abortStaleMigrations failed: {}.{} committed={}", databaseName, tableName, write.committed, ex);
			} finally {
				table.unlock();
				if (write.committed) {
					aborted += orphans.size();
					for (var orphan : orphans)
						queueDestroy(orphan);
				}
			}
		}
		return aborted;
	}

	private ArrayList<String> buildRaftConfig(BBucketMeta.Data bucket, ArrayList<Master.Manager> managers) throws RocksDBException {
		bucket.getHost2Raft().clear();
		var sbRaft = new StringBuilder();
		sbRaft.append("<?xml version=\"1.0\" encoding=\"utf-8\"?>\n\n");
		sbRaft.append("<raft Name=\"RaftName\"");
		if (SYNC_WRITE_RAFT)
			sbRaft.append(" SyncWrite=\"true\"");
		sbRaft.append(">\n");
		var raftNames = new ArrayList<String>(managers.size());
		for (var e : managers) {
			sbRaft.append("    <node Host=\"").append(e.data.getDbh2RaftAcceptorName()).append('"');
			var portId = master.nextBucketPortId(e.data.getDbh2RaftAcceptorName());
			sbRaft.append(" Port=\"").append(portId).append('"');
			sbRaft.append(" ProxyHost=\"").append(e.data.getDbh2RaftAcceptorName()).append('"');
			sbRaft.append(" ProxyPort=\"").append(e.data.getPort()).append("\"/>\n");
			var raftName = e.data.getDbh2RaftAcceptorName() + "_" + portId;
			raftNames.add(raftName);
			bucket.getHost2Raft().put(e.identity(), raftName);
		}
		sbRaft.append("</raft>");
		bucket.setRaftConfig(sbRaft.toString());
		return raftNames;
	}

	private static void createBucketRafts(ArrayList<Master.Manager> managers,
										  BBucketMeta.Data bucket, ArrayList<String> raftNames) {
		var rpcs = new ArrayList<CreateBucket>();
		var futures = new ArrayList<TaskCompletionSource<?>>();
		for (var i = 0; i < managers.size(); ++i) {
			var r = new CreateBucket();
			r.Argument.assign(bucket);
			r.Argument.setRaftConfig(bucket.getRaftConfig().replace("RaftName", raftNames.get(i)));
			rpcs.add(r);
			futures.add(r.SendForWait(managers.get(i).socket, 30_000));
		}
		Throwable firstError = null;
		for (var j = 0; j < futures.size(); ++j) {
			try {
				futures.get(j).await();
				var rc = rpcs.get(j).getResultCode();
				if (rc != 0 && firstError == null)
					firstError = new RuntimeException("CreateBucket fail. manager="
							+ managers.get(j).data.getDbh2RaftAcceptorName() + " rc=" + IModule.getErrorCode(rc));
			} catch (Throwable ex) {
				if (firstError == null)
					firstError = ex;
				else
					firstError.addSuppressed(ex);
			}
		}
		if (firstError != null)
			throw Task.forceThrow(firstError);
	}

	private void requirePublicationCertain(String tableName) {
		if (uncertainPublications.contains(tableName))
			throw new IllegalStateException("Publication uncertain until Master restart: " + databaseName + "." + tableName);
	}

	private static byte[] destroyKey(long id) {
		var key = new byte[8];
		ByteBuffer.longBeHandler.set(key, 0, id);
		return key;
	}

	void saveDestroyIntent(BBucketMeta.Data target) throws RocksDBException {
		var value = ByteBuffer.Allocate();
		target.encode(value);
		rocksPendingDestroy.put(RocksDatabase.getSyncWriteOptions(), destroyKey(target.getBucketId()), value.Copy());
	}

	// 仅 commit 调用本身抛出异常时结果未决。写前失败可重试，写后归还 Batch 失败仍须完成回收登记。
	private final class MigrationWrite {
		boolean committed;

		void commit(String tableName, RocksDatabase.Batch batch) throws RocksDBException {
			var options = RocksDatabase.getSyncWriteOptions();
			try {
				batch.commit(options);
			} catch (Throwable ex) {
				uncertainPublications.add(tableName);
				throw ex;
			}
			committed = true;
		}
	}

	RocksDatabase.Batch borrowMetadataBatch() throws RocksDBException {
		return rocksDb.borrowBatch();
	}

	// 首次建表或登记迁移计划时撤销预写的清理记录；中止迁移时原子加入清理记录。
	void saveTableAndDestroyIntents(String tableName, Data table, BBucketMeta.@Nullable Data created,
									List<BBucketMeta.Data> aborted) throws RocksDBException {
		saveTableAndDestroyIntents(tableName, table, created, aborted, new MigrationWrite());
	}

	private void saveTableAndDestroyIntents(String tableName, Data table, BBucketMeta.@Nullable Data created,
											List<BBucketMeta.Data> aborted, MigrationWrite write) throws RocksDBException {
		try (var batch = borrowMetadataBatch()) {
			rocksTables.put(batch, tableName.getBytes(StandardCharsets.UTF_8), table.encodeForRocks().Copy());
			if (created != null)
				rocksPendingDestroy.delete(batch, destroyKey(created.getBucketId()));
			for (var target : aborted) {
				var value = ByteBuffer.Allocate();
				target.encode(value);
				rocksPendingDestroy.put(batch, destroyKey(target.getBucketId()), value.Copy());
			}
			write.commit(tableName, batch);
		}
	}

	private void loadDestroyTasks(RocksDatabase.Table records, boolean retired) throws RocksDBException {
		try (var it = records.iterator()) {
			for (it.seekToFirst(); RocksDatabase.isValidOrThrow(it); it.next()) {
				var bucket = new BBucketMeta.Data();
				bucket.decode(ByteBuffer.Wrap(it.value()));
				// 单调时钟不跨进程持久化，Master 重启后给旧源桶完整宽限期。
				pendingDestroy.put(bucket.getBucketId(), new DestroyTask(bucket, retired, System.nanoTime()));
			}
		}
	}

	private void queueDestroy(BBucketMeta.Data target) {
		var task = new DestroyTask(target, false, System.nanoTime());
		pendingDestroy.put(target.getBucketId(), task);
		scheduleDestroy(task);
	}

	void retryPendingDestroys() {
		retryPendingDestroys(System.nanoTime());
	}

	void retryPendingDestroys(long nowNanos) {
		long bucketMaxTimeMs = master.getDbh2Config().getBucketMaxTime();
		for (var task : pendingDestroy.values()) {
			if (task.isDue(nowNanos, bucketMaxTimeMs))
				scheduleDestroy(task);
		}
	}

	private void scheduleDestroy(DestroyTask task) {
		long id = task.bucket().getBucketId();
		if (closed || !destroying.add(id))
			return;
		try {
			TaskSpec.ofAction(() -> {
				try {
					if (!closed && pendingDestroy.get(id) == task && destroyBucketReplicas(task) && !closed) {
						var records = task.retired() ? rocksRetiredMoveSources : rocksPendingDestroy;
						records.delete(RocksDatabase.getSyncWriteOptions(), destroyKey(id));
						pendingDestroy.remove(id, task);
					}
				} catch (Exception ex) {
					logger.warn("destroy target failed: db={} bucket={}", databaseName, id, ex);
				} finally {
					destroying.remove(id);
				}
			}).name("Master.DestroyBucketReplicas").submitNow();
		} catch (Exception ex) {
			destroying.remove(id);
			logger.warn("schedule destroy failed: db={} bucket={}", databaseName, id, ex);
		}
	}

	private boolean destroyBucketReplicas(DestroyTask task) {
		var bucket = task.bucket();
		var tableName = bucket.getTableName();
		boolean success = !bucket.getHost2Raft().isEmpty();
		for (var e : bucket.getHost2Raft().entrySet()) {
			if (task.confirmedManagers().contains(e.getKey()))
				continue;
			var manager = master.findManagerByIdentity(e.getKey());
			if (manager == null) {
				success = false;
				continue;
			}
			var r = new DestroyBucket();
			r.Argument.assign(bucket);
			r.Argument.setRaftConfig(bucket.getRaftConfig().replace("RaftName", e.getValue()));
			try {
				r.SendForWait(manager.socket, 30_000).await();
				if (r.getResultCode() == 0)
					task.confirmedManagers().add(e.getKey());
				else {
					success = false;
					logger.warn("destroyBucketReplicas fail. db={} table={} manager={} rc={}",
							databaseName, tableName, e.getKey(), IModule.getErrorCode(r.getResultCode()));
				}
			} catch (Exception ex) {
				success = false;
				logger.warn("destroyBucketReplicas await fail. db={} table={} manager={}",
						databaseName, tableName, e.getKey(), ex);
			}
		}
		return success;
	}

	private static void initBucket(BBucketMeta.Data bucket, long migrationId) throws Exception {
		logger.info("initBucket: bucketId={} epoch={} migrationId={}",
				bucket.getBucketId(), bucket.getEpoch(), migrationId);
		var agent = new Dbh2Agent(bucket.getRaftConfig());
		try {
			agent.initBucket(bucket, migrationId);
		} finally {
			agent.close();
		}
	}

	private void saveTableRocks(String tableName, MasterTable.Data table) throws RocksDBException {
		saveTableAndDestroyIntents(tableName, table, null, List.of());
	}

	private void saveTableAndCommittedMigrationRocks(String tableName, MasterTable.Data table,
											BMigrationPlan.Data plan, BBucketMeta.@Nullable Data retired, MigrationWrite write)
			throws RocksDBException {
		var bbValue = table.encodeForRocks();
		var key = tableName.getBytes(StandardCharsets.UTF_8);
		var migKey = committedMigrationKey(tableName, plan.getSourceBucketId(), plan.getSourceEpoch());
		var migVal = new byte[8];
		ByteBuffer.longBeHandler.set(migVal, 0, plan.getMigrationId());
		try (var batch = borrowMetadataBatch()) {
			rocksTables.put(batch, key, 0, key.length, bbValue.Bytes, 0, bbValue.WriteIndex);
			rocksCommittedMigrations.put(batch, migKey, 0, migKey.length, migVal, 0, migVal.length);
			if (retired != null) {
				var value = ByteBuffer.Allocate();
				retired.encode(value);
				rocksRetiredMoveSources.put(batch, destroyKey(retired.getBucketId()), value.Copy());
			}
			write.commit(tableName, batch);
		}
	}
}
