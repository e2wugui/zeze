package Zeze.Util;

import harness.Fast;
import java.lang.reflect.Method;
import java.nio.file.Files;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

@Fast
public class TestCache {
	@Test
	public void testTryRemoveAfterClose(@org.junit.jupiter.api.io.TempDir java.nio.file.Path dir) throws Exception {
		Task.tryInitThreadPool();
		var cache = new Cache(dir.toString(), 10, id -> null, (id, bb) -> null);
		cache.close();

		var manifest = Files.writeString(dir.resolve("days_1"), "someid\n");
		Method cleanup = Cache.class.getDeclaredMethod("tryRemove");
		cleanup.setAccessible(true);
		Assertions.assertDoesNotThrow(() -> cleanup.invoke(cache));
		Assertions.assertEquals("someid\n", Files.readString(manifest));
	}
}
