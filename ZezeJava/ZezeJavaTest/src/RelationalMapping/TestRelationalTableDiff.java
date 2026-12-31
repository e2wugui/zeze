package RelationalMapping;

import harness.Fast;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import Zeze.Metadata.RelationalSchema;
import Zeze.Metadata.RelationalSchema.Column;
import Zeze.Metadata.RelationalSchema.RelationalTable;
import Zeze.Metadata.SchemaSnapshot;
import Zeze.Transaction.Database;
import Zeze.Transaction.DatabaseRelationalMapping;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

@Fast
public class TestRelationalTableDiff {
	private static Column column(int id) {
		return column(id, String.valueOf(id), "int");
	}

	private static Column column(int id, String name) {
		return column(id, name, "int");
	}

	private static Column column(int id, String name, String type) {
		var variable = new SchemaSnapshot.Field(id, name, type);
		return new Column(name, new int[]{id}, variable, "");
	}

	private static Set<Integer> variableIds(List<Column> columns) {
		var result = new HashSet<Integer>();
		for (var column : columns)
			result.add(column.variableId);
		return result;
	}

	@Test
	public void typeChangesRespectSqlFamiliesAndWideningDirection() {
		var previous = List.of(
				column(1, "count", "int"),
				column(2, "payload", "string"),
				column(3, "flag", "boolean"),
				column(4, "entries", "map"));
		var current = List.of(
				column(1, "count", "long"),
				column(2, "payload", "binary"),
				column(3, "flag", "bool"),
				column(4, "entries", "sortedmap"));
		var table = RelationalTable.diff("items", current, previous);
		Assertions.assertEquals(2, table.change.size());
		for (var type : new String[]{"short", "string", "bool"}) {
			var incompatible = List.of(column(1, "count", type));
			var ex = Assertions.assertThrows(IllegalStateException.class,
					() -> RelationalTable.diff("items", incompatible, previous));
			Assertions.assertTrue(ex.getMessage().contains("items.count"));
			Assertions.assertTrue(ex.getMessage().contains("int"));
			Assertions.assertTrue(ex.getMessage().contains(type));
		}
		for (var pair : new String[][]{{"bool", "byte"}, {"byte", "bool"}}) {
			var ex = Assertions.assertThrows(IllegalStateException.class,
					() -> RelationalTable.diff("flags", List.of(column(1, "flag", pair[1])), List.of(column(1, "flag", pair[0]))));
			Assertions.assertTrue(ex.getMessage().contains("flags.flag"));
			Assertions.assertTrue(ex.getMessage().contains(pair[0]));
			Assertions.assertTrue(ex.getMessage().contains(pair[1]));
		}
	}

	@Test
	public void legacyBooleanAliasExpandsViaCanonicalBoolSqlType() {
		var mapping = new DatabaseRelationalMapping() {
			@Override
			public Database.Table openRelationalTable(String name) {
				throw new UnsupportedOperationException(name);
			}

			@Override
			public Map<String, String> getSqlTypeMap() {
				return Map.of("long", "BIGINT", "bool", "BOOLEAN");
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
	public void diffIsImmutableAndHandlesEmptySides() {
		var current = List.of(column(1), column(3));
		var previous = List.of(column(1, "old"), column(2));
		var table = RelationalTable.diff("recompute", current, previous);
		Assertions.assertEquals(1, table.add.size());
		Assertions.assertEquals(1, table.remove.size());
		Assertions.assertEquals(1, table.change.size());
		Assertions.assertSame(previous.getFirst(), table.change.getFirst().previous());
		Assertions.assertSame(current.getFirst(), table.change.getFirst().current());
		Assertions.assertEquals("old", table.previousName(table.current.getFirst()));
		Assertions.assertThrows(UnsupportedOperationException.class, table.current::clear);
		Assertions.assertThrows(UnsupportedOperationException.class, table.previous::clear);
		Assertions.assertThrows(UnsupportedOperationException.class, table.add::clear);
		Assertions.assertThrows(UnsupportedOperationException.class, table.remove::clear);
		Assertions.assertThrows(UnsupportedOperationException.class, table.change::clear);

		var allAdd = RelationalTable.diff("allAdd", current, List.of());
		Assertions.assertEquals(current, allAdd.add);
		Assertions.assertTrue(allAdd.remove.isEmpty());
		Assertions.assertTrue(allAdd.change.isEmpty());
		Assertions.assertEquals("1", allAdd.previousName(allAdd.current.getFirst()));

		var allRemove = RelationalTable.diff("allRemove", List.of(), current);
		Assertions.assertEquals(current, allRemove.remove);
		Assertions.assertTrue(allRemove.add.isEmpty());
	}

	@Test
	public void reconcileFiltersAppliedChangesAndHealsMissingColumnsWithoutMutation() {
		var mapping = new DatabaseRelationalMapping() {
			@Override
			public Database.Table openRelationalTable(String name) {
				throw new UnsupportedOperationException(name);
			}

			@Override
			public Map<String, String> getSqlTypeMap() {
				return Map.of("long", "BIGINT", "int", "INT");
			}
		};
		var previous = new SchemaSnapshot.Builder()
				.addBean(new SchemaSnapshot.Bean("Item", false,
						new SchemaSnapshot.Field(1, "oldName", "int"),
						new SchemaSnapshot.Field(2, "removedCol", "int")))
				.addTable(new SchemaSnapshot.Table("items", "long", "Item"))
				.build();
		var current = new SchemaSnapshot.Builder()
				.addBean(new SchemaSnapshot.Bean("Item", false,
						new SchemaSnapshot.Field(1, "newName", "long"),
						new SchemaSnapshot.Field(3, "addedCol", "int")))
				.addTable(new SchemaSnapshot.Table("items", "long", "Item"))
				.build();
		var table = RelationalSchema.build(current, previous, mapping, "items");

		// 模拟重启前已应用重命名与删除，仅剩 addedCol 尚未添加；同时验证大小写折叠（如 PostgreSQL）。
		var physicalLower = Set.of("__key", "newname");
		var partial = table.reconcile(col -> physicalLower.contains(col.toLowerCase(Locale.ROOT)));
		Assertions.assertFalse(partial.healed());
		Assertions.assertFalse(partial.rebuildPrimaryKey());
		Assertions.assertEquals(List.of("addedCol"), partial.add().stream().map(c -> c.name).toList());
		Assertions.assertTrue(partial.remove().isEmpty());
		Assertions.assertTrue(partial.change().isEmpty());

		// 原始 RelationalTable 未被篡改，重复对账与 previousName 查询结果保持不变。
		Assertions.assertEquals(1, table.add.size());
		Assertions.assertEquals(1, table.remove.size());
		Assertions.assertEquals(1, table.change.size());
		Assertions.assertEquals("oldName", table.previousName(table.current.get(1)));

		// 全部物理变更已到位后，对账计划为空。
		var done = table.reconcile(Set.of("__key", "newName", "addedCol")::contains);
		Assertions.assertTrue(done.isEmpty());

		// 元数据无差分但物理缺列时触发自愈补列。
		var same = RelationalSchema.build(current, current, mapping, "items");
		var healed = same.reconcile(Set.of("__key", "newName")::contains);
		Assertions.assertTrue(healed.healed());
		Assertions.assertEquals(List.of("addedCol"), healed.add().stream().map(c -> c.name).toList());
		Assertions.assertTrue(healed.remove().isEmpty());
		Assertions.assertTrue(healed.change().isEmpty());
	}

	@Test
	public void testDiff() {
		{
			var r = RelationalTable.diff("table1", List.of(), List.of());
			Assertions.assertTrue(r.add.isEmpty());
			Assertions.assertTrue(r.remove.isEmpty());
			Assertions.assertTrue(r.change.isEmpty());
		}
		{
			var r = RelationalTable.diff("table2",
					List.of(column(3), column(1), column(2)),
					List.of(column(2), column(1), column(3)));
			Assertions.assertTrue(r.add.isEmpty());
			Assertions.assertTrue(r.remove.isEmpty());
			Assertions.assertTrue(r.change.isEmpty());
		}
		{
			var r = RelationalTable.diff("table3",
					List.of(column(1), column(3), column(4), column(5), column(6)),
					List.of(column(1), column(2), column(4, "44"), column(5), column(7)));
			Assertions.assertEquals(Set.of(3, 6), variableIds(r.add));
			Assertions.assertEquals(Set.of(2, 7), variableIds(r.remove));
			Assertions.assertEquals(1, r.change.size());
			Assertions.assertEquals(4, r.change.getFirst().current().variableId);
		}
		{
			var current = new ArrayList<>(List.of(column(1), column(3), column(4), column(5), column(8)));
			var previous = new ArrayList<>(List.of(column(1), column(2), column(4, "44"), column(5), column(7)));
			var r = RelationalTable.diff("table4", current, previous);
			Assertions.assertEquals(Set.of(3, 8), variableIds(r.add));
			Assertions.assertEquals(Set.of(2, 7), variableIds(r.remove));
			Assertions.assertEquals(1, r.change.size());
			Assertions.assertEquals(4, r.change.getFirst().current().variableId);
		}
	}
}
