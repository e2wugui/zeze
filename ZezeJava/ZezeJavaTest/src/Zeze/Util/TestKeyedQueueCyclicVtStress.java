package Zeze.Util;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import harness.Fast;
import harness.Regression;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.BitSet;
import java.util.SplittableRandom;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import Zeze.Transaction.DispatchMode;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/**
 * soak-20261125-1807 R4 bench挂死复现试验（立案修复用）：
 * bench环境=VT-per-task执行器（Task.newFixedThreadPool在USE_UNLIMITED_VIRTUAL_THREAD下返回
 * newThreadPerTaskExecutor），BenchTaskOneByOne.testCyclicBarrier2在该执行器上出现
 * CountDownLatch永久短缺（1/10轮频率，挂死窗口零错误日志）。
 * 本测试以完全同形参数（VT executor + 20路递归cyclic + 1000角色空间 + 1024桶）反复锤击，
 * 并叠加并发压力（模拟8个bench类并行的VT风暴）。超时即取证：桶队列内容(toString)、
 * latch余量、在飞taskId集，失败时全部输出供定位丢失的完成回调。
 */
public class TestKeyedQueueCyclicVtStress {
	private static final int Iterations = 30;
	private static final int ExeCount = 2000;
	private static final int KeyCount = 20;
	private static final int RoleCount = 1000;
	private static final int ChainConcurrency = 20;
	private static final int AwaitSeconds = 15;

	// Fast 保留两组真实 VT 递归屏障，另精确构造双驱动窗口。长时间灌入和共享池风暴由 integrationTest 原规模执行。
	@Fast
	@Test
	void continuationMustProcessOnlyWhatItPolled() throws Exception {
		assertPollOwnership(false);
		assertPollOwnership(true);
	}

	private static void assertPollOwnership(boolean withSuccessor) throws Exception {
		var tickets = new ArrayDeque<Runnable>();
		var queue = new TaskOneByOneByKey2(1, tickets::add);
		var events = new ArrayList<String>();
		// 仅在未发布的空桶安装观测队列。仍用真实 CLQ 出入队，在 peek 已读头、尚未返回时运行另一张票。
		class InterleavingQueue extends ConcurrentLinkedQueue<TaskOneByOneByKey2.Task> {
			boolean armed;

			@Override
			public TaskOneByOneByKey2.@Nullable Task peek() {
				var head = super.peek();
				if (armed) {
					armed = false;
					assertEquals(List.of("first"), events);
					assertNotNull(head);
					assertEquals("observed", head.name);
					tickets.remove().run();
					assertEquals(withSuccessor ? List.of("first", "observed", "pause")
							: List.of("first", "observed"), events);
				}
				return head;
			}
		}
		var tasks = new InterleavingQueue();
		var buckets = TaskOneByOneByKey2.class.getDeclaredField("concurrency");
		buckets.setAccessible(true);
		var bucket = ((TaskOneByOneByKey2.TaskOneByOne[])buckets.get(queue))[0];
		var field = bucket.getClass().getDeclaredField("queue");
		field.setAccessible(true);
		field.set(bucket, tasks);

		TaskSpec.ofAction(() -> events.add("first")).executeOneByOne(1, queue);
		TaskSpec.ofAction(() -> events.add("observed")).name("observed").executeOneByOne(1, queue);
		if (withSuccessor) {
			queue.executeCyclicBarrier(List.of(1), "pause", () -> events.add("pause"), DispatchMode.Normal);
			queue.executeCyclicBarrier(List.of(1), "next", () -> events.add("next"), DispatchMode.Normal);
		}
		// 强制进入两张独立 Dispatch 并存的状态，不依赖调度器恰好撞出它。
		bucket.runNext();
		assertEquals(2, tickets.size());
		tasks.armed = true;
		var first = tickets.remove();
		first.run();
		assertTrue(!tasks.armed);
		// 第二个驱动取走 observed，遇到 pause 放行续轮。旧循环会丢弃 next 并重复执行 observed。
		if (withSuccessor)
			tickets.remove().run();
		assertTrue(tickets.isEmpty());
		assertEquals(0, queue.getQueueSize(0));
		assertEquals(withSuccessor ? List.of("first", "observed", "pause", "next")
				: List.of("first", "observed"), events);

		TaskSpec.ofAction(() -> events.add("reuse")).executeOneByOne(1, queue);
		first.run(); // 已运行的票据不能再次消费
		assertEquals(1, queue.getQueueSize(0));
		tickets.remove().run();
		assertEquals("reuse", events.getLast());
		assertTrue(tickets.isEmpty());
		assertEquals(0, queue.getQueueSize(0));
	}

	/**
	 * R4现场形态复刻：全迭代共享一个VT-per-task执行器（对齐生产ZezeTaskPool全局池），
	 * 每迭代先以testBenchmark2形态（单key队列海灌普通任务）制造VT创建风暴，再让
	 * 8个并行"bench类"（各自队列实例+20路循环屏障）同时在同一执行器上运行。
	 */
	@Test
	public void cyclicBarrierSharedExecutorStormAndParallelClasses() throws Exception {
		try (var executor = new CheckedVtExecutor()) {
			for (int loop = 0; loop < 150; loop++) {
				final int iter = loop;
				// phase A: 单key VT风暴（testBenchmark2缩减形态，25万任务）
				var stormQueue = new TaskOneByOneByKey2(1024, executor);
				for (int i = 0; i < 250_000; i++)
					TaskSpec.ofAction(() -> { }).executeOneByOne(1, stormQueue);

				// phase B: 8个并行类，每个20路循环屏障，全部完成后才进下一迭代
				var classDone = new CountDownLatch(8);
				var firstFailure = new AtomicReference<Throwable>();
				for (int c = 0; c < 8; c++) {
					Thread.ofPlatform().start(() -> {
						try {
							oneIteration(executor, iter);
						} catch (Throwable t) {
							firstFailure.compareAndSet(null, t);
						} finally {
							classDone.countDown();
						}
					});
				}
				if (!classDone.await(30, TimeUnit.SECONDS) || firstFailure.get() != null) {
					var f = firstFailure.get();
					if (f instanceof AssertionError ae)
						throw ae;
					throw new AssertionError("iter=" + iter + " classes unfinished="
							+ classDone.getCount(), f);
				}
			}
		}
	}

	@Fast
	@Regression
	@Test
	public void cyclicBarrierUnderVtPerTaskExecutorCompletesAllCycles() throws Exception {
		for (int iter = 0; iter < Iterations; iter++) {
			try (var executor = new CheckedVtExecutor()) {
				oneIteration(executor, iter);
			}
		}
	}

	@Fast
	@Regression
	@Test
	public void cyclicBarrierUnderVtPerTaskExecutorWithPressureCompletesAllCycles() throws Exception {
		for (int iter = 0; iter < Iterations; iter++) {
			try (var executor = new CheckedVtExecutor()) {
				// 并发压力：6个独立队列实例模拟8个bench类并行的VT创建风暴，
				// 每个实例持续灌5万普通任务（bench的testBenchmark2量级缩减版）。
				var stop = new CountDownLatch(1);
				var pressures = new ArrayList<Thread>();
				var started = new CountDownLatch(6);
				var failure = new AtomicReference<Throwable>();
				for (int p = 0; p < 6; p++) {
					var queue = new TaskOneByOneByKey2(1024, executor);
					var t = Thread.ofVirtual().unstarted(() -> {
						try {
							for (int i = 0; i < 50_000 && stop.getCount() > 0; i++) {
								TaskSpec.ofAction(() -> { }).executeOneByOne(i, queue);
								if (i == 0)
									started.countDown();
							}
						} catch (Throwable error) {
							failure.compareAndSet(null, error);
						}
					});
					t.start();
					pressures.add(t);
				}
				try {
					boolean ready = started.await(5, TimeUnit.SECONDS);
					if (failure.get() != null)
						throw new AssertionError("pressure startup, iteration=" + iter, failure.get());
					assertTrue(ready, "not all producers submitted work");
					oneIteration(executor, iter);
				} finally {
					stop.countDown();
					for (var t : pressures)
						t.join(5000);
					for (var t : pressures)
						assertTrue(!t.isAlive(), "producer did not stop: " + t);
					if (failure.get() != null)
						throw new AssertionError("pressure iteration=" + iter, failure.get());
				}
			}
		}
	}

	/**
	 * 双驱动poll碰撞丢失回归（soak-20261125-1807 R4 bench挂死根因）：屏障完成的续轮runNext
	 * 会在旧驱动存活期创建第二个Dispatch（Dispatch的CAS只防同票据重入），旧循环在
	 * peek→loop-update poll窗口被并发poll穿洞时丢弃真实头部、处理陈旧peek引用——
	 * 双执行peek任务+永久丢失被poll走却无人引用的任务（丢失屏障任务=计数永不归零=挂死）。
	 * 单桶+单key屏障（每次reach立即完成并续轮=最大化第二驱动创建率）+让出CPU的任务体
	 * （扩大碰撞窗口），断言普通任务与屏障任务执行数==提交数（不丢不重）。
	 */
	@Test
	public void concurrentDriverPollCollisionLosesNothing() throws Exception {
		var plain = new Ledger();
		var barriers = new Ledger();
		int count = 0;
		TaskOneByOneByKey2 queue;
		try (var executor = new CheckedVtExecutor()) {
			queue = new TaskOneByOneByKey2(1, executor); // 单桶：全部任务强碰撞
			// 提交与虚拟线程驱动并行，直接在测试线程提交使异常可见。
			long start = System.nanoTime();
			while (System.nanoTime() - start < TimeUnit.SECONDS.toNanos(5)) {
				int id = count++;
				queue.executeCyclicBarrier(List.of(1), "b", () -> barriers.record(id), DispatchMode.Normal);
				TaskSpec.ofAction(() -> {
					Thread.yield();
					plain.record(id);
				}).executeOneByOne(1, queue);
			}
			assertTrue(count > 0);
			var drained = new CountDownLatch(1);
			TaskSpec.ofAction(drained::countDown).executeOneByOne(1, queue);
			assertTrue(drained.await(120, TimeUnit.SECONDS), () -> "queue wedged: " + queue.getQueueSize(0));
		}
		assertEquals(0, queue.getQueueSize(0));
		plain.verify("plain", count);
		barriers.verify("barrier", count);
	}

	private static final class Ledger {
		private final BitSet seen = new BitSet();
		private int duplicate = -1;

		synchronized void record(int id) {
			if (seen.get(id) && duplicate < 0)
				duplicate = id;
			seen.set(id);
		}

		synchronized void verify(String type, int count) {
			int missing = seen.nextClearBit(0);
			assertTrue(duplicate < 0 && missing == count, type + " submitted=" + count
					+ " duplicate=" + duplicate + " missing=" + (missing < count ? missing : -1));
		}
	}

	// 屏障回调归零时，派发驱动可能仍在推进续轮。在 VT 任务退出前收集异常，终止后复核迟到失败。
	private static final class CheckedVtExecutor implements Executor, AutoCloseable {
		private final ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor();
		private final AtomicReference<Throwable> failure = new AtomicReference<>();

		@Override
		public void execute(Runnable command) {
			pool.execute(() -> {
				try {
					command.run();
				} catch (Throwable error) {
					failure.compareAndSet(null, error);
				}
			});
		}

		@Override
		public void close() throws InterruptedException {
			pool.shutdown();
			try {
				assertTrue(pool.awaitTermination(AwaitSeconds, TimeUnit.SECONDS), "VT executor still active");
			} finally {
				if (!pool.isTerminated())
					pool.shutdownNow();
			}
			if (failure.get() != null)
				throw new AssertionError("VT execution failed", failure.get());
		}
	}

	private void oneIteration(CheckedVtExecutor executor, int iter) throws InterruptedException {
		var oo = new TaskOneByOneByKey2(1024, executor);
		var taskIds = ConcurrentHashMap.<Integer>newKeySet();
		var taskCounter = new AtomicInteger();
		var taskAwaiter = new CountDownLatch(ExeCount);
		var failure = executor.failure;
		for (int i = 0; i < ChainConcurrency; i++)
			runCyclicBarrier(oo, taskCounter, taskIds, taskAwaiter, failure, iter);
		if (!taskAwaiter.await(AwaitSeconds, TimeUnit.SECONDS)) {
			var residual = taskCounter.get();
			var sb = new StringBuilder();
			sb.append("cycle hang: iter=").append(iter)
					.append(" latch=").append(taskAwaiter.getCount())
					.append(" taskCounter=").append(residual)
					.append(" inFlight=").append(taskIds.size());
			var q = oo.toString();
			if (q.length() > 4000)
				q = q.substring(0, 4000) + "...(truncated)";
			sb.append('\n').append(q);
			throw new AssertionError(sb + " pending=" + taskIds, failure.get());
		}
		if (failure.get() != null)
			throw new AssertionError("VT execution, iteration=" + iter, failure.get());
		assertTrue(taskIds.isEmpty(), () -> "pending=" + taskIds);
	}

	private static void runCyclicBarrier(TaskOneByOneByKey2 oo, AtomicInteger taskCounter,
										 Set<Integer> taskIds, CountDownLatch taskAwaiter,
										 AtomicReference<Throwable> failure, int iter) {
		int taskId = taskCounter.incrementAndGet();
		if (taskId > ExeCount)
			return;
		var random = new SplittableRandom((long)iter * ExeCount + taskId);
		var roleIds = new ArrayList<Long>(KeyCount);
		for (int i = 0; i < KeyCount; i++)
			roleIds.add((long)random.nextInt(RoleCount));
		taskIds.add(taskId);
		oo.executeCyclicBarrier(roleIds, "B-" + taskId, () -> {
			if (!taskIds.remove(taskId)) {
				failure.compareAndSet(null, new AssertionError("duplicate barrier id=" + taskId + ", iteration=" + iter));
				return;
			}
			try {
				runCyclicBarrier(oo, taskCounter, taskIds, taskAwaiter, failure, iter);
			} catch (Throwable error) {
				// Barrier.reach 会捕获并记录回调异常，必须把原始异常交回等待线程。
				failure.compareAndSet(null, error);
			} finally {
				taskAwaiter.countDown();
			}
		}, DispatchMode.Normal);
	}
}
