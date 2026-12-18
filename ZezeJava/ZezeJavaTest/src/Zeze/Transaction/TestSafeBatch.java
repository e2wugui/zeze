package Zeze.Transaction;

import static java.util.Objects.requireNonNull;

import org.jspecify.annotations.NullMarked;

import Zeze.Component.SafeBatch;
import Zeze.Serialize.ByteBuffer;
import Zeze.Transaction.TableX;
import demo.App;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.NavigableMap;
import java.util.concurrent.TimeUnit;

@NullMarked
public class TestSafeBatch {
	@BeforeEach
	public void before() throws Exception {
		App.getInstance().Start();
	}

	@Test
	public void testSafeBatch() throws Exception {
		walkedTableKeys.clear();
		walkedListValues.clear();
		walkedSortedMapKeys.clear();
		var table = requireNonNull(App.getInstance().demo_Module1).getTable5();
		var zeze = App.getInstance().getZeze();
		var batch = zeze.getSafeBatch();
		Assertions.assertEquals(Procedure.Success, zeze.newProcedure(() -> {
			var value1 = table.getOrAdd(1L);
			value1.setS(1);

			value1.getPlist().clear();
			value1.getPlist().add(1);
			value1.getPlist().add(2);
			value1.getPlist().add(3);

			value1.getPsortedmap().clear();
			value1.getPsortedmap().put(1, 1);
			value1.getPsortedmap().put(2, 2);
			value1.getPsortedmap().put(3, 3);

			table.getOrAdd(2L).setS(2);
			table.getOrAdd(3L).setS(3);
			return 0;
		}, "initSafeBatchData").call(), "initSafeBatchData");
		zeze.checkpointRun(); // walk 需要保存数据。

		var jobs = new @Nullable String[3];
		try {
			Assertions.assertEquals(Procedure.Success, zeze.newProcedure(() -> {
				jobs[0] = batch.startWalkTable(table, (safeBatch, key, value) -> {
					walkedTableKeys.add(key);
					return 0;
				}, 1000, 1);
				return 0;
			}, "startWalkTable").call(), "startWalkTable");
			Assertions.assertEquals(Procedure.Success, zeze.newProcedure(() -> {
				jobs[1] = batch.startWalkList(table, 1L, new WalkList(), 1000, 1);
				return 0;
			}, "startWalkList").call(), "startWalkList");
			Assertions.assertEquals(Procedure.Success, zeze.newProcedure(() -> {
				jobs[2] = batch.startWalkSortedMap(table, 1L, new WalkSortedMap(), 1000, 1);
				return 0;
			}, "startWalkSortedMap").call(), "startWalkSortedMap");
			awaitCompletion(jobs, 15);
		} finally {
			stopRemaining(batch, jobs);
		}

		// 原先裸sleep+打印零断言（2026-09-20审核）：三个walk必须真实走完并覆盖全部数据。
		// 2026-09-21修订：SafeBatch是at-least-once——runJob跑在可冲突重试的存储过程内
		// （TableBatchWorker.handle每记录一个过程并在过程中保存lastKey），乐观重试会重放runJob，
		// 非事务副作用计数会重复（30轮压测12/30轮expected:<3> but was:<4>假红）。
		// 故断言覆盖语义：每个key至少访问一次、且不出现未知key（后者守cursor越界）。
		var expectedTableKeys = java.util.Set.of(1L, 2L, 3L);
		var expectedElements = java.util.Set.of(1, 2, 3);
		Assertions.assertEquals(expectedTableKeys, walkedTableKeys, "walkTable");
		Assertions.assertEquals(expectedElements, walkedListValues, "walkList");
		Assertions.assertEquals(expectedElements, walkedSortedMapKeys, "walkSortedMap");
	}

	private static final java.util.Set<Long> walkedTableKeys = java.util.concurrent.ConcurrentHashMap.newKeySet();
	private static final java.util.Set<Integer> walkedListValues = java.util.concurrent.ConcurrentHashMap.newKeySet();
	private static final java.util.Set<Integer> walkedSortedMapKeys = java.util.concurrent.ConcurrentHashMap.newKeySet();

	// FND3-31：get*OutTransaction 返回 null（记录不存在/已删）= 无工作可推进，批处理必须停止并清理
	// （对齐 TableBatchWorker 遍历尽与 checkBatch 表不存在的停批先例）。
	// 修复前：worker 只 break 不 stopBatch，看门狗每 tick 重建 worker 再拿 null 再退出——
	// Timer 与 Timer 表 BBatch 记录永不清理（僵尸批处理），getBatch 恒非空。
	@Test
	public void testRecordMissingStopsBatch() throws Exception {
		var table = requireNonNull(App.getInstance().demo_Module1).getTable5();
		var safeBatch = App.getInstance().getZeze().getSafeBatch();

		var jobs = new @Nullable String[2];
		try {
			Assertions.assertEquals(Procedure.Success, App.getInstance().getZeze().newProcedure(() -> {
				if (table.get(99L) != null)
					return Procedure.LogicError;
				jobs[0] = safeBatch.startWalkList(table, 99L, new WalkList(), 200, 1);
				jobs[1] = safeBatch.startWalkSortedMap(table, 99L, new WalkSortedMap(), 200, 1);
				// 提交后才创建 worker，此处能区分从未注册与注册后清理。
				if (safeBatch.getBatch(requireNonNull(jobs[0])) == null || safeBatch.getBatch(requireNonNull(jobs[1])) == null)
					return Procedure.LogicError;
				return Procedure.Success;
			}, "startMissingRecordBatches").call(), "记录 99 必须缺失且两个批次均已注册");
			awaitCompletion(jobs, 10);
		} finally {
			stopRemaining(safeBatch, jobs);
		}
	}

	private static void awaitCompletion(@Nullable String[] jobs, int seconds) throws InterruptedException {
		var deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(seconds);
		var zeze = App.getInstance().getZeze();
		var active = new boolean[1];
		for (int i = 0; i < jobs.length; i++) {
			var id = requireNonNull(jobs[i]);
			Assertions.assertFalse(id.isBlank());
			do {
				Assertions.assertEquals(Procedure.Success, zeze.newProcedure(() -> {
					active[0] = zeze.getSafeBatch().getBatch(id) != null;
					return Procedure.Success;
				}, "queryBatch_" + id).call(), "queryBatch_" + id);
				if (!active[0])
					break;
				Assertions.assertTrue(System.nanoTime() - deadline < 0, "batch still active: " + id);
				Thread.sleep(50);
			} while (true);
			jobs[i] = null;
		}
	}

	private static void stopRemaining(SafeBatch batch, @Nullable String[] jobs) {
		for (var id : jobs) {
			if (id != null)
				batch.stopBatch(id);
		}
	}

	public static class WalkSortedMap implements SafeBatch.WalkSortedMapJobHandle<Integer, Integer> {
		@Override
		public long runJob(SafeBatch safeBatch, Integer key, Integer value) {
			walkedSortedMapKeys.add(key);
			return 0;
		}

		@Override
		public @Nullable ByteBuffer encodeMapKey(TableX<?, ?> table, ByteBuffer tableKey,
		                                        Integer mapKey) {
			var tt = (demo.Module1.Table5) table;
			var value = tt.selectDirty(tt.decodeKey(tableKey));
			if (null == value)
				return null;
			return value.getPsortedmap().encodeKey(mapKey);
		}

		@Override
		public Integer decodeMapKey(TableX<?, ?> table, ByteBuffer tableKey, ByteBuffer bb) {
			var tt = (demo.Module1.Table5) table;
			var value = tt.selectDirty(tt.decodeKey(tableKey));
			if (null == value)
				throw new RuntimeException("record not found: " + table.getName() + " " + tableKey);
			return value.getPsortedmap().decodeKey(bb);
		}

		@Override
		public @Nullable NavigableMap<Integer, Integer> getSortedMapOutTransaction(
			TableX<?, ?> table, ByteBuffer tableKey) {
			var tt = (demo.Module1.Table5) table;
			var value = tt.selectDirty(tt.decodeKey(tableKey));
			if (null == value) {
				return null;
			}
			return value.getPsortedmap();
		}
	}

	public static class WalkList implements SafeBatch.WalkListJobHandle<Integer> {
		@Override
		public long runJob(SafeBatch safeBatch, int index, Integer value) {
			walkedListValues.add(value);
			return 0;
		}

		@Override
		public java.util.@Nullable List<Integer> getListOutTransaction(TableX<?, ?> table,
		                                                              ByteBuffer tableKey) {
			var tt = (demo.Module1.Table5) table;
			var value = tt.selectDirty(tt.decodeKey(tableKey));
			if (null == value) {
				return null;
			}
			return value.getPlist();
		}
	}
}
