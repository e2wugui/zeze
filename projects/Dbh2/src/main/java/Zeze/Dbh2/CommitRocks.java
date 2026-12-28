package Zeze.Dbh2;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import Zeze.Builtin.Dbh2.BBatchTid;
import Zeze.Builtin.Dbh2.BPrepareBatch;
import Zeze.Builtin.Dbh2.BRefused;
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
import org.rocksdb.RocksDBException;
import org.rocksdb.WriteOptions;
import org.jspecify.annotations.Nullable;
import Zeze.Builtin.Dbh2.Commit.BTransactionState.Data;

/**
 * Dbh2 事务提交点存储（RocksDB），负责事务 prepare/commit/undo 记录与失败重做。
 */
public class CommitRocks {
	private static final Logger logger = LogManager.getLogger(CommitRocks.class);

	private final Dbh2AgentManager manager;
	private final RocksDatabase database;
	private final RocksDatabase.Table commitPoint;
	private final RocksDatabase.Table commitIndex;
	// 2PC 提交点默认随 Dbh2Config.commitSyncWrite 开启 sync 写，严防 CommitServer 掉电丢 eCommitting
	private WriteOptions writeOptions;
	private final DaemonTimer redoDaemon = new DaemonTimer("CommitRocks.redoTimer", 60_000, this::redoTimer);
	private final AtomicBoolean fastRedoScheduled = new AtomicBoolean();
	private final AtomicBoolean fastRedoPending = new AtomicBoolean();
	private final ReentrantReadWriteLock dbCloseLock = new ReentrantReadWriteLock();
	private volatile @Nullable Future<?> fastRedoFuture;
	private volatile boolean closed;
	// 在途 prepare 集合：登记先于 ePreparing 落盘，防止 redoTimer 抢先 undo 在途事务
	private final Set<Long> inFlightTids = ConcurrentHashMap.newKeySet();
	// 每 tid 指数退避状态（1s -> 2s -> ... -> 60s），隔离失联桶防止队头阻塞饿死其他待重做事务
	private static final long REDO_BACKOFF_MIN_MS = 1_000L;
	private static final long REDO_BACKOFF_MAX_MS = 60_000L;

	private record RedoBackoff(int attempts, long nextRetryNanos) {
	}

	private final ConcurrentHashMap<Long, RedoBackoff> redoBackoffs = new ConcurrentHashMap<>();

	public CommitRocks(Dbh2AgentManager manager, int serverId) throws RocksDBException {
		this.manager = manager;
		this.writeOptions = manager.getDbh2Config().isCommitSyncWrite()
				? RocksDatabase.getSyncWriteOptions()
				: RocksDatabase.getDefaultWriteOptions();
		database = new RocksDatabase(PropertiesHelper.getString("Dbh2CommitRocksHome", "CommitRocks") + serverId);
		commitPoint = database.getOrAddTable("CommitPoint");
		commitIndex = database.getOrAddTable("CommitIndex");
	}

	public Dbh2AgentManager getManager() {
		return manager;
	}

	// RPC 等待兜底超时，防止极端竞态下 future 永不完成导致无界悬挂
	private long rpcAwaitTimeoutMs() {
		return manager.getDbh2Config().getRpcTimeout() + Dbh2Agent.SendForWaitGraceMs;
	}

	public void start() {
		// 异步触发启动期首轮 redo，不阻塞 Commit/Dbh2AgentManager.start() 建连与监听就绪
		redoDaemon.start();
		scheduleFastRedo(0L);
	}

	private void redoTimer() throws RocksDBException {
		// dbCloseLock 严格作为叶子锁：仅在扫描本地 RocksDB 索引期间持有读锁，解锁后再发起 openBucket 与 RPC，
		// 彻底杜绝与 Dbh2AgentManager.stop() 构成 ABBA 死锁，且停机不被长时 RPC 阻塞。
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
			if (redo(key)) {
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

	/** prepare 阶段在落盘 eCommitting 之前失败且已干净回滚的确定性瞬态冲突（上层可安全重试，不触发 TAINTED_HALT）。 */
	public static final class PreCommitConflictException extends RuntimeException {
		private final Set<String> staleTables;

		public PreCommitConflictException(Throwable cause) {
			this(cause, Collections.emptySet());
		}

		public PreCommitConflictException(Throwable cause, Collection<String> staleTables) {
			super("Dbh2 prepare rolled back cleanly before commit-point: " + cause.getMessage(), cause);
			this.staleTables = staleTables.isEmpty()
					? Collections.emptySet()
					: Collections.unmodifiableSet(new LinkedHashSet<>(staleTables));
		}

		public Set<String> getStaleTables() {
			return staleTables;
		}
	}

	private boolean redo(byte[] key) throws RocksDBException {
		var tid = ByteBuffer.ToLongBE(key, 0);
		// 先读在途标志再读提交点，避免并发提交删记录后误判为待撤销
		var inFlight = inFlightTids.contains(tid);
		byte @Nullable [] value;
		dbCloseLock.readLock().lock();
		try {
			if (closed)
				return true;
			value = commitPoint.get(key);
		} finally {
			dbCloseLock.readLock().unlock();
		}
		if (null == value) {
			logger.warn("redo but commit point not found. tid={}", tid);
			return true;
		}
		var state = new BTransactionState.Data();
		state.decode(ByteBuffer.Wrap(value));
		var committing = state.getState() == Commit.eCommitting;
		if (!committing && (state.getState() != Commit.ePreparing || inFlight))
			return true;

		try {
			if (committing) {
				deliverCommitsOrdered(tid, state);
			} else {
				var futures = new ArrayList<TaskCompletionSource<RaftRpc<BBatchTid.Data, EmptyBean.Data>>>();
				for (var e : state.getBuckets()) {
					futures.add(manager.openBucket(e).undoBatch(tid));
				}
				for (var e : futures) {
					var r = e.getNonNull(rpcAwaitTimeoutMs(), TimeUnit.MILLISECONDS);
					// appendLog 失败时服务端返回非零码，必须抛错保留重做索引
					if (r.getResultCode() != 0 && r.getResultCode() != Procedure.RaftApplied)
						throw new RuntimeException("redo undo error=" + IModule.getErrorCode(r.getResultCode()));
				}
			}
			removeTransactionRecord(key);
			return true;
		} catch (Throwable ex) {
			logger.error("redo failed, will retry with backoff. tid={}", tid, ex);
			return false;
		}
	}

	/**
	 * 范式 D 严格两阶段交付顺序：先向所有非栅栏业务桶投递 commitBatch 并等待全部落盘可见，
	 * 最后才向 _ZezeLeaseFence_ 栅栏桶投递 commitBatch 释放栅栏 Lockey，
	 * 确保 revokeFenceEpoch 返回成功时所有旧事务业务写要么已对 Get 可见、要么永不提交。
	 */
	private void deliverCommitsOrdered(long tid, BTransactionState.Data state) {
		var fenceBuckets = state.getFenceBuckets();
		if (fenceBuckets.isEmpty()) {
			var futures = new ArrayList<TaskCompletionSource<RaftRpc<BBatchTid.Data, EmptyBean.Data>>>();
			for (var e : state.getBuckets())
				futures.add(manager.openBucket(e).commitBatch(tid));
			awaitCommitFutures(futures);
			return;
		}
		var fenceSet = new java.util.HashSet<>(fenceBuckets);
		var bizFutures = new ArrayList<TaskCompletionSource<RaftRpc<BBatchTid.Data, EmptyBean.Data>>>();
		for (var e : state.getBuckets()) {
			if (!fenceSet.contains(e))
				bizFutures.add(manager.openBucket(e).commitBatch(tid));
		}
		awaitCommitFutures(bizFutures);
		if (fenceBuckets.size() == 1) {
			var fenceFutures = new ArrayList<TaskCompletionSource<RaftRpc<BBatchTid.Data, EmptyBean.Data>>>(1);
			fenceFutures.add(manager.openBucket(fenceBuckets.getFirst()).commitBatch(tid));
			awaitCommitFutures(fenceFutures);
		} else {
			// 多栅栏桶（如 _ZezeLeaseFence_ 分裂后 activateFenceSlot 跨 floor 桶与 slot 桶）：
			// 按序提交并等待前置 slot 桶全部 apply 后，最后提交末尾 eFenceCheckFloor 桶释放 floor 共享锁，
			// 杜绝 floor 锁提前释放导致并发 gcRevokedFences 推进底线并漏删在途 slot 写入进而复活已 GC 旧代次。
			for (var bucket : fenceBuckets) {
				var single = new ArrayList<TaskCompletionSource<RaftRpc<BBatchTid.Data, EmptyBean.Data>>>(1);
				single.add(manager.openBucket(bucket).commitBatch(tid));
				awaitCommitFutures(single);
			}
		}
	}

	private void awaitCommitFutures(ArrayList<TaskCompletionSource<RaftRpc<BBatchTid.Data, EmptyBean.Data>>> futures) {
		for (var e : futures) {
			var r = e.getNonNull(rpcAwaitTimeoutMs(), TimeUnit.MILLISECONDS);
			// 非零回包表示未 apply，保留提交点交 redoTimer 重试
			if (r.getResultCode() != 0 && r.getResultCode() != Procedure.RaftApplied)
				throw new RuntimeException("commit error=" + IModule.getErrorCode(r.getResultCode()));
		}
	}

	public void close() {
		closed = true;
		var f = fastRedoFuture;
		if (f != null)
			f.cancel(false);
		redoDaemon.stop();
		// 等待在途 fastRedo / redoTimer 退出 RocksDB 访问后再关闭底层句柄，杜绝 native use-after-close
		dbCloseLock.writeLock().lock();
		try {
			database.close();
		} finally {
			dbCloseLock.writeLock().unlock();
		}
	}

	private void scheduleFastRedo() {
		scheduleFastRedo(1_000L);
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

	public void setWriteOptions(WriteOptions writeOptions) {
		this.writeOptions = writeOptions;
	}

	public WriteOptions getWriteOptions() {
		return writeOptions;
	}

	public RocksDatabase.Table getCommitPoint() {
		return commitPoint;
	}

	public @Nullable Data query(long tid) throws RocksDBException {
		var tidBytes = new byte[8];
		ByteBuffer.longBeHandler.set(tidBytes, 0, tid);
		byte @Nullable [] value;
		dbCloseLock.readLock().lock();
		try {
			if (closed)
				throw new IllegalStateException("CommitRocks closed");
			value = commitPoint.get(tidBytes);
		} finally {
			dbCloseLock.readLock().unlock();
		}
		if (null == value) {
			logger.warn("query but not found {}", tid);
			return null;
		}
		var state = new BTransactionState.Data();
		state.decode(ByteBuffer.Wrap(value));
		logger.info("query {}:{}", tid, state);
		return state;
	}

	private void undo(long tid, BTransactionState.Data state) {
		var futures = new ArrayList<TaskCompletionSource<RaftRpc<BBatchTid.Data, EmptyBean.Data>>>();
		for (var e : state.getBuckets()) {
			futures.add(manager.openBucket(e).undoBatch(tid));
		}
		for (var e : futures) {
			var response = e.getNonNull(rpcAwaitTimeoutMs(), TimeUnit.MILLISECONDS);
			if (response.getResultCode() != 0 && response.getResultCode() != Procedure.RaftApplied)
				throw new RuntimeException("undo error=" + IModule.getErrorCode(response.getResultCode()));
		}
	}

	private boolean rollbackPrepare(long tid, byte[] tidBytes, BTransactionState.Data state, Throwable failure) {
		try {
			undo(tid, state);
			removeTransactionRecord(tidBytes); // 仅在全部参与方确认undo后删除重放记录。
			return true;
		} catch (Throwable undoError) {
			failure.addSuppressed(undoError);
			return false;
		} finally {
			// 无论undo结果如何，本次调用已结束；保留的ePreparing由周期redo接管。
			inFlightTids.remove(tid);
		}
	}

	private record PrepareFutureEntry(
			String bucket,
			TaskCompletionSourceX<RaftRpc<BPrepareBatch.Data, BRefused.Data>> future,
			boolean redirected) {
	}

	private record PrepareRetrySpec(String bucket, BPrepareBatch.Data arg, boolean redirected) {
	}

	private record PrepareRedirectSpec(String bucket, BPrepareBatch.Data batch,
									   boolean fenceBucket, boolean floorCheckBucket) {
	}

	private static boolean isFloorCheckBatch(BPrepareBatch.Data pb) {
		for (var op : pb.getBatch().getFenceGuards().values()) {
			if (op == AbstractDbh2.eFenceCheckFloor)
				return true;
		}
		return false;
	}

	private static final long CODE_DUPLICATE_TID = IModule.errorCode(AbstractDbh2.ModuleId, AbstractDbh2.eDuplicateTid);
	private static final long CODE_FENCE_REJECTED = IModule.errorCode(AbstractDbh2.ModuleId, AbstractDbh2.eFenceRejected);
	private static final long CODE_BUCKET_NOT_READY = IModule.errorCode(AbstractDbh2.ModuleId, AbstractDbh2.eBucketNotReady);
	private static final long CODE_BUCKET_NOT_FOUND = IModule.errorCode(AbstractDbh2.ModuleId, AbstractDbh2.eBucketNotFound);
	private static final long CODE_BUCKET_MISMATCH = IModule.errorCode(AbstractDbh2.ModuleId, AbstractDbh2.eBucketMismatch);

	/** 派发循环中途异常时尽力排空已发出的 PrepareBatch RPC，避免 rollbackPrepare(UndoBatch) 抢先与在途 Prepare 竞态锁桶 140s。 */
	private void drainDispatchedFuturesBestEffort(long tid, ArrayList<PrepareFutureEntry> dispatched) {
		LeaseFence.FenceRejectedException fenceRejected = null;
		for (var e : dispatched) {
			try {
				var r = e.future().getNonNull(rpcAwaitTimeoutMs(), TimeUnit.MILLISECONDS);
				if (r.getResultCode() == CODE_FENCE_REJECTED && fenceRejected == null) {
					fenceRejected = new LeaseFence.FenceRejectedException(0L, -1, 0L,
							"dbh2 lease fence rejected during prepare drain: tid=" + tid);
				}
			} catch (Throwable ignored) {
			}
		}
		if (fenceRejected != null)
			throw fenceRejected;
	}

	static String encodeStaleTableKey(String masterName, String databaseName, String tableName) {
		return masterName + '\0' + databaseName + '\0' + tableName;
	}

	private ArrayList<PrepareFutureEntry> processPrepareFutures(
			long tid, byte[] tidBytes, BTransactionState.Data state, String queryHost, int queryPort,
			ArrayList<PrepareFutureEntry> futures, long prepareStartNanos, long prepareMaxTime,
			Set<String> staleTables)
			throws RocksDBException {
		var redirects = new ArrayList<PrepareRedirectSpec>();
		var redirectBuckets = new java.util.HashSet<String>();
		var retrySpecs = new ArrayList<PrepareRetrySpec>();
		LeaseFence.FenceRejectedException fenceRejected = null;
		Throwable firstError = null;
		// 必须排空本轮全部 future，再决定抛错或发起重试/重定向，避免半途抛错遗留未完成 RPC 且确保 FenceRejectedException 优先传播
		for (var e : futures) {
			RaftRpc<BPrepareBatch.Data, BRefused.Data> r;
			try {
				r = e.future().getNonNull(rpcAwaitTimeoutMs(), TimeUnit.MILLISECONDS);
			} catch (Throwable ex) {
				if (firstError == null)
					firstError = ex;
				continue;
			}
			var code = r.getResultCode();
			if (code == CODE_DUPLICATE_TID) {
				// 无论是否重定向，eDuplicateTid 均意味着服务端无法返回本轮真实 prepare 结果/BRefused（或上次 Prepare 未落盘）：
				// 严禁静默视作成功，必须报错触发回滚并由上层换新 tid 重试！
				if (e.redirected()) {
					staleTables.add(encodeStaleTableKey(r.Argument.getMaster(), r.Argument.getDatabase(), r.Argument.getTable()));
					manager.startRefreshMasterTable(r.Argument.getMaster(), r.Argument.getDatabase(), r.Argument.getTable());
				}
				if (firstError == null) {
					firstError = new RuntimeException("prepare duplicate tid=" + tid
							+ " bucket=" + e.bucket() + " redirected=" + e.redirected());
				}
				continue;
			}
			if (code == CODE_FENCE_REJECTED) {
				if (fenceRejected == null) {
					fenceRejected = new LeaseFence.FenceRejectedException(0L, -1, 0L,
							"dbh2 lease fence rejected during prepare: tid=" + tid);
				}
				continue;
			}
			if (code == CODE_BUCKET_NOT_READY || code == Procedure.RaftRetry) {
				logger.info("prepare retry {} code={} tid={} master={}", e.bucket(),
						IModule.getErrorCode(code), tid, r.Argument.getMaster());
				retrySpecs.add(new PrepareRetrySpec(e.bucket(), r.Argument, e.redirected()));
				continue;
			}
			if (code != 0 && code != Procedure.RaftApplied) {
				if (code == CODE_BUCKET_NOT_FOUND || code == CODE_BUCKET_MISMATCH) {
					staleTables.add(encodeStaleTableKey(r.Argument.getMaster(), r.Argument.getDatabase(), r.Argument.getTable()));
					manager.startRefreshMasterTable(r.Argument.getMaster(), r.Argument.getDatabase(), r.Argument.getTable());
				}
				if (firstError == null)
					firstError = new RuntimeException("prepare error=" + IModule.getErrorCode(code));
				continue;
			}
			// 【dbh2 拒绝模式结果处理】
			var refused = r.Result.getRefused();
			if (!refused.isEmpty()) {
				staleTables.add(encodeStaleTableKey(r.Argument.getMaster(), r.Argument.getDatabase(), r.Argument.getTable()));
				manager.startRefreshMasterTable(r.Argument.getMaster(), r.Argument.getDatabase(), r.Argument.getTable());
				boolean isFenceTable = LeaseFence.TABLE_NAME.equals(r.Argument.getTable());
				for (var eRefuse : refused.entrySet()) {
					if (state.getBuckets().contains(eRefuse.getKey()) || !redirectBuckets.add(eRefuse.getKey())) {
						// 目标桶本事务已准备过同一 tid，不能追加重定向批，立即回滚换新 tid 重试
						if (firstError == null)
							firstError = new RuntimeException("prepare redirect target already participating tid="
									+ tid + " bucket=" + eRefuse.getKey());
						continue;
					}
					var batch = new BPrepareBatch.Data();
					batch.setMaster(r.Argument.getMaster());
					batch.setDatabase(r.Argument.getDatabase());
					batch.setTable(r.Argument.getTable());

					batch.getBatch().setQueryIp(queryHost);
					batch.getBatch().setQueryPort(queryPort);
					batch.getBatch().setTid(tid);
					batch.getBatch().setPuts(eRefuse.getValue().getPuts());
					batch.getBatch().setDeletes(eRefuse.getValue().getDeletes());
					batch.getBatch().setFenceGuards(eRefuse.getValue().getFenceGuards());
					batch.getBatch().setFenced(r.Argument.getBatch().isFenced());
					boolean isFenceBucket = isFenceTable || !eRefuse.getValue().getFenceGuards().isEmpty();
					boolean isFloorCheck = isFenceBucket && isFloorCheckBatch(batch);
					redirects.add(new PrepareRedirectSpec(eRefuse.getKey(), batch, isFenceBucket, isFloorCheck));
				}
			}
		}
		if (fenceRejected != null)
			throw fenceRejected;
		if (firstError != null) {
			if (firstError instanceof RocksDBException re)
				throw re;
			if (firstError instanceof RuntimeException rte)
				throw rte;
			throw new RuntimeException(firstError);
		}
		var retries = new ArrayList<PrepareFutureEntry>();
		if (retrySpecs.isEmpty() && redirects.isEmpty())
			return retries;
		// 在派发新一轮重试/重定向 PrepareBatch 之前先检查 prepareMaxTime：
		// 严禁已超时还发出新一轮 RPC 后立即 break 丢弃并并发 UndoBatch，导致迟到 Prepare 锁死键长达 bucketMaxTime(140s)！
		if (TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - prepareStartNanos) > prepareMaxTime)
			return retries;
		if (!retrySpecs.isEmpty()) {
			try {
				Thread.sleep(200); // NotReady拒绝很快，节流重发轮次，避免空转打服务端。
			} catch (InterruptedException ex) {
				Thread.currentThread().interrupt();
			}
			if (TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - prepareStartNanos) > prepareMaxTime)
				return retries;
		}
		if (!redirects.isEmpty()) {
			for (var redirect : redirects) {
				state.getBuckets().add(redirect.bucket());
				if (redirect.fenceBucket() && !state.getFenceBuckets().contains(redirect.bucket())) {
					if (redirect.floorCheckBucket())
						state.getFenceBuckets().add(redirect.bucket());
					else
						state.getFenceBuckets().add(0, redirect.bucket());
				}
			}
			// 必须在派发本轮任何 retrySpecs / redirects RPC 之前落盘保存 ePreparing，
			// 否则 saveCommitPoint 失败时已发出的 retrySpecs 将绕过 await 与后续 rollbackPrepare 并发竞争。
			saveCommitPoint(tidBytes, state, Commit.ePreparing);
		}
		try {
			for (var spec : retrySpecs)
				retries.add(new PrepareFutureEntry(spec.bucket(), manager.openBucket(spec.bucket()).prepareBatch(spec.arg()), spec.redirected()));
			for (var redirect : redirects)
				retries.add(new PrepareFutureEntry(redirect.bucket(), manager.openBucket(redirect.bucket()).prepareBatch(redirect.batch()), true));
		} catch (Throwable dispatchEx) {
			drainDispatchedFuturesBestEffort(tid, retries);
			throw dispatchEx;
		}
		return retries;
	}

	public long prepare(String queryHost, int queryPort, BTransactionState.Data state, BPrepareBatches.Data batches,
						byte @Nullable [] tidEncoded) {
		return prepare(queryHost, queryPort, state, batches, tidEncoded, new LinkedHashSet<>());
	}

	private long prepare(String queryHost, int queryPort, BTransactionState.Data state, BPrepareBatches.Data batches,
						 byte @Nullable [] tidEncoded, Set<String> staleTables) {
		var participants = batches.getDatas().values().iterator();
		if (!participants.hasNext())
			throw new IllegalArgumentException("Dbh2 prepare requires at least one bucket");
		var masterName = participants.next().getMaster();
		while (participants.hasNext()) {
			if (!masterName.equals(participants.next().getMaster()))
				throw new IllegalArgumentException("Dbh2 transaction spans multiple Masters");
		}
		var tid = manager.nextTransactionId(masterName);
		var tidBytes = null != tidEncoded ? tidEncoded : new byte[8];
		ByteBuffer.longBeHandler.set(tidBytes, 0, tid);
		// 桶侧也按单调钟计龄。协调者墙钟回拨不得延长 prepare 决策窗口。
		var prepareStartNanos = System.nanoTime();
		var prepareMaxTime = manager.getDbh2Config().getPrepareMaxTime();
		inFlightTids.add(tid); // 先登记再写ePreparing：redoTimer"先读索引、后查在途"的次序才无竞态
		try {
			saveCommitPoint(tidBytes, state, Commit.ePreparing);
			var futures = new ArrayList<PrepareFutureEntry>();
			try {
				for (var e : batches.getDatas().entrySet()) {
					var batch = e.getValue();
					batch.getBatch().setQueryIp(queryHost);
					batch.getBatch().setQueryPort(queryPort);
					batch.getBatch().setTid(tid);
					futures.add(new PrepareFutureEntry(e.getKey(), manager.openBucket(e.getKey()).prepareBatch(batch), false));
				}
			} catch (Throwable dispatchEx) {
				drainDispatchedFuturesBestEffort(tid, futures);
				throw dispatchEx;
			}

			// 处理 prepare 结果，含拒绝模式重定向循环：
			// 已派发到 futures 中的 RPC 必须经 processPrepareFutures 完整排空后再退出，
			// 严禁在循环顶直接按 prepareMaxTime break 丢弃在途 RPC 并并发发起 rollbackPrepare(UndoBatch)；
			// processPrepareFutures 在派发下一轮前已严格按 prepareMaxTime 熔断并返回空列表。
			while (!futures.isEmpty()) {
				futures = processPrepareFutures(
						tid, tidBytes, state, queryHost, queryPort, futures, prepareStartNanos, prepareMaxTime, staleTables);
			}

		} catch (Throwable ex) {
			boolean undoClean = rollbackPrepare(tid, tidBytes, state, ex);
			if (!undoClean)
				scheduleFastRedo();
			if (ex instanceof LeaseFence.FenceRejectedException fre)
				throw fre;
			if (undoClean)
				throw new PreCommitConflictException(ex, staleTables);
			throw new RuntimeException(ex);
		}

		if (TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - prepareStartNanos) > prepareMaxTime) {
			var ex = new RuntimeException(Str.format("max prepare time exceed. time={}", prepareMaxTime));
			boolean undoClean = rollbackPrepare(tid, tidBytes, state, ex);
			if (!undoClean)
				scheduleFastRedo();
			if (undoClean)
				throw new PreCommitConflictException(ex, staleTables);
			throw ex;
		}
		return tid;
	}

	/** decide+deliver的衔接载荷：应答点（decide返回）与投递点（异步deliver）间的传递。 */
	public static final class CommitDecision {
		public final long tid;
		public final byte[] tidBytes;
		public final BTransactionState.Data state;
		public final Set<String> staleTables;
		final long decideStartNanos;

		CommitDecision(long tid, byte[] tidBytes, BTransactionState.Data state,
					   Set<String> staleTables, long decideStartNanos) {
			this.tid = tid;
			this.tidBytes = tidBytes;
			this.state = state;
			this.staleTables = staleTables.isEmpty()
					? Collections.emptySet()
					: Collections.unmodifiableSet(staleTables);
			this.decideStartNanos = decideStartNanos;
		}
	}

	// 决定阶段：prepare 并落盘 eCommitting，成功后事务终局为提交，后续投递由 redoTimer 兜底
	public CommitDecision commitDecide(String queryHost, int queryPort, BPrepareBatches.Data batches) {
		long decideStartNanos = System.nanoTime();
		var state = buildTransactionState(batches);
		var tidBytes = new byte[8];
		var staleTables = new LinkedHashSet<String>();
		var tid = prepare(queryHost, queryPort, state, batches, tidBytes, staleTables);

		try {
			// 保存 commit-point，如果失败，则 undo。
			saveCommitPoint(tidBytes, state, Commit.eCommitting);
		} catch (Throwable ex) {
			if (!rollbackPrepare(tid, tidBytes, state, ex))
				scheduleFastRedo();
			if (ex instanceof LeaseFence.FenceRejectedException fre)
				throw fre;
			throw new RuntimeException(ex);
		}
		return new CommitDecision(tid, tidBytes, state, staleTables, decideStartNanos);
	}

	// 投递阶段：按先业务桶、后栅栏桶顺序发送 commitBatch，短退避重试；全部成功后删除提交点。
	// 若全部重试仍失败，调度快速 redo 并抛出异常，严禁向调用方返回 0 破坏写后读线性一致性！
	public void commitDeliver(CommitDecision decision) {
		Throwable last = null;
		long deliverStartNanos = System.nanoTime();
		var cfg = manager.getDbh2Config();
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
		scheduleFastRedo();
		throw new RuntimeException("commitDeliver failed for tid=" + decision.tid + " (queued for fast redo)", last);
	}

	// 本地提交模式：decide+deliver同步串行。
	public void commit(String queryHost, int queryPort, BPrepareBatches.Data batches) {
		commitDeliver(commitDecide(queryHost, queryPort, batches));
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
		// eFenceCheckFloor 桶始终置于 fenceBuckets 末尾，确保分裂栅栏桶提交时 slot 桶先 apply 再释放 floor 共享锁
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

	// 事务终结时同批删除 commitIndex 与 commitPoint，防止 commitPoint 无界增长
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
			// 仅记日志，未删除的索引由重启与 redoTimer 重试
			logger.error("", e);
		} finally {
			// 必须在删除记录之后移除在途登记，避免 redo 并发误判
			inFlightTids.remove(ByteBuffer.ToLongBE(tidBytes, 0));
		}
	}
}
