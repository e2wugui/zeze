package Zeze.Transaction;

import static java.util.Objects.requireNonNull;

import org.jspecify.annotations.NullMarked;

import java.util.ArrayList;
import java.util.concurrent.Future;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import Zeze.Util.TaskSpec;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;


@NullMarked
public class TestConflict {
	private static final long KEY = 123123L;

	@BeforeEach
	public final void testInit() throws Exception {
		demo.App.getInstance().Start();
	}

	@Test
	public final void testConflictAdd() throws Exception {
		var app = requireNonNull(demo.App.getInstance().Zeze);
		var table = requireNonNull(demo.App.getInstance().demo_Module1).getTable1();
		var read = new CountDownLatch(1);
		var published = new CountDownLatch(1);
		var tasks = new ArrayList<Future<Long>>();
		try {
			Assertions.assertEquals(Procedure.Success, app.newProcedure(() -> {
				table.getOrAdd(KEY).setInt_1(0);
				return Procedure.Success;
			}, "seed").call());

			// 首次读取与写回之间插入另一笔已提交的加一，重做时不得再等待。
			tasks.add(TaskSpec.ofProcedure(app.newProcedure(() -> {
				var value = requireNonNull(table.get(KEY));
				int before = value.getInt_1();
				if (read.getCount() > 0) {
					read.countDown();
					Assertions.assertTrue(published.await(10, TimeUnit.SECONDS));
				}
				value.setInt_1(before + 1);
				return Procedure.Success;
			}, "overlapping increment")).submitNow());
			Assertions.assertTrue(read.await(10, TimeUnit.SECONDS));
			Assertions.assertEquals(Procedure.Success, app.newProcedure(TestConflict::increment, "increment").call());
			published.countDown();
			awaitBatch(tasks);
			checkValue(2);

			for (int batch = 0; batch < 10; batch++) {
				for (int i = 0; i < 200; i++)
					tasks.add(TaskSpec.ofProcedure(app.newProcedure(TestConflict::increment, "increment")).submitNow());
				awaitBatch(tasks);
			}
			checkValue(2002);
		} finally {
			published.countDown();
			for (var task : tasks)
				task.cancel(true);
			Assertions.assertEquals(Procedure.Success, app.newProcedure(() -> {
				table.remove(KEY);
				return Procedure.Success;
			}, "cleanup").call());
		}
	}

	private static void awaitBatch(ArrayList<Future<Long>> tasks) throws Exception {
		long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
		for (int i = 0; i < tasks.size(); i++) {
			long result = tasks.get(i).get(deadline - System.nanoTime(), TimeUnit.NANOSECONDS);
			Assertions.assertEquals(Procedure.Success, result, "increment " + i);
		}
		tasks.clear();
	}

	private static long increment() {
		var value = requireNonNull(requireNonNull(demo.App.getInstance().demo_Module1).getTable1().get(KEY));
		value.setInt_1(value.getInt_1() + 1);
		return Procedure.Success;
	}

	private static void checkValue(int expected) {
		var app = requireNonNull(demo.App.getInstance().Zeze);
		var table = requireNonNull(demo.App.getInstance().demo_Module1).getTable1();
		Assertions.assertEquals(Procedure.Success, app.newProcedure(() -> {
			Assertions.assertEquals(expected, requireNonNull(table.get(KEY)).getInt_1());
			return Procedure.Success;
		}, "verify increments").call());
	}
}
