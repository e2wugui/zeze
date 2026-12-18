package Zeze.Transaction;

import static java.util.Objects.requireNonNull;

import org.jspecify.annotations.NullMarked;

import demo.Module1.tflush;
import harness.Fast;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

@Fast
@NullMarked
public class TestNestProcedureModifyMapSet {
	private Zeze.@org.jspecify.annotations.Nullable Application app;
	private @org.jspecify.annotations.Nullable tflush table;

	@BeforeEach
	public void testInit() throws Exception {
		app = Map2TestSupport.newApp("NestedMapSet");
		table = (tflush)requireNonNull(app.getTable("demo_Module1_tflush"));
	}

	@AfterEach
	public void testCleanup() throws Exception {
		if (app != null)
			app.stop();
	}

	@Test
	public void testNestModifyMap() throws Exception {
		Assertions.assertEquals(Procedure.Success, requireNonNull(app).newProcedure(() -> {
			var value = requireNonNull(table).getOrAdd(1L);
			value.getMap15().put(1L, 1L);

			Assertions.assertEquals(Procedure.LogicError, requireNonNull(app).newProcedure(() -> {
				Assertions.assertNotNull(value.getMap15().get(1L));
				Assertions.assertEquals(1, (long)requireNonNull(value.getMap15().get(1L)));
				value.getMap15().put(1L, 2L);
				Assertions.assertEquals(2, (long)requireNonNull(value.getMap15().get(1L)));
				return Zeze.Transaction.Procedure.LogicError;
			}, "ModifyMapPut2").call());

			Assertions.assertEquals(1, (long)requireNonNull(value.getMap15().get(1L)));
			return 0L;
		}, "ModifyMapPut1").call());
		Assertions.assertEquals(Procedure.Success, requireNonNull(app).newProcedure(() -> {
			var row = requireNonNull(requireNonNull(table).get(1L));
			Assertions.assertEquals(java.util.Map.of(1L, 1L), row.getMap15());
			return Procedure.Success;
		}, "readAfterCommit").call());
	}

	@Test
	public void TestNestModifySet() throws Exception {
		Assertions.assertEquals(Procedure.Success, requireNonNull(app).newProcedure(() -> {
			var value = requireNonNull(table).getOrAdd(1L);
			value.getSet10().add(1);

			Assertions.assertEquals(Procedure.LogicError, requireNonNull(app).newProcedure(() -> {
				Assertions.assertTrue(value.getSet10().contains(1));
				value.getSet10().remove(1);
				Assertions.assertFalse(value.getSet10().contains(1));
				return Zeze.Transaction.Procedure.LogicError;
			}, "ModifySetRemove1").call());

			Assertions.assertTrue(value.getSet10().contains(1));
			return 0L;
		}, "ModifySetAdd1").call());
		Assertions.assertEquals(Procedure.Success, requireNonNull(app).newProcedure(() -> {
			var row = requireNonNull(requireNonNull(table).get(1L));
			Assertions.assertEquals(java.util.Set.of(1), row.getSet10());
			return Procedure.Success;
		}, "readAfterCommit").call());
	}
}
