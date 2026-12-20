package Benchmark;

import static java.util.Objects.requireNonNull;

import Zeze.Config;
import Zeze.Transaction.CacheThrashingSupport;
import demo.App;
import demo.Module1.Table1;
import harness.Bench;
import harness.MacroBench;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

// 每轮遍历两次完整工作集。每次遍历的写回、LRU 轮换与驱逐都计时，下一遍从存储重新装载。
@SuppressWarnings("NewClassNamingConvention")
@Bench
@Tag("core")
public class GCacheThrashing {
	public static final int Keys = 100_000;  // 工作集
	public static final int Capacity = 1_000; // 缓存容量（factor=1，真实容量同值）
	public static final int TxnCount = 2 * Keys;
	public static final int Warmups = 2;
	public static final int Rounds = 5;

	static void configure(Config cfg) {
		cfg.setCheckpointPeriod(Integer.MAX_VALUE);
		var tc = new Config.TableConf();
		tc.setCacheCapacity(Capacity);
		tc.setCacheFactor(1.0f);
		// 整遍访问放在同一个热点块，避免定时轮换切开工作集。
		tc.setCacheNewLruHotPeriod(Integer.MAX_VALUE);
		cfg.getTableConfMap().put("demo_Module1_Table1", tc);
	}

	@Test
	public void testBenchmark() throws Exception {
		App.Instance.Stop();
		var cfg = Config.load("zeze.xml");
		configure(cfg);
		try (AutoCloseable stop = App.Instance::Stop) {
			App.Instance.Start(cfg);
			var table = requireNonNull(App.Instance.demo_Module1).getTable1();
			Assertions.assertEquals(Capacity, table.getTableConf().getRealCacheCapacity());
			try (AutoCloseable cleanup = () -> clearAll(table)) {
				clearAll(table);
				MacroBench.run("G_CacheThrashing", Warmups, Rounds, TxnCount, () -> {
					for (int i = 0; i < TxnCount / Keys; ++i)
						runPass(table, Keys);
				});
				check(table);
			}
		}
	}

	static void runPass(Table1 table, int keys) throws Exception {
		var zeze = table.getZeze();
		for (int i = 0; i < keys; ++i) {
			final long key = i;
			Assertions.assertEquals(0L, zeze.newProcedure(() -> {
				var r = table.getOrAdd(key);
				r.setLong2(r.getLong2() + 1);
				return 0L;
			}, "Add").call());
		}
		Assertions.assertEquals(keys, table.getCacheSize(), "驱逐前工作集应全部驻留");
		CacheThrashingSupport.flushAndEvict(table);
		Assertions.assertEquals(0, table.getCacheSize(), "下一遍访问前应已驱逐整个工作集");
	}

	private static void check(Table1 table) throws Exception {
		// 在计时外从存储回读所有键。缺失记录应直接失败，不能用 getOrAdd 补建。
		var checkSum = new long[1];
		Assertions.assertEquals(0L, table.getZeze().newProcedure(() -> {
			long sum = 0;
			for (long key = 0; key < Keys; ++key)
				sum += requireNonNull(table.get(key)).getLong2();
			checkSum[0] = sum;
			return 0L;
		}, "check").call());
		long perKey = (long)(Warmups + Rounds) * (TxnCount / Keys);
		Assertions.assertEquals(perKey * Keys, checkSum[0]);
	}

	private static void clearAll(Table1 table) throws Exception {
		Assertions.assertEquals(0L, table.getZeze().newProcedure(() -> {
			for (long key = 0; key < Keys; ++key)
				table.remove(key);
			return 0L;
		}, "clear").call());
		table.getZeze().checkpointRun();
	}
}
