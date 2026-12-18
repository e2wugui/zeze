package Zeze.Util;

import static java.util.Objects.requireNonNull;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import Zeze.Util.RocksDatabase;
import harness.Fast;

/**
 * RocksDatabase close-safe 契约（FND19-22 复盘：契约由"调用方先静默"下沉到资源层）：
 * 1. close 后迟到的数据通路调用抛 IllegalStateException（可捕获，非JNI崩溃）；
 * 2. close 与在飞调用并发：有界排空等待（迭代器未关闭会阻挡排空，关闭后放行）；
 * 3. 并发 put 线程与 close 同跑不崩溃（旧契约下此场景即 GC-C01 活体复刻的
 *    EXCEPTION_ACCESS_VIOLATION——本测试绿即新契约成立的端到端证据，红证据见
 *    audit 案卷留档的 hs_err，不在本 JVM 复现以免击杀测试进程）。
 */
@Fast
public class TestRocksDatabaseCloseSafe {

	@Test
	public void testLateOpsAfterCloseRejected(@TempDir Path tempDir) throws Exception {
		RocksDatabase.Table table;
		try (var db = new RocksDatabase(tempDir.resolve("db1").toString())) {
			table = db.getOrAddTable("t");
			table.put(new byte[]{1}, new byte[]{1});
			db.close();
			assertTrue(db.isClosed());
		}
		assertThrows(IllegalStateException.class, () -> table.put(new byte[]{2}, new byte[]{2}),
				"迟到put必须以IllegalStateException拒绝");
		assertThrows(IllegalStateException.class, () -> table.get(new byte[]{1}),
				"迟到get必须以IllegalStateException拒绝");
		assertThrows(IllegalStateException.class, table::iterator,
				"迟到迭代器创建必须以IllegalStateException拒绝");
	}

	@Test
	public void testConcurrentPutVsCloseNoCrash(@TempDir Path tempDir) throws Exception {
		try (var db = new RocksDatabase(tempDir.resolve("db2").toString())) {
			var table = db.getOrAddTable("t");
			var written = new CountDownLatch(1);
			var writer = new FutureTask<Void>(() -> {
				for (int i = 0; !Thread.currentThread().isInterrupted(); i++) {
					try {
						table.put(new byte[]{(byte)i}, new byte[]{1});
						written.countDown();
					} catch (IllegalStateException closing) {
						assertTrue(db.isClosing(), closing::toString);
						return null;
					}
				}
				throw new InterruptedException();
			});
			var thread = Thread.ofPlatform().daemon().name("close-safe-writer").start(writer);
			try {
				if (!written.await(10, TimeUnit.SECONDS)) {
					if (writer.isDone())
						writer.get();
					throw new AssertionError("writer never completed a put");
				}
				db.close();
				assertTrue(db.isClosed());
				writer.get(10, TimeUnit.SECONDS);
			} finally {
				writer.cancel(true);
				thread.join(10_000);
				assertFalse(thread.isAlive());
			}
		}
	}

	@ParameterizedTest
	@ValueSource(booleans = {false, true})
	public void testOpenIteratorBlocksDrainUntilClosed(boolean populated, @TempDir Path tempDir) throws Exception {
		try (var db = new RocksDatabase(tempDir.resolve("db3").toString())) {
			var table = db.getOrAddTable("t");
			if (populated)
				table.put(new byte[]{1}, new byte[]{1});
			var close = new FutureTask<Void>(db::close, null);
			try (var it = table.iterator()) {
				if (populated) {
					it.seekToFirst();
					assertTrue(it.isValid());
				}
				assertEquals(1, TestRocksIteratorRegistrationLifecycle.registrations(db));
				var closer = Thread.ofPlatform().daemon().name("close-safe-closer").start(close);
				long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
				// No other operation is in flight. TIMED_WAITING here is close's iterator drain,
				// distinguishable from the earlier closing flag and untimed lock acquisition.
				while ((!db.isClosing() || closer.getState() != Thread.State.TIMED_WAITING)
						&& !close.isDone() && System.nanoTime() < deadline)
					TimeUnit.MILLISECONDS.sleep(5);
				if (close.isDone()) {
					close.get();
					throw new AssertionError("close returned before the iterator was released");
				}
				assertTrue(System.nanoTime() < deadline, "closer never entered iterator drain");
				assertTrue(db.isClosing(), "关闭线程必须停止接收新操作");
				assertFalse(db.isClosed(), "活迭代器必须阻挡排空");
				assertFalse(close.isDone());
				it.close(); // try-with-resources 再关闭，验证重复释放幂等。
			}
			close.get(populated ? 20 : 5, TimeUnit.SECONDS);
			assertTrue(db.isClosed());
			assertEquals(0, TestRocksIteratorRegistrationLifecycle.registrations(db));
		}
	}

	@Test
	public void testNormalLifecycleUnchanged(@TempDir Path tempDir) throws Exception {
		// 正常序列（无并发）：行为零变化——写读删关全链路照旧。
		var db = new RocksDatabase(tempDir.resolve("db4").toString());
		try (db) {
			var table = db.getOrAddTable("t");
			table.put(new byte[]{1}, new byte[]{9});
			assertEquals(9, requireNonNull(table.get(new byte[]{1}))[0]);
			try (var it = table.iterator()) {
				it.seekToFirst();
				assertTrue(it.isValid());
			}
			table.delete(new byte[]{1});
			org.junit.jupiter.api.Assertions.assertNull(table.get(new byte[]{1}));
		}
		assertTrue(db.isClosed());
	}
}
