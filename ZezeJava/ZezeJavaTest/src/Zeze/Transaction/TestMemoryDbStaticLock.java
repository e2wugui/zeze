package Zeze.Transaction;

import org.jspecify.annotations.NullMarked;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.Executors;
import java.util.concurrent.FutureTask;
import java.util.concurrent.atomic.AtomicIntegerArray;
import java.util.concurrent.locks.ReentrantReadWriteLock;

import Zeze.Config;
import Zeze.Serialize.ByteBuffer;
import Zeze.Transaction.DatabaseMemory;
import harness.Fast;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

/**
 * FND7-03 回归：DatabaseMemory 静态共享 dataWithVersions 用实例级锁（Database extends
 * ReentrantLock 的 lock()）守卫。同 JVM 多个 Memory 库实例（同 URL）并发执行 Operates
 * 时互不互斥，非互斥并发写可损坏 HashMap；与静态 clear() 的静态写锁也不互斥。
 * 修复后统一用静态读写锁（对齐 databaseTables 的守卫约定）。
 */
@Fast
@NullMarked
public class TestMemoryDbStaticLock {
	private final String prefix = java.util.UUID.randomUUID().toString();

	private static DatabaseMemory newDb() {
		var conf = new Config.DatabaseConf();
		conf.setDatabaseUrl(harness.FastServerIds.URL_TEST_MEMORY_DB_STATIC_LOCK);
		return new DatabaseMemory(null, conf); // 默认 DisableOperates=false，Operates 即库自身
	}

	private static ByteBuffer newBb(String s) {
		var bb = ByteBuffer.Allocate();
		bb.WriteString(s);
		return bb;
	}

	@Test
	public void testOperatesGuardedByStaticLock() throws Exception {
		var dbA = newDb();
		var dbB = newDb(); // 同URL第二实例
		try {
			// sanity：同URL共享分区，A保存B可见。
			var key = newBb(prefix + "-schema");
			Assertions.assertTrue(dbA.saveDataWithSameVersion(key, newBb("a"), 0).getValue());
			Assertions.assertNotNull(dbB.getDataWithVersion(key));

			Field lockField = DatabaseMemory.class.getDeclaredField("lock");
			lockField.setAccessible(true);
			var staticLock = (ReentrantReadWriteLock)lockField.get(null);

			assertQueued(staticLock, () ->
					Assertions.assertTrue(dbB.saveDataWithSameVersion(newBb(prefix + "-s"), newBb("x"), 0).getValue()));
			assertQueued(staticLock, () -> Assertions.assertNotNull(dbA.getDataWithVersion(key)));
		} finally {
			dbA.close();
			dbB.close();
		}
	}

	private static void assertQueued(ReentrantReadWriteLock lock, Runnable action) throws Exception {
		var result = new FutureTask<>(action, null);
		var worker = Thread.ofPlatform().daemon().unstarted(result);
		lock.writeLock().lock();
		try {
			worker.start();
			long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
			while (!lock.hasQueuedThread(worker) && !result.isDone() && System.nanoTime() - deadline < 0)
				Thread.sleep(1);
			Assertions.assertTrue(lock.hasQueuedThread(worker), "操作未进入共享锁队列");
		} finally {
			lock.writeLock().unlock();
			worker.join(5000);
		}
		result.get(5, TimeUnit.SECONDS);
	}

	@Test
	public void testConcurrentVersionCasExactlyOneWinner() throws Exception {
		var dbA = newDb();
		var dbB = newDb();
		final int keys = 32, rounds = 200;
		try (var executor = Executors.newFixedThreadPool(2)) {
			// 预建条目（version=0），此后每轮两实例并发以当前版本CAS，恰好一个赢家。
			var keyList = new ArrayList<ByteBuffer>();
			for (var k = 0; k < keys; k++)
				keyList.add(newBb(prefix + "-k" + k));
			for (var key : keyList)
				Assertions.assertTrue(dbA.saveDataWithSameVersion(key, newBb("init"), 0).getValue());

			for (var roundIdx = 0; roundIdx < rounds; roundIdx++) {
				final var round = roundIdx;
				final long version = round; // 每轮恰好一次成功保存，版本恰好+1。
				var winners = new AtomicIntegerArray(keys);
				var ready = new CountDownLatch(2);
				var start = new CountDownLatch(1);
				var tasks = new ArrayList<java.util.concurrent.Future<?>>();
				for (var db : List.of(dbA, dbB)) {
					tasks.add(executor.submit(() -> {
						ready.countDown();
						Assertions.assertTrue(start.await(5, TimeUnit.SECONDS));
						for (int k = 0; k < keys; k++) {
							var result = db.saveDataWithSameVersion(keyList.get(k), newBb("r" + round), version);
							if (result.getValue())
								winners.incrementAndGet(k);
						}
						return null;
					}));
				}
				try {
					Assertions.assertTrue(ready.await(5, TimeUnit.SECONDS));
				} finally {
					start.countDown();
				}
				for (var task : tasks)
					task.get(5, TimeUnit.SECONDS);
				for (int k = 0; k < keys; k++) {
					var message = "round=" + round + ", key=" + k;
					Assertions.assertEquals(1, winners.get(k), message);
					var stored = dbB.getDataWithVersion(keyList.get(k));
					Assertions.assertNotNull(stored, message);
					Assertions.assertEquals(version + 1, stored.version, message);
				}
			}
		} finally {
			dbA.close();
			dbB.close();
			// 同上：不清全局静态桶（R2-T复审，并行测试隔离）。
		}
	}
}
