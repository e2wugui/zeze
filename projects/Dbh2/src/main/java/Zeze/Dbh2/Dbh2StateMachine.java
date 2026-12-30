package Zeze.Dbh2;

import java.io.File;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantLock;
import Zeze.Builtin.Dbh2.BActivateBucket;
import Zeze.Builtin.Dbh2.BImportBatch;
import Zeze.Builtin.Dbh2.BInitBucket;
import Zeze.Builtin.Dbh2.BPrepareBatch;
import Zeze.Builtin.Dbh2.Master.BMigrationPlan;
import Zeze.Net.Binary;
import Zeze.Raft.IRaftRpc;
import Zeze.Raft.Log;
import Zeze.Raft.LogSequence;
import Zeze.Raft.RaftLog;
import Zeze.Raft.RaftRetryException;
import Zeze.Raft.RocksCheckpoint;
import Zeze.Raft.UniqueRequestState;
import Zeze.Serialize.ByteBuffer;
import Zeze.Transaction.LeaseFence;
import Zeze.Transaction.Procedure;
import Zeze.Util.Random;
import Zeze.Util.RocksDatabase;
import Zeze.Util.Task;
import Zeze.Util.TaskSpec;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.jspecify.annotations.Nullable;
import org.rocksdb.RocksDBException;
import org.rocksdb.WriteOptions;

/**
 * Dbh2 桶的 Raft 状态机：
 * <ul>
 *   <li>6 态单描述符生命周期（UNINITIALIZED / IMPORTING / SERVING / MIGRATING / FROZEN / DEAD）；</li>
 *   <li>纯终局 2PC（onTimer 调用协调者原子 Resolve，无 undonePending 墓碑复活中间态）；</li>
 *   <li>原子水位与去重存根同批提交。</li>
 * </ul>
 */
public class Dbh2StateMachine extends Zeze.Raft.StateMachine {
	private static final Logger logger = LogManager.getLogger(Dbh2StateMachine.class);
	private volatile @Nullable Bucket bucket;
	private volatile WriteOptions writeOptions = RocksDatabase.getDefaultWriteOptions();
	private volatile @Nullable Dbh2AppliedState appliedState;
	private final ReentrantLock applyLock = new ReentrantLock();
	// 延迟释放事务锁与内存槽位：确保 RocksDB WriteBatch 落盘可见后才移除 transactions 并释放 Lockey
	private @Nullable Long removeTidAfterApply;
	private @Nullable Dbh2Transaction closeAfterApply;
	private final ConcurrentHashMap<Long, Dbh2Transaction> transactions = new ConcurrentHashMap<>();

	// 终局回滚 tid 的确定性持久化有界屏障（仅在 Raft apply 单线程与持 applyLock 的 close/open 修改）：
	// 随 WriteBatch 同批落盘到 meta CF，跨重启/快照完全一致，拦截晚于 UndoBatch 到达的迟到 PrepareBatch
	private static final int MAX_ABORTED_TIDS = 65_536;
	private final ConcurrentHashMap.KeySetView<Long, Boolean> abortedTids = ConcurrentHashMap.newKeySet();
	private final ArrayDeque<long[]> abortedTidOrder = new ArrayDeque<>();
	private long abortedSeq = 0L;

	// onTimer 端点失败退避与单 tid 重复提交/回滚限流
	private static final long DEAD_COORDINATOR_BACKOFF_NANOS = TimeUnit.SECONDS.toNanos(10);
	private static final long TIMER_ACTION_MIN_INTERVAL_NANOS = TimeUnit.SECONDS.toNanos(5);
	private static final int TIMER_RESOLVE_TIMEOUT_MAX_MS = 5_000;
	private final ConcurrentHashMap<String, Long> deadCoordinatorBackoffUntilNanos = new ConcurrentHashMap<>();
	private final ConcurrentHashMap<Long, Long> timerActionLastSentNanos = new ConcurrentHashMap<>();

	private volatile @Nullable Future<?> timer;
	private volatile @Nullable CommitAgent commitAgent;
	private final @Nullable Dbh2 dbh2;
	private final @Nullable Boolean commitAgentNoDelay;

	final AtomicLong counterGet = new AtomicLong();
	private final AtomicLong counterPut = new AtomicLong();
	final AtomicLong sizeGet = new AtomicLong();
	private final AtomicLong sizePut = new AtomicLong();
	private final AtomicLong counterDelete = new AtomicLong();
	private final AtomicLong counterPrepareBatch = new AtomicLong();
	private final AtomicLong counterCommitBatch = new AtomicLong();
	private final AtomicLong counterUndoBatch = new AtomicLong();

	private long lastGet;
	private long lastPut;
	private long lastSizeGet;
	private long lastSizePut;
	private long lastDelete;
	private long lastPrepareBatch;
	private long lastCommitBatch;
	private long lastUndoBatch;
	private long lastReportNanos = System.nanoTime();
	private boolean loadSwitch = false;
	private final ReentrantLock loadLock = new ReentrantLock();

	public Dbh2StateMachine(@Nullable Dbh2 dbh2) {
		this(dbh2, null);
	}

	Dbh2StateMachine(@Nullable Dbh2 dbh2, @Nullable Boolean commitAgentNoDelay) {
		this.dbh2 = dbh2;
		this.commitAgentNoDelay = commitAgentNoDelay;

		super.addFactory(LogPrepareBatch.TypeId_, LogPrepareBatch::new);
		super.addFactory(LogCommitBatch.TypeId_, LogCommitBatch::new);
		super.addFactory(LogUndoBatch.TypeId_, LogUndoBatch::new);
		super.addFactory(LogInitBucket.TypeId_, LogInitBucket::new);
		super.addFactory(LogImportBatch.TypeId_, LogImportBatch::new);
		super.addFactory(LogActivateBucket.TypeId_, LogActivateBucket::new);
		super.addFactory(LogBeginMigration.TypeId_, LogBeginMigration::new);
		super.addFactory(LogFreezeMigration.TypeId_, LogFreezeMigration::new);
		super.addFactory(LogFinalizeMigration.TypeId_, LogFinalizeMigration::new);
		super.addFactory(LogAbortMigration.TypeId_, LogAbortMigration::new);
	}

	private long err(int code) {
		return dbh2 != null ? dbh2.errorCode(code) : Zeze.IModule.errorCode(AbstractDbh2.ModuleId, code);
	}

	boolean isAbortedTid(long tid) {
		return abortedTids.contains(tid);
	}

	private void recordAbortedTid(long tid) throws RocksDBException {
		if (abortedTids.add(tid)) {
			long seq = ++abortedSeq;
			abortedTidOrder.addLast(new long[]{tid, seq});
			var b = requireBucket();
			b.putAbortedTidOrder(seq, tid);
			while (abortedTidOrder.size() > MAX_ABORTED_TIDS) {
				var oldest = abortedTidOrder.pollFirst();
				if (oldest != null) {
					abortedTids.remove(oldest[0]);
					b.deleteAbortedTidOrder(oldest[1]);
				}
			}
		}
	}

	private void loadAbortedTids(Bucket targetBucket) throws RocksDBException {
		abortedTids.clear();
		abortedTidOrder.clear();
		abortedSeq = 0L;
		try (var it = targetBucket.getMeta().iterator()) {
			it.seek(new byte[]{Bucket.ABORTED_ORDER_PREFIX});
			for (; RocksDatabase.isValidOrThrow(it); it.next()) {
				var k = it.key();
				if (k.length != 9 || k[0] != Bucket.ABORTED_ORDER_PREFIX)
					break;
				var v = it.value();
				if (v.length != 8)
					continue;
				long seq = ByteBuffer.ToLongBE(k, 1);
				long tid = ByteBuffer.ToLongBE(v, 0);
				abortedTids.add(tid);
				abortedTidOrder.addLast(new long[]{tid, seq});
				if (seq > abortedSeq)
					abortedSeq = seq;
			}
		}
	}

	public void setLoadSwitch(boolean value) {
		loadLock.lock();
		try {
			if (loadSwitch == value)
				return;
			load();
			loadSwitch = value;
		} finally {
			loadLock.unlock();
		}
	}

	public double load() {
		return sampleLoad().load();
	}

	record LoadSample(@Nullable Bucket bucket, boolean enabled, double load) {
	}

	static float loadWindowSeconds(long elapsedNanos) {
		return Math.max(elapsedNanos / 1_000_000_000.0f, 0.001f);
	}

	// 同一统计窗口内读取开关和计数，避免刚启用统计时把上一窗口的零值当成有效样本。
	LoadSample sampleLoad() {
		loadLock.lock();
		try {
			var b = bucket;
			if (b == null)
				return new LoadSample(null, false, 0.0);
			var now = System.nanoTime();
			var elapse = loadWindowSeconds(now - lastReportNanos);
			lastReportNanos = now;

			var nowGet = counterGet.get();
			var nowPut = counterPut.get();
			var nowSizeGet = sizeGet.get();
			var nowSizePut = sizePut.get();
			var nowDelete = counterDelete.get();
			var nowPrepareBatch = counterPrepareBatch.get();
			var nowCommitBatch = counterCommitBatch.get();
			var nowUndoBatch = counterUndoBatch.get();

			var diffGet = nowGet - lastGet;
			var diffPut = nowPut - lastPut;
			var diffSizeGet = nowSizeGet - lastSizeGet;
			var diffSizePut = nowSizePut - lastSizePut;
			var diffDelete = nowDelete - lastDelete;
			var diffPrepareBatch = nowPrepareBatch - lastPrepareBatch;
			var diffCommitBatch = nowCommitBatch - lastCommitBatch;
			var diffUndoBatch = nowUndoBatch - lastUndoBatch;

			if (diffGet > 0 || diffPut > 0 || diffDelete > 0 || diffSizeGet > 0 || diffSizePut > 0
					|| diffPrepareBatch > 0 || diffCommitBatch > 0 || diffUndoBatch > 0) {
				lastGet = nowGet;
				lastPut = nowPut;
				lastSizeGet = nowSizeGet;
				lastSizePut = nowSizePut;
				lastDelete = nowDelete;
				lastPrepareBatch = nowPrepareBatch;
				lastCommitBatch = nowCommitBatch;
				lastUndoBatch = nowUndoBatch;

				var avgGet = diffGet / elapse;
				var avgPut = diffPut / elapse;
				var avgDelete = diffDelete / elapse;
				logger.info("load: {} get={} put={} getSize={} putSize={} delete={} prepare={} commit={} undo={}",
						Dbh2.formatMeta(b.getBucketMeta()), avgGet, avgPut,
						diffSizeGet / elapse, diffSizePut / elapse, avgDelete,
						diffPrepareBatch / elapse, diffCommitBatch / elapse, diffUndoBatch / elapse);
				return new LoadSample(b, loadSwitch, loadSwitch ? (avgPut + avgDelete) + avgGet * 0.01 : 0.0);
			}
			return new LoadSample(b, loadSwitch, 0.0);
		} finally {
			loadLock.unlock();
		}
	}

	private Bucket requireBucket() {
		return Objects.requireNonNull(bucket, "bucket is not open");
	}

	public @Nullable Bucket getBucket() {
		return bucket;
	}

	public ConcurrentHashMap<Long, Dbh2Transaction> getTransactions() {
		return transactions;
	}

	public void openBucket() {
		applyLock.lock();
		try {
			if (bucket != null)
				return;
			// 局部完整构建并装载元数据、在途事务与协调客户端后再一次性发布，
			// 避免部分初始化失败遗留半成品、泄漏 Lockey/句柄或提前暴露未就绪 bucket
			//noinspection DataFlowIssue
			var openingBucket = new Bucket(getRaft().getRaftConfig());
			Dbh2AppliedState openingAppliedState;
			var openingTransactions = new HashMap<Long, Dbh2Transaction>();
			CommitAgent openingCommitAgent = null;
			try {
				openingBucket.setWriteOptions(writeOptions);
				openingAppliedState = new Dbh2AppliedState(openingBucket.getDb());
				loadAbortedTids(openingBucket);
				loadTransactions(openingBucket, openingTransactions);
				if (commitAgent == null)
					openingCommitAgent = new CommitAgent(false, CommitAgent.DEFAULT_CONNECT_TIMEOUT_MS, commitAgentNoDelay);
			} catch (Throwable ex) {
				for (var tran : openingTransactions.values()) {
					try {
						tran.close();
					} catch (Throwable cleanup) {
						ex.addSuppressed(cleanup);
					}
				}
				abortedTids.clear();
				abortedTidOrder.clear();
				abortedSeq = 0L;
				if (openingCommitAgent != null) {
					try {
						openingCommitAgent.stop();
					} catch (Throwable cleanup) {
						ex.addSuppressed(cleanup);
					}
				}
				try {
					openingBucket.close();
				} catch (Throwable cleanup) {
					ex.addSuppressed(cleanup);
				}
				throw Task.forceThrow(ex);
			}
			transactions.putAll(openingTransactions);
			if (openingCommitAgent != null)
				commitAgent = openingCommitAgent;
			appliedState = openingAppliedState;
			bucket = openingBucket;
			if (null == timer) {
				var period = getRaft().getRaftConfig().getAppendEntriesTimeout() + 200;
				var delay = Random.getInstance().nextLong(period);
				timer = TaskSpec.ofAction(this::onTimer).schedulePeriodNow(delay, period);
			}
		} finally {
			applyLock.unlock();
		}
	}

	public void setWriteOptions(WriteOptions options) {
		applyLock.lock();
		try {
			writeOptions = options;
			var b = bucket;
			if (b != null)
				b.setWriteOptions(options);
		} finally {
			applyLock.unlock();
		}
	}

	@Override
	public boolean hasAtomicAppliedState() {
		return true;
	}

	@Override
	public @Nullable AppliedWatermark readAppliedWatermark() throws RocksDBException {
		var state = appliedState;
		return state != null ? state.readWatermark() : null;
	}

	@Override
	public @Nullable UniqueRequestState getUniqueAppliedStub(IRaftRpc rpc) throws RocksDBException {
		var state = appliedState;
		if (state == null)
			throw new RaftRetryException("Dbh2StateMachine closed/restoring");
		return state.getUniqueAppliedStub(rpc);
	}

	@Override
	public void removeExpiredUniqueStubTables(long expired) throws Exception {
		var state = appliedState;
		if (state != null)
			state.removeExpiredUniqueStubTables(expired);
	}

	@Override
	public void apply(RaftLog holder) throws Exception {
		var heartbeat = isHeartbeatLog(holder);
		applyLock.lock();
		try {
			requireBucket().beginApply();
			removeTidAfterApply = null;
			closeAfterApply = null;
			try {
				if (!heartbeat)
					super.apply(holder);
				var batch = requireBucket().getBatch();
				Objects.requireNonNull(appliedState).addToBatch(holder, batch);
				batch.commit(requireBucket().getWriteOptions());
				requireBucket().publishPendingDescriptor();
				if (removeTidAfterApply != null) {
					transactions.remove(removeTidAfterApply);
					removeTidAfterApply = null;
				}
				if (closeAfterApply != null) {
					closeAfterApply.close();
					closeAfterApply = null;
				}
			} catch (Throwable e) {
				logger.fatal("dbh2 apply failed at index={}", holder.getIndex(), e);
				Objects.requireNonNull(getRaft()).fatalKill();
				throw Task.forceThrow(e);
			} finally {
				removeTidAfterApply = null;
				closeAfterApply = null;
				requireBucket().endApply();
			}
		} finally {
			applyLock.unlock();
		}
		if (heartbeat)
			super.apply(holder);
	}

	/**
	 * 悬挂事务自愈定时器。向原协调者调用 Resolve(tid)，根据 COMMIT 或 ABORT 追加对应的 Raft 日志。
	 * PENDING 表示仍需等待有序投递，保留事务并重试。协调者不可达时退避重试，桶不自行放锁。
	 */
	private void onTimer() {
		var raft = getRaft();
		// 严禁调用持 raft.lock() 的方法（如 isReadyLeader），避免与 restore/reset 持锁 cancel(true) 死锁
		if (raft == null || !raft.isWorkingLeader())
			return;
		if (!timerActionLastSentNanos.isEmpty())
			timerActionLastSentNanos.keySet().removeIf(id -> !transactions.containsKey(id));
		if (!deadCoordinatorBackoffUntilNanos.isEmpty()) {
			long sweepNow = System.nanoTime();
			deadCoordinatorBackoffUntilNanos.entrySet().removeIf(be -> (be.getValue() - sweepNow) <= 0);
		}
		if (transactions.isEmpty())
			return;
		var agent = commitAgent;
		if (agent == null || dbh2 == null)
			return;

		int timeoutMs = Math.min(dbh2.getDbh2Config().getRpcTimeout(), TIMER_RESOLVE_TIMEOUT_MAX_MS);
		long bucketMaxTime = dbh2.getDbh2Config().getBucketMaxTime();
		long leaseMaxAgeNanos = raft.defaultQuorumLeaseMaxAgeNanos();

		for (var e : transactions.entrySet()) {
			if (commitAgent != agent || Thread.currentThread().isInterrupted())
				return;
			long termBefore = raft.getLogSequence().getTerm();
			if (!raft.isLeaderQuorumFresh(termBefore, leaseMaxAgeNanos))
				return;
			var tid = e.getKey();
			var t = e.getValue();
			if (t.elapsedMillis() < bucketMaxTime)
				continue;
			long nowNanos = System.nanoTime();
			var lastAct = timerActionLastSentNanos.get(tid);
			if (lastAct != null && nowNanos - lastAct < TIMER_ACTION_MIN_INTERVAL_NANOS)
				continue;
			var endpointKey = t.getQueryIp() + ":" + t.getQueryPort();
			var backoffUntil = deadCoordinatorBackoffUntilNanos.get(endpointKey);
			if (backoffUntil != null) {
				if ((backoffUntil - nowNanos) > 0)
					continue;
				deadCoordinatorBackoffUntilNanos.remove(endpointKey, backoffUntil);
			}
			int decision;
			try {
				decision = agent.resolve(t.getQueryIp(), t.getQueryPort(), tid, timeoutMs);
				deadCoordinatorBackoffUntilNanos.remove(endpointKey);
			} catch (Exception ex) {
				// 响应 close() -> TimerFuture.cancel(true) 中断快退，避免吞掉中断继续阻塞后续端点
				if (commitAgent != agent || isInterruptedThrowable(ex)) {
					if (isInterruptedThrowable(ex))
						Thread.currentThread().interrupt();
					return;
				}
				deadCoordinatorBackoffUntilNanos.put(endpointKey, System.nanoTime() + DEAD_COORDINATOR_BACKOFF_NANOS);
				logger.warn("onTimer resolve hanging txn fail (backoff {}s). tid={} endpoint={}",
						TimeUnit.NANOSECONDS.toSeconds(DEAD_COORDINATOR_BACKOFF_NANOS), tid, endpointKey, ex);
				continue;
			}
			long currentTerm = raft.getLogSequence().getTerm();
			if (!raft.isLeaderQuorumFresh(currentTerm, leaseMaxAgeNanos))
				return;
			if (decision == Commit.eResolveCommit || decision == Commit.eResolveAbort) {
				// 先记录限流时间戳再 append，避免并发 apply 抢先清理后倒灌残留条目；失败则回滚该时间戳
				long sentAt = System.nanoTime();
				timerActionLastSentNanos.put(tid, sentAt);
				boolean appended = false;
				try {
					if (decision == Commit.eResolveCommit) {
						logger.warn("onTimer resolve COMMIT, self-healing tid={} age={}ms", tid, t.elapsedMillis());
						appended = tryAppendTimerLog(new LogCommitBatch(tid), currentTerm);
					} else {
						logger.warn("onTimer resolve ABORT, finalizing undo tid={} age={}ms", tid, t.elapsedMillis());
						appended = tryAppendTimerLog(new LogUndoBatch(tid), currentTerm);
					}
				} catch (Exception ex) {
					if (commitAgent != agent || isInterruptedThrowable(ex)) {
						if (isInterruptedThrowable(ex))
							Thread.currentThread().interrupt();
						return;
					}
					logger.warn("onTimer append resolved log fail. tid={} decision={}", tid, decision, ex);
				} finally {
					if (!appended || !transactions.containsKey(tid))
						timerActionLastSentNanos.remove(tid, sentAt);
				}
			} else if (decision == Commit.eResolvePending) {
				long sentAt = System.nanoTime();
				timerActionLastSentNanos.put(tid, sentAt);
				if (!transactions.containsKey(tid))
					timerActionLastSentNanos.remove(tid, sentAt);
				logger.debug("onTimer resolve PENDING (ordered fence delivery in progress) tid={}", tid);
			} else {
				logger.warn("onTimer resolve unknown decision={} tid={} endpoint={}", decision, tid, endpointKey);
			}
		}
	}

	private static boolean isInterruptedThrowable(Throwable ex) {
		if (Thread.currentThread().isInterrupted())
			return true;
		var cur = ex;
		for (int depth = 0; cur != null && depth <= 32; depth++, cur = cur.getCause()) {
			if (cur instanceof InterruptedException)
				return true;
		}
		return false;
	}

	private boolean tryAppendTimerLog(Log log, long expectedTerm) throws Exception {
		var raft = Objects.requireNonNull(getRaft());
		if (!raft.tryLock())
			return false;
		try {
			if (!raft.isWorkingLeader() || raft.getLogSequence().getTerm() != expectedTerm)
				return false;
			raft.getLogSequence().appendLog(log, null, expectedTerm);
			return true;
		} finally {
			raft.unlock();
		}
	}

	// --- 桶初始化与迁移状态机转换 ---

	public long initBucket(BInitBucket.Data arg) {
		try {
			var b = requireBucket();
			var d = b.getDescriptor();
			var meta = arg.getMeta();
			long migrationId = arg.getMigrationId();
			if (migrationId < 0L) {
				logger.warn("initBucket rejected negative migrationId={}", migrationId);
				return err(AbstractDbh2.eImportFenced);
			}
			if (d.state == Bucket.State.UNINITIALIZED) {
				var next = migrationId == 0L
						? new Bucket.Descriptor(Bucket.State.SERVING, meta.copy(), 0L, 0L, null)
						: new Bucket.Descriptor(Bucket.State.IMPORTING, meta.copy(), migrationId, 0L, null);
				b.saveDescriptor(next);
				return 0L;
			}
			// 幂等重放
			if (d.meta != null && d.meta.getBucketId() == meta.getBucketId()
					&& ((migrationId == 0L && d.state == Bucket.State.SERVING)
					|| (migrationId > 0L && d.state == Bucket.State.IMPORTING && d.importMigrationId == migrationId))) {
				return 0L;
			}
			logger.warn("initBucket rejected: curState={} curBucketId={} reqBucketId={} reqMigrationId={}",
					d.state, d.meta != null ? d.meta.getBucketId() : -1L, meta.getBucketId(), migrationId);
			return err(AbstractDbh2.eImportFenced);
		} catch (RocksDBException e) {
			return fatalOnRocksError(e);
		}
	}

	public long importBatch(BImportBatch.Data arg) {
		try {
			var b = requireBucket();
			var d = b.getDescriptor();
			if (d.state != Bucket.State.IMPORTING
					|| d.importMigrationId != arg.getMigrationId()
					|| arg.getSourceTerm() <= 0
					|| arg.getSourceTerm() < d.maxSourceTerm) {
				logger.warn("importBatch fenced: state={} migId={} maxTerm={} reqMigId={} reqTerm={}",
						d.state, d.importMigrationId, d.maxSourceTerm, arg.getMigrationId(), arg.getSourceTerm());
				return err(AbstractDbh2.eImportFenced);
			}
			// 遇到严格更高的 sourceTerm（源桶换主重导）：清空目标桶旧残留数据并推进任期围栏
			if (arg.getSourceTerm() > d.maxSourceTerm) {
				b.clearAllData();
				b.saveDescriptor(new Bucket.Descriptor(
						Bucket.State.IMPORTING, d.meta, d.importMigrationId, arg.getSourceTerm(), null));
			}
			var table = b.getData();
			for (var e : arg.getPuts().entrySet()) {
				var k = e.getKey();
				var v = e.getValue();
				b.put(table, k.bytesUnsafe(), k.getOffset(), k.size(),
						v.bytesUnsafe(), v.getOffset(), v.size());
			}
			for (var del : arg.getDeletes())
				b.delete(table, del.copyIf());
			return 0L;
		} catch (RocksDBException e) {
			return fatalOnRocksError(e);
		}
	}

	public long activateBucket(BActivateBucket.Data arg) {
		try {
			var b = requireBucket();
			var d = b.getDescriptor();
			var meta = arg.getMeta();
			if (d.state == Bucket.State.SERVING && d.meta != null
					&& d.meta.getBucketId() == meta.getBucketId()
					&& d.meta.getEpoch() == meta.getEpoch()) {
				return 0L; // 幂等重放
			}
			if (d.state != Bucket.State.IMPORTING
					|| d.meta == null
					|| d.meta.getBucketId() != meta.getBucketId()
					|| d.importMigrationId != arg.getMigrationId()
					|| d.maxSourceTerm <= 0
					|| arg.getSourceTerm() != d.maxSourceTerm) {
				logger.warn("activateBucket fenced: state={} curBucketId={} reqBucketId={} migId={} maxTerm={} reqMigId={} reqTerm={}",
						d.state, d.meta != null ? d.meta.getBucketId() : -1L, meta.getBucketId(),
						d.importMigrationId, d.maxSourceTerm, arg.getMigrationId(), arg.getSourceTerm());
				return err(AbstractDbh2.eImportFenced);
			}
			b.saveDescriptor(new Bucket.Descriptor(Bucket.State.SERVING, meta.copy(), 0L, 0L, null));
			return 0L;
		} catch (RocksDBException e) {
			return fatalOnRocksError(e);
		}
	}

	public boolean beginMigration(BMigrationPlan.Data plan) {
		try {
			var b = requireBucket();
			var d = b.getDescriptor();
			if (d.state == Bucket.State.MIGRATING && d.activePlan != null
					&& d.activePlan.getMigrationId() == plan.getMigrationId()) {
				return true; // 幂等
			}
			if (d.state != Bucket.State.SERVING || d.meta == null
					|| d.meta.getBucketId() != plan.getSourceBucketId()
					|| d.meta.getEpoch() != plan.getSourceEpoch()) {
				logger.warn("beginMigration rejected: state={} meta={} plan={}", d.state, d.meta, plan);
				return false;
			}
			b.clearDirtyKeys();
			b.saveDescriptor(new Bucket.Descriptor(Bucket.State.MIGRATING, d.meta, 0L, 0L, plan.copy()));
			return true;
		} catch (RocksDBException e) {
			fatalOnRocksError(e);
			return false;
		}
	}

	public boolean freezeMigration(long migrationId) {
		try {
			var b = requireBucket();
			var d = b.getDescriptor();
			if (d.state == Bucket.State.FROZEN && d.activePlan != null
					&& d.activePlan.getMigrationId() == migrationId) {
				return true;
			}
			if (d.state != Bucket.State.MIGRATING || d.activePlan == null
					|| d.activePlan.getMigrationId() != migrationId) {
				logger.warn("freezeMigration rejected: state={} activeMigId={} reqMigId={}",
						d.state, d.activePlan != null ? d.activePlan.getMigrationId() : -1L, migrationId);
				return false;
			}
			b.saveDescriptor(new Bucket.Descriptor(Bucket.State.FROZEN, d.meta, 0L, 0L, d.activePlan));
			return true;
		} catch (RocksDBException e) {
			fatalOnRocksError(e);
			return false;
		}
	}

	public boolean finalizeMigration(BMigrationPlan.Data plan) {
		try {
			var b = requireBucket();
			var d = b.getDescriptor();
			if (d.state == Bucket.State.DEAD && plan.isIsMove())
				return true;
			if (d.state == Bucket.State.SERVING && !plan.isIsMove() && d.meta != null
					&& d.meta.getBucketId() == plan.getSourceBucketId()
					&& d.meta.getEpoch() == plan.getNewSourceEpoch()) {
				return true;
			}
			if (d.state != Bucket.State.FROZEN
					|| d.meta == null || d.activePlan == null
					|| d.activePlan.getMigrationId() != plan.getMigrationId()
					|| !transactions.isEmpty()) {
				logger.warn("finalizeMigration rejected: state={} txns={} reqMigId={}",
						d.state, transactions.size(), plan.getMigrationId());
				return false;
			}
			b.clearDirtyKeys();
			if (plan.isIsMove()) {
				b.saveDescriptor(new Bucket.Descriptor(Bucket.State.DEAD, d.meta, 0L, 0L, null));
				b.clearAllData();
			} else {
				var newMeta = d.meta.copy();
				newMeta.setKeyLast(plan.getSplitKey());
				newMeta.setEpoch(plan.getNewSourceEpoch());
				b.saveDescriptor(new Bucket.Descriptor(Bucket.State.SERVING, newMeta, 0L, 0L, null));
				b.deleteFromKey(plan.getSplitKey());
			}
			return true;
		} catch (RocksDBException e) {
			fatalOnRocksError(e);
			return false;
		}
	}

	public boolean abortMigration(long migrationId) {
		try {
			var b = requireBucket();
			var d = b.getDescriptor();
			if (d.state == Bucket.State.SERVING)
				return true;
			if ((d.state != Bucket.State.MIGRATING && d.state != Bucket.State.FROZEN)
					|| d.activePlan == null || d.activePlan.getMigrationId() != migrationId) {
				logger.warn("abortMigration rejected: state={} reqMigId={}", d.state, migrationId);
				return false;
			}
			b.clearDirtyKeys();
			b.saveDescriptor(new Bucket.Descriptor(Bucket.State.SERVING, d.meta, 0L, 0L, null));
			return true;
		} catch (RocksDBException e) {
			fatalOnRocksError(e);
			return false;
		}
	}

	// --- 2PC 参与者（全确定性 Raft apply） ---

	public long prepareBatch(BPrepareBatch.Data req) {
		try {
			counterPrepareBatch.incrementAndGet();
			var b = requireBucket();
			var d = b.getDescriptor();
			if (d.state == Bucket.State.UNINITIALIZED || d.state == Bucket.State.IMPORTING || d.meta == null)
				return err(AbstractDbh2.eBucketNotReady);
			if (d.state == Bucket.State.DEAD)
				return err(AbstractDbh2.eEpochMismatch);
			if (d.state == Bucket.State.FROZEN)
				return err(AbstractDbh2.eBucketMigrating);

			var meta = d.meta;
			if (meta.getBucketId() != req.getExpectedBucketId() || meta.getEpoch() != req.getExpectedEpoch())
				return err(AbstractDbh2.eEpochMismatch);

			// 含 fenceGuards 时深拷贝 batch，避免原地 puts.remove() 篡改 LogPrepareBatch.argument 破坏可重入性
			var rawBatch = req.getBatch();
			var batch = rawBatch.getFenceGuards().isEmpty() ? rawBatch : rawBatch.copy();
			long tid = batch.getTid();
			if (transactions.containsKey(tid) || abortedTids.contains(tid))
				return err(AbstractDbh2.eDuplicateTid);

			if (!meta.getDatabaseName().equals(req.getDatabase()) || !meta.getTableName().equals(req.getTable()))
				return err(AbstractDbh2.eKeyOutOfRange);
			for (var key : batch.getPuts().keySet()) {
				if (!b.inBucket(meta, key))
					return err(AbstractDbh2.eKeyOutOfRange);
			}
			for (var del : batch.getDeletes()) {
				if (!b.inBucket(meta, del))
					return err(AbstractDbh2.eKeyOutOfRange);
			}
			for (var key : batch.getFenceGuards().keySet()) {
				if (!b.inBucket(meta, key))
					return err(AbstractDbh2.eKeyOutOfRange);
			}

			Dbh2Transaction txn;
			try {
				txn = new Dbh2Transaction(dbh2, batch);
			} catch (RuntimeException lockConflict) {
				return Procedure.Exception;
			}
			try {
				var fenceGuards = batch.getFenceGuards();
				if (!fenceGuards.isEmpty()) {
					var puts = batch.getPuts();
					long fenceRejected = err(AbstractDbh2.eFenceRejected);
					for (var ge : fenceGuards.entrySet()) {
						var key = ge.getKey();
						int mode = ge.getValue();
						var cur = b.get(key);
						boolean exists = cur != null && cur.size() > 0;
						if (mode == AbstractDbh2.eFenceActivateIfAbsent) {
							if (exists)
								puts.remove(key);
						} else if (mode == AbstractDbh2.eFenceAdvanceActive) {
							var putVal = puts.get(key);
							if (!exists || cur.size() < 9 || putVal == null || putVal.size() < 9)
								return fenceRejected;
							var curBb = ByteBuffer.Wrap(cur);
							int curState = LeaseFence.decodeKvFenceState(curBb);
							long curSeq = LeaseFence.decodeKvFenceSeq(curBb);
							long nextSeq = LeaseFence.decodeKvFenceSeq(ByteBuffer.Wrap(putVal));
							if (curState != LeaseFence.STATE_ACTIVE || curSeq >= nextSeq)
								return fenceRejected;
						} else if (mode == AbstractDbh2.eFenceCheckFloor) {
							var putVal = puts.get(key);
							if (putVal == null || putVal.size() < 9)
								return fenceRejected;
							long requestedEpoch = LeaseFence.decodeKvFenceSeq(ByteBuffer.Wrap(putVal));
							if (exists && cur.size() >= 9) {
								long floorEpoch = LeaseFence.decodeKvFenceSeq(ByteBuffer.Wrap(cur));
								if (requestedEpoch < floorEpoch)
									return fenceRejected;
							}
							puts.remove(key);
						} else if (mode == AbstractDbh2.eFenceAdvanceFloor) {
							var putVal = puts.get(key);
							if (putVal == null || putVal.size() < 9)
								return fenceRejected;
							long targetFloor = LeaseFence.decodeKvFenceSeq(ByteBuffer.Wrap(putVal));
							if (exists && cur.size() >= 9) {
								long curFloor = LeaseFence.decodeKvFenceSeq(ByteBuffer.Wrap(cur));
								if (curFloor >= targetFloor)
									puts.remove(key);
							}
						} else {
							return fenceRejected;
						}
					}
				}
				counterPut.addAndGet(batch.getPuts().size());
				var totalPutValueSize = 0;
				for (var e : batch.getPuts().entrySet()) {
					totalPutValueSize += e.getKey().size();
					totalPutValueSize += e.getValue().size();
				}
				sizePut.addAndGet(totalPutValueSize);
				counterDelete.addAndGet(batch.getDeletes().size());
				txn.prepareBatch(b);
				transactions.put(tid, txn);
				txn = null;
				return 0L;
			} finally {
				if (txn != null)
					txn.close();
			}
		} catch (RocksDBException e) {
			return fatalOnRocksError(e);
		}
	}

	public void commitBatch(long tid) {
		var b = requireBucket();
		boolean applying = b.isApplying();
		var txn = applying ? transactions.get(tid) : transactions.remove(tid);
		boolean deferClose = txn != null && applying;
		try {
			counterCommitBatch.incrementAndGet();
			timerActionLastSentNanos.remove(tid);
			if (null != txn) {
				recordMigrationDirtyKeysIfNeeded(b, txn);
				txn.commitBatch(b);
				if (deferClose) {
					removeTidAfterApply = tid;
					closeAfterApply = txn;
				}
			} else {
				logger.warn("commitBatch tid={} not found (idempotent duplicate delivery)", tid);
			}
		} catch (RocksDBException e) {
			fatalOnRocksError(e);
		} finally {
			if (txn != null && !deferClose)
				txn.close();
		}
	}

	private static void recordMigrationDirtyKeysIfNeeded(Bucket b, Dbh2Transaction txn) throws RocksDBException {
		var d = b.getDescriptor();
		if ((d.state != Bucket.State.MIGRATING && d.state != Bucket.State.FROZEN) || d.activePlan == null)
			return;
		var plan = d.activePlan;
		var splitKey = plan.getSplitKey();
		boolean isMove = plan.isIsMove();
		for (var key : txn.getBatch().getPuts().keySet()) {
			if (isMove || key.compareTo(splitKey) >= 0)
				b.markDirtyKey(key);
		}
		for (var del : txn.getBatch().getDeletes()) {
			if (isMove || del.compareTo(splitKey) >= 0)
				b.markDirtyKey(del);
		}
	}

	public void undoBatch(long tid) {
		var b = requireBucket();
		boolean applying = b.isApplying();
		var txn = applying ? transactions.get(tid) : transactions.remove(tid);
		boolean deferClose = txn != null && applying;
		try {
			counterUndoBatch.incrementAndGet();
			timerActionLastSentNanos.remove(tid);
			recordAbortedTid(tid);
			if (null != txn) {
				txn.undoBatch(b);
				if (deferClose) {
					removeTidAfterApply = tid;
					closeAfterApply = txn;
				}
			} else {
				logger.warn("undoBatch tid={} not found (idempotent or pre-prepare abort barrier recorded)", tid);
			}
		} catch (RocksDBException e) {
			fatalOnRocksError(e);
		} finally {
			if (txn != null && !deferClose)
				txn.close();
		}
	}

	private long fatalOnRocksError(RocksDBException e) {
		logger.error("", e);
		Objects.requireNonNull(getRaft()).fatalKill();
		if (requireBucket().isApplying())
			throw Task.forceThrow(e);
		return Procedure.Exception;
	}

	// --- Raft 快照与生命周期 ---

	public @Nullable String getDbHome() {
		//noinspection DataFlowIssue
		return getRaft().getRaftConfig().getDbHome();
	}

	@Override
	public SnapshotResult snapshot(String path) throws Exception {
		RocksCheckpoint.sweep(Objects.requireNonNull(getDbHome()));
		long t0 = System.nanoTime();
		var result = new SnapshotResult();
		var cpHome = checkpoint(result);
		try {
			long t1 = System.nanoTime();
			var backupDir = Paths.get(Objects.requireNonNull(getDbHome()), "backup").toString();
			var backupFile = new File(backupDir);
			if (backupFile.isDirectory())
				LogSequence.deleteDirectory(backupFile);
			if (!backupFile.exists() && !backupFile.mkdirs())
				logger.error("create backup directory failed: {}", backupDir);
			RocksDatabase.backup(RocksDatabase.DbType.eRocksDb, cpHome, backupDir);

			long t2 = System.nanoTime();
			Zeze.Raft.RocksRaft.Rocks.createZipFromDirectory(backupDir, path);

			long t3 = System.nanoTime();
			Objects.requireNonNull(getRaft()).getLogSequence().commitSnapshot(path, result.lastIncludedIndex);

			result.success = true;
			result.checkPointNanoTime = t1 - t0;
			result.backupNanoTime = t2 - t1;
			result.zipNanoTime = t3 - t2;
			result.totalNanoTime = System.nanoTime() - t0;
		} finally {
			LogSequence.deleteDirectory(new File(cpHome));
		}
		return result;
	}

	public void close() throws Exception {
		CommitAgent ca = null;
		applyLock.lock();
		try {
			var t = timer;
			timer = null;
			// 先置空 commitAgent 再中断定时任务，确保正在执行 onTimer() 的线程立即可观测到关闭信号并快退
			ca = commitAgent;
			commitAgent = null;
			if (null != t) {
				try {
					t.cancel(true);
				} catch (Exception e) {
					logger.error("", e);
				}
			}

			for (var tran : transactions.values()) {
				try {
					tran.close();
				} catch (Exception e) {
					logger.error("", e);
				}
			}
			transactions.clear();
			abortedTids.clear();
			abortedTidOrder.clear();
			abortedSeq = 0L;
			deadCoordinatorBackoffUntilNanos.clear();
			timerActionLastSentNanos.clear();
			appliedState = null;
			var closingBucket = bucket;
			bucket = null;
			if (closingBucket != null) {
				writeOptions = closingBucket.getWriteOptions();
				closingBucket.close();
			}
		} finally {
			applyLock.unlock();
			// Bucket 关闭异常须传给回收方，仍在锁外停止协调客户端。
			if (null != ca) {
				try {
					ca.stop();
				} catch (Exception e) {
					logger.error("", e);
				}
			}
		}
	}

	@Override
	public void reset() {
		Objects.requireNonNull(getRaft()).lock();
		try {
			close();
			var path = Path.of(Objects.requireNonNull(getDbHome()), "statemachine").toAbsolutePath().toFile();
			LogSequence.deletedDirectoryAndCheck(path, 100);
			openBucket();
		} catch (Exception e) {
			throw Task.forceThrow(e);
		} finally {
			getRaft().unlock();
		}
	}

	@Override
	public void recover(@Nullable String snapshotFile) throws Exception {
		try {
			openBucket();
			if (Objects.requireNonNull(getRaft()).getLogSequence().tryRecoverFromWatermark())
				return;
		} catch (RocksDBException | RuntimeException e) {
			logger.warn("{} local state invalid, recover from snapshot or reset",
					Objects.requireNonNull(getRaft()).getName(), e);
		}
		// 水位校验未通过或局部恢复失败时先彻底关闭已打开状态，再回退到快照装载或 reset
		close();
		super.recover(snapshotFile);
	}

	@Override
	public void loadSnapshot(String path) throws Exception {
		var backupDir = Paths.get(Objects.requireNonNull(getDbHome()), "backup").toString();
		var backupFile = new File(backupDir);
		LogSequence.deletedDirectoryAndCheck(backupFile, 100);
		Zeze.Raft.RocksRaft.Rocks.extractZipToDirectory(path, backupDir);
		restore(backupDir);
	}

	private void loadTransactions(Bucket targetBucket, HashMap<Long, Dbh2Transaction> target) throws RocksDBException {
		try (var it = targetBucket.getTrans().iterator()) {
			for (it.seekToFirst(); RocksDatabase.isValidOrThrow(it); it.next()) {
				var batch = new Zeze.Builtin.Dbh2.BBatch.Data();
				batch.decode(ByteBuffer.Wrap(it.value()));
				var tid = batch.getTid();
				var loaded = new Dbh2Transaction(dbh2, batch);
				if (target.putIfAbsent(tid, loaded) != null)
					loaded.close();
			}
			it.status();
		}
	}

	public String checkpoint(SnapshotResult result) throws RocksDBException {
		return Objects.requireNonNull(RocksCheckpoint.create(Objects.requireNonNull(getRaft()), result,
				() -> false, () -> requireBucket().getDb().newCheckpoint()));
	}

	public void restore(String backupDir) throws Exception {
		Objects.requireNonNull(getRaft()).lock();
		try {
			close();
			var dbName = Paths.get(Objects.requireNonNull(getDbHome()), "statemachine").toString();
			RocksDatabase.restore(backupDir, dbName);
			openBucket();
		} finally {
			getRaft().unlock();
		}
	}
}
