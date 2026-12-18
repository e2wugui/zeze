package Zeze.Serialize;
import harness.Fast;
import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.Test;

import Zeze.Serialize.SQLStatement;

@Fast
public class TestSQLStatement {
	@Test
	public void testAppendFloatDouble() {
		// 有限值：产出合法的内联数值字面量（REPLACE/UPDATE ... SET col=value 语法可解析）
		var st = new SQLStatement();
		st.appendFloat("f", 1.5f);
		assertEquals("f=1.5", st.getSql().toString());
		st.appendDouble("d", -2.25);
		assertEquals("f=1.5, d=-2.25", st.getSql().toString());
		st.appendFloat("f2", 0.0f);
		st.appendDouble("d2", -0.0);
		assertEquals("f=1.5, d=-2.25, f2=0.0, d2=-0.0", st.getSql().toString());
		assertTrue(st.getParams().isEmpty()); // 数值路径不产生绑定参数

		for (double value : new double[]{Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY}) {
			for (boolean prefix : new boolean[]{false, true}) {
				var stmt = new SQLStatement();
				if (prefix)
					stmt.appendString("name", "existing");
				var sql = stmt.getSql().toString();
				var params = java.util.List.copyOf(stmt.getParams());
				var f = assertThrows(IllegalStateException.class, () -> stmt.appendFloat("float_col", (float)value));
				assertTrue(f.getMessage().contains("float_col"));
				assertEquals(sql, stmt.getSql().toString());
				assertEquals(params, stmt.getParams());
				var d = assertThrows(IllegalStateException.class, () -> stmt.appendDouble("double_col", value));
				assertTrue(d.getMessage().contains("double_col"));
				assertEquals(sql, stmt.getSql().toString());
				assertEquals(params, stmt.getParams());
			}
		}
	}
}
