package Zeze.History;

import harness.Extra;
import Zeze.Application;
import Zeze.Config;
import Zeze.Serialize.ByteBuffer;
import Zeze.Transaction.Collections.LogMap1;
import Zeze.Transaction.Collections.LogSortedMap1;
import Zeze.Transaction.Collections.Map1Meta;
import Zeze.Transaction.Collections.SortedMap1Meta;
import Zeze.Transaction.Log;
import Zeze.Transaction.LogRegistry;
import Zeze.Transaction.TableDynamic;
import demo.Module1.BValue;
import harness.Fast;
import harness.FastServerIds;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

/** 动态开表后，Java 接收端可以注册新表的日志解码工厂。 */
@Fast
@Extra
public class TestDynamicTableLogRegistry {

	// 独立serverId+派生url：@Fast类并行时DatabaseMemory静态Map按url分桶互撞规避。
	private static final int SERVER_ID = FastServerIds.TEST_DYNAMIC_TABLE_LOG_REGISTRY;

	private static void assertDecodes(Log log) {
		var bb = ByteBuffer.Allocate();
		log.encode(bb);
		Assertions.assertInstanceOf(log.getClass(), LogRegistry.decode(log.getTypeId(), log.getVariableId(), bb));
		Assertions.assertEquals(0, bb.size());
	}

	private static Application newApp() throws Exception {
		var conf = new Config();
		conf.setServiceManager("disable");
		conf.setTakeoverMode("off");
		conf.setServerId(SERVER_ID);
		conf.setDefaultTableConf(new Config.TableConf());
		var dbConf = new Config.DatabaseConf();
		dbConf.setDatabaseUrl("dynamic_table_log_registry_" + SERVER_ID);
		conf.getDatabaseConfMap().put("", dbConf);
		return new Application("TestDynamicTableLogRegistry", conf);
	}

	@Test
	public void testDynamicTableCollectionLogsRegisteredOnOpen() throws Exception {
		var app = newApp();
		try {
			app.start(); // 启动闭包注册完毕；不含 BValue（demo 模块未挂载）

			var mapLog = new LogMap1<>(0, null, Map1Meta.get(Long.class, Long.class), null);
			var sortedMapLog = new LogSortedMap1<>(0, null, null, SortedMap1Meta.get(Integer.class, Integer.class), null);

			// 运行期动态开表（TableDynamic 构造器内即 openDynamicTable）。
			var table = new TableDynamic<Long, BValue>(app, "TestDynamicTableLogRegistry_t1",
				key -> {
					var bb = ByteBuffer.Allocate();
					bb.WriteLong(key);
					return bb;
				},
				bb -> bb.ReadLong(),
				BValue::new, false, null, Long.class, BValue.class);

			Helper.registerTableLogs(table);
			assertDecodes(mapLog);
			assertDecodes(sortedMapLog);
		} finally {
			app.stop();
		}
	}
}
