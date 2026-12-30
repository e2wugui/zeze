package Zeze.Dbh2;

import java.util.Arrays;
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
import Zeze.Dbh2.Master.MasterAgent;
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
import Zeze.Util.FuncLong;
import Zeze.Util.RocksDatabase;
import Zeze.Util.TaskOneByOneByKey;
import Zeze.Util.TaskSpec;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.jspecify.annotations.Nullable;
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
	private static final long MAX_IMPORT_BATCH_BYTES = 4L * 1024 * 1024;
	// 单页 Walk/WalkKey 响应字节预算：防止客户端 proposeLimit=5000 遇大 Value 突破 100MB 协议上限断连
	private static final long DEFAULT_MAX_WALK_RESPONSE_BYTES = 4L * 1024 * 1024;
	private static final int IMPORT_ATTEMPT_BITS = 20;
	static final long MAX_IMPORT_ATTEMPT_IN_TERM = (1L << IMPORT_ATTEMPT_BITS) - 1L;
	static final long MAX_IMPORT_FENCE_TERM = (1L << (63 - IMPORT_ATTEMPT_BITS)) - 1L;
	private final Dbh2Config dbh2Config = new Dbh2Config();
	private volatile long maxWalkResponseBytes = DEFAULT_MAX_WALK_RESPONSE_BYTES;
	private Raft raft;
	private Dbh2StateMachine stateMachine;
	private final @Nullable Dbh2Manager manager;
	private final Locks locks = new Locks();
	private final AtomicBoolean migrationRunning = new AtomicBoolean();
	private long lastAttemptTerm = -1L;
	private long attemptInTerm = 0L;
	private volatile @Nullable Dbh2Agent activeMigrationTargetAgent;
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
			stateMachine = new Dbh2StateMachine(this, CommitAgent.configuredNoDelay(config));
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
		var migTarget = activeMigrationTargetAgent;
		activeMigrationTargetAgent = null;
		if (migTarget != null) {
			try {
				migTarget.close();
			} catch (Exception e) {
				logger.warn("closeRaft: close active migration targetAgent fail. {}", raft.getName(), e);
			}
		}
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

	/** 读完成后二次校验描述符：允许同 bucketId+epoch 的 SERVING<->MIGRATING 切换，仅在冻结/置死或拓扑变更时拦截。 */
	private long checkPostReadDescriptor(Bucket.Descriptor before, Bucket.Descriptor after,
										 long expectedBucketId, long expectedEpoch) {
		if (after == before)
			return 0L;
		if (after.state == Bucket.State.FROZEN)
			return errorCode(eBucketMigrating);
		if (after.state == Bucket.State.DEAD || after.meta == null
				|| after.meta.getBucketId() != expectedBucketId
				|| after.meta.getEpoch() != expectedEpoch) {
			return errorCode(eEpochMismatch);
		}
		return 0L;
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
		Binary value;
		try {
			value = bucket.get(r.Argument.getKey());
		} catch (IllegalStateException ex) {
			if (closed || bucket.getDb().isClosing())
				return Procedure.RaftRetry;
			throw ex;
		}
		if (!isReadLeaseFresh(readTerm))
			return Procedure.RaftRetry;
		long postCheck = checkPostReadDescriptor(d, bucket.getDescriptor(),
				r.Argument.getExpectedBucketId(), r.Argument.getExpectedEpoch());
		if (postCheck != 0L)
			return postCheck;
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

	void setMaxWalkResponseBytesForTest(long bytes) {
		this.maxWalkResponseBytes = Math.max(1L, bytes);
	}

	@FunctionalInterface
	private interface WalkFiller {
		/** 将当前条目加入响应；若已填充至少 1 条且本条会导致响应超预算，返回 false 提前截断本页（bucketEnd=false）。 */
		boolean accept(Binary key, RocksIterator it) throws Exception;
	}

	private boolean walkDesc(Bucket bucket, BBucketMeta.Data meta, Binary exclusiveStartKey, int proposeLimit,
							 Binary prefix, WalkFiller fill) throws Exception {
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
				if (!fill.accept(key, it))
					break;
				count--;
			}
			return bucketEnd || !RocksDatabase.isValidOrThrow(it);
		}
	}

	private boolean walk(Bucket bucket, BBucketMeta.Data meta, Binary exclusiveStartKey, boolean hasExclusiveStartKey,
						 int proposeLimit, boolean desc, Binary prefix, WalkFiller fill) throws Exception {
		if (desc) {
			// 不存在严格小于空键 "" 的键：显式以空键为降序起点时直接返回空结果并标记桶尾
			if (hasExclusiveStartKey && exclusiveStartKey.size() == 0)
				return true;
			return walkDesc(bucket, meta, exclusiveStartKey, proposeLimit, prefix, fill);
		}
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
			if (RocksDatabase.isValidOrThrow(it)
					&& (hasExclusiveStartKey || exclusiveStartKey.size() > 0)
					&& exclusiveStartKey.contentEquals(it.key()))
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
				if (!fill.accept(key, it))
					break;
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
		if ((r.Argument.isHasExclusiveStartKey() || startKey.size() > 0) && !bucket.inBucket(meta, startKey))
			return errorCode(eKeyOutOfRange);
		if (r.Argument.getProposeLimit() <= 0) {
			r.Result.setBucketEnd(true);
			r.SendResult();
			return 0;
		}

		long byteBudget = maxWalkResponseBytes;
		long[] responseBytes = {0L};
		boolean bucketEnd;
		try {
			bucketEnd = walk(bucket, meta, startKey, r.Argument.isHasExclusiveStartKey(), r.Argument.getProposeLimit(),
					r.Argument.isDesc(), r.Argument.getPrefix(), (key, it) -> {
						var val = new Binary(it.value());
						long entryBytes = (long)key.size() + val.size() + 16L;
						if (!r.Result.getKeyValues().isEmpty() && responseBytes[0] + entryBytes > byteBudget)
							return false;
						r.Result.getKeyValues().add(new BWalkKeyValue.Data(key, val));
						responseBytes[0] += entryBytes;
						return true;
					});
		} catch (IllegalStateException ex) {
			if (closed || bucket.getDb().isClosing()) {
				r.Result.getKeyValues().clear();
				return Procedure.RaftRetry;
			}
			throw ex;
		}
		if (!isReadLeaseFresh(readTerm)) {
			r.Result.getKeyValues().clear();
			return Procedure.RaftRetry;
		}
		long postCheck = checkPostReadDescriptor(d, bucket.getDescriptor(),
				r.Argument.getExpectedBucketId(), r.Argument.getExpectedEpoch());
		if (postCheck != 0L) {
			r.Result.getKeyValues().clear();
			return postCheck;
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
		if ((r.Argument.isHasExclusiveStartKey() || startKey.size() > 0) && !bucket.inBucket(meta, startKey))
			return errorCode(eKeyOutOfRange);
		if (r.Argument.getProposeLimit() <= 0) {
			r.Result.setBucketEnd(true);
			r.SendResult();
			return 0;
		}

		long byteBudget = maxWalkResponseBytes;
		long[] responseBytes = {0L};
		boolean bucketEnd;
		try {
			bucketEnd = walk(bucket, meta, startKey, r.Argument.isHasExclusiveStartKey(), r.Argument.getProposeLimit(),
					r.Argument.isDesc(), r.Argument.getPrefix(), (key, it) -> {
						long entryBytes = (long)key.size() + 8L;
						if (!r.Result.getKeys().isEmpty() && responseBytes[0] + entryBytes > byteBudget)
							return false;
						r.Result.getKeys().add(key);
						responseBytes[0] += entryBytes;
						return true;
					});
		} catch (IllegalStateException ex) {
			if (closed || bucket.getDb().isClosing()) {
				r.Result.getKeys().clear();
				return Procedure.RaftRetry;
			}
			throw ex;
		}
		if (!isReadLeaseFresh(readTerm)) {
			r.Result.getKeys().clear();
			return Procedure.RaftRetry;
		}
		long postCheck = checkPostReadDescriptor(d, bucket.getDescriptor(),
				r.Argument.getExpectedBucketId(), r.Argument.getExpectedEpoch());
		if (postCheck != 0L) {
			r.Result.getKeys().clear();
			return postCheck;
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
		if (closed || !raft.isLeaderReady() || manager == null)
			return false;
		var bucket = stateMachine.getBucket();
		if (bucket == null)
			return false;
		var d = bucket.getDescriptor();
		if (d.state != Bucket.State.MIGRATING && d.state != Bucket.State.FROZEN)
			return false;
		if (!migrationRunning.compareAndSet(false, true))
			return false;
		try {
			TaskSpec.ofAction(() -> runMigrationWorker(false, false, 0)).name("Dbh2.ResumeMigration").submitNow();
		} catch (Throwable ex) {
			migrationRunning.set(false);
			logger.warn("resumeMigrationIfNeeded submit fail. raft={}", raft.getName(), ex);
			return false;
		}
		return true;
	}

	/** Split 和显式 Move 沿用原选址规则。 */
	public void tryStartMigration(boolean isMove) {
		tryStartMigration(isMove, 0);
	}

	void tryStartBalanceMove(double bucketLoad) {
		if (bucketLoad > 0 && Double.isFinite(bucketLoad))
			tryStartMigration(true, bucketLoad);
	}

	private void tryStartMigration(boolean isMove, double balanceMoveLoad) {
		if (closed || !raft.isLeaderReady() || manager == null)
			return;
		var bucket = stateMachine.getBucket();
		if (bucket == null || bucket.getState() != Bucket.State.SERVING)
			return;
		if (!migrationRunning.compareAndSet(false, true))
			return;
		try {
			TaskSpec.ofAction(() -> runMigrationWorker(true, isMove, balanceMoveLoad)).name("Dbh2.StartMigration").submitNow();
		} catch (Throwable ex) {
			migrationRunning.set(false);
			logger.warn("tryStartMigration submit fail. raft={} isMove={}", raft.getName(), isMove, ex);
		}
	}

	static boolean isMigratingPlan(Bucket.Descriptor d, long migrationId) {
		return d.state == Bucket.State.MIGRATING && d.activePlan != null
				&& d.activePlan.getMigrationId() == migrationId;
	}

	static boolean isFrozenPlan(Bucket.Descriptor d, long migrationId) {
		return d.state == Bucket.State.FROZEN && d.activePlan != null
				&& d.activePlan.getMigrationId() == migrationId;
	}

	static boolean isFinalizedPlan(Bucket.Descriptor d, BMigrationPlan.Data plan) {
		if (plan.isIsMove())
			return d.state == Bucket.State.DEAD;
		return d.state == Bucket.State.SERVING && d.meta != null
				&& d.meta.getBucketId() == plan.getSourceBucketId()
				&& d.meta.getEpoch() == plan.getNewSourceEpoch();
	}

	/** 为每次迁移尝试生成严格单调递增的导入围栏令牌：单任期内从 1 递增且严格 < 2^20，绝不向高位 term 进位碰撞。 */
	static long encodeImportFenceToken(long raftTerm, long attemptSeq) {
		if (raftTerm <= 0 || raftTerm > MAX_IMPORT_FENCE_TERM)
			throw new IllegalStateException("raftTerm out of fence token range: " + raftTerm);
		if (attemptSeq <= 0 || attemptSeq > MAX_IMPORT_ATTEMPT_IN_TERM)
			throw new IllegalStateException("migration attemptSeq exhausted in term " + raftTerm + ": " + attemptSeq);
		return (raftTerm << IMPORT_ATTEMPT_BITS) | attemptSeq;
	}

	synchronized long nextImportFenceToken(long raftTerm) {
		if (raftTerm != lastAttemptTerm) {
			lastAttemptTerm = raftTerm;
			attemptInTerm = 0L;
		}
		return encodeImportFenceToken(raftTerm, ++attemptInTerm);
	}

	private void runMigrationWorker(boolean startNew, boolean isMove, double balanceMoveLoad) {
		boolean needRetry = false;
		long startTerm = 0L;
		try {
			if (closed || !raft.isLeaderReady() || manager == null)
				return;
			var bucket = stateMachine.getBucket();
			if (bucket == null)
				return;
			long term = raft.getLogSequence().getTerm();
			if (!raft.isLeaderReady() || raft.getLogSequence().getTerm() != term)
				return;
			// 仅在确认当前任期已就绪后才记录 startTerm，确保早退时 startTerm 保持 0L 以便 finally 补偿重入新任期
			startTerm = term;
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
					splitKey = findMiddleKey(bucket, d.meta);
					if (splitKey == null) {
						logger.info("split skipped: bucket has insufficient keys. {}", formatMeta(d.meta));
						return;
					}
				} else if (isBucketEmpty(bucket)) {
					return;
				}
				if (balanceMoveLoad > 0) {
					var selected = manager.getMasterAgent().beginBalanceMove(d.meta, balanceMoveLoad);
					if (selected == null) {
						logger.debug("balance move skipped: no suitable placement for bucket={}", d.meta.getBucketId());
						return;
					}
					plan = selected;
				} else {
					plan = manager.getMasterAgent().beginMigration(
							d.meta.getDatabaseName(), d.meta.getTableName(),
							d.meta.getBucketId(), d.meta.getEpoch(), isMove, splitKey);
				}
				if (closed || !raft.isLeaderReady() || raft.getLogSequence().getTerm() != startTerm)
					return;
				var beginLog = new LogBeginMigration(plan);
				raft.appendLog(beginLog, null, startTerm);
				// 以权威落盘描述符做后置硬断言：防止 appendLog 超时回落 waitLogFateDetermined 后反序列化新实例丢失 applyResultCode
				var afterBegin = bucket.getDescriptor();
				if (beginLog.getApplyResultCode() != 0L || !isMigratingPlan(afterBegin, plan.getMigrationId())) {
					// 仅确认本地并非已在执行同 migrationId 的在途/冻结迁移时才中止 Master，防误杀已推进迁移
					boolean alreadyActiveSamePlan = isMigratingPlan(afterBegin, plan.getMigrationId())
							|| isFrozenPlan(afterBegin, plan.getMigrationId());
					if (!alreadyActiveSamePlan)
						abortAtMasterQuietly(plan);
					else
						needRetry = true;
					return;
				}
				d = afterBegin;
			} else if ((d.state == Bucket.State.MIGRATING || d.state == Bucket.State.FROZEN) && d.activePlan != null) {
				plan = d.activePlan;
				// 恢复路径（MIGRATING 与 FROZEN 均需）：先向 Master 查询终态，避免已中止/已提交的迁移重复向已销毁目标桶导数
				var status = manager.getMasterAgent().queryMigration(
						Objects.requireNonNull(d.meta).getDatabaseName(), d.meta.getTableName(),
						plan.getSourceBucketId(), plan.getSourceEpoch(), plan.getMigrationId());
				if (status.getStatus() == Master.eMigrationCommitted) {
					if (bucket.getState() == Bucket.State.FROZEN) {
						appendFinalizeMigration(plan, startTerm);
					} else {
						logger.warn("queryMigration returned COMMITTED while local state is {}, retry. raft={} migId={}",
								bucket.getState(), raft.getName(), plan.getMigrationId());
						needRetry = true;
					}
					return;
				}
				if (status.getStatus() == Master.eMigrationAborted) {
					appendAbortMigration(plan.getMigrationId(), startTerm);
					return;
				}
			} else {
				return;
			}

			long importFenceToken = nextImportFenceToken(startTerm);
			var progress = new MigrationProgress(plan, startTerm, importFenceToken, manager.getMasterAgent());
			boolean snapshotStreamedThisRun = false;

			// 阶段 2A/2B/3：按当前状态推进导入与激活
			var targetAgent = new Dbh2Agent(plan.getTargetBucket().getRaftConfig(), null, dbh2Config);
			activeMigrationTargetAgent = targetAgent;
			try {
				if (closed)
					return;
				if (bucket.getState() == Bucket.State.MIGRATING) {
					streamSnapshotToTarget(bucket, targetAgent, progress);
					snapshotStreamedThisRun = true;
					if (closed || !raft.isLeaderReady() || raft.getLogSequence().getTerm() != startTerm)
						return;
					var freezeLog = new LogFreezeMigration(plan.getMigrationId());
					raft.appendLog(freezeLog, null, startTerm);
					if (freezeLog.getApplyResultCode() != 0L || !isFrozenPlan(bucket.getDescriptor(), plan.getMigrationId())) {
						needRetry = true;
						return;
					}
				}

				// 阶段 2B 前硬屏障：严禁任何非 FROZEN(plan) 状态穿透到导数/激活/Master 提交，彻底杜绝未冻结活桶丢数
				if (!isFrozenPlan(bucket.getDescriptor(), plan.getMigrationId())) {
					needRetry = !closed && raft.isLeaderReady()
							&& (bucket.getState() == Bucket.State.MIGRATING || bucket.getState() == Bucket.State.FROZEN);
					return;
				}

				// 阶段 2B：FROZEN 等待在途事务归零
				if (!waitNoActiveTransactions(startTerm)) {
					needRetry = !closed && raft.isLeaderReady() && bucket.getState() == Bucket.State.FROZEN;
					return;
				}
				try {
					if (snapshotStreamedThisRun) {
						// 同一轮刚以相同 importFenceToken 完整导入基线快照，只需增量补齐脏键终值
						streamDirtyDeltaToTarget(bucket, targetAgent, progress);
					} else {
						// FROZEN 换主/重试恢复：数据已完全静止，使用更高 importFenceToken 全量重导权威区间（清空半截旧数据）
						streamSnapshotToTarget(bucket, targetAgent, progress);
					}
					// 阶段 3：目标桶激活上线
					targetAgent.activateBucket(plan.getMigrationId(), importFenceToken, plan.getTargetBucket());
				} catch (Dbh2Agent.ImportFencedException fencedEx) {
					// 若前任在激活目标桶后、提交 Master 前崩溃，目标桶已为 SERVING，此处幂等校验激活状态即可直通 Master 提交
					if (closed || !raft.isLeaderReady() || raft.getLogSequence().getTerm() != startTerm)
						return;
					targetAgent.activateBucket(plan.getMigrationId(), importFenceToken, plan.getTargetBucket());
				}
			} finally {
				if (activeMigrationTargetAgent == targetAgent)
					activeMigrationTargetAgent = null;
				try {
					targetAgent.close();
				} catch (Exception ex) {
					logger.warn("close migration targetAgent fail", ex);
				}
			}

			if (closed || !raft.isLeaderReady() || raft.getLogSequence().getTerm() != startTerm)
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
			needRetry = !closed && raft.isLeaderReady() && b != null
					&& (b.getState() == Bucket.State.MIGRATING || b.getState() == Bucket.State.FROZEN);
		} finally {
			migrationRunning.set(false);
			if (needRetry) {
				TaskSpec.ofAction(this::resumeMigrationIfNeeded)
						.name("Dbh2.MigrationRetry").scheduleNow(1_000);
			} else if (!closed && raft.isLeaderReady()) {
				// 若退出期间本节点已在更新任期重新就绪且仍处于 MIGRATING/FROZEN，立即重入恢复，避免等待 120s 巡检
				var b = stateMachine.getBucket();
				if (b != null
						&& (b.getState() == Bucket.State.MIGRATING || b.getState() == Bucket.State.FROZEN)
						&& raft.getLogSequence().getTerm() != startTerm) {
					resumeMigrationIfNeeded();
				}
			}
		}
	}

	private static boolean isBucketEmpty(Bucket bucket) {
		try (var it = bucket.getData().iterator()) {
			it.seekToFirst();
			return !RocksDatabase.isValidOrThrow(it);
		}
	}

	static @Nullable Binary findMiddleKey(Bucket bucket, BBucketMeta.Data meta) throws RocksDBException {
		var keyFirst = meta.getKeyFirst();
		var keyLast = meta.getKeyLast();
		long half = bucket.getData().getKeyNumbers() / 2;
		if (half > 0) {
			try (var it = bucket.getData().iterator()) {
				if (keyFirst.size() == 0)
					it.seekToFirst();
				else
					it.seek(keyFirst.copyIf());
				for (long i = 0; RocksDatabase.isValidOrThrow(it) && i < half; it.next(), ++i) {
					// advance to estimated midpoint
				}
				if (RocksDatabase.isValidOrThrow(it)) {
					var candidate = new Binary(it.key());
					if (candidate.compareTo(keyFirst) > 0
							&& (keyLast.size() == 0 || candidate.compareTo(keyLast) < 0)) {
						return candidate;
					}
				}
			}
		}
		// 估算键数失效或命中边界时退化为精确中位扫描
		long total = 0L;
		try (var it = bucket.getData().iterator()) {
			if (keyFirst.size() == 0)
				it.seekToFirst();
			else
				it.seek(keyFirst.copyIf());
			for (; RocksDatabase.isValidOrThrow(it); it.next()) {
				var k = new Binary(it.key());
				if (keyLast.size() > 0 && k.compareTo(keyLast) >= 0)
					break;
				total++;
			}
		}
		long exactHalf = total / 2;
		if (exactHalf <= 0)
			return null;
		try (var it = bucket.getData().iterator()) {
			if (keyFirst.size() == 0)
				it.seekToFirst();
			else
				it.seek(keyFirst.copyIf());
			for (long i = 0; RocksDatabase.isValidOrThrow(it) && i < exactHalf; it.next(), ++i) {
				// advance to exact midpoint
			}
			while (RocksDatabase.isValidOrThrow(it)) {
				var candidate = new Binary(it.key());
				if (keyLast.size() > 0 && candidate.compareTo(keyLast) >= 0)
					return null;
				if (candidate.compareTo(keyFirst) > 0)
					return candidate;
				it.next();
			}
			return null;
		}
	}

	private void verifyMigrationAuthority(long expectedTerm, String stage) {
		if (closed || !raft.isLeaderReady() || raft.getLogSequence().getTerm() != expectedTerm)
			throw new IllegalStateException("leadership lost during " + stage);
		if (!isReadLeaseFresh(expectedTerm))
			throw new IllegalStateException("read lease expired during " + stage);
	}

	// 每次导入尝试独享；基线和增量连续计数。只在目标桶确认非空批次后上报，不在等待排空时续期。
	final class MigrationProgress {
		final BMigrationPlan.Data plan;
		final long expectedTerm;
		final long token;
		private final @Nullable MasterAgent master;
		private final long intervalNanos = TimeUnit.MILLISECONDS.toNanos(
				Math.max(1L, Math.min(30_000L, dbh2Config.getMigrationTimeoutMs() / 3)));
		private long lastReport = System.nanoTime();
		private long confirmed;
		private long lastReported;

		MigrationProgress(BMigrationPlan.Data plan, long expectedTerm, long token, @Nullable MasterAgent master) {
			this.master = master;
			this.plan = plan;
			this.expectedTerm = expectedTerm;
			this.token = token;
		}

		void report(boolean snapshotComplete) throws Exception {
			if (master == null || confirmed == lastReported
					|| (!snapshotComplete && System.nanoTime() - lastReport < intervalNanos))
				return;
			verifyMigrationAuthority(expectedTerm, "report progress");
			lastReported = confirmed;
			int status = Master.eMigrationInProgress;
			try {
				status = master.reportMigrationProgress(plan, token, confirmed).getStatus();
			} catch (Exception ex) {
				if (ex instanceof InterruptedException || Thread.currentThread().isInterrupted())
					throw ex;
				logger.warn("migration progress report failed. migrationId={} token={} seq={}",
						plan.getMigrationId(), token, confirmed, ex);
			} finally {
				// 单次失败不重导，失败的上报也限频。
				lastReport = System.nanoTime();
			}
			verifyMigrationAuthority(expectedTerm, "progress response");
			if (status != Master.eMigrationInProgress)
				throw new IllegalStateException("migration no longer active: " + plan.getMigrationId() + " status=" + status);
		}
	}

	void streamSnapshotToTarget(Bucket bucket, Dbh2Agent targetAgent, MigrationProgress progress) throws Exception {
		var plan = progress.plan;
		long expectedTerm = progress.expectedTerm;
		// 严禁跨网络 RPC 持有 RocksIterator（避免击穿 RocksDatabase 30s 关库排空预算触发 JNI UAF/SIGSEGV）：
		// 每批扫描满 chunk 并记录游标后立刻关闭迭代器，再在迭代器外校验任期并执行网络导入；
		// MIGRATING 期间的并发变更全部由 meta CF 脏键追踪并在 FROZEN 后回放终值。
		verifyMigrationAuthority(expectedTerm, "snapshot stream");
		var targetMeta = plan.getTargetBucket();
		var keyFirst = plan.isIsMove() ? targetMeta.getKeyFirst() : plan.getSplitKey();
		var keyLast = targetMeta.getKeyLast();
		int batchSize = Math.max(1, dbh2Config.getSplitPutCount());
		var puts = new HashMap<Binary, Binary>(Math.min(batchSize, 1024) * 2);
		var sentAny = false;
		Binary lastKey = null;
		while (true) {
			verifyMigrationAuthority(expectedTerm, "snapshot stream");
			puts.clear();
			long batchBytes = 0L;
			boolean reachedEnd = false;
			try (var it = bucket.getData().iterator()) {
				if (lastKey == null) {
					if (keyFirst.size() == 0)
						it.seekToFirst();
					else
						it.seek(keyFirst.copyIf());
				} else {
					it.seek(lastKey.copyIf());
					if (RocksDatabase.isValidOrThrow(it) && new Binary(it.key()).equals(lastKey))
						it.next();
				}
				while (RocksDatabase.isValidOrThrow(it)) {
					var k = new Binary(it.key());
					if (keyLast.size() > 0 && k.compareTo(keyLast) >= 0) {
						reachedEnd = true;
						break;
					}
					var v = new Binary(it.value());
					long entryBytes = (long)k.size() + v.size();
					if (!puts.isEmpty() && (puts.size() >= batchSize || batchBytes + entryBytes > MAX_IMPORT_BATCH_BYTES))
						break;
					puts.put(k, v);
					lastKey = k;
					batchBytes += entryBytes;
					it.next();
				}
				if (!reachedEnd && !RocksDatabase.isValidOrThrow(it))
					reachedEnd = true;
			}
			if (!puts.isEmpty() || !sentAny) {
				// 至少发送 1 批（哪怕空批）以在目标桶推进 maxSourceTerm 并清空旧任期/旧尝试残留数据；发送前复核租约
				verifyMigrationAuthority(expectedTerm, reachedEnd ? "snapshot stream final chunk" : "snapshot stream");
				sendImportChunk(targetAgent, plan.getMigrationId(), progress.token, puts, null);
				if (!puts.isEmpty()) {
					progress.confirmed++;
					progress.report(false);
				}
				sentAny = true;
			}
			if (reachedEnd)
				break;
		}
		// 并发删除可能使最后一页为空，仍上报之前尚未报告的非空批次。
		progress.report(true);
	}

	void streamDirtyDeltaToTarget(Bucket bucket, Dbh2Agent targetAgent, MigrationProgress progress) throws Exception {
		var plan = progress.plan;
		long expectedTerm = progress.expectedTerm;
		verifyMigrationAuthority(expectedTerm, "dirty delta stream");
		int batchSize = Math.max(1, dbh2Config.getSplitPutCount());
		var puts = new HashMap<Binary, Binary>();
		var deletes = new HashSet<Binary>();
		byte @Nullable [] lastRawMetaKey = null;
		while (true) {
			verifyMigrationAuthority(expectedTerm, "dirty delta stream");
			puts.clear();
			deletes.clear();
			long batchBytes = 0L;
			boolean reachedEnd = false;
			try (var it = bucket.getMeta().iterator()) {
				if (lastRawMetaKey == null) {
					it.seek(new byte[]{Bucket.DIRTY_KEY_PREFIX});
				} else {
					it.seek(lastRawMetaKey);
					if (RocksDatabase.isValidOrThrow(it) && Arrays.equals(it.key(), lastRawMetaKey))
						it.next();
				}
				while (RocksDatabase.isValidOrThrow(it)) {
					var rawKey = it.key();
					var key = Bucket.decodeDirtyKey(rawKey);
					if (key == null) {
						reachedEnd = true;
						break;
					}
					var val = bucket.get(key);
					long entryBytes = (long)key.size() + (val != null ? val.size() : 0);
					if ((!puts.isEmpty() || !deletes.isEmpty())
							&& (puts.size() + deletes.size() >= batchSize || batchBytes + entryBytes > MAX_IMPORT_BATCH_BYTES)) {
						break;
					}
					if (val != null)
						puts.put(key, val);
					else
						deletes.add(key);
					lastRawMetaKey = rawKey;
					batchBytes += entryBytes;
					it.next();
				}
				if (!reachedEnd && !RocksDatabase.isValidOrThrow(it))
					reachedEnd = true;
			}
			if (!puts.isEmpty() || !deletes.isEmpty()) {
				verifyMigrationAuthority(expectedTerm, reachedEnd ? "dirty delta stream final chunk" : "dirty delta stream");
				sendImportChunk(targetAgent, plan.getMigrationId(), progress.token, puts, deletes);
				progress.confirmed++;
				progress.report(false);
			}
			if (reachedEnd)
				break;
		}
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
			if (closed || !raft.isLeaderReady() || raft.getLogSequence().getTerm() != startTerm)
				return false;
			if ((deadlineNanos - System.nanoTime()) <= 0)
				return false;
			//noinspection BusyWait
			Thread.sleep(5);
		}
		return true;
	}

	private void appendFinalizeMigration(BMigrationPlan.Data plan, long startTerm) {
		var log = new LogFinalizeMigration(plan);
		raft.appendLog(log, null, startTerm);
		var bucket = stateMachine.getBucket();
		if (log.getApplyResultCode() != 0L || bucket == null || !isFinalizedPlan(bucket.getDescriptor(), plan)) {
			throw new RuntimeException("LogFinalizeMigration rejected or post-state mismatch rc="
					+ log.getApplyResultCode() + " state=" + (bucket != null ? bucket.getState() : null));
		}
	}

	private void appendAbortMigration(long migrationId, long startTerm) {
		var log = new LogAbortMigration(migrationId);
		raft.appendLog(log, null, startTerm);
		var bucket = stateMachine.getBucket();
		if (log.getApplyResultCode() != 0L || bucket == null || bucket.getState() != Bucket.State.SERVING) {
			throw new RuntimeException("LogAbortMigration rejected or post-state mismatch rc="
					+ log.getApplyResultCode() + " state=" + (bucket != null ? bucket.getState() : null));
		}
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
