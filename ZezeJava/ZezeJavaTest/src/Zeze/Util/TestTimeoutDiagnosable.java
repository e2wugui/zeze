package Zeze.Util;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.FutureTask;
import java.util.concurrent.locks.LockSupport;
import Zeze.Transaction.DispatchMode;
import harness.Fast;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

/**
 * 任务看门狗（TimeoutDiagnosable，经 TimeoutManager 秒桶轮子派发）的行为契约：
 * 1. 非critical超时任务在超时+秒桶量化窗口（timeout ~ timeout+1s，另加派发开销）内被打断；
 * 2. 任务结束（close）清除残留中断标志，不毒化池线程上的下一个任务；
 * 3. critical 任务不注册看门狗（create 返回 null），超时不打断。
 * <p>
 * 取代旧 ThreadDiagnosable 扫描线程机制及 TestThreadDiagnosable/TestCriticalExempt。
 * 注意：create 在 Reflect.inDebugMode 下返回 null（调试器豁免），本类断言假设非调试运行（gradle 车道）。
 */
@Fast
public class TestTimeoutDiagnosable {

	private static void runWorker(Runnable body) throws Exception {
		var result = new FutureTask<Void>(body, null);
		var worker = new Thread(result, "watchdog-worker");
		worker.setDaemon(true);
		worker.setPriority(Thread.NORM_PRIORITY);
		worker.start();
		try {
			result.get(10, TimeUnit.SECONDS);
		} finally {
			worker.interrupt();
			worker.join(1_000);
			Assertions.assertFalse(worker.isAlive());
		}
	}

	private static void awaitInterrupt() {
		long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
		while (!Thread.currentThread().isInterrupted()) {
			long remaining = deadline - System.nanoTime();
			Assertions.assertTrue(remaining > 0, "watchdog did not interrupt the worker");
			LockSupport.parkNanos(remaining);
		}
	}

	@Test
	public void testNonCriticalInterrupted() throws Exception {
		Task.tryInitThreadPool();
		runWorker(() -> {
			try (var watchdog = TimeoutDiagnosable.create(200, false)) {
				Assertions.assertNotNull(watchdog);
				Assertions.assertThrows(InterruptedException.class, () -> new CountDownLatch(1).await(3, TimeUnit.SECONDS));
			}
		});
	}

	@Test
	public void testCriticalExemptNotInterrupted() throws Exception {
		Task.tryInitThreadPool();
		runWorker(() -> {
			try (var watchdog = TimeoutDiagnosable.create(200, true)) {
				Assertions.assertNull(watchdog);
				// Keep the exempt worker alive until a normal worker reaches the same deadline.
				try {
					runWorker(TestTimeoutDiagnosable::checkInterruptCleared);
				} catch (Exception e) {
					throw new AssertionError(e);
				}
				Assertions.assertFalse(Thread.currentThread().isInterrupted());
			}
		});
	}

	private static void checkInterruptCleared() {
		try (var watchdog = TimeoutDiagnosable.create(200)) {
			Assertions.assertNotNull(watchdog);
			awaitInterrupt();
		}
		Assertions.assertFalse(Thread.currentThread().isInterrupted(), "close must clear the watchdog interrupt");
	}

	@Test
	public void testCloseClearsInterruptFlag() throws Exception {
		Task.tryInitThreadPool();
		runWorker(TestTimeoutDiagnosable::checkInterruptCleared);
	}

	@Test
	public void testDispatchedCriticalExemptAndNormalInterrupted() throws Exception {
		Task.tryInitThreadPool();
		var entered = new CountDownLatch(2);
		var release = new CountDownLatch(1);
		var criticalSubmit = new CompletableFuture<Boolean>();
		var criticalRun = new CompletableFuture<Boolean>();
		var normalSubmit = new CompletableFuture<Boolean>();
		var normalRun = new CompletableFuture<Boolean>();
		try {
			var criticalFuture = TaskSpec.ofAction(() -> observe(entered, release, criticalSubmit))
					.dispatchMode(DispatchMode.Critical).timeout(200).submitNow();
			TaskSpec.ofAction(() -> observe(entered, release, criticalRun))
					.dispatchMode(DispatchMode.Critical).timeout(200).runNow();
			Assertions.assertTrue(entered.await(3, TimeUnit.SECONDS), "critical tasks must be running");
			var normalFuture = TaskSpec.ofAction(() -> observe(entered, release, normalSubmit))
					.dispatchMode(DispatchMode.Normal).timeout(200).submitNow();
			TaskSpec.ofAction(() -> observe(entered, release, normalRun))
					.dispatchMode(DispatchMode.Normal).timeout(200).runNow();
			Assertions.assertTrue(normalSubmit.get(3, TimeUnit.SECONDS), "normal submit must be interrupted");
			Assertions.assertTrue(normalRun.get(3, TimeUnit.SECONDS), "normal run must be interrupted");
			release.countDown();
			Assertions.assertFalse(criticalSubmit.get(3, TimeUnit.SECONDS), "critical submit interrupted");
			Assertions.assertFalse(criticalRun.get(3, TimeUnit.SECONDS), "critical run interrupted");
			criticalFuture.get(10, TimeUnit.SECONDS);
			normalFuture.get(10, TimeUnit.SECONDS);
		} finally {
			release.countDown();
		}
	}

	private static void observe(CountDownLatch entered, CountDownLatch release, CompletableFuture<Boolean> result) {
		entered.countDown();
		try {
			if (!release.await(10, TimeUnit.SECONDS))
				result.completeExceptionally(new AssertionError("release timed out"));
			else
				result.complete(false);
		} catch (InterruptedException e) {
			result.complete(true);
		}
	}
}
