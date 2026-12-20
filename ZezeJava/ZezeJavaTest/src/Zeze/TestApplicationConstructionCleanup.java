package Zeze;

import java.nio.file.Path;
import Zeze.Transaction.DatabaseRocksDb;
import harness.Fast;
import harness.FastServerIds;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

@Fast
public class TestApplicationConstructionCleanup {
	@TempDir
	Path directory;

	private static Config config() {
		var config = new Config();
		config.setServiceManager("disable");
		config.setServerId(FastServerIds.TEST_APPLICATION_CONSTRUCTION_CLEANUP);
		config.setDefaultTableConf(new Config.TableConf());
		config.setTakeoverMode("invalid-construction-test");
		return config;
	}

	@Test
	void missingOptionalBackendNamesTheRequiredModule() throws Exception {
		var conf = new Config();
		conf.setNoDatabase(true);
		conf.setServiceManager("disable");
		var app = new Application("MissingBackend", conf);
		var thread = Thread.currentThread();
		var loader = thread.getContextClassLoader();
		try {
			app.start();
			var db = new Config.DatabaseConf();
			db.setDatabaseType(Config.DbType.Dbh2);
			// 测试进程本身带有 Dbh2，限制本次 ServiceLoader 查找只能看到 JDK 模块。
			thread.setContextClassLoader(ClassLoader.getPlatformClassLoader());
			var failure = assertThrows(IllegalStateException.class, () -> Config.createDatabase(app, db));
			assertTrue(failure.getMessage().contains("DatabaseType=Dbh2"));
		} finally {
			thread.setContextClassLoader(loader);
			app.stop();
		}
	}

	@Test
	void laterComponentFailureReleasesDatabaseDirectory() throws Exception {
		var conf = config();
		var dbConf = new Config.DatabaseConf();
		dbConf.setDatabaseType(Config.DbType.RocksDb);
		dbConf.setDatabaseUrl(directory.resolve("database").toString());
		conf.getDatabaseConfMap().put("", dbConf);
		var failure = assertThrows(IllegalStateException.class, () -> new Application("ConstructionCleanup", conf));
		assertTrue(failure.getMessage().contains("TakeoverMode"));
		assertTrue(java.nio.file.Files.exists(directory.resolve("database/CURRENT")));
		var reopened = new DatabaseRocksDb(null, dbConf);
		reopened.close();
	}

	@Test
	void laterComponentFailureClosesEveryDatabaseAndPreservesCause() throws Exception {
		var conf = config();
		for (var name : new String[]{"", "second"}) {
			var database = new Config.DatabaseConf();
			database.setName(name);
			database.setDatabaseType(Config.DbType.RocksDb);
			database.setDatabaseUrl(directory.resolve(name.isEmpty() ? "first" : name).toString());
			conf.getDatabaseConfMap().put(name, database);
		}
		var failure = assertThrows(IllegalStateException.class,
				() -> new Application("ConstructionCleanupOrder", conf));
		assertTrue(failure.getMessage().contains("TakeoverMode"));
		for (var database : conf.getDatabaseConfMap().values()) {
			assertTrue(java.nio.file.Files.exists(Path.of(database.getDatabaseUrl(), "CURRENT")), database.getName());
			var reopened = new DatabaseRocksDb(null, database);
			reopened.close();
		}
	}
}
