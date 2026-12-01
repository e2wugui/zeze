package Zeze.Services;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentSkipListMap;
import java.util.concurrent.Executor;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.LongAdder;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;
import Zeze.Net.Protocol;
import Zeze.Util.Task;
import Zeze.Util.TaskSpec;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.jspecify.annotations.Nullable;

/**
 * 全局缓存管理器的性能统计：按Acquire状态统计计数/耗时/最大值与resultCode分布，
 * 附带Reduce统计、在飞条目与其他事件计数，1s周期汇总输出日志。
 */
public class GlobalCacheManagerPerf extends ReentrantLock {
	private static final String[] ACQUIRE_STATE_NAMES = {"Invalid", "Share  ", "Modify "};
	private static final int ACQUIRE_STATE_COUNT = ACQUIRE_STATE_NAMES.length;
	private static final Logger logger = LogManager.getLogger(GlobalCacheManagerPerf.class);

	private final String perfName;
	private final AtomicLong serialIdGenerator;
	private final Supplier<@Nullable Executor> executorSupplier;
	private long lastSerialId;
	private final Future<?> reportTimer;

	private final ConcurrentHashMap<Protocol<?>, Long> acquires = new ConcurrentHashMap<>();
	private final ConcurrentHashMap<Protocol<?>, Long> reduces = new ConcurrentHashMap<>();

	private final LongAdder[] totalAcquireCounts = new LongAdder[ACQUIRE_STATE_COUNT];
	private final LongAdder[] totalAcquireTimes = new LongAdder[ACQUIRE_STATE_COUNT];
	private final AtomicLong[] maxAcquireTimes = new AtomicLong[ACQUIRE_STATE_COUNT];
	private final LongAdder totalReduceCount = new LongAdder();
	private final LongAdder totalReduceTime = new LongAdder();
	private final AtomicLong maxReduceTime = new AtomicLong();
	@SuppressWarnings("unchecked")
	private final ConcurrentSkipListMap<Long, LongAdder>[] totalAcquireResults = new ConcurrentSkipListMap[ACQUIRE_STATE_COUNT];
	private final ConcurrentSkipListMap<Long, LongAdder> totalReduceResults = new ConcurrentSkipListMap<>();
	private final ConcurrentSkipListMap<String, LongAdder> others = new ConcurrentSkipListMap<>();

	GlobalCacheManagerPerf(String perfName, AtomicLong serialIdGenerator) {
		this(perfName, serialIdGenerator, Task::getThreadPoolOrNull);
	}

	GlobalCacheManagerPerf(String perfName, AtomicLong serialIdGenerator,
						   Supplier<@Nullable Executor> executorSupplier) {
		this.perfName = perfName;
		this.serialIdGenerator = serialIdGenerator;
		this.executorSupplier = executorSupplier;
		lastSerialId = serialIdGenerator.get();
		for (int i = 0; i < ACQUIRE_STATE_COUNT; i++) {
			totalAcquireCounts[i] = new LongAdder();
			totalAcquireTimes[i] = new LongAdder();
			maxAcquireTimes[i] = new AtomicLong();
			totalAcquireResults[i] = new ConcurrentSkipListMap<>();
		}
		reportTimer = TaskSpec.ofAction(this::report).schedulePeriodNow(1000, 1000);
	}

	@Nullable Executor getMonitoredExecutor() {
		return executorSupplier.get();
	}

	// 取消周期报告任务，由所属 GlobalCacheManager 的 stop/close 调用。
	void close() {
		reportTimer.cancel(false);
	}

	void onAcquireBegin(Protocol<?> rpc, int state) {
		if (Integer.compareUnsigned(state, ACQUIRE_STATE_COUNT) < 0
				&& acquires.put(rpc, System.nanoTime()) != null)
			logger.warn("onAcquireBegin again");
	}

	void onAcquireEnd(Protocol<?> rpc, int state) {
		var beginTime = acquires.remove(rpc);
		if (beginTime != null) {
			// 先移除再校验上界，避免异常 state 导致条目泄漏或数组越界
			if (Integer.compareUnsigned(state, ACQUIRE_STATE_COUNT) >= 0)
				return;
			var time = System.nanoTime() - beginTime;
			totalAcquireCounts[state].increment();
			totalAcquireTimes[state].add(time);
			var maxAcquireTime = maxAcquireTimes[state];
			long maxTime;
			do
				maxTime = maxAcquireTime.get();
			while (time > maxTime && !maxAcquireTime.compareAndSet(maxTime, time));
			if (rpc.getResultCode() != 0)
				totalAcquireResults[state].computeIfAbsent(rpc.getResultCode(), __ -> new LongAdder()).increment();
		}
	}

	void onReduceBegin(Protocol<?> rpc) {
		if (reduces.put(rpc, System.nanoTime()) != null)
			logger.warn("already onReduceBegin: {}", rpc);
	}

	void onReduceCancel(Protocol<?> rpc) {
		if (reduces.remove(rpc) == null)
			logger.warn("already onReduceCancel: {}", rpc);
	}

	void onReduceEnd(Protocol<?> rpc) {
		var beginTime = reduces.remove(rpc);
		if (beginTime != null) {
			var time = System.nanoTime() - beginTime;
			totalReduceCount.increment();
			totalReduceTime.add(time);
			long maxTime;
			do
				maxTime = maxReduceTime.get();
			while (time > maxTime && !maxReduceTime.compareAndSet(maxTime, time));
			if (rpc.getResultCode() != 0)
				totalReduceResults.computeIfAbsent(rpc.getResultCode(), __ -> new LongAdder()).increment();
		} else
			logger.warn("already onReduceEnd: {}", rpc);
	}

	void onOthers(String info) {
		others.computeIfAbsent(info, __ -> new LongAdder()).increment();
	}

	private void report() {
		lock();
		try {
			long curSerialId = serialIdGenerator.get();
			long serialIds = curSerialId - lastSerialId;
			lastSerialId = curSerialId;
			long totalReduceCountSum = totalReduceCount.sumThenReset();
			long acquiresSize = acquires.size();
			long reducesSize = reduces.size();
			long[] totalAcquireCounts0 = new long[ACQUIRE_STATE_COUNT];
			for (int i = 0; i < ACQUIRE_STATE_COUNT; i++)
				totalAcquireCounts0[i] = totalAcquireCounts[i].sumThenReset();

			if ((serialIds | totalReduceCountSum | acquiresSize | reducesSize) == 0) {
				int i = 0;
				for (; i < ACQUIRE_STATE_COUNT; i++) {
					if (totalAcquireCounts0[i] != 0)
						break;
				}
				if (i == ACQUIRE_STATE_COUNT)
					return;
			}

			var sb = new StringBuilder().append("SerialIds = ").append(serialIds).append('\n');
			for (int i = 0; i < ACQUIRE_STATE_COUNT; i++) {
				long count = totalAcquireCounts0[i];
				long totalAcquireTime = totalAcquireTimes[i].sumThenReset(); // 零计数轮也清零，避免残留抬高下轮均值
				long maxAcquireTime = maxAcquireTimes[i].getAndSet(0);
				sb.append("Acquires.").append(ACQUIRE_STATE_NAMES[i]).append(" = ").append(count);
				if (count > 0) {
					sb.append(", ").append(totalAcquireTime / count / 1_000).append(" us/acquire, max: ")
							.append(maxAcquireTime / 1_000_000).append(" ms");
				}
				for (var e : totalAcquireResults[i].entrySet())
					sb.append(", r=").append(e.getKey()).append(':').append(e.getValue().sum());
				totalAcquireResults[i].clear();
				sb.append('\n');
			}
			sb.append("Reduces          = ").append(totalReduceCountSum);
			var totalReduceTimeSum = totalReduceTime.sumThenReset();
			var maxReduceTime0 = maxReduceTime.getAndSet(0);
			if (totalReduceCountSum > 0) {
				sb.append(", ").append(totalReduceTimeSum / totalReduceCountSum / 1_000)
						.append(" us/reduce, max: ").append(maxReduceTime0 / 1_000_000).append(" ms");
				for (var e : totalReduceResults.entrySet())
					sb.append(", r=").append(e.getKey()).append(':').append(e.getValue().sum());
				totalReduceResults.clear();
			}
			sb.append("\nAcquire/Reduce Pendings = ").append(acquiresSize).append(" / ").append(reducesSize).append('\n');
			for (var e : others.entrySet())
				sb.append(e.getKey()).append(" = ").append(e.getValue().sum()).append('\n');
			others.clear();
			var es = executorSupplier.get();
			if (es instanceof ThreadPoolExecutor) {
				var queueSize = ((ThreadPoolExecutor)es).getQueue().size();
				if (queueSize != 0)
					sb.append("ThreadPoolQueueSize = ").append(queueSize).append('\n');
			}
			logger.info("{}\n{}", perfName, sb.toString());
		} finally {
			unlock();
		}
	}
}
