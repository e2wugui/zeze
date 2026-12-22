package Benchmark;

import java.util.Objects;
import demo.App;
import demo.Bean1;
import harness.Bench;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.TestMethodOrder;

@SuppressWarnings({"unused", "NewClassNamingConvention"})
@TestMethodOrder(MethodOrderer.MethodName.class)
@Bench
public class BenchCollections {
	private final static int totalCount = 10_0000;

	@BeforeAll
	public static void testInit() throws Exception {
		App.Instance.Start();
		Assertions.assertEquals(0L, App.Instance.getZeze().newProcedure(() -> {
			// 持久库可能保留 Infinite.Simulate 写入的同一行，在计时前重置基准使用的集合。
			var record = Objects.requireNonNull(App.Instance.demo_Module1).getTable1().getOrAdd(123L);
			record.getList9().clear();
			record.getMap15().clear();
			record.getSet10().clear();
			record.getSortedmap1().clear();
			return 0;
		}, "createRecordAndLoad").call());
	}

	@Test
	public void testList() {
		var b = new Zeze.Util.Benchmark();
		for (int i = 0; i < totalCount; i++) {
			// 模拟典型应用操作
			Assertions.assertEquals(0L, App.Instance.getZeze().newProcedure(() -> {
				var record = Objects.requireNonNull(App.Instance.demo_Module1).getTable1().getOrAdd(123L);
				var list = record.getList9();
				// append to tail
				list.add(new Bean1());
				list.add(new Bean1());
				list.add(new Bean1());
				list.add(new Bean1());
				list.add(new Bean1());
				// insert middle
				list.add(3, new Bean1());
				// set
				list.set(1, new Bean1());
				list.set(3, new Bean1());
				// 有数据提交进去。
				return 0;
			}, "testList").call());
			Assertions.assertEquals(0L, App.Instance.getZeze().newProcedure(() -> {
				var record = Objects.requireNonNull(App.Instance.demo_Module1).getTable1().getOrAdd(123L);
				var list = record.getList9();
				// remove tail 故意不用clear。
				Assertions.assertEquals(6, list.size());
				while (!list.isEmpty())
					list.removeLast();
				return 0;
			}, "testList").call());
		}
		b.report(this.getClass().getName() + " list", totalCount);
		Assertions.assertEquals(0L, App.Instance.getZeze().newProcedure(() -> {
			var record = Objects.requireNonNull(App.Instance.demo_Module1).getTable1().get(123L);
			Assertions.assertTrue(Objects.requireNonNull(record).getList9().isEmpty());
			return 0;
		}, "check.list").call());
	}

	private int dummy;

	@Test
	public void testMap() {
		var b = new Zeze.Util.Benchmark();
		for (int i = 0; i < totalCount; i++) {
			// 模拟典型应用操作
			Assertions.assertEquals(0L, App.Instance.getZeze().newProcedure(() -> {
				var record = Objects.requireNonNull(App.Instance.demo_Module1).getTable1().getOrAdd(123L);
				var map = record.getMap15();
				map.put(2L, 2L);
				map.put(4L, 4L);
				map.put(1L, 1L);
				map.put(3L, 3L);
				map.put(5L, 5L);
				for (long j = 0; j < 100; ++j)
					if (map.get(j) != null)
						++dummy;
				return 0;
			}, "testMap").call());
			Assertions.assertEquals(0L, App.Instance.getZeze().newProcedure(() -> {
				var record = Objects.requireNonNull(App.Instance.demo_Module1).getTable1().getOrAdd(123L);
				var map = record.getMap15();
				Assertions.assertEquals(5, map.size());
				map.remove(1L);
				map.remove(3L);
				return 0;
			}, "testMap").call());
			Assertions.assertEquals(0L, App.Instance.getZeze().newProcedure(() -> {
				var record = Objects.requireNonNull(App.Instance.demo_Module1).getTable1().getOrAdd(123L);
				var map = record.getMap15();
				map.clear();
				return 0;
			}, "testMap").call());
		}
		b.report(this.getClass().getName() + " map", totalCount);
		Assertions.assertEquals(0L, App.Instance.getZeze().newProcedure(() -> {
			var record = Objects.requireNonNull(App.Instance.demo_Module1).getTable1().get(123L);
			Assertions.assertTrue(Objects.requireNonNull(record).getMap15().isEmpty());
			return 0;
		}, "check.map").call());
	}

	@Test
	public void testSet() {
		var b = new Zeze.Util.Benchmark();
		for (int i = 0; i < totalCount; i++) {
			// 模拟典型应用操作
			Assertions.assertEquals(0L, App.Instance.getZeze().newProcedure(() -> {
				var record = Objects.requireNonNull(App.Instance.demo_Module1).getTable1().getOrAdd(123L);
				var set = record.getSet10();
				set.add(3);
				set.add(1);
				set.add(5);
				set.add(2);
				set.add(4);
				for (int j = 0; j < 100; ++j)
					if (set.contains(j))
						++dummy;
				return 0;
			}, "testSet").call());
			Assertions.assertEquals(0L, App.Instance.getZeze().newProcedure(() -> {
				var record = Objects.requireNonNull(App.Instance.demo_Module1).getTable1().getOrAdd(123L);
				var set = record.getSet10();
				Assertions.assertEquals(5, set.size());
				set.remove(1);
				set.remove(2);
				return 0;
			}, "testSet").call());
			Assertions.assertEquals(0L, App.Instance.getZeze().newProcedure(() -> {
				var record = Objects.requireNonNull(App.Instance.demo_Module1).getTable1().getOrAdd(123L);
				var set = record.getSet10();
				set.clear();
				return 0;
			}, "testSet").call());
		}
		b.report(this.getClass().getName() + " set", totalCount);
		Assertions.assertEquals(0L, App.Instance.getZeze().newProcedure(() -> {
			var record = Objects.requireNonNull(App.Instance.demo_Module1).getTable1().get(123L);
			Assertions.assertTrue(Objects.requireNonNull(record).getSet10().isEmpty());
			return 0;
		}, "check.set").call());
	}

	@Test
	public void testSortedmap() {
		var b = new Zeze.Util.Benchmark();
		for (int i = 0; i < totalCount; i++) {
			// 模拟典型应用操作
			Assertions.assertEquals(0L, App.Instance.getZeze().newProcedure(() -> {
				var record = Objects.requireNonNull(App.Instance.demo_Module1).getTable1().getOrAdd(123L);
				var sortedmap = record.getSortedmap1();
				sortedmap.put(1, 1);
				sortedmap.put(3, 3);
				sortedmap.put(2, 2);
				sortedmap.put(5, 5);
				sortedmap.put(4, 4);
				for (int j = 0; j < 100; ++j)
					if (sortedmap.get(j) != null)
						++dummy;
				return 0;
			}, "testSortedmap").call());
			Assertions.assertEquals(0L, App.Instance.getZeze().newProcedure(() -> {
				var record = Objects.requireNonNull(App.Instance.demo_Module1).getTable1().getOrAdd(123L);
				var sortedmap = record.getSortedmap1();
				Assertions.assertEquals(5, sortedmap.size());
				sortedmap.remove(1);
				sortedmap.remove(3);
				return 0;
			}, "testSortedmap").call());
			Assertions.assertEquals(0L, App.Instance.getZeze().newProcedure(() -> {
				var record = Objects.requireNonNull(App.Instance.demo_Module1).getTable1().getOrAdd(123L);
				var sortedmap = record.getSortedmap1();
				sortedmap.clear();
				return 0;
			}, "testSortedmap").call());
		}
		b.report(this.getClass().getName() + " sortedmap", totalCount);
		Assertions.assertEquals(0L, App.Instance.getZeze().newProcedure(() -> {
			var record = Objects.requireNonNull(App.Instance.demo_Module1).getTable1().get(123L);
			Assertions.assertTrue(Objects.requireNonNull(record).getSortedmap1().isEmpty());
			return 0;
		}, "check.sortedmap").call());
	}
}
