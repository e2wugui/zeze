package Benchmark;

import harness.Bench;
import java.util.ArrayList;
import java.util.concurrent.ConcurrentSkipListSet;
import java.util.concurrent.CountDownLatch;
import java.util.SplittableRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import static org.junit.jupiter.api.Assertions.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import Zeze.Transaction.DispatchMode;
import Zeze.Util.Task;
import Zeze.Util.TaskOneByOneByKey;
import Zeze.Util.TaskSpec;
import Zeze.Util.TaskOneByOneByKey2;
import org.junit.jupiter.api.Test;

@Bench
public class BenchTaskOneByOne {
	public final static int TaskCount = 500_0000;

	private final AtomicLong counter = new AtomicLong();

	@Test
	public void testBenchmark() throws InterruptedException {
		Task.tryInitThreadPool();
		var oo = new TaskOneByOneByKey();
		var b = new Zeze.Util.Benchmark();
		for (int i = 0; i < TaskCount; ++i) {
			TaskSpec.ofAction(counter::incrementAndGet).executeOneByOne(1, oo);
		}
		var done = new CountDownLatch(1);
		TaskSpec.ofAction(done::countDown).executeOneByOne(1, oo);
		assertTrue(done.await(240, TimeUnit.SECONDS), () -> "completed=" + counter.get());
		assertEquals(TaskCount, counter.get());
		b.report("BenchTaskOneByOne.testBenchmark", TaskCount);
	}

	@Test
	public void testBenchmark2() throws InterruptedException {
		Task.tryInitThreadPool();
		var oo = new TaskOneByOneByKey2();
		var b = new Zeze.Util.Benchmark();
		for (int i = 0; i < TaskCount; ++i) {
			TaskSpec.ofAction(counter::incrementAndGet).executeOneByOne(1, oo);
		}
		var done = new CountDownLatch(1);
		TaskSpec.ofAction(done::countDown).executeOneByOne(1, oo);
		assertTrue(done.await(240, TimeUnit.SECONDS), () -> "completed=" + counter.get());
		assertEquals(TaskCount, counter.get());
		b.report("BenchTaskOneByOne.testBenchmark2", TaskCount);
	}

	private static final int exeCount = 1_0000;
	private static final int keyCount = 20;
	private static final int roleCount = 1000;
	private static final int concurrency = 20;
	private final ConcurrentSkipListSet<Integer> taskIds = new ConcurrentSkipListSet<>();

	private final AtomicReference<Throwable> failure = new AtomicReference<>();

	private void complete(int taskId, CountDownLatch remaining, Runnable submitNext) {
		try {
			if (!taskIds.remove(taskId))
				throw new AssertionError("duplicate barrier " + taskId);
			submitNext.run();
			remaining.countDown();
		} catch (Throwable e) {
			failure.compareAndSet(null, e);
			while (remaining.getCount() > 0)
				remaining.countDown();
		}
	}

	private void runCyclicBarrier(TaskOneByOneByKey oo, AtomicInteger taskCounter, CountDownLatch taskAwaiter) {
		int taskId = taskCounter.incrementAndGet();
		if (taskId > exeCount)
			return;
		var rand = new SplittableRandom(taskId);
		var roleIds = new ArrayList<Long>(keyCount);
		for (int i = 0; i < keyCount; i++)
			roleIds.add((long)rand.nextInt(roleCount));
		taskIds.add(taskId);
		oo.executeCyclicBarrier(roleIds, "B-" + taskId,
				() -> complete(taskId, taskAwaiter, () -> runCyclicBarrier(oo, taskCounter, taskAwaiter)),
				null, DispatchMode.Normal);
	}

	@Test
	public void testCyclicBarrier() throws InterruptedException {
		Task.tryInitThreadPool();
		var oo = new TaskOneByOneByKey();
		var b = new Zeze.Util.Benchmark();
		var taskCounter = new AtomicInteger();
		var taskAwaiter = new CountDownLatch(exeCount);
		for (int i = 0; i < concurrency; i++)
			runCyclicBarrier(oo, taskCounter, taskAwaiter);
		var f = TaskSpec.ofAction(() -> {
			System.out.println("taskIds: " + taskIds);
			System.out.println("dump:\n" + oo);
		}).scheduleNow(60_000);
		try {
			assertTrue(taskAwaiter.await(240, TimeUnit.SECONDS), () -> "pending=" + taskIds);
			if (failure.get() != null)
				throw new AssertionError("barrier callback failed", failure.get());
			assertTrue(taskIds.isEmpty(), () -> "pending=" + taskIds);
			assertEquals(exeCount + concurrency, taskCounter.get());
		} finally {
			f.cancel(false);
		}
		b.report("BenchTaskOneByOne.testCyclicBarrier", exeCount);
	}

	private void runCyclicBarrier(TaskOneByOneByKey2 oo, AtomicInteger taskCounter, CountDownLatch taskAwaiter) {
		int taskId = taskCounter.incrementAndGet();
		if (taskId > exeCount)
			return;
		var rand = new SplittableRandom(taskId);
		var roleIds = new ArrayList<Long>(keyCount);
		for (int i = 0; i < keyCount; i++)
			roleIds.add((long)rand.nextInt(roleCount));
		taskIds.add(taskId);
		oo.executeCyclicBarrier(roleIds, "B-" + taskId,
				() -> complete(taskId, taskAwaiter, () -> runCyclicBarrier(oo, taskCounter, taskAwaiter)),
				DispatchMode.Normal);
	}

	@Test
	public void testCyclicBarrier2() throws InterruptedException {
		Task.tryInitThreadPool();
		var oo = new TaskOneByOneByKey2();
		var b = new Zeze.Util.Benchmark();
		var taskCounter = new AtomicInteger();
		var taskAwaiter = new CountDownLatch(exeCount);
		for (int i = 0; i < concurrency; i++)
			runCyclicBarrier(oo, taskCounter, taskAwaiter);
		var f = TaskSpec.ofAction(() -> {
			System.out.println("taskIds: " + taskIds);
			System.out.println("dump:\n" + oo);
		}).scheduleNow(60_000);
		try {
			assertTrue(taskAwaiter.await(240, TimeUnit.SECONDS), () -> "pending=" + taskIds);
			if (failure.get() != null)
				throw new AssertionError("barrier callback failed", failure.get());
			assertTrue(taskIds.isEmpty(), () -> "pending=" + taskIds);
			assertEquals(exeCount + concurrency, taskCounter.get());
		} finally {
			f.cancel(false);
		}
		b.report("BenchTaskOneByOne.testCyclicBarrier2", exeCount);
	}
}
