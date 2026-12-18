package Zeze.Transaction;

import static java.util.Objects.requireNonNull;

import org.jspecify.annotations.NullMarked;

import java.nio.charset.StandardCharsets;
import java.util.Set;

import Zeze.Transaction.DynamicBean;
import Zeze.Transaction.GTable.GTable1;
import Zeze.Transaction.GTable.GTable2;
import Zeze.Transaction.Procedure;
import Zeze.Util.Json;
import demo.App;
import demo.Bean1ReadOnly;
import demo.ModuleGTable.BValue;
import demo.ModuleGTable.Bean1;
import org.junit.jupiter.api.Assertions;
import harness.Fast;
import org.junit.jupiter.api.Test;

@NullMarked
public class TestGTable {
	@Test
	public void testGTable1Basic() throws Exception {
		App.getInstance().Start();
		Assertions.assertEquals(Procedure.Success, App.Instance.getZeze().newProcedure(() -> {
			var table = requireNonNull(App.getInstance().demo_ModuleGTable).getGTable();
			table.remove(1L);
			return 0;
		}, "Remove Record").call());
		// putGTable
		Assertions.assertEquals(Procedure.Success, App.Instance.getZeze().newProcedure(() -> {
			var table = requireNonNull(App.getInstance().demo_ModuleGTable).getGTable();
			var gTable1 = table.getOrAdd(1L);
			Assertions.assertNull(gTable1.getGTable().get(1, 1));
			gTable1.getGTable().put(1, 1, 1);
			gTable1.getGTable2().put(1, "1", 1);
			gTable1.getGTable3().put(1, 1, new BValue.DynamicBean_gTable3());
			gTable1.getGTable4().put(1, "1", new BValue.DynamicBean_gTable4());
			Assertions.assertEquals(Integer.valueOf(1), gTable1.getGTable().get(1, 1));
			return 0;
		}, "putGTable").call());
		// check and put 2 and rollback
		Assertions.assertEquals(Procedure.LogicError, App.Instance.getZeze().newProcedure(() -> {
			var table = requireNonNull(App.getInstance().demo_ModuleGTable).getGTable();
			var gTable1 = table.getOrAdd(1L);
			Assertions.assertNull(gTable1.getGTable().get(2, 2));
			gTable1.getGTable().put(2, 2, 2);
			Assertions.assertEquals(Integer.valueOf(2), gTable1.getGTable().get(2, 2));
			return Procedure.LogicError; // rollback
		}, "putGTableRollback").call());
		// check 1 exist and 2 null
		Assertions.assertEquals(Procedure.Success, App.Instance.getZeze().newProcedure(() -> {
			var table = requireNonNull(App.getInstance().demo_ModuleGTable).getGTable();
			var gTable1 = table.getOrAdd(1L);
			Assertions.assertNotNull(gTable1.getGTable().get(1, 1));
			Assertions.assertNull(gTable1.getGTable().get(2, 2));
			return 0; // readonly and commit
		}, "GTableCheck").call());
	}

	@Test
	public void testGTable2Basic() throws Exception {
		App.getInstance().Start();
		Assertions.assertEquals(Procedure.Success, App.Instance.getZeze().newProcedure(() -> {
			var table = requireNonNull(App.getInstance().demo_ModuleGTable).getGTable2();
			table.remove(1L);
			return 0;
		}, "Remove Record").call());
		// putGTable
		Assertions.assertEquals(Procedure.Success, App.Instance.getZeze().newProcedure(() -> {
			var table = requireNonNull(App.getInstance().demo_ModuleGTable).getGTable2();
			var gTable1 = table.getOrAdd(1L);
			Assertions.assertNull(gTable1.getGTable().get(1, 1));
			gTable1.getGTable().put(1, 1, new Bean1());
			Assertions.assertEquals(new Bean1(), gTable1.getGTable().get(1, 1));
			return 0;
		}, "putGTable").call());
		// check and put 2 and rollback
		Assertions.assertEquals(Procedure.LogicError, App.Instance.getZeze().newProcedure(() -> {
			var table = requireNonNull(App.getInstance().demo_ModuleGTable).getGTable2();
			var gTable1 = table.getOrAdd(1L);
			Assertions.assertNull(gTable1.getGTable().get(2, 2));
			gTable1.getGTable().put(2, 2, new Bean1());
			Assertions.assertEquals(new Bean1(), gTable1.getGTable().get(2, 2));
			return Procedure.LogicError; // rollback
		}, "putGTableRollback").call());
		// check 1 exist and 2 null
		Assertions.assertEquals(Procedure.Success, App.Instance.getZeze().newProcedure(() -> {
			var table = requireNonNull(App.getInstance().demo_ModuleGTable).getGTable2();
			var gTable1 = table.getOrAdd(1L);
			Assertions.assertNotNull(gTable1.getGTable().get(1, 1));
			Assertions.assertNull(gTable1.getGTable().get(2, 2));
			return 0; // readonly and commit
		}, "checkGTable").call());
		Assertions.assertEquals(Procedure.LogicError, App.Instance.getZeze().newProcedure(() -> {
			var table = requireNonNull(App.getInstance().demo_ModuleGTable).getGTable2();
			var gTable1 = table.getOrAdd(1L);
			var bean1 = gTable1.getGTable().get(1, 1);
			Assertions.assertNotNull(bean1);
			bean1.setIntVar(123);
			return Procedure.LogicError; // rollback
		}, "setGTableBeanRollback").call());
		Assertions.assertEquals(Procedure.Success, App.Instance.getZeze().newProcedure(() -> {
			var table = requireNonNull(App.getInstance().demo_ModuleGTable).getGTable2();
			var gTable1 = table.getOrAdd(1L);
			var bean1 = gTable1.getGTable().get(1, 1);
			Assertions.assertNotNull(bean1);
			Assertions.assertEquals(0, bean1.getIntVar());
			return 0;
		}, "setGTableBeanRollbackCheck").call());
	}

	static class C1 {
		final GTable1<Integer, Long, Float> g = new GTable1<>(Integer.class, Long.class, Float.class);
	}

	static class C2 {
		final GTable2<Integer, Long, Bean1, Bean1ReadOnly> g = new GTable2<>(Integer.class, Long.class, Bean1.class);
	}

	@Test
	@Fast
	public void testGTable1() {
		var c = new C1();
		var g = c.g;
		g.put(1, 2L, 3.0f);
		var s = Json.toCompactString(c);
		g.clear();
		Json.parse(s, c);
		// 原先打印零断言（2026-09-20审核）：JSON往返必须恢复数据——GTable的JSON路径
		// 恰是FND7-10/FND8-31连环缺陷区，往返无守护=假覆盖（guava StandardTable.get(row,col)）
		Assertions.assertEquals(3.0f, g.get(1, 2L), "往返后数据必须恢复");
	}

	@Test
	@Fast
	public void testGTable2() {
		var c = new C2();
		var g = c.g;
		var b = new Bean1();
		b.setIntVar(3);
		g.put(1, 2L, b);
		var s = Json.toCompactString(c);
		g.clear();
		Json.parse(s, c);
		// 同上：Bean值往返必须恢复
		var restored = g.get(1, 2L);
		Assertions.assertNotNull(restored, "往返后条目必须存在");
		Assertions.assertEquals(3, restored.getIntVar(), "Bean字段必须恢复");
	}

	@Test
	public void testGTableRowCol() throws Exception {
		App.getInstance().Start();
		Assertions.assertEquals(Procedure.Success, App.Instance.getZeze().newProcedure(() -> {
			var table = requireNonNull(App.getInstance().demo_ModuleGTable).getGTable();
			table.remove(1L);
			return 0;
		}, "Remove Record").call());
		Assertions.assertEquals(Procedure.Success, App.Instance.getZeze().newProcedure(() -> {
			var table = requireNonNull(App.getInstance().demo_ModuleGTable).getGTable();
			var gTable1 = table.getOrAdd(1L);
			gTable1.getGTable().put(1, 1, 11);
			gTable1.getGTable().put(1, 2, 12);
			gTable1.getGTable().put(2, 1, 21);
			gTable1.getGTable().put(2, 2, 22);

			var result = Set.of(1, 2);
			var col = gTable1.getGTable().column(1);
			var row = gTable1.getGTable().row(1);
			Assertions.assertEquals(col.keySet(), result);
			Assertions.assertEquals(row.keySet(), result);
			col.put(3, 31);
			row.put(3, 13);
			Assertions.assertEquals(Integer.valueOf(31), gTable1.getGTable().get(3, 1));
			Assertions.assertEquals(Integer.valueOf(13), gTable1.getGTable().get(1, 3));
			result = Set.of(1, 2, 3);
			Assertions.assertEquals(col.keySet(), result);
			Assertions.assertEquals(row.keySet(), result);
			return 0;
		}, "putEntrys").call());
	}

	public static void main(String[] args) {
		System.out.println("PROXY".getBytes(StandardCharsets.UTF_8).length);
	}
}
