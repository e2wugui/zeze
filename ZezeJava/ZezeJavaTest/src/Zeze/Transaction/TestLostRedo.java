package Zeze.Transaction;

import static java.util.Objects.requireNonNull;

import org.jspecify.annotations.NullMarked;

import java.util.ArrayList;
import java.util.concurrent.ConcurrentHashMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.Future;
import Zeze.Util.FuncLong;
import Zeze.Util.TaskSpec;
import demo.App;
import demo.Module1.BValue;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

@NullMarked
public class TestLostRedo {
	@BeforeEach
	public void before() throws Exception {
		App.Instance.Start();
	}

	private final java.util.Set<Long> committed = ConcurrentHashMap.newKeySet();

	private void runBatch(int count, FuncLong action) throws Exception {
		var done = new CountDownLatch(count);
		var app = requireNonNull(App.Instance.Zeze);
		var futures = new ArrayList<Future<Long>>();
		for (int base = 0; base < count; base += 200) {
			try {
				for (int i = base; i < Math.min(base + 200, count); i++) {
					futures.add(TaskSpec.ofProcedure(app.newProcedure(() -> {
						long id = action.call();
						Transaction.whileCommit(() -> {
							committed.add(id);
							done.countDown();
						});
						return Procedure.Success;
					}, "lostRedo.write")).submitNow());
				}
				long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60);
				for (var future : futures)
					Assertions.assertEquals(Procedure.Success,
							future.get(deadline - System.nanoTime(), TimeUnit.NANOSECONDS).longValue());
			} finally {
				for (var future : futures)
					future.cancel(true);
				futures.clear();
			}
		}
		// 网络后端的 2PC 提交回调可能晚于过程返回。
		Assertions.assertTrue(done.await(30, TimeUnit.SECONDS), () -> "missing commits: " + done.getCount());
		Assertions.assertEquals(count, committed.size(), "duplicate auto keys");
	}

	private static long bucket(long id) {
		return -9_100_000L - id % 1000;
	}

	@Test
	public void test() throws Exception {
		var app = requireNonNull(App.Instance.Zeze);
		var module = requireNonNull(App.Instance.demo_Module1);
		var table = module.getTable1();
		var rows = module.getTable3();
		Assertions.assertEquals(Procedure.Success, app.newProcedure(() -> {
			for (int i = 0; i < 1000; i++)
				table.remove(bucket(i));
			return Procedure.Success;
		}, "lostRedo.clearBuckets").call());
		runBatch(10_000, () -> {
			long id = app.getAutoKey("lostredo.autokey").nextId();
			table.getOrAdd(bucket(id)).getLongList().add(-id);
			rows.insert(-id, new BValue());
			return id;
		});
		var expected = new HashMap<Long, HashSet<Long>>();
		for (long id : committed)
			expected.computeIfAbsent(bucket(id), ignored -> new HashSet<>()).add(-id);
		for (var entry : expected.entrySet()) {
			Assertions.assertEquals(Procedure.Success, app.newProcedure(() -> {
				var links = requireNonNull(table.get(entry.getKey())).getLongList();
				Assertions.assertEquals(entry.getValue().size(), links.size());
				Assertions.assertEquals(entry.getValue(), new HashSet<>(links));
				for (long key : links) {
					Assertions.assertNotNull(rows.get(key), "missing row " + key);
					rows.remove(key);
				}
				table.remove(entry.getKey());
				return Procedure.Success;
			}, "lostRedo.verify." + entry.getKey()).call());
		}
	}

	@Test
	public void testAutoKeyConflict() throws Exception {
		var app = requireNonNull(App.Instance.Zeze);
		runBatch(10_000, () -> app.getAutoKey("conflict.autokey").nextId());
	}

	@Test
	public void teatAutoKeyWithInsert() throws Exception {
		var app = requireNonNull(App.Instance.Zeze);
		var table = requireNonNull(App.Instance.demo_Module1).getTable1();
		runBatch(1000, () -> {
			long id = app.getAutoKey("insert.autokey").nextId();
			var row = new BValue();
			row.setLong2(id);
			table.insert(Long.MIN_VALUE + id, row);
			return id;
		});
		for (long id : committed) {
			Assertions.assertEquals(Procedure.Success, app.newProcedure(() -> {
				long key = Long.MIN_VALUE + id;
				Assertions.assertEquals(id, requireNonNull(table.get(key)).getLong2());
				table.remove(key);
				return Procedure.Success;
			}, "lostRedo.checkInsert." + id).call());
		}
	}
}
