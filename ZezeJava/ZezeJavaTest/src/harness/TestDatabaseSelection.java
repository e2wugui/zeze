package harness;

import Zeze.Application;
import Zeze.Config;
import Zeze.Transaction.DatabaseMemory;
import Zeze.Transaction.DatabaseMongoDb;
import Zeze.Transaction.DatabaseMySql;
import Zeze.Transaction.DatabasePostgreSQL;
import Zeze.Transaction.DatabaseRocksDb;
import Zeze.Transaction.DatabaseSqlServer;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertInstanceOf;

/** 可带 -PzezeTestDatabase 运行：普通生产入口必须忽略测试属性，不连接所选 JDBC 后端。 */
public class TestDatabaseSelection {
	private static Config config() {
		var config = new Config();
		config.setNoDatabase(true);
		config.setServiceManager("disable");
		// 与使用默认 serverId 的 demo.App 分离，避免共享本地持久化目录。
		config.setServerId(FastServerIds.TEST_DATABASE_SELECTION);
		config.getDatabaseConfMap().put("", new Config.DatabaseConf());
		return config;
	}

	@Test
	public void plainApplicationUsesConfiguredMemoryBackend() throws Exception {
		var app = new Application("TestDatabaseSelection", config());
		try {
			app.start();
			assertInstanceOf(DatabaseMemory.class, app.getDatabase(""));
		} finally {
			app.stop();
		}
	}

	@Test
	public void preparedApplicationUsesSelectedBackend() throws Exception {
		var backend = System.getProperty("zeze.test.database", "Memory");
		var config = config();
		var app = new Application("TestDatabaseSelection", TestDatabaseConfig.apply(config));
		try {
			app.start();
			var provider = TestDatabaseConfig.extension(backend);
			if (provider != null) {
				provider.verify(app.getDatabase(""),
						!"off".equalsIgnoreCase(System.getProperty(TestEnvLauncherListener.ENV_OFF_PROPERTY)));
				return;
			}
			var expectedClass = switch (backend) {
				case "MySql" -> DatabaseMySql.class;
				case "PostgreSQL" -> DatabasePostgreSQL.class;
				case "SqlServer" -> DatabaseSqlServer.class;
				case "RocksDb" -> DatabaseRocksDb.class;
				case "MongoDb" -> DatabaseMongoDb.class;
				default -> DatabaseMemory.class;
			};
			assertInstanceOf(expectedClass, app.getDatabase(""));
		} finally {
			app.stop();
		}
	}
}
