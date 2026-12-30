package GameSim;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;

import Zeze.Config;
import harness.DirCleanup;
import org.jspecify.annotations.Nullable;

/**
 * Storage boundary abstraction for L2_MmoGameSim (single-node RocksDb/Memory/JDBC/Dbh2).
 * Structured so Phase 2 multi-server + GlobalCoordinator can plug in a shared database descriptor without
 * modifying gameplay logic.
 */
public final class StorageBackend implements AutoCloseable {
	private final GameConfig cfg;
	private final @Nullable Path tempDir;
	private final String effectiveUrl;

	private StorageBackend(GameConfig cfg, @Nullable Path tempDir, String effectiveUrl) {
		this.cfg = cfg;
		this.tempDir = tempDir;
		this.effectiveUrl = effectiveUrl;
	}

	public static StorageBackend configure(GameConfig cfg, Config zezeConfig) throws IOException {
		var dbConf = new Config.DatabaseConf();
		Path tempDir = null;
		String effectiveUrl;

		if (cfg.isRocksDb()) {
			if (!cfg.dbUrl.isEmpty()) {
				effectiveUrl = cfg.dbUrl;
			} else {
				var root = Path.of(System.getProperty("zeze.test.projectDir", "."), "build", "gamesim-rocksdb");
				Files.createDirectories(root);
				tempDir = Files.createTempDirectory(root, "l2_");
				effectiveUrl = tempDir.toAbsolutePath().toString();
			}
			dbConf.setDatabaseType(Config.DbType.RocksDb);
			dbConf.setDatabaseUrl(effectiveUrl);
			// RocksDb is single-process local lock mode; GlobalCoordinator must stay disabled.
			zezeConfig.setGlobalCoordinatorHostNameOrAddress(null);
			zezeConfig.getDatabaseConfMap().put("", dbConf);
		} else if (cfg.isMemory()) {
			effectiveUrl = cfg.dbUrl.isEmpty() ? "gamesim_mem_" + UUID.randomUUID() : cfg.dbUrl;
			dbConf.setDatabaseType(Config.DbType.Memory);
			dbConf.setDatabaseUrl(effectiveUrl);
			zezeConfig.getDatabaseConfMap().put("", dbConf);
		} else {
			// External JDBC / Dbh2 via harness.TestDatabaseConfig.
			dbConf.setDatabaseType(Config.DbType.Memory);
			dbConf.setDatabaseUrl("");
			zezeConfig.getDatabaseConfMap().put("", dbConf);
			String prevDb = System.getProperty("zeze.test.database");
			String prevUrl = System.getProperty("zeze.test.database.url");
			try {
				System.setProperty("zeze.test.database", cfg.dbBackend);
				if (!cfg.dbUrl.isEmpty())
					System.setProperty("zeze.test.database.url", cfg.dbUrl);
				else
					System.clearProperty("zeze.test.database.url");
				harness.TestDatabaseConfig.apply(zezeConfig);
			} finally {
				restoreProp("zeze.test.database", prevDb);
				restoreProp("zeze.test.database.url", prevUrl);
			}
			var applied = zezeConfig.getDatabaseConfMap().get("");
			effectiveUrl = applied != null ? applied.getDatabaseUrl() : "";
		}

		configureTableCaches(cfg, zezeConfig);
		return new StorageBackend(cfg, tempDir, effectiveUrl);
	}

	private static void configureTableCaches(GameConfig cfg, Config zezeConfig) {
		// Default generous cache for metadata/shared/component tables so eviction targets role tables only.
		var defaultConf = new Config.TableConf();
		defaultConf.setCacheFactor(1.0f);
		defaultConf.setCacheCapacity(Math.max(50_000, cfg.totalRoles * 2));
		defaultConf.setCacheNewLruHotPeriod(Math.max(cfg.cacheHotPeriodMs, 5_000));
		defaultConf.setCacheCleanPeriod(Math.max(cfg.cacheCleanPeriodMs, 5_000));
		zezeConfig.setDefaultTableConf(defaultConf);

		// Hot role tables: cacheFactor=1.0 so real capacity == ~1.5x..2x online player count.
		int hotCap = cfg.hotTableCacheCapacity();
		int initCap = Math.min(hotCap, Math.max(1024, cfg.players * 2));
		for (var name : new String[]{
				"demo_Game_tRole",
				"demo_Game_tRoleBag",
				"demo_Game_tRoleQuest",
				"demo_Game_tRoleSocial"
		}) {
			var tc = new Config.TableConf();
			tc.setCacheFactor(1.0f);
			tc.setCacheCapacity(hotCap);
			tc.setCacheInitialCapacity(initCap);
			tc.setCacheNewAccessHotThreshold(Math.max(128, hotCap / 8));
			tc.setCacheNewLruHotPeriod(cfg.cacheHotPeriodMs);
			tc.setCacheCleanPeriod(cfg.cacheCleanPeriodMs);
			tc.setCacheCleanPeriodWhenExceedCapacity(Math.min(1_000, Math.max(200, cfg.cacheCleanPeriodMs / 4)));
			zezeConfig.getTableConfMap().put(name, tc);
		}
	}

	public String effectiveUrl() {
		return effectiveUrl;
	}

	@Override
	public void close() {
		if (tempDir != null && !cfg.keepDb)
			DirCleanup.deleteBestEffort(tempDir);
	}

	private static void restoreProp(String key, @Nullable String value) {
		if (value == null)
			System.clearProperty(key);
		else
			System.setProperty(key, value);
	}
}
