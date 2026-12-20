package Zeze.Util;

import harness.Fast;
import harness.Regression;
import java.util.ArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.ReentrantLock;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

@Fast
public class TestFastLock {
	private static void stopWorkers(ExecutorService pool) throws InterruptedException {
		pool.shutdownNow();
		Assertions.assertTrue(pool.awaitTermination(5, TimeUnit.SECONDS), "FastLock 工作线程未退出");
	}

	@Test
	public void queuedWaiterAcquiresAfterUnlock() throws Exception {
		var lock = new FastLock();
		var pool = Executors.newSingleThreadExecutor(Thread.ofPlatform().daemon().factory());
		try (AutoCloseable cleanup = () -> stopWorkers(pool)) {
			Future<?> waiter;
			lock.lock();
			try {
				waiter = pool.submit(() -> {
					lock.lock();
					try {
						Assertions.assertTrue(lock.isHeldByCurrentThread());
					} finally {
						lock.unlock();
					}
				});
				// 先确认等待者已在 AQS 中排队，再释放锁，不依赖调度器在临界区内切换线程。
				long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
				while (!lock.hasQueuedThreads() && !waiter.isDone() && System.nanoTime() < deadline)
					Thread.sleep(1);
				Assertions.assertTrue(lock.hasQueuedThreads(), "持锁期间等待者应当入队");
				Assertions.assertFalse(waiter.isDone());
			} finally {
				lock.unlock();
			}
			waiter.get(5, TimeUnit.SECONDS);
			Assertions.assertNull(lock.getOwner());
		}
	}

	@Regression
	@Test
	public void testFastLock() throws Exception {
		final int threadCount = 20;
		final int loops = 10_000;
		var lock = new FastLock();
		var value = new int[1];
		var active = new AtomicInteger();
		var ready = new CountDownLatch(threadCount);
		var start = new CountDownLatch(1);
		var pool = Executors.newFixedThreadPool(threadCount, Thread.ofPlatform().daemon().factory());
		var jobs = new ArrayList<Future<?>>(threadCount);
		// 清理异常由 try-with-resources 附加到原始失败，保留工作线程异常或等待超时。
		try (AutoCloseable cleanup = () -> {
			for (var job : jobs)
				job.cancel(true);
			stopWorkers(pool);
		}) {
			for (int i = 0; i < threadCount; i++) {
				jobs.add(pool.submit(() -> {
					ready.countDown();
					start.await();
					for (int j = 0; j < loops; j++) {
						if (Thread.currentThread().isInterrupted())
							throw new InterruptedException();
						lock.lock();
						try {
							Assertions.assertEquals(1, active.incrementAndGet(), "overlapping owners");
							value[0]++;
						} finally {
							active.decrementAndGet();
							lock.unlock();
						}
					}
					return null;
				}));
			}
			Assertions.assertTrue(ready.await(5, TimeUnit.SECONDS));
			start.countDown();
			long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
			for (var job : jobs)
				job.get(deadline - System.nanoTime(), TimeUnit.NANOSECONDS);
			Assertions.assertEquals(threadCount * loops, value[0]);
		}
	}

	public static void main(String[] args) throws InterruptedException {
		final int THREAD_COUNT = 4;
		final int LOOP_COUNT = 10_000_000;
		{
			var oldTime = System.nanoTime();
			var lock = new ReentrantLock();
			var value = new int[1];
			var ts = new Thread[THREAD_COUNT];
			for (int i = 0; i < THREAD_COUNT; i++) {
				(ts[i] = new Thread(() -> {
					for (int j = 0; j < LOOP_COUNT; j++) {
						lock.lock();
						try {
							var v = value[0];
							for (int k = 0; k < 100; k++)
								v = (v ^ k) + k;
							value[0] = v + 1;
						} finally {
							lock.unlock();
						}
					}
				}, "ReentrantLockThread-" + i)).start();
			}
			for (var t : ts)
				t.join();
			System.out.println("ReentrantLock: " + value[0] + ", " + (System.nanoTime() - oldTime) / 1_000_000 + " ms");
		}
		{
			var oldTime = System.nanoTime();
			var lock = new FastLock();
			var value = new int[1];
			var ts = new Thread[THREAD_COUNT];
			for (int i = 0; i < THREAD_COUNT; i++) {
				(ts[i] = new Thread(() -> {
					for (int j = 0; j < LOOP_COUNT; j++) {
						lock.lock();
						try {
							var v = value[0];
							for (int k = 0; k < 100; k++)
								v = (v ^ k) + k;
							value[0] = v + 1;
						} finally {
							lock.unlock();
						}
					}
				}, "FastLockThread-" + i)).start();
			}
			for (var t : ts)
				t.join();
			System.out.println("FastLock     : " + value[0] + ", " + (System.nanoTime() - oldTime) / 1_000_000 + " ms");
		}
	}
}
