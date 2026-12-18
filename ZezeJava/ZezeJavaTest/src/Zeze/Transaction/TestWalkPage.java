package Zeze.Transaction;

import static java.util.Objects.requireNonNull;

import org.jspecify.annotations.NullMarked;

import java.util.ArrayList;
import java.util.List;
import Zeze.Transaction.DatabaseRedis;
import Zeze.Serialize.ByteBuffer;
import org.junit.jupiter.api.Assumptions;
import demo.App;
import demo.Bean1;
import demo.Module1.tWalkPage;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

@NullMarked
public class TestWalkPage {
	@BeforeEach
	public final void testInit() throws Exception {
		demo.App.getInstance().Start();
	}

	@Test
	public void testFind() {
		var t = requireNonNull(App.Instance.demo_Module1).getTable1();
		// 原先写入后零校验、rc忽略（2026-09-20审核）：写入必须生效且事务成功
		var rc = requireNonNull(App.Instance.Zeze).newProcedure(() -> {
			t.remove(-731180L);
			t.getOrAdd(-731180L).setInt_1(1);
			return 0;
		}, "find").call();
		Assertions.assertEquals(0L, rc, "写入事务必须成功");
		// TableX.get断言必须在事务内调用（TableX.java:678 assert currentT!=null，30轮压测
		// 30/30确定性假红）：读回须在过程内取值、过程外断言（对齐TestSafeBatch.queryBatch的out模式）。
		var int1 = new int[1];
		var rcVerify = App.Instance.Zeze.newProcedure(() -> {
			int1[0] = requireNonNull(t.get(-731180L)).getInt_1();
			t.remove(-731180L);
			return 0;
		}, "findVerify").call();
		Assertions.assertEquals(0L, rcVerify, "读回事务必须成功");
		Assertions.assertEquals(1, int1[0], "写入必须可读回");
	}

	@Test
	public void testWalkPage_1() throws Exception {
		var t = prepareTable(5, 3, 1, 2, 4);
		var walked = new ArrayList<Integer>();
		long count = t.walk((key, value) -> {
			Assertions.assertEquals(key * 10, value.getV1());
			return walked.add(key);
		});
		Assertions.assertEquals(5, count);
		if (t.getDatabase() instanceof DatabaseRedis)
			walked.sort(null);
		Assertions.assertEquals(List.of(1, 2, 3, 4, 5), walked);
	}

	@Test
	public void testWalkPage_2() throws Exception {
		var t = prepareTable(5, 3, 1, 2, 4);
		Assumptions.assumeFalse(t.getDatabase() instanceof DatabaseRedis, "Redis 不支持分页或逆序");
		var walked = new ArrayList<Integer>();
		Integer cursor = null;
		do {
			int before = walked.size();
			Integer previous = cursor;
			cursor = t.walk(cursor, 1, (key, value) -> {
				Assertions.assertEquals(key * 10, value.getV1());
				return walked.add(key);
			});
			Assertions.assertTrue(walked.size() <= before + 1 && walked.size() <= 5);
			if (cursor != null) {
				Assertions.assertEquals(before + 1, walked.size());
				Assertions.assertEquals(walked.get(before), cursor);
				Assertions.assertTrue(previous == null || cursor > previous);
			}
		} while (cursor != null);
		Assertions.assertEquals(List.of(1, 2, 3, 4, 5), walked);
	}

	@Test
	public void testWalkPageDesc_1() throws Exception {
		var t = prepareTable(3, 2, 1, 5, 4);
		Assumptions.assumeFalse(t.getDatabase() instanceof DatabaseRedis, "Redis 不支持分页或逆序");
		var walked = new ArrayList<Integer>();
		long count = t.walkDesc((key, value) -> {
			Assertions.assertEquals(key * 10, value.getV1());
			return walked.add(key);
		});
		Assertions.assertEquals(5, count);
		Assertions.assertEquals(List.of(5, 4, 3, 2, 1), walked);
	}

	@Test
	public void testWalkPageDesc_2() throws Exception {
		var t = prepareTable(3, 2, 1, 5, 4);
		Assumptions.assumeFalse(t.getDatabase() instanceof DatabaseRedis, "Redis 不支持分页或逆序");
		var walked = new ArrayList<Integer>();
		Integer cursor = null;
		do {
			int before = walked.size();
			Integer previous = cursor;
			cursor = t.walkDesc(cursor, 1, (key, value) -> {
				Assertions.assertEquals(key * 10, value.getV1());
				return walked.add(key);
			});
			Assertions.assertTrue(walked.size() <= before + 1 && walked.size() <= 5);
			if (cursor != null) {
				Assertions.assertEquals(before + 1, walked.size());
				Assertions.assertEquals(walked.get(before), cursor);
				Assertions.assertTrue(previous == null || cursor < previous);
			}
		} while (cursor != null);
		Assertions.assertEquals(List.of(5, 4, 3, 2, 1), walked);
	}

	@Test
	public void testWalkKey() throws Exception {
		var t = prepareTable(5, 3, 1, 2, 4);
		Assumptions.assumeFalse(t.getDatabase() instanceof DatabaseRedis, "Redis 不支持分页或逆序");
		var walked = new ArrayList<Integer>();
		Integer cursor = null;
		do {
			int before = walked.size();
			Integer previous = cursor;
			cursor = t.walkKey(cursor, 1, walked::add);
			Assertions.assertTrue(walked.size() <= before + 1 && walked.size() <= 5);
			if (cursor != null) {
				Assertions.assertEquals(before + 1, walked.size());
				Assertions.assertEquals(walked.get(before), cursor);
				Assertions.assertTrue(previous == null || cursor > previous);
			}
		} while (cursor != null);
		Assertions.assertEquals(List.of(1, 2, 3, 4, 5), walked);
	}

	@Test
	public void testWalkKeyDesc() throws Exception {
		var t = prepareTable(3, 2, 1, 5, 4);
		Assumptions.assumeFalse(t.getDatabase() instanceof DatabaseRedis, "Redis 不支持分页或逆序");
		var walked = new ArrayList<Integer>();
		Integer cursor = null;
		do {
			int before = walked.size();
			Integer previous = cursor;
			cursor = t.walkKeyDesc(cursor, 1, walked::add);
			Assertions.assertTrue(walked.size() <= before + 1 && walked.size() <= 5);
			if (cursor != null) {
				Assertions.assertEquals(before + 1, walked.size());
				Assertions.assertEquals(walked.get(before), cursor);
				Assertions.assertTrue(previous == null || cursor < previous);
			}
		} while (cursor != null);
		Assertions.assertEquals(List.of(5, 4, 3, 2, 1), walked);
	}

	@Test
	public void testWalkCacheKey() throws Exception {
		var t = prepareTable(5, 3, 1, 2, 4);
		var walked = new ArrayList<Integer>();
		long count = t.walkCacheKey(walked::add);
		Assertions.assertEquals(5, count);
		walked.sort(null);
		Assertions.assertEquals(List.of(1, 2, 3, 4, 5), walked);
	}

	@Test
	public void testWalkDatabaseKey() throws Exception {
		var t = prepareTable(5, 3, 1, 2, 4);
		var walked = new ArrayList<Integer>();
		long count = t.walkDatabaseKey(walked::add);
		Assertions.assertEquals(5, count);
		if (t.getDatabase() instanceof DatabaseRedis)
			walked.sort(null);
		Assertions.assertEquals(List.of(1, 2, 3, 4, 5), walked);
	}

	@Test
	public void testWalkDatabaseRaw() throws Exception {
		var t = prepareTable(5, 3, 1, 2, 4);
		Assumptions.assumeFalse(t.isRelationalMapping(), "关系映射不提供 raw 遍历");
		var walked = new ArrayList<Integer>();
		long count = t.walkDatabaseRaw((key, value) -> {
			int id = t.decodeKey(key);
			var row = new Bean1();
			row.decode(ByteBuffer.Wrap(value));
			Assertions.assertEquals(id * 10, row.getV1());
			return walked.add(id);
		});
		Assertions.assertEquals(5, count);
		if (t.getDatabase() instanceof DatabaseRedis)
			walked.sort(null);
		Assertions.assertEquals(List.of(1, 2, 3, 4, 5), walked);
	}

	@Test
	public void testWalkDatabaseDescRaw() throws Exception {
		var t = prepareTable(3, 2, 1, 5, 4);
		Assumptions.assumeFalse(t.getDatabase() instanceof DatabaseRedis, "Redis 不支持分页或逆序");
		Assumptions.assumeFalse(t.isRelationalMapping(), "关系映射不提供 raw 遍历");
		var walked = new ArrayList<Integer>();
		long count = t.walkDatabaseRawDesc((key, value) -> {
			int id = t.decodeKey(key);
			var row = new Bean1();
			row.decode(ByteBuffer.Wrap(value));
			Assertions.assertEquals(id * 10, row.getV1());
			return walked.add(id);
		});
		Assertions.assertEquals(5, count);
		Assertions.assertEquals(List.of(5, 4, 3, 2, 1), walked);
	}

	@Test
	public void testWalkDatabase() throws Exception {
		var t = prepareTable(5, 3, 1, 2, 4);
		var walked = new ArrayList<Integer>();
		long count = t.walkDatabase((key, value) -> {
			Assertions.assertEquals(key * 10, value.getV1());
			return walked.add(key);
		});
		Assertions.assertEquals(5, count);
		if (t.getDatabase() instanceof DatabaseRedis)
			walked.sort(null);
		Assertions.assertEquals(List.of(1, 2, 3, 4, 5), walked);
	}

	@Test
	public void testWalkDatabaseDesc() throws Exception {
		var t = prepareTable(3, 2, 1, 5, 4);
		Assumptions.assumeFalse(t.getDatabase() instanceof DatabaseRedis, "Redis 不支持分页或逆序");
		var walked = new ArrayList<Integer>();
		long count = t.walkDatabaseDesc((key, value) -> {
			Assertions.assertEquals(key * 10, value.getV1());
			return walked.add(key);
		});
		Assertions.assertEquals(5, count);
		Assertions.assertEquals(List.of(5, 4, 3, 2, 1), walked);
	}

	@Test
	public void testWalkCache() throws Exception {
		var t = prepareTable(5, 3, 1, 2, 4);
		var walked = new ArrayList<Integer>();
		long count = t.walkMemory((key, value) -> {
			Assertions.assertEquals(key * 10, value.getV1());
			return walked.add(key);
		});
		Assertions.assertEquals(5, count);
		walked.sort(null);
		Assertions.assertEquals(List.of(1, 2, 3, 4, 5), walked);
	}

	private static tWalkPage prepareTable(int... keys) {
		var t = requireNonNull(App.getInstance().demo_Module1).tWalkPage();
		var app = requireNonNull(App.getInstance().Zeze);
		Assertions.assertEquals(Procedure.Success, app.newProcedure(() -> {
			for (int key : keys) {
				var value = new Bean1();
				value.setV1(key * 10);
				t.put(key, value);
			}
			return Procedure.Success;
		}, "prepare walk data").call());
		app.checkpointRun();
		return t;
	}
}
