package Zeze.Transaction;

import static java.util.Objects.requireNonNull;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import Zeze.Application;
import Zeze.Config;
import Zeze.Transaction.Collections.ChangeFixture;
import Zeze.Transaction.Collections.List2Change;
import Zeze.Transaction.Collections.Map2Change;
import Zeze.Transaction.Collections.PList1;
import Zeze.Transaction.Collections.PList2;
import Zeze.Transaction.Collections.PMap1;
import Zeze.Transaction.Collections.PMap2;
import Zeze.Transaction.Collections.PSet1;
import Zeze.Transaction.Collections.PSortedMap1;
import Zeze.Transaction.Collections.PSortedMap2;
import Zeze.Transaction.Collections.SortedMap2Change;
import demo.Bean1;
import demo.Module1.BSimple;
import demo.Module1.BValue;
import demo.Module1.Key;
import demo.Module1.SimpleFamily;
import demo.Module1.tflush;
import harness.Fast;
import harness.FastServerIds;
import org.junit.jupiter.api.Test;
import rocksdynamic.Fixture.CustomPayload;
import rocksdynamic.Fixture.Quantity;

@Fast
public class TestCollectionAssignCopyToData {
	private static Application newApp(String tag, int serverId) throws Exception {
		var conf = new Config();
		conf.setServiceManager("disable");
		conf.setServerId(serverId);
		conf.setDefaultTableConf(new Config.TableConf());
		var dbConf = new Config.DatabaseConf();
		dbConf.setDatabaseUrl("coll_assign_" + tag + "_" + serverId);
		conf.getDatabaseConfMap().putIfAbsent("", dbConf);
		var app = new Application("TestCollectionAssignCopyToData@" + serverId, conf);
		app.setSchemas(new demo.Schemas());
		app.addTable(requireNonNull(conf.getTableConf("demo_Module1_tflush")).getDatabaseName(), new tflush());
		app.start();
		return app;
	}

	private static BSimple simple(int v) {
		var b = new BSimple();
		b.setInt_1(v);
		return b;
	}

	private static BSimple.Data simpleData(int v) {
		var d = new BSimple.Data();
		d.setInt_1(v);
		return d;
	}

	private static Bean1 bean1(int v) {
		var b = new Bean1();
		b.setV1(v);
		b.getV2().put(v, v * 10);
		return b;
	}

	private static Bean1.Data bean1Data(int v) {
		var d = new Bean1.Data();
		d.setV1(v);
		d.getV2().put(v, v * 10);
		return d;
	}

	private static Quantity quantity(long n) {
		var q = new Quantity();
		q.setNumber(n);
		return q;
	}

	@Test
	public void testUnmanagedAssignCopyAndAtomicity() {
		// PList2: 空->空、空->非空、自赋值、深拷贝独立性、非空->空
		var listA = new PList2<>(Bean1.class);
		var listB = new PList2<>(Bean1.class);
		listA.assign(listB);
		assertTrue(listA.isEmpty());

		for (int i = 0; i < 40; i++)
			listB.add(bean1(i));
		listA.assign(listB);
		assertEquals(40, listA.size());
		assertNotSame(listA.get(0), listB.get(0));
		listB.get(0).setV1(999);
		assertEquals(0, listA.get(0).getV1());

		listA.assign(listA);
		assertEquals(40, listA.size());

		var listCopy = listA.copy();
		assertEquals(40, listCopy.size());
		assertNotSame(listA.get(1), listCopy.get(1));

		// assignData null 元素原子性：失败不破坏原内容
		var badDataList = new ArrayList<Bean1.Data>();
		badDataList.add(bean1Data(1));
		badDataList.add(null);
		assertThrows(IllegalArgumentException.class, () -> listA.assignData(badDataList));
		assertEquals(40, listA.size());

		listA.assignData(List.of());
		assertTrue(listA.isEmpty());

		// PMap2: 深拷贝、mapKey 重绑定、自赋值、assignData 原子性
		var mapA = new PMap2<>(Long.class, BSimple.class);
		var mapB = new PMap2<>(Long.class, BSimple.class);
		for (long i = 0; i < 40; i++)
			mapB.put(i, simple((int)i));
		mapA.assign(mapB);
		assertEquals(40, mapA.size());
		assertNotSame(mapA.get(5L), mapB.get(5L));
		assertEquals(5L, requireNonNull(mapA.get(5L)).mapKey());
		mapB.get(5L).setInt_1(777);
		assertEquals(5, requireNonNull(mapA.get(5L)).getInt_1());

		mapA.assign(mapA);
		assertEquals(40, mapA.size());

		var badDataMap = new HashMap<Long, BSimple.Data>();
		badDataMap.put(1L, simpleData(1));
		badDataMap.put(2L, null);
		assertThrows(IllegalArgumentException.class, () -> mapA.assignData(badDataMap));
		assertEquals(40, mapA.size());

		var goodDataMap = new HashMap<Long, BSimple.Data>();
		goodDataMap.put(10L, simpleData(100));
		goodDataMap.put(20L, simpleData(200));
		mapA.assignData(goodDataMap);
		assertEquals(2, mapA.size());
		assertEquals(10L, requireNonNull(mapA.get(10L)).mapKey());
		assertEquals(200, requireNonNull(mapA.get(20L)).getInt_1());

		mapA.assignData(Map.of());
		assertTrue(mapA.isEmpty());

		// PSortedMap2: assignData 原子性与有序性
		var sorted = new PSortedMap2<>(Integer.class, BSimple.class);
		sorted.put(1, simple(1));
		var badSorted = new HashMap<Integer, BSimple.Data>();
		badSorted.put(2, simpleData(2));
		badSorted.put(null, simpleData(3));
		assertThrows(IllegalArgumentException.class, () -> sorted.assignData(badSorted));
		assertEquals(Set.of(1), sorted.keySet());

		sorted.assignData(Map.of(3, simpleData(30), 1, simpleData(10)));
		assertEquals(List.of(1, 3), new ArrayList<>(sorted.keySet()));
		assertEquals(1, requireNonNull(sorted.get(1)).mapKey());
		assertEquals(30, requireNonNull(sorted.get(3)).getInt_1());

		// 非 RandomAccess 的 LinkedList 传入 assignData
		var linked = new LinkedList<Bean1.Data>();
		for (int i = 0; i < 40; i++)
			linked.add(bean1Data(i));
		listA.assignData(linked);
		assertEquals(40, listA.size());
		assertEquals(39, listA.get(39).getV1());

		// 1 系集合 assignData 原子性：null 拒绝不清空原值
		var list1 = new PList1<>(Integer.class);
		list1.add(1);
		var badIntList = new ArrayList<Integer>();
		badIntList.add(2);
		badIntList.add(null);
		assertThrows(IllegalArgumentException.class, () -> list1.assignData(badIntList));
		assertEquals(List.of(1), new ArrayList<>(list1));

		var set1 = new PSet1<>(Integer.class);
		set1.add(1);
		assertThrows(IllegalArgumentException.class, () -> set1.assignData(badIntList));
		assertEquals(Set.of(1), set1.getSet());

		var map1 = new PMap1<>(Integer.class, Integer.class);
		map1.put(1, 10);
		var badIntMap = new HashMap<Integer, Integer>();
		badIntMap.put(2, 20);
		badIntMap.put(null, 30);
		assertThrows(IllegalArgumentException.class, () -> map1.assignData(badIntMap));
		assertEquals(Map.of(1, 10), map1.getMap());

		var sorted1 = new PSortedMap1<>(Integer.class, Integer.class);
		sorted1.put(1, 10);
		assertThrows(IllegalArgumentException.class, () -> sorted1.assignData(badIntMap));
		assertEquals(Map.of(1, 10), sorted1.getMap());
	}

	@Test
	public void testGeneratedBeanDataRoundTripAndSelfAssign() {
		var bean = new BValue();
		bean.setInt_1(7);
		bean.getList9().add(bean1(1));
		bean.getList9().add(bean1(2));
		bean.getSet10().add(10);
		bean.getSet10().add(20);
		bean.getMap15().put(1L, 100L);
		var key2 = new Key((short)2, "k2");
		var key1 = new Key((short)1, "k1");
		bean.getMap16().put(key2, simple(200));
		bean.getList30().add(30);
		bean.getList31().add(31L);
		bean.getSet38().add(38);
		bean.getMap40().put(40, 400);
		bean.getMap41().put(41L, simple(410));
		bean.getSortedmap1().put(1, 11);
		bean.getSortedmap2().put(2, simple(22));
		bean.getList43().add(new SimpleFamily());
		bean.getMap26().put(key1, new SimpleFamily());

		var data = bean.toData();
		var dataCopy = data.copy();
		assertEquals(data.getList9().size(), dataCopy.getList9().size());
		assertNotSame(data.getList9().get(0), dataCopy.getList9().get(0));
		assertNotSame(data.getMap16().get(key2), dataCopy.getMap16().get(key2));
		assertNotSame(data.getMap41().get(41L), dataCopy.getMap41().get(41L));
		assertNotSame(data.getSortedmap2().get(2), dataCopy.getSortedmap2().get(2));

		data.assign(data);
		assertEquals(2, data.getList9().size());
		assertEquals(1, data.getMap41().size());

		var rebuilt = dataCopy.toBean();
		assertEquals(bean.getList9(), rebuilt.getList9());
		assertEquals(bean.getSet10(), rebuilt.getSet10());
		assertEquals(bean.getMap15(), rebuilt.getMap15());
		assertEquals(bean.getMap16(), rebuilt.getMap16());
		assertEquals(bean.getList30(), rebuilt.getList30());
		assertEquals(bean.getList31(), rebuilt.getList31());
		assertEquals(bean.getSet38(), rebuilt.getSet38());
		assertEquals(bean.getMap40(), rebuilt.getMap40());
		assertEquals(bean.getMap41(), rebuilt.getMap41());
		assertEquals(bean.getSortedmap1(), rebuilt.getSortedmap1());
		assertEquals(bean.getSortedmap2(), rebuilt.getSortedmap2());
		assertEquals(bean.getList43().size(), rebuilt.getList43().size());
		assertEquals(bean.getMap26().size(), rebuilt.getMap26().size());

		var beanCopy = bean.copy();
		assertNotSame(bean.getList9().get(0), beanCopy.getList9().get(0));
		assertNotSame(bean.getMap16().get(key2), beanCopy.getMap16().get(key2));
		assertEquals(bean.getMap16(), beanCopy.getMap16());

		bean.assign(bean);
		assertEquals(2, bean.getList9().size());
		assertEquals(1, bean.getMap16().size());
	}

	@Test
	public void testManagedAssignAndChangeListener() throws Exception {
		var app = newApp("managed", FastServerIds.TEST_COLLECTION_ASSIGN_COPY_TO_DATA);
		var table = (tflush)requireNonNull(app.getTable("demo_Module1_tflush"));
		var active = new AtomicBoolean();
		var error = new AtomicReference<Throwable>();
		try {
			table.getChangeListenerMap().addListener((key, record) -> {
				if (!active.get())
					return;
				try {
					var mapChange = (Map2Change<Key, BSimple>)record.getVariableChange(tflush.VAR_map16);
					var listChange = (List2Change<Bean1>)record.getVariableChange(tflush.VAR_list9);
					var sortedChange = (SortedMap2Change<Integer, BSimple>)record.getVariableChange(tflush.VAR_sortedmap2);
					if (mapChange != null)
						assertFalse(ChangeFixture.modifiedSnapshot(mapChange).isEmpty());
					if (listChange != null)
						assertTrue(listChange.getOperationCount() > 0);
					if (sortedChange != null)
						assertFalse(ChangeFixture.modifiedSnapshot(sortedChange).isEmpty());
				} catch (Throwable t) {
					error.compareAndSet(null, t);
				}
			});

			assertEquals(Procedure.Success, app.newProcedure(() -> {
				var root = table.getOrAdd(1L);
				// 空集合 assignData 空集合不触发无变更
				root.getList9().assignData(List.of());
				root.getMap16().assignData(Map.of());
				root.getSortedmap2().assignData(Map.of());
				return Procedure.Success;
			}, "empty-noop").call());

			var key10 = new Key((short)10, "k10");
			var key20 = new Key((short)20, "k20");
			active.set(true);
			assertEquals(Procedure.Success, app.newProcedure(() -> {
				var root = table.getOrAdd(1L);
				root.getList9().assignData(List.of(bean1Data(1), bean1Data(2)));
				root.getMap16().assignData(Map.of(key10, simpleData(100)));
				root.getSortedmap2().assignData(Map.of(5, simpleData(50)));
				assertTrue(root.getList9().get(0).isManaged());
				assertTrue(requireNonNull(root.getMap16().get(key10)).isManaged());
				assertEquals(key10, requireNonNull(root.getMap16().get(key10)).mapKey());
				assertTrue(requireNonNull(root.getSortedmap2().get(5)).isManaged());
				return Procedure.Success;
			}, "assignData-nonEmpty").call());

			assertEquals(Procedure.Success, app.newProcedure(() -> {
				var root = requireNonNull(table.get(1L));
				assertEquals(2, root.getList9().size());
				assertEquals(100, requireNonNull(root.getMap16().get(key10)).getInt_1());
				assertEquals(50, requireNonNull(root.getSortedmap2().get(5)).getInt_1());

				// 受管自赋值不得丢数据
				root.getList9().assign(root.getList9());
				root.getMap16().assign(root.getMap16());
				root.getSortedmap2().assign(root.getSortedmap2());
				assertEquals(2, root.getList9().size());
				assertEquals(1, root.getMap16().size());
				assertEquals(1, root.getSortedmap2().size());

				// 再用另一份 Bean 覆盖
				var src = new BValue();
				src.getList9().add(bean1(9));
				src.getMap16().put(key20, simple(200));
				root.getList9().assign(src.getList9());
				root.getMap16().assign(src.getMap16());
				assertEquals(1, root.getList9().size());
				assertEquals(9, root.getList9().get(0).getV1());
				assertEquals(Set.of(key20), root.getMap16().keySet());
				assertEquals(key20, requireNonNull(root.getMap16().get(key20)).mapKey());
				return Procedure.Success;
			}, "self-and-replace").call());

			if (error.get() != null)
				throw new AssertionError("ChangeListener assertion failed", error.get());
		} finally {
			app.stop();
		}
	}

	@Test
	public void testRocksRaftAssignAndCopy() {
		var src = new CustomPayload();
		src.getEntries().add(1L);
		src.getEntries().add(2L);
		src.getList().add(quantity(10));
		src.getList().add(quantity(20));
		src.getMap().put(1, quantity(100));
		src.getSortedMap().put(2, quantity(200));
		src.getSortedMap().put(1, quantity(150));

		// 非受管 assign / copy / 自赋值
		var dst = new CustomPayload();
		dst.assign(src);
		assertEquals(List.of(1L, 2L), new ArrayList<>(dst.getEntries().getList()));
		assertEquals(2, dst.getList().size());
		assertNotSame(src.getList().get(0), dst.getList().get(0));
		assertNotSame(src.getMap().get(1), dst.getMap().get(1));
		assertNotSame(src.getSortedMap().get(1), dst.getSortedMap().get(1));
		assertEquals(1, requireNonNull(dst.getMap().get(1)).mapKey());
		assertEquals(2, requireNonNull(dst.getSortedMap().get(2)).mapKey());

		dst.assign(dst);
		assertEquals(2, dst.getList().size());
		assertEquals(1, dst.getMap().size());

		// 受管事务 assign（使用 RocksRaft 独立事务环境）
		var txn = Zeze.Raft.RocksRaft.Transaction.create();
		txn.begin();
		try {
			var rootInfo = new Zeze.Raft.RocksRaft.Record.RootInfo(null, new Zeze.Raft.RocksRaft.TableKey("AssignTest", 1));
			var managed = new CustomPayload();
			managed.initRootInfo(rootInfo, null);
			managed.assign(src);
			assertEquals(2, managed.getEntries().size());
			assertEquals(2, managed.getList().size());
			assertTrue(managed.getList().get(0).isManaged());
			assertTrue(requireNonNull(managed.getMap().get(1)).isManaged());
			assertEquals(1, requireNonNull(managed.getMap().get(1)).mapKey());
			assertTrue(requireNonNull(managed.getSortedMap().get(2)).isManaged());
			assertEquals(2, requireNonNull(managed.getSortedMap().get(2)).mapKey());

			// 覆盖清空
			managed.assign(new CustomPayload());
			assertEquals(0, managed.getEntries().size());
			assertEquals(0, managed.getList().size());
			assertEquals(0, managed.getMap().size());
			assertEquals(0, managed.getSortedMap().size());

			// 空->空受管 assign 不再追加多余的日志
			var emptyRoot = new Zeze.Raft.RocksRaft.Record.RootInfo(null, new Zeze.Raft.RocksRaft.TableKey("AssignEmpty", 2));
			var emptyDst = new CustomPayload();
			emptyDst.initRootInfo(emptyRoot, null);
			emptyDst.assign(new CustomPayload());
			assertTrue(txn.getLog(emptyDst.getEntries().parent().objectId() + emptyDst.getEntries().variableId()) == null);
			assertTrue(txn.getLog(emptyDst.getList().parent().objectId() + emptyDst.getList().variableId()) == null);
			assertTrue(txn.getLog(emptyDst.getMap().parent().objectId() + emptyDst.getMap().variableId()) == null);
			assertTrue(txn.getLog(emptyDst.getSortedMap().parent().objectId() + emptyDst.getSortedMap().variableId()) == null);
		} finally {
			Zeze.Raft.RocksRaft.Transaction.destroy();
		}
	}
}
