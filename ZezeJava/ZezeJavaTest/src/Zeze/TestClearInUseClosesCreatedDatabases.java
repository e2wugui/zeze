package Zeze;

import harness.FastServerIds;
import java.nio.file.Files;
import java.nio.file.Path;
import org.rocksdb.RocksDBException;
import javax.xml.parsers.DocumentBuilderFactory;

import Zeze.Application;
import Zeze.Config;
import Zeze.Transaction.DatabaseRocksDb;
import harness.Fast;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 独立清理遍历所有已配置数据库（不触碰本地库），并在完成或失败时释放全部目录锁。 */
@Fast
public class TestClearInUseClosesCreatedDatabases {
	// 独立serverId+url：@Fast类并行时避免本地RocksCache目录互撞。
	private static final int SERVER_ID = FastServerIds.TEST_CLEAR_IN_USE_CLOSES_CREATED_DATABASES;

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
		dbConf.setDatabaseUrl(FastServerIds.URL_TEST_CLEAR_IN_USE);
		conf.getDatabaseConfMap().put("", dbConf);
		app = new Application("TestClearInUseClosesCreatedDatabases", conf);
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

	private static void setDefaultDatabase(Config config, String name) throws Exception {
		var document = DocumentBuilderFactory.newInstance().newDocumentBuilder().newDocument();
		var table = document.createElement("TableConf");
		table.setAttribute("DatabaseName", name);
		new Config.TableConf(config, table); // 无 Name 的 TableConf 是默认表配置。
	}

	@org.junit.jupiter.params.ParameterizedTest(name = "secondary={0}")
	@org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
	public void testStandaloneClearsAllConfiguredDatabasesAndSkipsLocal(boolean secondary) throws Exception {
		var defaultDir = tempDir.resolve("a2_default");
		var secondaryDir = tempDir.resolve("a2_secondary");
		var target = new Config();
		target.setServerId(SERVER_ID + 10_000);
		setDefaultDatabase(target, "default");
		target.getDatabaseConfMap().put("default", rocksConf("default", defaultDir));
		if (secondary)
			target.getDatabaseConfMap().put("secondary", rocksConf("secondary", secondaryDir));

		target.clearInUseAndIAmSureAppStopped(app);

		assertTrue(Files.exists(defaultDir.resolve("CURRENT")), "默认库必须被打开并执行清理");
		assertFalse(Files.exists(Path.of("zeze_local_" + target.getServerId())), "独立清理不得创建或触碰本地库");

		var defaultAgain = new DatabaseRocksDb(app, rocksConf("default", defaultDir));
		defaultAgain.start();
		defaultAgain.close();
		if (secondary) {
			assertTrue(Files.exists(secondaryDir.resolve("CURRENT")), "非默认库必须同样被打开并执行清理");
			var probe = new DatabaseRocksDb(app, rocksConf("secondary", secondaryDir));
			probe.start();
			probe.close();
		}
	}

	/** 建一半失败（第二个后端目录被外部持有）：已建实例也必须在异常路径被关，不泄漏目录锁。 */
	@Test
	public void testPartialBuildFailureClosesCreatedBatch() throws Exception {
		var target = new Config();
		setDefaultDatabase(target, "ok");
		target.getDatabaseConfMap().put("ok", rocksConf("ok", tempDir.resolve("ok")));
		target.getDatabaseConfMap().put("other", rocksConf("other", tempDir.resolve("other")));
		// Config 按 values() 建库。冻结配置后占用第二项，不能假定插入顺序。
		var configs = target.getDatabaseConfMap().values().iterator();
		var first = configs.next();
		var holder = new DatabaseRocksDb(app, configs.next());
		holder.start();
		try {
			// 真实第二库锁冲突。用中断结束生产退避，清除标志后再验证第一库可重开。
			Thread.currentThread().interrupt();
			try {
				assertThrows(RocksDBException.class, () -> target.clearInUseAndIAmSureAppStopped(app));
				assertTrue(Thread.currentThread().isInterrupted(), "open retry must restore the interrupt flag");
			} finally {
				Thread.interrupted();
			}
			assertTrue(Files.exists(Path.of(first.getDatabaseUrl(), "CURRENT")), "失败前必须已打开第一库");
			var probe = new DatabaseRocksDb(app, first);
			probe.start();
			probe.close();
		} finally {
			holder.close();
		}
	}

	/** 调用方自有实例走clearInUse(map)：所有权在调用方，方法不得关闭（app停机序列自会关）。 */
	@Test
	public void testCallerOwnedDatabasesNotClosed() throws Exception {
		var conf = new Config();
		var dbConf = rocksConf("owned", tempDir.resolve("owned"));
		var owned = new DatabaseRocksDb(app, dbConf);
		owned.start();
		try {
			var databases = new java.util.HashMap<String, Zeze.Transaction.Database>();
			databases.put("owned", owned);
			conf.clearInUse(databases);
			var probe = owned.openTable("ownership_probe", 1);
			try {
				assertTrue(probe.isNew(), "调用方必须仍能创建新表");
			} finally {
				probe.close();
			}
		} finally {
			owned.close();
		}
		var probe = new DatabaseRocksDb(app, dbConf);
		probe.start();
		probe.close();
		conf.clearInUse(app.getDatabases());
		assertEquals(0L, app.newProcedure(() -> 0L, "ClearInUse.StillAlive").call());
	}
}
