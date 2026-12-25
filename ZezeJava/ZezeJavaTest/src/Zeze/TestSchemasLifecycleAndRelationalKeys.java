package Zeze;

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

		var other = new Schemas.Table("t1", "long", "b1");
		var ctx = new Schemas.Context();
		assertThrows(IllegalStateException.class, () -> other.isCompatible(other, ctx));

		var variable = new Schemas.Variable();
		variable.name = "v1";
		variable.typeName = "int";
		assertThrows(IllegalStateException.class, variable::update);
	}

	@Test
	public void checkedHashCodeAndCheckResultUpdateHandleUnsetFieldsSafely() {
		var checked = new Schemas.Checked();
		assertEquals(0, checked.hashCode());

		var emptyResult = new Schemas.CheckResult();
		assertDoesNotThrow(emptyResult::update);

		var pendingResult = new Schemas.CheckResult();
		pendingResult.addUpdate(bean -> { }, null);
		assertThrows(IllegalStateException.class, pendingResult::update);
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
