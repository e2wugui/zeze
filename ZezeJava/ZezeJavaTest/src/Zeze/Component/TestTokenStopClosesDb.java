package Zeze.Component;

import java.lang.reflect.Field;
import java.nio.file.Path;

import Zeze.Services.Token;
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
