package Zeze.Util;

import harness.Fast;
import harness.Regression;
import java.util.concurrent.locks.ReentrantLock;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

@Fast
public class TestFastLock {
	@Regression
	@Test
	public void testFastLock() throws Exception {
		final int threadCount = 20;
		final int loops = 10_000;
		var lock = new FastLock();
		var value = new int[1];
		var active = new java.util.concurrent.atomic.AtomicInteger();
		var ready = new java.util.concurrent.CountDownLatch(threadCount);
		var start = new java.util.concurrent.CountDownLatch(1);
		var pool = java.util.concurrent.Executors.newFixedThreadPool(threadCount, Thread.ofPlatform().daemon().factory());
		var jobs = new java.util.concurrent.Future<?>[threadCount];
		try {
			for (int i = 0; i < threadCount; i++) {
				jobs[i] = pool.submit(() -> {
					ready.countDown();
					start.await();
					for (int j = 0; j < loops; j++) {
						lock.lock();
						try {
							Assertions.assertEquals(1, active.incrementAndGet(), "overlapping owners");
							int v = value[0];
							Thread.yield();
							value[0] = v + 1;
						} finally {
							active.decrementAndGet();
							lock.unlock();
						}
					}
					return null;
				});
			}
			Assertions.assertTrue(ready.await(5, TimeUnit.SECONDS));
			start.countDown();
			long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
			for (var job : jobs)
				job.get(deadline - System.nanoTime(), TimeUnit.NANOSECONDS);
			Assertions.assertEquals(threadCount * loops, value[0]);
		} finally {
			start.countDown();
			pool.shutdownNow();
			Assertions.assertTrue(pool.awaitTermination(5, TimeUnit.SECONDS));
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
