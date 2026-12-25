package Zeze.Raft.RocksRaft;

import static java.util.Objects.requireNonNull;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.Arrays;
import Zeze.Config;
import Zeze.Raft.RaftConfig;
import Zeze.Raft.RocksRaft.Log1.LogInt;
import Zeze.Raft.RocksRaft.TestSortedMapEquivalentKeysReplay.BValue;
import Zeze.Serialize.ByteBuffer;
import Zeze.Util.OutInt;
import Zeze.Util.Task;
import harness.Fast;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.pcollections.Empty;
import org.pcollections.TreePVector;

/**
 * 验证 RocksRaft 集合日志重构后的继承解耦、默认空值与 liveValue 边界以及 Procedure 构造收紧契约。
 */
@Fast
public class TestRocksCollectionLogDecoupleAndZeroValue {
	@TempDir
	Path dbHome;

	@Test
	public void log2ClassesExtendBaseDirectlyAndDropCodecField() {
		assertSame(LogList.class, LogList2.class.getSuperclass());
		assertSame(LogMap.class, LogMap2.class.getSuperclass());
		assertSame(LogSortedMap.class, LogSortedMap2.class.getSuperclass());
		assertSame(LogList.class, LogList1.class.getSuperclass());
		assertSame(LogMap.class, LogMap1.class.getSuperclass());
		assertSame(LogSortedMap.class, LogSortedMap1.class.getSuperclass());
	}

	@Test
	public void logValuesDefaultToEmptyCollectionsAndSupportDirectMutation() {
		var list1 = new LogList1<Integer>(Integer.class);
		assertTrue(list1.getValue().isEmpty());
		list1.add(10);
		list1.add(0, 5);
		assertEquals(5, list1.set(0, 7));
		assertEquals(10, list1.remove(1));
		list1.clear();
		assertTrue(list1.getValue().isEmpty());

		var list2 = new LogList2<BValue>(BValue.class);
		assertTrue(list2.getValue().isEmpty());
		assertFalse(list2.hasLiveValue());
		var bean = new BValue(1);
		list2.add(bean);
		assertTrue(list2.hasLiveValue());
		assertEquals(1, list2.getValue().size());

		var map1 = new LogMap1<Integer, String>(Integer.class, String.class);
		assertTrue(map1.getValue().isEmpty());
		map1.put(1, "a");
		assertEquals("a", map1.get(1));
		map1.remove(1);
		assertTrue(map1.getValue().isEmpty());

		var map2 = new LogMap2<Integer, BValue>(Integer.class, BValue.class);
		assertTrue(map2.getValue().isEmpty());
		assertFalse(map2.hasLiveValue());
		map2.put(1, new BValue(2));
		assertTrue(map2.hasLiveValue());

		var sorted1 = new LogSortedMap1<Integer, String>(Integer.class, String.class);
		assertTrue(sorted1.getValue().isEmpty());
		sorted1.put(2, "b");
		sorted1.put(1, "a");
		assertEquals("a", sorted1.get(1));
		sorted1.clear();
		assertTrue(sorted1.getValue().isEmpty());

		var sorted2 = new LogSortedMap2<Integer, BValue>(Integer.class, BValue.class);
		assertTrue(sorted2.getValue().isEmpty());
		assertFalse(sorted2.hasLiveValue());
		sorted2.put(1, new BValue(3));
		assertTrue(sorted2.hasLiveValue());

		var set1 = new LogSet1<Integer>(Integer.class);
		assertTrue(set1.getValue().isEmpty());
		assertTrue(set1.add(42));
		assertTrue(set1.remove(42));
		assertTrue(set1.getValue().isEmpty());
	}

	@Test
	public void log1RoundTripEncodesAndDecodesWithNonNullCodec() {
		var list1 = new LogList1<Integer>(Integer.class);
		list1.add(11);
		list1.add(22);
		var listDecoded = new LogList1<Integer>(Integer.class);
		listDecoded.decode(encode(list1));
		assertEquals(2, listDecoded.getOpLogs().size());
		assertFalse(listDecoded.hasLiveValue());

		var map1 = new LogMap1<Integer, String>(Integer.class, String.class);
		map1.put(1, "v1");
		map1.remove(2);
		var mapDecoded = new LogMap1<Integer, String>(Integer.class, String.class);
		mapDecoded.decode(encode(map1));
		assertEquals("v1", mapDecoded.getModified().get(1));
		assertTrue(mapDecoded.getModified().containsKey(2));
		assertFalse(mapDecoded.hasLiveValue());

		var sorted1 = new LogSortedMap1<Integer, String>(Integer.class, String.class);
		sorted1.put(3, "c");
		sorted1.remove(1);
		var sortedDecoded = new LogSortedMap1<Integer, String>(Integer.class, String.class);
		sortedDecoded.decode(encode(sorted1));
		assertEquals("c", sortedDecoded.getModified().get(3));
		assertTrue(sortedDecoded.getModified().containsKey(1));
		assertFalse(sortedDecoded.hasLiveValue());
	}

	@Test
	public void unsetLiveValuePreservesChangedEntriesDuringEncode() {
		Log.register(LogInt::new);

		// LogList2：未 setValue 但 changed 非空，encode 不得按默认空集合剔除条目。
		var listLog = new LogList2<BValue>(BValue.class);
		var listChange = change(new BValue(10), 77);
		listLog.getChanged().put(listChange, new OutInt(2));
		var listReplay = new LogList2<BValue>(BValue.class);
		listReplay.decode(encode(listLog));
		assertEquals(1, listReplay.getChanged().size());
		assertEquals(2, listReplay.getChanged().values().iterator().next().value);

		// LogList2：一旦 setValue 绑定活值，encode 正常按最终列表过滤陈旧条目。
		listLog.setValue(TreePVector.empty());
		var listFiltered = new LogList2<BValue>(BValue.class);
		listFiltered.decode(encode(listLog));
		assertTrue(listFiltered.getChanged().isEmpty());

		// LogMap2：未 setValue 但 changedWithKey 非空，encode 原样保留；仅填 changed 也不抛异常。
		var mapLog = new LogMap2<Integer, BValue>(Integer.class, BValue.class);
		mapLog.getChangedWithKey().put(5, change(new BValue(1), 88));
		mapLog.getChanged().add(change(new BValue(2), 99));
		var mapReplay = new LogMap2<Integer, BValue>(Integer.class, BValue.class);
		mapReplay.decode(encode(mapLog));
		assertEquals(1, mapReplay.getChangedWithKey().size());
		assertTrue(mapReplay.getChangedWithKey().containsKey(5));

		// 绑定活空 map 后再 encode，按最终 map 过滤。
		mapLog.setValue(Zeze.Collections.Persistents.map());
		var mapFiltered = new LogMap2<Integer, BValue>(Integer.class, BValue.class);
		mapFiltered.decode(encode(mapLog));
		assertTrue(mapFiltered.getChangedWithKey().isEmpty());

		// LogSortedMap2：未 setValue 但 changedWithKey 非空，encode 原样保留；仅填 changed 也不抛异常。
		var sortedLog = new LogSortedMap2<Integer, BValue>(Integer.class, BValue.class);
		sortedLog.getChangedWithKey().put(9, change(new BValue(1), 66));
		sortedLog.getChanged().add(change(new BValue(2), 55));
		var sortedReplay = new LogSortedMap2<Integer, BValue>(Integer.class, BValue.class);
		sortedReplay.decode(encode(sortedLog));
		assertEquals(1, sortedReplay.getChangedWithKey().size());
		assertTrue(sortedReplay.getChangedWithKey().containsKey(9));

		// 绑定活空 sortedMap 后再 encode，按最终 sortedMap 过滤。
		sortedLog.setValue(Empty.sortedMap());
		var sortedFiltered = new LogSortedMap2<Integer, BValue>(Integer.class, BValue.class);
		sortedFiltered.decode(encode(sortedLog));
		assertTrue(sortedFiltered.getChangedWithKey().isEmpty());
	}

	@Test
	public void collectionGetViewsWorkAcrossSavepointsForLog2AndSet1() {
		var map = new CollMap2<Integer, BValue>(Integer.class, BValue.class);
		var sortedMap = new CollSortedMap2<Integer, BValue>(Integer.class, BValue.class);
		var set = new CollSet1<Integer>(Integer.class);
		var parent = new BValue();
		var root = new Record.RootInfo(null, new TableKey("Views", 1));
		map.variableId(1);
		sortedMap.variableId(2);
		set.variableId(3);
		map.initRootInfo(root, parent);
		sortedMap.initRootInfo(root, parent);
		set.initRootInfo(root, parent);

		var tx = Transaction.create();
		tx.begin();
		try {
			map.put(1, new BValue(10));
			sortedMap.put(2, new BValue(20));
			set.add(30);
			assertEquals(10, requireNonNull(map.get(1)).value);
			assertEquals(20, requireNonNull(sortedMap.get(2)).value);
			assertTrue(set.Contains(30));

			tx.begin();
			map.remove(1);
			sortedMap.clear();
			set.remove(30);
			assertEquals(0, map.size());
			assertEquals(0, sortedMap.size());
			assertEquals(0, set.size());
			tx.rollback();

			assertEquals(10, requireNonNull(map.get(1)).value);
			assertEquals(20, requireNonNull(sortedMap.get(2)).value);
			assertTrue(set.Contains(30));
		} finally {
			Transaction.destroy();
		}
	}

	@Test
	public void procedureRequiresRocksAndSupportsSubclassConstructor() throws Exception {
		assertThrows(NoSuchMethodException.class, Procedure.class::getConstructor);
		assertTrue(Arrays.stream(Procedure.class.getMethods()).noneMatch(m -> m.getName().equals("setRocks")));
		assertNotNull(Procedure.class.getConstructor(Rocks.class));

		Task.tryInitThreadPool();
		var config = RaftConfig.loadFromString("""
				<raft Name="127.0.0.1:17809">
				    <node Host="127.0.0.1" Port="17809"/>
				    <node Host="127.0.0.1" Port="17810"/>
				    <node Host="127.0.0.1" Port="17811"/>
				</raft>
				""");
		config.setDbHome(dbHome.resolve("proc").toString());
		try (var rocks = new Rocks(null, RocksMode.Pessimism, config, new Config())) {
			var proc = new Procedure(rocks) {
				@Override
				protected long process() {
					return 23L;
				}
			};
			assertSame(rocks, proc.getRocks());
			assertEquals(23L, proc.call());
		}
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
