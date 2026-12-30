package Zeze;

import Zeze.Metadata.SchemaCompatibility;
import Zeze.Metadata.Schemas;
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
 * 验证 Schemas 源头收紧后的默认值、快照独立展开列及 RelationalTable.currentKeyColumns final 非空契约。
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
	public void tableDefaultsToEmptyStrings() {
		var table = new Schemas.Table();
		assertEquals("", table.name);
		assertEquals("", table.keyName);
		assertEquals("", table.valueName);
	}

	@Test
	public void decodedSnapshotsResolveTheirOwnNestedKeys() {
		var previous = new Schemas();
		previous.decode(Zeze.Serialize.ByteBuffer.encode(nestedTable(true, 1)));
		var current = new Schemas();
		current.decode(Zeze.Serialize.ByteBuffer.encode(nestedTable(true, 2)));
		var diff = current.newRelationalTable(MAPPING, "nested", previous);
		assertEquals("__key_inner_v1", diff.getPreviousKeyColumns());
		assertEquals("__key_inner_v1,__key_inner_v2", diff.currentKeyColumns);
		assertEquals(1, diff.add.size());
		assertEquals("__key_inner_v2", diff.add.getFirst().name);
		assertThrows(IllegalStateException.class, () -> current.newRelationalTable(MAPPING, "missing", previous));
	}

	private static Schemas nestedTable(boolean asKey, int fieldCount) {
		var schemas = new Schemas();
		var inner = new Schemas.Bean("Inner", true);
		for (int i = 1; i <= fieldCount; i++) {
			var field = new Schemas.Variable();
			field.id = i;
			field.name = "v" + i;
			field.typeName = "long";
			inner.addVariable(field);
		}
		schemas.addBean(inner);
		var outer = new Schemas.Bean("Outer", asKey);
		var nested = new Schemas.Variable();
		nested.id = 1;
		nested.name = "inner";
		nested.typeName = "Inner";
		outer.addVariable(nested);
		schemas.addBean(outer);
		schemas.addBean(new Schemas.Bean("Value", false));
		var table = new Schemas.Table("nested", asKey ? "Outer" : "long", asKey ? "Value" : "Outer");
		schemas.addTable(table);
		return schemas;
	}

	@Test
	public void nestedBeanKeyCanLoseFieldsOnlyWhenUsedAsValue() {
		assertThrows(IllegalStateException.class, () ->
				SchemaCompatibility.check(nestedTable(true, 2), nestedTable(true, 1), true));
		assertDoesNotThrow(() -> SchemaCompatibility.check(nestedTable(true, 1), nestedTable(true, 2), true));
		assertDoesNotThrow(() -> SchemaCompatibility.check(nestedTable(false, 2), nestedTable(false, 1), true));
	}

	@Test
	public void retainedTableProtectsSharedAndNestedKeys() {
		for (var key : new String[]{"Inner", "Outer"}) {
			var previous = nestedTable(true, 2);
			previous.tables.get("nested").keyName = key;
			var current = nestedTable(true, 1);
			current.tables.clear();
			current.beans.remove("Outer");
			current.addTable(new Schemas.Table("other", "long", "Inner"));
			assertThrows(IllegalStateException.class, () -> SchemaCompatibility.precheck(previous, current, false));
			assertThrows(IllegalStateException.class, () -> SchemaCompatibility.check(previous, current, true));
		}
	}

	@Test
	public void retainedValueProtectsItsMapKey() {
		var previous = nestedTable(false, 2);
		var map = previous.beans.get("Outer").getVariables().get(1);
		map.typeName = "map";
		map.keyName = "Inner";
		map.valueName = "long";
		var current = nestedTable(false, 1);
		current.tables.clear();
		current.beans.remove("Outer");
		current.addTable(new Schemas.Table("other", "long", "Inner"));
		assertThrows(IllegalStateException.class, () -> SchemaCompatibility.check(previous, current, false));

		// 原表重新声明且移除了 map，Inner 只作普通值使用。
		current.addBean(new Schemas.Bean("Outer", false));
		current.addTable(new Schemas.Table("nested", "long", "Outer"));
		assertDoesNotThrow(() -> SchemaCompatibility.check(previous, current, false));
	}

	@Test
	public void relationalTableCurrentKeyColumnsIsFinalAndComputedBeforeConstruction() throws Exception {
		var field = Schemas.RelationalTable.class.getField("currentKeyColumns");
		assertEquals(Modifier.PUBLIC | Modifier.FINAL, field.getModifiers());

		var schemas = new Schemas();
		var bean = new Schemas.Bean("TestBean", false);
		var v = new Schemas.Variable();
		v.id = 1;
		v.name = "count";
		v.typeName = "int";
		bean.addVariable(v);
		schemas.addBean(bean);
		var table = new Schemas.Table("t_rel", "long", "TestBean");
		schemas.addTable(table);

		var relational = schemas.newRelationalTable(MAPPING, table.name, null);
		assertEquals("__key", relational.currentKeyColumns);
		assertEquals(2, relational.current.size());
	}
}
