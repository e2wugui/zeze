package Zeze.Util;

import java.nio.file.Path;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RunnableScheduledFuture;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import harness.Fast;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

@Fast
public class TestDaemonTimerRoundLifecycle {
	@Test
	public void bodyExceptionStillRenewsChain() throws Exception {
		runIsolated("body-failure");
	}

	@Test
	public void timeoutInitializationFailureStillSettlesRound() throws Exception {
		runIsolated("timeout-failure");
	}

	static void runIsolated(String scenario) throws Exception {
		// Task 的执行器是进程全局状态；子进程隔离，支持 @Fast 类级并行。
		var child = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
				"-DZezeCounter=null", "-Dzeze.test.env=off", "-cp", System.getProperty("java.class.path"),
				TestDaemonTimerRoundLifecycle.class.getName(), scenario).inheritIO().start();
		try {
			assertTrue(child.waitFor(scenario.equals("period") ? 30 : 40, TimeUnit.SECONDS), "child did not finish: " + scenario);
			assertEquals(0, child.exitValue(), scenario);
		} finally {
			child.destroyForcibly();
			assertTrue(child.waitFor(5, TimeUnit.SECONDS), "child still running");
		}
	}

	public static void main(String[] args) throws Exception {
		var scheduler = new RoundScheduler();
		Task.initThreadPool(Executors.newSingleThreadExecutor(r -> new Thread(r, "round-worker")), scheduler);
		try {
			switch (args[0]) {
				case "period" -> verifyPeriod(scheduler);
				case "body-failure" -> verifyBodyFailure();
				case "timeout-failure" -> verifyTimeoutFailure();
				default -> throw new AssertionError(args[0]);
			}
		} finally {
			Task.shutdownNow(10_000);
		}
	}

	// 仅接管独立 JVM 中本场景的单次排期，保留真实 Task 工作线程与取消语义。
	private static final class RoundScheduler extends ScheduledThreadPoolExecutor {
		private record Tick(long delayMs, RunnableScheduledFuture<?> task) {}
		private final LinkedBlockingQueue<Tick> pending = new LinkedBlockingQueue<>();
		private volatile boolean controlled;

		RoundScheduler() {
			super(1, r -> new Thread(r, "round-scheduler"));
		}

		@Override
		public ScheduledFuture<?> schedule(Runnable command, long delay, TimeUnit unit) {
			if (!controlled)
				return super.schedule(command, delay, unit);
			var task = (RunnableScheduledFuture<?>)super.schedule(command, 1, TimeUnit.DAYS);
			pending.add(new Tick(unit.toMillis(delay), task));
			return task;
		}

		Tick next(long expectedMs) throws InterruptedException {
			var tick = pending.poll(5, TimeUnit.SECONDS);
			assertNotNull(tick, "missing renewal");
			assertEquals(expectedMs, tick.delayMs());
			return tick;
		}
	}

	private static void verifyPeriod(RoundScheduler scheduler) throws InterruptedException {
		var runs = new AtomicInteger();
		var daemon = new DaemonTimer("period", 4000, runs::incrementAndGet);
		scheduler.controlled = true;
		try {
			daemon.start();
			var first = scheduler.next(4000);
			daemon.setPeriodMs(100);
			assertFalse(first.task().isCancelled(), "pending tick must not be rescheduled");
			first.task().run();
			scheduler.next(100).task().run();
			var pending = scheduler.next(100);
			assertEquals(2, runs.get());
			daemon.stop();
			assertTrue(pending.task().isCancelled());
		} finally {
			scheduler.controlled = false;
			daemon.stop();
		}
	}

	private static void verifyBodyFailure() throws Exception {
		var first = new AtomicBoolean(true);
		var renewed = new CountDownLatch(1);
		var daemon = new DaemonTimer("round.body.failure", 10, () -> {
			if (first.getAndSet(false))
				throw new IllegalStateException("expected first round body failure");
			renewed.countDown();
		});
		try {
			daemon.start();
			assertTrue(renewed.await(10, TimeUnit.SECONDS), "failed round must settle inFlight and renew the chain");
		} finally {
			daemon.stop();
		}
	}

	private static void verifyTimeoutFailure() throws Exception {
		long invalid = TimeUnit.DAYS.toMillis(366);
		assertThrows(IllegalArgumentException.class, () -> TimeoutDiagnosable.create(invalid));
		verifySingleRound(10_000, 1);
		verifySingleRound(invalid, 0);
	}

	private static void verifySingleRound(long timeout, int expectedRuns) throws Exception {
		var delays = new AtomicInteger();
		var runs = new AtomicInteger();
		var daemon = new DaemonTimer("round.timeout.failure", () -> delays.incrementAndGet() == 1 ? 10 : 0,
				timeout, runs::incrementAndGet);
		try {
			daemon.start();
			await(daemon::isShutdown);
			assertFalse(daemon.isBusy(), "round must settle inFlight");
			assertEquals(2, delays.get(), "round must request renewal");
			assertEquals(expectedRuns, runs.get(), "timeoutMs=" + timeout);
		} finally {
			daemon.stop();
		}
	}

	private static void await(BooleanSupplier condition) throws InterruptedException {
		long start = System.nanoTime();
		while (!condition.getAsBoolean()) {
			assertTrue(System.nanoTime() - start < TimeUnit.SECONDS.toNanos(10), "condition did not become true");
			Thread.sleep(1);
		}
	}
}
