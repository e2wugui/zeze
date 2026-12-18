package Zeze.Util;

import java.nio.file.Files;
import java.nio.file.Path;
import harness.Fast;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Fast
public class TestPersistentAtomicLongLargeBatch {
	@Test
	@Timeout(10)
	public void largestBatchReservesPositiveWatermark() throws Exception {
		var dir = Files.createTempDirectory(Path.of("."), "pal-large-batch-");
		var name = dir.resolve("large-batch").toString();
		var fileName = name + ".zeze.pal";
		var pal = PersistentAtomicLong.getOrAdd(name);
		try {
			assertEquals(Integer.MAX_VALUE, pal.next(Integer.MAX_VALUE));
			assertEquals((long)Integer.MAX_VALUE + 1, pal.next());
			var watermark = Long.parseLong(Files.readString(Path.of(fileName)).trim());
			assertTrue(watermark > Integer.MAX_VALUE);
		} finally {
			PalTestFiles.closePal(name);
			Files.deleteIfExists(Path.of(fileName));
			Files.deleteIfExists(dir);
		}
	}
}
