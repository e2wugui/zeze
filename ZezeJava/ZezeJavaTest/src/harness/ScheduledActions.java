package harness;

import java.util.concurrent.Future;
import java.util.concurrent.RunnableScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import Zeze.Util.Task;
import org.junit.jupiter.api.Assertions;

public final class ScheduledActions {
	private ScheduledActions() {
	}

	// 执行调度器中实际登记的单次任务，保留原执行器、取消状态和失败传播。
	public static void firePending(Future<?> scheduled) throws Exception {
		firePending(scheduled, Long.MAX_VALUE);
	}

	public static void firePending(Future<?> scheduled, long maxDelaySeconds) throws Exception {
		RunnableScheduledFuture<?> task = Assertions.assertInstanceOf(RunnableScheduledFuture.class, scheduled);
		Assertions.assertFalse(task.isPeriodic());
		Assertions.assertFalse(task.isDone(), "must still be pending");
		Assertions.assertTrue(task.getDelay(TimeUnit.NANOSECONDS) <= TimeUnit.SECONDS.toNanos(maxDelaySeconds),
				"scheduled beyond the allowed delay");
		var pool = Assertions.assertInstanceOf(ScheduledThreadPoolExecutor.class, Task.getScheduledThreadPool());
		Assertions.assertTrue(pool.remove(task), "one-shot task must be queued on the scheduler");
		// 无 oneByOneKey 的单次触发在提交时会取消自身，等待外层执行结束后再读取未取消任务的异常。
		pool.submit(task).get(5, TimeUnit.SECONDS);
		if (!task.isCancelled())
			task.get(5, TimeUnit.SECONDS);
	}
}
