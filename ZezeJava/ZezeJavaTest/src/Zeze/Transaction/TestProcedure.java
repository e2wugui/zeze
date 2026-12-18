package Zeze.Transaction;

import static java.util.Objects.requireNonNull;

import org.jspecify.annotations.NullMarked;

import java.util.Comparator;
import Zeze.Serialize.Vector2;
import Zeze.Transaction.Procedure;
import demo.App;
import demo.Bean1;
import demo.Module1.BSimple;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

@NullMarked
public class TestProcedure {
	@BeforeEach
	public final void testInit() throws Exception {
		demo.App.getInstance().Start();
	}

	@AfterEach
	public final void testCleanup() throws Exception {
		Assertions.assertEquals(Procedure.Success, App.getInstance().getZeze().newProcedure(() -> {
			var table = requireNonNull(App.Instance.demo_Module1).getTable1();
			table.remove(19999L);
			table.remove(18989L);
			table.remove(18990L);
			return Procedure.Success;
		}, "procedure.cleanup").call());
	}

	@Test
	public final void testVector() {
		Assertions.assertEquals(Procedure.Success, requireNonNull(App.getInstance().Zeze).newProcedure(() -> {
			var v = requireNonNull(App.getInstance().demo_Module1).getTable1().getOrAdd(19999L);
			v.setVector2(new Vector2(1, 2));
			Assertions.assertEquals(new Vector2(1, 2), v.getVector2());
			return 0;
		}, "testVector1").call());

		Assertions.assertEquals(Procedure.LogicError, requireNonNull(App.getInstance().Zeze).newProcedure(() -> {
			var v = requireNonNull(App.getInstance().demo_Module1).getTable1().getOrAdd(19999L);
			Assertions.assertEquals(new Vector2(1, 2), v.getVector2());
			v.setVector2(new Vector2(3, 4));
			Assertions.assertEquals(new Vector2(3, 4), v.getVector2());
			return Procedure.LogicError;
		}, "testVector2").call());

		Assertions.assertEquals(Procedure.Success, requireNonNull(App.getInstance().Zeze).newProcedure(() -> {
			var v = requireNonNull(App.getInstance().demo_Module1).getTable1().getOrAdd(19999L);
			Assertions.assertEquals(new Vector2(1, 2), v.getVector2());
			App.getInstance().demo_Module1.getTable1().remove(19999L);
			return 0;
		}, "testVector3").call());
	}

	@Test
	public void testNestLogOneLogDynamic() {
		Assertions.assertEquals(0, requireNonNull(App.Instance.Zeze).newProcedure(() -> {
			var table = requireNonNull(App.Instance.demo_Module1).getTable1();
			table.remove(18989L);
			var value = table.getOrAdd(18989L);
			value.setBean12(new BSimple(1, 0, ""));
			value.getDynamic14().setBean(new BSimple(11, 0, ""));
			value.getSet10().add(1);
			value.getMap15().put(1L, 1L);
			value.getList9().add(new Bean1(1));
			Assertions.assertEquals(0, requireNonNull(App.Instance.Zeze).newProcedure(() -> {
				var value2 = requireNonNull(App.Instance.demo_Module1).getTable1().getOrAdd(18989L);
				value2.setBean12(new BSimple(2, 0, ""));
				value2.getDynamic14().setBean(new BSimple(12, 0, ""));
				value2.getSet10().add(2);
				value2.getMap15().put(1L, 2L);
				value2.getList9().add(new Bean1(2));
				return 0;
			}, "Nest").call());
			return 0;
		}, "testNestLogOneLogDynamic").call());
		Assertions.assertEquals(Procedure.Success, App.Instance.getZeze().newProcedure(() -> {
			var row = requireNonNull(requireNonNull(App.Instance.demo_Module1).getTable1().get(18989L));
			Assertions.assertEquals(2, row.getBean12().getInt_1());
			Assertions.assertEquals(12, Assertions.assertInstanceOf(BSimple.class, row.getDynamic14().getBean()).getInt_1());
			Assertions.assertEquals(2, row.getSet10().size());
			Assertions.assertTrue(row.getSet10().containsAll(java.util.Set.of(1, 2)));
			Assertions.assertEquals(2L, requireNonNull(row.getMap15().get(1L)).longValue());
			Assertions.assertEquals(2, row.getList9().size());
			Assertions.assertEquals(1, row.getList9().get(0).getV1());
			Assertions.assertEquals(2, row.getList9().get(1).getV1());
			return Procedure.Success;
		}, "verifyNestedCommit").call());
	}

	@Test
	public void testSortList() {
		int[] input = {9, -3, 7, 0, Integer.MAX_VALUE, -3, 1, Integer.MIN_VALUE, 0, 5};
		Assertions.assertEquals(0, requireNonNull(App.Instance.Zeze).newProcedure(() -> {
			var value = requireNonNull(App.Instance.demo_Module1).getTable1().getOrAdd(18990L);
			value.getList9().clear();
			for (int n : input)
				value.getList9().add(new Bean1(n));
			return 0;
		}, "testSortList1").call());

		Assertions.assertEquals(0, requireNonNull(App.Instance.Zeze).newProcedure(() -> {
			var value = requireNonNull(App.Instance.demo_Module1).getTable1().getOrAdd(18990L);
			value.getList9().sort(Comparator.comparingInt(Bean1::getV1));
			return 0;
		}, "testSortList2").call());

		var b = requireNonNull(App.Instance.demo_Module1).getTable1().selectDirty(18990L);
		Assertions.assertNotNull(b);
		java.util.Arrays.sort(input);
		Assertions.assertEquals(input.length, b.getList9().size());
		for (int i = 0; i < input.length; i++)
			Assertions.assertEquals(input[i], b.getList9().get(i).getV1(), "index=" + i);
	}
}
