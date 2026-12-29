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
 * 验证 Schemas 源头收紧后的默认值、未编译生命周期异常语义及 RelationalTable.currentKeyColumns final 非空契约。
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
	public void tableDefaultsToEmptyStringsAndUncompiledThrowsIllegalStateException() {
		var table = new Schemas.Table();
		assertEquals("", table.name);
		assertEquals("", table.keyName);
		assertEquals("", table.valueName);

		assertThrows(IllegalStateException.class, () ->
				table.buildRelationalColumns(new java.util.ArrayList<>(), MAPPING));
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
		schemas.compile();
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
		schemas.compile();

		var relational = Schemas.newRelationalTable(MAPPING, table, null);
		assertEquals("__key", relational.currentKeyColumns);
		assertEquals(2, relational.current.size());
	}
}
