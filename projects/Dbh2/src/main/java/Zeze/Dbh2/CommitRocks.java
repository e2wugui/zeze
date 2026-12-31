package Zeze.Dbh2;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import Zeze.Builtin.Dbh2.BBatchTid;
import Zeze.Builtin.Dbh2.BPrepareBatch;
import Zeze.Builtin.Dbh2.Commit.BCommitBucket;
import Zeze.Builtin.Dbh2.Commit.BPrepareBatches;
import Zeze.Builtin.Dbh2.Commit.BTransactionState;
import Zeze.Dbh2.Master.MasterTable;
import Zeze.IModule;
import Zeze.Raft.RaftRpc;
import Zeze.Serialize.ByteBuffer;
import Zeze.Transaction.EmptyBean;
import Zeze.Transaction.LeaseFence;
import Zeze.Transaction.Procedure;
import Zeze.Util.DaemonTimer;
import Zeze.Util.PropertiesHelper;
import Zeze.Util.RocksDatabase;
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

		/** 直接读取 Master 主拓扑，不能使用客户端路由缓存。 */
		default MasterTable.@Nullable Data getMasterBuckets(String masterName, String database, String table) {
			return null;
		}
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
	private final DaemonTimer redoDaemon = new DaemonTimer("CommitRocks.redoTimer", 60_000, () -> scheduleFastRedo(0L));
	private final ReentrantLock redoLock = new ReentrantLock();
	// redoLock 只串行化扫描、登记和摘除。每个 tid 至多排队或执行一次，网络等待在锁外。
	private final HashMap<Long, CompletableFuture<Void>> redoTasks = new HashMap<>();
	private static final int MAX_REDO_PER_BUCKET = 2;
	private final HashMap<String, Integer> redoBucketUsage = new HashMap<>();
	private final HashMap<String, ArrayDeque<RedoWaiter>> redoWaiters = new HashMap<>();
	private final ExecutorService redoWorkers = Executors.newFixedThreadPool(8,
			Thread.ofVirtual().name("CommitRocks.redo-", 0).factory());
	private final ReentrantLock fastRedoLock = new ReentrantLock();
	private @Nullable Future<?> fastRedoFuture;
	private long fastRedoGen;
	private long fastRedoTargetNanos;
	private boolean fastRedoRunning;
	private long pendingRedoDelayMs = -1L;
	private final ReentrantReadWriteLock dbCloseLock = new ReentrantReadWriteLock();
	private volatile boolean closed;
	private final Set<Long> inFlightTids = ConcurrentHashMap.newKeySet();

	private static final long REDO_BACKOFF_MIN_MS = 1_000L;
	private static final long REDO_BACKOFF_MAX_MS = 60_000L;
	// eAborted 死桶有界清理最小重做次数（须同时满足连续失败 >=6 次且耗时 >= bucketMaxTime）
	private static final int ABORTED_REDO_MIN_ATTEMPTS = 6;

	private record RedoBackoff(int attempts, long firstAttemptNanos, long lastAttemptNanos, long nextRetryNanos) {
	}

	private enum RedoOutcome {
		NEXT_STAGE,
		DONE,
		FAILED_COMMITTING,
		FAILED_ABORTED,
		FAILED_CLEANUP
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
		return countPendingCommits(Integer.MAX_VALUE);
	}

	/** 最多计数 limit 条，关闭时返回 -1。drain 只需判断索引是否为空。 */
	int countPendingCommits(int limit) throws RocksDBException {
		if (limit <= 0)
			throw new IllegalArgumentException("limit must be positive");
		dbCloseLock.readLock().lock();
		try {
			if (closed)
				return -1;
			int count = 0;
			try (var it = commitIndex.iterator()) {
				for (it.seekToFirst(); !closed && RocksDatabase.isValidOrThrow(it); it.next()) {
					if (++count == limit)
						break;
				}
			}
			return closed ? -1 : count;
		} finally {
			dbCloseLock.readLock().unlock();
		}
	}

	/** 立即唤醒所有待重做 tid（保留 attempts 与 firstAttemptNanos，避免 drain() 重置 eAborted 有界收敛计时）。 */
	public void triggerFastRedoNow() {
		long now = System.nanoTime();
		redoBackoffs.replaceAll((tid, b) -> new RedoBackoff(b.attempts(), b.firstAttemptNanos(), b.lastAttemptNanos(), now));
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
		return (long)host.getDbh2Config().getRpcTimeout() + Dbh2Agent.SendForWaitGraceMs;
	}

	// 后台 redo 不继承前台截止时间，保留原来的逐 RPC 等待方式。
	private static final long NO_DEADLINE = Long.MAX_VALUE;

	private long foregroundDeadline(long startNanos) {
		// 与 getCommitRpcTimeout 的应答余量一致。
		return startNanos + TimeUnit.MILLISECONDS.toNanos(host.getDbh2Config().getCommitRpcTimeout() - 5_000L);
	}

	private long roundDeadline(long deadline) {
		if (deadline == NO_DEADLINE)
			return NO_DEADLINE;
		long now = System.nanoTime();
		return now + Math.min(deadline - now, TimeUnit.MILLISECONDS.toNanos(rpcAwaitTimeoutMs()));
	}

	private long remainingWait(long deadline) {
		// getNonNull(0, ...) 仍可收集已完成的 ACK 及 Fence 拒绝。
		return deadline == NO_DEADLINE ? TimeUnit.MILLISECONDS.toNanos(rpcAwaitTimeoutMs())
				: Math.max(0L, deadline - System.nanoTime());
	}

	public void start() {
		redoDaemon.start();
		scheduleFastRedo(0L);
	}

	public void close() {
		closed = true;
		Future<?> f;
		fastRedoLock.lock();
		try {
			f = fastRedoFuture;
			fastRedoFuture = null;
			pendingRedoDelayMs = -1L;
		} finally {
			fastRedoLock.unlock();
		}
		if (f != null)
			f.cancel(false);
		redoDaemon.stop();
		redoLock.lock();
		try {
			// 不等待网络应答。持久记录留给下次启动，关库仍由 dbCloseLock 排空本地读写。
			for (var task : redoTasks.values())
				task.cancel(true);
			redoTasks.clear();
			redoWaiters.clear();
			redoBucketUsage.clear();
			redoWorkers.shutdownNow();
		} finally {
			redoLock.unlock();
		}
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

	private static boolean hasPendingOrderingConstraint(BTransactionState.Data state) {
		var fenceBuckets = state.getFenceBuckets();
		if (fenceBuckets.isEmpty())
			return false;
		if (fenceBuckets.size() > 1)
			return true;
		var fenceSet = new HashSet<>(fenceBuckets);
		for (var b : state.getBuckets()) {
			if (!fenceSet.contains(b))
				return true;
		}
		return false;
	}

	/**
	 * 桶侧超时悬挂事务的原子裁决入口：
	 * <ul>
	 *   <li>若已落盘 {@code eCommitting} 且已无前置顺序约束（无未确认业务桶且剩余栅栏桶至多 1 个），
	 *       返回 {@link Commit#eResolveCommit}（允许桶自主提交自愈）；</li>
	 *   <li>若已落盘 {@code eCommitting} 且仍有未确认业务桶或多跳栅栏桶顺序约束，为严守“业务桶先提交、栅栏/floor 桶后提交”的有序协议，
	 *       立即触发协调器快速重做并返回 {@link Commit#eResolvePending}，禁止栅栏桶越序提前提交放锁；</li>
	 *   <li>若仍处于 {@code ePreparing}，在每 tid 锁内原子切换为 {@code eAborted}（阻断并发 {@link #commitDecide} 提交）并返回 {@link Commit#eResolveAbort}；</li>
	 *   <li>若已 {@code eAborted} 或不存在，直接返回 {@link Commit#eResolveAbort}。</li>
	 * </ul>
	 */
	public int resolve(long tid) throws RocksDBException {
		var tidBytes = encodeTid(tid);
		var lock = tidLock(tid);
		boolean needRedo = false;
		int decision;
		lock.lock();
		try {
			var state = readCommitPoint(tidBytes);
			if (state == null || state.getState() == Commit.eAborted) {
				decision = Commit.eResolveAbort;
			} else if (state.getState() == Commit.eCommitting) {
				if (hasPendingOrderingConstraint(state)) {
					needRedo = !inFlightTids.contains(tid);
					decision = Commit.eResolvePending;
				} else {
					decision = Commit.eResolveCommit;
				}
			} else {
				// ePreparing -> eAborted 原子翻转，彻底杜绝后续转为 eCommitting
				saveCommitPoint(tidBytes, state, Commit.eAborted);
				needRedo = !inFlightTids.contains(tid);
				decision = Commit.eResolveAbort;
			}
		} finally {
			lock.unlock();
		}
		if (needRedo) {
			boolean shouldKick = true;
			if (decision == Commit.eResolvePending) {
				long now = System.nanoTime();
				var advanced = new boolean[]{true};
				redoBackoffs.computeIfPresent(tid, (k, b) -> {
					if ((now - b.lastAttemptNanos()) >= TimeUnit.MILLISECONDS.toNanos(REDO_BACKOFF_MIN_MS))
						return new RedoBackoff(b.attempts(), b.firstAttemptNanos(), now, now);
					advanced[0] = false;
					return b;
				});
				shouldKick = advanced[0];
			}
			if (shouldKick)
				scheduleFastRedo(0L);
		}
		return decision;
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

	List<Future<?>> redoTimer() throws RocksDBException {
		redoLock.lock();
		try {
			var keys = new ArrayList<byte[]>();
			dbCloseLock.readLock().lock();
			try {
				if (closed)
					return List.of();
				try (var it = commitIndex.iterator()) {
					for (it.seekToFirst(); !closed && RocksDatabase.isValidOrThrow(it); it.next())
						keys.add(it.key());
				}
			} finally {
				dbCloseLock.readLock().unlock();
			}
			var activeTids = new HashSet<Long>(keys.size() * 2);
			long earliestDelayNanos = Long.MAX_VALUE;
			for (var key : keys) {
				if (closed)
					return List.of();
				long tid = ByteBuffer.ToLongBE(key, 0);
				activeTids.add(tid);
				// 前台线程仍在途（commitDecide / commitDeliver / rollbackPrepare）的 tid 不得由 redo 并发介入
				if (inFlightTids.contains(tid) || redoTasks.containsKey(tid))
					continue;
				long now = System.nanoTime();
				var backoff = redoBackoffs.get(tid);
				if (backoff != null && (backoff.nextRetryNanos() - now) > 0) {
					earliestDelayNanos = Math.min(earliestDelayNanos, backoff.nextRetryNanos() - now);
					continue;
				}
				redoTasks.put(tid, new CompletableFuture<>());
				redoWorkers.execute(() -> prepareRedo(key, tid, backoff));
			}
			if (!redoBackoffs.isEmpty())
				redoBackoffs.keySet().retainAll(activeTids);
			if (earliestDelayNanos != Long.MAX_VALUE)
				scheduleFastRedo(Math.max(200L, TimeUnit.NANOSECONDS.toMillis(earliestDelayNanos)));
			return List.copyOf(redoTasks.values());
		} finally {
			redoLock.unlock();
		}
	}

	private record RedoWaiter(Set<String> buckets, Runnable action) {
	}

	private void prepareRedo(byte[] key, long tid, @Nullable RedoBackoff backoff) {
		RedoWaiter waiter;
		try {
			var state = loadRedoState(key, tid);
			if (state == null) {
				redoBackoffs.remove(tid);
				finishRedo(tid, Set.of());
				return;
			}
			Set<String> buckets;
			var fences = state.getFenceBuckets();
			if (state.getState() == Commit.eCommitting && !fences.isEmpty()) {
				var business = new HashSet<>(state.getBuckets());
				business.removeAll(fences);
				buckets = business.isEmpty() ? Set.of(fences.get(0)) : business;
			} else
				buckets = Set.copyOf(state.getBuckets());
			waiter = new RedoWaiter(buckets, () -> runRedo(key, tid, backoff, state, buckets));
		} catch (Throwable ex) {
			finishRedo(tid, Set.of());
			if (!closed) {
				logger.warn("load redo failed tid={}", tid, ex);
				scheduleFastRedo(REDO_BACKOFF_MIN_MS);
			}
			return;
		}
		redoLock.lock();
		try {
			if (closed || !reserveRedoBucketsLocked(waiter))
				return;
		} finally {
			redoLock.unlock();
		}
		waiter.action().run();
	}

	// 只为当前交付阶段一次性预占参与桶。遇到满额桶只在该桶排队，不占线程或其他桶的额度。
	private boolean reserveRedoBucketsLocked(RedoWaiter waiter) {
		for (var bucket : waiter.buckets()) {
			if (redoBucketUsage.getOrDefault(bucket, 0) >= MAX_REDO_PER_BUCKET) {
				redoWaiters.computeIfAbsent(bucket, __ -> new ArrayDeque<>()).addLast(waiter);
				return false;
			}
		}
		for (var bucket : waiter.buckets())
			redoBucketUsage.merge(bucket, 1, Integer::sum);
		return true;
	}

	private void finishRedo(long tid, Set<String> reserved) {
		finishRedo(tid, reserved, null);
	}

	private void finishRedo(long tid, Set<String> reserved, @Nullable Runnable nextStage) {
		redoLock.lock();
		try {
			for (var bucket : reserved) {
				redoBucketUsage.computeIfPresent(bucket, (__, n) -> n > 1 ? n - 1 : null);
				var waiters = redoWaiters.get(bucket);
				if (waiters != null && !closed) {
					// 队首可能转去等待另一个桶，继续把本桶空位交给下一个可执行事务。
					while (!waiters.isEmpty()) {
						var next = waiters.removeFirst();
						if (reserveRedoBucketsLocked(next)) {
							redoWorkers.execute(next.action());
							break;
						}
					}
					if (waiters.isEmpty())
						redoWaiters.remove(bucket);
				}
			}
			// 切换阶段前释放所有名额。保留同一个 tid 和完成信号，阻止扫描重复调度。
			if (nextStage != null && !closed) {
				redoWorkers.execute(nextStage);
				return;
			}
			var done = redoTasks.remove(tid);
			if (done != null)
				done.complete(null);
		} finally {
			redoLock.unlock();
		}
	}

	private void runRedo(byte[] key, long tid, @Nullable RedoBackoff backoff,
						 BTransactionState.Data state, Set<String> reserved) {
		long retryMs = -1;
		Runnable nextStage = null;
		try {
			if (closed)
				return;
			var outcome = deliverRedo(key, tid, state);
			if (outcome == RedoOutcome.NEXT_STAGE) {
				nextStage = () -> prepareRedo(key, tid, backoff);
				return;
			}
			if (outcome == RedoOutcome.DONE) {
				redoBackoffs.remove(tid);
				return;
			}
			long now = System.nanoTime();
			long first = backoff != null ? backoff.firstAttemptNanos() : now;
			int attempts = backoff != null ? backoff.attempts() + 1 : 1;
			long ageMs = TimeUnit.NANOSECONDS.toMillis(now - first);
			// 只有 eAborted 与记录不存在的裁决等价，绝不按时限丢弃 eCommitting。
			if (outcome == RedoOutcome.FAILED_ABORTED && attempts >= ABORTED_REDO_MIN_ATTEMPTS
					&& ageMs >= host.getDbh2Config().getBucketMaxTime() && tryExpireAbortedRecord(key, tid)) {
				redoBackoffs.remove(tid);
				logger.warn("expired unreachable eAborted commit record after {} attempts ({}ms): tid={}", attempts, ageMs, tid);
				return;
			}
			retryMs = Math.min(REDO_BACKOFF_MAX_MS, REDO_BACKOFF_MIN_MS << Math.min(attempts - 1, 6));
			redoBackoffs.put(tid, new RedoBackoff(attempts, first, now, now + TimeUnit.MILLISECONDS.toNanos(retryMs)));
		} catch (Throwable ex) {
			if (!closed) {
				logger.warn("redo worker failed tid={}", tid, ex);
				retryMs = REDO_BACKOFF_MIN_MS;
			}
		} finally {
			finishRedo(tid, reserved, nextStage);
			if (retryMs >= 0)
				scheduleFastRedo(retryMs);
		}
	}

	private boolean tryExpireAbortedRecord(byte[] key, long tid) throws RocksDBException {
		var lock = tidLock(tid);
		lock.lock();
		try {
			if (closed || inFlightTids.contains(tid))
				return false;
			var cur = readCommitPoint(key);
			if (cur == null)
				return true;
			if (cur.getState() != Commit.eAborted)
				return false; // 严禁清理 eCommitting
			return removeTransactionRecord(key);
		} finally {
			lock.unlock();
		}
	}

	private boolean redo(byte[] key, long tid) throws RocksDBException {
		RedoOutcome outcome;
		do {
			var state = loadRedoState(key, tid);
			if (state == null)
				return true;
			outcome = deliverRedo(key, tid, state);
		} while (outcome == RedoOutcome.NEXT_STAGE);
		return outcome == RedoOutcome.DONE;
	}

	private BTransactionState.@Nullable Data loadRedoState(byte[] key, long tid) throws RocksDBException {
		BTransactionState.Data state;
		var lock = tidLock(tid);
		lock.lock();
		try {
			if (closed || inFlightTids.contains(tid))
				return null;
			state = readCommitPoint(key);
			if (state == null)
				return null;
			if (state.getState() == Commit.ePreparing) {
				// 崩溃恢复遗留的 ePreparing 原子转为 eAborted 再广播 undo
				saveCommitPoint(key, state, Commit.eAborted);
			}
			return state;
		} finally {
			lock.unlock();
		}
	}

	private RedoOutcome deliverRedo(byte[] key, long tid, BTransactionState.Data state) {
		try {
			if (state.getState() == Commit.eCommitting) {
				try {
					if (!deliverCommitsOrdered(tid, key, state, NO_DEADLINE))
						return RedoOutcome.NEXT_STAGE;
				} catch (Exception ex) {
					if (closed || ex instanceof RocksDBException || interrupted(ex) || !pruneRetiredBuckets(tid, key, state))
						throw ex;
					// 剩余业务桶仍在本轮额度内，只补试一次。切到栅栏时必须重新排队。
					if (!state.getBuckets().isEmpty() && (state.getBuckets().size() == state.getFenceBuckets().size()
							|| !deliverCommitsOrdered(tid, key, state, NO_DEADLINE)))
						return RedoOutcome.NEXT_STAGE;
				}
			} else {
				undoAll(tid, key, state, NO_DEADLINE);
			}
			return removeTransactionRecord(key) ? RedoOutcome.DONE : RedoOutcome.FAILED_CLEANUP;
		} catch (Throwable ex) {
			if (!closed)
				logger.error("redo failed, will retry with backoff. tid={} state={}", tid, state.getState(), ex);
			return state.getState() == Commit.eCommitting
					? RedoOutcome.FAILED_COMMITTING
					: RedoOutcome.FAILED_ABORTED;
		}
	}

	private static boolean interrupted(Throwable ex) {
		if (ex instanceof InterruptedException || Zeze.Util.Task.getRootCause(ex) instanceof InterruptedException)
			Thread.currentThread().interrupt();
		return Thread.currentThread().isInterrupted();
	}

	private record TableKey(String database, String table) {
	}

	// 仅用于 eCommitting 的后台重做。Prepare 成功的桶只有 Move 才会退出主拓扑，
	// 而 Move 提交前必须排空事务。该 tid 已决定提交，故已退役桶必定执行过 Commit。
	private boolean pruneRetiredBuckets(long tid, byte[] key, BTransactionState.Data state) throws RocksDBException {
		var buckets = state.getBuckets();
		var identities = state.getBucketIdentities();
		if (state.getMaster().isEmpty() || identities.size() != buckets.size())
			return false;
		var retired = new ArrayList<String>();
		var activeByTable = new HashMap<TableKey, Set<Long>>();
		var fences = new HashSet<>(state.getFenceBuckets());
		boolean businessPending = buckets.size() > fences.size();
		for (int i = 0; i < buckets.size(); i++) {
			if (closed || Thread.currentThread().isInterrupted())
				return false;
			var bucket = buckets.get(i);
			// 只检查当前交付阶段，未轮到的栅栏桶不能提前裁剪。
			if (fences.contains(bucket) && (businessPending || !bucket.equals(state.getFenceBuckets().getFirst())))
				continue;
			var id = identities.get(i);
			if (id.getBucketId() <= 0 || id.getDatabase().isEmpty() || id.getTable().isEmpty())
				continue;
			var table = new TableKey(id.getDatabase(), id.getTable());
			var active = activeByTable.get(table);
			if (active == null) {
				active = new HashSet<>();
				try {
					var snapshot = host.getMasterBuckets(state.getMaster(), table.database(), table.table());
					if (snapshot != null) {
						for (var meta : snapshot.buckets())
							active.add(meta.getBucketId());
					}
				} catch (Exception ex) {
					if (interrupted(ex))
						return false;
					logger.warn("redo topology unavailable tid={} table={}", tid, table, ex);
					active.clear();
				}
				activeByTable.put(table, active);
			}
			if (!active.isEmpty() && !active.contains(id.getBucketId()))
				retired.add(bucket);
		}
		if (retired.isEmpty())
			return false;
		pruneConfirmedBucketsLocked(tid, key, state, retired, true, Commit.eCommitting);
		logger.info("redo confirmed retired buckets tid={} count={}", tid, retired.size());
		return true;
	}

	private void scheduleFastRedo(long delayMs) {
		long safeDelayMs = Math.max(0L, delayMs);
		fastRedoLock.lock();
		try {
			if (closed)
				return;
			if (fastRedoRunning) {
				pendingRedoDelayMs = pendingRedoDelayMs < 0L ? safeDelayMs : Math.min(pendingRedoDelayMs, safeDelayMs);
				return;
			}
			long targetNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(safeDelayMs);
			if (fastRedoFuture != null) {
				// 已有更早或同期的待执行调度则复用；新请求更早（如 triggerFastRedoNow(0)）则抢占取消旧调度
				if ((targetNanos - fastRedoTargetNanos) >= 0)
					return;
				fastRedoFuture.cancel(false);
				fastRedoFuture = null;
			}
			fastRedoTargetNanos = targetNanos;
			long gen = ++fastRedoGen;
			fastRedoFuture = Zeze.Util.TaskSpec.ofAction(() -> runFastRedo(gen))
					.name("CommitRocks.fastRedo")
					.scheduleNow(safeDelayMs);
		} catch (Throwable ex) {
			logger.warn("scheduleFastRedo failed", ex);
		} finally {
			fastRedoLock.unlock();
		}
	}

	private void runFastRedo(long gen) {
		fastRedoLock.lock();
		try {
			if (gen == fastRedoGen)
				fastRedoFuture = null;
			if (closed)
				return;
			if (fastRedoRunning) {
				pendingRedoDelayMs = 0L;
				return;
			}
			fastRedoRunning = true;
		} finally {
			fastRedoLock.unlock();
		}
		try {
			redoTimer();
		} catch (Throwable ex) {
			logger.warn("fast redoTimer failed", ex);
		} finally {
			long nextPending = -1L;
			fastRedoLock.lock();
			try {
				fastRedoRunning = false;
				if (!closed && pendingRedoDelayMs >= 0L) {
					nextPending = pendingRedoDelayMs;
					pendingRedoDelayMs = -1L;
				}
			} finally {
				fastRedoLock.unlock();
			}
			if (nextPending >= 0L)
				scheduleFastRedo(nextPending);
		}
	}

	// --- 2PC 决策与交付 ---

	private record PrepareEntry(String bucket, BPrepareBatch.Data arg,
								TaskCompletionSourceX<RaftRpc<BPrepareBatch.Data, EmptyBean.Data>> future) {
	}

	private PrepareEntry dispatchPrepare(String bucket, BPrepareBatch.Data arg, long deadline) {
		var cfg = host.getDbh2Config();
		if (deadline - System.nanoTime() <= 0)
			throw new RuntimeException("max prepare time exhausted tid=" + arg.getBatch().getTid());
		var agent = host.openBucket(bucket);
		long remainingMs = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime());
		// 等待超时不会撤回 Raft pending。缩短实际 RPC 超时并为 Agent 扫描超时留出宽限。
		// 短配置最多拿三分之一 Prepare 预算作宽限，不把 RPC 压到扫描周期以下。
		long graceMs = Math.min(Dbh2Agent.SendForWaitGraceMs, cfg.getPrepareMaxTime() / 3);
		long timeoutMs = Math.min(cfg.getRpcTimeout(), remainingMs - graceMs);
		if (timeoutMs <= 0 || timeoutMs < Math.min(1_000, cfg.getRpcTimeout()))
			throw new RuntimeException("max prepare time exhausted tid=" + arg.getBatch().getTid());
		return new PrepareEntry(bucket, arg, timeoutMs == cfg.getRpcTimeout()
				? agent.prepareBatch(arg) : agent.prepareBatch(arg, (int)timeoutMs));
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
		final long tid;
		try {
			tid = host.nextTransactionId(masterName);
		} catch (IllegalArgumentException iae) {
			throw iae;
		} catch (Throwable ex) {
			// 发号尚未分配任何 tid、未触碰任何桶，属于确定性 pre-commit 瞬态故障，避免上层误判 TAINTED_HALT
			throw new PreCommitConflictException(ex);
		}
		var tidBytes = encodeTid(tid);
		long prepareStartNanos = System.nanoTime();
		long foreground = foregroundDeadline(decideStartNanos);
		long prepareDeadline = prepareStartNanos + Math.min(foreground - prepareStartNanos,
				TimeUnit.MILLISECONDS.toNanos(host.getDbh2Config().getPrepareMaxTime()));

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
					pending.add(dispatchPrepare(e.getKey(), arg, prepareDeadline));
				}
			} catch (Throwable dispatchEx) {
				drainDispatchedBestEffort(tid, pending, prepareDeadline);
				throw dispatchEx;
			}

			while (!pending.isEmpty()) {
				pending = awaitPrepareRound(tid, pending, prepareDeadline);
			}

			if (prepareDeadline - System.nanoTime() <= 0)
				throw new RuntimeException("max prepare time exceeded tid=" + tid);

			// 在每 tid 锁内原子将 ePreparing 翻转为 eCommitting；若已被并发 Resolve(tid) 翻转为 eAborted 则立即回滚
			var lock = tidLock(tid);
			lock.lock();
			try {
				var current = readCommitPoint(tidBytes);
				if (current == null || current.getState() != Commit.ePreparing)
					throw new RuntimeException("transaction aborted concurrently by Resolve before commit-point: tid=" + tid);
				if (prepareDeadline - System.nanoTime() <= 0)
					throw new RuntimeException("max prepare time exceeded tid=" + tid);
				saveCommitPoint(tidBytes, state, Commit.eCommitting);
			} finally {
				lock.unlock();
			}
			return new CommitDecision(tid, tidBytes, state, decideStartNanos);
		} catch (Throwable ex) {
			boolean undoClean = rollbackPrepare(tid, tidBytes, state, ex, foreground);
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
			// undo 未完全确认时绝不能暴露 PreCommitConflictException（避免上层误判已干净回滚）
			if (ex instanceof PreCommitConflictException)
				throw new RuntimeException("prepare rollback incomplete (queued for redo): " + ex.getMessage(), ex);
			if (ex instanceof RuntimeException re)
				throw re;
			throw new RuntimeException(ex);
		}
	}

	private ArrayList<PrepareEntry> awaitPrepareRound(long tid, ArrayList<PrepareEntry> entries,
													  long prepareDeadline) {
		var retrySpecs = new ArrayList<PrepareEntry>();
		LeaseFence.FenceRejectedException fenceRejected = null;
		EpochMismatchException epochMismatch = null;
		BucketMigratingException migrating = null;
		Throwable firstError = null;

		long waitDeadline = roundDeadline(prepareDeadline);
		for (var e : entries) {
			RaftRpc<BPrepareBatch.Data, EmptyBean.Data> r;
			try {
				r = e.future().getNonNull(remainingWait(waitDeadline), TimeUnit.NANOSECONDS);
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
		if (prepareDeadline - System.nanoTime() <= TimeUnit.MILLISECONDS.toNanos(200))
			throw new RuntimeException("prepare retry budget exhausted tid=" + tid);
		try {
			Thread.sleep(200);
		} catch (InterruptedException ie) {
			Thread.currentThread().interrupt();
			throw new RuntimeException("prepare retry interrupted", ie);
		}
		if (prepareDeadline - System.nanoTime() <= 0)
			throw new RuntimeException("prepare retry budget exhausted tid=" + tid);
		try {
			for (var spec : retrySpecs)
				nextRound.add(dispatchPrepare(spec.bucket(), spec.arg(), prepareDeadline));
		} catch (Throwable dispatchEx) {
			drainDispatchedBestEffort(tid, nextRound, prepareDeadline);
			throw dispatchEx;
		}
		return nextRound;
	}

	private void drainDispatchedBestEffort(long tid, ArrayList<PrepareEntry> dispatched, long prepareDeadline) {
		LeaseFence.FenceRejectedException fenceRejected = null;
		long waitDeadline = roundDeadline(prepareDeadline);
		for (var e : dispatched) {
			try {
				var r = e.future().getNonNull(remainingWait(waitDeadline), TimeUnit.NANOSECONDS);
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
		long deadline = foregroundDeadline(decision.decideStartNanos);
		var cfg = host.getDbh2Config();
		long deliverBudgetMs = Math.max(500L, cfg.getRpcTimeout() / 2L);
		long totalBudgetMs = Math.max(deliverBudgetMs, cfg.getCommitRpcTimeout() - rpcAwaitTimeoutMs());
		boolean needRedo = true;
		try {
			for (int attempt = 1; attempt <= 3; attempt++) {
				try {
					deliverCommitsOrdered(decision.tid, decision.tidBytes, decision.state, deadline);
					// 已确认交付，清理失败只触发后台重试，不改变业务提交结果。
					needRedo = !removeTransactionRecord(decision.tidBytes);
					return;
				} catch (Throwable ex) {
					last = ex;
					if (interrupted(ex))
						break; // 已决事务由 finally 转交后台，保留调用线程中断状态
					logger.warn("commitDeliver attempt {}/3 failed tid={}", attempt, decision.tid, ex);
					long nowNanos = System.nanoTime();
					long deliverElapsedMs = TimeUnit.NANOSECONDS.toMillis(nowNanos - deliverStartNanos);
					long totalElapsedMs = TimeUnit.NANOSECONDS.toMillis(nowNanos - decision.decideStartNanos);
					long delayMs = attempt == 1 ? 50L : 150L;
					if (attempt < 3 && deliverElapsedMs < deliverBudgetMs && totalElapsedMs < totalBudgetMs
							&& deadline - nowNanos > TimeUnit.MILLISECONDS.toNanos(delayMs)) {
						try {
							Thread.sleep(delayMs);
						} catch (InterruptedException ie) {
							Thread.currentThread().interrupt();
							break;
						}
					} else {
						break;
					}
				}
			}
		} finally {
			inFlightTids.remove(decision.tid);
			if (needRedo)
				scheduleFastRedo(REDO_BACKOFF_MIN_MS);
		}
		throw new RuntimeException("commitDeliver failed for tid=" + decision.tid + " (queued for fast redo)", last);
	}

	private record BucketCommitFuture(String bucket,
									  TaskCompletionSource<RaftRpc<BBatchTid.Data, EmptyBean.Data>> future) {
	}

	private static @Nullable Throwable mergeError(@Nullable Throwable first, @Nullable Throwable next) {
		if (first == null)
			return next;
		if (next != null && next != first)
			first.addSuppressed(next);
		return first;
	}

	// 关闭时只中断后台重做。前台仍按原有截止时间收集确认和处理回滚。
	private void checkRedoActive(long deadline) {
		if (deadline == NO_DEADLINE && (closed || Thread.currentThread().isInterrupted()))
			throw new CancellationException("CommitRocks redo stopped");
	}

	private Dbh2Agent openDeliveryBucket(String bucket, long deadline) {
		checkRedoActive(deadline);
		var agent = host.openBucket(bucket);
		checkRedoActive(deadline); // 建连期间可能已关闭。
		return agent;
	}

	private void checkRedoFailure(long deadline, Throwable failure) {
		if (interrupted(failure)) {
			var cancelled = new CancellationException("CommitRocks delivery interrupted");
			cancelled.initCause(failure);
			throw cancelled;
		}
		if (deadline == NO_DEADLINE && closed)
			throw new CancellationException("CommitRocks redo stopped");
	}

	// 前台一次交付全部阶段。后台每轮只交付已获得额度的阶段，返回 false 表示仍有后续阶段。
	private boolean deliverCommitsOrdered(long tid, byte[] tidBytes, BTransactionState.Data state, long deadline)
			throws RocksDBException {
		if (deadline != NO_DEADLINE && deadline - System.nanoTime() <= 0)
			throw new RuntimeException("commit delivery deadline exceeded tid=" + tid);
		var fenceBuckets = state.getFenceBuckets();
		if (fenceBuckets.isEmpty()) {
			var futures = new ArrayList<BucketCommitFuture>();
			Throwable firstError = null;
			for (var e : state.getBuckets()) {
				try {
					futures.add(new BucketCommitFuture(e, openDeliveryBucket(e, deadline).commitBatch(tid)));
				} catch (Throwable ex) {
					checkRedoFailure(deadline, ex);
					firstError = mergeError(firstError, ex);
				}
			}
			var confirmed = new ArrayList<String>(futures.size());
			firstError = mergeError(firstError, awaitCommitFuturesPartial(futures, confirmed, "commit", deadline));
			if (firstError != null) {
				if (!confirmed.isEmpty()) {
					try {
						pruneConfirmedBucketsLocked(tid, tidBytes, state, confirmed, false, Commit.eCommitting);
					} catch (Throwable pruneEx) {
						firstError.addSuppressed(pruneEx);
					}
				}
				rethrowCommitError(firstError);
			}
			return true;
		}
		var fenceSet = new HashSet<>(fenceBuckets);
		var bizFutures = new ArrayList<BucketCommitFuture>();
		Throwable bizError = null;
		for (var e : state.getBuckets()) {
			if (!fenceSet.contains(e)) {
				try {
					bizFutures.add(new BucketCommitFuture(e, openDeliveryBucket(e, deadline).commitBatch(tid)));
				} catch (Throwable ex) {
					checkRedoFailure(deadline, ex);
					bizError = mergeError(bizError, ex);
				}
			}
		}
		if (!bizFutures.isEmpty() || bizError != null) {
			var confirmed = new ArrayList<String>(bizFutures.size());
			bizError = mergeError(bizError, awaitCommitFuturesPartial(bizFutures, confirmed, "commit", deadline));
			// 无论业务桶全部还是部分确认落盘（含某桶同步派发异常），均立即从持久化提交点逐桶裁剪已确认业务桶，
			// 防止后续故障桶重试或已确认桶 Move 回收后 redo/resolve 永远卡死在已销毁业务桶上
			if (!confirmed.isEmpty()) {
				try {
					pruneConfirmedBucketsLocked(tid, tidBytes, state, confirmed, false, Commit.eCommitting);
				} catch (Throwable pruneEx) {
					bizError = mergeError(bizError, pruneEx);
				}
			}
			if (bizError != null)
				rethrowCommitError(bizError);
			if (deadline == NO_DEADLINE)
				return false;
		}
		// 按序提交栅栏桶，确保末尾 eFenceCheckFloor 桶最后释放 floor 共享锁；多跳栅栏每确认一跳即裁剪落盘
		var remainingFence = new ArrayList<>(state.getFenceBuckets());
		for (int i = 0; i < remainingFence.size(); ++i) {
			if (deadline != NO_DEADLINE && deadline - System.nanoTime() <= 0)
				throw new RuntimeException("commit delivery deadline exceeded tid=" + tid);
			var bucket = remainingFence.get(i);
			var single = List.of(new BucketCommitFuture(bucket, openDeliveryBucket(bucket, deadline).commitBatch(tid)));
			var confirmed = new ArrayList<String>(1);
			var firstError = awaitCommitFuturesPartial(single, confirmed, "commit", deadline);
			if (firstError != null)
				rethrowCommitError(firstError);
			if (i + 1 < remainingFence.size()) {
				pruneConfirmedBucketsLocked(tid, tidBytes, state, List.of(bucket), true, Commit.eCommitting);
				if (deadline == NO_DEADLINE)
					return false;
			}
		}
		return true;
	}

	private void pruneConfirmedBucketsLocked(long tid, byte[] tidBytes, BTransactionState.Data state,
											 List<String> confirmed, boolean alsoRemoveFence,
											 int expectedState) throws RocksDBException {
		var lock = tidLock(tid);
		lock.lock();
		try {
			var cur = readCommitPoint(tidBytes);
			if (cur == null || cur.getState() != expectedState)
				return;
			var confirmedSet = new HashSet<>(confirmed);
			var next = cur.copy();
			boolean changed = removeParticipants(next, confirmedSet);
			if (alsoRemoveFence)
				changed |= next.getFenceBuckets().removeIf(confirmedSet::contains);
			if (!changed)
				return;
			// 先持久化拷贝副本，落盘成功后再同步修改内存 state，避免落盘异常导致内存提前裁剪而磁盘滞留旧桶
			saveCommitPoint(tidBytes, next, expectedState);
			removeParticipants(state, confirmedSet);
			if (alsoRemoveFence)
				state.getFenceBuckets().removeIf(confirmedSet::contains);
		} finally {
			lock.unlock();
		}
	}

	private static boolean removeParticipants(BTransactionState.Data state, Set<String> confirmed) {
		var buckets = state.getBuckets();
		var identities = state.getBucketIdentities();
		int size = buckets.size();
		if (size != identities.size())
			throw new IllegalStateException("Dbh2 participant identity count mismatch");
		// 同步压缩两个平行列表，保留原顺序，避免逐项删除反复搬移尾部。
		int keep = 0;
		for (int i = 0; i < size; ++i) {
			if (confirmed.contains(buckets.get(i)))
				continue;
			if (keep != i) {
				buckets.set(keep, buckets.get(i));
				identities.set(keep, identities.get(i));
			}
			keep++;
		}
		if (keep == size)
			return false;
		buckets.subList(keep, size).clear();
		identities.subList(keep, size).clear();
		return true;
	}

	private @Nullable Throwable awaitCommitFuturesPartial(List<BucketCommitFuture> futures,
														  List<String> confirmedOut, String op, long deadline) {
		Throwable firstError = null;
		long waitDeadline = roundDeadline(deadline);
		for (var entry : futures) {
			checkRedoActive(deadline);
			try {
				var r = entry.future().getNonNull(remainingWait(waitDeadline), TimeUnit.NANOSECONDS);
				if (r.getResultCode() == 0 || r.getResultCode() == Procedure.RaftApplied)
					confirmedOut.add(entry.bucket());
				else
					firstError = mergeError(firstError, new RuntimeException(op + " error=" + IModule.getErrorCode(r.getResultCode())));
			} catch (Throwable ex) {
				checkRedoFailure(deadline, ex);
				firstError = mergeError(firstError, ex);
			}
		}
		return firstError;
	}

	private static void rethrowCommitError(Throwable ex) throws RocksDBException {
		if (ex instanceof RocksDBException rde)
			throw rde;
		if (ex instanceof RuntimeException rte)
			throw rte;
		if (ex instanceof Error err)
			throw err;
		throw new RuntimeException(ex);
	}

	private void undoAll(long tid, byte[] tidBytes, BTransactionState.Data state, long deadline) throws RocksDBException {
		var futures = new ArrayList<BucketCommitFuture>();
		Throwable firstError = null;
		for (var e : state.getBuckets()) {
			try {
				futures.add(new BucketCommitFuture(e, openDeliveryBucket(e, deadline).undoBatch(tid)));
			} catch (Throwable ex) {
				checkRedoFailure(deadline, ex);
				firstError = mergeError(firstError, ex);
			}
		}
		var confirmed = new ArrayList<String>(futures.size());
		firstError = mergeError(firstError, awaitCommitFuturesPartial(futures, confirmed, "undo", deadline));
		if (firstError != null) {
			if (!confirmed.isEmpty()) {
				try {
					pruneConfirmedBucketsLocked(tid, tidBytes, state, confirmed, true, Commit.eAborted);
				} catch (Throwable pruneEx) {
					firstError.addSuppressed(pruneEx);
				}
			}
			rethrowCommitError(firstError);
		}
	}

	private boolean rollbackPrepare(long tid, byte[] tidBytes, BTransactionState.Data state, Throwable failure,
									long foreground) {
		boolean retryCleanup = false;
		try {
			var lock = tidLock(tid);
			lock.lock();
			try {
				var cur = readCommitPoint(tidBytes);
				if (cur == null)
					return true; // 尚未落盘 ePreparing（或已清理），无需持久化回滚
				if (cur.getState() == Commit.eCommitting)
					return false; // 已落盘 eCommitting 严禁回滚
				if (cur.getState() == Commit.ePreparing)
					saveCommitPoint(tidBytes, state, Commit.eAborted);
			} finally {
				lock.unlock();
			}
			// 无论 Prepare 是否超时都向全部参与桶发 Undo，共享独立的一轮等待预算。
			undoAll(tid, tidBytes, state, roundDeadline(foreground));
			// Undo 已全部确认，清理失败不影响原有冲突和重试语义。
			retryCleanup = !removeTransactionRecord(tidBytes);
			return true;
		} catch (Throwable undoError) {
			failure.addSuppressed(undoError);
			return false;
		} finally {
			inFlightTids.remove(tid);
			if (retryCleanup)
				scheduleFastRedo(REDO_BACKOFF_MIN_MS);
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
			if (bState.getBucketIdentities().isEmpty())
				bState.setMaster(pb.getMaster());
			bState.getBucketIdentities().add(new BCommitBucket.Data(
					pb.getDatabase(), pb.getTable(), pb.getExpectedBucketId()));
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

	private boolean removeTransactionRecord(byte[] tidBytes) {
		try {
			dbCloseLock.readLock().lock();
			try {
				if (closed)
					return false;
				try (var batch = database.borrowBatch()) {
					commitIndex.delete(batch, tidBytes);
					commitPoint.delete(batch, tidBytes);
					batch.commit(writeOptions);
				}
				return true;
			} finally {
				dbCloseLock.readLock().unlock();
			}
		} catch (RocksDBException | RuntimeException e) {
			logger.error("removeTransactionRecord failed. tid={}", ByteBuffer.ToLongBE(tidBytes, 0), e);
			return false;
		}
	}
}
