package Zeze.Util;

import harness.Fast;
import java.util.ArrayList;
import java.util.Collections;
import org.junit.jupiter.api.Test;
import org.rocksdb.RocksDBException;
import static org.junit.jupiter.api.Assertions.*;

@Fast
public class TestRocksOpenBackoff {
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
