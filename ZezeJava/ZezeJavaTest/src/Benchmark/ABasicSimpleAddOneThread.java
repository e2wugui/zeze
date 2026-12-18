package Benchmark;

import java.util.Objects;
import harness.Bench;
import harness.MacroBench;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import demo.App;
import org.junit.jupiter.api.Assertions;

@SuppressWarnings("NewClassNamingConvention")
@Bench
@Tag("core")
public class ABasicSimpleAddOneThread {
	// AddCount 亦被 App.adjustTableConf 引用（按它放大 Table1 缓存容量），改名/删除会破坏缓存配置
	public final static int AddCount = 1_000_000;
	public final static int Warmups = 2;
	public final static int Rounds = 5;

	@Test
	public void testBenchmark() throws Exception {
		App.Instance.Stop();
		App.Instance.Start();
		try {
			MacroBench.run("A_SimpleAddOneThread", Warmups, Rounds, AddCount, () -> {
				Assertions.assertEquals(0L, App.Instance.getZeze().newProcedure(ABasicSimpleAddOneThread::Remove, "remove").call());
				for (int i = 0; i < AddCount; ++i)
					Assertions.assertEquals(0L, App.Instance.getZeze().newProcedure(ABasicSimpleAddOneThread::Add, "Add").call());
			});
			Assertions.assertEquals(0L, App.Instance.getZeze().newProcedure(ABasicSimpleAddOneThread::Check, "check").call());
		} finally {
			Assertions.assertEquals(0L, App.Instance.getZeze().newProcedure(ABasicSimpleAddOneThread::Remove, "remove").call());
		}
	}

	private static long Check() {
		var r = Objects.requireNonNull(App.Instance.demo_Module1).getTable1().getOrAdd(1L);
		Assertions.assertEquals(AddCount, r.getLong2());
		return 0;
	}

	private static long Add() {
		var r = Objects.requireNonNull(App.Instance.demo_Module1).getTable1().getOrAdd(1L);
		r.setLong2(r.getLong2() + 1);
		return 0;
	}

	private static long Remove() {
		Objects.requireNonNull(App.Instance.demo_Module1).getTable1().remove(1L);
		return 0;
	}
}
