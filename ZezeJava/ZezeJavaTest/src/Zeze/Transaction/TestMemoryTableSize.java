package Zeze.Transaction;

import org.jspecify.annotations.NullMarked;

import harness.FastServerIds;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Objects;

import Zeze.Application;
import Zeze.Config;
import Zeze.Util.TaskSpec;
import demo.Bean1;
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
		Files.createDirectories(directory);
		var marker = Files.writeString(directory.resolve("previous-start"), "old");
		var app = newApp(CheckpointMode.Immediately);
		var table = new tMemorySize();
		var database = app.addTable("", table);
		Assertions.assertSame(database, app.getDatabase(directory.toString()));
		Assertions.assertTrue(Files.exists(marker));
		try {
			app.start();
			Assertions.assertFalse(Files.exists(marker));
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

			app.removeTable("", dynamic);
			Assertions.assertNull(database.getTable(dynamic.getName()));
			Assertions.assertNull(app.getTable(dynamic.getId()));
		} finally {
			app.stop();
		}
		Assertions.assertFalse(Files.exists(directory));
	}
}
