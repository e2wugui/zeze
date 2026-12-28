package Zeze.Raft.RocksRaft;

import static java.util.Objects.requireNonNull;

import Zeze.Raft.RocksRaft.Log1.LogInt;
import Zeze.Raft.RocksRaft.TestSortedMapEquivalentKeysReplay.BValue;
import Zeze.Serialize.ByteBuffer;
import Zeze.Util.OutInt;
import harness.Fast;
import org.junit.jupiter.api.Test;
import org.pcollections.TreePVector;
import rocksdynamic.Fixture.Quantity;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

@Fast
public class TestRocksCollectionLogLifecycle {
	@Test
	public void generatedMapValueExposesOnlyTheBoundKey() throws Exception {
		assertThrows(NoSuchMethodException.class, () -> Bean.class.getMethod("mapKey"));
		assertThrows(NoSuchMethodException.class, () -> Quantity.class.getMethod("mapKey", Object.class));
		assertThrows(NoSuchMethodException.class, () -> Quantity.class.getMethod("bindMapKey", Object.class));
		assertSame(MapValueBean.class, Quantity.class.getMethod("mapKey").getDeclaringClass());

		var source = new CollMap2<Integer, Quantity>(Integer.class, Quantity.class);
		var value = new Quantity(42);
		source.put(7, value);
		assertEquals(7, value.mapKey());
		assertNull(value.copy().mapKey());
		var assigned = new CollMap2<Integer, Quantity>(Integer.class, Quantity.class);
		assigned.assign(source);
		assertEquals(7, requireNonNull(assigned.get(7)).mapKey());
	}

	@Test
	public void attachedMapReplaysEditsAfterTemporaryRekey() {
		var leader = new CollMap2<Integer, BValue>(Integer.class, BValue.class);
		var temporary = new CollMap2<Integer, BValue>(Integer.class, BValue.class);
		var follower = new CollMap2<Integer, BValue>(Integer.class, BValue.class);
		var bean = new BValue(10);
		leader.put(1, bean);
		temporary.put(2, bean);
		temporary.remove(2);
		assertEquals(2, bean.mapKey());
		attachAndReplicate(leader, follower);
		assertEquals(1, bean.mapKey());
		assertEquals(1, requireNonNull(follower.get(1)).mapKey());
		assertEquals(10, requireNonNull(follower.get(1)).value);

		var edit = new LogMap2<Integer, BValue>(Integer.class, BValue.class);
		edit.setValue(leader.map);
		edit.getChanged().add(change(bean, 42));
		var replay = new LogMap2<Integer, BValue>(Integer.class, BValue.class);
		replay.decode(encode(edit));
		bean.leaderApplyNoRecursive(new LogInt(bean, 1, 42));
		follower.followerApply(replay);
		assertEquals(42, requireNonNull(leader.get(1)).value);
		assertEquals(42, requireNonNull(follower.get(1)).value);
	}

	@Test
	public void attachedSortedMapReplaysEditsAfterTemporaryRekey() {
		var leader = new CollSortedMap2<Integer, BValue>(Integer.class, BValue.class);
		var temporary = new CollSortedMap2<Integer, BValue>(Integer.class, BValue.class);
		var follower = new CollSortedMap2<Integer, BValue>(Integer.class, BValue.class);
		var bean = new BValue(10);
		leader.put(1, bean);
		temporary.put(2, bean);
		temporary.remove(2);
		assertEquals(2, bean.mapKey());
		attachAndReplicate(leader, follower);
		assertEquals(1, bean.mapKey());
		assertEquals(1, requireNonNull(follower.get(1)).mapKey());
		assertEquals(10, requireNonNull(follower.get(1)).value);

		var edit = new LogSortedMap2<Integer, BValue>(Integer.class, BValue.class);
		edit.setValue(leader.map);
		edit.getChanged().add(change(bean, 42));
		var replay = new LogSortedMap2<Integer, BValue>(Integer.class, BValue.class);
		replay.decode(encode(edit));
		bean.leaderApplyNoRecursive(new LogInt(bean, 1, 42));
		follower.followerApply(replay);
		assertEquals(42, requireNonNull(leader.get(1)).value);
		assertEquals(42, requireNonNull(follower.get(1)).value);
	}

	private static void attachAndReplicate(Bean leader, Bean follower) {
		Log.register(LogInt::new);
		leader.initRootInfo(new Record.RootInfo(null, new TableKey("Attach", 1)), new BValue());
		var full = ByteBuffer.Allocate();
		leader.encode(full);
		follower.decode(full);
	}

	@Test
	public void beanCollectionCopiesFollowCurrentSavepointStructure() {
		var map = new CollMap2<Integer, BValue>(1, Integer.class, BValue.class);
		var list = new CollList2<BValue>(2, BValue.class);
		var parent = new BValue();
		var root = new Record.RootInfo(null, new TableKey("CopyViews", 1));
		map.initRootInfo(root, parent);
		list.initRootInfo(root, parent);
		var transaction = Transaction.create();
		transaction.begin();
		try {
			var mapValue = new BValue(10);
			var listValue = new BValue(20);
			map.put(1, mapValue);
			list.add(listValue);
			assertEquals(1, map.copy().size());
			assertSame(mapValue, map.copy().get(1), "复制保留已有Bean浅共享契约");
			assertEquals(1, list.copy().size());
			assertSame(listValue, list.copy().get(0));
			transaction.begin();
			map.remove(1);
			map.put(2, new BValue(30));
			list.clear();
			list.add(new BValue(40));
			assertEquals(30, requireNonNull(map.copy().get(2)).value);
			assertEquals(40, list.copy().get(0).value);
			transaction.rollback();
			assertEquals(1, map.copy().size());
			assertSame(mapValue, map.copy().get(1));
			assertEquals(1, list.copy().size());
			assertSame(listValue, list.copy().get(0));
		} finally {
			Transaction.destroy();
		}
	}

	@Test
	public void listDecodeIntoLiveObjectRetainsWireIndexOnReencode() {
		Log.register(LogInt::new);
		var first = new BValue(10);
		var second = new BValue(20);
		var source = new LogList2<BValue>(BValue.class);
		source.setValue(TreePVector.<BValue>empty().plus(first).plus(second));
		source.getChanged().put(change(second, 42), new OutInt());
		var reused = new LogList2<BValue>(BValue.class);
		reused.setValue(TreePVector.<BValue>empty());
		reused.add(new BValue(99)); // 留有source value及addSet，decode须隔离这些旧状态。
		reused.decode(encode(source));
		var replay = new LogList2<BValue>(BValue.class);
		replay.decode(encode(reused));
		assertEquals(1, replay.getChanged().size());
		assertEquals(1, replay.getChanged().values().iterator().next().value);
		var follower = new CollList2<BValue>(BValue.class);
		follower.add(new BValue(10));
		follower.add(new BValue(20));
		follower.followerApply(replay);
		assertEquals(10, follower.get(0).value);
		assertEquals(42, requireNonNull(follower.get(1)).value);
	}

	@Test
	public void mapDecodeIntoLiveObjectRetainsWireChangedOnReencode() {
		Log.register(LogInt::new);
		var leader = new CollMap2<Integer, BValue>(Integer.class, BValue.class);
		var bean = new BValue(10);
		leader.put(1, bean);
		var source = new LogMap2<Integer, BValue>(Integer.class, BValue.class);
		source.setValue(leader.map);
		source.getChanged().add(change(bean, 42));
		var reused = new LogMap2<Integer, BValue>(Integer.class, BValue.class);
		reused.setValue(leader.map);
		reused.getChanged().add(change(bean, 99));
		reused.decode(encode(source));
		var replay = new LogMap2<Integer, BValue>(Integer.class, BValue.class);
		replay.decode(encode(reused));
		assertEquals(1, replay.getChangedWithKey().size());
		var follower = new CollMap2<Integer, BValue>(Integer.class, BValue.class);
		follower.put(1, new BValue(10));
		follower.followerApply(replay);
		assertEquals(42, requireNonNull(follower.get(1)).value, "wire中的42不能被旧source中的99替换");
	}

	@Test
	public void sortedMapDecodeIntoLiveObjectRetainsWireChangedOnReencode() {
		Log.register(LogInt::new);
		var leader = new CollSortedMap2<Integer, BValue>(Integer.class, BValue.class);
		var bean = new BValue(10);
		leader.put(1, bean);
		var source = new LogSortedMap2<Integer, BValue>(Integer.class, BValue.class);
		source.setValue(leader.map);
		source.getChanged().add(change(bean, 42));
		var reused = new LogSortedMap2<Integer, BValue>(Integer.class, BValue.class);
		reused.setValue(leader.map);
		reused.getChanged().add(change(bean, 99));
		reused.decode(encode(source));
		var replay = new LogSortedMap2<Integer, BValue>(Integer.class, BValue.class);
		replay.decode(encode(reused));
		assertEquals(1, replay.getChangedWithKey().size());
		var follower = new CollSortedMap2<Integer, BValue>(Integer.class, BValue.class);
		follower.put(1, new BValue(10));
		follower.followerApply(replay);
		assertEquals(42, requireNonNull(follower.get(1)).value);
	}

	private static LogBean change(BValue bean, int value) {
		var log = new LogBean();
		log.setThis(bean);
		log.getVariablesOrNew().put(1, new LogInt(bean, 1, value));
		return log;
	}

	private static ByteBuffer encode(Log log) {
		var buffer = ByteBuffer.Allocate();
		log.encode(buffer);
		return ByteBuffer.Wrap(buffer.Copy());
	}
}
