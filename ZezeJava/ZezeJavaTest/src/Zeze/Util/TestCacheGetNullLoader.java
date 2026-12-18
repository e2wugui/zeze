package Zeze.Util;

import harness.Fast;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.io.TempDir;
import Zeze.Util.Cache;
import Zeze.Util.Task;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

/**
 * FND14 util-01回归（含R1-I02 fix-the-fix）：Cache.get对"数据不存在"返回两种互斥表示——
 * 首次miss经getOrAdd把NullCache哨兵实例裸返调用方（cacheId()==""、encode()抛UOE），5分钟
 * 窗口内重复get却翻译为null。同函数另一分支已确立"NullCache必须翻译为null"。
 * 修复：getOrAdd返回值做isNull翻译（loader与decoder两路径）。
 * R1-I02：getOrAdd对factory的null结果原样返回（decoder产null），isNull(null)会抛NPE——
 * 翻译必须null安全（db命中+decoder产null的路径，修复前第一次提交抛NPE而非返回null）。
 * 负缓存语义不变式：防穿透靠占位留在LRU，与返回值无关。
 */
@Fast
public class TestCacheGetNullLoader {
	@Test
	public void testGetNullLoaderReturnsNullNotSentinel(@TempDir Path dir) throws Exception {
		Task.tryInitThreadPool();

		var loads = new AtomicInteger();
		var cache = new Cache(dir.resolve("missing").toString(), 10, id -> {
			loads.incrementAndGet();
			return null;
		}, (id, bb) -> Assertions.fail("unexpected decode: " + id));
		try {
			// 修复前红：首次get返回NullCache实例（非null），调用方把哨兵当有效CacheObject使用
			var first = cache.get("notExist");
			Assertions.assertNull(first, "首次miss必须返回null，不得裸返NullCache哨兵实例");

			// 窗口内重复get行为不变：仍为null（负缓存占位短路）
			var second = cache.get("notExist");
			Assertions.assertNull(second, "5分钟窗口内重复get必须同样返回null");
			Assertions.assertEquals(1, loads.get(), "negative entry must prevent repeat loads");
		} finally {
			cache.close();
		}
	}
}
