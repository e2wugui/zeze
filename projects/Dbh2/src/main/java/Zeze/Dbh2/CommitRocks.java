package Zeze.Dbh2;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.ReentrantLock;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import Zeze.Builtin.Dbh2.BBatchTid;
import Zeze.Builtin.Dbh2.BPrepareBatch;
import Zeze.Builtin.Dbh2.Commit.BPrepareBatches;
import Zeze.Builtin.Dbh2.Commit.BTransactionState;
import Zeze.IModule;
import Zeze.Raft.RaftRpc;
import Zeze.Serialize.ByteBuffer;
import Zeze.Transaction.EmptyBean;
import Zeze.Transaction.LeaseFence;
import Zeze.Transaction.Procedure;
import Zeze.Util.DaemonTimer;
import Zeze.Util.PropertiesHelper;
import Zeze.Util.RocksDatabase;
import Zeze.Util.Str;
import Zeze.Util.TaskCompletionSource;
import Zeze.Util.TaskCompletionSourceX;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.jspecify.annotations.Nullable;
import org.rocksdb.RocksDBException;
import org.rocksdb.WriteOptions;

/**
 * 2PC 协调器持久提交点（3 态：ePreparing / eCommitting / eAborted）：
 * <ul>
 *   <li>静态参与者列表（无 BRefused 动态扩桶重定向循环）；</li>
 *   <li>条带化每 tid 锁保证 {@link #commitDecide} 与 {@link #resolve(long)} 严格互斥，彻底消除桶侧自主回滚与墓碑复活；</li>
 *   <li>每 tid 指数退避重做，隔离失联桶防止队头阻塞。</li>
 * </ul>
 */
public class CommitRocks {
	private static final Logger logger = LogManager.getLogger(CommitRocks.class);

	public interface CoordinatorHost {
		Dbh2Config getDbh2Config();
		long nextTransactionId(String masterName);
		Dbh2Agent openBucket(String raftConfig);
	}

	/** prepare 阶段在落盘 eCommitting 之前失败且已干净回滚的确定性瞬态冲突（上层可安全重试，不触发 TAINTED_HALT）。 */
	public static class PreCommitConflictException extends RuntimeException {
		public PreCommitConflictException(Throwable cause) {
			super("Dbh2 prepare rolled back cleanly before commit-point: " + cause.getMessage(), cause);
		}
	}

	/** 桶 Epoch 变更或键越界导致的确定性冲突：提示客户端立即刷新表路由后重试。 */
	public static final class EpochMismatchException extends PreCommitConflictException {
		public EpochMismatchException(Throwable cause) {
			super(cause);
		}
	}

	/** 桶处于迁移收尾短冻结态（FROZEN）导致的瞬态冲突：提示客户端短退避后重试。 */
	public static final class BucketMigratingException extends PreCommitConflictException {
		public BucketMigratingException(Throwable cause) {
			super(cause);
		}
	}

	private static final long CODE_DUPLICATE_TID = IModule.errorCode(AbstractDbh2.ModuleId, AbstractDbh2.eDuplicateTid);
	private static final long CODE_FENCE_REJECTED = IModule.errorCode(AbstractDbh2.ModuleId, AbstractDbh2.eFenceRejected);
	private static final long CODE_BUCKET_NOT_READY = IModule.errorCode(AbstractDbh2.ModuleId, AbstractDbh2.eBucketNotReady);
	private static final long CODE_EPOCH_MISMATCH = IModule.errorCode(AbstractDbh2.ModuleId, AbstractDbh2.eEpochMismatch);
	private static final long CODE_KEY_OUT_OF_RANGE = IModule.errorCode(AbstractDbh2.ModuleId, AbstractDbh2.eKeyOutOfRange);
	private static final long CODE_BUCKET_MIGRATING = IModule.errorCode(AbstractDbh2.ModuleId, AbstractDbh2.eBucketMigrating);

	private static final int TID_LOCK_STRIPES = 256;
	private final ReentrantLock[] tidLocks = new ReentrantLock[TID_LOCK_STRIPES];

	private final CoordinatorHost host;
	private final RocksDatabase database;
	private final RocksDatabase.Table commitPoint;
	private final RocksDatabase.Table commitIndex;
	private WriteOptions writeOptions;
	private final DaemonTimer redoDaemon = new DaemonTimer("CommitRocks.redoTimer", 60_000, this::redoTimer);
	private final AtomicBoolean fastRedoScheduled = new AtomicBoolean();
	private final AtomicBoolean fastRedoPending = new AtomicBoolean();
	private final ReentrantReadWriteLock dbCloseLock = new ReentrantReadWriteLock();
	private volatile @Nullable Future<?> fastRedoFuture;
	private volatile boolean closed;
	private final Set<Long> inFlightTids = ConcurrentHashMap.newKeySet();

	private static final long REDO_BACKOFF_MIN_MS = 1_000L;
	private static final long REDO_BACKOFF_MAX_MS = 60_000L;

	private record RedoBackoff(int attempts, long nextRetryNanos) {
	}

	private final ConcurrentHashMap<Long, RedoBackoff> redoBackoffs = new ConcurrentHashMap<>();

	public CommitRocks(CoordinatorHost host, int instanceId) throws RocksDBException {
		this.host = host;
		for (int i = 0; i < TID_LOCK_STRIPES; ++i)
			tidLocks[i] = new ReentrantLock();
		this.writeOptions = host.getDbh2Config().isCommitSyncWrite()
				? RocksDatabase.getSyncWriteOptions()
				: RocksDatabase.getDefaultWriteOptions();
		var explicitHome = host.getDbh2Config().getCommitRocksHome();
		var dbPath = !explicitHome.isBlank()
				? explicitHome
				: PropertiesHelper.getString("Dbh2CommitRocksHome", "CommitRocks") + instanceId;
		database = new RocksDatabase(dbPath);
		commitPoint = database.getOrAddTable("CommitPoint");
		commitIndex = database.getOrAddTable("CommitIndex");
	}

	public int getInFlightCount() {
		return inFlightTids.size();
	}

	public int countPendingCommits() throws RocksDBException {
		dbCloseLock.readLock().lock();
		try {
			if (closed)
				return 0;
			int count = 0;
			try (var it = commitIndex.iterator()) {
				for (it.seekToFirst(); !closed && RocksDatabase.isValidOrThrow(it); it.next())
					count++;
			}
			return count;
		} finally {
			dbCloseLock.readLock().unlock();
		}
	}

	/** 清空重做退避并立即触发一轮 redo（供优雅排空下线加速收敛）。 */
	public void triggerFastRedoNow() {
		redoBackoffs.clear();
		scheduleFastRedo(0L);
	}

	private ReentrantLock tidLock(long tid) {
		return tidLocks[(int)(tid & (TID_LOCK_STRIPES - 1))];
	}

	private static byte[] encodeTid(long tid) {
		var tidBytes = new byte[8];
		ByteBuffer.longBeHandler.set(tidBytes, 0, tid);
		return tidBytes;
	}

	private long rpcAwaitTimeoutMs() {
		return host.getDbh2Config().getRpcTimeout() + Dbh2Agent.SendForWaitGraceMs;
	}

	public void start() {
		redoDaemon.start();
		scheduleFastRedo(0L);
	}

	public void close() {
		closed = true;
		var f = fastRedoFuture;
		if (f != null)
			f.cancel(false);
		redoDaemon.stop();
		dbCloseLock.writeLock().lock();
		try {
			database.close();
		} finally {
			dbCloseLock.writeLock().unlock();
		}
	}

	public void setWriteOptions(WriteOptions writeOptions) {
		this.writeOptions = writeOptions;
	}

	public WriteOptions getWriteOptions() {
		return writeOptions;
	}

	public RocksDatabase.Table getCommitPoint() {
		return commitPoint;
	}

	/**
	 * 桶侧超时悬挂事务的原子裁决入口：
	 * <ul>
	 *   <li>若已落盘 {@code eCommitting}，返回 {@link Commit#eResolveCommit}（桶可立即提交自愈）；</li>
	 *   <li>若仍处于 {@code ePreparing}，在每 tid 锁内原子切换为 {@code eAborted}（阻断并发 {@link #commitDecide} 提交）并返回 {@link Commit#eResolveAbort}；</li>
	 *   <li>若已 {@code eAborted} 或不存在，直接返回 {@link Commit#eResolveAbort}。</li>
	 * </ul>
	 */
	public int resolve(long tid) throws RocksDBException {
		var tidBytes = encodeTid(tid);
		var lock = tidLock(tid);
		boolean needRedoAbort = false;
		lock.lock();
		try {
			var state = readCommitPoint(tidBytes);
			if (state == null || state.getState() == Commit.eAborted)
				return Commit.eResolveAbort;
			if (state.getState() == Commit.eCommitting)
				return Commit.eResolveCommit;
			// ePreparing -> eAborted 原子翻转，彻底杜绝后续转为 eCommitting
			saveCommitPoint(tidBytes, state, Commit.eAborted);
			needRedoAbort = !inFlightTids.contains(tid);
		} finally {
			lock.unlock();
		}
		if (needRedoAbort)
			scheduleFastRedo(0L);
		return Commit.eResolveAbort;
	}

	public BTransactionState.@Nullable Data queryForTest(long tid) throws RocksDBException {
		return readCommitPoint(encodeTid(tid));
	}

	private BTransactionState.@Nullable Data readCommitPoint(byte[] tidBytes) throws RocksDBException {
		byte @Nullable [] value;
		dbCloseLock.readLock().lock();
		try {
			if (closed)
				throw new IllegalStateException("CommitRocks closed");
			value = commitPoint.get(tidBytes);
		} finally {
			dbCloseLock.readLock().unlock();
		}
		if (null == value)
			return null;
		var state = new BTransactionState.Data();
		state.decode(ByteBuffer.Wrap(value));
		return state;
	}

	private void redoTimer() throws RocksDBException {
		var keys = new ArrayList<byte[]>();
		dbCloseLock.readLock().lock();
		try {
			if (closed)
				return;
			try (var it = commitIndex.iterator()) {
				for (it.seekToFirst(); !closed && RocksDatabase.isValidOrThrow(it); it.next())
					keys.add(it.key());
			}
		} finally {
			dbCloseLock.readLock().unlock();
		}
		var activeTids = new HashSet<Long>(keys.size() * 2);
		long earliestNextNanos = Long.MAX_VALUE;
		boolean anyDeferred = false;
		for (var key : keys) {
			if (closed)
				return;
			long tid = ByteBuffer.ToLongBE(key, 0);
			activeTids.add(tid);
			long now = System.nanoTime();
			var backoff = redoBackoffs.get(tid);
			if (backoff != null && now < backoff.nextRetryNanos()) {
				earliestNextNanos = Math.min(earliestNextNanos, backoff.nextRetryNanos());
				anyDeferred = true;
				continue;
			}
			if (redo(key, tid)) {
				redoBackoffs.remove(tid);
			} else {
				int nextAttempts = backoff != null ? backoff.attempts() + 1 : 1;
				long delayMs = Math.min(REDO_BACKOFF_MAX_MS, REDO_BACKOFF_MIN_MS << Math.min(nextAttempts - 1, 6));
				long nextNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(delayMs);
				redoBackoffs.put(tid, new RedoBackoff(nextAttempts, nextNanos));
				earliestNextNanos = Math.min(earliestNextNanos, nextNanos);
				anyDeferred = true;
			}
		}
		if (!redoBackoffs.isEmpty())
			redoBackoffs.keySet().retainAll(activeTids);
		if (!closed && anyDeferred && earliestNextNanos < Long.MAX_VALUE) {
			long delayMs = Math.max(200L, TimeUnit.NANOSECONDS.toMillis(earliestNextNanos - System.nanoTime()));
			scheduleFastRedo(delayMs);
		}
	}

	private boolean redo(byte[] key, long tid) throws RocksDBException {
		BTransactionState.Data state;
		var lock = tidLock(tid);
		lock.lock();
		try {
			if (closed)
				return true;
			state = readCommitPoint(key);
			if (state == null)
				return true;
			if (state.getState() == Commit.ePreparing) {
				if (inFlightTids.contains(tid))
					return true;
				// 崩溃恢复遗留的 ePreparing 原子转为 eAborted 再广播 undo
				saveCommitPoint(key, state, Commit.eAborted);
			}
		} finally {
			lock.unlock();
		}

		try {
			if (state.getState() == Commit.eCommitting) {
				deliverCommitsOrdered(tid, state);
			} else {
				undoAll(tid, state);
			}
			removeTransactionRecord(key);
			return true;
		} catch (Throwable ex) {
			logger.error("redo failed, will retry with backoff. tid={} state={}", tid, state.getState(), ex);
			return false;
		}
	}

	private void scheduleFastRedo(long delayMs) {
		if (closed)
			return;
		fastRedoPending.set(true);
		if (!fastRedoScheduled.compareAndSet(false, true))
			return;
		try {
			fastRedoFuture = Zeze.Util.TaskSpec.ofAction(() -> {
				try {
					fastRedoPending.set(false);
					if (!closed)
						redoTimer();
				} catch (Throwable ex) {
					logger.warn("fast redoTimer failed", ex);
				} finally {
					fastRedoScheduled.set(false);
					if (!closed && fastRedoPending.get())
						scheduleFastRedo(1_000L);
				}
			}).name("CommitRocks.fastRedo").scheduleNow(delayMs);
		} catch (Throwable ex) {
			fastRedoScheduled.set(false);
			logger.warn("scheduleFastRedo failed", ex);
		}
	}

	// --- 2PC 决策与交付 ---

	private record PrepareEntry(String bucket, BPrepareBatch.Data arg,
								TaskCompletionSourceX<RaftRpc<BPrepareBatch.Data, EmptyBean.Data>> future) {
	}

	public static final class CommitDecision {
		public final long tid;
		public final byte[] tidBytes;
		public final BTransactionState.Data state;
		final long decideStartNanos;

		CommitDecision(long tid, byte[] tidBytes, BTransactionState.Data state, long decideStartNanos) {
			this.tid = tid;
			this.tidBytes = tidBytes;
			this.state = state;
			this.decideStartNanos = decideStartNanos;
		}
	}

	public CommitDecision commitDecide(String queryHost, int queryPort, BPrepareBatches.Data batches) {
		long decideStartNanos = System.nanoTime();
		var participants = batches.getDatas().values().iterator();
		if (!participants.hasNext())
			throw new IllegalArgumentException("Dbh2 commit requires at least one bucket");
		var masterName = participants.next().getMaster();
		while (participants.hasNext()) {
			if (!masterName.equals(participants.next().getMaster()))
				throw new IllegalArgumentException("Dbh2 transaction spans multiple Masters");
		}

		var state = buildTransactionState(batches);
		long tid = host.nextTransactionId(masterName);
		var tidBytes = encodeTid(tid);
		long prepareStartNanos = System.nanoTime();
		long prepareMaxTime = host.getDbh2Config().getPrepareMaxTime();

		inFlightTids.add(tid);
		try {
			saveCommitPoint(tidBytes, state, Commit.ePreparing);
			var pending = new ArrayList<PrepareEntry>(batches.getDatas().size());
			try {
				for (var e : batches.getDatas().entrySet()) {
					var arg = e.getValue();
					arg.getBatch().setQueryIp(queryHost);
					arg.getBatch().setQueryPort(queryPort);
					arg.getBatch().setTid(tid);
					pending.add(new PrepareEntry(e.getKey(), arg, host.openBucket(e.getKey()).prepareBatch(arg)));
				}
			} catch (Throwable dispatchEx) {
				drainDispatchedBestEffort(tid, pending);
				throw dispatchEx;
			}

			while (!pending.isEmpty()) {
				pending = awaitPrepareRound(tid, pending, prepareStartNanos, prepareMaxTime);
			}

			if (TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - prepareStartNanos) > prepareMaxTime)
				throw new RuntimeException(Str.format("max prepare time exceed. time={}", prepareMaxTime));

			// 在每 tid 锁内原子将 ePreparing 翻转为 eCommitting；若已被并发 Resolve(tid) 翻转为 eAborted 则立即回滚
			var lock = tidLock(tid);
			lock.lock();
			try {
				var current = readCommitPoint(tidBytes);
				if (current == null || current.getState() != Commit.ePreparing)
					throw new RuntimeException("transaction aborted concurrently by Resolve before commit-point: tid=" + tid);
				saveCommitPoint(tidBytes, state, Commit.eCommitting);
			} finally {
				lock.unlock();
			}
			return new CommitDecision(tid, tidBytes, state, decideStartNanos);
		} catch (Throwable ex) {
			boolean undoClean = rollbackPrepare(tid, tidBytes, state, ex);
			if (!undoClean)
				scheduleFastRedo(1_000L);
			if (ex instanceof LeaseFence.FenceRejectedException fre)
				throw fre;
			if (undoClean) {
				if (ex instanceof EpochMismatchException eme)
					throw eme;
				if (ex instanceof BucketMigratingException bme)
					throw bme;
				throw new PreCommitConflictException(ex);
			}
			if (ex instanceof RuntimeException re)
				throw re;
			throw new RuntimeException(ex);
		}
	}

	private ArrayList<PrepareEntry> awaitPrepareRound(long tid, ArrayList<PrepareEntry> entries,
													  long prepareStartNanos, long prepareMaxTime) {
		var retrySpecs = new ArrayList<PrepareEntry>();
		LeaseFence.FenceRejectedException fenceRejected = null;
		EpochMismatchException epochMismatch = null;
		BucketMigratingException migrating = null;
		Throwable firstError = null;

		for (var e : entries) {
			RaftRpc<BPrepareBatch.Data, EmptyBean.Data> r;
			try {
				r = e.future().getNonNull(rpcAwaitTimeoutMs(), TimeUnit.MILLISECONDS);
			} catch (Throwable ex) {
				if (firstError == null)
					firstError = ex;
				continue;
			}
			long code = r.getResultCode();
			if (code == 0 || code == Procedure.RaftApplied)
				continue;
			if (code == CODE_FENCE_REJECTED) {
				if (fenceRejected == null)
					fenceRejected = new LeaseFence.FenceRejectedException(0L, -1, 0L,
							"dbh2 lease fence rejected during prepare: tid=" + tid);
				continue;
			}
			if (code == CODE_EPOCH_MISMATCH || code == CODE_KEY_OUT_OF_RANGE) {
				if (epochMismatch == null)
					epochMismatch = new EpochMismatchException(new RuntimeException(
							"prepare epoch/range mismatch code=" + IModule.getErrorCode(code) + " bucket=" + e.bucket()));
				continue;
			}
			if (code == CODE_BUCKET_MIGRATING) {
				if (migrating == null)
					migrating = new BucketMigratingException(new RuntimeException(
							"prepare bucket migrating (frozen) bucket=" + e.bucket()));
				continue;
			}
			if (code == CODE_BUCKET_NOT_READY || code == Procedure.RaftRetry) {
				retrySpecs.add(e);
				continue;
			}
			if (code == CODE_DUPLICATE_TID) {
				if (firstError == null)
					firstError = new RuntimeException("prepare duplicate tid=" + tid + " bucket=" + e.bucket());
				continue;
			}
			if (firstError == null)
				firstError = new RuntimeException("prepare error=" + IModule.getErrorCode(code));
		}

		if (fenceRejected != null)
			throw fenceRejected;
		if (epochMismatch != null)
			throw epochMismatch;
		if (migrating != null)
			throw migrating;
		if (firstError != null)
			throw firstError instanceof RuntimeException rte ? rte : new RuntimeException(firstError);

		var nextRound = new ArrayList<PrepareEntry>();
		if (retrySpecs.isEmpty())
			return nextRound;
		if (TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - prepareStartNanos) > prepareMaxTime)
			throw new RuntimeException("prepare retry budget exhausted tid=" + tid);
		try {
			Thread.sleep(200);
		} catch (InterruptedException ie) {
			Thread.currentThread().interrupt();
			throw new RuntimeException("prepare retry interrupted", ie);
		}
		if (TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - prepareStartNanos) > prepareMaxTime)
			throw new RuntimeException("prepare retry budget exhausted tid=" + tid);
		try {
			for (var spec : retrySpecs)
				nextRound.add(new PrepareEntry(spec.bucket(), spec.arg(), host.openBucket(spec.bucket()).prepareBatch(spec.arg())));
		} catch (Throwable dispatchEx) {
			drainDispatchedBestEffort(tid, nextRound);
			throw dispatchEx;
		}
		return nextRound;
	}

	private void drainDispatchedBestEffort(long tid, ArrayList<PrepareEntry> dispatched) {
		LeaseFence.FenceRejectedException fenceRejected = null;
		for (var e : dispatched) {
			try {
				var r = e.future().getNonNull(rpcAwaitTimeoutMs(), TimeUnit.MILLISECONDS);
				if (r.getResultCode() == CODE_FENCE_REJECTED && fenceRejected == null)
					fenceRejected = new LeaseFence.FenceRejectedException(0L, -1, 0L,
							"dbh2 lease fence rejected during prepare drain: tid=" + tid);
			} catch (Throwable ignored) {
			}
		}
		if (fenceRejected != null)
			throw fenceRejected;
	}

	public void commitDeliver(CommitDecision decision) {
		Throwable last = null;
		long deliverStartNanos = System.nanoTime();
		var cfg = host.getDbh2Config();
		long deliverBudgetMs = Math.max(500L, cfg.getRpcTimeout() / 2L);
		long totalBudgetMs = Math.max(deliverBudgetMs, cfg.getCommitRpcTimeout() - rpcAwaitTimeoutMs());
		for (int attempt = 1; attempt <= 3; attempt++) {
			try {
				deliverCommitsOrdered(decision.tid, decision.state);
				removeTransactionRecord(decision.tidBytes);
				return;
			} catch (Throwable ex) {
				last = ex;
				logger.warn("commitDeliver attempt {}/3 failed tid={}", attempt, decision.tid, ex);
				long nowNanos = System.nanoTime();
				long deliverElapsedMs = TimeUnit.NANOSECONDS.toMillis(nowNanos - deliverStartNanos);
				long totalElapsedMs = TimeUnit.NANOSECONDS.toMillis(nowNanos - decision.decideStartNanos);
				if (attempt < 3 && deliverElapsedMs < deliverBudgetMs && totalElapsedMs < totalBudgetMs) {
					try {
						Thread.sleep(attempt == 1 ? 50L : 150L);
					} catch (InterruptedException ie) {
						Thread.currentThread().interrupt();
						break;
					}
				} else {
					break;
				}
			}
		}
		scheduleFastRedo(1_000L);
		throw new RuntimeException("commitDeliver failed for tid=" + decision.tid + " (queued for fast redo)", last);
	}

	private void deliverCommitsOrdered(long tid, BTransactionState.Data state) {
		var fenceBuckets = state.getFenceBuckets();
		if (fenceBuckets.isEmpty()) {
			var futures = new ArrayList<TaskCompletionSource<RaftRpc<BBatchTid.Data, EmptyBean.Data>>>();
			for (var e : state.getBuckets())
				futures.add(host.openBucket(e).commitBatch(tid));
			awaitCommitFutures(futures);
			return;
		}
		var fenceSet = new HashSet<>(fenceBuckets);
		var bizFutures = new ArrayList<TaskCompletionSource<RaftRpc<BBatchTid.Data, EmptyBean.Data>>>();
		for (var e : state.getBuckets()) {
			if (!fenceSet.contains(e))
				bizFutures.add(host.openBucket(e).commitBatch(tid));
		}
		awaitCommitFutures(bizFutures);
		// 按序提交栅栏桶，确保末尾 eFenceCheckFloor 桶最后释放 floor 共享锁
		for (var bucket : fenceBuckets) {
			var single = new ArrayList<TaskCompletionSource<RaftRpc<BBatchTid.Data, EmptyBean.Data>>>(1);
			single.add(host.openBucket(bucket).commitBatch(tid));
			awaitCommitFutures(single);
		}
	}

	private void awaitCommitFutures(ArrayList<TaskCompletionSource<RaftRpc<BBatchTid.Data, EmptyBean.Data>>> futures) {
		for (var e : futures) {
			var r = e.getNonNull(rpcAwaitTimeoutMs(), TimeUnit.MILLISECONDS);
			if (r.getResultCode() != 0 && r.getResultCode() != Procedure.RaftApplied)
				throw new RuntimeException("commit error=" + IModule.getErrorCode(r.getResultCode()));
		}
	}

	private void undoAll(long tid, BTransactionState.Data state) {
		var futures = new ArrayList<TaskCompletionSource<RaftRpc<BBatchTid.Data, EmptyBean.Data>>>();
		for (var e : state.getBuckets())
			futures.add(host.openBucket(e).undoBatch(tid));
		for (var e : futures) {
			var response = e.getNonNull(rpcAwaitTimeoutMs(), TimeUnit.MILLISECONDS);
			if (response.getResultCode() != 0 && response.getResultCode() != Procedure.RaftApplied)
				throw new RuntimeException("undo error=" + IModule.getErrorCode(response.getResultCode()));
		}
	}

	private boolean rollbackPrepare(long tid, byte[] tidBytes, BTransactionState.Data state, Throwable failure) {
		try {
			var lock = tidLock(tid);
			lock.lock();
			try {
				var cur = readCommitPoint(tidBytes);
				if (cur != null && cur.getState() == Commit.ePreparing)
					saveCommitPoint(tidBytes, state, Commit.eAborted);
			} finally {
				lock.unlock();
			}
			undoAll(tid, state);
			removeTransactionRecord(tidBytes);
			return true;
		} catch (Throwable undoError) {
			failure.addSuppressed(undoError);
			return false;
		} finally {
			inFlightTids.remove(tid);
		}
	}

	private static boolean isFloorCheckBatch(BPrepareBatch.Data pb) {
		for (var op : pb.getBatch().getFenceGuards().values()) {
			if (op == AbstractDbh2.eFenceCheckFloor)
				return true;
		}
		return false;
	}

	public static BTransactionState.Data buildTransactionState(BPrepareBatches.Data batches) {
		var bState = new BTransactionState.Data();
		var floorCheckBuckets = new ArrayList<String>();
		for (var e : batches.getDatas().entrySet()) {
			bState.getBuckets().add(e.getKey());
			var pb = e.getValue();
			if (LeaseFence.TABLE_NAME.equals(pb.getTable()) || !pb.getBatch().getFenceGuards().isEmpty()) {
				if (isFloorCheckBatch(pb))
					floorCheckBuckets.add(e.getKey());
				else
					bState.getFenceBuckets().add(e.getKey());
			}
		}
		bState.getFenceBuckets().addAll(floorCheckBuckets);
		return bState;
	}

	private void saveCommitPoint(byte[] tidBytes, BTransactionState.Data bState, int state) throws RocksDBException {
		bState.setState(state);
		var bb = ByteBuffer.Allocate();
		bState.encode(bb);
		var bbIndex = ByteBuffer.Allocate(5);
		bbIndex.WriteUInt(state);
		dbCloseLock.readLock().lock();
		try {
			if (closed)
				throw new IllegalStateException("CommitRocks closed");
			try (var batch = database.borrowBatch()) {
				commitPoint.put(batch, tidBytes, tidBytes.length, bb.Bytes, bb.WriteIndex);
				commitIndex.put(batch, tidBytes, tidBytes.length, bbIndex.Bytes, bbIndex.WriteIndex);
				batch.commit(writeOptions);
			}
		} finally {
			dbCloseLock.readLock().unlock();
		}
	}

	private void removeTransactionRecord(byte[] tidBytes) {
		try {
			dbCloseLock.readLock().lock();
			try {
				if (closed)
					return;
				try (var batch = database.borrowBatch()) {
					commitIndex.delete(batch, tidBytes);
					commitPoint.delete(batch, tidBytes);
					batch.commit(writeOptions);
				}
			} finally {
				dbCloseLock.readLock().unlock();
			}
		} catch (RocksDBException e) {
			logger.error("", e);
		} finally {
			inFlightTids.remove(ByteBuffer.ToLongBE(tidBytes, 0));
		}
	}
}
