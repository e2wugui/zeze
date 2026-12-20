package Benchmark;

import static java.util.Objects.requireNonNull;

import Zeze.Application;
import Zeze.Config;
import demo.Module1.Table1;
import harness.Fast;
import harness.FastServerIds;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

@Fast
public class TestCacheThrashing {
	@Test
	public void eachPassEvictsAndReloadsCommittedValues() throws Exception {
		var cfg = new Config();
		cfg.setServiceManager("disable");
		cfg.setServerId(FastServerIds.TEST_CACHE_THRASHING);
		cfg.setDefaultTableConf(new Config.TableConf());
		var db = new Config.DatabaseConf();
		db.setDatabaseUrl("cache_thrashing_" + cfg.getServerId());
		cfg.getDatabaseConfMap().put("", db);
		GCacheThrashing.configure(cfg);

		var app = new Application("TestCacheThrashing", cfg);
		var table = new Table1();
		try {
			app.setSchemas(new demo.Schemas());
			app.addTable("", table);
			app.start();
			Assertions.assertEquals(GCacheThrashing.Capacity, table.getTableConf().getRealCacheCapacity());
			int keys = GCacheThrashing.Capacity + 1;
			for (int pass = 0; pass < 2; ++pass)
				GCacheThrashing.runPass(table, keys);
			Assertions.assertEquals(0L, app.newProcedure(() -> {
				for (long key = 0; key < keys; ++key)
					Assertions.assertEquals(2L, requireNonNull(table.get(key)).getLong2());
				return 0L;
			}, "verifyReload").call());
			Assertions.assertEquals(keys, table.getCacheSize());
		} finally {
			app.stop();
		}
	}
}
