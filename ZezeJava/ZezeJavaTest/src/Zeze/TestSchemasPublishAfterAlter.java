package Zeze;

import Zeze.Metadata.Schema;
import Zeze.Metadata.SchemaSnapshot;
import Zeze.Metadata.RelationalSchema;
import Zeze.Metadata.SchemaCodecV4;
import static java.util.Objects.requireNonNull;

import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import Zeze.Serialize.ByteBuffer;
import Zeze.Transaction.Database;
import Zeze.Transaction.DatabaseMemory;
import Zeze.Transaction.DatabaseRelationalMapping;
import Zeze.Transaction.TableX;
import Zeze.Util.Cleanup;
import Zeze.Util.KV;
import Zeze.Util.Str;
import demo.Module1.BSimple;
import harness.Fast;
import harness.FastServerIds;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * SchemaSnapshot元数据的发布必须晚于物理DDL：兼容检查阶段保存新版SchemaSnapshot会把
 * 目标状态提前当成"已完成"——其后开表或ALTER临时失败、进程退出，重启读取
 * 的previous已是新版结构，newRelationalTable差分为空，升级被静默跳过
 * （物理表仍旧结构，代码按新列读写持续失败；多表时只有部分表实际升级而
 * 元数据覆盖全部）。检查（assembleAndPrecheckSchema）只判兼容不落盘；DDL全部
 * 成功后由publishSchema发布，DDL成功、发布前崩溃的重启由tryAlter的
 * 物理列幂等过滤兜底重放。
 */
@Fast
public class TestSchemasPublishAfterAlter {



	private static SchemaSnapshot schemas(int variableCount) {
		return schemas(variableCount, "long");
	}

	private static SchemaSnapshot schemas(int variableCount, String type) {
		var s = new SchemaSnapshot.Builder();
		var fields = new java.util.ArrayList<SchemaSnapshot.Field>();
		for (int i = 1; i <= variableCount; i++)
			fields.add(new SchemaSnapshot.Field(i, "v" + i, type));
		s.addBean(new SchemaSnapshot.Bean("PublishDeferredBean", false, fields, java.util.List.of()));
		s.addTable(new SchemaSnapshot.Table("PublishDeferredTable", "long", "PublishDeferredBean"));
		return s.build();
	}

	private static DatabaseRelationalMapping mapping() {
		return new DatabaseRelationalMapping() {
			@Override
			public Zeze.Transaction.Database.Table openRelationalTable(String name) {
				throw new UnsupportedOperationException();
			}

			@Override
			public Map<String, String> getSqlTypeMap() {
				return Map.of("long", "bigint");
			}
		};
	}

	@Test
	void schemaUpgradeCrossesUnsignedMajorBoundary() throws Exception {
		var conf = new Config();
		conf.setNoDatabase(true);
		conf.setServiceManager("disable");
		conf.setServerId(FastServerIds.takeoverPoolNext());
		conf.setDefaultTableConf(new Config.TableConf());
		var app = new Application("UnsignedSchemaVersion", conf);
		var dbConf = new Config.DatabaseConf();
		dbConf.setDatabaseUrl("schemas_publish_deferred_" + conf.getServerId());
		var db = new DatabaseMemory(null, dbConf);
		app.getDatabases().put("", db);
		var lower = Str.parseVersion("32767.65535.65535.65535");
		var higher = Str.parseVersion("32768.0.0.0");
		app.getConfig().setAppVersion(lower);
		app.setSchemas(schemas(1));
		app.assembleAndPrecheckSchema();
		app.publishSchema();

		app.getConfig().setAppVersion(higher);
		var incompatible = schemas(1, "string");
		app.setSchemas(incompatible);
		Assertions.assertThrows(IllegalStateException.class, app::assembleAndPrecheckSchema);
		app.setSchemas(schemas(2));
		app.assembleAndPrecheckSchema();
		app.publishSchema();

		app.getConfig().setAppVersion(lower);
		app.setSchemas(schemas(1));
		Assertions.assertThrows(IllegalStateException.class, app::assembleAndPrecheckSchema,
				"旧版结构与高版本库内元数据不一致时必须拒绝启动");

		app.setSchemas(schemas(2));
		app.assembleAndPrecheckSchema();
		assertEquals(higher, requireNonNull(app.getStoredSchema()).appVersion());
		app.publishSchema();
		app.assembleAndPrecheckSchema();
		assertEquals(higher, requireNonNull(app.getStoredSchema()).appVersion());
	}

	@Test
	public void compatibleCheckDoesNotPublishBeforeAlter() throws Exception {
		var conf = new Config();
		conf.setNoDatabase(true);
		conf.setServiceManager("disable");
		conf.setDefaultTableConf(new Config.TableConf());
		var app = new Application("TestSchemasPublishAfterAlter", conf);
		var dbConf = new Config.DatabaseConf();
		dbConf.setDatabaseUrl("schemas_publish_deferred_" + FastServerIds.takeoverPoolNext());
		var db = new DatabaseMemory(null, dbConf);
		app.getDatabases().put("", db);

		// 种入旧版元数据（B: v1）
		var key = ByteBuffer.Allocate();
		key.WriteString("zeze.Schemas.V4." + conf.getServerId());
		var previousBytes = SchemaCodecV4.encode(schemas(1));
		requireNonNull(db.getDirectOperates()).saveDataWithSameVersion(key, previousBytes, 0);

		// 当前版本增加一列（B: v1+v2），执行兼容检查
		app.setSchemas(schemas(2));
		app.assembleAndPrecheckSchema();

		// 崩溃窗口断言：检查阶段（DDL前）元数据不得被发布——
		// 模拟"ALTER未执行即中断后重启"，重算差分仍应有待加列。
		var current = requireNonNull(app.getSchemaSnapshot());
		var pending = RelationalSchema.build(current, app.getStoredSchema(), mapping(), "PublishDeferredTable");
		assertEquals(1, pending.add.size(),
				"兼容检查不得发布元数据：发布后失败重启拿到空差分，升级被静默跳过");

		// DDL全部成功后发布：重启（从库重读元数据）差分清零
		app.publishSchema();
		var saved = db.getDirectOperates().getDataWithVersion(key);
		var restartPrevious = SchemaCodecV4.decode(requireNonNull(requireNonNull(saved).data));
		var afterPublish = RelationalSchema.build(current, restartPrevious, mapping(), "PublishDeferredTable");
		assertEquals(0, afterPublish.add.size(), "发布后重启差分应为空");
	}

	public static final class StubRelationalTable extends TableX<Long, BSimple> {
		public static final Schema.TableDef SCHEMA = Schema.table("long", BSimple.class);

		StubRelationalTable(int id, String name) {
			super(id, name);
		}

		@Override
		public boolean isRelationalMapping() {
			return true;
		}

		@Override
		public Class<Long> getKeyClass() {
			return Long.class;
		}

		@Override
		public Class<BSimple> getValueClass() {
			return BSimple.class;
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
		public Long decodeKeyResultSet(java.sql.ResultSet rs) {
			return 0L;
		}

		@Override
		public void encodeKeySQLStatement(Zeze.Serialize.SQLStatement st, Long key) {
		}

		@Override
		public BSimple newValue() {
			return new BSimple();
		}
	}

	private static final class RecordingRelationalDatabase extends Database
			implements DatabaseRelationalMapping, Database.Operates {
		final AtomicInteger alterCalls = new AtomicInteger();

		RecordingRelationalDatabase(Application app) {
			super(app, new Config.DatabaseConf());
			setDirectOperates(this);
		}

		@Override
		public Database.Table openTable(String name, int id) {
			throw new UnsupportedOperationException(name);
		}

		@Override
		public Database.Table openRelationalTable(String name) {
			return new Database.AbstractKVTable() {
				@Override public Database getDatabase() { return RecordingRelationalDatabase.this; }
				@Override public boolean isNew() { return false; }
				@Override public void close() {}
				@Override public void drop() {}
				@Override public void tryAlter() { alterCalls.incrementAndGet(); }
				@Override public ByteBuffer find(ByteBuffer key) { return null; }
				@Override public void replace(Database.Transaction t, ByteBuffer key, ByteBuffer value) {}
				@Override public void remove(Database.Transaction t, ByteBuffer key) {}
				@Override public long walk(Zeze.Transaction.TableWalkHandleRaw callback) { return 0; }
				@Override public long walkKey(Zeze.Transaction.TableWalkKeyRaw callback) { return 0; }
				@Override public long walkDesc(Zeze.Transaction.TableWalkHandleRaw callback) { return 0; }
				@Override public long walkKeyDesc(Zeze.Transaction.TableWalkKeyRaw callback) { return 0; }
				@Override public ByteBuffer walk(ByteBuffer exclusiveStartKey, int proposeLimit, Zeze.Transaction.TableWalkHandleRaw callback) { return null; }
				@Override public ByteBuffer walkKey(ByteBuffer exclusiveStartKey, int proposeLimit, Zeze.Transaction.TableWalkKeyRaw callback) { return null; }
				@Override public ByteBuffer walkDesc(ByteBuffer exclusiveStartKey, int proposeLimit, Zeze.Transaction.TableWalkHandleRaw callback) { return null; }
				@Override public ByteBuffer walkKeyDesc(ByteBuffer exclusiveStartKey, int proposeLimit, Zeze.Transaction.TableWalkKeyRaw callback) { return null; }
			};
		}

		@Override
		public Map<String, String> getSqlTypeMap() {
			return Map.of("long", "BIGINT", "int", "INT", "string", "TEXT", "bool", "BOOL");
		}

		@Override
		public Database.Transaction beginTransaction() {
			throw new UnsupportedOperationException();
		}

		@Override
		public void setInUse(int localId, String global) {
		}

		@Override
		public int clearInUse(int localId, String global) {
			return 0;
		}

		@Override
		public DataWithVersion getDataWithVersion(ByteBuffer key) {
			return null;
		}

		@Override
		public KV<Long, Boolean> saveDataWithSameVersion(ByteBuffer key, ByteBuffer data, long version) {
			return KV.create(0L, true);
		}

		@Override
		protected void closeDatabase(Cleanup errors) {
		}
	}

	@Test
	public void olderAppVersionSkipsRelationalTryAlterOnlyWhenSchemaMatches() throws Exception {
		// 1) 库内高版本结构不同（扩宽字段且新增列）：旧版启动必须拒绝且不执行 tryAlter。
		int mismatchServerId = FastServerIds.takeoverPoolNext();
		var mismatchConf = new Config();
		mismatchConf.setServiceManager("disable");
		mismatchConf.setServerId(mismatchServerId);
		mismatchConf.setAppVersion(1);
		mismatchConf.setDefaultTableConf(new Config.TableConf());
		var mismatchDbConf = new Config.DatabaseConf();
		mismatchDbConf.setDatabaseUrl("older_relational_mismatch_" + mismatchServerId);
		mismatchConf.getDatabaseConfMap().put("", mismatchDbConf);
		var mismatchApp = new Application("OlderRelationalMismatch", mismatchConf);
		var mismatchRelDb = new RecordingRelationalDatabase(mismatchApp);
		mismatchApp.getDatabases().put("rel", mismatchRelDb);

		var divergedSchema = new SchemaSnapshot.Builder().appVersion(2)
				.addBean(new SchemaSnapshot.Bean("demo.Module1.BRemoved2", false,
						new SchemaSnapshot.Field(1, "int_1", "int")))
				.addBean(new SchemaSnapshot.Bean(BSimple.class.getName(), false,
						new SchemaSnapshot.Field(1, "int_1", "long"),
						new SchemaSnapshot.Field(2, "long2", "long"),
						new SchemaSnapshot.Field(3, "string3", "string"),
						new SchemaSnapshot.Field(4, "removed", "demo.Module1.BRemoved2"),
						new SchemaSnapshot.Field(99, "newer_only", "long")))
				.addTable(new SchemaSnapshot.Table("t_rel_static", "long", BSimple.class.getName()))
				.build();
		try (var seeder = new DatabaseMemory(null, mismatchDbConf)) {
			seeder.start();
			seeder.requireDirectOperates().saveDataWithSameVersion(
					ByteBuffer.encodeString("zeze.Schemas.V4." + mismatchServerId),
					SchemaCodecV4.encode(divergedSchema), 0);
		}
		mismatchApp.addTable("rel", new StubRelationalTable(900_100, "t_rel_static"));
		try {
			Assertions.assertThrows(IllegalStateException.class, mismatchApp::start);
			assertEquals(0, mismatchRelDb.alterCalls.get(), "结构不一致被拒绝时不得执行 tryAlter");
		} finally {
			mismatchApp.stop();
		}

		// 2) 库内高版本结构完全一致（纯代码回滚）：旧版启动与动态开表均放行且跳过 tryAlter。
		int serverId = FastServerIds.takeoverPoolNext();
		var conf = new Config();
		conf.setServiceManager("disable");
		conf.setServerId(serverId);
		conf.setAppVersion(1);
		conf.setDefaultTableConf(new Config.TableConf());
		var dbConf = new Config.DatabaseConf();
		dbConf.setDatabaseUrl("older_relational_skip_" + serverId);
		conf.getDatabaseConfMap().put("", dbConf);
		var app = new Application("OlderRelationalSkip", conf);
		var relDb = new RecordingRelationalDatabase(app);
		app.getDatabases().put("rel", relDb);

		var staticTable = new StubRelationalTable(900_101, "t_rel_static");
		var dynTable = new StubRelationalTable(900_102, "t_rel_dyn");
		app.addTable("rel", staticTable);
		var allTables = new java.util.ArrayList<>(app.getTables().values());
		allTables.add(dynTable);
		var matchingNewer = new Zeze.Metadata.SchemaAssembler()
				.assemble(allTables)
				.toBuilder().appVersion(2).build();
		try (var seeder = new DatabaseMemory(null, dbConf)) {
			seeder.start();
			seeder.requireDirectOperates().saveDataWithSameVersion(
					ByteBuffer.encodeString("zeze.Schemas.V4." + serverId),
					SchemaCodecV4.encode(matchingNewer), 0);
		}
		try {
			app.start();
			assertEquals(0, relDb.alterCalls.get(), "旧版纯代码回滚启动不得对关系表执行 tryAlter");

			app.openDynamicTable("rel", dynTable);
			assertEquals(0, relDb.alterCalls.get(), "旧版纯代码回滚动态开表不得对关系表执行 tryAlter");

			var untrackedDyn = new StubRelationalTable(900_105, "t_rel_untracked");
			Assertions.assertThrows(IllegalStateException.class, () -> app.openDynamicTable("rel", untrackedDyn),
					"旧版不得打开高版本元数据中不存在的新表");
			assertEquals(0, relDb.alterCalls.get());
		} finally {
			app.stop();
		}

		// 3) 对照：版本不落后于库内元数据时，启动与动态开表均会执行 tryAlter。
		int sameServerId = FastServerIds.takeoverPoolNext();
		var sameConf = new Config();
		sameConf.setServiceManager("disable");
		sameConf.setServerId(sameServerId);
		sameConf.setAppVersion(2);
		sameConf.setDefaultTableConf(new Config.TableConf());
		var sameDbConf = new Config.DatabaseConf();
		sameDbConf.setDatabaseUrl("same_relational_" + sameServerId);
		sameConf.getDatabaseConfMap().put("", sameDbConf);
		var sameApp = new Application("SameRelationalAlter", sameConf);
		var sameRelDb = new RecordingRelationalDatabase(sameApp);
		sameApp.getDatabases().put("rel", sameRelDb);
		var sameStatic = new StubRelationalTable(900_103, "t_rel_static_same");
		sameApp.addTable("rel", sameStatic);
		try {
			sameApp.start();
			assertEquals(1, sameRelDb.alterCalls.get(), "同版本启动应对关系表执行 tryAlter");
			var sameDyn = new StubRelationalTable(900_104, "t_rel_dyn_same");
			sameApp.openDynamicTable("rel", sameDyn);
			assertEquals(2, sameRelDb.alterCalls.get(), "同版本动态开表应对关系表执行 tryAlter");
		} finally {
			sameApp.stop();
		}
	}
}
