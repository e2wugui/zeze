package Zeze.Util;

import harness.Fast;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.rocksdb.RocksDBException;
import static org.junit.jupiter.api.Assertions.*;

@Fast
public class TestRocksOpenBackoff {
	@Test
	void lastOpenAttemptCanStillAcquireTheDirectory(@TempDir Path home) throws Exception {
		var delays = new ArrayList<Long>();
		var path = home.toString();
		// 同目录的真实锁持有到最后一次退避。仅重复调用退避函数而不重开，无法拿到库。
		var owner = new RocksDatabase(path);
		try {
			owner.getOrAddTable("retry").put(new byte[]{1}, new byte[]{2});
			try (var db = new RocksDatabase(path, RocksDatabase.DbType.eRocksDb, millis -> {
				delays.add(millis);
				if (delays.size() == 9)
					owner.close();
			})) {
				assertEquals(Collections.nCopies(9, 1000L), delays);
				assertArrayEquals(new byte[]{2}, db.getOrAddTable("retry").get(new byte[]{1}));
			}
		} finally {
			if (!owner.isClosed())
				owner.close();
		}
	}

	@Test
	void tenthFailurePropagatesWithoutAnotherWait() throws Exception {
		var delays = new ArrayList<Long>();
		var error = new RocksDBException("locked");
		for (int i = 1; i < 10; i++)
			RocksDatabase.awaitOpenRetry("TestRocksOpenBackoff", i, error, delays::add);
		assertSame(error, assertThrows(RocksDBException.class,
				() -> RocksDatabase.awaitOpenRetry("TestRocksOpenBackoff", 10, error, delays::add)));
		assertEquals(Collections.nCopies(9, 1000L), delays);
	}
}
