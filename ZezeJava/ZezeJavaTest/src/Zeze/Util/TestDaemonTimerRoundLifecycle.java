package Zeze.Util;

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
@harness.ForkedJvm(timeoutSeconds = 110)
public class TestDaemonTimerRoundLifecycle {
	@Test
	public void periodAndFailuresSettleEachRound() {
		assertAll(() -> withScheduler(TestDaemonTimerRoundLifecycle::verifyPeriod),
				() -> withScheduler(ignored -> verifyBodyFailure()),
				() -> withScheduler(ignored -> verifyTimeoutFailure()));
	}

	private static void withScheduler(Action1<RoundScheduler> check) throws Exception {
		assertNull(Task.getThreadPoolOrNull());
		var scheduler = new RoundScheduler();
		Task.initThreadPool(Executors.newSingleThreadExecutor(r -> new Thread(r, "round-worker")), scheduler);
		try {
			check.run(scheduler);
		} finally {
			Task.shutdownNow(10_000);
			assertTrue(scheduler.isTerminated());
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
