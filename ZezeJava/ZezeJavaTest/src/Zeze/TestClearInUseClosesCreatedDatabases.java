package Zeze;

import harness.FastServerIds;
import java.nio.file.Files;
import java.nio.file.Path;
import javax.xml.parsers.DocumentBuilderFactory;

import Zeze.Application;
import Zeze.Config;
import Zeze.Transaction.DatabaseRocksDb;
import harness.Fast;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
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

	/** 独立建库形态自建的RocksDb在调用结束后必须已close（目录锁释放，同目录可再开）。 */
	@Test
	public void testStandaloneClosesCreatedRocksDb() throws Exception {
		var target = new Config();
		setDefaultDatabase(target, "a2db");
		target.getDatabaseConfMap().put("a2db", rocksConf("a2db", tempDir.resolve("a2db")));

		// 修复前：自建实例不关，目录锁滞留 → 第二次open抛RocksDBException（红）。
		// 修复后：finally关闭 → 目录锁随调用粒度释放 → 第二次open成功（绿）。
		target.clearInUseAndIAmSureAppStopped(app);

		var again = new DatabaseRocksDb(app, rocksConf("a2db", tempDir.resolve("a2db")));
		again.close(); // open成功即证明锁已释放
	}

	/** 独立清理须遍历所有已配置数据库（含非默认库），不触碰本地库，并在结束后释放全部目录锁。 */
	@Test
	public void testStandaloneClearsAllConfiguredDatabasesAndSkipsLocal() throws Exception {
		var defaultDir = tempDir.resolve("a2_default");
		var secondaryDir = tempDir.resolve("a2_secondary");
		var target = new Config();
		target.setServerId(SERVER_ID + 10_000);
		setDefaultDatabase(target, "default");
		target.getDatabaseConfMap().put("default", rocksConf("default", defaultDir));
		target.getDatabaseConfMap().put("secondary", rocksConf("secondary", secondaryDir));

		target.clearInUseAndIAmSureAppStopped(app);

		assertTrue(Files.exists(defaultDir.resolve("CURRENT")), "默认库必须被打开并执行清理");
		assertTrue(Files.exists(secondaryDir.resolve("CURRENT")), "非默认库必须同样被打开并执行清理");
		assertFalse(Files.exists(Path.of("zeze_local_" + target.getServerId())), "独立清理不得创建或触碰本地库");

		var defaultAgain = new DatabaseRocksDb(app, rocksConf("default", defaultDir));
		defaultAgain.close();
		var secondaryAgain = new DatabaseRocksDb(app, rocksConf("secondary", secondaryDir));
		secondaryAgain.close();
	}

	/** 建一半失败（第二个后端目录被外部持有）：已建实例也必须在异常路径被关，不泄漏目录锁。 */
	@Test
	public void testPartialBuildFailureClosesCreatedBatch() throws Exception {
		var heldDir = tempDir.resolve("a2_held");
		var holder = new DatabaseRocksDb(app, rocksConf("fail", heldDir));
		try {
			var okDir = tempDir.resolve("a2_ok");
			var target = new Config();
			setDefaultDatabase(target, "ok");
			target.getDatabaseConfMap().put("ok", rocksConf("ok", okDir));
			target.getDatabaseConfMap().put("fail", rocksConf("fail", heldDir));

			assertThrows(Exception.class, () -> target.clearInUseAndIAmSureAppStopped(app),
					"被占目录的open必须失败");

			var okAgain = new DatabaseRocksDb(app, rocksConf("ok", okDir));
			okAgain.close(); // open成功即证明锁已释放
		} finally {
			holder.close();
		}
	}

	/** 调用方自有实例走clearInUse(map)：所有权在调用方，方法不得关闭（app停机序列自会关）。 */
	@Test
	public void testCallerOwnedDatabasesNotClosed() {
		var conf = new Config();
		conf.setDefaultTableConf(new Config.TableConf());
		assertDoesNotThrow(() -> conf.clearInUse(app.getDatabases()));
		// app的库仍可用（未被动过）：正常事务照常执行。
		assertDoesNotThrow(() -> app.newProcedure(() -> 0L, "ClearInUse.StillAlive").call());
	}
}
