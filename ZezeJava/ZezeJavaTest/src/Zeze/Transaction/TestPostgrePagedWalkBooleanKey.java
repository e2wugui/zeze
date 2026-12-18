package Zeze.Transaction;

import org.jspecify.annotations.NullMarked;

import java.util.List;

import Zeze.Serialize.SQLStatement;
import harness.Fast;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import org.junit.jupiter.api.Test;
import static Zeze.Transaction.DatabaseJdbc.pagedKeyWhere;

/**
 * PostgreSQL 支持 boolean 标量和复合行值的大小比较。分页从首批返回的 boolean
 * 起始键继续时应构造排他谓词，不能仅因 SQLStatement.appendBoolean 产生 true/false 就拒绝。
 * 本类测试真实 SQL 装配函数；服务器能力由独立 PostgreSQL 17.6 实例执行相同谓词验证，
 * 此 Fast 测试自身不连接数据库。
 */
@Fast
@NullMarked
public class TestPostgrePagedWalkBooleanKey {

	private static void checkPredicate(String sql, boolean asc, String expected) {
		var where = pagedKeyWhere(sql, asc);
		// 前置空白用于拼接表名，WHERE 后的列名也必须与关键字分开。
		assertTrue(where.matches("(?is)\\s+WHERE(?=\\s|\\().+"), where);
		assertEquals(expected, where.strip().substring(5).replaceAll("\\s*([(),<>])\\s*", "$1").strip());
	}

	private static void checkBoth(String sql, String columns, String values) {
		checkPredicate(sql, true, columns + ">" + values);
		checkPredicate(sql, false, columns + "<" + values);
	}

	@Test
	public void testBooleanSingleColumnForwardAndBackward() {
		var st = new SQLStatement();
		st.appendBoolean("flag", false);
		checkPredicate(st.getSql().toString(), true, "flag>false");
		st.clear();
		st.appendBoolean("flag", true);
		checkPredicate(st.getSql().toString(), false, "flag<true");
	}

	@Test
	public void testBooleanFirstInCompositeKey() {
		var st = new SQLStatement();
		st.appendBoolean("flag", false);
		st.appendInt("seq", 2);
		checkBoth(st.getSql().toString(), "(flag,seq)", "(false,2)");
	}

	@Test
	public void testBooleanLastInCompositeKey() {
		var st = new SQLStatement();
		st.appendInt("seq", 1);
		st.appendBoolean("flag", true);
		checkBoth(st.getSql().toString(), "(seq,flag)", "(1,true)");
	}

	@Test
	public void testBooleanAlongsideBoundString() {
		var st = new SQLStatement();
		st.appendString("tenant", "tenant_1");
		st.appendBoolean("flag", false);
		checkBoth(st.getSql().toString(), "(tenant,flag)", "(?,false)");
		assertEquals(List.of("tenant_1"), st.getParams());
	}

	@Test
	public void testNonBooleanPredicatesUnchanged() {
		checkBoth("id=1", "id", "1");
		checkBoth("id=1, seq=5", "(id,seq)", "(1,5)");
		checkBoth("name=?, seq=5", "(name,seq)", "(?,5)");
	}
}
