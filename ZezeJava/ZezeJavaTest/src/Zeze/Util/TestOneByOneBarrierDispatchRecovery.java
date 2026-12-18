package Zeze.Util;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicInteger;
import Zeze.Transaction.DispatchMode;
import harness.Fast;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

@Fast
public class TestOneByOneBarrierDispatchRecovery {
	private static final class ControlledExecutor implements Executor {
		final ArrayDeque<Runnable> accepted = new ArrayDeque<>();
		boolean reject;

		@Override
		public void execute(Runnable command) {
			if (reject)
				throw new RejectedExecutionException("barrier follow-up rejected");
			accepted.addLast(command);
		}

		void drain() {
			for (Runnable command; (command = accepted.pollFirst()) != null; )
				command.run();
		}
	}

	@Test
	public void queueBarrierSettlesEveryBucketAfterFirstDispatchRejection() {
		var executor = new ControlledExecutor();
		var queue = new TaskOneByOneByKey(2, executor);
		queue.executeCyclicBarrier(new ArrayList<>(List.of(0, 1)), "reject-next",
				() -> executor.reject = true, null, DispatchMode.Normal);
		var cancellations = new int[2];
		var runs = new AtomicInteger();
		for (int key = 0; key < 2; key++) {
			int bucket = key;
			TaskSpec.ofAction(runs::incrementAndGet).dispatchMode(DispatchMode.Critical)
					.onCancel(() -> cancellations[bucket]++).executeOneByOne(key, queue);
		}
		assertEquals(2, executor.accepted.size());
		executor.accepted.removeFirst().run();
		assertThrows(RejectedExecutionException.class, executor.accepted.removeFirst()::run);
		assertEquals(0, runs.get());
		org.junit.jupiter.api.Assertions.assertArrayEquals(new int[]{1, 1}, cancellations, "首桶失败不能跳过另一桶的补偿");
		assertEquals(0, queue.getQueueSize(0));
		assertEquals(0, queue.getQueueSize(1));
	}

	@Test
	public void key2BarrierReturnsEveryClaimAfterFirstDispatchRejection() {
		var executor = new ControlledExecutor();
		var queue = new TaskOneByOneByKey2(2, executor);
		queue.executeCyclicBarrier(List.of(0, 1), "reject-next",
				() -> executor.reject = true, DispatchMode.Normal);
		var runs = List.of(new ArrayList<String>(), new ArrayList<String>());
		for (int key = 0; key < 2; key++) {
			var bucket = runs.get(key);
			TaskSpec.ofAction(() -> bucket.add("old")).dispatchMode(DispatchMode.Critical).executeOneByOne(key, queue);
		}
		assertEquals(2, executor.accepted.size());
		executor.accepted.removeFirst().run();
		assertThrows(RejectedExecutionException.class, executor.accepted.removeFirst()::run);
		executor.reject = false;
		for (int key = 0; key < 2; key++) {
			var bucket = runs.get(key);
			TaskSpec.ofAction(() -> bucket.add("new")).executeOneByOne(key, queue);
		}
		executor.drain();
		assertEquals(List.of(List.of("old", "new"), List.of("old", "new")), runs);
		assertEquals(0, queue.getQueueSize(0));
		assertEquals(0, queue.getQueueSize(1));
	}
}
