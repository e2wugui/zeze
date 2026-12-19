package Zeze.Component;

import static java.util.Objects.requireNonNull;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import Zeze.Application;
import Zeze.Transaction.Procedure;
import Zeze.Transaction.Transaction;
import Zeze.Util.FuncLong;
import Zeze.Util.Task;
import Zeze.Util.TaskSpec;
import harness.Fast;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Isolated;

@Fast
@Isolated
public class TestTimerFailedFireNamedReplacement {
	private static volatile @Nullable CountDownLatch replacementFired;
	private static volatile boolean constructionAttempted;
	private static final String TIMER_ID = "failed-fire-replacement";

	public static class BrokenHandle implements TimerHandle {
		public BrokenHandle() {
			constructionAttempted = true;
			throw new IllegalStateException("Handler construction failed after registration");
		}

		@Override
		public void onTimer(TimerContext context) {
			Assertions.fail("Broken handler must not execute");
		}
	}

	public static class ReplacementHandle implements TimerHandle {
		@Override
		public void onTimer(TimerContext context) {
			Transaction.whileCommit(requireNonNull(replacementFired)::countDown);
		}
	}

	/** Pauses the separate cleanup at its cancellation entry, after the failed fire has ended. */
	private static final class CleanupGateTimer extends Timer {
		volatile boolean cleanupReleased;
		final CountDownLatch cleanupEntered = new CountDownLatch(1);
		final CountDownLatch releaseCleanup = new CountDownLatch(1);

		CleanupGateTimer(Application app) {
			super(new TakeoverTestEnv.TestAppBase(app));
		}

		@Override
		public boolean cancel(@Nullable String timerId) {
			if (constructionAttempted && TIMER_ID.equals(timerId) && cleanupEntered.getCount() != 0) {
				cleanupEntered.countDown();
				try {
					cleanupReleased = releaseCleanup.await(10, TimeUnit.SECONDS);
				} catch (InterruptedException e) {
					Thread.currentThread().interrupt();
					throw new IllegalStateException(e);
				}
			}
			return super.cancel(timerId);
		}
	}

	@Test
	public void replacementSurvivesCleanupOfFailedSimpleFire() throws Exception {
		assertReplacementSurvives(false);
	}

	@Test
	public void replacementSurvivesCleanupOfFailedCronFire() throws Exception {
		assertReplacementSurvives(true);
	}

	private static void assertReplacementSurvives(boolean cron) throws Exception {
		Task.tryInitThreadPool();
		replacementFired = new CountDownLatch(1);
		var conf = TakeoverTestEnv.newConf("off", 600_000, 600_000);
		var app = new Application("TestTimerFailedFireNamedReplacement" + conf.getServerId(), conf);
		var timer = new CleanupGateTimer(app);
		try {
			app.start();
			timer.loadCustomClassAnd();
			timer.start();
			constructionAttempted = false;
			var timerId = TIMER_ID;
			var queueKey = "failed-fire-replacement-" + conf.getServerId();
			TimerSpec original = cron
					? TimerTestEnv.pendingCron().times(1).oneByOneKey(queueKey)
					: TimerSpec.ofDelay(0).times(1).oneByOneKey(queueKey);
			transaction(app, () -> {
				// Registration verifies that the default constructor exists without instantiating it.
				Assertions.assertTrue(timer.scheduleNamed(timerId, original, BrokenHandle.class));
				return 0L;
			});
			if (cron)
				TimerTestEnv.firePending(timer.timerFutures.get(timerId));
			Assertions.assertTrue(timer.cleanupEntered.await(5, TimeUnit.SECONDS),
					"failed fire must reach its separate cleanup transaction");

			transaction(app, () -> {
				Assertions.assertTrue(timer.scheduleNamed(timerId,
						TimerSpec.ofDelay(0).period(60_000).times(2).oneByOneKey(queueKey),
						ReplacementHandle.class));
				return 0L;
			});
			var oldFireFinished = new CountDownLatch(1);
			TaskSpec.ofAction(oldFireFinished::countDown).executeOneByOne(queueKey);
			timer.releaseCleanup.countDown();
			Assertions.assertTrue(oldFireFinished.await(5, TimeUnit.SECONDS), "old cleanup must finish");
			Assertions.assertTrue(timer.cleanupReleased, "old cleanup timed out or was interrupted");

			transaction(app, () -> {
				Assertions.assertNotNull(timer.getTimerIndex(timerId),
						"cleanup of the failed registration must preserve the replacement");
				Assertions.assertEquals(ReplacementHandle.class.getName(), requireNonNull(timer.getTimer(timerId)).getHandleName());
				return 0L;
			});
			Assertions.assertTrue(requireNonNull(replacementFired).await(5, TimeUnit.SECONDS),
					"replacement must execute its own callback");
		} finally {
			timer.releaseCleanup.countDown();
			try {
				timer.stop();
			} finally {
				app.stop();
			}
		}
	}

	private static void transaction(Application app, FuncLong action) {
		Assertions.assertEquals(Procedure.Success,
				app.newProcedure(action, "TestTimerFailedFireNamedReplacement.transaction").call());
	}
}
