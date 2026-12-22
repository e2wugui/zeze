package Zeze.Transaction;

import Zeze.Transaction.Collections.ChangeFixture;

import static java.util.Objects.requireNonNull;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import Zeze.Transaction.Collections.Map1Change;
import Zeze.Transaction.Collections.Set1Change;
import Zeze.Transaction.Collections.SortedMap1Change;
import harness.Fast;
import demo.Module1.tflush;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

/**
 * kimi-audit01 T-25回归：批量操作部分命中时把未变化元素也记入增量（幻影增量）。
 * Set1Change.addAll/removeAll先正确判定"是否真有变化"，但只要一项变化就把c全量记入
 * added/removed（set={a}时addAll([a,b])的a、removeAll([a,x])的x都是幻影）；
 * Map1Change/SortedMap1Change.putAll同构（值未变的键全量记入replaced）；单项put等值新实例也不能记入。
 * commit写回与applyDelta幂等不受影响，但幻影增量进入Changes通知链，
 * 按增量驱动的下游监听器（推送、索引维护）会产生错误动作。
 * 测试：部分命中的批量操作及等值单项put后，日志增量必须只含真实变化。
 */
@Fast
public class TestSetMapPartialChangePhantomDelta {

	/** 托管PSet1路径：{1}上addAll([1,2])/removeAll([1,9])的增量只含真实变化。 */
	@Test
	public void testSetBulkPartialChangeDelta() throws Exception {
		var app = Map2TestSupport.newApp("TestT25SetPhantom");
		try {
			var table = (tflush)requireNonNull(app.getTable("demo_Module1_tflush"));
			var completed = new AtomicInteger();
			table.getChangeListenerMap().addListener((key, record) -> {
				if (record.getState() != Changes.Record.Edit)
					return;
				var log = (Set1Change<Integer>)requireNonNull(record.getVariableChange(tflush.VAR_set10));
				assertEquals(Set.of(1, 2), ChangeFixture.modifiedSnapshot(log).keySet());
				Assertions.assertNull(ChangeFixture.modifiedSnapshot(log).get(1));
				Assertions.assertNotNull(ChangeFixture.modifiedSnapshot(log).get(2));
				completed.incrementAndGet();
			});
			// 第一事务：提交{1}（其日志随事务结束，第二事务的日志从零开始）
			Assertions.assertEquals(Procedure.Success, app.newProcedure(() -> {
				var set = table.getOrAdd(7082L).getSet10();
				set.clear();
				set.addAll(List.of(1));
				return Procedure.Success;
			}, "T25.Prepare").call());

			var result = app.newProcedure(() -> {
				var set = table.getOrAdd(7082L).getSet10();
				var logKey = requireNonNull(set.parent()).objectId() + set.variableId();
				Assertions.assertNull(requireNonNull(Transaction.getCurrent()).getLog(logKey), "第二事务在批量操作前不得有日志");

				// set={1}：addAll([1,2])中1已存在——真实新增只有2
				Assertions.assertTrue(set.addAll(List.of(1, 2)));
				var log = (Set1Change<Integer>)set.createChange(Transaction.getCurrent().getLog(logKey));
				Assertions.assertEquals(Set.of(2), ChangeFixture.modifiedSnapshot(requireNonNull(log)).keySet(), "部分命中addAll的added不得含已存在元素（幻影add）");
				Assertions.assertNotNull(ChangeFixture.modifiedSnapshot(log).get(2), "新增项的标记应非空");

				// set={1,2}：removeAll([1,9])中9不存在——真实移除只有1
				Assertions.assertTrue(set.removeAll(List.of(1, 9)));
				log = (Set1Change<Integer>)set.createChange(Transaction.getCurrent().getLog(logKey));
				var removedKeys = new HashSet<Integer>();
				log.forEachModified(item -> { }, removedKeys::add);
				Assertions.assertEquals(Set.of(1), removedKeys, "部分命中removeAll的removed不得含不存在元素（幻影remove）");
				Assertions.assertNull(ChangeFixture.modifiedSnapshot(log).get(1), "移除项以 null tombstone 表示");
				return Procedure.Success;
			}, "T25.SetDelta").call();
			Assertions.assertEquals(Procedure.Success, result, "事务必须成功");
			assertEquals(1, completed.get(), "validated edit notification");
		} finally {
			app.stop();
		}
	}

	/** 托管PMap1/PSortedMap1路径：put/putAll只记录值真实变化的键。 */
	@Test
	@SuppressWarnings("removal") // 要求与原值身份不同，不依赖 Integer 缓存上限。
	public void testMapPutAndPutAllPartialChangeDelta() throws Exception {
		var app = Map2TestSupport.newApp("TestT25MapPhantom");
		try {
			var table = (tflush)requireNonNull(app.getTable("demo_Module1_tflush"));
			var completed = new AtomicInteger();
			table.getChangeListenerMap().addListener((key, record) -> {
				if (record.getState() != Changes.Record.Edit)
					return;
				var log = (Map1Change<Integer, Integer>)requireNonNull(record.getVariableChange(tflush.VAR_map40));
				var sorted = (SortedMap1Change<Integer, Integer>)requireNonNull(record.getVariableChange(tflush.VAR_sortedmap1));
				assertEquals(Map.of(2, 200), ChangeFixture.modifiedSnapshot(log));
				assertEquals(Map.of(3, 300), ChangeFixture.modifiedSnapshot(sorted));
				completed.incrementAndGet();
			});
			Assertions.assertEquals(Procedure.Success, app.newProcedure(() -> {
				var v = table.getOrAdd(7083L);
				v.getMap40().clear();
				v.getMap40().put(1, 100);
				v.getMap40().put(10, 1000);
				v.getSortedmap1().clear();
				v.getSortedmap1().put(1, 100);
				v.getSortedmap1().put(10, 1000);
				return Procedure.Success;
			}, "T25.PrepareMap").call());

			var result = app.newProcedure(() -> {
				var map = table.getOrAdd(7083L).getMap40();
				var mapLogKey = requireNonNull(map.parent()).objectId() + map.variableId();
				Assertions.assertNull(requireNonNull(Transaction.getCurrent()).getLog(mapLogKey), "第二事务在put前不得有日志");

				var equal = new Integer(1000);
				Assertions.assertNotSame(map.get(10), equal);
				map.put(10, equal);
				var log = (Map1Change<Integer, Integer>)map.createChange(Transaction.getCurrent().getLog(mapLogKey));
				Assertions.assertFalse(ChangeFixture.modifiedSnapshot(requireNonNull(log)).containsKey(10),
						"put等值新实例不得留下幻影增量");

				// {1:100}上putAll({1:100, 2:200})：键1值未变——真实变化只有键2
				map.putAll(Map.of(1, 100, 2, 200));
				// 每个消费载荷只借用创建时的最终增量，不要求之前的空投影追踪后续写入。
				log = (Map1Change<Integer, Integer>)map.createChange(Transaction.getCurrent().getLog(mapLogKey));
				Assertions.assertEquals(Map.of(2, 200), ChangeFixture.modifiedSnapshot(log),
						"部分变化putAll的modified不得含值未变的键（幻影增量）");

				var smap = table.getOrAdd(7083L).getSortedmap1();
				var smapLogKey = requireNonNull(smap.parent()).objectId() + smap.variableId();
				var sortedEqual = new Integer(1000);
				Assertions.assertNotSame(smap.get(10), sortedEqual);
				smap.put(10, sortedEqual);
				var slog = (SortedMap1Change<Integer, Integer>)smap.createChange(Transaction.getCurrent().getLog(smapLogKey));
				Assertions.assertFalse(ChangeFixture.modifiedSnapshot(requireNonNull(slog)).containsKey(10),
						"SortedMap1Change.put同构：等值新实例不得留下幻影增量");
				smap.putAll(Map.of(1, 100, 3, 300));
				slog = (SortedMap1Change<Integer, Integer>)smap.createChange(Transaction.getCurrent().getLog(smapLogKey));
				Assertions.assertEquals(Map.of(3, 300), ChangeFixture.modifiedSnapshot(slog),
						"SortedMap1Change.putAll同构：modified不得含值未变的键");
				return Procedure.Success;
			}, "T25.MapDelta").call();
			Assertions.assertEquals(Procedure.Success, result, "事务必须成功");
			assertEquals(1, completed.get(), "validated edit notification");
		} finally {
			app.stop();
		}
	}
}
