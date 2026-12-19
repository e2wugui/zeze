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

/**
 * Z1-F2回归：createDatabase(Application, HashMap)逐库构造无失败清理——先建库的
 * 原生句柄/LOCK随半成品Application不可达而泄漏，进程内重试将永久
 * "lock held by current process"。修复：循环套try/catch，失败时逐个close已放入
 * map的Database再重抛（与clearInUseAndIAmSureAppStopped的finally-close形态对齐）。
 * 可观测性用RocksDB目录锁：close释放目录锁——修复前"ok"库泄漏（同目录再open必抛），
 * 修复后失败路径把它关掉，同目录可再open。
 */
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

	/** 逐库构造中途失败：已放入map的Database必须被close（目录锁释放，同目录可再开）。 */
	@Test
	public void testPartialFailureClosesCreatedDatabases() throws Exception {
		// 外部持有的锁：占住"fail"目录，使createDatabase在它那里失败。
		var target = new Config();
		target.setDefaultTableConf(new Config.TableConf());
		target.getDatabaseConfMap().put("ok", rocksConf("ok", tempDir.resolve("ok")));
		target.getDatabaseConfMap().put("other", rocksConf("other", tempDir.resolve("other")));
		// Config 按 values() 建库。冻结配置后占用第二项，不能假定插入顺序。
		var configs = target.getDatabaseConfMap().values().iterator();
		var first = configs.next();
		var holder = new DatabaseRocksDb(app, configs.next());
		try {
			var map = new HashMap<String, Database>();
			// 真实第二库锁冲突。用中断结束生产退避，清除标志后再验证第一库可重开。
			Thread.currentThread().interrupt();
			try {
				assertThrows(RocksDBException.class, () -> target.createDatabase(app, map));
				assertTrue(Thread.currentThread().isInterrupted(), "open retry must restore the interrupt flag");
			} finally {
				Thread.interrupted();
			}
			assertTrue(map.containsKey(first.getName()), "第一库构造完成后才应在第二库失败");
			assertTrue(java.nio.file.Files.exists(Path.of(first.getDatabaseUrl(), "CURRENT")), "失败前必须已打开第一库");
			new DatabaseRocksDb(app, first).close();
		} finally {
			holder.close();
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
		new DatabaseRocksDb(app, rocksConf("ok2", okDir)).close();
	}
}
