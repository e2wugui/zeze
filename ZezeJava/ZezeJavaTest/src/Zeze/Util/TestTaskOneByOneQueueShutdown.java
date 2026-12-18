package Zeze.Util;

import org.jspecify.annotations.Nullable;

import harness.Fast;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import Zeze.Util.TaskOneByOneQueue;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

/**
 * TaskOneByOneQueue.shutdown(true) 补偿边界测试。
 * <p>
 * FND-U0-2：批量任务执行期间仍留在 queue 里（只有 runNext 按 processedCount 出队），
 * shutdown(true) 的 pollFirst 取走的是队头早已完成的任务而非正在执行的任务，
 * 对 oldQueue 逐个 onCancel 时把已完成/在飞任务误补偿（教程承诺"未运行的丢弃、正在运行的保留"）。
 * 修复后：保留整个在飞批量认领区，未认领任务立即补偿，认领区内未执行部分由池线程收尾补偿。
 */
@Fast
public class TestTaskOneByOneQueueShutdown {

	static final class RecordingTask extends TaskOneByOneQueue.Task {
		private final Runnable onProcess;

		RecordingTask(String name, Runnable onProcess, @Nullable Runnable onCancel) {
			super(name, onCancel == null ? null : onCancel::run, null);
			this.onProcess = onProcess;
		}

		@Override
		public boolean isBarrier() {
			return false;
		}

		@Override
		public boolean process(TaskOneByOneQueue.BatchTask batch) {
			onProcess.run();
			return true;
		}
	}

	private final java.util.concurrent.atomic.AtomicReference<Throwable> gateFailure =
			new java.util.concurrent.atomic.AtomicReference<>();

	@org.junit.jupiter.api.AfterEach
	void checkGates() {
		if (gateFailure.get() != null)
			throw new AssertionError("queue gate failed", gateFailure.get());
	}

	private void runLatch(CountDownLatch latch) {
		try {
			if (!latch.await(10, TimeUnit.SECONDS))
				gateFailure.compareAndSet(null, new AssertionError("gate timed out"));
		} catch (InterruptedException e) {
			gateFailure.compareAndSet(null, e);
			Thread.currentThread().interrupt();
		}
	}

	/**
	 * mid-batch shutdown(true)：第二轮批量 [t1..t4] 中 t1 已完成、t2 正在执行（hang 住）时 shutdown。
	 * 已完成和在飞的任务（t0..t2）绝不能触发 onCancel（补偿会造成重复扣款类二次处理）；
	 * 未运行的 t3、t4 必须补偿。修复前 t1、t2 会被误 onCancel，断言失败。
	 */
	@Test
	public void testShutdownCancelMidBatch() throws InterruptedException {
		var pool = Executors.newSingleThreadExecutor();
		try {
			var q = new TaskOneByOneQueue(pool);
			var processed = new java.util.concurrent.CopyOnWriteArrayList<String>();
			var cancelled = new java.util.concurrent.CopyOnWriteArrayList<String>();
			var t2Started = new CountDownLatch(1);
			var releaseT2 = new CountDownLatch(1);
			// 模拟 TaskOneByOneBase.executeAndUnlock：submit 在 queue 锁内，首个任务触发调度。
			q.lock();
			try {
				var dispatch = q.submit(new RecordingTask("t0", () -> processed.add("t0"), () -> cancelled.add("t0")));
				q.submit(new RecordingTask("t1", () -> processed.add("t1"), () -> cancelled.add("t1")));
				q.submit(new RecordingTask("t2", () -> {
					processed.add("t2");
					t2Started.countDown();
					runLatch(releaseT2);
				}, () -> cancelled.add("t2")));
				q.submit(new RecordingTask("t3", () -> processed.add("t3"), () -> cancelled.add("t3")));
				q.submit(new RecordingTask("t4", () -> processed.add("t4"), () -> cancelled.add("t4")));
				if (dispatch != null)
					dispatch.run(); // 第一轮批量只含 t0；t0 完成后 runNext 认领 [t1..t4]
			} finally {
				q.unlock();
			}
			Assertions.assertTrue(t2Started.await(10, TimeUnit.SECONDS));
			q.shutdown(true); // t1 已完成、t2 在飞
			releaseT2.countDown(); // 在飞任务正常完成
			Assertions.assertTimeoutPreemptively(java.time.Duration.ofSeconds(10), q::waitComplete);
			Assertions.assertEquals(List.of("t0", "t1", "t2"), processed);
			Assertions.assertEquals(List.of("t3", "t4"), cancelled.stream().sorted().toList(), "processed/in-flight tasks must not be cancelled");
			Assertions.assertEquals(0, q.size());
		} finally {
			pool.shutdownNow();
			Assertions.assertTrue(pool.awaitTermination(10, TimeUnit.SECONDS));
		}
	}

	/**
	 * 无在飞批量时 shutdown(true)：未运行任务全部补偿（除已认领的队首任务按教程语义保留执行）。
	 */
	@Test
	public void testShutdownCancelIdle() throws InterruptedException {
		var pool = Executors.newSingleThreadExecutor();
		try {
			var q = new TaskOneByOneQueue(pool);
			var processed = new java.util.concurrent.CopyOnWriteArrayList<String>();
			var cancelled = new java.util.concurrent.CopyOnWriteArrayList<String>();
			q.lock();
			Runnable dispatch;
			try {
				dispatch = q.submit(new RecordingTask("a0", () -> processed.add("a0"), () -> cancelled.add("a0")));
				q.submit(new RecordingTask("a1", () -> processed.add("a1"), () -> cancelled.add("a1")));
				q.submit(new RecordingTask("a2", () -> processed.add("a2"), () -> cancelled.add("a2")));
			} finally {
				q.unlock();
			}
			q.shutdown(true); // batch 已认领 a0 但尚未运行
			Assertions.assertEquals(List.of("a1", "a2"), cancelled.stream().sorted().toList());
			Assertions.assertNotNull(dispatch);
			dispatch.run(); // 已认领的首任务执行（教程：正在运行的首任务保留）
			Assertions.assertTimeoutPreemptively(java.time.Duration.ofSeconds(10), q::waitComplete);
			Assertions.assertEquals(List.of("a0"), processed);
			Assertions.assertEquals(List.of("a1", "a2"), cancelled.stream().sorted().toList());
			Assertions.assertEquals(0, q.size());
		} finally {
			pool.shutdownNow();
			Assertions.assertTrue(pool.awaitTermination(10, TimeUnit.SECONDS));
		}
	}

	/**
	 * shutdown(false)：mid-batch 调用不取消任何任务，队列继续把任务执行完。
	 */
	@Test
	public void testShutdownNoCancelContinues() throws InterruptedException {
		var pool = Executors.newSingleThreadExecutor();
		try {
			var q = new TaskOneByOneQueue(pool);
			var processed = new java.util.concurrent.CopyOnWriteArrayList<String>();
			var cancelled = new java.util.concurrent.CopyOnWriteArrayList<String>();
			var c1Started = new CountDownLatch(1);
			var releaseC1 = new CountDownLatch(1);
			q.lock();
			try {
				var dispatch = q.submit(new RecordingTask("c0", () -> processed.add("c0"), () -> cancelled.add("c0")));
				q.submit(new RecordingTask("c1", () -> {
					processed.add("c1");
					c1Started.countDown();
					runLatch(releaseC1);
				}, () -> cancelled.add("c1")));
				q.submit(new RecordingTask("c2", () -> processed.add("c2"), () -> cancelled.add("c2")));
				if (dispatch != null)
					dispatch.run();
			} finally {
				q.unlock();
			}
			Assertions.assertTrue(c1Started.await(10, TimeUnit.SECONDS));
			q.shutdown(false); // c1 在飞
			releaseC1.countDown();
			Assertions.assertTimeoutPreemptively(java.time.Duration.ofSeconds(10), q::waitComplete);
			Assertions.assertEquals(List.of("c0", "c1", "c2"), processed);
			Assertions.assertTrue(cancelled.isEmpty());
			Assertions.assertEquals(0, q.size());
		} finally {
			pool.shutdownNow();
			Assertions.assertTrue(pool.awaitTermination(10, TimeUnit.SECONDS));
		}
	}

	@Test
	public void testWaitCompleteIncludesShutdownCancellation() throws Exception {
		var pool = Executors.newSingleThreadExecutor();
		var running = new CountDownLatch(1);
		var releaseRun = new CountDownLatch(1);
		var cancelling = new CountDownLatch(1);
		var releaseCancel = new CountDownLatch(1);
		var pendingRuns = new java.util.concurrent.atomic.AtomicInteger();
		Thread stopper = null;
		Thread waiter = null;
		try {
			var queue = new TaskOneByOneQueue(pool);
			queue.lock();
			Runnable dispatch;
			try {
				dispatch = queue.submit(new RecordingTask("running", () -> {
					running.countDown();
					runLatch(releaseRun);
				}, null));
			} finally {
				queue.unlock();
			}
			Assertions.assertNotNull(dispatch);
			dispatch.run();
			Assertions.assertTrue(running.await(5, TimeUnit.SECONDS));
			queue.lock();
			try {
				queue.submit(new RecordingTask("pending", pendingRuns::incrementAndGet, () -> {
					cancelling.countDown();
					runLatch(releaseCancel);
				}));
			} finally {
				queue.unlock();
			}
			var stopped = new java.util.concurrent.FutureTask<Void>(() -> queue.shutdown(true), null);
			stopper = Thread.ofPlatform().daemon().start(stopped);
			Assertions.assertTrue(cancelling.await(5, TimeUnit.SECONDS));
			releaseRun.countDown();
			var started = System.nanoTime();
			while (queue.size() != 0) {
				if (System.nanoTime() - started >= TimeUnit.SECONDS.toNanos(5))
					Assertions.fail("running task did not leave the queue");
				Thread.yield();
			}
			var completed = new java.util.concurrent.FutureTask<Void>(() -> {
				queue.waitComplete();
				return null;
			});
			waiter = Thread.ofPlatform().daemon().start(completed);
			long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
			while (waiter.getState() != Thread.State.WAITING && !completed.isDone() && System.nanoTime() < deadline)
				java.util.concurrent.locks.LockSupport.parkNanos(100_000);
			Assertions.assertEquals(Thread.State.WAITING, waiter.getState(), "取消补偿未结束不能放行");
			releaseCancel.countDown();
			completed.get(5, TimeUnit.SECONDS);
			stopped.get(5, TimeUnit.SECONDS);
			Assertions.assertEquals(0, pendingRuns.get());
		} finally {
			releaseRun.countDown();
			releaseCancel.countDown();
			if (stopper != null)
				stopper.join(5_000);
			if (waiter != null)
				waiter.join(5_000);
			pool.shutdownNow();
			Assertions.assertTrue(pool.awaitTermination(5, TimeUnit.SECONDS));
		}
	}
}
