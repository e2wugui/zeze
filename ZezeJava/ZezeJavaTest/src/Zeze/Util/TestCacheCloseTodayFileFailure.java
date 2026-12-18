package Zeze.Util;

import org.jspecify.annotations.Nullable;

import java.io.FileOutputStream;
import java.io.IOException;
import java.lang.reflect.Field;
import org.junit.jupiter.api.io.TempDir;
import java.util.concurrent.atomic.AtomicBoolean;
import java.nio.file.Path;

import harness.Fast;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import Zeze.Util.Cache;
import Zeze.Util.CacheObject;
import Zeze.Util.Task;
import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;

/**
 * FND13 util-01：Cache.close() 首段关 todayFile 抛 IOException 时无兜底，后续 db.close()/lru.close()
 * 段被整体跳过——RocksDB 句柄与目录锁、Lru 两个常驻周期任务级联滞留（停机路径不可自愈）。
 * 修复后首段关流失败只记日志，释放链必达。
 * <p>
 * 构造性场景：真实 RocksDb 目录装载一次（使 todayFile 建立）→ 反射替换为 close() 必抛的子类流 →
 * close() 不得抛出且 db 字段已置 null（修复前 IOException 直接冒泡、db 残留非 null，本用例红）。
 */
@Fast
public class TestCacheCloseTodayFileFailure {

	private static final class Value implements CacheObject {
		@Override
		public String cacheId() {
			return "cache-close-today";
		}

		@Override
		public void encode(ByteBuffer bb) {
			bb.WriteString(cacheId());
		}

		@Override
		public void decode(IByteBuffer bb) {
			throw new UnsupportedOperationException();
		}
	}

	@BeforeAll
	public static void setUp() {
		Task.tryInitThreadPool(); // Cache构造注册Lru周期任务依赖调度池
	}

	@Test
	public final void testTodayFileCloseFailureStillReleasesDbAndLru(@TempDir Path root) throws Exception {
		var dir = root.resolve("cache");
		var cache = new Cache(dir.toString(), 4, id -> new Value(), (id, bb) -> new Value());
		try {
			Assertions.assertNotNull(cache.get("cache-close-today")); // loader落库+登记当天清单，todayFile建立

			var lru = field(cache, "lru");
			var rotate = (TimerFuture<?>)field(lru, "newLruHotTimer");
			var clean = (TimerFuture<?>)field(lru, "cleanTimer");
			var file = Cache.class.getDeclaredField("todayFile");
			file.setAccessible(true);
			((FileOutputStream)file.get(cache)).close();
			var attempted = new AtomicBoolean();
			var throwing = new FileOutputStream(root.resolve("fault.tmp").toFile()) {
				@Override
				public void close() throws IOException {
					super.close();
					if (attempted.compareAndSet(false, true))
						throw new IOException("synthetic close failure");
				}
			};
			try (throwing) {
				file.set(cache, throwing);
				Assertions.assertDoesNotThrow(cache::close);
				Assertions.assertTrue(attempted.get(), "close failure was not injected");
				Assertions.assertNull(field(cache, "db"));
				Assertions.assertTrue(rotate.isCancelled());
				Assertions.assertTrue(clean.isCancelled());
				try (var reopened = org.rocksdb.RocksDB.open(dir.toString())) {
					Assertions.assertTrue(reopened.isOwningHandle());
				}
			}
		} finally {
			cache.close();
		}
	}

	// 无公开的关闭状态 API，保留任务和故障流观察点。
	private static @Nullable Object field(Object instance, String name) throws ReflectiveOperationException {
		Field field = instance.getClass().getDeclaredField(name);
		field.setAccessible(true);
		return field.get(instance);
	}
}
