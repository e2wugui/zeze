package Zeze;

import Zeze.Metadata.SchemaCompatibility;
import Zeze.Metadata.RelationalSchema;
import Zeze.Metadata.SchemaSnapshot;
import Zeze.Metadata.SchemaCodecV4;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.lang.reflect.Modifier;
import java.util.HashMap;
import java.util.Map;
import Zeze.Transaction.DatabaseRelationalMapping;
import harness.Fast;
import org.junit.jupiter.api.Test;

/**
 * 验证 SchemaSnapshot 源头收紧后的默认值、快照独立展开列及 RelationalTable.currentKeyColumns final 非空契约。
 */
@Fast
public class TestSchemasLifecycleAndRelationalKeys {
	private static final DatabaseRelationalMapping MAPPING = new DatabaseRelationalMapping() {
		@Override
		public Zeze.Transaction.Database.Table openRelationalTable(String name) {
			throw new UnsupportedOperationException(name);
		}

		@Override
		public Map<String, String> getSqlTypeMap() {
			var map = new HashMap<String, String>();
			map.put("long", "BIGINT");
			map.put("int", "INT");
			return map;
		}

		@Override
		public String getKeyStringType() {
			return "VARCHAR(255)";
		}

		@Override
		public String getDecimalValueSqlType() {
			return "VARCHAR(255)";
		}
	};

	@Test
	public void tableDefaultsToVersionZeroAndRequiresName() {
		assertEquals(0, new SchemaSnapshot.Table("t", "long", "int").version());
		assertThrows(IllegalArgumentException.class, () -> new SchemaSnapshot.Table("", "long", "int"));
	}

	@Test
	public void decodedSnapshotsResolveTheirOwnNestedKeys() {
		var previous = SchemaCodecV4.decode(SchemaCodecV4.encode(nestedTable(true, 1)));
		var current = SchemaCodecV4.decode(SchemaCodecV4.encode(nestedTable(true, 2)));
		var diff = RelationalSchema.build(current, previous, MAPPING, "nested");
		assertEquals("__key_inner_v1", diff.getPreviousKeyColumns());
		assertEquals("__key_inner_v1,__key_inner_v2", diff.currentKeyColumns);
		assertEquals(1, diff.add.size());
		assertEquals("__key_inner_v2", diff.add.getFirst().name);
		assertThrows(IllegalStateException.class, () -> RelationalSchema.build(current, previous, MAPPING, "missing"));
	}

	private static SchemaSnapshot nestedTable(boolean asKey, int fieldCount) {
		var fields = new java.util.ArrayList<SchemaSnapshot.Field>();
		for (int i = 1; i <= fieldCount; i++)
			fields.add(new SchemaSnapshot.Field(i, "v" + i, "long"));
		return new SchemaSnapshot.Builder()
				.addBean(new SchemaSnapshot.Bean("Inner", true, fields, java.util.List.of()))
				.addBean(new SchemaSnapshot.Bean("Outer", asKey, new SchemaSnapshot.Field(1, "inner", "Inner")))
				.addBean(new SchemaSnapshot.Bean("Value", false))
				.addTable(new SchemaSnapshot.Table("nested", asKey ? "Outer" : "long", asKey ? "Value" : "Outer")).build();
	}

	@Test
	public void keyAndValueColumnsFollowFieldPathsInCreateTableSql() {
		var base = nestedTable(true, 2);
		var snapshot = new SchemaSnapshot.Builder().addTable(base.tables().get("nested"))
				.addBean(base.beans().get("Outer"))
				.addBean(new SchemaSnapshot.Bean("Inner", true, new SchemaSnapshot.Field(16, "v1", "long"),
						new SchemaSnapshot.Field(2, "v2", "long")))
				.addBean(new SchemaSnapshot.Bean("Value", false, new SchemaSnapshot.Field(1, "amount", "int"))).build();
		var table = RelationalSchema.build(snapshot, null, MAPPING, "nested");
		assertEquals("__key_inner_v2,__key_inner_v1", table.currentKeyColumns);
		var ddl = "nested(__key_inner_v2 BIGINT,__key_inner_v1 BIGINT,amount INT,"
				+ "PRIMARY KEY(__key_inner_v2,__key_inner_v1))";
		assertEquals("CREATE TABLE " + ddl, table.createTableSql(false));
		assertEquals("CREATE TABLE IF NOT EXISTS " + ddl, table.createTableSql());
	}

	@Test
	public void nestedBeanKeyCanLoseFieldsOnlyWhenUsedAsValue() {
		assertThrows(IllegalStateException.class, () ->
				SchemaCompatibility.checkAndMerge(nestedTable(true, 2), nestedTable(true, 1), true));
		assertDoesNotThrow(() -> SchemaCompatibility.checkAndMerge(nestedTable(true, 1), nestedTable(true, 2), true));
		assertDoesNotThrow(() -> SchemaCompatibility.checkAndMerge(nestedTable(false, 2), nestedTable(false, 1), true));
	}

	@Test
	public void retainedTableProtectsSharedAndNestedKeys() {
		for (var key : new String[]{"Inner", "Outer"}) {
			var base = nestedTable(true, 2);
			var previous = new SchemaSnapshot.Builder().addTable(new SchemaSnapshot.Table("nested", key, "Value"))
					.addBean(base.beans().get("Inner")).addBean(base.beans().get("Outer")).addBean(base.beans().get("Value")).build();
			var current = innerOnly();
			assertThrows(IllegalStateException.class, () -> SchemaCompatibility.precheck(previous, current, false));
			assertThrows(IllegalStateException.class, () -> SchemaCompatibility.checkAndMerge(previous, current, true));
		}
	}

	private static SchemaSnapshot innerOnly() {
		return new SchemaSnapshot.Builder().addBean(nestedTable(true, 1).beans().get("Inner"))
				.addTable(new SchemaSnapshot.Table("other", "long", "Inner")).build();
	}

	@Test
	public void retainedGridProtectsBothKeys() {
		for (var keys : new String[]{"Inner,long", "long,Inner"}) {
			var previous = new SchemaSnapshot.Builder().addBean(nestedTable(false, 2).beans().get("Inner"))
					.addBean(new SchemaSnapshot.Bean("Outer", false,
							new SchemaSnapshot.Field(1, "grid", "gtable", keys, "long", Map.of())))
					.addTable(new SchemaSnapshot.Table("nested", "long", "Outer")).build();
			var current = innerOnly();
			assertThrows(IllegalStateException.class, () -> SchemaCompatibility.precheck(previous, current, false));
			assertThrows(IllegalStateException.class, () -> SchemaCompatibility.checkAndMerge(previous, current, false));
			var empty = new SchemaSnapshot.Builder().build();
			assertEquals(previous, SchemaCompatibility.checkAndMerge(previous, empty, false).snapshot());
		}
	}

	@Test
	public void retainedValueProtectsItsMapKey() {
		var previous = new SchemaSnapshot.Builder().addBean(nestedTable(false, 2).beans().get("Inner"))
				.addBean(new SchemaSnapshot.Bean("Outer", false,
						new SchemaSnapshot.Field(1, "inner", "map", "Inner", "long", Map.of())))
				.addTable(new SchemaSnapshot.Table("nested", "long", "Outer")).build();
		var current = innerOnly();
		assertThrows(IllegalStateException.class, () -> SchemaCompatibility.checkAndMerge(previous, current, false));

		// 原表重新声明且移除了 map，Inner 只作普通值使用。
		var reopened = current.toBuilder().addBean(new SchemaSnapshot.Bean("Outer", false))
				.addTable(new SchemaSnapshot.Table("nested", "long", "Outer")).build();
		assertDoesNotThrow(() -> SchemaCompatibility.checkAndMerge(previous, reopened, false));
	}

	@Test
	public void relationalTableCurrentKeyColumnsIsFinalAndComputedBeforeConstruction() throws Exception {
		var field = RelationalSchema.RelationalTable.class.getField("currentKeyColumns");
		assertEquals(Modifier.PUBLIC | Modifier.FINAL, field.getModifiers());

		var schemas = new SchemaSnapshot.Builder().addBean(new SchemaSnapshot.Bean("TestBean", false,
				new SchemaSnapshot.Field(1, "count", "int")));
		var table = new SchemaSnapshot.Table("t_rel", "long", "TestBean");
		schemas.addTable(table);

		var relational = RelationalSchema.build(schemas.build(), null, MAPPING, table.name());
		assertEquals("__key", relational.currentKeyColumns);
		assertEquals(2, relational.current.size());
	}

	@Test
	public void keyRoleSurvivesChangedBeanKindAndAbsentTables() {
		var base = nestedTable(true, 2);
		for (var key : new String[]{"Outer", "Inner"}) {
			var table = new SchemaSnapshot.Table("t", key, "Value");
			var previous = new SchemaSnapshot.Builder().addTable(table)
					.addBean(base.beans().get("Inner")).addBean(base.beans().get("Outer"))
					.addBean(base.beans().get("Value")).build();
			for (boolean retained : new boolean[]{true, false}) {
				for (int count : new int[]{1, 2}) {
					var next = new SchemaSnapshot.Builder().addBean(new SchemaSnapshot.Bean("Inner", false,
							nestedTable(true, count).beans().get("Inner").fields().values(), java.util.List.of()));
					if (!retained)
						next.addTable(table).addBean(base.beans().get("Outer")).addBean(base.beans().get("Value"));
					var current = next.build();
					assertThrows(IllegalStateException.class, () -> SchemaCompatibility.precheck(previous, current, false));
					assertThrows(IllegalStateException.class, () -> SchemaCompatibility.checkAndMerge(previous, current, true));
				}
			}
		}
	}

	@Test
	public void restoringDeletedContainerFieldStillProtectsKeyBean() {
		var fullKey = nestedTable(true, 2).beans().get("Inner");
		var shrunkKey = nestedTable(true, 1).beans().get("Inner");
		var nonKeyBean = new SchemaSnapshot.Bean("Inner", false, fullKey.fields().values(), java.util.List.of());
		var containers = java.util.List.of(
				new SchemaSnapshot.Field(1, "entries", "map", "Inner", "long", Map.of()),
				new SchemaSnapshot.Field(1, "entries", "sortedmap", "Inner", "long", Map.of()),
				new SchemaSnapshot.Field(1, "entries", "gtable", "long,Inner", "long", Map.of()),
				new SchemaSnapshot.Field(1, "entries", "set", "", "Inner", Map.of()));
		for (var container : containers) {
			// 旧快照中容器字段已删除，且同时有一张普通值表引用 Inner，模拟先按非 Key 访问再恢复容器字段。
			var previous = new SchemaSnapshot.Builder()
					.addTable(new SchemaSnapshot.Table("a_value", "long", "Inner"))
					.addTable(new SchemaSnapshot.Table("z_owner", "long", "Owner"))
					.addBean(fullKey)
					.addBean(new SchemaSnapshot.Bean("Owner", false, java.util.List.of(), java.util.List.of(container)))
					.build();
			for (var brokenKey : java.util.List.of(shrunkKey, nonKeyBean)) {
				var current = new SchemaSnapshot.Builder()
						.addTable(new SchemaSnapshot.Table("a_value", "long", "Inner"))
						.addTable(new SchemaSnapshot.Table("z_owner", "long", "Owner"))
						.addBean(brokenKey)
						.addBean(new SchemaSnapshot.Bean("Owner", false, container))
						.build();
				assertThrows(IllegalStateException.class, () -> SchemaCompatibility.precheck(previous, current, true));
				assertThrows(IllegalStateException.class, () -> SchemaCompatibility.checkAndMerge(previous, current, true));
			}
			var intact = new SchemaSnapshot.Builder()
					.addTable(new SchemaSnapshot.Table("a_value", "long", "Inner"))
					.addTable(new SchemaSnapshot.Table("z_owner", "long", "Owner"))
					.addBean(fullKey)
					.addBean(new SchemaSnapshot.Bean("Owner", false, container))
					.build();
			assertDoesNotThrow(() -> SchemaCompatibility.checkAndMerge(previous, intact, true));
		}
	}
}
