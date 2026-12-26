package Benchmark;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.Objects;
import harness.Bench;
import harness.MacroBench;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Assertions;
import Zeze.Config;
import Zeze.Transaction.CheckpointFlushMode;
import demo.App;

// RocksDB 回归哨兵：同 E 场景但默认库切 RocksDB（bench-results/rocksdb-e2，gitignored）。
// 定位不是精确对比（开发机磁盘 IO 噪声大），而是防“Memory 口径上的优化在真实落盘路径
// 变差”——只看数量级是否塌（如掉 30% 报警），不进 before/after 显著性判定。
@SuppressWarnings("NewClassNamingConvention")
@Bench
@Tag("core")
public class E2CheckpointRocksDBSentinel {
	private static final String DEFAULT_ROCKSDB_PATH = "bench-results/rocksdb-e2";
	public static final int Records = 10_000;
	public static final int Warmups = Integer.getInteger("bench.checkpoint.warmups", 2);
	public static final int Rounds = Integer.getInteger("bench.checkpoint.rounds", 3);

	@Test
	public void benchFlushMultiThreadMerge() throws Exception {
		App.Instance.Stop();
		var customPath = System.getProperty("bench.rocksdb.path");
		var rocksPath = (customPath != null && !customPath.isBlank()) ? customPath : DEFAULT_ROCKSDB_PATH;
		// 未显式指定外部目录时每次启动前清空默认哨兵目录，避免跨次运行 SST 累积漂移，
		// 也避免 demo Schema 不兼容演进后因残留旧库触发启动校验失败。
		if (customPath == null || customPath.isBlank())
			deleteDirectoryIfExists(Path.of(rocksPath));
		var cfg = Config.load("zeze.xml");
		cfg.setCheckpointPeriod(Integer.MAX_VALUE);
		cfg.setCheckpointFlushMode(CheckpointFlushMode.MultiThreadMerge);
		var rocks = new Config.DatabaseConf();
		rocks.setDatabaseType(Config.DbType.RocksDb);
		rocks.setDatabaseUrl(rocksPath);
		cfg.getDatabaseConfMap().put("", rocks);
		// RocksDb 与 GlobalCacheManager 互斥（Config.createDatabase 校验 hasGlobal），哨兵单进程清掉
		cfg.setGlobalCacheManagerHostNameOrAddress("");
		App.Instance.Start(cfg);
		try {
			var round = new int[]{0};
			MacroBench.runTimed("E2_CheckpointRocksDB_MultiThreadMerge", Warmups, Rounds, Records, () -> {
				dirtyRecords(++round[0]);
				long begin = System.nanoTime();
				App.Instance.getZeze().checkpointRun();
				double elapsed = (System.nanoTime() - begin) / 1e9;
				var table = Objects.requireNonNull(App.Instance.demo_Module1).getTable1();
				for (long key : new long[]{0, Records / 2, Records - 1}) {
					var stored = table.selectFromDatabase(key);
					Assertions.assertNotNull(stored, "missing key=" + key);
					Assertions.assertEquals(key + round[0], stored.getLong2(), "key=" + key);
				}
				return elapsed;
			});
		} finally {
			//App.Instance.Stop();
		}
	}

	private static void deleteDirectoryIfExists(Path dir) throws IOException {
		if (!Files.exists(dir))
			return;
		try (var stream = Files.walk(dir)) {
			for (var path : stream.sorted(Comparator.reverseOrder()).toList())
				Files.deleteIfExists(path);
		}
	}

	private static void dirtyRecords(int roundNo) throws Exception {
		for (long k = 0; k < Records; ++k) {
			final long key = k;
			final long value = key + roundNo;
			Assertions.assertEquals(0L, App.Instance.getZeze().newProcedure(() -> {
				Objects.requireNonNull(App.Instance.demo_Module1).getTable1().getOrAdd(key).setLong2(value);
				return 0L;
			}, "dirty").call());
		}
	}
}
