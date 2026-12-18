package Benchmark;

import harness.Bench;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantLock;
import Zeze.Serialize.ByteBuffer;
import Zeze.Util.RocksDatabase;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.rocksdb.RocksDBException;

@Bench
public class DiffLockAndNoLock {
	Zeze.Util.RocksDatabase db;
	RocksDatabase.Table table;
	final AtomicLong atomicKey = new AtomicLong();
	final ReentrantLock lock = new ReentrantLock();
	@TempDir Path tempDir;

	@BeforeEach
	public void before() throws RocksDBException {
		db = new Zeze.Util.RocksDatabase(tempDir.resolve("DiffLockAndNoLock").toString());
		table = db.getOrAddTable("testDiff");
	}

	@AfterEach
	public void after() {
		db.close();
	}

	@Test
	public void testDiff() throws Exception {
		var tasks = new ArrayList<java.util.concurrent.FutureTask<Void>>();
		var threadCount = 8;
		for (int i = 0; i < threadCount; ++i)
			tasks.add(new java.util.concurrent.FutureTask<>(this::lockPut, null));
		var bMulti = new Zeze.Util.Benchmark();
		try (var pool = java.util.concurrent.Executors.newFixedThreadPool(threadCount)) {
			tasks.forEach(pool::execute);
			for (var task : tasks)
				task.get(240, java.util.concurrent.TimeUnit.SECONDS);
		}
		bMulti.report("MultiThreadWithLock", taskPerThreadCount * threadCount);
		var bSingle = new Zeze.Util.Benchmark();
		for (int i = 0; i < taskPerThreadCount * threadCount; ++i)
			put();
		bSingle.report("SingleThreadWithoutLock", taskPerThreadCount * threadCount);
		int total = taskPerThreadCount * threadCount * 2;
		org.junit.jupiter.api.Assertions.assertEquals(total, atomicKey.get());
		for (int i = 1; i <= total; i++) {
			var key = ByteBuffer.Allocate();
			key.WriteLong(i);
			var stored = table.get(key.Bytes, key.ReadIndex, key.size());
			org.junit.jupiter.api.Assertions.assertEquals(100, java.util.Objects.requireNonNull(stored).length);
		}
	}

	public final static int taskPerThreadCount = 10_000;

	public void put() throws RocksDBException {
		var key = ByteBuffer.Allocate();
		key.WriteLong(atomicKey.incrementAndGet());
		var value = Zeze.Util.Random.nextBytes(100);
		table.put(key.Bytes, key.ReadIndex, key.size(), value, 0, value.length);
	}

	public void lockPut() {
		for (int i = 0; i < taskPerThreadCount; ++i) {
			lock.lock();
			try {
				put();
			} catch (RocksDBException e) {
				throw new RuntimeException(e);
			} finally {
				lock.unlock();
			}
		}
	}
}
