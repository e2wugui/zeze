package RelationalMapping;

import harness.Fast;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Set;
import Zeze.Metadata.Schemas;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

@Fast
public class TestRelationalTableDiff {
	private static void addColumn(ArrayList<Schemas.Column> columns, int id) {
		addColumn(columns, id, String.valueOf(id));
	}

	private static void addColumn(ArrayList<Schemas.Column> columns, int id, String name) {
		var variable = new Schemas.Variable();
		variable.id = id;
		variable.typeName = "int";
		var col = new Schemas.Column(name, new int[]{id}, variable, "");
		columns.add(col);
	}

	private static Set<Integer> variableIds(ArrayList<Schemas.Column> columns) {
		var result = new HashSet<Integer>();
		for (var column : columns)
			result.add(column.variableId);
		return result;
	}

	@Test
	public void recomputeClearsOldChangesAndHandlesEmptySides() {
		var table = new Schemas.RelationalTable("recompute");
		addColumn(table.current, 1);
		addColumn(table.current, 3);
		addColumn(table.previous, 1, "old");
		addColumn(table.previous, 2);
		for (int i = 0; i < 2; i++) {
			table.diff();
			Assertions.assertEquals(1, table.add.size());
			Assertions.assertEquals(1, table.remove.size());
			Assertions.assertEquals(1, table.change.size());
			Assertions.assertSame(table.previous.getFirst(), table.current.getFirst().change);
		}
		table.previous.clear();
		table.diff();
		Assertions.assertEquals(table.current, table.add);
		Assertions.assertTrue(table.remove.isEmpty());
		Assertions.assertTrue(table.change.isEmpty());
		Assertions.assertNull(table.current.getFirst().change);

		table.previous.addAll(table.current);
		table.current.clear();
		table.diff();
		Assertions.assertEquals(table.previous, table.remove);
		Assertions.assertTrue(table.add.isEmpty());
	}

	@Test
	public void testDiff() {
		// 【警告！这个测试构造的Column是不完整的】
		{
			var r = new Schemas.RelationalTable("table1");
			r.diff();
			Assertions.assertTrue(r.add.isEmpty());
			Assertions.assertTrue(r.remove.isEmpty());
			Assertions.assertTrue(r.change.isEmpty());
		}
		{
			var r = new Schemas.RelationalTable("table2");
			addColumn(r.current, 1);
			addColumn(r.current, 2);
			addColumn(r.current, 3);
			var comparator = new Schemas.ColumnComparator();
			r.current.sort(comparator);

			addColumn(r.previous, 1);
			addColumn(r.previous, 2);
			addColumn(r.previous, 3);
			r.previous.sort(comparator);

			r.diff();
			Assertions.assertTrue(r.add.isEmpty());
			Assertions.assertTrue(r.remove.isEmpty());
			Assertions.assertTrue(r.change.isEmpty());
		}
		{
			var r = new Schemas.RelationalTable("table3");
			addColumn(r.current, 1);
			addColumn(r.current, 3);
			addColumn(r.current, 4);
			addColumn(r.current, 5);
			addColumn(r.current, 6);
			var comparator = new Schemas.ColumnComparator();
			r.current.sort(comparator);

			addColumn(r.previous, 1);
			addColumn(r.previous, 2);
			addColumn(r.previous, 4, "44");
			addColumn(r.previous, 5);
			addColumn(r.previous, 7);
			r.previous.sort(comparator);

			r.diff();

			System.out.println(r.add);
			System.out.println(r.remove);
			System.out.println(r.change);

			Assertions.assertEquals(Set.of(3, 6), variableIds(r.add));
			Assertions.assertEquals(Set.of(2, 7), variableIds(r.remove));
			Assertions.assertEquals(Set.of(4), variableIds(r.change));
		}
		{
			var r = new Schemas.RelationalTable("table4");
			addColumn(r.current, 1);
			addColumn(r.current, 3);
			addColumn(r.current, 4);
			addColumn(r.current, 5);
			addColumn(r.current, 8);
			var comparator = new Schemas.ColumnComparator();
			r.current.sort(comparator);

			addColumn(r.previous, 1);
			addColumn(r.previous, 2);
			addColumn(r.previous, 4, "44");
			addColumn(r.previous, 5);
			addColumn(r.previous, 7);
			r.previous.sort(comparator);

			r.diff();

			System.out.println(r.add);
			System.out.println(r.remove);
			System.out.println(r.change);

			Assertions.assertEquals(Set.of(3, 8), variableIds(r.add));
			Assertions.assertEquals(Set.of(2, 7), variableIds(r.remove));
			Assertions.assertEquals(Set.of(4), variableIds(r.change));
		}
	}
}
