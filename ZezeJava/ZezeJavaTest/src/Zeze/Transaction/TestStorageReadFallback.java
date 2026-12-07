package Zeze.Transaction;

import java.lang.ref.Reference;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import Zeze.Application;
import Zeze.Config;
import demo.Module1.BValue;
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
import static org.mockito.ArgumentMatchers.same;
import static org.mockito.Mockito.*;

@Fast
class TestStorageReadFallback {
	@TempDir
	Path directory;
	private boolean cursorOpen;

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
				var backend = mock(Table.class, delegatesTo(raw));
				try {
					doAnswer(call -> {
						cursorOpen = true;
						try {
							return raw.walkDatabase(table, call.getArgument(1));
						} finally {
							cursorOpen = false;
						}
					}).when(backend).walkDatabase(same(table), any());
				} catch (Exception e) {
					throw new IllegalStateException(e);
				}
				return backend;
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
			verify(backend).find(same(table), eq(2L));

			clearSoftValue(table, 1L);
			doThrow(new IllegalStateException("backend read")).when(backend).find(same(table), eq(1L));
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
				assertFalse(cursorOpen);
				values.put(key, value.getInt_1());
				return true;
			}));
			assertEquals(Map.of(1L, 11, 3L, 333), values);
			// walk/walkKey 复用游标行不点查；walkMemory 仅对软引用已回收的 key=1 点查 Storage，不触发全表扫描。
			verify(backend, times(1)).find(same(table), eq(1L));
			verify(backend, never()).find(same(table), eq(2L));
			verify(backend, never()).find(same(table), eq(3L));
			verify(backend, never()).walkDatabase(same(table), any());
			verify(backend, never()).walkDatabase(same(table), any(), anyInt(), any());
		} finally {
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
			verify(backend, times(1)).find(same(table), eq(2L));
			verify(backend, never()).walkDatabase(same(table), any());
			verify(backend, never()).walkDatabase(same(table), any(), anyInt(), any());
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
