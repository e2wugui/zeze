package Zeze.Transaction;

import static java.util.Objects.requireNonNull;

import org.jspecify.annotations.NullMarked;

import demo.App;
import demo.Module1.BSimple;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

@NullMarked
public class TestSortedMap {
	@BeforeEach
	public void before() throws Exception {
		App.getInstance().Start();
	}

	@org.junit.jupiter.api.AfterEach
	void cleanup() {
		Assertions.assertEquals(Procedure.Success, App.Instance.getZeze().newProcedure(() -> {
			requireNonNull(App.Instance.demo_Module1).getTable1().remove(9182394L);
			return Procedure.Success;
		}, "sortedMap.cleanup").call());
	}

	@Test
	public void testSortedMap() {
		var table = requireNonNull(App.Instance.demo_Module1).getTable1();
		var app = App.Instance.getZeze();
		Assertions.assertEquals(Procedure.Success, app.newProcedure(() -> {
			table.remove(9182394L);
			return Procedure.Success;
		}, "sortedMap.reset").call());
		Assertions.assertEquals(Procedure.Success, app.newProcedure(() -> {
			var row = table.getOrAdd(9182394L);
			row.getSortedmap1().put(1, 1);
			row.getSortedmap2().put(1, new BSimple());
			return Procedure.Success;
		}, "sortedMap.insert").call());
		Assertions.assertEquals(Procedure.Success, app.newProcedure(() -> {
			var row = requireNonNull(table.get(9182394L));
			Assertions.assertEquals(1, requireNonNull(row.getSortedmap1().get(1)).intValue());
			Assertions.assertEquals(new BSimple(), row.getSortedmap2().get(1));
			return Procedure.Success;
		}, "sortedMap.verifyInserted").call());
		Assertions.assertEquals(Procedure.Success, app.newProcedure(() -> {
			var row = requireNonNull(table.get(9182394L));
			row.getSortedmap1().remove(1);
			row.getSortedmap2().remove(1);
			return Procedure.Success;
		}, "sortedMap.remove").call());
		Assertions.assertEquals(Procedure.Success, app.newProcedure(() -> {
			var row = requireNonNull(table.get(9182394L));
			Assertions.assertTrue(row.getSortedmap1().isEmpty());
			Assertions.assertTrue(row.getSortedmap2().isEmpty());
			return Procedure.Success;
		}, "sortedMap.verifyRemoved").call());
	}
}
