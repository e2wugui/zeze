package Zeze.Transaction;

import java.util.List;
import java.util.Set;

import Zeze.Transaction.Collections.PSet1;
import harness.Fast;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

/**
 * FND7-08：PSet1/Set1Change的addAll/removeAll用批量plusAll/minusAll的same-instance
 * 判定"是否变化"，但pcollections的MapPSet批量操作恒新建包装——无变化也恒返回true、
 * 恒把c全量记入added/removed日志，违反Collection契约"发生了变化才返回true"。
 * 修复：逐项plus/minus判定（单项无变化返回同一实例），无变化时不记账不返回true。
 */
@Fast
public class TestSetBulkChangeReturn {

	@Test
	public void testUnmanagedAddAllNoChangeReturnsFalse() {
		var set = new PSet1<Integer>(Integer.class);
		Assertions.assertTrue(set.addAll(List.of(1, 2, 3)));
		Assertions.assertFalse(set.addAll(List.of(1, 2, 3)), "全已存在必须返回false（JDK契约）");
		Assertions.assertFalse(set.addAll(List.of(2)), "部分已存在（子集）同样无变化");
		Assertions.assertEquals(Set.of(1, 2, 3), set.getSet());

		Assertions.assertTrue(set.addAll(List.of(3, 4)), "含新元素返回true");
		Assertions.assertEquals(Set.of(1, 2, 3, 4), set.getSet());
	}

	@Test
	public void testUnmanagedRemoveAllNoChangeReturnsFalse() {
		var set = new PSet1<Integer>(Integer.class);
		set.addAll(List.of(1, 2, 3));
		Assertions.assertFalse(set.removeAll(List.of(7, 8)), "无交集必须返回false（JDK契约）");
		Assertions.assertEquals(Set.of(1, 2, 3), set.getSet());

		Assertions.assertTrue(set.removeAll(List.of(3, 9)), "含命中元素返回true");
		Assertions.assertEquals(Set.of(1, 2), set.getSet());
	}

	@Test
	public void testManagedAddAllNoChangeReturnsFalse() throws Exception {
		// 托管路径（Set1Change）：无变化时返回false且added/removed日志不膨胀。
		var app = Map2TestSupport.newApp("TestSetBulkChangeReturn");
		try {
			var table = (demo.Module1.tflush)java.util.Objects.requireNonNull(app.getTable("demo_Module1_tflush"));
			var result = app.newProcedure(() -> {
				var v = table.getOrAdd(7081L);
				var set = v.getSet10();
				set.clear();
				Assertions.assertTrue(set.addAll(List.of(1, 2, 3)));
				Assertions.assertFalse(set.addAll(List.of(1, 2, 3)), "托管路径全已存在必须返回false");
				Assertions.assertFalse(set.removeAll(List.of(7, 8)), "托管路径无交集必须返回false");
				Assertions.assertEquals(Set.of(1, 2, 3), set.getSet());
				// 有变化路径的返回值与最终内容不受影响
				Assertions.assertTrue(set.addAll(List.of(3, 4)));
				Assertions.assertTrue(set.removeAll(List.of(1, 9)));
				Assertions.assertEquals(Set.of(2, 3, 4), set.getSet());
				return 0L;
			}, "TestSetBulkManaged").call();
			Assertions.assertEquals(Zeze.Transaction.Procedure.Success, result, "事务必须成功");
		} finally {
			app.stop();
		}
	}
}
