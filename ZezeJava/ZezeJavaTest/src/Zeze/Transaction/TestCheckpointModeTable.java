package Zeze.Transaction;

import static java.util.Objects.requireNonNull;

import org.jspecify.annotations.NullMarked;

import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import Zeze.Transaction.Procedure;

@NullMarked
public class TestCheckpointModeTable{

	@BeforeEach
	public final void testInit() throws Exception {
		demo.App.getInstance().Start();
	}

	private static final long KEY = 731001L;

	private static void check(int expected, int secondary) {
		var app = demo.App.getInstance().getZeze();
		var module = requireNonNull(demo.App.getInstance().demo_Module1);
		Assertions.assertEquals(Procedure.Success, app.newProcedure(() -> {
			Assertions.assertEquals(expected, requireNonNull(module.getTableImportant().get(KEY)).getInt_1());
			Assertions.assertEquals(secondary, requireNonNull(module.getTable1().get(KEY)).getInt_1());
			return Procedure.Success;
		}, "TestCheckpointModeTable.Check").call());
		app.checkpointRun();
		Assertions.assertEquals(expected, requireNonNull(module.getTableImportant().selectFromDatabase(KEY)).getInt_1());
		Assertions.assertEquals(secondary, requireNonNull(module.getTable1().selectFromDatabase(KEY)).getInt_1());
	}

	@Test
	public void concurrentUpdatesReachBothTables() throws Exception {
		var app = demo.App.getInstance().getZeze();
		var module = requireNonNull(demo.App.getInstance().demo_Module1);
		Assertions.assertEquals(Procedure.Success, app.newProcedure(() -> {
			module.getTableImportant().getOrAdd(KEY).setInt_1(0);
			module.getTable1().getOrAdd(KEY).setInt_1(0);
			return Procedure.Success;
		}, "TestCheckpointModeTable.Init").call());
		check(0, 0);
		addConcurrently(false);
		check(1000, 0);
		addConcurrently(true);
		check(2000, 1000);
	}

	private static void addConcurrently(boolean both) throws Exception {
		var app = demo.App.getInstance().getZeze();
		var module = requireNonNull(demo.App.getInstance().demo_Module1);
		var tasks = new java.util.ArrayList<Future<Long>>();
		try {
			for (int i = 0; i < 1000; ++i) {
				tasks.add(Zeze.Util.TaskSpec.ofProcedure(app.newProcedure(() -> {
					var value = requireNonNull(module.getTableImportant().get(KEY));
					value.setInt_1(value.getInt_1() + 1);
					if (both) {
						var second = requireNonNull(module.getTable1().get(KEY));
						second.setInt_1(second.getInt_1() + 1);
					}
					return Procedure.Success;
				}, both ? "TestCheckpointModeTable.Add2" : "TestCheckpointModeTable.Add")).submitNow());
			}
			long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60);
			for (int i = 0; i < tasks.size(); i++) {
				long result = tasks.get(i).get(deadline - System.nanoTime(), TimeUnit.NANOSECONDS);
				Assertions.assertEquals(Procedure.Success, result, "both=" + both + ", task=" + i);
			}
		} finally {
			for (var task : tasks)
				task.cancel(true);
		}
	}
}
