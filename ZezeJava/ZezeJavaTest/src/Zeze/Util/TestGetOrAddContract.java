package Zeze.Util;

import harness.Fast;
import java.nio.file.Path;
import org.junit.jupiter.api.io.TempDir;
import Zeze.Util.Cache;
import Zeze.Util.CacheObject;
import Zeze.Util.ConcurrentLruLike;
import Zeze.Util.Task;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

/**
 * FND15 util-01 契约收口：getOrAdd要求Factory&lt;@NotNull V&gt;并运行时强制（requireNonNull
 * fail-fast且违约条目不登记），decoder产null在Cache层哨兵化（NullCache负缓存，与loader路径
 * 对称）——@NotNull从谎言变成自我强制的承诺，调用方null自卫不再需要，IDEA always-false
 * 推断与运行时行为永久一致（FND14→FND15的"删防卫"循环从根上闭合）。
 */
@Fast
public class TestGetOrAddContract {
	static {
		Task.tryInitThreadPool();
	}

	// 违约factory：requireNonNull立即fail-fast，且违约条目不得登记进LRU。
	// 故意的契约违例（钉运行时强制）——勿被IDEA告警清理"修正"成非null，那会拆掉本钉板。
	@SuppressWarnings({"NullableProblems", "DataFlowIssue"})
	@Test
	public void testNullFactoryFailsFastNoRegistration() {
		var lru = new ConcurrentLruLike<String, String>("TestLru.GetOrAddContract", 4);
		try {
			Assertions.assertThrows(NullPointerException.class, () -> lru.getOrAdd("k", () -> null),
					"null产出factory必须立即fail-fast");
			Assertions.assertNull(lru.get("k"), "违约条目不得登记进LRU");
		} finally {
			lru.close();
		}
	}

	// Cache端到端：db命中+decoder产null——get两次均null，驻留条目必须是NullCache哨兵
	// 而非字面null（字面null无负缓存窗口语义、且绕过LRU快路径每次重读RocksDB）。
	@Test
	public void testCacheDecoderNullResidentSentinel(@TempDir Path dir) throws Exception {
		var name = dir.resolve("existing").toString();
		// 先以有效loader播种RocksDB，重开后同一id走db命中+decoder路径
		var seed = new Cache(name, 10, TestGetOrAddContract::newStub, (id, bb) -> null);
		try {
			var hit = seed.get("existId");
			Assertions.assertNotNull(hit, "播种有效数据");
			Assertions.assertEquals("existId", hit.cacheId());
		} finally {
			seed.close(); // 释放RocksDB目录锁，同一目录可重开
		}

		var decodeCount = new int[1];
		var cache = new Cache(name, 10, id -> Assertions.fail("unexpected loader: " + id), (id, bb) -> {
			decodeCount[0]++;
			return null;
		});
		try {
			Assertions.assertNull(cache.get("existId"), "decoder产null必须返回null");
			Assertions.assertNull(cache.get("existId"), "窗口内重复get同样返回null");
			Assertions.assertEquals(1, decodeCount[0], "驻留占位短路，decoder不得重复执行");
		} finally {
			cache.close();
		}
	}

	private static CacheObjectStub newStub(String id) {
		return new CacheObjectStub(id);
	}

	/** 最小CacheObject实现：cacheId即id，encode/decode空实现（本用例只断言引用与cacheId）。 */
	private static final class CacheObjectStub implements CacheObject {
		private final String id;

		CacheObjectStub(String id) {
			this.id = id;
		}

		@Override
		public String cacheId() {
			return id;
		}

		@Override
		public void encode(Zeze.Serialize.ByteBuffer bb) {
		}

		@Override
		public void decode(Zeze.Serialize.IByteBuffer bb) {
		}
	}
}
