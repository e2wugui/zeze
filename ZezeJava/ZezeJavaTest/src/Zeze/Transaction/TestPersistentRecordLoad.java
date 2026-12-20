package Zeze.Transaction;

import static java.util.Objects.requireNonNull;

import org.jspecify.annotations.Nullable;

import java.nio.file.Path;

import harness.Fast;
import harness.FastServerIds;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import Zeze.Application;
import Zeze.Config;
import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import Zeze.Services.GlobalCacheManagerConst;
import Zeze.Util.FuncLong;

@Fast
public class TestPersistentRecordLoad {
	@TempDir
	Path tempDir;

	private @Nullable Application app;
	private @Nullable Values table;

	private void startApp(boolean includeSecondary) throws Exception {
		var config = new Config();
		config.setServiceManager("disable");
		config.setCheckpointMode(CheckpointMode.Table);
		config.setCheckpointPeriod(3_600_000);
		config.setServerId(FastServerIds.TEST_PERSISTENT_RECORD_LOAD);
		config.setDefaultTableConf(new Config.TableConf());
		var dbConf = new Config.DatabaseConf();
		dbConf.setDatabaseType(Config.DbType.RocksDb);
		dbConf.setDatabaseUrl(tempDir.resolve("dbhome").toString());
		config.getDatabaseConfMap().put("", dbConf);
		if (includeSecondary) {
			var secondary = new Config.DatabaseConf();
			secondary.setName("secondary");
			secondary.setDatabaseType(Config.DbType.RocksDb);
			secondary.setDatabaseUrl(tempDir.resolve("secondary").toString());
			config.getDatabaseConfMap().put("secondary", secondary);
		}

		app = new Application("TestPersistentRecordLoad", config);
		table = new Values();
		app.addTable("", table);
		app.start();
	}

	private void write(Database.Table destination, long key, long value) throws Exception {
		var bean = new Value();
		bean.value = value;
		try (var transaction = destination.getDatabase().beginTransaction()) {
			destination.replace(transaction, requireNonNull(table).encodeKey(key), ByteBuffer.encode(bean));
			transaction.commit();
		}
	}

	@Test
	public void rejectedRemovalPreservesRegistrationAndFinalCheckpoint() throws Exception {
		startApp(false);
		var application = requireNonNull(app);
		var values = requireNonNull(table);
		try {
			var db = application.getDatabase("");
			var value = new Value();
			value.value = 42;
			Assertions.assertEquals(Procedure.Success, application.newProcedure(() -> {
				values.put(1L, value);
				return Procedure.Success;
			}, "writeBeforeRemoval").call());
			Assertions.assertNull(values.selectFromDatabase(1L));
			Assertions.assertThrows(IllegalStateException.class, () -> application.removeTable("", values));
			Assertions.assertThrows(IllegalStateException.class, () -> db.removeTable(values));
			application.removeTable("", new Values()); // 同 ID 不同对象不能移除原表。
			Assertions.assertSame(values, application.getTable(values.getId()));
			Assertions.assertSame(values, application.getTable(values.getName()));
			Assertions.assertSame(values, db.getTable(values.getName()));
			Assertions.assertEquals(42, requireNonNull(values.selectCopy(1L)).value);
		} finally {
			application.stop();
		}
		application.removeTable("", values);
		Assertions.assertNull(application.getTable(values.getId()));
		Assertions.assertFalse(values.isOpen());

		startApp(false);
		try {
			Assertions.assertEquals(42, requireNonNull(requireNonNull(table).selectFromDatabase(1L)).value);
		} finally {
			requireNonNull(app).stop();
		}
	}

	@Test
	public void readsAndDeletesOnlyUseTheConfiguredDatabase() throws Exception {
		startApp(true);
		var application = requireNonNull(app);
		try {
			var values = requireNonNull(table);
			long key = 1L;
			var other = new Storage<>(values, application.getDatabase("secondary"), values.getName());
			write(other.getDatabaseTable(), key, 100);
			Assertions.assertTrue(other.containsKey(key));
			Assertions.assertNotNull(other.find(key));

			Assertions.assertEquals(Procedure.Success, application.newProcedure(() -> {
				Assertions.assertNull(values.get(key));
				return Procedure.Success;
			}, "TestPersistentRecordLoad.missing").call());
			application.checkpointRun();
			Assertions.assertNull(values.selectFromDatabase(key));

			write(requireNonNull(values.getStorage()).getDatabaseTable(), key + 1, 200);
			write(other.getDatabaseTable(), key + 1, 300);
			Assertions.assertEquals(Procedure.Success, application.newProcedure(() -> {
				Assertions.assertEquals(200, requireNonNull(values.get(key + 1)).value);
				values.remove(key + 1);
				return Procedure.Success;
			}, "TestPersistentRecordLoad.remove").call());
			application.checkpointRun();
			Assertions.assertNull(values.selectFromDatabase(key + 1));
			Assertions.assertEquals(300, requireNonNull(other.find(key + 1)).value);
		} finally {
			application.stop();
		}
	}

	private long read(long key, final long[] out) {
		return requireNonNull(app).newProcedure((FuncLong)() -> {
			var v = requireNonNull(table).get(key);
			if (v != null)
				out[0] = v.value;
			return 0L;
		}, "TestPersistentRecordLoad.read").call();
	}

	@Test
	public void testInvalidatedRecordReloadsLatestValue() throws Exception {
		startApp(false);
		try {
			long key = 4L;
			var primary = requireNonNull(requireNonNull(table).getStorage()).getDatabaseTable();
			write(primary, key, 100);
			var copied = requireNonNull(table).selectCopy(key);
			Assertions.assertNotNull(copied);
			Assertions.assertEquals(100, copied.value);
			var record = requireNonNull(requireNonNull(table.getCache()).get(key));
			Assertions.assertFalse(record.getDirty());

			record.setState(GlobalCacheManagerConst.StateInvalid);
			write(primary, key, 200);
			var out = new long[1];
			Assertions.assertEquals(Procedure.Success, read(key, out));
			Assertions.assertEquals(200, out[0], "降级后重读必须看到远端最新值");
		} finally {
			requireNonNull(app).stop();
		}
	}

	private Record1<Long, Value> isolatedDirtyRecord(long key) throws Exception {
		Assertions.assertEquals(Procedure.Success, read(key, new long[1]));
		var record = requireNonNull(requireNonNull(table).getCache()).get(key);
		Assertions.assertNotNull(record);
		var bean = new Value();
		bean.value = 555;
		record.setSoftValue(bean);
		record.setDirty();
		Assertions.assertTrue(record.getDirty());
		Assertions.assertNull(record.getRelativeRecordSet().getRecordSet());
		Assertions.assertNull(table.selectFromDatabase(key));
		return record;
	}

	@Test
	public void readRegistersIsolatedDirtyRecordForCheckpoint() throws Exception {
		startApp(false);
		try {
			long key = 5L;
			var record = isolatedDirtyRecord(key);
			var out = new long[1];
			Assertions.assertEquals(Procedure.Success, read(key, out));
			Assertions.assertEquals(555, out[0]);
			Assertions.assertNotNull(record.getRelativeRecordSet().getRecordSet());
			requireNonNull(app).checkpointRun();
			Assertions.assertFalse(record.getDirty());
			var stored = requireNonNull(table).selectFromDatabase(key);
			Assertions.assertNotNull(stored);
			Assertions.assertEquals(555, stored.value);
		} finally {
			requireNonNull(app).stop();
		}
	}

	@Test
	public void testFlushWhenReduceDefensivelyFlushesIsolatedDirtyRecord() throws Exception {
		startApp(false);
		try {
			long key = 5L;
			var record = isolatedDirtyRecord(key);

			RelativeRecordSet.flushWhenReduce(record, requireNonNull(requireNonNull(app).getCheckpoint()));

			Assertions.assertFalse(record.getDirty(), "flushWhenReduce 必须刷盘并清除孤立脏记录的脏标记");
			var persisted = requireNonNull(table).selectFromDatabase(key);
			Assertions.assertNotNull(persisted, "孤立脏记录降级前必须落库");
			Assertions.assertEquals(555, persisted.value);
		} finally {
			requireNonNull(app).stop();
		}
	}

	// ---------------------------------------------------------------
	// 测试用表和值类型
	// ---------------------------------------------------------------

	public static final class Value extends Bean {
		public long value;

		@Override
		public void encode(ByteBuffer bb) {
			bb.WriteLong(value);
		}

		@Override
		public void decode(IByteBuffer bb) {
			value = bb.ReadLong();
		}

		@Override
		public Bean copy() {
			var c = new Value();
			c.value = value;
			return c;
		}
	}

	/** 最小 TableX 实现（Long key → Value），非内存表（RocksDb存储）。 */
	public static final class Values extends TableX<Long, Value> {
		public Values() {
			super(731302, "UnitTest_TestPersistentRecordLoad_Values");
		}

		@Override
		public Class<Long> getKeyClass() {
			return Long.class;
		}

		@Override
		public Class<Value> getValueClass() {
			return Value.class;
		}

		@Override
		public Long decodeKey(ByteBuffer bb) {
			return bb.ReadLong();
		}

		@Override
		public ByteBuffer encodeKey(Long key) {
			var bb = ByteBuffer.Allocate(8);
			bb.WriteLong(key);
			return bb;
		}

		@Override
		public Long decodeKeyResultSet(java.sql.ResultSet rs) throws java.sql.SQLException {
			return rs.getLong("__key");
		}

		@Override
		public void encodeKeySQLStatement(Zeze.Serialize.SQLStatement st, Long key) {
			st.appendLong("__key", key);
		}

		@Override
		public Value newValue() {
			return new Value();
		}
	}
}
