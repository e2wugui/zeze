package Benchmark;

import java.util.concurrent.TimeUnit;
import Zeze.Builtin.Dbh2.BPrepareBatch;
import Zeze.Builtin.Dbh2.Master.BEndSplit;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.State;

@State(Scope.Thread)
@BenchmarkMode(Mode.Throughput)
@OutputTimeUnit(TimeUnit.SECONDS)
public class Dbh2GeneratedBeanCopyBench {
	private final BPrepareBatch batch = new BPrepareBatch();
	private final BEndSplit split = new BEndSplit();

	@Benchmark
	public BPrepareBatch nested() {
		return batch.copy();
	}

	@Benchmark
	public BEndSplit twoChildren() {
		return split.copy();
	}
}
