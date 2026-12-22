package Zeze.Transaction;

import Zeze.Transaction.Collections.ChangeFixture;

import static java.util.Objects.requireNonNull;

import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import Zeze.Transaction.Collections.Map2Change;
import Zeze.Transaction.Collections.SortedMap2Change;
import demo.Module1.BSimple;
import demo.Module1.tflush;
import harness.Fast;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

/**
 * 2系Map（值为可变Bean）的put/putAll按身份记账：同一事务先原位修改值bean
 * （changed按身份关联当前值），再putAll一个与修改后内容equals相等的
 * 新实例——继承自1系的值等过滤会跳过replaced记账，changed又因旧bean
 * 已非当前值被身份过滤丢弃，该键增量整体丢失，follower/History回放停在
 * 旧值（leader内存值正确，分歧只在复制侧）。单项put的等值新实例也必须保留。
 * 1系（不可变值）equals过滤语义不变，由TestSetMapPartialChangePhantomDelta覆盖。
 */
@Fast
public class TestPMap2PutAllAfterInPlaceModify {

	private static BSimple bean(int int1) {
		var bs = new BSimple();
		bs.setInt_1(int1);
		return bs;
	}

	@Test
	public void inPlaceModifyThenEqualInstanceWritesKeepDelta() throws Exception {
		var app = Map2TestSupport.newApp("TestPMap2PutAllInPlace");
		try {
			var table = (tflush)requireNonNull(app.getTable("demo_Module1_tflush"));
			var completed = new AtomicInteger();
			table.getChangeListenerMap().addListener((key, record) -> {
				if (record.getState() != Changes.Record.Edit)
					return;
				var follower = new demo.Module1.BValue();
				follower.getMap41().put(1L, bean(5));
				follower.getSortedmap2().put(1, bean(5));
				Map2TestSupport.apply(follower.getMap41(), requireNonNull(record.getVariableChange(tflush.VAR_map41)));
				Map2TestSupport.apply(follower.getSortedmap2(), requireNonNull(record.getVariableChange(tflush.VAR_sortedmap2)));
				Assertions.assertEquals(42, requireNonNull(follower.getMap41().get(1L)).getInt_1());
				Assertions.assertEquals(42, requireNonNull(follower.getSortedmap2().get(1)).getInt_1());
				completed.incrementAndGet();
			});
			for (boolean bulk : new boolean[]{true, false}) {
				long id = bulk ? 1L : 2L;
				Assertions.assertEquals(Procedure.Success, app.newProcedure(() -> {
					table.getOrAdd(id).getMap41().put(1L, bean(5));
					table.getOrAdd(id).getSortedmap2().put(1, bean(5));
					return Procedure.Success;
				}, "seed").call());

				Assertions.assertEquals(Procedure.Success, app.newProcedure(() -> {
					// PMap2路径
					var map = table.getOrAdd(id).getMap41();
					var logKey = requireNonNull(map.parent()).objectId() + map.variableId();
					Assertions.assertNull(requireNonNull(Transaction.getCurrent()).getLog(logKey), "操作前不得有日志");
					requireNonNull(map.get(1L)).setInt_1(42); // 原位修改：changed按身份关联当前值
					var fresh = bean(42);      // 与修改后内容equals相等的新实例
					if (bulk)
						map.putAll(Map.of(1L, fresh));
					else
						map.put(1L, fresh);

					var log = (Map2Change<Long, BSimple>)map.createChange(Transaction.getCurrent().getLog(logKey));
					Assertions.assertTrue(ChangeFixture.modifiedSnapshot(requireNonNull(log)).containsKey(1L),
							"PMap2：原位修改后put/putAll等值新实例，该键必须记入modified"
									+ "（值等过滤与changed身份过滤叠加会整体丢增量）");
					Assertions.assertSame(fresh, ChangeFixture.modifiedSnapshot(log).get(1L), "记账携带新实例完整值");

					// PSortedMap2同构路径
					var smap = table.getOrAdd(id).getSortedmap2();
					var sLogKey = requireNonNull(smap.parent()).objectId() + smap.variableId();
					Assertions.assertNull(Transaction.getCurrent().getLog(sLogKey), "操作前不得有日志");
					requireNonNull(smap.get(1)).setInt_1(42);
					var sFresh = bean(42);
					if (bulk)
						smap.putAll(Map.of(1, sFresh));
					else
						smap.put(1, sFresh);

					var sLog = (SortedMap2Change<Integer, BSimple>)smap.createChange(Transaction.getCurrent().getLog(sLogKey));
					Assertions.assertTrue(ChangeFixture.modifiedSnapshot(requireNonNull(sLog)).containsKey(1),
							"PSortedMap2：原位修改后put/putAll等值新实例，该键必须记入modified");
					Assertions.assertSame(sFresh, ChangeFixture.modifiedSnapshot(sLog).get(1));
					return Procedure.Success;
				}, "delta").call());

				Assertions.assertEquals(Procedure.Success, app.newProcedure(() -> {
					Assertions.assertEquals(42, requireNonNull(table.getOrAdd(id).getMap41().get(1L)).getInt_1());
					Assertions.assertEquals(42, requireNonNull(table.getOrAdd(id).getSortedmap2().get(1)).getInt_1());
					return Procedure.Success;
				}, "verify").call());
				Assertions.assertEquals((int)id, completed.get(), "follower replay, bulk=" + bulk);
			}
		} finally {
			app.stop();
		}
	}
}
