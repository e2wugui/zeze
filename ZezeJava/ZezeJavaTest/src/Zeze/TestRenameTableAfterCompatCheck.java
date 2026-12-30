package Zeze;

import harness.FastServerIds;
import java.util.ArrayList;

import Zeze.Builtin.Timer.tNodes;
import Zeze.Metadata.SchemaAssembler;
import Zeze.Metadata.SchemaCodecV4;
import Zeze.Metadata.SchemaSnapshot;
import Zeze.Serialize.ByteBuffer;
import Zeze.Transaction.Database;
import Zeze.Transaction.Procedure;
import Zeze.Transaction.TableDynamic;
import demo.Module1.tMemorySize;
import harness.Fast;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Z2-F1回归：兼容检查的renameTable副作用原先在首个循环内逐表执行，
 * 先于失败的兼容检查提交——兼容失败抛异常后rename已生效且重试不幂等
 * （原表已被改名），失败后重启永久失败。修复：先全量判定兼容，全部通过后
 * 再统一执行renameTable。用记录型Database观测rename调用时序。
 */
@Fast
public class TestRenameTableAfterCompatCheck {
	private static final String T_UPGRADE = "Z2F1UpgradeTable"; // 版本升级（触发rename）
	private static final String T_BREAK = "Z2F1BreakTable"; // 不兼容（value int→string）

	private Application app;
	private RecordingDb db;

	/** 仅记录renameTable调用的最小Database实现。 */
	static class RecordingDb extends Database {
		final ArrayList<String> renames = new ArrayList<>();

		RecordingDb(Application zeze, Config.DatabaseConf conf) {
			super(zeze, conf);
			setDirectOperates(zeze.getDatabase("").requireDirectOperates());
		}

		@Override
		public Database.Table openTable(String name, int id) {
			throw new UnsupportedOperationException("not used in this test");
		}

		@Override
		public Database.Transaction beginTransaction() {
			throw new UnsupportedOperationException("not used in this test");
		}

		@Override
		public void renameTable(String tableOldName, String tableNewName) {
			renames.add(tableOldName + "->" + tableNewName);
		}
	}

	@BeforeEach
	public void setUp(org.junit.jupiter.api.TestInfo test) throws Exception {
		var conf = new Config();
		conf.setServiceManager("disable");
		conf.setServerId(FastServerIds.TEST_RENAME_TABLE_AFTER_COMPAT_CHECK);
		conf.setDefaultTableConf(new Config.TableConf());
		var dbConf = new Config.DatabaseConf();
		dbConf.setDatabaseType(Config.DbType.Memory);
		dbConf.setDatabaseUrl(FastServerIds.URL_TEST_RENAME_TABLE + "_" + test.getTestMethod().orElseThrow().getName());
		conf.getDatabaseConfMap().put("", dbConf);
		app = new Application("TestRenameTableAfterCompatCheck", conf);
	}

	private void startWith(SchemaSnapshot current) throws Exception {
		app.setSchemas(current);
		app.start();
		// 替换默认库为记录型：应用按TableConf的databaseName("")取库。
		db = new RecordingDb(app, app.getDatabase("").getConf());
		app.getDatabases().put("", db);
	}

	@AfterEach
	public void tearDown() throws Exception {
		if (app.getStartState() != Application.StartState.eStopped)
			app.stop();
	}

	private static SchemaSnapshot schemas(int upgradeVersion, String breakValueType) {
		var s = new SchemaSnapshot.Builder();
		s.addTable(new SchemaSnapshot.Table(T_UPGRADE, "long", "int", upgradeVersion));
		s.addTable(new SchemaSnapshot.Table(T_BREAK, "long", breakValueType, 0));
		return s.build();
	}

	private void checkUpgrade(SchemaSnapshot previous, SchemaSnapshot current) throws Exception {
		startWith(current);
		checkAgainst(previous);
	}

	private void checkAgainst(SchemaSnapshot previous) throws Exception {
		var key = ByteBuffer.encodeString("zeze.Schemas.V4." + app.getConfig().getServerId());
		var ops = db.requireDirectOperates();
		var stored = java.util.Objects.requireNonNull(ops.getDataWithVersion(key));
		assertTrue(ops.saveDataWithSameVersion(key, SchemaCodecV4.encode(previous), stored.version).getValue());
		app.assembleAndPrecheckSchema();
	}

	@Test
	public void backupUsesRegisteredDatabaseBeforeTableOpen() throws Exception {
		startWith(new SchemaSnapshot.Builder().build());
		var other = new RecordingDb(app, db.getConf());
		app.getDatabases().put("other", other);
		var table = new tNodes("_backup_route");
		app.addTable("other", table);
		var snapshot = new SchemaAssembler().assemble(java.util.List.of(table));
		var def = snapshot.tables().get(table.getName());
		var old = new SchemaSnapshot.Table(def.name(), def.keyName(), def.valueName(), def.version() - 1);
		checkAgainst(new SchemaSnapshot(0, java.util.Map.of(old.name(), old), snapshot.beans()));
		assertTrue(db.renames.isEmpty(), "默认库不应备份注册在其他库的表");
		assertEquals(java.util.List.of(old.name() + "->zeze_backup_" + old.name() + "_" + old.version()), other.renames);
	}

	/** 兼容检查失败时：异常抛出且renameTable一次都不能执行（副作用不得先于失败的检查提交）。 */
	@Test
	public void testIncompatibleThrowsBeforeAnyRename() {
		var previous = schemas(0, "int");
		var current = schemas(1, "string"); // T_BREAK不兼容 + T_UPGRADE版本升级

		var ex = assertThrows(IllegalStateException.class, () -> checkUpgrade(previous, current));
		assertTrue(ex.getMessage().contains("Incompatible"), "必须因不兼容而失败: " + ex.getMessage());
		assertEquals(0, db.renames.size(),
				"兼容检查失败时renameTable不得执行（修复前T_UPGRADE的rename已在首个循环内先提交，"
						+ "重试不幂等，失败后重启永久失败）");
	}

	@Test
	public void conflictingDeletedFieldsPreventBackup() {
		var previous = schemas(0, "int").toBuilder();
		var current = schemas(1, "int").toBuilder();
		current.addBean(new SchemaSnapshot.Bean("Merged", false));
		for (var type : java.util.List.of("int", "string")) {
			var old = new SchemaSnapshot.Bean("Old_" + type, false, new SchemaSnapshot.Field(1, "removed", type));
			previous.addBean(old);
			previous.addTable(new SchemaSnapshot.Table("History_" + type, "long", old.name()));
			current.addTable(new SchemaSnapshot.Table("History_" + type, "long", "Merged"));
		}
		var ex = assertThrows(IllegalStateException.class, () -> checkUpgrade(previous.build(), current.build()));
		assertTrue(ex.getMessage().contains("conflicting history for field 1"), ex::getMessage);
		assertTrue(db.renames.isEmpty());
	}

	/** 全部兼容时：版本升级表统一rename，时序调整为检查全部通过之后（行为保留）。 */
	@Test
	public void testCompatibleRenamesAfterCheck() throws Exception {
		var previous = schemas(0, "int");
		var current = schemas(1, "int"); // 全兼容 + T_UPGRADE版本升级

		checkUpgrade(previous, current);
		assertEquals(1, db.renames.size(), "版本升级表必须恰rename一次");
		assertTrue(db.renames.get(0).equals(T_UPGRADE + "->zeze_backup_" + T_UPGRADE + "_0"),
				"rename目标名保持既有格式: " + db.renames.get(0));
	}

	@Test
	public void testMemoryTableChecksCompatibilityWithoutRenamingStorage() throws Exception {
		startWith(schemas(1, "int"));
		var table = new TableDynamic<>(app, T_UPGRADE, new tMemorySize());
		assertEquals(Procedure.Success, app.newProcedure(() -> {
			table.getOrAdd(1L).setV1(42);
			return Procedure.Success;
		}, "memory-schema.seed").call());
		app.checkpointRun();

		checkAgainst(schemas(0, "int"));
		assertTrue(db.renames.isEmpty());
		assertEquals(42, table.selectFromDatabase(1L).getV1());
	}
}
