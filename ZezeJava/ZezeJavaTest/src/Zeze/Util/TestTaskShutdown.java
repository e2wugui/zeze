package Zeze.Util;

import java.util.concurrent.CancellationException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Future;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import Zeze.Config;
import Zeze.Transaction.DispatchMode;
import harness.Fast;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;

/**
 * Task.shutdown/shutdownNow 的幂等与空安全（对应 review FND-U0-6）：
 * 池未初始化或已停机（三静态池字段为 null）时重复停机不得抛 NPE；
 * 停机后的提交/调度路径抛明确 IllegalStateException 而非裸 NPE。
 *
 * 真实关闭静态池，每组使用独立 JVM 避免丢失其他测试的定时任务。
 */
@Fast
@harness.ForkedJvm(timeoutSeconds = 30)
public class TestTaskShutdown {

	@AfterEach
	public void after() throws Exception {
		Task.shutdownNow(5_000);
	}

	@Test
	public void shutdownNowCancelsQueuedAndDelayedFutures() throws Exception {
		Task.shutdownNow(5_000);
		var busy = new CountDownLatch(1);
		var release = new CountDownLatch(1);
		var runs = new AtomicInteger();
		try (var pool = Executors.newSingleThreadExecutor(); var scheduler = new ScheduledThreadPoolExecutor(1)) {
			try {
				Task.initThreadPool(pool, scheduler);
				var active = pool.submit(() -> {
					busy.countDown();
					try {
						release.await(10, TimeUnit.SECONDS);
					} catch (InterruptedException e) {
						return "interrupted";
					}
					return "released";
				});
				Assertions.assertTrue(busy.await(5, TimeUnit.SECONDS));
				var queued = TaskSpec.ofAction(runs::incrementAndGet).submitNow();
				var delayed = TaskSpec.ofAction(runs::incrementAndGet).scheduleNow(60_000);
				var periodic = TaskSpec.ofAction(runs::incrementAndGet).schedulePeriodNow(60_000, 60_000);
				Task.shutdownNow(5_000);
				Assertions.assertEquals("interrupted", active.get(1, TimeUnit.SECONDS));
				Assertions.assertEquals(0, runs.get());
				Assertions.assertAll(() -> assertCancelled(queued), () -> assertCancelled(delayed),
						() -> assertCancelled(periodic));
			} finally {
				release.countDown();
				Task.shutdownNow(5_000);
			}
		}
	}

	private static void assertCancelled(Future<?> task) {
		Assertions.assertThrows(CancellationException.class, () -> task.get(1, TimeUnit.SECONDS));
		Assertions.assertTrue(task.isDone());
		Assertions.assertTrue(task.isCancelled());
	}

	@Test
	public void testRebuiltSchedulerResumesGlobalClockSampling() throws Exception {
		Task.tryInitThreadPool();
		Assertions.assertTrue(GlobalTimer.getCurrentMillis() > 0);
		Task.shutdownNow(200);
		var sampled = new CountDownLatch(1);
		var initial = new java.util.concurrent.atomic.AtomicLong(Long.MAX_VALUE);
		var pool = Executors.newSingleThreadExecutor();
		var scheduler = new ScheduledThreadPoolExecutor(1) {
			@Override
			public ScheduledFuture<?> scheduleAtFixedRate(Runnable command, long initialDelay, long period,
														 TimeUnit unit) {
				return super.scheduleAtFixedRate(() -> {
					command.run();
					if (GlobalTimer.getCurrentMillis() > initial.get())
						sampled.countDown();
				}, initialDelay, period, unit);
			}
		};
		try {
			Assertions.assertTrue(Task.tryInitThreadPool((Config)null, pool, scheduler));
			initial.set(GlobalTimer.getCurrentMillis());
			Assertions.assertTrue(sampled.await(5, TimeUnit.SECONDS));
			Assertions.assertTrue(Math.abs(System.currentTimeMillis() - GlobalTimer.getCurrentMillis()) < 2_000);
		} finally {
			if (Task.getThreadPoolOrNull() == pool)
				Task.shutdownNow(200);
			scheduler.shutdownNow();
			pool.shutdownNow();
		}
	}

	@Test
	void shutdownAndReinitialization() {
		Assertions.assertAll(
				() -> withFreshPools(this::testShutdownIdempotentWhenPoolsNull),
				() -> withFreshPools(this::testSubmitAfterShutdownThrowsIllegalState),
				() -> withFreshPools(this::testShutdownNowSettlesQueuedDriversAndAllowsSameKeyReuse));
	}

	private static void withFreshPools(Executable scenario) throws Throwable {
		try {
			Assertions.assertTrue(Task.tryInitThreadPool());
			assertPoolsAvailable();
			scenario.execute();
		} finally {
			Task.shutdownNow(5_000);
			Assertions.assertNull(Task.getThreadPoolOrNull());
		}
	}

	private void testShutdownIdempotentWhenPoolsNull() throws Exception {
		assertPoolsAvailable();
		Task.shutdown(200);
		Assertions.assertNull(Task.getThreadPoolOrNull());
		Assertions.assertThrows(IllegalStateException.class, Task::getThreadPool);
		Assertions.assertThrows(IllegalStateException.class, Task::getScheduledThreadPool);
		Assertions.assertThrows(IllegalStateException.class, Task::getCriticalThreadPool);
		Assertions.assertThrows(IllegalStateException.class, Task::getDbIoPool);
		// 此后三池为 null（等价于"从未初始化"和"已停机"两种状态），重复停机必须幂等（原来此处 NPE）
		Task.shutdown(200);
		Task.shutdownNow(200);
		Task.shutdownNow(200);
		Task.tryInitThreadPool();
		assertPoolsAvailable();
	}

	private void testSubmitAfterShutdownThrowsIllegalState() throws Exception {
		Task.shutdown(200); // 前置：进入停机后状态（三池 null，与终止等待结果无关）
		// 提交/执行/调度各路径必须抛明确 IllegalStateException（原来 null.submit NPE）
		assertThrowsIllegalState("default submit", () -> TaskSpec.ofAction(() -> {
		}).name("submitDefault").submitNow());
		assertThrowsIllegalState("critical submit",
				() -> TaskSpec.ofAction(() -> {
				}).name("submitCritical").dispatchMode(DispatchMode.Critical).submitNow());
		assertThrowsIllegalState("default execute", () -> TaskSpec.ofAction(() -> {
		}).name("executeDefault").runNow());
		assertThrowsIllegalState("schedule", () -> TaskSpec.ofAction(() -> {
		}).name("schedule").scheduleNow(1));
		assertThrowsIllegalState("schedulePeriod", () -> TaskSpec.ofAction(() -> {
		}).name("schedulePeriod").schedulePeriodNow(1, 1));
	}

	private void testShutdownNowSettlesQueuedDriversAndAllowsSameKeyReuse() throws Exception {
		Task.shutdownNow(200);
		var pool = Executors.newSingleThreadExecutor();
		var scheduler = Executors.newSingleThreadScheduledExecutor();
		Task.initThreadPool(pool, scheduler);
		var busy = new CountDownLatch(1);
		var release = new CountDownLatch(1);
		var oldRuns = new AtomicInteger();
		var cancellations = new AtomicInteger();
		var systemCancellations = new AtomicInteger();
		var originalQueue = Task.getOneByOne();
		var retainedQueue = new TaskOneByOneByKey2(1);
		var retainedRuns = new AtomicInteger();
		try {
			pool.execute(() -> {
				busy.countDown();
				try {
					release.await();
				} catch (InterruptedException e) {
					Thread.currentThread().interrupt();
				}
			});
			Assertions.assertTrue(busy.await(5, TimeUnit.SECONDS));
			TaskSpec.ofAction(oldRuns::incrementAndGet).onCancel(cancellations::incrementAndGet)
					.executeOneByOne(37, originalQueue);
			TaskSpec.ofAction(oldRuns::incrementAndGet).onCancel(systemCancellations::incrementAndGet)
					.executeOneByOne(37, Task.getSystemOneByOne());
			TaskSpec.ofAction(retainedRuns::incrementAndGet).executeOneByOne(37, retainedQueue);
			Task.shutdownNow(5_000);
			Assertions.assertEquals(0, oldRuns.get());
			Assertions.assertEquals(1, cancellations.get());
			Assertions.assertEquals(1, systemCancellations.get());
			Assertions.assertEquals(0, retainedRuns.get());
			Task.tryInitThreadPool();
			Assertions.assertSame(originalQueue, Task.getOneByOne());
			var resumed = new CountDownLatch(1);
			var systemResumed = new CountDownLatch(1);
			var retainedResumed = new CountDownLatch(1);
			TaskSpec.ofAction(resumed::countDown).executeOneByOne(37, originalQueue);
			TaskSpec.ofAction(systemResumed::countDown).executeOneByOne(37, Task.getSystemOneByOne());
			TaskSpec.ofAction(retainedResumed::countDown).executeOneByOne(37, retainedQueue);
			Assertions.assertTrue(resumed.await(5, TimeUnit.SECONDS), "同 key 必须在重建后恢复派发");
			Assertions.assertTrue(systemResumed.await(5, TimeUnit.SECONDS));
			Assertions.assertTrue(retainedResumed.await(5, TimeUnit.SECONDS));
			Assertions.assertEquals(0, oldRuns.get());
			Assertions.assertEquals(1, retainedRuns.get(), "Key2保留的旧任务必须在新提交时恢复运行");
		} finally {
			release.countDown();
			if (Task.getThreadPoolOrNull() == pool)
				Task.shutdownNow(200);
			pool.shutdownNow();
			scheduler.shutdownNow();
			Assertions.assertTrue(pool.awaitTermination(5, TimeUnit.SECONDS));
			Assertions.assertTrue(scheduler.awaitTermination(5, TimeUnit.SECONDS));
		}
	}

	private static void assertPoolsAvailable() {
		Assertions.assertNotNull(Task.getThreadPool());
		Assertions.assertSame(Task.getThreadPool(), Task.getThreadPoolOrNull());
		Assertions.assertNotNull(Task.getScheduledThreadPool());
		Assertions.assertNotNull(Task.getCriticalThreadPool());
		Assertions.assertNotNull(Task.getDbIoPool());
	}

	private static void assertThrowsIllegalState(String what, Runnable submit) {
		Assertions.assertThrows(IllegalStateException.class, submit::run, what);
	}
}
