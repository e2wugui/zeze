package Zeze.Util;

import java.util.concurrent.CountDownLatch;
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
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Isolated;

/**
 * Task.shutdown/shutdownNow 的幂等与空安全（对应 review FND-U0-6）：
 * 池未初始化或已停机（三静态池字段为 null）时重复停机不得抛 NPE；
 * 停机后的提交/调度路径抛明确 IllegalStateException 而非裸 NPE。
 *
 * Task 的三个池是静态字段，同 JVM 的其他测试可能已初始化。
 * 本类会真实关闭全局池，必须 @Isolated 独占运行（gradle test 为类级并发），
 * 并在 AfterEach 用 tryInitThreadPool 重建（幂等：已初始化时保留现有池），避免污染后续测试类。
 */
@Fast
@Isolated
public class TestTaskShutdown {

	@BeforeEach
	public void before() {
		// 统一起始状态：池已初始化，使第一个 shutdown 走正常停机路径
		Task.tryInitThreadPool();
	}

	@AfterEach
	public void after() {
		// 恢复全局池供后续测试使用。
		Task.tryInitThreadPool();
	}

	@Test
	public void testRebuiltSchedulerResumesGlobalClockSampling() throws Exception {
		Assertions.assertTrue(GlobalTimer.getCurrentMillis() > 0);
		shutdownIgnoringTerminationTimeout(true);
		var sampled = new CountDownLatch(1);
		var pool = Executors.newSingleThreadExecutor();
		var scheduler = new ScheduledThreadPoolExecutor(1) {
			@Override
			public ScheduledFuture<?> scheduleAtFixedRate(Runnable command, long initialDelay, long period,
														 TimeUnit unit) {
				return super.scheduleAtFixedRate(() -> {
					command.run();
					sampled.countDown();
				}, initialDelay, period, unit);
			}
		};
		try {
			Assertions.assertTrue(Task.tryInitThreadPool((Config)null, pool, scheduler));
			Assertions.assertTrue(sampled.await(5, TimeUnit.SECONDS));
			Assertions.assertTrue(Math.abs(System.currentTimeMillis() - GlobalTimer.getCurrentMillis()) < 2_000);
		} finally {
			if (Task.getThreadPoolOrNull() == pool)
				shutdownIgnoringTerminationTimeout(true);
			scheduler.shutdownNow();
			pool.shutdownNow();
		}
	}

	@Test
	public void testShutdownIdempotentWhenPoolsNull() throws Exception {
		assertPoolsAvailable();
		// 第一次：正常停机，三池关闭并置 null。全套件环境下其他测试遗留的周期/长任务可能令
		// 终止等待超时——shutdownPools 先置 null 再等待，超时不妨碍本用例验证的幂等语义。
		shutdownIgnoringTerminationTimeout(false);
		Assertions.assertNull(Task.getThreadPoolOrNull());
		Assertions.assertThrows(NullPointerException.class, Task::getThreadPool);
		Assertions.assertThrows(NullPointerException.class, Task::getScheduledThreadPool);
		Assertions.assertThrows(NullPointerException.class, Task::getCriticalThreadPool);
		Assertions.assertThrows(NullPointerException.class, Task::getDbIoPool);
		// 此后三池为 null（等价于"从未初始化"和"已停机"两种状态），重复停机必须幂等（原来此处 NPE）
		shutdownIgnoringTerminationTimeout(false);
		shutdownIgnoringTerminationTimeout(true);
		shutdownIgnoringTerminationTimeout(true);
		Task.tryInitThreadPool();
		assertPoolsAvailable();
	}

	@Test
	public void testSubmitAfterShutdownThrowsIllegalState() throws Exception {
		shutdownIgnoringTerminationTimeout(false); // 前置：进入停机后状态（三池 null，与终止等待结果无关）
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

	@Test
	public void testShutdownNowSettlesQueuedDriversAndAllowsSameKeyReuse() throws Exception {
		shutdownIgnoringTerminationTimeout(true);
		var pool = Executors.newSingleThreadExecutor();
		var scheduler = Executors.newSingleThreadScheduledExecutor();
		Task.initThreadPool(pool, scheduler);
		var busy = new CountDownLatch(1);
		var release = new CountDownLatch(1);
		var oldRuns = new AtomicInteger();
		var cancellations = new AtomicInteger();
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
			TaskSpec.ofAction(oldRuns::incrementAndGet).onCancel(cancellations::incrementAndGet)
					.executeOneByOne(37, Task.getSystemOneByOne());
			TaskSpec.ofAction(retainedRuns::incrementAndGet).executeOneByOne(37, retainedQueue);
			Task.shutdownNow(5_000);
			Assertions.assertEquals(0, oldRuns.get());
			Assertions.assertEquals(2, cancellations.get());
			Assertions.assertEquals(0, retainedRuns.get());
			Task.tryInitThreadPool();
			Assertions.assertSame(originalQueue, Task.getOneByOne());
			var resumed = new CountDownLatch(3);
			TaskSpec.ofAction(resumed::countDown).executeOneByOne(37, originalQueue);
			TaskSpec.ofAction(resumed::countDown).executeOneByOne(37, Task.getSystemOneByOne());
			TaskSpec.ofAction(resumed::countDown).executeOneByOne(37, retainedQueue);
			Assertions.assertTrue(resumed.await(5, TimeUnit.SECONDS), "同 key 必须在重建后恢复派发");
			Assertions.assertEquals(1, retainedRuns.get(), "Key2保留的旧任务必须在新提交时恢复运行");
		} finally {
			release.countDown();
			if (Task.getThreadPoolOrNull() == pool)
				shutdownIgnoringTerminationTimeout(true);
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

	// 停机并忽略终止等待超时：静态池字段在等待前已置 null（shutdownPools 先置 null 再关池），
	// 用例验证的"null 池幂等/提交报错"不依赖池内遗留任务全部结束。
	// 终止等待只用200ms：全套件环境下其他测试类遗留的周期任务可能永远等不完，
	// 长等待只会把全局池null的窗口拉长（10s时混跑会话中AchillesHeelDaemon等后台线程在窗口内
	// schedule抛异常，曾被兜底catch halt整个JVM）——窗口越短，撞上还在跑的后台线程概率越低。
	private static void shutdownIgnoringTerminationTimeout(boolean now) throws InterruptedException {
		try {
			if (now)
				Task.shutdownNow(200);
			else
				Task.shutdown(200);
		} catch (java.util.concurrent.TimeoutException expected) {
			// 全套件环境下其他测试类遗留的周期任务可能令终止等待超时，忽略。
		}
	}

	private static void assertThrowsIllegalState(String what, Runnable submit) {
		var ex = Assertions.assertThrows(IllegalStateException.class, submit::run);
		Assertions.assertTrue(ex.getMessage().contains("not initialized"),
				what + ": unexpected message: " + ex.getMessage());
	}
}
