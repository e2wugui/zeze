package Zeze.Component;

import static java.util.Objects.requireNonNull;

import org.jspecify.annotations.Nullable;

import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import Zeze.Transaction.Transaction;
import harness.Fast;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Isolated;

@Fast
@Isolated
public class TestCronTimerCallbackContext {
	private record Snapshot(String timerId, long happenTimes, long expectedTime, long nextTime) {
	}

	private static final ConcurrentLinkedQueue<Snapshot> Callbacks = new ConcurrentLinkedQueue<>();
	private static volatile @Nullable CountDownLatch fired;

	public static class RecordingHandle implements TimerHandle {
		@Override
		public void onTimer(TimerContext context) {
			var snapshot = new Snapshot(context.timerId, context.happenTimes, context.expectedTimeMills,
					context.nextExpectedTimeMills);
			Transaction.whileCommit(() -> {
				Callbacks.add(snapshot);
				requireNonNull(fired).countDown();
			});
		}
	}

	@Test
	public void oneShotCronCallbackReportsItsFirstOccurrenceAndExpectedTime() throws Exception {
		assertCallbackContext(1);
	}

	@Test
	public void finalCronCallbackReportsItsOwnOccurrenceAndExpectedTime() throws Exception {
		assertCallbackContext(2);
	}

	private static void assertCallbackContext(int times) throws Exception {
		Callbacks.clear();
		fired = new CountDownLatch(times);
		try (var env = new TimerTestEnv("TestCronTimerCallbackContext")) {
			var timerId = "cron-" + env.app.getConfig().getServerId();
			var first = new Zeze.Util.OutLong();
			env.transaction(() -> {
				Assertions.assertTrue(env.timer.scheduleNamed(timerId, TimerSpec.ofCron("* * * * * ?").times(times),
						RecordingHandle.class));
				first.value = requireNonNull(env.timer.getTimer(timerId))
						.getTimerObj_Zeze_Builtin_Timer_BCronTimer().getNextExpectedTime();
				return 0L;
			});
			Assertions.assertTrue(requireNonNull(fired).await(5, TimeUnit.SECONDS), "all configured callbacks must execute");
			var callbacks = Callbacks.toArray(Snapshot[]::new);
			Assertions.assertEquals(times, callbacks.length);
			for (int i = 0; i < callbacks.length; ++i) {
				Assertions.assertEquals(timerId, callbacks[i].timerId());
				Assertions.assertEquals(i == 0 ? first.value : callbacks[i - 1].nextTime(), callbacks[i].expectedTime());
				Assertions.assertEquals(i + 1L, callbacks[i].happenTimes(),
						"each callback, including the final one, must report its current occurrence");
				Assertions.assertTrue(callbacks[i].expectedTime() > 0, "each callback must have an expected time");
				if (i > 0)
					Assertions.assertTrue(callbacks[i].expectedTime() > callbacks[i - 1].expectedTime(),
							"the final callback must report its own scheduled time");
			}
		}
	}
}
