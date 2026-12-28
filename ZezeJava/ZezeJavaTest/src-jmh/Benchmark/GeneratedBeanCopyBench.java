package Benchmark;

import java.util.concurrent.TimeUnit;
import Zeze.Builtin.Collections.Queue.BQueue;
import Zeze.Builtin.Timer.BSimpleTimer;
import Zeze.Builtin.Timer.BTimer;
import Zeze.Builtin.Timer.TimerCustomData;
import Zeze.Builtin.Timer.TimerObj;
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
	private final BTimer timer = new BTimer();

	public GeneratedBeanCopyBench() {
		timer.getTimerObj().setBean(new BSimpleTimer());
	}

	@Benchmark
	public BQueue keys() {
		return queue.copy();
	}

	@Benchmark
	public BTimer dynamicFields() {
		return timer.copy();
	}

	@Benchmark
	public TimerObj dynamicValue() {
		return timer.getTimerObj().copy();
	}

	@Benchmark
	public TimerCustomData dynamicEmpty() {
		return timer.getCustomData().copy();
	}
}
