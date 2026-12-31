package Zeze;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import harness.FastServerIds;
import Zeze.Application;
import Zeze.Config;
import Zeze.Transaction.Procedure;
import Zeze.Util.FileMutex;
import harness.Fast;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * FND8-26 回归：本地数据库目录名仅含serverId（zeze_local_&lt;serverId&gt;），
 * 同JVM两个同serverId的App（多App测试派生同配置、serverId默认同0时是默认值行为）
 * 后启者的start()/先停者的stop()会无条件deleteDirectory正被活跃使用的目录。
 * 修复：deleteDirectory之前对同级锁文件zeze_local_&lt;serverId&gt;.lock上排它锁
 * （持有整个"删-开-跑-关-删"生命周期）——同JVM撞号实例
 * tryLock抛OverlappingFileLockException转IllegalStateException即时fail-fast
 * （修复前Windows上卡约10s后IOException且startState滞留eStarting）；
 * stop释放锁后同serverId可再启动。
 */
@Fast
public class TestCacheDirLock {
	// 独立serverId：本类独占zeze_local_<serverId>目录与锁文件（CWD为测试worker共享目录）。
	private static final int SERVER_ID = FastServerIds.TEST_CACHE_DIR_LOCK;

	private static Config newConf() {
		var conf = new Config();
		conf.setServiceManager("disable");
		conf.setServerId(SERVER_ID);
		conf.setDefaultTableConf(new Config.TableConf()); // 裸Config不会补默认值
		var dbConf = new Config.DatabaseConf();
		dbConf.setDatabaseType(Config.DbType.Memory);
		dbConf.setDatabaseUrl(FastServerIds.URL_TEST_CACHE_DIR_LOCK);
		conf.getDatabaseConfMap().put("", dbConf);
		return conf;
	}

	/** 同JVM同serverId第二实例：必须在deleteDirectory之前被锁拒绝（ISE即时失败），首实例不受影响。 */
	@Test
	public void testSameServerIdSecondAppFailsFast() throws Exception {
		var app1 = new Application("CacheDirFirst", newConf());
		app1.start();
		try {
			var app2 = new Application("CacheDirSecond", newConf());
			var ex = assertThrows(IllegalStateException.class, app2::start,
					"同serverId第二实例必须在删目录前被锁拒绝（修复前deleteDirectory互删活跃目录）");
			assertTrue(ex.getMessage().contains("serverId=" + SERVER_ID),
					"报错必须带serverId与路径上下文便于定位，实际: " + ex.getMessage());
			assertEquals(Application.StartState.eStopped, app2.getStartState());
			app2.stop();

			// 首实例不受影响：目录未被误删，事务照常。
			var rc = app1.newProcedure(() -> 0L, "CacheDirLock.StillAlive").call();
			assertEquals(Procedure.Success, rc, "首实例必须不受第二实例启动尝试的影响");
		} finally {
			app1.stop();
		}
	}

	/** stop释放锁后：同serverId的新实例可以正常启动（锁随生命周期获取与释放）。 */
	@Test
	public void testLockReleasedAfterStopAllowsRestart() throws Exception {
		var app1 = new Application("CacheDirRestartA", newConf());
		app1.start();
		var directory = Path.of("zeze_local_" + SERVER_ID);
		var local = app1.getDatabase(directory.toString());
		try {
			assertTrue(Files.isDirectory(directory));
			assertTrue(Files.isRegularFile(directory.resolve("CURRENT")));
		} finally {
			app1.stop();
		}
		assertThrows(IllegalStateException.class, () -> local.openTable("late", 1));
		assertFalse(Files.exists(directory), "停止后的迟到开表不能重建目录");

		// 前一实例已停（锁释放+目录删除）：同serverId再启必须成功。
		var app2 = new Application("CacheDirRestartB", newConf());
		assertDoesNotThrow(app2::start, "锁释放后同serverId再启动不得被残留锁拒绝");
		try {
			assertEquals(Procedure.Success, app2.newProcedure(() -> 0L, "CacheDirLock.AfterRestart").call());
			var restarted = app2.getDatabase(directory.toString());
			assertTrue(restarted.openTable("dynamic", 1).isNew());
			assertTrue(Files.isRegularFile(directory.resolve("CURRENT")));
			assertFalse(restarted.openTable("dynamic", 1).isNew(), "同一列族只创建一次");
		} finally {
			app2.stop();
		}
	}

	@Test
	public void testStopsAndDeletesLocalDatabaseAfterTableStartupFailure() throws Exception {
		var directory = Path.of("zeze_local_" + SERVER_ID);
		var app = new Application("LocalDatabasePartialStart", newConf());
		// 在开表锁处注入失败，验证错误发生时本地库已打开，start 返回前已释放。
		var failure = new IllegalStateException("injected table lock failure");
		var failing = new Zeze.Transaction.Database(null, new Config.DatabaseConf()) {
			{
				setDirectOperates(new NullOperates() {
					@Override
					public boolean tryLock() {
						assertTrue(Files.isRegularFile(directory.resolve("CURRENT")));
						throw failure;
					}
				});
			}

			@Override
			public Table openTable(String name, int id) {
				throw new UnsupportedOperationException();
			}

			@Override
			public Transaction beginTransaction() {
				throw new UnsupportedOperationException();
			}
		};
		app.getDatabases().put("original", app.getDatabase(""));
		app.getDatabases().put("", failing);
		try {
			assertSame(failure, assertThrows(IllegalStateException.class, app::start));
			assertEquals(Application.StartState.eStopped, app.getStartState());
			assertFalse(Files.exists(directory));
		} finally {
			app.stop();
		}
		try (var ignored = FileMutex.acquire(directory + ".lock", "test after failed start")) {
			assertEquals(Application.StartState.eStopped, app.getStartState());
		}
	}

	@Test
	public void testFailedLocalDatabaseLockLeavesDirectoryIntact() throws Exception {
		var directory = Path.of("zeze_local_" + SERVER_ID);
		try (var ignored = FileMutex.acquire(directory + ".lock", "test owner")) {
			LocalDatabaseDirectory.prepare(directory);
			var staleRow = Files.writeString(directory.resolve("previous-start"), "old");
			var app = new Application("LocalDatabaseLock", newConf());
			try {
				assertThrows(IllegalStateException.class, app::start);
			} finally {
				app.stop();
			}
			assertTrue(Files.exists(staleRow));
		}

		var next = new Application("LocalDatabaseAfterLock", newConf());
		try {
			next.start();
			assertFalse(Files.exists(directory.resolve("previous-start")));
		} finally {
			next.stop();
		}
		assertFalse(Files.exists(directory));
	}

	@Test
	public void testUnownedDirectoryIsPreservedOnStartAndStop() throws Exception {
		var directory = Path.of("zeze_local_" + SERVER_ID);
		Files.createDirectory(directory);
		var foreignData = Files.writeString(directory.resolve("CURRENT"), "unowned RocksDB");
		var app = new Application("LocalDatabaseForeignDirectory", newConf());
		try {
			try {
				assertThrows(IOException.class, app::start);
			} finally {
				app.stop();
			}
			assertEquals("unowned RocksDB", Files.readString(foreignData));
		} finally {
			Files.deleteIfExists(foreignData);
			Files.deleteIfExists(directory);
		}
	}

	@Test
	public void testConfiguredRocksDbCannotUseAnotherServerLocalDirectory() {
		var conf = newConf();
		var database = conf.getDatabaseConfMap().get("");
		database.setDatabaseType(Config.DbType.RocksDb);
		database.setDatabaseUrl("zeze_local_" + (SERVER_ID + 1) + "/ordinary?sync=true");
		var ex = assertThrows(IllegalStateException.class,
				() -> new Application("ReservedLocalDatabaseDirectory", conf));
		assertTrue(ex.getMessage().contains("reserved database directory"), ex.getMessage());
	}

	@Test
	public void testNoDatabaseSkipsLocalDatabaseReservation() throws Exception {
		var directory = Path.of("zeze_local_" + SERVER_ID);
		var conf = newConf();
		conf.setNoDatabase(true);
		var database = conf.getDatabaseConfMap().get("");
		database.setDatabaseType(Config.DbType.RocksDb);
		database.setDatabaseUrl(directory.resolve("ordinary").toString());
		var app = new Application("NoDatabaseSkipsLocalReservation", conf);
		try {
			assertFalse(app.getDatabases().containsKey("zeze_local_" + SERVER_ID));
			assertTrue(Files.isDirectory(directory.resolve("ordinary")));
		} finally {
			for (var db : app.getDatabases().values())
				db.close();
			LocalDatabaseDirectory.deleteDirectory(directory.toFile());
		}
	}
}
