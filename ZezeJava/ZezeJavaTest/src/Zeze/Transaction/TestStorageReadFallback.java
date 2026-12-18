package Zeze.Transaction;

import java.lang.ref.Reference;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import Zeze.Application;
import Zeze.Config;
import demo.Bean1;
import demo.Module1.BValue;
import demo.Module1.tMemorySize;
import demo.Module1.tflush;
import harness.Fast;
import harness.FastServerIds;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.AdditionalAnswers.delegatesTo;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@Fast
class TestStorageReadFallback {
	@TempDir
	Path directory;

	private Application newApp(TableX<Long, BValue> table) throws Exception {
		var conf = new Config();
		conf.setServiceManager("disable");
		conf.setServerId(FastServerIds.TEST_STORAGE_READ_FALLBACK);
		conf.setCheckpointPeriod(Integer.MAX_VALUE);
		conf.setDefaultTableConf(new Config.TableConf());
		var defaults = new Config.DatabaseConf();
		defaults.setDatabaseUrl("storage_read_fallback_" + conf.getServerId());
		conf.getDatabaseConfMap().put("", defaults);
		var app = new Application("TestStorageReadFallback", conf);
		var storage = new Config.DatabaseConf();
		storage.setDatabaseUrl(directory.resolve("storage").toString());
		app.getDatabases().put("storage", new DatabaseRocksDb(app, storage) {
			@Override
			public Table openTable(String name, int id) {
				var raw = super.openTable(name, id);
				return mock(Table.class, delegatesTo(raw));
			}
		});
		app.addTable("storage", table);
		return app;
	}

	private static void put(Application app, TableX<Long, BValue> table, long key, int value) {
		assertEquals(Procedure.Success, app.newProcedure(() -> {
			table.getOrAdd(key).setInt_1(value);
			return Procedure.Success;
		}, "storage.put").call());
	}

	private static void clearSoftValue(TableX<Long, BValue> table, long key) throws Exception {
		var record = Objects.requireNonNull(table.requireCache().get(key));
		var field = Record.class.getDeclaredField("softValue");
		field.setAccessible(true);
		((Reference<?>)field.get(record)).clear();
	}

	@Test
	void restoresClearedReferencesAndCachesConfirmedMisses() throws Exception {
		TableX<Long, BValue> table = new tflush();
		var app = newApp(table);
		try {
			app.start();
			put(app, table, 1L, 11);
			app.checkpointRun();
			var backend = Objects.requireNonNull(table.getStorage()).getDatabaseTable();
			clearSoftValue(table, 1L);
			assertEquals(Procedure.Success, app.newProcedure(() -> {
				assertEquals(11, Objects.requireNonNull(table.get(1L)).getInt_1());
				return Procedure.Success;
			}, "storage.restore").call());
			clearSoftValue(table, 1L);
			assertEquals(11, Objects.requireNonNull(table.selectDirty(1L)).getInt_1());

			clearInvocations(backend);
			assertNull(table.selectDirty(2L, Integer.MAX_VALUE));
			assertNull(table.selectDirty(2L, Integer.MAX_VALUE));
			verify(backend).find(eq(table.encodeKey(2L)), any(TableFindHandle.class));

			clearSoftValue(table, 1L);
			doThrow(new IllegalStateException("backend read")).when(backend)
					.find(eq(table.encodeKey(1L)), any(TableFindHandle.class));
			assertThrows(IllegalStateException.class, () -> table.selectDirty(1L));
		} finally {
			app.stop();
		}
	}

	@Test
	void walksReuseCursorRowsAndHideDirtyDeletes() throws Exception {
		TableX<Long, BValue> table = new tflush();
		var app = newApp(table);
		try {
			app.start();
			put(app, table, 1L, 11);
			put(app, table, 2L, 22);
			put(app, table, 3L, 33);
			app.checkpointRun();
			clearSoftValue(table, 1L);
			put(app, table, 3L, 333);
			assertEquals(Procedure.Success, app.newProcedure(() -> {
				table.remove(2L);
				return Procedure.Success;
			}, "storage.remove").call());
			var backend = Objects.requireNonNull(table.getStorage()).getDatabaseTable();
			clearInvocations(backend);

			var values = new HashMap<Long, Integer>();
			table.walk((key, value) -> {
				values.put(key, value.getInt_1());
				return true;
			});
			assertEquals(Map.of(1L, 11, 3L, 333), values);

			var keys = new HashSet<Long>();
			table.walkKey(key -> {
				keys.add(key);
				return true;
			});
			assertEquals(Set.of(1L, 3L), keys);

			values.clear();
			assertEquals(2L, table.walkMemory((key, value) -> {
				values.put(key, value.getInt_1());
				// 修改回调收到的副本，验证与回填进缓存的软引用隔离。
				if (key == 1L)
					value.setInt_1(999);
				return true;
			}));
			assertEquals(Map.of(1L, 11, 3L, 333), values);
			// walk/walkKey 复用游标行不点查；walkMemory 仅对软引用已回收的 key=1 点查 Storage 并安全回填，不触发全表扫描。
			verify(backend, times(1)).find(eq(table.encodeKey(1L)), any(TableFindHandle.class));
			verify(backend, never()).find(eq(table.encodeKey(2L)), any(TableFindHandle.class));
			verify(backend, never()).find(eq(table.encodeKey(3L)), any(TableFindHandle.class));
			verify(backend).walkDatabase(eq(Database.WalkMode.ROWS), any());
			verify(backend).walkDatabase(eq(Database.WalkMode.KEYS), any());
			verify(backend, never()).walkDatabase(any(), any(), anyInt(), any());

			// 再次 walkMemory 命中已回填的软引用，不重复点查 Storage，且值未被上次回调修改污染。
			values.clear();
			assertEquals(2L, table.walkMemory((key, value) -> {
				values.put(key, value.getInt_1());
				return true;
			}));
			assertEquals(Map.of(1L, 11, 3L, 333), values);
			verify(backend, times(1)).find(eq(table.encodeKey(1L)), any(TableFindHandle.class));
		} finally {
			app.stop();
		}
	}

	@Test
	void walksKeepBackendCursorAndReportScannedRowsOnEarlyStop() throws Exception {
		TableX<Long, BValue> table = new tflush();
		var app = newApp(table);
		try {
			app.start();
			put(app, table, 1L, 11);
			put(app, table, 2L, 22);
			put(app, table, 3L, 33);
			app.checkpointRun();
			assertEquals(Procedure.Success, app.newProcedure(() -> {
				table.remove(2L);
				return Procedure.Success;
			}, "storage.remove").call());

			var seen = new ArrayList<Long>();
			var ends = new ArrayList<Long>();
			var callback = new TableWalkHandle<Long, BValue>() {
				@Override
				public boolean handle(Long key, BValue value) {
					seen.add(key);
					return key != 3;
				}

				@Override
				public long endWalk(long count) {
					ends.add(count);
					return 42;
				}
			};
			assertEquals(42, table.walk(callback));
			assertEquals(List.of(1L, 3L), seen);
			assertEquals(List.of(3L), ends); // 包括缓存过滤的键和提前停止的键。

			// RocksDB 末页有记录但续扫键为 null。反向扫描不经过缓存，仍能读到键 2。
			seen.clear();
			assertNull(table.walkDatabaseDesc(null, 10, (k, v) -> seen.add(k)));
			assertEquals(List.of(3L, 2L, 1L), seen);
			assertEquals(2L, table.walkKey(1L, 1, k -> fail("已删除的键不应回调")));
			assertEquals(3L, table.walk(2L, 10, callback));
			assertEquals(List.of(3L, 10L), ends);
		} finally {
			app.stop();
		}
	}

	@Test
	void boundedMemoryWalkMemoryClosesCursorPerPageAndStopsEarly() throws Exception {
		var conf = new Config();
		conf.setServiceManager("disable");
		conf.setServerId(FastServerIds.TEST_STORAGE_READ_FALLBACK);
		conf.setCheckpointPeriod(Integer.MAX_VALUE);
		conf.setDefaultTableConf(new Config.TableConf());
		var defaults = new Config.DatabaseConf();
		defaults.setDatabaseUrl("storage_read_fallback_mem_" + conf.getServerId());
		conf.getDatabaseConfMap().put("", defaults);
		var app = new Application("TestStorageReadFallbackMemory", conf);
		TableX<Long, Bean1> table = new tMemorySize();
		app.addTable("", table);
		var storageField = TableX.class.getDeclaredField("storage");
		storageField.setAccessible(true);
		Storage<Long, Bean1> originalStorage = null;
		try {
			app.start();
			originalStorage = Objects.requireNonNull(table.getStorage());
			// 只用内部批量选取跨页输入，另从后端核实请求有界及回调时游标状态。
			var batch = TableX.class.getDeclaredField("WALK_MEMORY_BATCH_SIZE");
			batch.setAccessible(true);
			int limit = batch.getInt(null);
			assertTrue(limit > 0 && limit <= 10_000, "内存分页上限异常: " + limit);
			int total = limit + 4;
			assertEquals(Procedure.Success, app.newProcedure(() -> {
				for (long k = 1; k <= total; ++k) {
					var b = new Bean1();
					b.setV1((int)k);
					table.put(k, b);
				}
				return Procedure.Success;
			}, "bounded.memory.seed").call());
			app.checkpointRun();

			var cache = Objects.requireNonNull(table.getCache());
			for (long k = 1; k <= total; ++k) {
				var r = cache.get(k);
				if (r != null)
					cache.remove(k, r);
			}

			var cursorOpen = new AtomicBoolean();
			var pageCalls = new AtomicInteger();
			var raw = originalStorage.getDatabaseTable();
			var spyBackend = mock(Database.Table.class, delegatesTo(raw));
			doAnswer(call -> {
				pageCalls.incrementAndGet();
				int requested = call.getArgument(2);
				assertTrue(requested > 0 && requested <= limit, "无界读取: " + requested);
				cursorOpen.set(true);
				try {
					return raw.walkDatabase(call.getArgument(0), call.getArgument(1),
						call.getArgument(2), call.getArgument(3));
				} finally {
					cursorOpen.set(false);
				}
			}).when(spyBackend).walkDatabase(eq(Database.WalkMode.ROWS), any(), anyInt(), any());
			var proxyDb = mock(Database.class);
			when(proxyDb.openTable(table.getName(), table.getId())).thenReturn(spyBackend);
			storageField.set(table, new Storage<>(table, proxyDb, table.getName()));

			// 全部驱逐后提前中止：回调执行时游标已关闭，且只扫描第 1 页。
			assertEquals(1L, table.walkMemory((key, value) -> {
				assertFalse(cursorOpen.get());
				return false;
			}));
			assertEquals(1, pageCalls.get());

			// 叠加未落盘脏删除、脏更新与脏新增：分页游标每页关闭后回调，跨页完整且无重复。
			assertEquals(Procedure.Success, app.newProcedure(() -> {
				table.remove(2L);
				var updated = new Bean1();
				updated.setV1(3_333);
				table.put(3L, updated);
				var inserted = new Bean1();
				inserted.setV1(total + 1);
				table.put(total + 1L, inserted);
				return Procedure.Success;
			}, "bounded.memory.dirty").call());

			pageCalls.set(0);
			var seen = new HashMap<Long, Integer>();
			assertEquals(total, table.walkMemory((key, value) -> {
				assertFalse(cursorOpen.get());
				assertNull(seen.put(key, value.getV1()), "duplicate key=" + key);
				return true;
			}));
			assertTrue(pageCalls.get() >= 2, "必须跨页");
			assertEquals(total, seen.size());
			assertFalse(seen.containsKey(2L));
			assertEquals(3_333, seen.get(3L));
			for (long key = 1; key <= total; key++) {
				if (key != 2 && key != 3)
					assertEquals((int)key, seen.get(key), "key=" + key);
			}
			assertEquals(total + 1, seen.get(total + 1L));
		} finally {
			if (originalStorage != null)
				storageField.set(table, originalStorage);
			app.stop();
		}
	}

	@Test
	void walkMemoryPointLookupsLockedUnflushedKeyWithoutFullScan() throws Exception {
		TableX<Long, BValue> table = new tflush();
		var app = newApp(table);
		try {
			app.start();
			put(app, table, 1L, 11);
			app.checkpointRun();
			// 新增未落盘记录且并发持有写锁：walkMemory 不应为找不到该键而触发全表扫描。
			put(app, table, 2L, 22);
			var backend = Objects.requireNonNull(table.getStorage()).getDatabaseTable();
			clearInvocations(backend);

			var lock = app.getLocks().get(new TableKey(table.getId(), 2L));
			var held = new CountDownLatch(1);
			var release = new CountDownLatch(1);
			var values = new HashMap<Long, Integer>();
			try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
				var writer = executor.submit(() -> {
					assertTrue(lock.tryEnterWriteLock(0));
					try {
						held.countDown();
						return release.await(5, TimeUnit.SECONDS);
					} finally {
						lock.exitWriteLock();
					}
				});
				try {
					assertTrue(held.await(5, TimeUnit.SECONDS));
					assertEquals(1L, table.walkMemory((key, value) -> {
						values.put(key, value.getInt_1());
						return true;
					}));
				} finally {
					release.countDown();
				}
				assertTrue(writer.get(5, TimeUnit.SECONDS));
			}
			assertEquals(Map.of(1L, 11), values);
			verify(backend, times(1)).find(eq(table.encodeKey(2L)), any(TableFindHandle.class));
			verify(backend, never()).walkDatabase(any(), any());
			verify(backend, never()).walkDatabase(any(), any(), anyInt(), any());
		} finally {
			app.stop();
		}
	}

	@Test
	void selectCopyFallsBackToPersistedValueWhenReadLockIsBusy() throws Exception {
		TableX<Long, BValue> table = new tflush();
		var app = newApp(table);
		try {
			app.start();
			put(app, table, 1L, 11);
			app.checkpointRun();
			put(app, table, 1L, 22);
			var lock = app.getLocks().get(new TableKey(table.getId(), 1L));
			var held = new CountDownLatch(1);
			var release = new CountDownLatch(1);
			try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
				var writer = executor.submit(() -> {
					assertTrue(lock.tryEnterWriteLock(0));
					try {
						held.countDown();
						return release.await(5, TimeUnit.SECONDS);
					} finally {
						lock.exitWriteLock();
					}
				});
				try {
					assertTrue(held.await(5, TimeUnit.SECONDS));
					assertEquals(11, Objects.requireNonNull(table.selectCopy(1L)).getInt_1());
				} finally {
					release.countDown();
				}
				assertTrue(writer.get(5, TimeUnit.SECONDS));
			}
			assertEquals(22, Objects.requireNonNull(table.selectCopy(1L)).getInt_1());
		} finally {
			app.stop();
		}
	}
}
