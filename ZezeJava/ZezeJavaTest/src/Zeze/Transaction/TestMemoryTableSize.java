package Zeze.Transaction;

import org.jspecify.annotations.NullMarked;

import harness.FastServerIds;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Objects;

import Zeze.Application;
import Zeze.Config;
import Zeze.Util.TaskSpec;
import demo.Bean1;
import demo.Module1.Table3;
import demo.Module1.tMemorySize;
import harness.Fast;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

/**
 * 内存表 getCacheSize() 记账契约：插入 +1、覆盖不变、删除 -1（不得变负）。
 */
@Fast
@NullMarked
public class TestMemoryTableSize {
	// 独立serverId隔离本地zeze_cache目录与其他@Fast测试（T1组：100起）。
	private static final int SERVER_ID = FastServerIds.TEST_MEMORY_TABLE_SIZE;

	private static Application newApp(CheckpointMode mode) throws Exception {
		var conf = new Config();
		conf.setServiceManager("disable");
		conf.setServerId(SERVER_ID);
		conf.setCheckpointMode(mode);
		conf.setCheckpointPeriod(3_600_000);
		conf.setDefaultTableConf(new Config.TableConf());
		var dbConf = new Config.DatabaseConf();
		dbConf.setDatabaseUrl("memsize_" + conf.getServerId());
		conf.getDatabaseConfMap().putIfAbsent("", dbConf);
		return new Application("TestMemoryTableSize@" + conf.getServerId(), conf);
	}

	private static Bean1 newBean(int v) {
		var b = new Bean1();
		b.setV1(v);
		return b;
	}

	@Test
	public void testTransactionalPutOverwriteAndRemoveCountSize() throws Exception {
		var app = newApp(CheckpointMode.Table);
		var table = new tMemorySize();
		app.addTable("", table);
		app.start();
		try {
			Assertions.assertEquals(0, table.getCacheSize());

			Assertions.assertEquals(0L, TaskSpec.ofProcedure(app.newProcedure(() -> {
				table.put(1L, newBean(11));
				table.put(2L, newBean(22));
				return 0L;
			}, "TestMemoryTableSize.seed")).call());
			Assertions.assertEquals(2, table.getCacheSize());

			// 覆盖已有 key 不得重复递增。
			Assertions.assertEquals(0L, TaskSpec.ofProcedure(app.newProcedure(() -> {
				table.put(2L, newBean(222));
				return 0L;
			}, "TestMemoryTableSize.overwrite")).call());
			Assertions.assertEquals(2, table.getCacheSize());

			// 删除已有 key 正常递减，删除不存在 key 不得变负。
			Assertions.assertEquals(0L, TaskSpec.ofProcedure(app.newProcedure(() -> {
				table.remove(1L);
				table.remove(999L);
				return 0L;
			}, "TestMemoryTableSize.remove")).call());
			Assertions.assertEquals(1, table.getCacheSize());

			// 插入新 key 正常 +1。
			Assertions.assertEquals(0L, TaskSpec.ofProcedure(app.newProcedure(() -> {
				table.put(3L, newBean(33));
				return 0L;
			}, "TestMemoryTableSize.insert")).call());
			Assertions.assertEquals(2, table.getCacheSize());
			app.checkpointRun();
			Assertions.assertNull(table.selectFromDatabase(1L));
			Assertions.assertEquals(222, table.selectFromDatabase(2L).getV1());
			Assertions.assertEquals(33, table.selectFromDatabase(3L).getV1());
		} finally {
			app.stop();
		}
	}

	@Test
	public void testLocalStorageAndDirectoryLifetime() throws Exception {
		var directory = Path.of("zeze_local_" + SERVER_ID);
		var app = newApp(CheckpointMode.Immediately);
		var table = new tMemorySize();
		var database = app.addTable("", table);
		Assertions.assertSame(database, app.getDatabase(directory.toString()));
		try {
			app.start();
			Assertions.assertTrue(Files.isDirectory(directory));
			Assertions.assertSame(database, table.getDatabase());
			Assertions.assertNull(app.getDatabase("").getTable(table.getName()));

			var dynamic = new TableDynamic<>(app, "MemoryTableSizeDynamic", table);
			Assertions.assertTrue(dynamic.isMemory());
			Assertions.assertSame(database, dynamic.getDatabase());
			Assertions.assertEquals(Procedure.Success, app.newProcedure(() -> {
				table.put(1L, newBean(11));
				dynamic.put(1L, newBean(22));
				return Procedure.Success;
			}, "memory.local.commit").call());
			Assertions.assertEquals(11, table.selectFromDatabase(1L).getV1());
			Assertions.assertEquals(22, dynamic.selectFromDatabase(1L).getV1());

			Assertions.assertEquals(Procedure.LogicError, app.newProcedure(() -> {
				dynamic.remove(1L);
				return Procedure.LogicError;
			}, "memory.local.rollback").call());
			Assertions.assertEquals(22, dynamic.selectFromDatabase(1L).getV1());

			verifyReloadAfterEviction(app, table);

			Assertions.assertThrows(IllegalStateException.class, () -> app.removeTable("", dynamic));
			Assertions.assertSame(dynamic, database.getTable(dynamic.getName()));
			Assertions.assertSame(dynamic, app.getTable(dynamic.getId()));
		} finally {
			app.stop();
		}
		Assertions.assertFalse(Files.exists(directory));
	}

	@Test
	public void dynamicMemoryTableStaysOpenForMixedCheckpoint() throws Exception {
		var app = newApp(CheckpointMode.Table);
		var persistent = new Table3();
		app.addTable("", persistent);
		app.start();
		try {
			var memory = new TableDynamic<>(app, "MemoryTableMixedCheckpoint", new tMemorySize());
			Assertions.assertTrue(memory.isMemory());
			Assertions.assertFalse(persistent.isMemory());
			Assertions.assertEquals(Procedure.Success, app.newProcedure(() -> {
				memory.put(1L, newBean(11));
				persistent.getOrAdd(1L).setInt_1(22);
				return Procedure.Success;
			}, "memory.mixed.commit").call());
			var local = Objects.requireNonNull(Objects.requireNonNull(memory.getCache()).get(1L));
			var other = Objects.requireNonNull(Objects.requireNonNull(persistent.getCache()).get(1L));
			Assertions.assertTrue(local.getDirty());
			Assertions.assertTrue(other.getDirty());
			Assertions.assertSame(local.getRelativeRecordSet(), other.getRelativeRecordSet());
			Assertions.assertThrows(IllegalStateException.class, () -> app.removeTable("", memory));
			Assertions.assertSame(memory, app.getTable(memory.getId()));
			Assertions.assertSame(memory, memory.getDatabase().getTable(memory.getName()));
			app.checkpointRun();
			Assertions.assertFalse(local.getDirty());
			Assertions.assertFalse(other.getDirty());
			Assertions.assertEquals(11, memory.selectFromDatabase(1L).getV1());
			Assertions.assertEquals(22, persistent.selectFromDatabase(1L).getInt_1());
		} finally {
			app.stop();
		}
	}

	private static void verifyReloadAfterEviction(Application app, tMemorySize table) throws Exception {
		var cache = Objects.requireNonNull(table.getCache());
		var record = cache.get(1L);
		Assertions.assertNotNull(record);
		cache.remove(1L, record);
		Assertions.assertEquals(11, table.selectCopy(1L).getV1());
		Assertions.assertEquals(11, table.selectDirty(1L).getV1());
		table.getTableConf().setCacheCapacity(1);
		Assertions.assertEquals(1L, table.walkMemory((key, value) -> {
			Assertions.assertEquals(1L, key);
			Assertions.assertEquals(11, value.getV1());
			return true;
		}));
		Assertions.assertEquals(Procedure.Success, app.newProcedure(() -> {
			Assertions.assertEquals(11, table.get(1L).getV1());
			return Procedure.Success;
		}, "memory.local.reload").call());
	}

	@Test
	public void testBoundedMemoryTableWalkMemoryPaginatesAndCountsLiveEntries() throws Exception {
		var app = newApp(CheckpointMode.Table);
		var table = new tMemorySize();
		app.addTable("", table);
		app.start();
		try {
			final int total = 1_100; // 超过单页批量 1024，覆盖多页续扫与提前中止。
			Assertions.assertEquals(Procedure.Success, app.newProcedure(() -> {
				for (long k = 1; k <= total; ++k)
					table.put(k, newBean((int)k));
				return Procedure.Success;
			}, "memory.walk.seed").call());
			app.checkpointRun();

			// 降低容量并驱逐已落盘记录，再叠加未落盘的脏删除、脏更新与脏新增。
			table.getTableConf().setCacheCapacity(16);
			var cache = Objects.requireNonNull(table.getCache());
			for (long k = 1; k <= total; ++k) {
				var r = cache.get(k);
				if (r != null)
					cache.remove(k, r);
			}
			// 全部驱逐后提前中止只回调首条并返回 1。
			var stopped = new HashMap<Long, Integer>();
			Assertions.assertEquals(1L, table.walkMemory((key, value) -> {
				stopped.put(key, value.getV1());
				return false;
			}));
			Assertions.assertEquals(1, stopped.size());

			Assertions.assertEquals(Procedure.Success, app.newProcedure(() -> {
				table.remove(2L);
				table.put(3L, newBean(3_333));
				table.put(total + 1L, newBean(total + 1));
				return Procedure.Success;
			}, "memory.walk.dirty").call());

			// 存在未落盘脏记录时提前中止同样只回调首条并返回 1。
			stopped.clear();
			Assertions.assertEquals(1L, table.walkMemory((key, value) -> {
				stopped.put(key, value.getV1());
				return false;
			}));
			Assertions.assertEquals(1, stopped.size());

			// 全量遍历跨越分页边界：返回实际存活回调条数（不含未落盘脏删除，含未落盘脏新增），无重复且可见脏更新与已驱逐键。
			var seen = new HashMap<Long, Integer>();
			var callbacks = new int[1];
			long walked = table.walkMemory((key, value) -> {
				callbacks[0]++;
				Assertions.assertNull(seen.put(key, value.getV1()), "duplicate key=" + key);
				return true;
			});
			Assertions.assertEquals(total, walked);
			Assertions.assertEquals(total, callbacks[0]);
			Assertions.assertEquals(total, seen.size());
			Assertions.assertFalse(seen.containsKey(2L));
			Assertions.assertEquals(3_333, seen.get(3L));
			Assertions.assertEquals(total, seen.get((long)total));
			Assertions.assertEquals(total + 1, seen.get(total + 1L));
		} finally {
			app.stop();
		}
	}
}
