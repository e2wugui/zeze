package Zeze.Util;

import java.nio.file.Path;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import harness.Fast;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.rocksdb.RocksDB;
import static org.junit.jupiter.api.Assertions.*;

@Fast
@Timeout(10)
public class TestRocksBatchReturnAfterClose {
	@TempDir
	Path directory;

	@Test
	public void returnedBatchIsDestroyedAfterTheDatabaseHasClosed() throws Exception {
		RocksDB.loadLibrary();
		var database = new RocksDatabase(directory.resolve("db").toString());
		var batch = database.borrowBatch();
		try {
			assertFalse(batch.isClosed());
			database.close();
			assertFalse(batch.isClosed(), "借用者仍持有独立WriteBatch句柄");
			batch.close();
			assertTrue(batch.isClosed(), "迟到归还必须销毁句柄，不得复活已排空的池");
			batch.close();
			assertTrue(batch.isClosed());
			assertThrows(IllegalStateException.class, database::borrowBatch);
			assertThrows(IllegalStateException.class, () -> database.getOrAddTable("late"));
			assertThrows(IllegalStateException.class, () -> database.getOrAddTables(new String[]{"late"}));
			assertThrows(IllegalStateException.class, database::newCheckpoint);
		} finally {
			batch.close();
			database.close();
		}
	}

	@Test
	public void closeWaitsForColumnFamilyDestructionToFinish() throws Exception {
		RocksDB.loadLibrary();
		var database = new RocksDatabase(directory.resolve("destroy").toString());
		database.getOrAddTable("pending");
		var drainReached = new CountDownLatch(1);
		var releaseDrain = new CountDownLatch(1);
		try (var executor = Executors.newFixedThreadPool(2)) {
			var destroy = executor.submit(() -> {
				database.destroyColumnFamily("pending", () -> {
					drainReached.countDown();
					return releaseDrain.getCount() != 0 ? 1 : 0;
				});
				return null;
			});
			try {
				assertTrue(drainReached.await(3, TimeUnit.SECONDS));
				var close = new java.util.concurrent.FutureTask<Void>(database::close, null);
				var closer = Thread.ofPlatform().daemon().start(close);
				try {
					long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
					while ((!database.isClosing() || closer.getState() != Thread.State.TIMED_WAITING)
							&& !close.isDone() && System.nanoTime() < deadline)
						TimeUnit.MILLISECONDS.sleep(1);
					assertTrue(database.isClosing() && System.nanoTime() < deadline, "close must enter the drain loop");
					assertFalse(close.isDone(), "整库关闭必须等待锁外列族排空及native销毁结束");
					assertFalse(database.isClosed());
				} finally {
					releaseDrain.countDown();
				}
				destroy.get(3, TimeUnit.SECONDS);
				close.get(3, TimeUnit.SECONDS);
				assertTrue(database.isClosed());
			} finally {
				releaseDrain.countDown();
			}
		} finally {
			database.close();
		}
	}
}
