package Zeze;

import Zeze.Metadata.SchemaSnapshot;
import Zeze.Metadata.RelationalSchema;
import Zeze.Metadata.SchemaCodecV4;
import static java.util.Objects.requireNonNull;

import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import Zeze.Serialize.ByteBuffer;
import Zeze.Transaction.DatabaseMemory;
import Zeze.Transaction.DatabaseRelationalMapping;
import Zeze.Util.Str;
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
}
