package Zeze.Util;

import harness.Fast;
import java.util.ArrayDeque;
import java.util.List;
import java.util.concurrent.Executor;
import java.util.ArrayList;
import Zeze.Transaction.DispatchMode;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

@Fast
public class TestKeyedQueueExecutorErrorRecovery {
	private static final class ControlledExecutor implements Executor {
		final ArrayDeque<Runnable> accepted = new ArrayDeque<>();
		boolean fail;
		@Override
		public void execute(Runnable command) {
			if (fail)
				throw new AssertionError("dispatch failed before start");
			accepted.addLast(command);
		}
		void drain() {
			for (Runnable command; (command = accepted.pollFirst()) != null; )
				command.run();
		}
	}

	@Test
	public void errorBeforeStartReturnsClaimAndPreservesTask() {
		var executor = new ControlledExecutor();
		var queue = new TaskOneByOneByKey2(1, executor);
		var runs = new ArrayList<String>();
		executor.fail = true;
		assertThrows(AssertionError.class, () -> TaskSpec.ofAction(() -> runs.add("old")).executeOneByOne(0, queue));
		assertTrue(runs.isEmpty());
		executor.fail = false;
		TaskSpec.ofAction(() -> runs.add("new")).executeOneByOne(0, queue);
		executor.drain();
		assertEquals(List.of("old", "new"), runs);
	}

	@Test
	public void barrierFollowupErrorReturnsEveryBucketClaim() {
		var executor = new ControlledExecutor();
		var queue = new TaskOneByOneByKey2(2, executor);
		queue.executeCyclicBarrier(List.of(0, 1), "fail-followup", () -> executor.fail = true, DispatchMode.Normal);
		var runs = List.of(new ArrayList<String>(), new ArrayList<String>());
		for (int key = 0; key < 2; key++) {
			var bucket = runs.get(key);
			TaskSpec.ofAction(() -> bucket.add("old")).dispatchMode(DispatchMode.Critical).executeOneByOne(key, queue);
		}
		executor.accepted.removeFirst().run();
		assertThrows(AssertionError.class, executor.accepted.removeFirst()::run);
		executor.fail = false;
		for (int key = 0; key < 2; key++) {
			var bucket = runs.get(key);
			assertTrue(bucket.isEmpty());
			TaskSpec.ofAction(() -> bucket.add("new")).executeOneByOne(key, queue);
		}
		executor.drain();
		assertEquals(List.of(List.of("old", "new"), List.of("old", "new")), runs);
	}

	@Test
	public void errorAfterInlineExecutionDoesNotRunTaskTwice() {
		var queue = new TaskOneByOneByKey2(1, command -> {
			command.run();
			throw new AssertionError("after execution");
		});
		var runs = new ArrayList<Integer>();
		for (int i = 0; i < 2; i++) {
			int id = i;
			assertThrows(AssertionError.class, () -> TaskSpec.ofAction(() -> runs.add(id)).executeOneByOne(0, queue));
		}
		assertEquals(List.of(0, 1), runs);
	}
}
