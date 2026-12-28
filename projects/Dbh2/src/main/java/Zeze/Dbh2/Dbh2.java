package Zeze.Dbh2;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import Zeze.Builtin.Dbh2.ActivateBucket;
import Zeze.Builtin.Dbh2.BBucketMeta;
import Zeze.Builtin.Dbh2.BImportBatch;
import Zeze.Builtin.Dbh2.BWalkKeyValue;
import Zeze.Builtin.Dbh2.CommitBatch;
import Zeze.Builtin.Dbh2.Get;
import Zeze.Builtin.Dbh2.ImportBatch;
import Zeze.Builtin.Dbh2.InitBucket;
import Zeze.Builtin.Dbh2.Master.BMigrationPlan;
import Zeze.Dbh2.Master.Master;
import Zeze.Builtin.Dbh2.PrepareBatch;
import Zeze.Builtin.Dbh2.UndoBatch;
import Zeze.Builtin.Dbh2.Walk;
import Zeze.Builtin.Dbh2.WalkKey;
import Zeze.Config;
import Zeze.Net.Binary;
import Zeze.Net.Protocol;
import Zeze.Net.ProtocolHandle;
import Zeze.Raft.Agent;
import Zeze.Raft.Raft;
import Zeze.Raft.RaftConfig;
import Zeze.Transaction.DispatchMode;
import Zeze.Transaction.Procedure;
import Zeze.Util.Action0;
import Zeze.Util.Action2;
import Zeze.Util.FuncLong;
import Zeze.Util.RocksDatabase;
import Zeze.Util.TaskOneByOneByKey;
import Zeze.Util.TaskSpec;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.jspecify.annotations.Nullable;
import org.rocksdb.ReadOptions;
import org.rocksdb.RocksDBException;
import org.rocksdb.RocksIterator;

/**
 * Dbh2 单桶 Raft 服务节点：
 * <ul>
 *   <li>读写与 2PC 入口统一校验 {@code (expectedBucketId, expectedEpoch)} 与桶状态；</li>
 *   <li>线性 4 步迁移驱动器（Begin → Snapshot+Freeze+DirtyDelta → Activate+MasterCommit → Finalize），
 *       零内存 prepareQueue 拦截队列、零自定义 WAL 队列、零空值墓碑。</li>
 * </ul>
 */
public class Dbh2 extends AbstractDbh2 implements AutoCloseable {
	private static final Logger logger = LogManager.getLogger(Dbh2.class);
	private final Dbh2Config dbh2Config = new Dbh2Config();
	private Raft raft;
	private Dbh2StateMachine stateMachine;
	private final @Nullable Dbh2Manager manager;
	private final Locks locks = new Locks();
	private final AtomicBoolean migrationRunning = new AtomicBoolean();
	private volatile boolean closed;

	public Locks getLocks() {
		return locks;
	}

	public static String formatMeta(BBucketMeta.@Nullable Data meta) {
		return meta == null ? "" : meta.getDatabaseName() + '.' + meta.getTableName()
				+ "#id=" + meta.getBucketId() + "@e" + meta.getEpoch()
				+ '[' + meta.getKeyFirst() + ',' + meta.getKeyLast() + ')';
	}

	public class Dbh2RaftServer extends Zeze.Raft.Server {
		public Dbh2RaftServer(Raft raft, String name, Config config) {
			super(raft, name, config);
			setInstanceName(raft.getName());
		}

		@Override
		public <P extends Protocol<?>> void dispatchRaftRpcResponse(P p, ProtocolHandle<P> responseHandle,
																	ProtocolFactoryHandle<?> factoryHandle) {
			Raft.executeImportantTask(() -> {
				try {
					responseHandle.handle(p);
				} catch (Exception e) {
					logger.error("", e);
				}
			});
		}

		@Override
		public void dispatchRaftRequest(Protocol<?> p, FuncLong func, String name, Action0 cancel,
										DispatchMode mode) throws Exception {
			if (isQueryRequest(p.getTypeId())) {
				// 读请求不注册事务，直接并发派发
				super.dispatchRaftRequest(p, func, name, cancel, mode);
				return;
			}
			raft.executeUserTask(() -> TaskSpec.ofFunc(func, p).call());
		}
	}

	private static boolean isQueryRequest(long typeId) {
		return typeId == Get.TypeId_ || typeId == Walk.TypeId_ || typeId == WalkKey.TypeId_;
	}

	public Raft getRaft() {
		return raft;
	}

	public Dbh2StateMachine getStateMachine() {
		return stateMachine;
	}

	public @Nullable Dbh2Manager getManager() {
		return manager;
	}

	public Dbh2Config getDbh2Config() {
		return dbh2Config;
	}

	public Dbh2(@Nullable Dbh2Manager manager, String raftName, @Nullable RocksDatabase database,
				RaftConfig raftConf, @Nullable Config config,
				TaskOneByOneByKey taskOneByOne) {
		this.manager = manager;

		var selfNode = raftConf.getNodes().get(raftName);
		if (!selfNode.isSuggestMajority())
			Agent.waitForLeader(raftConf);
		if (config == null)
			config = Config.load();
		config.parseCustomize(this.dbh2Config);

		try {
			stateMachine = new Dbh2StateMachine(this);
			var writeOptions = raftConf.isSyncWrite()
					? RocksDatabase.getSyncWriteOptions() : RocksDatabase.getDefaultWriteOptions();
			stateMachine.setWriteOptions(writeOptions);
			raft = new Raft(stateMachine, raftName, database, raftConf, config,
					"Zeze.Dbh2.Server", Dbh2RaftServer::new, taskOneByOne);
			raft.getServer().getSocketOptions().setInputBufferMaxProtocolSize(100 * 1024 * 1024);
			raft.getServer().getSocketOptions().setOutputBufferMaxSize(100 * 1024 * 1024);
			raft.getRaftConfig().setSnapshotCommitDelayed(true);
			logger.info("newRaft: {}", raft.getName());
			stateMachine.openBucket();

			RegisterProtocols(raft.getServer());
			raft.setOnLeaderReady(this::onLeaderReady);
			raft.setOnFollowerReceiveKeepAlive(() -> stateMachine.setLoadSwitch(true));
			raft.getServer().start();
		} catch (Exception ex) {
			if (null != raft) {
				try {
					raft.shutdown();
				} catch (Exception e) {
					ex.addSuppressed(e);
				}
			}
			if (null != stateMachine) {
				try {
					stateMachine.close();
				} catch (Exception e) {
					ex.addSuppressed(e);
				}
			}
			throw new RuntimeException(ex);
		}
	}

	@Override
	public void close() {
		if (closed)
			return;
		closed = true;
		logger.info("closeRaft: {}", raft.getName());
		Exception first = null;
		try {
			raft.shutdown();
		} catch (Exception e) {
			first = e;
			logger.error("closeRaft: raft.shutdown fail. {}", raft.getName(), e);
		}
		try {
			stateMachine.close();
		} catch (Exception e) {
			logger.error("closeRaft: stateMachine.close fail. {}", raft.getName(), e);
			if (null == first)
				first = e;
		}
		if (null != first)
			throw new RuntimeException(first);
	}

	private boolean isReadLeaseFresh(long expectedTerm) {
		var r = raft;
		if (r == null)
			return true;
		return r.isLeaderQuorumFresh(expectedTerm, r.defaultQuorumLeaseMaxAgeNanos());
	}

	/** 统一校验桶就绪态、冻结态与 (bucketId, epoch)。返回 0 表示放行。 */
	private long checkDescriptorForServing(Bucket.Descriptor d, long expectedBucketId, long expectedEpoch) {
		if (d.state == Bucket.State.UNINITIALIZED || d.state == Bucket.State.IMPORTING || d.meta == null)
			return errorCode(eBucketNotReady);
		if (d.state == Bucket.State.DEAD)
			return errorCode(eEpochMismatch);
		if (d.state == Bucket.State.FROZEN)
			return errorCode(eBucketMigrating);
		if (d.meta.getBucketId() != expectedBucketId || d.meta.getEpoch() != expectedEpoch)
			return errorCode(eEpochMismatch);
		return 0L;
	}

	// --- 桶初始化与迁移导入协议处理 ---

	@Override
	protected long ProcessInitBucketRequest(InitBucket r) {
		var log = new LogInitBucket(r);
		raft.appendLog(log,
				(raftLog, ok) -> r.SendResultCode(Boolean.TRUE.equals(ok) ? log.getApplyResultCode() : Procedure.CancelException));
		return 0;
	}

	@Override
	protected long ProcessImportBatchRequest(ImportBatch r) {
		var log = new LogImportBatch(r);
		raft.appendLog(log,
				(raftLog, ok) -> r.SendResultCode(Boolean.TRUE.equals(ok) ? log.getApplyResultCode() : Procedure.CancelException));
		return 0;
	}

	@Override
	protected long ProcessActivateBucketRequest(ActivateBucket r) {
		var log = new LogActivateBucket(r);
		raft.appendLog(log,
				(raftLog, ok) -> r.SendResultCode(Boolean.TRUE.equals(ok) ? log.getApplyResultCode() : Procedure.CancelException));
		return 0;
	}

	// --- 读协议处理（强线性租约 + Epoch 校验 + 零空值墓碑） ---

	@Override
	protected long ProcessGetRequest(Get r) throws RocksDBException {
		long readTerm = raft != null ? raft.getLogSequence().getTerm() : 0L;
		if (!isReadLeaseFresh(readTerm))
			return Procedure.RaftRetry;
		var bucket = stateMachine.getBucket();
		if (bucket == null)
			return errorCode(eBucketNotReady);
		var d = bucket.getDescriptor();
		long check = checkDescriptorForServing(d, r.Argument.getExpectedBucketId(), r.Argument.getExpectedEpoch());
		if (check != 0L)
			return check;
		var meta = Objects.requireNonNull(d.meta);
		if (!bucket.inBucket(meta, r.Argument.getDatabase(), r.Argument.getTable(), r.Argument.getKey()))
			return errorCode(eKeyOutOfRange);

		stateMachine.counterGet.incrementAndGet();
		var value = bucket.get(r.Argument.getKey());
		if (!isReadLeaseFresh(readTerm))
			return Procedure.RaftRetry;
		var dAfter = bucket.getDescriptor();
		if (dAfter != d) {
			return dAfter.state == Bucket.State.FROZEN
					? errorCode(eBucketMigrating)
					: errorCode(eEpochMismatch);
		}
		if (null == value) {
			r.Result.setNull(true);
		} else {
			r.Result.setValue(value);
			stateMachine.sizeGet.addAndGet(value.size());
		}
		r.SendResult();
		return 0;
	}

	private static @Nullable Binary prefixUpperBound(Binary prefix) {
		var bytes = prefix.toBytes();
		for (var i = bytes.length - 1; i >= 0; --i) {
			if (bytes[i] != -1) {
				++bytes[i];
				return new Binary(bytes, 0, i + 1);
			}
		}
		return null;
	}

	private boolean walkDesc(Bucket bucket, BBucketMeta.Data meta, Binary exclusiveStartKey, int proposeLimit,
							 Binary prefix, Action2<Binary, RocksIterator> fill) throws Exception {
		try (var it = bucket.getData().iterator()) {
			var upper = meta.getKeyLast();
			if (exclusiveStartKey.size() > 0 && (upper.size() == 0 || exclusiveStartKey.compareTo(upper) < 0))
				upper = exclusiveStartKey;
			var prefixUpper = prefix.size() > 0 ? prefixUpperBound(prefix) : null;
			if (prefixUpper != null && (upper.size() == 0 || prefixUpper.compareTo(upper) < 0))
				upper = prefixUpper;
			if (upper.size() == 0)
				it.seekToLast();
			else {
				it.seekForPrev(upper.copyIf());
				if (RocksDatabase.isValidOrThrow(it) && upper.contentEquals(it.key()))
					it.prev();
			}
			var count = proposeLimit;
			var bucketEnd = false;
			var lower = meta.getKeyFirst();
			for (; RocksDatabase.isValidOrThrow(it) && count > 0; it.prev()) {
				var key = new Binary(it.key());
				if (key.compareTo(lower) < 0 || (prefix.size() > 0 && !key.startsWith(prefix))) {
					bucketEnd = true;
					break;
				}
				fill.run(key, it);
				count--;
			}
			return bucketEnd || !RocksDatabase.isValidOrThrow(it);
		}
	}

	private boolean walk(Bucket bucket, BBucketMeta.Data meta, Binary exclusiveStartKey, int proposeLimit,
						 boolean desc, Binary prefix, Action2<Binary, RocksIterator> fill) throws Exception {
		if (desc)
			return walkDesc(bucket, meta, exclusiveStartKey, proposeLimit, prefix, fill);
		try (var it = bucket.getData().iterator()) {
			var lower = meta.getKeyFirst();
			if (exclusiveStartKey.compareTo(lower) > 0)
				lower = exclusiveStartKey;
			if (prefix.compareTo(lower) > 0)
				lower = prefix;
			if (lower.size() == 0)
				it.seekToFirst();
			else
				it.seek(lower.copyIf());
			if (RocksDatabase.isValidOrThrow(it) && exclusiveStartKey.size() > 0 && exclusiveStartKey.contentEquals(it.key()))
				it.next();
			var count = proposeLimit;
			var bucketEnd = false;
			var keyLast = meta.getKeyLast();
			for (; RocksDatabase.isValidOrThrow(it) && count > 0; it.next()) {
				var key = new Binary(it.key());
				if (keyLast.size() > 0 && key.compareTo(keyLast) >= 0) {
					bucketEnd = true;
					break;
				}
				if (prefix.size() > 0 && !key.startsWith(prefix)) {
					bucketEnd = true;
					break;
				}
				fill.run(key, it);
				count--;
			}
			return bucketEnd || !RocksDatabase.isValidOrThrow(it);
		}
	}

	@Override
	protected long ProcessWalkRequest(Walk r) throws Exception {
		long readTerm = raft != null ? raft.getLogSequence().getTerm() : 0L;
		if (!isReadLeaseFresh(readTerm))
			return Procedure.RaftRetry;
		var bucket = stateMachine.getBucket();
		if (bucket == null)
			return errorCode(eBucketNotReady);
		var d = bucket.getDescriptor();
		long check = checkDescriptorForServing(d, r.Argument.getExpectedBucketId(), r.Argument.getExpectedEpoch());
		if (check != 0L)
			return check;
		var meta = Objects.requireNonNull(d.meta);
		var startKey = r.Argument.getExclusiveStartKey();
		if (startKey.size() > 0 && !bucket.inBucket(meta, startKey))
			return errorCode(eKeyOutOfRange);

		var bucketEnd = walk(bucket, meta, startKey, r.Argument.getProposeLimit(),
				r.Argument.isDesc(), r.Argument.getPrefix(),
				(key, it) -> r.Result.getKeyValues().add(new BWalkKeyValue.Data(key, new Binary(it.value()))));
		if (!isReadLeaseFresh(readTerm)) {
			r.Result.getKeyValues().clear();
			return Procedure.RaftRetry;
		}
		var dAfter = bucket.getDescriptor();
		if (dAfter != d) {
			r.Result.getKeyValues().clear();
			return dAfter.state == Bucket.State.FROZEN
					? errorCode(eBucketMigrating)
					: errorCode(eEpochMismatch);
		}
		r.Result.setBucketEnd(bucketEnd);
		r.SendResult();
		return 0;
	}

	@Override
	protected long ProcessWalkKeyRequest(WalkKey r) throws Exception {
		long readTerm = raft != null ? raft.getLogSequence().getTerm() : 0L;
		if (!isReadLeaseFresh(readTerm))
			return Procedure.RaftRetry;
		var bucket = stateMachine.getBucket();
		if (bucket == null)
			return errorCode(eBucketNotReady);
		var d = bucket.getDescriptor();
		long check = checkDescriptorForServing(d, r.Argument.getExpectedBucketId(), r.Argument.getExpectedEpoch());
		if (check != 0L)
			return check;
		var meta = Objects.requireNonNull(d.meta);
		var startKey = r.Argument.getExclusiveStartKey();
		if (startKey.size() > 0 && !bucket.inBucket(meta, startKey))
			return errorCode(eKeyOutOfRange);

		var bucketEnd = walk(bucket, meta, startKey, r.Argument.getProposeLimit(),
				r.Argument.isDesc(), r.Argument.getPrefix(),
				(key, it) -> r.Result.getKeys().add(key));
		if (!isReadLeaseFresh(readTerm)) {
			r.Result.getKeys().clear();
			return Procedure.RaftRetry;
		}
		var dAfter = bucket.getDescriptor();
		if (dAfter != d) {
			r.Result.getKeys().clear();
			return dAfter.state == Bucket.State.FROZEN
					? errorCode(eBucketMigrating)
					: errorCode(eEpochMismatch);
		}
		r.Result.setBucketEnd(bucketEnd);
		r.SendResult();
		return 0;
	}

	// --- 2PC 写协议处理 ---

	@Override
	protected long ProcessPrepareBatchRequest(PrepareBatch r) {
		var bucket = stateMachine.getBucket();
		if (bucket == null)
			return errorCode(eBucketNotReady);
		var d = bucket.getDescriptor();
		long check = checkDescriptorForServing(d, r.Argument.getExpectedBucketId(), r.Argument.getExpectedEpoch());
		if (check != 0L)
			return check;
		var tid = r.Argument.getBatch().getTid();
		if (stateMachine.getTransactions().containsKey(tid) || stateMachine.isAbortedTid(tid))
			return errorCode(eDuplicateTid);

		var log = new LogPrepareBatch(r);
		raft.appendLog(log,
				(raftLog, ok) -> r.SendResultCode(Boolean.TRUE.equals(ok) ? log.getApplyResultCode() : Procedure.CancelException));
		return 0;
	}

	@Override
	protected long ProcessCommitBatchRequest(CommitBatch r) {
		raft.appendLog(new LogCommitBatch(r),
				(raftLog, ok) -> r.SendResultCode(Boolean.TRUE.equals(ok) ? 0 : Procedure.CancelException));
		return 0;
	}

	@Override
	protected long ProcessUndoBatchRequest(UndoBatch r) {
		raft.appendLog(new LogUndoBatch(r),
				(raftLog, ok) -> r.SendResultCode(Boolean.TRUE.equals(ok) ? 0 : Procedure.CancelException));
		return 0;
	}

	// --- 线性 4 步迁移驱动器（全在普通工作池执行，绝不阻塞 Raft 线程） ---

	private void onLeaderReady() {
		stateMachine.setLoadSwitch(true);
		resumeMigrationIfNeeded();
	}

	/** Leader 就绪或 loadMonitor 巡检调用：若处于 MIGRATING/FROZEN 且无在飞工作线程，异步恢复。 */
	boolean resumeMigrationIfNeeded() {
		if (closed || !raft.isLeader() || manager == null)
			return false;
		var bucket = stateMachine.getBucket();
		if (bucket == null)
			return false;
		var d = bucket.getDescriptor();
		if (d.state != Bucket.State.MIGRATING && d.state != Bucket.State.FROZEN)
			return false;
		if (!migrationRunning.compareAndSet(false, true))
			return false;
		TaskSpec.ofAction(() -> runMigrationWorker(false, false)).name("Dbh2.ResumeMigration").submitNow();
		return true;
	}

	/** 供 loadMonitor 发起新一轮 Split 或 Move。 */
	public void tryStartMigration(boolean isMove) {
		if (closed || !raft.isLeader() || manager == null)
			return;
		var bucket = stateMachine.getBucket();
		if (bucket == null || bucket.getState() != Bucket.State.SERVING)
			return;
		if (!migrationRunning.compareAndSet(false, true))
			return;
		TaskSpec.ofAction(() -> runMigrationWorker(true, isMove)).name("Dbh2.StartMigration").submitNow();
	}

	private void runMigrationWorker(boolean startNew, boolean isMove) {
		boolean needRetry = false;
		try {
			if (closed || !raft.isLeader() || manager == null)
				return;
			var bucket = stateMachine.getBucket();
			if (bucket == null)
				return;
			long startTerm = raft.getLogSequence().getTerm();
			var d = bucket.getDescriptor();

			BMigrationPlan.Data plan;
			if (d.state == Bucket.State.SERVING) {
				if (!startNew || d.meta == null)
					return;
				if (manager.getMasterAgent().checkFreeManager() < dbh2Config.getRaftClusterCount()) {
					logger.warn("migration skipped: not enough free managers. isMove={}", isMove);
					return;
				}
				bucket.getData().compact();
				Binary splitKey = Binary.Empty;
				if (!isMove) {
					splitKey = findMiddleKey(bucket);
					if (splitKey == null) {
						logger.info("split skipped: bucket has insufficient keys. {}", formatMeta(d.meta));
						return;
					}
				} else if (isBucketEmpty(bucket)) {
					return;
				}
				plan = manager.getMasterAgent().beginMigration(
						d.meta.getDatabaseName(), d.meta.getTableName(),
						d.meta.getBucketId(), d.meta.getEpoch(), isMove, splitKey);
				if (closed || !raft.isLeader() || raft.getLogSequence().getTerm() != startTerm)
					return;
				var beginLog = new LogBeginMigration(plan);
				raft.appendLog(beginLog, null, startTerm);
				if (beginLog.getApplyResultCode() != 0L) {
					abortAtMasterQuietly(plan);
					return;
				}
				d = bucket.getDescriptor();
			} else if ((d.state == Bucket.State.MIGRATING || d.state == Bucket.State.FROZEN) && d.activePlan != null) {
				plan = d.activePlan;
			} else {
				return;
			}

			// 恢复路径：先向 Master 查询终态，避免重复导入已提交或已中止的迁移
			if (d.state == Bucket.State.FROZEN) {
				var status = manager.getMasterAgent().queryMigration(
						d.meta.getDatabaseName(), d.meta.getTableName(),
						plan.getSourceBucketId(), plan.getSourceEpoch(), plan.getMigrationId());
				if (status.getStatus() == Master.eMigrationCommitted) {
					appendFinalizeMigration(plan, startTerm);
					return;
				}
				if (status.getStatus() == Master.eMigrationAborted) {
					appendAbortMigration(plan.getMigrationId(), startTerm);
					return;
				}
			}

			// 阶段 2A：快照拷贝（仅在 MIGRATING 态执行，期间线上正常服务，脏键持续记录在 meta CF）
			var targetAgent = new Dbh2Agent(plan.getTargetBucket().getRaftConfig(), null, dbh2Config);
			try {
				if (bucket.getState() == Bucket.State.MIGRATING) {
					streamSnapshotToTarget(bucket, plan, targetAgent, startTerm);
					if (closed || !raft.isLeader() || raft.getLogSequence().getTerm() != startTerm)
						return;
					var freezeLog = new LogFreezeMigration(plan.getMigrationId());
					raft.appendLog(freezeLog, null, startTerm);
					if (freezeLog.getApplyResultCode() != 0L) {
						needRetry = true;
						return;
					}
				}

				// 阶段 2B：FROZEN 等待在途事务归零 -> 推脏键终值（put + 真 delete）
				if (!waitNoActiveTransactions(startTerm)) {
					needRetry = !closed && raft.isLeader() && bucket.getState() == Bucket.State.FROZEN;
					return;
				}
				streamDirtyDeltaToTarget(bucket, plan, targetAgent, startTerm);

				// 阶段 3：目标桶激活上线 + Master 唯一原子拓扑提交
				targetAgent.activateBucket(plan.getMigrationId(), startTerm, plan.getTargetBucket());
			} finally {
				try {
					targetAgent.close();
				} catch (Exception ex) {
					logger.warn("close migration targetAgent fail", ex);
				}
			}

			if (closed || !raft.isLeader() || raft.getLogSequence().getTerm() != startTerm)
				return;
			var commitStatus = manager.getMasterAgent().commitMigration(
					plan.getTargetBucket().getDatabaseName(),
					plan.getTargetBucket().getTableName(),
					plan.getSourceBucketId(), plan.getSourceEpoch(), plan.getMigrationId());
			if (commitStatus.getStatus() == Master.eMigrationAborted) {
				appendAbortMigration(plan.getMigrationId(), startTerm);
				return;
			}

			// 阶段 4：源桶本地收缩/置死与清理
			appendFinalizeMigration(plan, startTerm);
		} catch (Exception ex) {
			logger.warn("runMigrationWorker fail, will retry if still migrating. raft={}", raft.getName(), ex);
			var b = stateMachine.getBucket();
			needRetry = !closed && raft.isLeader() && b != null
					&& (b.getState() == Bucket.State.MIGRATING || b.getState() == Bucket.State.FROZEN);
		} finally {
			migrationRunning.set(false);
			if (needRetry) {
				TaskSpec.ofAction(this::resumeMigrationIfNeeded)
						.name("Dbh2.MigrationRetry").scheduleNow(1_000);
			}
		}
	}

	private static boolean isBucketEmpty(Bucket bucket) {
		try (var it = bucket.getData().iterator()) {
			it.seekToFirst();
			return !RocksDatabase.isValidOrThrow(it);
		}
	}

	private static @Nullable Binary findMiddleKey(Bucket bucket) throws RocksDBException {
		var keyNumbers = bucket.getData().getKeyNumbers();
		long half = keyNumbers / 2;
		if (half <= 0)
			return null;
		try (var it = bucket.getData().iterator()) {
			it.seekToFirst();
			for (long i = 0; RocksDatabase.isValidOrThrow(it) && i < half; it.next(), ++i) {
				// advance to midpoint
			}
			if (!RocksDatabase.isValidOrThrow(it))
				return null;
			return new Binary(it.key());
		}
	}

	private void streamSnapshotToTarget(Bucket bucket, BMigrationPlan.Data plan,
										Dbh2Agent targetAgent, long sourceTerm) throws Exception {
		var rocksDb = bucket.getDb().getRocksDb();
		var snapshot = rocksDb.getSnapshot();
		try (var readOpts = new ReadOptions().setSnapshot(snapshot);
			 var it = rocksDb.newIterator(bucket.getData().getCfHandle(), readOpts)) {
			if (plan.isIsMove())
				it.seekToFirst();
			else
				it.seek(plan.getSplitKey().copyIf());

			int batchSize = Math.max(1, dbh2Config.getSplitPutCount());
			var puts = new HashMap<Binary, Binary>(batchSize * 2);
			var sentAny = false;
			for (; RocksDatabase.isValidOrThrow(it); it.next()) {
				if (closed || !raft.isLeader() || raft.getLogSequence().getTerm() != sourceTerm)
					throw new IllegalStateException("leadership lost during snapshot stream");
				if (!isReadLeaseFresh(sourceTerm))
					throw new IllegalStateException("read lease expired during snapshot stream");
				puts.put(new Binary(it.key()), new Binary(it.value()));
				if (puts.size() >= batchSize) {
					sendImportChunk(targetAgent, plan.getMigrationId(), sourceTerm, puts, null);
					puts.clear();
					sentAny = true;
				}
			}
			if (!puts.isEmpty() || !sentAny) {
				// 至少发送 1 批（哪怕空批）以在目标桶推进 maxSourceTerm 并清空旧任期残留数据
				sendImportChunk(targetAgent, plan.getMigrationId(), sourceTerm, puts, null);
			}
		} finally {
			rocksDb.releaseSnapshot(snapshot);
		}
	}

	private void streamDirtyDeltaToTarget(Bucket bucket, BMigrationPlan.Data plan,
										  Dbh2Agent targetAgent, long sourceTerm) throws Exception {
		var dirtyKeys = new ArrayList<Binary>();
		try (var it = bucket.getMeta().iterator()) {
			it.seek(new byte[]{2});
			for (; RocksDatabase.isValidOrThrow(it); it.next()) {
				var k = Bucket.decodeDirtyKey(it.key());
				if (k == null)
					break;
				dirtyKeys.add(k);
			}
		}
		if (dirtyKeys.isEmpty())
			return;
		int batchSize = Math.max(1, dbh2Config.getSplitPutCount());
		var puts = new HashMap<Binary, Binary>();
		var deletes = new HashSet<Binary>();
		for (var key : dirtyKeys) {
			if (closed || !raft.isLeader() || raft.getLogSequence().getTerm() != sourceTerm)
				throw new IllegalStateException("leadership lost during dirty delta stream");
			var val = bucket.get(key);
			if (val != null)
				puts.put(key, val);
			else
				deletes.add(key);
			if (puts.size() + deletes.size() >= batchSize) {
				sendImportChunk(targetAgent, plan.getMigrationId(), sourceTerm, puts, deletes);
				puts.clear();
				deletes.clear();
			}
		}
		if (!puts.isEmpty() || !deletes.isEmpty())
			sendImportChunk(targetAgent, plan.getMigrationId(), sourceTerm, puts, deletes);
	}

	private static void sendImportChunk(Dbh2Agent targetAgent, long migrationId, long sourceTerm,
										HashMap<Binary, Binary> puts, @Nullable HashSet<Binary> deletes) {
		var arg = new BImportBatch.Data();
		arg.setMigrationId(migrationId);
		arg.setSourceTerm(sourceTerm);
		arg.getPuts().putAll(puts);
		if (deletes != null)
			arg.getDeletes().addAll(deletes);
		targetAgent.importBatch(arg);
	}

	private boolean waitNoActiveTransactions(long startTerm) throws InterruptedException {
		long deadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(dbh2Config.getBucketMaxTime());
		while (!stateMachine.getTransactions().isEmpty()) {
			if (closed || !raft.isLeader() || raft.getLogSequence().getTerm() != startTerm)
				return false;
			if (System.nanoTime() >= deadlineNanos)
				return false;
			//noinspection BusyWait
			Thread.sleep(5);
		}
		return true;
	}

	private void appendFinalizeMigration(BMigrationPlan.Data plan, long startTerm) {
		var log = new LogFinalizeMigration(plan);
		raft.appendLog(log, null, startTerm);
		if (log.getApplyResultCode() != 0L)
			throw new RuntimeException("LogFinalizeMigration rejected rc=" + log.getApplyResultCode());
	}

	private void appendAbortMigration(long migrationId, long startTerm) {
		var log = new LogAbortMigration(migrationId);
		raft.appendLog(log, null, startTerm);
	}

	private void abortAtMasterQuietly(BMigrationPlan.Data plan) {
		if (manager == null)
			return;
		try {
			manager.getMasterAgent().abortMigration(
					plan.getTargetBucket().getDatabaseName(),
					plan.getTargetBucket().getTableName(),
					plan.getSourceBucketId(), plan.getSourceEpoch(), plan.getMigrationId());
		} catch (Exception ex) {
			logger.warn("abortAtMasterQuietly fail: migrationId={}", plan.getMigrationId(), ex);
		}
	}
}
