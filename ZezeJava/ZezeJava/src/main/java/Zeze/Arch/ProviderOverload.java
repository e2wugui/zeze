package Zeze.Arch;

import org.jspecify.annotations.Nullable;

import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantLock;
import Zeze.Builtin.Provider.BLoad;
import Zeze.Config;
import Zeze.Util.Random;
import Zeze.Util.ThreadFactoryWithName;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

/**
 * Provider 过载监测：周期向线程池投递探测任务，按任务从入队到执行的延迟判定过载级别。
 */
public class ProviderOverload extends ReentrantLock implements AutoCloseable {
	private static final Logger logger = LogManager.getLogger(ProviderOverload.class);
	private static final class Scheduler {
		static final ScheduledExecutorService instance = Executors.newSingleThreadScheduledExecutor(
				new ThreadFactoryWithName("ZezeLoadThread", Thread.MAX_PRIORITY));
	}

	// getOverload 在热路径无锁遍历，register/close 仅在启停期修改，用 CopyOnWriteArrayList 保证可见性。
	private final CopyOnWriteArrayList<@Nullable ThreadPoolMonitor> threadPools = new CopyOnWriteArrayList<>();

	public boolean register(ExecutorService threadPool, Config config) {
		lock();
		try {
			int emptyIdx = -1;
			for (int i = 0, n = threadPools.size(); i < n; i++) {
				var tp = threadPools.get(i);
				if (tp == null) {
					if (emptyIdx < 0)
						emptyIdx = i;
				} else if (tp.threadPool == threadPool)
					return false;
			}
			var tpm = new ThreadPoolMonitor(threadPool, config);
			if (emptyIdx < 0)
				threadPools.add(tpm);
			else
				threadPools.set(emptyIdx, tpm);
			return true;
		} finally {
			unlock();
		}
	}

	@Override
	public void close() {
		lock();
		try {
			for (int i = 0, n = threadPools.size(); i < n; i++) {
				var tp = threadPools.get(i);
				if (tp != null) {
					tp.close();
					threadPools.set(i, null);
				}
			}
		} finally {
			unlock();
		}
	}

	// 由LoadReporter读取报告。
	public int getOverload() {
		var result = BLoad.eWorkFine;
		//noinspection ForLoopReplaceableByForEach
		for (int i = 0, n = threadPools.size(); i < n; i++) {
			var tp = threadPools.get(i);
			if (tp != null) {
				var overload = tp.overload();
				if (overload == BLoad.eOverload)
					return overload;
				if (overload == BLoad.eThreshold)
					result = BLoad.eThreshold;
			}
		}
		return result;
	}

	private static final class ThreadPoolMonitor implements AutoCloseable {
		private final ExecutorService threadPool;
		private final Config config;
		private final AtomicLong overload = new AtomicLong(BLoad.eWorkFine);
		private volatile boolean stopped;

		public ThreadPoolMonitor(ExecutorService threadPool, Config config) {
			this.threadPool = threadPool;
			this.config = config;
			startDetectDelay();
		}

		@Override
		public synchronized void close() {
			stopped = true;
		}

		private void startDetectDelay() {
			if (!stopped) {
				Scheduler.instance.schedule(
						this::detecting, Random.getInstance().nextInt(1000) + 1000, TimeUnit.MILLISECONDS);
			}
		}

		private int calcOverload(long elapse) {
			if (elapse < config.getProviderThreshold())
				return BLoad.eWorkFine;
			if (elapse < config.getProviderOverload())
				return BLoad.eThreshold;
			return BLoad.eOverload;
		}

		// 延迟回调可能晚于 close。与关闭串行化检查和投递，避免返回后调用方已停池仍有旧探针提交。
		private synchronized void detecting() {
			if (stopped)
				return;
			var startTime = System.nanoTime() & ~3L;
			overload.updateAndGet(previous -> (previous & 3) | startTime); // 保留低2位保存的上次负载状态

			// todo 虚拟线程需要想其他办法检测。比如还是回到任务数量上：同时执行的任务超过多少。
			// 执行器可能内联运行后再抛错，任务与拒绝路径只能有一方续排。
			var claimed = new AtomicBoolean();
			try {
				threadPool.execute(() -> {
					if (!claimed.compareAndSet(false, true))
						return;
					try {
						var elapse = (System.nanoTime() - overload.get()) / 1_000_000;
						var o = calcOverload(elapse);
						overload.set(o);
						if (o != BLoad.eWorkFine)
							logger.warn("detect overload={} elapse={}ms", o, elapse);
					} finally {
						startDetectDelay();
					}
				});
			} catch (RuntimeException e) {
				if (claimed.compareAndSet(false, true)) {
					overload.set(BLoad.eOverload);
					if (!threadPool.isShutdown())
						startDetectDelay();
				}
				logger.error("overload detect submit fail", e);
			}
		}

		public int overload() {
			var startTime = overload.get(); // 如果高位是0,则表示当前未开始检测,就取上次的负载结果,否则计算上次和当前的最大值
			return (startTime & ~3L) == 0
					? (int)startTime
					: Math.max((int)startTime & 3, calcOverload((System.nanoTime() - startTime) / 1_000_000));
		}
	}
}
