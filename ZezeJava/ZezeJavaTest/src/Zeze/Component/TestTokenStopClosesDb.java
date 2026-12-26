package Zeze.Component;

import java.lang.reflect.Field;
import java.nio.file.Path;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import Zeze.Net.Binary;
import Zeze.Services.Token;
import Zeze.Util.DaemonTimer;
import Zeze.Util.Task;
import harness.Fast;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.ResourceLock;

/**
 * FND8-63 回归：stop() 只 saveDB 不关库，rocksdb/tokenMapTable 句柄悬挂——restart 的
 * start 对同目录二次 open：Windows 下 LOCK 互斥每次必抛（重试环还先空转约10秒），
 * Linux 下双实例双 WAL/memtable 写同目录。
 * 修复后 stop 在 saveDB 后调 closeDb()（记录 saveDB 失败），start 的 getOrAddTable
 * 移入回滚 try 块。断言 stop 后句柄清空、同目录 restart 真实成功。
 */
@Fast
@ResourceLock("token.rocksdb") // Token经全局System property定位DB目录，与同族测试并行互相覆盖路径
public class TestTokenStopClosesDb {
	private static final Field ROCKSDB_FIELD;

	static {
		try {
			ROCKSDB_FIELD = Token.class.getDeclaredField("rocksdb");
			ROCKSDB_FIELD.setAccessible(true);
		} catch (NoSuchFieldException e) {
			throw new ExceptionInInitializerError(e);
		}
	}

	@Test
	void restartWaitsForBothStopsBeforeOpeningStore(@TempDir Path tempDir) throws Exception {
		Task.tryInitThreadPool();
		try (var server = new TokenTestServer(tempDir); var workers = Executors.newFixedThreadPool(2)) {
			var token = server.token;
			var entered = new CountDownLatch(1);
			var release = new CountDownLatch(1);
			var cleaner = new DaemonTimer("held-cleaner", 1, () -> {
				entered.countDown();
				Assertions.assertTrue(release.await(20, TimeUnit.SECONDS));
			});
			var field = Token.class.getDeclaredField("cleanTokenMapDaemon");
			field.setAccessible(true);
			field.set(token, cleaner);
			try {
				server.start(new Zeze.Config());
				Assertions.assertTrue(entered.await(10, TimeUnit.SECONDS));
				var first = workers.submit(() -> {
					token.stop();
					return true;
				});
				long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
				while (!cleaner.isShutdown()) {
					Assertions.assertTrue(System.nanoTime() < deadline);
					Thread.yield();
				}
				var stopping = new CountDownLatch(1);
				var restart = workers.submit(() -> {
					stopping.countDown();
					token.stop();
					return server.start(new Zeze.Config());
				});
				Assertions.assertTrue(stopping.await(5, TimeUnit.SECONDS));
				Assertions.assertThrows(TimeoutException.class, () -> restart.get(1, TimeUnit.SECONDS));
				release.countDown();
				first.get(10, TimeUnit.SECONDS);
				var client = new Token.TokenClient(null).start("127.0.0.1", restart.get(10, TimeUnit.SECONDS));
				try {
					client.waitReady();
					var context = new Binary("restart");
					var id = client.newToken(context, 60_000).get(5, TimeUnit.SECONDS).getToken();
					Assertions.assertEquals(context, client.getToken(id, 1).get(5, TimeUnit.SECONDS).getContext());
				} finally {
					client.stop();
				}
			} finally {
				release.countDown();
			}
		}
	}

	@Test
	public void testStopClosesDbAndRestartSucceeds(@TempDir Path tempDir) throws Exception {
		Task.tryInitThreadPool();
		try (var server = new TokenTestServer(tempDir)) {
			var token = server.token;
			server.start(new Zeze.Config());
			Assertions.assertNotNull(token.getService());
			var original = (Zeze.Util.RocksDatabase)ROCKSDB_FIELD.get(token);
			var key = new byte[]{1};
			original.getOrAddTable("probe").put(key, new byte[]{2});
			token.stop();
			Assertions.assertTrue(original.isClosed(), "旧句柄必须实际关闭");
			Assertions.assertNull(ROCKSDB_FIELD.get(token), "stop必须关库并清引用");

			server.start(new Zeze.Config());
			Assertions.assertNotNull(token.getService(), "stop→start重启必须真实成功");
			var reopened = (Zeze.Util.RocksDatabase)ROCKSDB_FIELD.get(token);
			Assertions.assertNotSame(original, reopened);
			var table = reopened.getOrAddTable("probe");
			Assertions.assertArrayEquals(new byte[]{2}, table.get(key));
			table.put(key, new byte[]{3});
			Assertions.assertArrayEquals(new byte[]{3}, table.get(key));
		}
	}
}
