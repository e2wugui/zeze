package Zeze;

import harness.FastServerIds;
import java.nio.file.Path;
import org.rocksdb.RocksDBException;
import java.util.HashMap;

import Zeze.Application;
import Zeze.Config;
import Zeze.Transaction.Database;
import Zeze.Transaction.DatabaseRocksDb;
import harness.Fast;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 构造不占用目录，启动失败释放已打开的物理库。 */
@Fast
public class TestCreateDatabaseClosesOnFailure {
	// 独立serverId+url：@Fast类并行时避免本地RocksCache目录互撞。
	private static final int SERVER_ID = FastServerIds.TEST_CREATE_DATABASE_CLOSES_ON_FAILURE;

	@TempDir
	Path tempDir;

	private Application app;

	@BeforeEach
	public void setUp() throws Exception {
		var conf = new Config();
		conf.setServiceManager("disable");
		conf.setServerId(SERVER_ID);
		conf.setDefaultTableConf(new Config.TableConf()); // 裸Config不会补默认值
		var dbConf = new Config.DatabaseConf();
		dbConf.setDatabaseType(Config.DbType.Memory);
		dbConf.setDatabaseUrl(FastServerIds.URL_TEST_CREATE_DATABASE);
		conf.getDatabaseConfMap().put("", dbConf);
		app = new Application("TestCreateDatabaseClosesOnFailure", conf);
		app.start();
	}

	@AfterEach
	public void tearDown() throws Exception {
		if (app.getStartState() != Application.StartState.eStopped)
			app.stop(); // 已停实例幂等
	}

	private Config.DatabaseConf rocksConf(String name, Path dir) {
		var dbConf = new Config.DatabaseConf();
		dbConf.setName(name);
		dbConf.setDatabaseType(Config.DbType.RocksDb);
		dbConf.setDatabaseUrl(dir.toString());
		return dbConf;
	}

	@Test
	public void testPartialFailureClosesCreatedDatabases() throws Exception {
		var target = new Config();
		target.setDefaultTableConf(new Config.TableConf());
		target.setServiceManager("disable");
		target.setServerId(SERVER_ID);
		target.getDatabaseConfMap().put("", rocksConf("", tempDir.resolve("ok")));
		target.getDatabaseConfMap().put("other", rocksConf("other", tempDir.resolve("other")));
		var candidate = new Application("partialStart", target);
		var configured = candidate.getDatabases().values().stream()
				.filter(db -> !db.getConf().isDisableOperates()).toList();
		var first = configured.get(0).getConf();
		var holder = new DatabaseRocksDb(app, configured.get(1).getConf());
		holder.start();
		try {
			Thread.currentThread().interrupt();
			try {
				assertThrows(RocksDBException.class, candidate::start);
				assertTrue(Thread.currentThread().isInterrupted());
			} finally {
				Thread.interrupted();
			}
			assertTrue(java.nio.file.Files.exists(Path.of(first.getDatabaseUrl(), "CURRENT")));
			var probe = new DatabaseRocksDb(app, first);
			probe.start();
			probe.close();
		} finally {
			holder.close();
			candidate.stop();
		}
	}

	/** 全部成功：不关闭（所有权移交调用方，Application.stop自会关），行为不回归。 */
	@Test
	public void testSuccessDoesNotClose() throws Exception {
		var okDir = tempDir.resolve("create_db_ok2");
		var target = new Config();
		target.setDefaultTableConf(new Config.TableConf());
		target.getDatabaseConfMap().put("ok2", rocksConf("ok2", okDir));

		var map = new HashMap<String, Database>();
		target.createDatabase(app, map);
		try {
			assertTrue(map.containsKey("ok2"), "成功路径必须把建好的Database交给调用方");
			map.get("ok2").start();
			var probe = map.get("ok2").openTable("ownership_probe", 1);
			try {
				assertTrue(probe.isNew(), "调用方必须仍能创建新表");
			} finally {
				probe.close();
			}
		} finally {
			for (var db : map.values())
				db.close();
		}
		var probe = new DatabaseRocksDb(app, rocksConf("ok2", okDir));
		probe.start();
		probe.close();
	}
}
