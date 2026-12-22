package Zeze.Transaction.Collections;

import java.util.concurrent.TimeUnit;

import Zeze.Transaction.BeanChange;
import Zeze.Transaction.EmptyBean;
import org.openjdk.jmh.annotations.*;

/** Only the collection phase, including final index resolution. */
@State(Scope.Thread)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
public class List2IndexBench {
	@Param({"8", "64", "1024", "10000"})
	public int size;

	@Param({"first", "last", "stale", "four", "tenPercent", "all"})
	public String edits;

	private PList2<EmptyBean> list;
	private BeanChange[] children;

	@Setup
	public void setup() {
		list = new PList2<>(EmptyBean.class);
		for (int i = 0; i < size; i++)
			list.add(new EmptyBean());
		int count = switch (edits) {
		case "four" -> 4;
		case "tenPercent" -> Math.max(1, size / 10);
		case "all" -> size;
		default -> 1;
		};
		children = new BeanChange[count];
		for (int i = 0; i < count; i++) {
			var item = switch (edits) {
			case "first" -> list.get(0);
			case "stale" -> new EmptyBean();
			default -> list.get((i + 1) * size / count - 1);
			};
			children[i] = new BeanChange(0, item);
		}
		if (collect().getChangedCount() != (edits.equals("stale") ? 0 : count))
			throw new AssertionError(edits);
	}

	@Benchmark
	public List2Change<?> collect() {
		var change = (List2Change<?>)list.createChange(null);
		for (var child : children)
			change.addChild(list, child);
		change.finishCollect();
		return change;
	}
}
