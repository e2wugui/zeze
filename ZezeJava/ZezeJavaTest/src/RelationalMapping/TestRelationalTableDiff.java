package RelationalMapping;

import harness.Fast;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Set;
import Zeze.Metadata.RelationalSchema;
import Zeze.Metadata.SchemaSnapshot;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

@Fast
public class TestRelationalTableDiff {
	private static void addColumn(ArrayList<RelationalSchema.Column> columns, int id) {
		addColumn(columns, id, String.valueOf(id));
	}

	private static void addColumn(ArrayList<RelationalSchema.Column> columns, int id, String name) {
		addColumn(columns, id, name, "int");
	}

	private static void addColumn(ArrayList<RelationalSchema.Column> columns, int id, String name, String type) {
		var variable = new SchemaSnapshot.Field(id, name, type);
		var col = new RelationalSchema.Column(name, new int[]{id}, variable, "");
		columns.add(col);
	}

	private static Set<Integer> variableIds(ArrayList<RelationalSchema.Column> columns) {
		var result = new HashSet<Integer>();
		for (var column : columns)
			result.add(column.variableId);
		return result;
	}

	@Test
	public void typeChangesRespectSqlFamiliesAndWideningDirection() {
		var table = new RelationalSchema.RelationalTable("items");
		addColumn(table.previous, 1, "count", "int");
		addColumn(table.current, 1, "count", "long");
		addColumn(table.previous, 2, "payload", "string");
		addColumn(table.current, 2, "payload", "binary");
		addColumn(table.previous, 3, "flag", "boolean");
		addColumn(table.current, 3, "flag", "bool");
		addColumn(table.previous, 4, "entries", "map");
		addColumn(table.current, 4, "entries", "sortedmap");
		table.diff();
		Assertions.assertEquals(2, table.change.size());
		for (var type : new String[]{"short", "string", "bool"}) {
			table.current.clear();
			addColumn(table.current, 1, "count", type);
			var ex = Assertions.assertThrows(IllegalStateException.class, table::diff);
			Assertions.assertTrue(ex.getMessage().contains("items.count"));
			Assertions.assertTrue(ex.getMessage().contains("int"));
			Assertions.assertTrue(ex.getMessage().contains(type));
		}
		for (var pair : new String[][]{{"bool", "byte"}, {"byte", "bool"}}) {
			var invalid = new RelationalSchema.RelationalTable("flags");
			addColumn(invalid.previous, 1, "flag", pair[0]);
			addColumn(invalid.current, 1, "flag", pair[1]);
			var ex = Assertions.assertThrows(IllegalStateException.class, invalid::diff);
			Assertions.assertTrue(ex.getMessage().contains("flags.flag"));
			Assertions.assertTrue(ex.getMessage().contains(pair[0]));
			Assertions.assertTrue(ex.getMessage().contains(pair[1]));
		}
	}

	@Test
	public void legacyBooleanAliasExpandsViaCanonicalBoolSqlType() {
		var mapping = new Zeze.Transaction.DatabaseRelationalMapping() {
			@Override
			public Zeze.Transaction.Database.Table openRelationalTable(String name) {
				throw new UnsupportedOperationException(name);
			}

			@Override
			public java.util.Map<String, String> getSqlTypeMap() {
				return java.util.Map.of("long", "BIGINT", "bool", "BOOLEAN");
			}
		};
		var previous = new SchemaSnapshot.Builder()
				.addBean(new SchemaSnapshot.Bean("FlagBean", false, new SchemaSnapshot.Field(1, "active", "boolean")))
				.addTable(new SchemaSnapshot.Table("t_flags", "long", "FlagBean"))
				.build();
		var current = new SchemaSnapshot.Builder()
				.addBean(new SchemaSnapshot.Bean("FlagBean", false, new SchemaSnapshot.Field(1, "active", "bool")))
				.addTable(new SchemaSnapshot.Table("t_flags", "long", "FlagBean"))
				.build();
		var diff = RelationalSchema.build(current, previous, mapping, "t_flags");
		Assertions.assertEquals(2, diff.current.size());
		Assertions.assertEquals("BOOLEAN", diff.current.get(1).sqlType);
		Assertions.assertTrue(diff.add.isEmpty());
		Assertions.assertTrue(diff.remove.isEmpty());
		Assertions.assertTrue(diff.change.isEmpty());
	}

	@Test
	public void recomputeClearsOldChangesAndHandlesEmptySides() {
		var table = new RelationalSchema.RelationalTable("recompute");
		addColumn(table.current, 1);
		addColumn(table.current, 3);
		addColumn(table.previous, 1, "old");
		addColumn(table.previous, 2);
		for (int i = 0; i < 2; i++) {
			table.diff();
			Assertions.assertEquals(1, table.add.size());
			Assertions.assertEquals(1, table.remove.size());
			Assertions.assertEquals(1, table.change.size());
			Assertions.assertSame(table.previous.getFirst(), table.change.getFirst().previous());
			Assertions.assertSame(table.current.getFirst(), table.change.getFirst().current());
			Assertions.assertEquals("old", table.previousName(table.current.getFirst()));
			table.change.clear();
			Assertions.assertEquals("1", table.previousName(table.current.getFirst()));
		}
		table.previous.clear();
		table.diff();
		Assertions.assertEquals(table.current, table.add);
		Assertions.assertTrue(table.remove.isEmpty());
		Assertions.assertTrue(table.change.isEmpty());
		Assertions.assertEquals("1", table.previousName(table.current.getFirst()));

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
			var r = new RelationalSchema.RelationalTable("table1");
			r.diff();
			Assertions.assertTrue(r.add.isEmpty());
			Assertions.assertTrue(r.remove.isEmpty());
			Assertions.assertTrue(r.change.isEmpty());
		}
		{
			var r = new RelationalSchema.RelationalTable("table2");
			addColumn(r.current, 1);
			addColumn(r.current, 2);
			addColumn(r.current, 3);
			var comparator = RelationalSchema.COLUMN_ORDER;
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
			var r = new RelationalSchema.RelationalTable("table3");
			addColumn(r.current, 1);
			addColumn(r.current, 3);
			addColumn(r.current, 4);
			addColumn(r.current, 5);
			addColumn(r.current, 6);
			var comparator = RelationalSchema.COLUMN_ORDER;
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
			Assertions.assertEquals(1, r.change.size());
			Assertions.assertEquals(4, r.change.getFirst().current().variableId);
		}
		{
			var r = new RelationalSchema.RelationalTable("table4");
			addColumn(r.current, 1);
			addColumn(r.current, 3);
			addColumn(r.current, 4);
			addColumn(r.current, 5);
			addColumn(r.current, 8);
			var comparator = RelationalSchema.COLUMN_ORDER;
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
			Assertions.assertEquals(1, r.change.size());
			Assertions.assertEquals(4, r.change.getFirst().current().variableId);
		}
	}
}
