package Zeze.Util;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collection;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicLong;

import Zeze.Application;
import Zeze.Config;
import Zeze.IModule;
import Zeze.Net.AsyncSocket;
import Zeze.Net.Protocol;
import Zeze.Net.ProtocolErrorHandle;
import Zeze.Net.Service;
import Zeze.Raft.RaftRetryException;
import Zeze.Transaction.DispatchMode;
import Zeze.Transaction.Procedure;
import Zeze.Transaction.Transaction;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.jetbrains.annotations.Contract;
import org.jspecify.annotations.Nullable;
import java.util.concurrent.ForkJoinPool;

/** 任务调度静态门面：默认线程池/调度池生命周期管理与任务执行核心（旧静态重载委托 {@link TaskSpec}）。 */
@SuppressWarnings("resource")
public final class Task {
	static final Logger logger = LogManager.getLogger(Task.class);
	// 通常不建议开,事务并发量太大时并发冲突可能很高导致频繁redo
	private static final boolean USE_VIRTUAL_THREAD = PropertiesHelper.getBool("useVirtualThread", true);
	private static final boolean USE_UNLIMITED_VIRTUAL_THREAD = USE_VIRTUAL_THREAD
		&& PropertiesHelper.getBool("useUnlimitedVirtualThread", true);

	private static final FastLock taskLock = new FastLock();
	private static final TaskOneByOneByKey oneByOne = new TaskOneByOneByKey();
	private static final TaskOneByOneByKey systemOneByOne = new TaskOneByOneByKey();
	// 专供 Critical 系统任务（如 Rpc 超时、看门狗），避免与 Normal 系统队列混桶产生队头阻塞。
	private static final TaskOneByOneByKey criticalSystemOneByOne = new TaskOneByOneByKey();

	static TaskOneByOneByKey getSystemOneByOne() {
		return systemOneByOne;
	}

	static TaskOneByOneByKey getCriticalSystemOneByOne() {
		return criticalSystemOneByOne;
	}

	@FunctionalInterface
	public interface ILogAction {
		void run(@Nullable Throwable ex, long result, @Nullable Protocol<?> p, String actionName);
	}

	@SuppressWarnings("CanBeFinal")
	public static volatile long defaultTimeout = 120_000; // 2 minutes

	// volatile: shutdown 会将字段置 null，需保证对其他线程可见
	private static volatile @Nullable ExecutorService threadPoolDefault;
	private static volatile @Nullable ScheduledExecutorService threadPoolScheduled;
	private static volatile @Nullable ExecutorService threadPoolCritical; // 用来执行内部的一些重要任务，和系统默认 ThreadPool 分开，防止饥饿。
	private static volatile @Nullable TimeoutManager timeoutManager;
	// 数据库 IO 并行池：将阻塞型 flush/reduce 操作与 ForkJoinPool.commonPool 隔离
	private static volatile @Nullable ForkJoinPool threadPoolDbIo;
	// 数据库异步卸载专用阻塞 I/O 池（FIFO，避免 CPU 核数大小的 ForkJoinPool 被 Thread.sleep/JDBC 重试饿死）
	private static volatile @Nullable ExecutorService threadPoolDbIoAsync;
	// volatile: 运行期可被替换（如应用层定制日志），需对读线程立即可见
	public static volatile @Nullable ILogAction logAction = Task::DefaultLogAction;

	private static volatile int systemOneByOneConcurrency;
	private static final AtomicLong systemExecuteCount = new AtomicLong();
	// Critical 系统队列独立轮询计数，避免与 Normal 步进互相干扰导致桶分布失衡。
	private static final AtomicLong criticalSystemExecuteCount = new AtomicLong();

	static {
		ShutdownHook.init();
		setSystemOneByOneConcurrency(Runtime.getRuntime().availableProcessors());
	}

	public static boolean isVirtualThreadEnabled() {
		return ThreadFactoryWithName.isVirtualThreadEnabled();
	}

	public static TaskOneByOneByKey getOneByOne() {
		return oneByOne;
	}

	/**
	 * 设置系统队列数量。
	 * 默认是Runtime.getRuntime().availableProcessors()（见类static初始化）。
	 *
	 * @param n concurrency
	 */
	public static void setSystemOneByOneConcurrency(int n) {
		if (n < 1)
			n = 1;
		systemOneByOneConcurrency = n;
	}

	public static int getSystemOneByOneConcurrency() {
		return systemOneByOneConcurrency;
	}

	public static long nextSystemOneByOneKey() {
		return Math.floorMod(systemExecuteCount.incrementAndGet(), systemOneByOneConcurrency);
	}

	static long nextCriticalSystemOneByOneKey() {
		return Math.floorMod(criticalSystemExecuteCount.incrementAndGet(), systemOneByOneConcurrency);
	}

	/** 返回普通系统队列（{@code systemOneByOne}，不含 Critical 系统队列）累计提交次数。 */
	public static long getSystemExecuteCount() {
		return systemExecuteCount.get();
	}

	/** 返回关键系统队列（{@code criticalSystemOneByOne}）累计提交次数。 */
	public static long getCriticalSystemExecuteCount() {
		return criticalSystemExecuteCount.get();
	}

	/**
	 * 执行一个系统任务。
	 * 放入系统队列，挨个执行。系统队列有systemOneByOneConcurrency个。
	 *
	 * @param action0 action
	 */
	public static void executeSystemOneByOne(Action0 action0, String name) {
		TaskSpec.ofAction(action0).name(name).executeSystemOneByOne();
	}

	/**
	 * 执行一个系统任务。
	 * 放入系统队列，挨个执行。系统队列有systemOneByOneConcurrency个。
	 *
	 * @param proc proc
	 */
	public static void executeSystemOneByOne(Procedure proc) {
		TaskSpec.ofProcedure(proc).executeSystemOneByOne();
	}


	public static ExecutorService getThreadPool() {
		var pool = threadPoolDefault;
		if (pool == null)
			throw new IllegalStateException("Task default thread pool is not initialized or has been shut down");
		return pool;
	}

	public static @Nullable ExecutorService getThreadPoolOrNull() {
		return threadPoolDefault;
	}

	public static ScheduledExecutorService getScheduledThreadPool() {
		var pool = threadPoolScheduled;
		if (pool == null)
			throw new IllegalStateException("Task scheduled thread pool is not initialized or has been shut down");
		return pool;
	}

	public static ExecutorService getCriticalThreadPool() {
		var pool = threadPoolCritical;
		if (pool == null)
			throw new IllegalStateException("Task critical thread pool is not initialized or has been shut down");
		return pool;
	}

	public static ForkJoinPool getDbIoPool() {
		var pool = threadPoolDbIo;
		if (pool == null)
			throw new IllegalStateException("Task dbIo thread pool is not initialized or has been shut down");
		return pool;
	}

	// 在数据库 IO 并行池中同步执行阻塞型并行流终端操作（等待完成后返回），避免占用 ForkJoinPool.commonPool
	public static void runInDbIoPool(Action0 action) {
		var pool = threadPoolDbIo;
		if (pool == null)
			throw new IllegalStateException("Task thread pools not initialized or shut down: dbIo pool is null");
		try {
			pool.submit(() -> {
				action.run();
				return null;
			}).get();
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			throw Task.forceThrow(e);
		} catch (java.util.concurrent.ExecutionException e) {
			throw Task.forceThrow(e.getCause() != null ? e.getCause() : e);
		}
	}

	// 异步非阻塞投递数据库 IO 任务到专用阻塞 I/O 池（不阻塞调用线程，供 NIO Selector/守护线程卸载 DB 操作使用）
	public static void executeInDbIoPool(Action0 action) {
		var pool = threadPoolDbIoAsync;
		if (pool == null)
			throw new IllegalStateException("Task thread pools not initialized or shut down: dbIoAsync pool is null");
		pool.execute(() -> {
			try {
				action.run();
			} catch (Throwable e) {
				logger.error("executeInDbIoPool uncaught exception", e);
			}
		});
	}

	private static ExecutorService newDbIoAsyncPool() {
		int maxThreads = Math.max(16, Runtime.getRuntime().availableProcessors() * 4);
		var pool = new java.util.concurrent.ThreadPoolExecutor(
				maxThreads,
				maxThreads,
				60L, TimeUnit.SECONDS,
				new java.util.concurrent.LinkedBlockingQueue<>(),
				new ThreadFactoryWithName("ZezeDbIoAsync", Thread.NORM_PRIORITY, false));
		pool.allowCoreThreadTimeOut(true);
		return pool;
	}

	/**
	 * 停止Task里面包含的默认的三个线程池,default,scheduled,critical。
	 * 幂等：池未初始化或已停止（字段为null）时跳过，不抛异常。
	 *
	 * @param maxAwait 等待任务结束的毫秒数。
	 * @throws InterruptedException await被中断异常
	 * @throws TimeoutException     await超时异常
	 */
	public static void shutdownNow(long maxAwait) throws InterruptedException, TimeoutException {
		shutdownPools(true, maxAwait);
	}

	/**
	 * 停止Task里面包含的默认的三个线程池,default,scheduled,critical。
	 * 幂等：池未初始化或已停止（字段为null）时跳过，不抛异常。
	 *
	 * @param maxAwait 等待任务结束的毫秒数。
	 * @throws InterruptedException await被中断异常
	 * @throws TimeoutException     await超时异常
	 */
	public static void shutdown(long maxAwait) throws InterruptedException, TimeoutException {
		shutdownPools(false, maxAwait);
	}

	private static void cancelDiscarded(List<Runnable> tasks) {
		for (var task : tasks) {
			if (!(task instanceof Future<?> future))
				continue;
			try {
				future.cancel(false);
			} catch (RuntimeException e) {
				logger.error("cancel discarded task failed", e);
			}
		}
	}

	// 与 tryInitThreadPool 同锁互斥；先置 null 再等待，使期间新提交明确失败
	private static void shutdownPools(boolean now, long maxAwait) throws InterruptedException, TimeoutException {
		ScheduledExecutorService scheduledTmp;
		ExecutorService defaultTmp;
		ExecutorService criticalTmp;
		TimeoutManager timeoutManagerTmp;
		java.util.concurrent.ForkJoinPool dbIoTmp;
		ExecutorService dbIoAsyncTmp;
		var discarded = new ArrayList<List<Runnable>>(5);
		taskLock.lock();
		try {
			scheduledTmp = threadPoolScheduled;
			defaultTmp = threadPoolDefault;
			criticalTmp = threadPoolCritical;
			timeoutManagerTmp = timeoutManager;

			if (timeoutManagerTmp != null) {
				timeoutManager = null;
				timeoutManagerTmp.stop();
			}

			if (scheduledTmp != null) {
				threadPoolScheduled = null;
				if (now)
					discarded.add(scheduledTmp.shutdownNow());
				else
					scheduledTmp.shutdown();
			}
			if (defaultTmp != null) {
				threadPoolDefault = null;
				if (now)
					discarded.add(defaultTmp.shutdownNow());
				else
					defaultTmp.shutdown();
			}
			if (criticalTmp != null) {
				threadPoolCritical = null;
				if (now)
					discarded.add(criticalTmp.shutdownNow());
				else
					criticalTmp.shutdown();
			}
			dbIoTmp = threadPoolDbIo;
			if (dbIoTmp != null) {
				threadPoolDbIo = null;
				if (now)
					discarded.add(dbIoTmp.shutdownNow());
				else
					dbIoTmp.shutdown();
			}
			dbIoAsyncTmp = threadPoolDbIoAsync;
			if (dbIoAsyncTmp != null) {
				threadPoolDbIoAsync = null;
				if (now)
					discarded.add(dbIoAsyncTmp.shutdownNow());
				else
					dbIoAsyncTmp.shutdown();
			}
		} finally {
			taskLock.unlock();
		}

		if (now) {
			// shutdownNow 只排出未启动任务。取消可能执行用户回调，须在 taskLock 外完成。
			discarded.forEach(Task::cancelDiscarded);
			// 锁外补偿被 shutdownNow 丢弃的 one-by-one 派发，允许回调重新初始化或提交
			if (scheduledTmp != null) {
				TaskOneByOneQueue.cancelPendingDispatches(scheduledTmp);
				TaskOneByOneByKey2.cancelPendingDispatches(scheduledTmp);
			}
			if (defaultTmp != null) {
				TaskOneByOneQueue.cancelPendingDispatches(defaultTmp);
				TaskOneByOneByKey2.cancelPendingDispatches(defaultTmp);
			}
			if (criticalTmp != null) {
				TaskOneByOneQueue.cancelPendingDispatches(criticalTmp);
				TaskOneByOneByKey2.cancelPendingDispatches(criticalTmp);
			}
		}

		var timeout = "";
		if (scheduledTmp != null && !scheduledTmp.awaitTermination(maxAwait, TimeUnit.MILLISECONDS))
			timeout += "await threadPoolScheduled timeout,";
		if (defaultTmp != null && !defaultTmp.awaitTermination(maxAwait, TimeUnit.MILLISECONDS))
			timeout += "await threadPoolDefault timeout,";
		if (criticalTmp != null && !criticalTmp.awaitTermination(maxAwait, TimeUnit.MILLISECONDS))
			timeout += "await threadPoolCritical timeout,";
		if (dbIoTmp != null && !dbIoTmp.awaitTermination(maxAwait, TimeUnit.MILLISECONDS))
			timeout += "await threadPoolDbIo timeout,";
		if (dbIoAsyncTmp != null && !dbIoAsyncTmp.awaitTermination(maxAwait, TimeUnit.MILLISECONDS))
			timeout += "await threadPoolDbIoAsync timeout,";
		if (!timeout.isEmpty())
			throw new TimeoutException(timeout);
	}

	// 池未初始化或已停机时明确抛异常，不自动重建；供提交与 one-by-one 入队校验共用
	static ExecutorService poolOrThrow(boolean critical) {
		var pool = critical ? threadPoolCritical : threadPoolDefault;
		if (pool == null)
			throw new IllegalStateException("Task thread pools not initialized or shut down: "
				+ (critical ? "critical" : "default") + " pool is null");
		return pool;
	}

	private static ScheduledExecutorService scheduledPoolOrThrow() {
		var pool = threadPoolScheduled;
		if (pool == null)
			throw new IllegalStateException("Task thread pools not initialized or shut down: scheduled pool is null");
		return pool;
	}

	// 固定数量的线程池, 普通优先级, 自动优先使用支持虚拟线程(不限制数量), 用于处理普通任务
	public static ExecutorService newFixedThreadPool(int threadCount, String threadNamePrefix) {
		if (USE_UNLIMITED_VIRTUAL_THREAD && isVirtualThreadEnabled()) {
			logger.info("newFixedThreadPool({},{}) use unlimited virtual thread pool", threadCount, threadNamePrefix);
			return Executors.newThreadPerTaskExecutor(new ThreadFactoryWithName(threadNamePrefix));
		}
		return Executors.newFixedThreadPool(threadCount,
			new ThreadFactoryWithName(threadNamePrefix, Thread.NORM_PRIORITY, USE_VIRTUAL_THREAD));
	}

	// 数据库IO并行池：并行度对齐核数，daemon worker（FJ默认）。
	private static java.util.concurrent.ForkJoinPool newDbIoPool() {
		return new java.util.concurrent.ForkJoinPool(Runtime.getRuntime().availableProcessors());
	}

	// 关键线程池, 不使用虚拟线程时设为普通优先级+2, 线程数按需增长, 用于处理关键任务, 比普通任务的处理更及时
	public static ExecutorService newCriticalThreadPool(String threadNamePrefix) {
		if (USE_UNLIMITED_VIRTUAL_THREAD && isVirtualThreadEnabled()) {
			logger.info("newCriticalThreadPool({}) use unlimited virtual thread pool", threadNamePrefix);
			return Executors.newThreadPerTaskExecutor(new ThreadFactoryWithName(threadNamePrefix));
		}
		return Executors.newCachedThreadPool(new ThreadFactoryWithName(threadNamePrefix, Thread.NORM_PRIORITY + 2));
	}

	public static void initThreadPool(ExecutorService pool,
									  ScheduledExecutorService scheduled) {
		taskLock.lock();
		try {
			//noinspection ConstantValue
			if (pool == null || scheduled == null)
				throw new IllegalArgumentException();

			if (threadPoolDefault != null || threadPoolScheduled != null)
				throw new IllegalStateException("ThreadPool Has Initialized.");
			if (scheduled instanceof ScheduledThreadPoolExecutor scheduledPool)
				scheduledPool.setRemoveOnCancelPolicy(true);
			GlobalTimer.start(scheduled);
			threadPoolDefault = pool;
			threadPoolScheduled = scheduled;
			threadPoolCritical = newCriticalThreadPool("ZezeCriticalPool");
			threadPoolDbIo = newDbIoPool();
			threadPoolDbIoAsync = newDbIoAsyncPool();
			var tm = new TimeoutManager();
			tm.start();
			timeoutManager = tm;
		} finally {
			taskLock.unlock();
		}
	}

	public static TimeoutManager getTimeoutManager() {
		var t = timeoutManager;
		if (t == null)
			throw new IllegalStateException("Task timeout manager is not initialized or has been shut down");
		return t;
	}

	static @Nullable TimeoutManager getTimeoutManagerOrNull() {
		return timeoutManager;
	}

	public static boolean tryInitThreadPool() {
		return tryInitThreadPool(null, null, null);
	}

	// 注意：第一个参数传字面量 null 时需强转 (Config)null，以区别于 Application 三参重载。
	public static boolean tryInitThreadPool(@Nullable Config config, @Nullable ExecutorService pool,
											@Nullable ScheduledExecutorService scheduled) {
		taskLock.lock();
		try {
			if (threadPoolDefault != null || threadPoolScheduled != null || timeoutManager != null)
				return false;

			if (pool == null) {
				int workerThreads;
				if (config != null && config.getWorkerThreads() > 0)
					workerThreads = config.getWorkerThreads();
				else
					workerThreads = Runtime.getRuntime().availableProcessors() * 30;
				pool = newFixedThreadPool(workerThreads, "ZezeTaskPool");
			}

			if (scheduled == null) {
				int workerThreads;
				if (config != null && config.getScheduledThreads() > 0)
					workerThreads = config.getScheduledThreads();
				else
					workerThreads = Runtime.getRuntime().availableProcessors();
				scheduled = Executors.newScheduledThreadPool(workerThreads,
					new ThreadFactoryWithName("ZezeScheduledPool", Thread.NORM_PRIORITY, USE_VIRTUAL_THREAD));
			}
			// 取消会释放任务载荷；同时移除队列节点，避免节点本身滞留到超时。
			if (scheduled instanceof ScheduledThreadPoolExecutor scheduledPool)
				scheduledPool.setRemoveOnCancelPolicy(true);
			GlobalTimer.start(scheduled);
			threadPoolDefault = pool;
			threadPoolScheduled = scheduled;
			threadPoolCritical = newCriticalThreadPool("ZezeCriticalPool");
			threadPoolDbIo = newDbIoPool();
			threadPoolDbIoAsync = newDbIoAsyncPool();
			var tm = new TimeoutManager();
			tm.start();
			timeoutManager = tm;
			return true;
		} finally {
			taskLock.unlock();
		}
	}

	/** @deprecated 请使用 {@code TaskSpec.ofAction(action).name(name).call()}。 */
	@Deprecated
	public static void call(Action0 action, @Nullable String name) {
		TaskSpec.ofAction(action).name(name).call();
	}

	// 按名称缓存观察者（句柄内部自带代际重绑）；持续产生不同动态名称时需引入淘汰
	private static final ConcurrentHashMap<String, ZezeCounter.LongObserver> runTimeObservers = new ConcurrentHashMap<>();

	private static ZezeCounter.LongObserver getTaskRunTimeObserver(String name) {
		var observer = runTimeObservers.get(name);
		if (observer != null)
			return observer;

		// 创建观察者可能等待统计锁，避免持有映射的监视器时阻塞虚拟线程。
		var created = ZezeCounter.instance.getRunTimeObserver(name);
		observer = runTimeObservers.putIfAbsent(name, created);
		return observer != null ? observer : created;
	}

	private static void addTaskRunTime(TaskBody<?> body, @Nullable String name, long timeBegin) {
		if (timeBegin != 0) { // 统计禁用时不解析名称
			var statsName = body.statsName(name);
			if (statsName != null) // Func/Procedure 已在内部统计
				getTaskRunTimeObserver(statsName).observe(System.nanoTime() - timeBegin);
		}
	}

	// TaskBody 统一调用核心：统计耗时并委托载荷自身策略
	static <R extends @Nullable Object> R callCore(TaskBody<R> body, @Nullable String name) {
		var timeBegin = ZezeCounter.ENABLE ? System.nanoTime() : 0;
		try {
			return body.call(name);
		} finally {
			addTaskRunTime(body, name, timeBegin);
		}
	}

	/** @deprecated 请使用 {@code TaskSpec.ofFunc(func).name(name).call()}。 */
	@Deprecated
	public static long call(FuncLong func, @Nullable String name) {
		return TaskSpec.ofFunc(func).name(name).call();
	}

	/**
	 * 事务感知执行：当前在运行中的事务内时延迟到事务提交后执行
	 * （rollback 不执行、redo 由新一轮重新注册），否则立即执行。
	 * 注意被延迟的 action 在事务的 commit 回调中同步执行，此时事务已 Completed，
	 * 不能再访问表或开新事务（需要事务的工作应在 action 内转入线程池执行）。
	 * 供 TaskSpec 与 Arch/Game 等框架层复用。
	 */
	public static void runTxnAware(Runnable action) {
		Transaction t;
		if ((t = Transaction.getCurrent()) != null && t.isRunning())
			t.runWhileCommit(action);
		else
			action.run();
	}

	/** @deprecated 请使用 {@code TaskSpec.ofAction(action).name(name).run()}。 */
	@Deprecated
	public static void run(Action0 action, @Nullable String name) {
		TaskSpec.ofAction(action).name(name).run();
	}

	/** @deprecated 请使用 {@code TaskSpec.ofAction(action).name(name).dispatchMode(mode).run()}；mode=Direct 时用 .runNow()（保留旧行为立即执行，跳过事务延迟）。 */
	@Deprecated
	public static void run(Action0 action, @Nullable String name, @Nullable DispatchMode mode) {
		if (mode == DispatchMode.Direct) {
			TaskSpec.ofAction(action).name(name).dispatchMode(mode).runNow();
			return;
		}
		TaskSpec.ofAction(action).name(name).dispatchMode(mode).run();
	}

	/** @deprecated 请使用 {@code TaskSpec.ofAction(action).name(name).dispatchMode(mode).timeout(timeout).run()}；mode=Direct 时用 .runNow()（保留旧行为立即执行，跳过事务延迟）。 */
	@Deprecated
	public static void run(Action0 action, @Nullable String name, @Nullable DispatchMode mode, long timeout) {
		if (mode == DispatchMode.Direct) {
			TaskSpec.ofAction(action).name(name).dispatchMode(mode).timeout(timeout).runNow();
			return;
		}
		TaskSpec.ofAction(action).name(name).dispatchMode(mode).timeout(timeout).run();
	}

	// 注意: 以Unsafe结尾的方法在事务中也会立即异步执行,即使之后该事务redo或rollback也无法撤销,很可能不是想要的结果,所以小心使用

	/** @deprecated 请使用 {@code TaskSpec.ofAction(action).name(name).submitNow()}。 */
	@Deprecated
	public static Future<?> runUnsafe(Action0 action, @Nullable String name) {
		return TaskSpec.ofAction(action).name(name).submitNow();
	}

	/** @deprecated 请使用 {@code TaskSpec.ofAction(action).name(name).dispatchMode(mode).submitNow()}。 */
	@Deprecated
	public static Future<?> runUnsafe(Action0 action, @Nullable String name,
											   @Nullable DispatchMode mode) {
		return TaskSpec.ofAction(action).name(name).dispatchMode(mode).submitNow();
	}

	/** @deprecated 请使用 {@code TaskSpec.ofAction(action).name(name).dispatchMode(mode).timeout(timeout).submitNow()}。 */
	@Deprecated
	public static Future<?> runUnsafe(Action0 action, @Nullable String name,
											   @Nullable DispatchMode mode, long timeout) {
		return TaskSpec.ofAction(action).name(name).dispatchMode(mode).timeout(timeout).submitNow();
	}

	static <R extends @Nullable Object> Future<R> submitCore(TaskBody<R> body, @Nullable String name,
											 @Nullable DispatchMode mode, long timeout) {
		if (mode == DispatchMode.Direct) {
			var timeBegin = ZezeCounter.ENABLE ? System.nanoTime() : 0;
			var future = new TaskCompletionSource<R>();
			try {
				future.setResult(body.callForFuture(name));
			} catch (Throwable e) { // logger.error
				logger.error("{} exception:", body.logName(name), e);
				future.setException(e);
			} finally {
				addTaskRunTime(body, name, timeBegin);
			}
			return future;
		}

		return poolOrThrow(mode == DispatchMode.Critical).submit(() -> {
			var timeBegin = ZezeCounter.ENABLE ? System.nanoTime() : 0;
			try (var ignored = TimeoutDiagnosable.create(timeout, mode == DispatchMode.Critical)) {
				return body.call(name);
			} catch (Throwable e) { // logger.error
				logger.error("{} exception:", body.logName(name), e);
				throw forceThrow(e);
			} finally {
				addTaskRunTime(body, name, timeBegin);
			}
		});
	}

	/** @deprecated 请使用 {@code TaskSpec.ofAction(action).name(name).runNow()}。 */
	@Deprecated
	public static void executeUnsafe(Action0 action, @Nullable String name) {
		TaskSpec.ofAction(action).name(name).runNow();
	}

	/** @deprecated 请使用 {@code TaskSpec.ofAction(action).name(name).dispatchMode(mode).runNow()}。 */
	@Deprecated
	public static void executeUnsafe(Action0 action, @Nullable String name,
									 @Nullable DispatchMode mode) {
		TaskSpec.ofAction(action).name(name).dispatchMode(mode).runNow();
	}

	/** @deprecated 请使用 {@code TaskSpec.ofAction(action).name(name).dispatchMode(mode).timeout(timeout).runNow()}。 */
	@Deprecated
	public static void executeUnsafe(Action0 action, @Nullable String name,
									 @Nullable DispatchMode mode, long timeout) {
		TaskSpec.ofAction(action).name(name).dispatchMode(mode).timeout(timeout).runNow();
	}

	// 无 Future 消费者的入池执行：异常只记日志（body.call 的策略已先处理一轮，这里兜住 OfFunc0 的传播）
	static void executeCore(TaskBody<?> body, @Nullable String name,
							@Nullable DispatchMode mode, long timeout) {
		if (mode == DispatchMode.Direct) {
			var timeBegin = ZezeCounter.ENABLE ? System.nanoTime() : 0;
			try {
				body.call(name);
			} catch (Throwable e) { // logger.error
				logger.error("{} exception:", body.logName(name), e);
			} finally {
				addTaskRunTime(body, name, timeBegin);
			}
			return;
		}

		poolOrThrow(mode == DispatchMode.Critical).execute(() -> {
			var timeBegin = ZezeCounter.ENABLE ? System.nanoTime() : 0;
			try (var ignored = TimeoutDiagnosable.create(timeout, mode == DispatchMode.Critical)) {
				body.call(name);
			} catch (Throwable e) { // logger.error
				logger.error("{} exception:", body.logName(name), e);
			} finally {
				addTaskRunTime(body, name, timeBegin);
			}
		});
	}

	/** @deprecated 请使用 {@code TaskSpec.ofAction(action).schedule(initialDelay)}。 */
	@Deprecated
	public static void schedule(long initialDelay, Action0 action) {
		TaskSpec.ofAction(action).schedule(initialDelay);
	}

	/** @deprecated 请使用 {@code TaskSpec.ofAction(action).timeout(timeout).schedule(initialDelay)}。 */
	@Deprecated
	public static void schedule(long initialDelay, Action0 action, long timeout) {
		TaskSpec.ofAction(action).timeout(timeout).schedule(initialDelay);
	}

	/** @deprecated 请使用 {@code TaskSpec.ofAction(action).scheduleNow(initialDelay)}。 */
	@Deprecated
	public static ScheduledFuture<?> scheduleUnsafe(long initialDelay, Action0 action) {
		return TaskSpec.ofAction(action).scheduleNow(initialDelay);
	}

	/** @deprecated 请使用 {@code TaskSpec.ofAction(action).timeout(timeout).scheduleNow(initialDelay)}。 */
	@Deprecated
	public static ScheduledFuture<?> scheduleUnsafe(long initialDelay, Action0 action, long timeout) {
		return TaskSpec.ofAction(action).timeout(timeout).scheduleNow(initialDelay);
	}

	static <R extends @Nullable Object> ScheduledFuture<R> scheduleCore(long initialDelay, TaskBody<R> body,
														@Nullable String name, long timeout) {
		return scheduledPoolOrThrow().schedule(() -> {
			var timeBegin = ZezeCounter.ENABLE ? System.nanoTime() : 0;
			try (var ignored = TimeoutDiagnosable.create(timeout)) {
				return body.call(name);
			} catch (Throwable e) { // logger.error
				logger.error("{} exception:", body.logName(name), e);
				throw forceThrow(e);
			} finally {
				addTaskRunTime(body, name, timeBegin);
			}
		}, initialDelay, TimeUnit.MILLISECONDS);
	}

	/** @deprecated 请使用 {@code TaskSpec.ofFunc0(func).scheduleNow(initialDelay)}。 */
	@Deprecated
	public static <R extends @Nullable Object> Future<R> scheduleUnsafe(long initialDelay, Func0<R> func) {
		return TaskSpec.ofFunc0(func).scheduleNow(initialDelay);
	}

	/** @deprecated 请使用 {@code TaskSpec.ofFunc0(func).timeout(timeout).scheduleNow(initialDelay)}。 */
	@Deprecated
	public static <R extends @Nullable Object> Future<R> scheduleUnsafe(long initialDelay, Func0<R> func, long timeout) {
		return TaskSpec.ofFunc0(func).timeout(timeout).scheduleNow(initialDelay);
	}

	// 周期调度：异常仅记日志不重抛（防 ScheduledExecutor 中止后续周期）；future 锁内复查取消标志
	static <R extends @Nullable Object> TimerFuture<R> schedulePeriodCore(long initialDelay, long period, TaskBody<R> body,
														  @Nullable String name, long timeout) {
		var future = new TimerFuture<R>(body.logName(name), timeout);
		future.setFuture(scheduledPoolOrThrow().scheduleWithFixedDelay(() -> {
			var timeBegin = ZezeCounter.ENABLE ? System.nanoTime() : 0;
			future.lock();
			try (var ignored = TimeoutDiagnosable.create(timeout)) {
				if (future.isCancelled())
					return;
				body.call(name);
			} catch (Throwable e) {
				logger.error("{} exception:", body.logName(name), e);
			} finally {
				future.unlock();
				addTaskRunTime(body, name, timeBegin);
			}
		}, initialDelay, period, TimeUnit.MILLISECONDS));
		return future;
	}

	/** @deprecated 请使用 {@code TaskSpec.ofAction(action).scheduleAt(hour, minute)}。 */
	@Deprecated
	public static void scheduleAt(int hour, int minute, Action0 action) {
		TaskSpec.ofAction(action).scheduleAt(hour, minute);
	}

	/** @deprecated 请使用 {@code TaskSpec.ofAction(action).scheduleAtPeriod(hour, minute, period)}。 */
	@Deprecated
	public static void scheduleAt(int hour, int minute, long period, Action0 action) {
		TaskSpec.ofAction(action).scheduleAtPeriod(hour, minute, period);
	}

	/** @deprecated 请使用 {@code TaskSpec.ofAction(action).timeout(timeout).scheduleAtPeriod(hour, minute, period)}。 */
	@Deprecated
	public static void scheduleAt(int hour, int minute, long period, Action0 action, long timeout) {
		TaskSpec.ofAction(action).timeout(timeout).scheduleAtPeriod(hour, minute, period);
	}

	/** @deprecated 请使用 {@code TaskSpec.ofAction(action).scheduleAtNow(hour, minute)}。 */
	@Deprecated
	public static ScheduledFuture<?> scheduleAtUnsafe(int hour, int minute, Action0 action) {
		return TaskSpec.ofAction(action).scheduleAtNow(hour, minute);
	}

	/** @deprecated 请使用 {@code TaskSpec.ofAction(action).scheduleAtPeriodNow(hour, minute, period)}。 */
	@Deprecated
	public static ScheduledFuture<?> scheduleAtUnsafe(int hour, int minute, long period,
															   Action0 action) {
		return TaskSpec.ofAction(action).scheduleAtPeriodNow(hour, minute, period);
	}

	/** @deprecated 请使用 {@code TaskSpec.ofAction(action).timeout(timeout).scheduleAtPeriodNow(hour, minute, period)}。 */
	@Deprecated
	public static ScheduledFuture<?> scheduleAtUnsafe(int hour, int minute, long period,
															   Action0 action, long timeout) {
		return TaskSpec.ofAction(action).timeout(timeout).scheduleAtPeriodNow(hour, minute, period);
	}

	public static long delayUntilNextDaily(int hour, int minute) {
		var firstTime = Calendar.getInstance();
		firstTime.set(Calendar.HOUR_OF_DAY, hour);
		firstTime.set(Calendar.MINUTE, minute);
		firstTime.set(Calendar.SECOND, 0);
		firstTime.set(Calendar.MILLISECOND, 0);
		if (firstTime.before(Calendar.getInstance()))
			firstTime.add(Calendar.DAY_OF_MONTH, 1); // 已过今日锚点，推到明天
		// 返回值钳位到 >=1ms，避免跨过锚点毫秒算出 0 或负数
		return Math.max(1, firstTime.getTime().getTime() - System.currentTimeMillis());
	}

	/** @deprecated 请使用 {@code TaskSpec.ofAction(action).schedulePeriod(initialDelay, period)}。 */
	@Deprecated
	public static void schedule(long initialDelay, long period, Action0 action) {
		TaskSpec.ofAction(action).schedulePeriod(initialDelay, period);
	}

	/** @deprecated 请使用 {@code TaskSpec.ofAction(action).timeout(timeout).schedulePeriod(initialDelay, period)}。 */
	@Deprecated
	public static void schedule(long initialDelay, long period, Action0 action, long timeout) {
		TaskSpec.ofAction(action).timeout(timeout).schedulePeriod(initialDelay, period);
	}

	/** @deprecated 请使用 {@code TaskSpec.ofAction(action).schedulePeriodNow(initialDelay, period)}。 */
	@Deprecated
	public static TimerFuture<?> scheduleUnsafe(long initialDelay, long period, Action0 action) {
		return TaskSpec.ofAction(action).schedulePeriodNow(initialDelay, period);
	}

	/** @deprecated 请使用 {@code TaskSpec.ofAction(action).timeout(timeout).schedulePeriodNow(initialDelay, period)}。 */
	@Deprecated
	public static TimerFuture<?> scheduleUnsafe(long initialDelay, long period, Action0 action,
														 long timeout) {
		return TaskSpec.ofAction(action).timeout(timeout).schedulePeriodNow(initialDelay, period);
	}

	public static void DefaultLogAction(@Nullable Throwable ex, long result, @Nullable Protocol<?> p,
										String actionName) {
		// exception -> Error
		// 0 != result -> level from p or Info
		// others -> Trace
		Level level;
		if (ex != null)
			level = Level.ERROR;
		else if (result != 0) {
			Service s;
			Application zeze;
			if (p != null && (s = p.getService()) != null && (zeze = s.getZeze()) != null)
				level = zeze.getConfig().getProcessReturnErrorLogLevel();
			else
				level = Level.INFO;
		} else {
			if (!logger.isTraceEnabled())
				return;
			level = Level.TRACE;
		}
		Object userState;
		String userStateStr = p != null && (userState = p.getUserState()) != null ? " UserState=" + userState : "";

		var moduleId = 0;
		var errCode = result;
		if (result > 0) {
			moduleId = IModule.getModuleId(result);
			errCode = IModule.getErrorCode(result);
		}

		if (null == ex) {
			logger.log(level, "Action={}{} Return={}:{} Arg={}",
				actionName, userStateStr, moduleId, errCode,
				p != null ? AsyncSocket.toStr(p.Argument) : "");
		} else {
			logger.log(level, "Action={}{} Return={}:{} Arg={}",
				actionName, userStateStr, moduleId, errCode,
				p != null ? AsyncSocket.toStr(p.Argument) : "", ex);
		}
	}

	public static void logAndStatistics(long result, @Nullable Protocol<?> p, boolean isRequestSaved) {
		logAndStatistics(null, result, p, isRequestSaved, null);
	}

	public static void logAndStatistics(@Nullable Throwable ex, long result, @Nullable Protocol<?> p,
										boolean isRequestSaved) {
		logAndStatistics(ex, result, p, isRequestSaved, null);
	}

	public static void logAndStatistics(@Nullable Throwable ex, long result, @Nullable Protocol<?> p,
										boolean isRequestSaved, @Nullable String aName) {
		var protocolName = p != null ? p.getClass().getName() : "?";
		var actionName = aName != null ? aName : isRequestSaved ? protocolName : protocolName + ":Response";
		var tmpVolatile = logAction;
		if (tmpVolatile != null) {
			try {
				tmpVolatile.run(ex, result, p, actionName);
			} catch (Exception e) {
				logger.error("logAndStatistics exception:", e);
			}
		}
	}

	/** @deprecated 请使用 {@code TaskSpec.ofFunc(func, p).call()}。 */
	@Deprecated
	public static long call(FuncLong func, @Nullable Protocol<?> p) {
		return TaskSpec.ofFunc(func, p).call();
	}

	/** @deprecated 请使用 {@code TaskSpec.ofFunc(func, p, actionWhenError).call()}。 */
	@Deprecated
	public static long call(FuncLong func, @Nullable Protocol<?> p,
							@Nullable ProtocolErrorHandle actionWhenError) {
		return TaskSpec.ofFunc(func, p, actionWhenError).call();
	}

	public static Throwable getRootCause(Throwable e) {
		for (int depth = 0; ; depth++) {
			var c = e.getCause();
			if (c == null)
				return e;
			if (depth >= 64) // 防止 cause 自引用成环导致死循环
				return e;
			e = c;
		}
	}

	/** @deprecated 请使用 {@code TaskSpec.ofFunc(func, p, actionWhenError).name(aName).call()}。 */
	@Deprecated
	public static long call(FuncLong func, @Nullable Protocol<?> p,
							@Nullable ProtocolErrorHandle actionWhenError, @Nullable String aName) {
		return TaskSpec.ofFunc(func, p, actionWhenError).name(aName).call();
	}

	private static long mapExceptionToErrorCode(Throwable ex) {
		boolean sawRaftRetry = false;
		var cur = ex;
		for (int depth = 0; cur != null && depth <= 64; depth++, cur = cur.getCause()) {
			if (cur instanceof TaskCanceledException)
				return Procedure.CancelException;
			if (cur instanceof RaftRetryException)
				sawRaftRetry = true;
		}
		return sawRaftRetry ? Procedure.RaftRetry : Procedure.Exception;
	}

	/** 协议版 Func 载荷的叶子核心（TaskBody.OfProtocolFunc 调用）：异常翻错误码、错误回发、协议日志与统计。 */
	static long callFuncCore(FuncLong func, @Nullable Protocol<?> p,
							 @Nullable ProtocolErrorHandle actionWhenError, @Nullable String aName) {
		var timeBegin = ZezeCounter.ENABLE ? System.nanoTime() : 0;
		boolean isRequestSaved = p == null || p.isRequest(); // 记住这个，以后可能会被改变。
		try {
			long result;
			try {
				result = func.call();
			} catch (Exception ex) {
				long errorCode = mapExceptionToErrorCode(ex);

				logAndStatistics(ex, errorCode, p, isRequestSaved, aName);
				if (isRequestSaved)
					handleProtocolError(actionWhenError, p, errorCode, aName);
				return errorCode;
			}
			// 回发属于业务完成后的独立阶段，失败不能被重新解释为业务异常并再次回发。
			if (result != 0 && isRequestSaved)
				handleProtocolError(actionWhenError, p, result, aName);
			logAndStatistics(null, result, p, isRequestSaved, aName);
			return result;
		} finally {
			//noinspection ConstantValue
			if (func != null && timeBegin != 0) { // 统计禁用时零开销
				getTaskRunTimeObserver(aName != null ? aName : (p != null ? p : func).getClass().getName())
						.observe(System.nanoTime() - timeBegin);
			}
		}
	}

	private static void handleProtocolError(@Nullable ProtocolErrorHandle handle, @Nullable Protocol<?> protocol,
			long result, @Nullable String actionName) {
		if (handle == null)
			return;
		try {
			handle.handle(protocol, result);
		} catch (Exception e) {
			logger.error("{} error callback exception:", actionName != null ? actionName
					: (protocol != null ? protocol : handle).getClass().getName(), e);
		}
	}

	/** @deprecated 请使用 {@code TaskSpec.ofFunc(func, p).run()}。 */
	@Deprecated
	public static void run(FuncLong func, @Nullable Protocol<?> p) {
		TaskSpec.ofFunc(func, p).run();
	}

	/** @deprecated 请使用 {@code TaskSpec.ofFunc(func, p, actionWhenError).run()}。 */
	@Deprecated
	public static void run(FuncLong func, @Nullable Protocol<?> p,
						   @Nullable ProtocolErrorHandle actionWhenError) {
		TaskSpec.ofFunc(func, p, actionWhenError).run();
	}

	/** @deprecated 请使用 {@code TaskSpec.ofFunc(func, p, actionWhenError).name(aName).run()}。 */
	@Deprecated
	public static void run(FuncLong func, @Nullable Protocol<?> p,
						   @Nullable ProtocolErrorHandle actionWhenError, @Nullable String aName) {
		TaskSpec.ofFunc(func, p, actionWhenError).name(aName).run();
	}

	/** @deprecated 请使用 {@code TaskSpec.ofFunc(func, p, actionWhenError).name(aName).dispatchMode(mode).run()}；mode=Direct 时用 .runNow()（保留旧行为立即执行，跳过事务延迟）。 */
	@Deprecated
	public static void run(FuncLong func, @Nullable Protocol<?> p,
						   @Nullable ProtocolErrorHandle actionWhenError, @Nullable String aName,
						   @Nullable DispatchMode mode) {
		if (mode == DispatchMode.Direct) {
			TaskSpec.ofFunc(func, p, actionWhenError).name(aName).dispatchMode(mode).runNow();
			return;
		}
		TaskSpec.ofFunc(func, p, actionWhenError).name(aName).dispatchMode(mode).run();
	}

	/** @deprecated
	 * 请使用 {@code TaskSpec.ofFunc(func, p, actionWhenError).name(aName).dispatchMode(mode).timeout(timeout).run()}；mode=Direct 时用 .runNow()（保留旧行为立即执行，跳过事务延迟）。 */
	@Deprecated
	public static void run(FuncLong func, @Nullable Protocol<?> p,
						   @Nullable ProtocolErrorHandle actionWhenError, @Nullable String aName,
						   @Nullable DispatchMode mode, long timeout) {
		if (mode == DispatchMode.Direct) {
			TaskSpec.ofFunc(func, p, actionWhenError).name(aName).dispatchMode(mode).timeout(timeout).runNow();
			return;
		}
		TaskSpec.ofFunc(func, p, actionWhenError).name(aName).dispatchMode(mode).timeout(timeout).run();
	}

	/** @deprecated 请使用 {@code TaskSpec.ofFunc(func, p).submitNow()}。 */
	@Deprecated
	public static Future<Long> runUnsafe(FuncLong func, @Nullable Protocol<?> p) {
		return TaskSpec.ofFunc(func, p).submitNow();
	}

	/** @deprecated 请使用 {@code TaskSpec.ofFunc(func, p, actionWhenError).submitNow()}。 */
	@Deprecated
	public static Future<Long> runUnsafe(FuncLong func, @Nullable Protocol<?> p,
												  @Nullable ProtocolErrorHandle actionWhenError) {
		return TaskSpec.ofFunc(func, p, actionWhenError).submitNow();
	}

	/** @deprecated 请使用 {@code TaskSpec.ofFunc(func, p, actionWhenError).name(aName).submitNow()}。 */
	@Deprecated
	public static Future<Long> runUnsafe(FuncLong func, @Nullable Protocol<?> p,
												  @Nullable ProtocolErrorHandle actionWhenError, String aName) {
		return TaskSpec.ofFunc(func, p, actionWhenError).name(aName).submitNow();
	}

	/** @deprecated 请使用 {@code TaskSpec.ofFunc(func, p, actionWhenError).name(aName).dispatchMode(mode).submitNow()}。 */
	@Deprecated
	public static Future<Long> runUnsafe(FuncLong func, @Nullable Protocol<?> p,
												  @Nullable ProtocolErrorHandle actionWhenError, @Nullable String aName,
												  @Nullable DispatchMode mode) {
		return TaskSpec.ofFunc(func, p, actionWhenError).name(aName).dispatchMode(mode).submitNow();
	}

	/** @deprecated 请使用 {@code TaskSpec.ofFunc(func, p, actionWhenError).name(aName).dispatchMode(mode).timeout(timeout).submitNow()}。 */
	@Deprecated
	public static Future<Long> runUnsafe(FuncLong func, @Nullable Protocol<?> p,
												  @Nullable ProtocolErrorHandle actionWhenError, @Nullable String aName,
												  @Nullable DispatchMode mode, long timeout) {
		return TaskSpec.ofFunc(func, p, actionWhenError).name(aName).dispatchMode(mode).timeout(timeout).submitNow();
	}

	/** @deprecated 请使用 {@code TaskSpec.ofFunc(func, p).runNow()}。 */
	@Deprecated
	public static void executeUnsafe(FuncLong func, @Nullable Protocol<?> p) {
		TaskSpec.ofFunc(func, p).runNow();
	}

	/** @deprecated 请使用 {@code TaskSpec.ofFunc(func, p, actionWhenError).runNow()}。 */
	@Deprecated
	public static void executeUnsafe(FuncLong func, @Nullable Protocol<?> p,
									 @Nullable ProtocolErrorHandle actionWhenError) {
		TaskSpec.ofFunc(func, p, actionWhenError).runNow();
	}

	/** @deprecated 请使用 {@code TaskSpec.ofFunc(func, p, actionWhenError).name(aName).runNow()}。 */
	@Deprecated
	public static void executeUnsafe(FuncLong func, @Nullable Protocol<?> p,
									 @Nullable ProtocolErrorHandle actionWhenError, String aName) {
		TaskSpec.ofFunc(func, p, actionWhenError).name(aName).runNow();
	}

	/** @deprecated 请使用 {@code TaskSpec.ofFunc(func, p, actionWhenError).name(aName).dispatchMode(mode).runNow()}。 */
	@Deprecated
	public static void executeUnsafe(FuncLong func, @Nullable Protocol<?> p,
									 @Nullable ProtocolErrorHandle actionWhenError, @Nullable String aName,
									 @Nullable DispatchMode mode) {
		TaskSpec.ofFunc(func, p, actionWhenError).name(aName).dispatchMode(mode).runNow();
	}

	/** @deprecated 请使用 {@code TaskSpec.ofFunc(func, p, actionWhenError).name(aName).dispatchMode(mode).timeout(timeout).runNow()}。 */
	@Deprecated
	public static void executeUnsafe(FuncLong func, @Nullable Protocol<?> p,
									 @Nullable ProtocolErrorHandle actionWhenError, @Nullable String aName,
									 @Nullable DispatchMode mode, long timeout) {
		TaskSpec.ofFunc(func, p, actionWhenError).name(aName).dispatchMode(mode).timeout(timeout).runNow();
	}

	/** @deprecated 请使用 {@code TaskSpec.ofProcedure(procedure).call()}。 */
	@Deprecated
	public static long call(Procedure procedure) {
		return TaskSpec.ofProcedure(procedure).call();
	}

	/** @deprecated 请使用 {@code TaskSpec.ofProcedure(procedure, from).call()}。 */
	@Deprecated
	public static long call(Procedure procedure, @Nullable Protocol<?> from) {
		return TaskSpec.ofProcedure(procedure, from).call();
	}

	/** @deprecated 请使用 {@code TaskSpec.ofProcedure(procedure, from, actionWhenError).call()}。 */
	@Deprecated
	public static long call(Procedure procedure, @Nullable Protocol<?> from,
							@Nullable ProtocolErrorHandle actionWhenError) {
		return TaskSpec.ofProcedure(procedure, from, actionWhenError).call();
	}

	/** 协议版 Procedure 载荷的叶子核心（TaskBody.OfProtocolProcedure 调用）。 */
	static long callProcCore(Procedure procedure, @Nullable Protocol<?> from,
							 @Nullable ProtocolErrorHandle actionWhenError) {
		boolean isRequestSaved = from == null || from.isRequest();
		long result;
		try {
			// 日志在call里面记录。因为要支持嵌套。
			// 统计在call里面实现。
			result = procedure.call();
		} catch (Exception ex) {
			// Procedure.call处理了所有错误。应该不会到这里。除非内部错误。
			if (isRequestSaved)
				handleProtocolError(actionWhenError, from, Procedure.Exception, procedure.getActionName());
			logger.error("{} exception:", procedure, ex);
			return Procedure.Exception;
		}
		if (result != 0 && isRequestSaved)
			handleProtocolError(actionWhenError, from, result, procedure.getActionName());
		logAndStatistics(null, result, from, isRequestSaved, procedure.getActionName());
		return result;
	}

	/** @deprecated 请使用 {@code TaskSpec.ofProcedureOut(procedure, outProtocol, actionWhenError).call()}。 */
	@Deprecated
	public static long call(Procedure procedure, OutObject<Protocol<?>> outProtocol,
							@Nullable ProtocolErrorHandle actionWhenError) {
		return TaskSpec.ofProcedureOut(procedure, outProtocol, actionWhenError).call();
	}

	/** 过程内解码协议载荷的叶子核心（TaskBody.OfProcedureOut 调用）。 */
	static long callProcOutCore(Procedure procedure, OutObject<Protocol<?>> outProtocol,
								@Nullable ProtocolErrorHandle actionWhenError) {
		long result;
		try {
			// 日志在call里面记录。因为要支持嵌套。
			// 统计在call里面实现。
			result = procedure.call();
		} catch (Exception ex) {
			Protocol<?> from = outProtocol.value;
			// Procedure.call处理了所有错误。应该不会到这里。除非内部错误。
			if (from == null || from.isRequest())
				handleProtocolError(actionWhenError, from, Procedure.Exception, procedure.getActionName());
			logger.error("{} exception:", procedure, ex);
			return Procedure.Exception;
		}

		Protocol<?> from = outProtocol.value;
		boolean isRequestSaved = from == null || from.isRequest();
		if (result != 0 && isRequestSaved)
			handleProtocolError(actionWhenError, from, result, procedure.getActionName());
		logAndStatistics(null, result, from, isRequestSaved, procedure.getActionName());
		return result;
	}

	/** @deprecated 请使用 {@code TaskSpec.ofProcedure(procedure).run()}。 */
	@Deprecated
	public static void run(Procedure procedure) {
		TaskSpec.ofProcedure(procedure).run();
	}

	/** @deprecated 请使用 {@code TaskSpec.ofProcedure(procedure, from).run()}。 */
	@Deprecated
	public static void run(Procedure procedure, @Nullable Protocol<?> from) {
		TaskSpec.ofProcedure(procedure, from).run();
	}

	/** @deprecated 请使用 {@code TaskSpec.ofProcedure(procedure, from, actionWhenError).run()}。 */
	@Deprecated
	public static void run(Procedure procedure, @Nullable Protocol<?> from,
						   @Nullable ProtocolErrorHandle actionWhenError) {
		TaskSpec.ofProcedure(procedure, from, actionWhenError).run();
	}

	/** @deprecated 请使用 {@code TaskSpec.ofProcedure(procedure, from, actionWhenError).dispatchMode(mode).run()}；mode=Direct 时用 .runNow()（保留旧行为立即执行，跳过事务延迟）。 */
	@Deprecated
	public static void run(Procedure procedure, @Nullable Protocol<?> from,
						   @Nullable ProtocolErrorHandle actionWhenError, @Nullable DispatchMode mode) {
		if (mode == DispatchMode.Direct) {
			TaskSpec.ofProcedure(procedure, from, actionWhenError).dispatchMode(mode).runNow();
			return;
		}
		TaskSpec.ofProcedure(procedure, from, actionWhenError).dispatchMode(mode).run();
	}

	/** @deprecated
	 * 请使用 {@code TaskSpec.ofProcedure(procedure, from, actionWhenError).dispatchMode(mode).timeout(timeout).run()}；mode=Direct 时用 .runNow()（保留旧行为立即执行，跳过事务延迟）。 */
	@Deprecated
	public static void run(Procedure procedure, @Nullable Protocol<?> from,
						   @Nullable ProtocolErrorHandle actionWhenError, @Nullable DispatchMode mode, long timeout) {
		if (mode == DispatchMode.Direct) {
			TaskSpec.ofProcedure(procedure, from, actionWhenError).dispatchMode(mode).timeout(timeout).runNow();
			return;
		}
		TaskSpec.ofProcedure(procedure, from, actionWhenError).dispatchMode(mode).timeout(timeout).run();
	}

	/** @deprecated 请使用 {@code TaskSpec.ofProcedure(procedure).submitNow()}。 */
	@Deprecated
	public static Future<Long> runUnsafe(Procedure procedure) {
		return TaskSpec.ofProcedure(procedure).submitNow();
	}

	/** @deprecated 请使用 {@code TaskSpec.ofProcedure(procedure, from).submitNow()}。 */
	@Deprecated
	public static Future<Long> runUnsafe(Procedure procedure, @Nullable Protocol<?> from) {
		return TaskSpec.ofProcedure(procedure, from).submitNow();
	}

	/** @deprecated 请使用 {@code TaskSpec.ofProcedure(procedure, from, actionWhenError).submitNow()}。 */
	@Deprecated
	public static Future<Long> runUnsafe(Procedure procedure, @Nullable Protocol<?> from,
												  @Nullable ProtocolErrorHandle actionWhenError) {
		return TaskSpec.ofProcedure(procedure, from, actionWhenError).submitNow();
	}

	/** @deprecated 请使用 {@code TaskSpec.ofProcedure(procedure).dispatchMode(mode).submitNow()}。 */
	@Deprecated
	public static Future<Long> runUnsafe(Procedure procedure, @Nullable DispatchMode mode) {
		return TaskSpec.ofProcedure(procedure).dispatchMode(mode).submitNow();
	}

	/** @deprecated 请使用 {@code TaskSpec.ofProcedure(procedure, from, actionWhenError).dispatchMode(mode).submitNow()}。 */
	@Deprecated
	public static Future<Long> runUnsafe(Procedure procedure, @Nullable Protocol<?> from,
												  @Nullable ProtocolErrorHandle actionWhenError,
												  @Nullable DispatchMode mode) {
		return TaskSpec.ofProcedure(procedure, from, actionWhenError).dispatchMode(mode).submitNow();
	}

	/** @deprecated 请使用 {@code TaskSpec.ofProcedure(procedure, from, actionWhenError).dispatchMode(mode).timeout(timeout).submitNow()}。 */
	@Deprecated
	public static Future<Long> runUnsafe(Procedure procedure, @Nullable Protocol<?> from,
												  @Nullable ProtocolErrorHandle actionWhenError,
												  @Nullable DispatchMode mode, long timeout) {
		return TaskSpec.ofProcedure(procedure, from, actionWhenError).dispatchMode(mode).timeout(timeout).submitNow();
	}

	/** @deprecated 请使用 {@code TaskSpec.ofProcedureOut(procedure, outProtocol, actionWhenError).dispatchMode(mode).submitNow()}。 */
	@Deprecated
	public static Future<Long> runUnsafe(Procedure procedure,
												  OutObject<Protocol<?>> outProtocol,
												  @Nullable ProtocolErrorHandle actionWhenError,
												  @Nullable DispatchMode mode) {
		return TaskSpec.ofProcedureOut(procedure, outProtocol, actionWhenError).dispatchMode(mode).submitNow();
	}

	/** @deprecated 请使用 {@code TaskSpec.ofProcedureOut(procedure, outProtocol, actionWhenError).dispatchMode(mode).timeout(timeout).submitNow()}。 */
	@Deprecated
	public static Future<Long> runUnsafe(Procedure procedure,
												  OutObject<Protocol<?>> outProtocol,
												  @Nullable ProtocolErrorHandle actionWhenError,
												  @Nullable DispatchMode mode, long timeout) {
		return TaskSpec.ofProcedureOut(procedure, outProtocol, actionWhenError).dispatchMode(mode).timeout(timeout).submitNow();
	}

	/** @deprecated 请使用 {@code TaskSpec.ofProcedure(procedure).runNow()}。 */
	@Deprecated
	public static void executeUnsafe(Procedure procedure) {
		TaskSpec.ofProcedure(procedure).runNow();
	}

	/** @deprecated 请使用 {@code TaskSpec.ofProcedure(procedure, from).runNow()}。 */
	@Deprecated
	public static void executeUnsafe(Procedure procedure, @Nullable Protocol<?> from) {
		TaskSpec.ofProcedure(procedure, from).runNow();
	}

	/** @deprecated 请使用 {@code TaskSpec.ofProcedure(procedure, from, actionWhenError).runNow()}。 */
	@Deprecated
	public static void executeUnsafe(Procedure procedure, @Nullable Protocol<?> from,
									 @Nullable ProtocolErrorHandle actionWhenError) {
		TaskSpec.ofProcedure(procedure, from, actionWhenError).runNow();
	}

	/** @deprecated 请使用 {@code TaskSpec.ofProcedure(procedure).dispatchMode(mode).runNow()}。 */
	@Deprecated
	public static void executeUnsafe(Procedure procedure, @Nullable DispatchMode mode) {
		TaskSpec.ofProcedure(procedure).dispatchMode(mode).runNow();
	}

	/** @deprecated 请使用 {@code TaskSpec.ofProcedure(procedure, from, actionWhenError).dispatchMode(mode).runNow()}。 */
	@Deprecated
	public static void executeUnsafe(Procedure procedure, @Nullable Protocol<?> from,
									 @Nullable ProtocolErrorHandle actionWhenError, @Nullable DispatchMode mode) {
		TaskSpec.ofProcedure(procedure, from, actionWhenError).dispatchMode(mode).runNow();
	}

	/** @deprecated 请使用 {@code TaskSpec.ofProcedure(procedure, from, actionWhenError).dispatchMode(mode).timeout(timeout).runNow()}。 */
	@Deprecated
	public static void executeUnsafe(Procedure procedure, @Nullable Protocol<?> from,
									 @Nullable ProtocolErrorHandle actionWhenError, @Nullable DispatchMode mode,
									 long timeout) {
		TaskSpec.ofProcedure(procedure, from, actionWhenError).dispatchMode(mode).timeout(timeout).runNow();
	}

	/** @deprecated 请使用 {@code TaskSpec.ofProcedureOut(procedure, outProtocol, actionWhenError).dispatchMode(mode).runNow()}。 */
	@Deprecated
	public static void executeUnsafe(Procedure procedure, OutObject<Protocol<?>> outProtocol,
									 @Nullable ProtocolErrorHandle actionWhenError, @Nullable DispatchMode mode) {
		TaskSpec.ofProcedureOut(procedure, outProtocol, actionWhenError).dispatchMode(mode).runNow();
	}

	/** @deprecated 请使用 {@code TaskSpec.ofProcedureOut(procedure, outProtocol, actionWhenError).dispatchMode(mode).timeout(timeout).runNow()}。 */
	@Deprecated
	public static void executeUnsafe(Procedure procedure, OutObject<Protocol<?>> outProtocol,
									 @Nullable ProtocolErrorHandle actionWhenError, @Nullable DispatchMode mode,
									 long timeout) {
		TaskSpec.ofProcedureOut(procedure, outProtocol, actionWhenError).dispatchMode(mode).timeout(timeout).runNow();
	}

	// RpcResponse 族与普通族（call 核参数为 null 时）完全等价，这里直接委托普通族。

	/** @deprecated 请使用 {@code TaskSpec.ofProcedure(procedure).run()}；RpcResponse 族与普通族等价。 */
	@Deprecated
	public static void runRpcResponse(Procedure procedure) {
		TaskSpec.ofProcedure(procedure).run();
	}

	/** @deprecated 请使用 {@code TaskSpec.ofProcedure(procedure).dispatchMode(mode).run()}；mode=Direct 时用 .runNow()（保留旧行为立即执行，跳过事务延迟）；RpcResponse 族与普通族等价。 */
	@Deprecated
	public static void runRpcResponse(Procedure procedure, @Nullable DispatchMode mode) {
		if (mode == DispatchMode.Direct) {
			TaskSpec.ofProcedure(procedure).dispatchMode(mode).runNow();
			return;
		}
		TaskSpec.ofProcedure(procedure).dispatchMode(mode).run();
	}

	/** @deprecated 请使用 {@code TaskSpec.ofProcedure(procedure).dispatchMode(mode).timeout(timeout).run()}；mode=Direct 时用 .runNow()（保留旧行为立即执行，跳过事务延迟）；RpcResponse 族与普通族等价。 */
	@Deprecated
	public static void runRpcResponse(Procedure procedure, @Nullable DispatchMode mode, long timeout) {
		if (mode == DispatchMode.Direct) {
			TaskSpec.ofProcedure(procedure).dispatchMode(mode).timeout(timeout).runNow();
			return;
		}
		TaskSpec.ofProcedure(procedure).dispatchMode(mode).timeout(timeout).run();
	}

	/** @deprecated 请使用 {@code TaskSpec.ofFunc(func, p).run()}；RpcResponse 族与普通族等价。 */
	@Deprecated
	public static void runRpcResponse(FuncLong func, @Nullable Protocol<?> p) {
		TaskSpec.ofFunc(func, p).run();
	}

	/** @deprecated 请使用 {@code TaskSpec.ofFunc(func, p).dispatchMode(mode).run()}；mode=Direct 时用 .runNow()（保留旧行为立即执行，跳过事务延迟）；RpcResponse 族与普通族等价。 */
	@Deprecated
	public static void runRpcResponse(FuncLong func, @Nullable Protocol<?> p, @Nullable DispatchMode mode) {
		if (mode == DispatchMode.Direct) {
			TaskSpec.ofFunc(func, p).dispatchMode(mode).runNow();
			return;
		}
		TaskSpec.ofFunc(func, p).dispatchMode(mode).run();
	}

	/** @deprecated 请使用 {@code TaskSpec.ofFunc(func, p).dispatchMode(mode).timeout(timeout).run()}；mode=Direct 时用 .runNow()（保留旧行为立即执行，跳过事务延迟）；RpcResponse 族与普通族等价。 */
	@Deprecated
	public static void runRpcResponse(FuncLong func, @Nullable Protocol<?> p, @Nullable DispatchMode mode,
									  long timeout) {
		if (mode == DispatchMode.Direct) {
			TaskSpec.ofFunc(func, p).dispatchMode(mode).timeout(timeout).runNow();
			return;
		}
		TaskSpec.ofFunc(func, p).dispatchMode(mode).timeout(timeout).run();
	}

	/** @deprecated 请使用 {@code TaskSpec.ofProcedure(procedure).submitNow()}；RpcResponse 族与普通族等价。 */
	@Deprecated
	public static Future<Long> runRpcResponseUnsafe(Procedure procedure) {
		return TaskSpec.ofProcedure(procedure).submitNow();
	}

	/** @deprecated 请使用 {@code TaskSpec.ofProcedure(procedure).dispatchMode(mode).submitNow()}；RpcResponse 族与普通族等价。 */
	@Deprecated
	public static Future<Long> runRpcResponseUnsafe(Procedure procedure,
															 @Nullable DispatchMode mode) {
		return TaskSpec.ofProcedure(procedure).dispatchMode(mode).submitNow();
	}

	/** @deprecated 请使用 {@code TaskSpec.ofProcedure(procedure).dispatchMode(mode).timeout(timeout).submitNow()}；RpcResponse 族与普通族等价。 */
	@Deprecated
	public static Future<Long> runRpcResponseUnsafe(Procedure procedure,
															 @Nullable DispatchMode mode, long timeout) {
		return TaskSpec.ofProcedure(procedure).dispatchMode(mode).timeout(timeout).submitNow();
	}

	/** @deprecated 请使用 {@code TaskSpec.ofFunc(func, p).submitNow()}；RpcResponse 族与普通族等价。 */
	@Deprecated
	public static Future<Long> runRpcResponseUnsafe(FuncLong func, @Nullable Protocol<?> p) {
		return TaskSpec.ofFunc(func, p).submitNow();
	}

	/** @deprecated 请使用 {@code TaskSpec.ofFunc(func, p).dispatchMode(mode).submitNow()}；RpcResponse 族与普通族等价。 */
	@Deprecated
	public static Future<Long> runRpcResponseUnsafe(FuncLong func, @Nullable Protocol<?> p,
															 @Nullable DispatchMode mode) {
		return TaskSpec.ofFunc(func, p).dispatchMode(mode).submitNow();
	}

	/** @deprecated 请使用 {@code TaskSpec.ofFunc(func, p).dispatchMode(mode).timeout(timeout).submitNow()}；RpcResponse 族与普通族等价。 */
	@Deprecated
	public static Future<Long> runRpcResponseUnsafe(FuncLong func, @Nullable Protocol<?> p,
															 @Nullable DispatchMode mode, long timeout) {
		return TaskSpec.ofFunc(func, p).dispatchMode(mode).timeout(timeout).submitNow();
	}

	/** @deprecated 请使用 {@code TaskSpec.ofProcedure(procedure).runNow()}；RpcResponse 族与普通族等价。 */
	@Deprecated
	public static void executeRpcResponseUnsafe(Procedure procedure) {
		TaskSpec.ofProcedure(procedure).runNow();
	}

	/** @deprecated 请使用 {@code TaskSpec.ofProcedure(procedure).dispatchMode(mode).runNow()}；RpcResponse 族与普通族等价。 */
	@Deprecated
	public static void executeRpcResponseUnsafe(Procedure procedure, @Nullable DispatchMode mode) {
		TaskSpec.ofProcedure(procedure).dispatchMode(mode).runNow();
	}

	/** @deprecated 请使用 {@code TaskSpec.ofProcedure(procedure).dispatchMode(mode).timeout(timeout).runNow()}；RpcResponse 族与普通族等价。 */
	@Deprecated
	public static void executeRpcResponseUnsafe(Procedure procedure, @Nullable DispatchMode mode,
												long timeout) {
		TaskSpec.ofProcedure(procedure).dispatchMode(mode).timeout(timeout).runNow();
	}

	/** @deprecated 请使用 {@code TaskSpec.ofFunc(func, p).runNow()}；RpcResponse 族与普通族等价。 */
	@Deprecated
	public static void executeRpcResponseUnsafe(FuncLong func, @Nullable Protocol<?> p) {
		TaskSpec.ofFunc(func, p).runNow();
	}

	/** @deprecated 请使用 {@code TaskSpec.ofFunc(func, p).dispatchMode(mode).runNow()}；RpcResponse 族与普通族等价。 */
	@Deprecated
	public static void executeRpcResponseUnsafe(FuncLong func, @Nullable Protocol<?> p,
												@Nullable DispatchMode mode) {
		TaskSpec.ofFunc(func, p).dispatchMode(mode).runNow();
	}

	/** @deprecated 请使用 {@code TaskSpec.ofFunc(func, p).dispatchMode(mode).timeout(timeout).runNow()}；RpcResponse 族与普通族等价。 */
	@Deprecated
	public static void executeRpcResponseUnsafe(FuncLong func, @Nullable Protocol<?> p,
												@Nullable DispatchMode mode, long timeout) {
		TaskSpec.ofFunc(func, p).dispatchMode(mode).timeout(timeout).runNow();
	}

	public static void waitAll(Collection<Future<?>> tasks) {
		for (var task : tasks) {
			try {
				task.get();
			} catch (InterruptedException | ExecutionException e) {
				throw forceThrow(e);
			}
		}
	}

	public static void waitAll(Future<?> [] tasks) {
		for (var task : tasks) {
			try {
				task.get();
			} catch (InterruptedException | ExecutionException e) {
				throw forceThrow(e);
			}
		}
	}

	// 利用编译器的漏洞(?)强制抛出任何异常,调用者不必声明throws或包装成RuntimeException,建议只在必要时使用
	@SuppressWarnings("unchecked")
	@Contract("_ -> fail")
	public static <E extends Throwable> RuntimeException forceThrow(Throwable e) throws E {
		throw (E)e;
	}

	private Task() {
	}
}
