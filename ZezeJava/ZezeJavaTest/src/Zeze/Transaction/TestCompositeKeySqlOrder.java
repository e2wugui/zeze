package Zeze.Transaction;

import java.util.ArrayList;
import java.util.List;
import Zeze.Serialize.SQLStatement;
import demo.PageKey;
import demo.PagePosition;
import harness.Fast;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Fast
public class TestCompositeKeySqlOrder {
	@Test
	void cursorFollowsFieldIdsAtEveryLevel() {
		// 构造参数按声明顺序 (b, a)，关系表按字段 ID (a, b) 排序。
		var first = new PagePosition(2, 1);
		var second = new PagePosition(1, 2);
		assertTrue(first.compareTo(second) < 0);
		var statement = new SQLStatement();
		var parents = new ArrayList<>(List.of("__key"));
		first.encodeSQLStatement(parents, statement);
		assertEquals("__key_a=1, __key_b=2", statement.getSql().toString());
		statement.clear();
		new PageKey("end", first, "start").encodeSQLStatement(parents, statement);
		assertEquals(List.of("start", "end"), statement.getParams());
		assertEquals(List.of("__key"), parents);
		var columns = " WHERE (__key_tenant, __key_position_a, __key_position_b, __key_suffix) ";
		var sql = statement.getSql().toString();
		assertEquals(columns + "> (?, 1, 2, ?)", DatabasePostgreSQL.pagedKeyWhere(sql, true));
		assertEquals(columns + "< (?, 1, 2, ?)", DatabasePostgreSQL.pagedKeyWhere(sql, false));
	}
}
