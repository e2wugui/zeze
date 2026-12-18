package Zeze.Transaction;

import static java.util.Objects.requireNonNull;

import org.jspecify.annotations.NullMarked;

import Zeze.Transaction.Procedure;
import Zeze.Transaction.Transaction;
import java.util.ArrayList;
import java.util.List;
import harness.Fast;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

@Fast
@NullMarked
public class TestTableNestAction {
	private Zeze.@org.jspecify.annotations.Nullable Application app;

	@BeforeEach
	public void testInit() throws Exception {
		app = Map2TestSupport.newApp("NestedActions");
	}

	@AfterEach
	public void testCleanup() throws Exception {
		if (app != null)
			app.stop();
	}

	@Test
	public void testNestProcedure() {
		var events = new ArrayList<String>();
		var zeze = requireNonNull(app);
		Assertions.assertEquals(Procedure.Success, zeze.newProcedure(() -> {
			Transaction.whileCommit(() -> events.add("outer start"));
			Assertions.assertEquals(Procedure.Exception, zeze.newProcedure(() -> {
				Transaction.whileCommit(() -> events.add("failed child commit"));
				Transaction.whileRollback(() -> events.add("child rollback"));
				return Procedure.Exception;
			}, "failed child").call());
			Assertions.assertEquals(Procedure.Success, zeze.newProcedure(() -> {
				Transaction.whileCommit(() -> events.add("child commit"));
				Assertions.assertEquals(Procedure.Exception, zeze.newProcedure(() -> {
					Transaction.whileCommit(() -> events.add("failed grandchild commit"));
					Transaction.whileRollback(() -> events.add("grandchild rollback"));
					return Procedure.Exception;
				}, "failed grandchild").call());
				return Procedure.Success;
			}, "successful child").call());
			Transaction.whileCommit(() -> events.add("outer end"));
			return Procedure.Success;
		}, "outer").call());
		Assertions.assertEquals(List.of("outer start", "child rollback", "child commit",
				"grandchild rollback", "outer end"), events);
	}

	private static void register(List<String> events, String name) {
		Transaction.whileCommit(() -> events.add(name + " commit"));
		Transaction.whileRollback(() -> events.add(name + " rollback"));
	}

	@Test
	public final void testNestProcedure2() {
		var zeze = requireNonNull(app);
		var events = new ArrayList<String>();

		Assertions.assertEquals(Procedure.Success, zeze.newProcedure(() -> {
			register(events, "outer start");

			Assertions.assertEquals(Procedure.Success, zeze.newProcedure(() -> {
				register(events, "child1 start");

				Assertions.assertEquals(Procedure.Success, zeze.newProcedure(() -> {
					register(events, "child11");
					return Procedure.Success;
				}, "nest procedure11").call());

				Assertions.assertEquals(Procedure.Exception, zeze.newProcedure(() -> {
					register(events, "child12");
					return Procedure.Exception;
				}, "nest procedure12").call());

				register(events, "child1 end");
				return Procedure.Success;
			}, "nest procedure1").call());

			Assertions.assertEquals(Procedure.Exception, zeze.newProcedure(() -> {
				register(events, "child2 start");

				Assertions.assertEquals(Procedure.Exception, zeze.newProcedure(() -> {
					register(events, "child21 start");

					Assertions.assertEquals(Procedure.Success, zeze.newProcedure(() -> {
						register(events, "child211");
						return Procedure.Success;
					}, "nest procedure211").call());

					register(events, "child21 end");
					return Procedure.Exception;
				}, "nest procedure21").call());

				Assertions.assertEquals(Procedure.Success, zeze.newProcedure(() -> {
					register(events, "child22 start");

					Assertions.assertEquals(Procedure.Exception, zeze.newProcedure(() -> {
						register(events, "child221");
						return Procedure.Exception;
					}, "nest procedure221").call());

					register(events, "child22 end");
					return Procedure.Success;
				}, "nest procedure22").call());

				register(events, "child2 end");
				return Procedure.Exception;
			}, "nest procedure2").call());

			register(events, "outer end");
			return Procedure.Success;
		}, "nest procedure").call());

		Assertions.assertEquals(List.of("outer start commit", "child1 start commit", "child11 commit",
				"child12 rollback", "child1 end commit", "child2 start rollback", "child21 start rollback",
				"child211 rollback", "child21 end rollback", "child22 start rollback", "child221 rollback",
				"child22 end rollback", "child2 end rollback", "outer end commit"), events);
	}

	@Test
	public void outerRollbackIncludesSuccessfulAndFailedChildren() {
		var zeze = requireNonNull(app);
		var events = new ArrayList<String>();
		Assertions.assertEquals(Procedure.Exception, zeze.newProcedure(() -> {
			register(events, "outer start");
			Assertions.assertEquals(Procedure.Exception, zeze.newProcedure(() -> {
				register(events, "child1");
				return Procedure.Exception;
			}, "nest procedure1").call());

			Assertions.assertEquals(Procedure.Success, zeze.newProcedure(() -> {
				register(events, "child2");
				return Procedure.Success;
			}, "nest procedure2").call());

			register(events, "outer end");
			return Procedure.Exception;
		}, "nest procedure").call());

		Assertions.assertEquals(List.of("outer start rollback", "child1 rollback", "child2 rollback",
				"outer end rollback"), events);
	}
}
