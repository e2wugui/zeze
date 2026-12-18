package Benchmark;

import java.util.concurrent.TimeUnit;
import Zeze.Builtin.Collections.Queue.BQueue;
import Zeze.Builtin.Dbh2.BPrepareBatch;
import Zeze.Builtin.Dbh2.Master.BEndSplit;
import Zeze.Builtin.Timer.BSimpleTimer;
import Zeze.Builtin.Timer.BTimer;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.State;

/** 返回副本供 JMH 消费，源对象及其默认子树在测量外构造。 */
@State(Scope.Thread)
@BenchmarkMode(Mode.Throughput)
@OutputTimeUnit(TimeUnit.SECONDS)
public class GeneratedBeanCopyBench {
	private final BQueue queue = new BQueue();
	private final BPrepareBatch batch = new BPrepareBatch();
	private final BEndSplit split = new BEndSplit();
	private final BTimer timer = new BTimer();

	public GeneratedBeanCopyBench() {
		timer.getTimerObj().setBean(new BSimpleTimer());
	}

	@Benchmark
	public BQueue keys() {
		return queue.copy();
	}

	@Benchmark
	public BPrepareBatch nested() {
		return batch.copy();
	}

	@Benchmark
	public BEndSplit twoChildren() {
		return split.copy();
	}

	@Benchmark
	public BTimer dynamicFields() {
		return timer.copy();
	}

	@Benchmark
	public BTimer.DynamicBean_TimerObj dynamicValue() {
		return timer.getTimerObj().copy();
	}

	@Benchmark
	public BTimer.DynamicBean_CustomData dynamicEmpty() {
		return timer.getCustomData().copy();
	}
}
