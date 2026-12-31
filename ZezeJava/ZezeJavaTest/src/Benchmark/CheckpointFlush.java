package Benchmark;

import java.util.Objects;
import harness.Bench;
import java.util.ArrayList;
import java.util.concurrent.Future;
import Zeze.Config;
import Zeze.Transaction.CheckpointFlushMode;
import Zeze.Util.ZezeCounter;
import Zeze.Util.TaskSpec;
import demo.App;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Assertions;

@Bench
public class CheckpointFlush {
	@Test
	public void benchFlushSingleThread() throws Exception {
		bench(CheckpointFlushMode.SingleThread);
	}

	@Test
	public void benchFlushMultiThread() throws Exception {
		bench(CheckpointFlushMode.MultiThread);
	}

	@Test
	public void benchFlushSingleMerge() throws Exception {
		bench(CheckpointFlushMode.SingleThreadMerge);
	}

	@Test
	public void benchFlushMultiMerge() throws Exception {
		bench(CheckpointFlushMode.MultiThreadMerge);
	}

	private static void bench(CheckpointFlushMode mode) throws Exception {
		App.stopInstance();
		var cfg = Config.load("zeze.xml");
		cfg.setCheckpointPeriod(Integer.MAX_VALUE); // disable auto flush
		cfg.setCheckpointFlushMode(mode);
		App.startInstance(cfg);
		try {
			var count = 1_0000;
			var futures = new ArrayList<Future<Long>>();
			for (int i = 0; i < count; ++i) {
				long key = i;
				futures.add(TaskSpec.ofProcedure(App.getInstance().getZeze().newProcedure(() -> {
					App.getInstance().demo_Module1.getTable1().getOrAdd(key).setLong2(key);
					return 0;
				}, "modify")).submitNow());
				if ((i+1) % 100 == 0) {
					for (var task : futures)
						Assertions.assertEquals(0L, task.get().longValue());
					futures.clear();
				}
			}
			for (var future : futures)
				Assertions.assertEquals(0L, future.get().longValue());
			var b = new Zeze.Util.Benchmark();
			App.getInstance().getZeze().checkpointRun();
			var name = "flush " + mode;
			b.report(name, count);
			System.out.println(ZezeCounter.instance.snapshotAndReset().formattedLog());
		} finally {
			//App.stopInstance();
		}
	}
}
