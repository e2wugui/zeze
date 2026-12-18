package Zeze.Util;

import harness.Fast;
import java.util.ArrayList;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import Zeze.Util.FastRWLock;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

/**
 * FastRWLock 基本契约测试。
 * <p>
 * FND-U0-1：writeLock 的判断条件 (s &amp; LOCK_MASK) == 0 把 WRITE_LOCK_FLAG 的高位也掩掉，
 * 写锁持有期间第二个写者 CAS(expect==当前值) 平凡成功，写-写不互斥。
 * 修复后：写锁持有期间其他写者必须等待 writeUnlock 才能进入。
 */
@Fast
public class TestFastRWLock {

	// FastRWLock 的阻塞路径使用 sleep 让出 CPU。等待竞争线程实际停驻，避免把尚未启动误判为互斥。
	private static void awaitBlocked(Thread thread, FutureTask<Void> task) throws Exception {
		long start = System.nanoTime();
		while (!task.isDone() && System.nanoTime() - start < TimeUnit.SECONDS.toNanos(10)) {
			if (thread.getState() == Thread.State.TIMED_WAITING)
				return;
			Thread.sleep(1);
		}
		if (task.isDone()) {
			task.get();
			Assertions.fail("contender entered while the lock was held");
		}
		Assertions.fail("contender did not park");
	}

	private static FutureTask<Void> contender(FastRWLock lock, boolean writer) {
		return new FutureTask<>(() -> {
			if (writer) {
				lock.writeLock();
				lock.writeUnlock();
			} else {
				lock.readLock();
				lock.readUnlock();
			}
			return null;
		});
	}

	@Test
	public void testWriteWriteMutex() throws Exception {
		var lock = new FastRWLock();
		var task = contender(lock, true);
		lock.writeLock();
		try {
			awaitBlocked(Thread.ofPlatform().daemon().start(task), task);
		} finally {
			lock.writeUnlock();
		}
		task.get(10, TimeUnit.SECONDS);
	}

	@Test
	public void testWriteBlocksRead() throws Exception {
		var lock = new FastRWLock();
		var task = contender(lock, false);
		lock.writeLock();
		try {
			Assertions.assertFalse(lock.tryReadLock());
			awaitBlocked(Thread.ofPlatform().daemon().start(task), task);
		} finally {
			lock.writeUnlock();
		}
		task.get(10, TimeUnit.SECONDS);
	}

	@Test
	public void testWriteWaitsReadersDrain() throws Exception {
		var lock = new FastRWLock();
		var task = contender(lock, true);
		Assertions.assertTrue(lock.tryReadLock());
		try {
			Assertions.assertTrue(lock.tryReadLock());
			Thread writer;
			try {
				writer = Thread.ofPlatform().daemon().start(task);
				awaitBlocked(writer, task);
			} finally {
				lock.readUnlock();
			}
			// 写者等待时仍有一个读者，不能立刻升级。
			Assertions.assertThrows(java.util.concurrent.TimeoutException.class, () -> task.get(200, TimeUnit.MILLISECONDS));
			awaitBlocked(writer, task);
		} finally {
			lock.readUnlock();
		}
		task.get(10, TimeUnit.SECONDS);
		Assertions.assertEquals(0, lock.get());
	}

	/**
	 * 多读并发计数 + 多写互斥回归：读者可并行，写者串行修改共享值。
	 */
	@Test
	public void testConcurrentReadWrite() throws Exception {
		var lock = new FastRWLock();
		final int threads = 8, loops = 2000;
		var value = new int[1];
		var maxWriters = new AtomicInteger();
		var writers = new AtomicInteger();
		var readers = new AtomicInteger();
		var reads = new AtomicInteger();
		var tasks = new ArrayList<FutureTask<Void>>();
		for (int i = 0; i < threads; i++) {
			var isWriter = (i & 1) == 0;
			var task = new FutureTask<Void>(() -> {
				for (int j = 0; j < loops; j++) {
					if (isWriter) {
						lock.writeLock();
						try {
							var w = writers.incrementAndGet();
							maxWriters.accumulateAndGet(w, Math::max);
							Assertions.assertEquals(0, readers.get());
							var v = value[0];
							value[0] = v + 1;
							writers.decrementAndGet();
						} finally {
							lock.writeUnlock();
						}
					} else {
						lock.readLock();
						try {
							readers.incrementAndGet();
							Assertions.assertEquals(0, writers.get());
							int current = value[0];
							Assertions.assertTrue(current >= 0 && current <= threads / 2 * loops);
							reads.incrementAndGet();
							readers.decrementAndGet();
						} finally {
							lock.readUnlock();
						}
					}
				}
				return null;
			});
			tasks.add(task);
			Thread.ofPlatform().daemon().name("testFastRWLockMixed-" + i).start(task);
		}
		for (var task : tasks)
			task.get(30, TimeUnit.SECONDS);
		Assertions.assertEquals(threads / 2 * loops, reads.get());
		Assertions.assertEquals(threads / 2 * loops, value[0]);
		Assertions.assertEquals(1, maxWriters.get(), "writers must never overlap");
		Assertions.assertEquals(0, lock.get());
	}
}
