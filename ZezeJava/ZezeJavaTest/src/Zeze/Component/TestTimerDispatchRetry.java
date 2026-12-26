package Zeze.Component;

import java.util.Arrays;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import Zeze.Transaction.Transaction;
import Zeze.Util.KeyedQueueRig;
import Zeze.Util.Task;
import Zeze.Util.TaskOneByOneByKey;
import Zeze.Util.TaskOneByOneQueue;
import Zeze.Util.TaskSpec;
import harness.Fast;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Isolated;
import static java.util.Objects.requireNonNull;
import static org.junit.jupiter.api.Assertions.*;

@Fast
@Isolated // 只替换全局队列的目标桶，退出时恢复。
public class TestTimerDispatchRetry {
	private static final String KEY = "timer.dispatch.retry";
	private static final String ID = "dispatch";
	private static final AtomicInteger calls = new AtomicInteger();

	public static class Handle implements TimerHandle {
		@Override
		public void onTimer(TimerContext context) {
			Transaction.whileCommit(calls::incrementAndGet);
		}
	}

	private static final class Bucket implements AutoCloseable {
		final AtomicBoolean reject = new AtomicBoolean();
		final LinkedBlockingQueue<Runnable> drivers = new LinkedBlockingQueue<>();
		final TaskOneByOneQueue[] buckets;
		final int index;
		final TaskOneByOneQueue original;

		Bucket() throws Exception {
			var field = TaskOneByOneByKey.class.getDeclaredField("concurrency");
			field.setAccessible(true);
			buckets = (TaskOneByOneQueue[])field.get(Task.getOneByOne());
			original = KeyedQueueRig.queueFor(KEY);
			assertEquals(0, original.size());
			index = Arrays.asList(buckets).indexOf(original);
			buckets[index] = new TaskOneByOneQueue(driver -> {
				if (reject.getAndSet(false))
					throw new RejectedExecutionException("busy");
				drivers.add(driver);
			});
		}

		Runnable take() throws InterruptedException {
			var driver = drivers.poll(5, TimeUnit.SECONDS);
			assertNotNull(driver, "被拒后应重新经原串行桶派发");
			return driver;
		}

		@Override
		public void close() {
			buckets[index] = original;
		}
	}

	@Test
	void firstDispatchRejectionRetriesAndContinuesPeriod() throws Exception {
		verifyRetry(false);
	}

	@Test
	void continuationRejectionRetriesAndContinuesPeriod() throws Exception {
		verifyRetry(true);
	}

	private static void verifyRetry(boolean continuation) throws Exception {
		calls.set(0);
		try (var env = new TimerTestEnv("TimerDispatchRetry"); var bucket = new Bucket()) {
			env.transaction(() -> {
				assertTrue(env.timer.scheduleNamed(ID, TimerSpec.ofDelay(60_000).period(60_000)
						.times(2).oneByOneKey(KEY), Handle.class));
				return 0;
			});
			if (continuation)
				TaskSpec.ofAction(() -> {}).executeOneByOne(KEY);
			bucket.reject.set(true);
			TimerTestEnv.firePending(requireNonNull(env.timer.timerFutures.get(ID)));
			if (continuation)
				assertThrows(RejectedExecutionException.class, bucket.take()::run);
			assertFalse(bucket.reject.get());
			var retry = bucket.take();
			assertEquals(0, calls.get());
			retry.run();
			assertEquals(1, calls.get());
			TimerTestEnv.firePending(requireNonNull(env.timer.timerFutures.get(ID)));
			bucket.take().run();
			assertEquals(2, calls.get());
			assertFalse(env.timer.timerFutures.containsKey(ID));
		}
	}

	@Test
	void replacementAndCancellationRetirePendingRetry() throws Exception {
		calls.set(0);
		try (var env = new TimerTestEnv("TimerDispatchReplacement"); var bucket = new Bucket()) {
			env.transaction(() -> {
				assertTrue(env.timer.scheduleNamed(ID, TimerTestEnv.pendingCron().oneByOneKey(KEY), Handle.class));
				return 0;
			});
			var first = requireNonNull(env.timer.timerFutures.get(ID));
			bucket.reject.set(true);
			TimerTestEnv.firePending(first);
			var retry = requireNonNull(env.timer.timerFutures.get(ID));
			assertNotSame(first, retry);
			env.transaction(() -> {
				assertTrue(env.timer.scheduleNamed(ID, TimerSpec.ofDelay(60_000).oneByOneKey(KEY), Handle.class));
				return 0;
			});
			assertTrue(retry.isCancelled());
			bucket.reject.set(true);
			TimerTestEnv.firePending(requireNonNull(env.timer.timerFutures.get(ID)));
			var nextRetry = requireNonNull(env.timer.timerFutures.get(ID));
			env.transaction(() -> {
				assertTrue(env.timer.cancel(ID));
				return 0;
			});
			assertTrue(nextRetry.isCancelled());
			assertFalse(env.timer.timerFutures.containsKey(ID));
			assertEquals(0, calls.get());
		}
	}
}
