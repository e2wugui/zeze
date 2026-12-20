package Zeze.Util;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import harness.Fast;
import harness.Regression;
import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import Zeze.Util.FloatList;
import Zeze.Util.IntHashMap;
import Zeze.Util.IntHashSet;
import Zeze.Util.IntList;
import Zeze.Util.LongHashMap;
import Zeze.Util.LongHashSet;
import Zeze.Util.LongList;
import Zeze.Util.OutInt;
import java.util.SplittableRandom;

@Fast
@Execution(ExecutionMode.CONCURRENT)
public class TestContainers {
	private static final int KEY_RANGE = 100;
	private static final int TEST_COUNT = 10_0000;

	private static void checkList(IntList v1, ArrayList<Integer> v2) {
		int n = v2.size();
		assertEquals(n, v1.size());
		for (int i = 0; i < n; i++)
			assertEquals((int)v2.get(i), v1.get(i));
	}

	private static void checkList(LongList v1, ArrayList<Long> v2) {
		int n = v2.size();
		assertEquals(n, v1.size());
		for (int i = 0; i < n; i++)
			assertEquals((long)v2.get(i), v1.get(i));
	}

	private static void checkList(FloatList v1, ArrayList<Float> v2) {
		int n = v2.size();
		assertEquals(n, v1.size());
		for (int i = 0; i < n; i++)
			assertEquals(v2.get(i), v1.get(i));
	}

	private static void checkSet(IntHashSet m1, HashSet<Integer> m2) {
		int n = m2.size();
		assertEquals(n, m1.size());
		var c = new OutInt();
		m1.foreach(k -> {
			assertTrue(m2.contains(k));
			c.value++;
		});
		assertEquals(n, c.value);
		c.value = 0;
		for (var it = m1.iterator(); it.moveToNext(); c.value++)
			assertTrue(m2.contains(it.value()));
		assertEquals(n, c.value);
		for (int i = 0; i < KEY_RANGE; i++)
			assertEquals(m2.contains(i), m1.contains(i));
	}

	private static void checkSet(LongHashSet m1, HashSet<Long> m2) {
		int n = m2.size();
		assertEquals(n, m1.size());
		var c = new OutInt();
		m1.foreach(k -> {
			assertTrue(m2.contains(k));
			c.value++;
		});
		assertEquals(n, c.value);
		c.value = 0;
		for (var it = m1.iterator(); it.moveToNext(); c.value++)
			assertTrue(m2.contains(it.value()));
		assertEquals(n, c.value);
		for (int i = 0; i < KEY_RANGE; i++)
			assertEquals(m2.contains((long)i), m1.contains(i));
	}

	private static void checkMap(IntHashMap<Integer> m1, HashMap<Integer, Integer> m2) {
		int n = m2.size();
		assertEquals(n, m1.size());
		var c = new OutInt();
		m1.foreach((k, v) -> {
			assertTrue(m2.containsKey(k));
			assertEquals(m2.get(k), v);
			c.value++;
		});
		assertEquals(n, c.value);
		c.value = 0;
		for (var it = m1.iterator(); it.moveToNext(); ) {
			var k = it.key();
			var v = it.value();
			assertTrue(m2.containsKey(k));
			assertEquals(m2.get(k), v);
			c.value++;
		}
		assertEquals(n, c.value);
		for (int i = 0; i < KEY_RANGE; i++) {
			assertEquals(m2.containsKey(i), m1.containsKey(i));
			assertEquals(m2.get(i), m1.get(i));
		}
	}

	private static void checkMap(LongHashMap<Long> m1, HashMap<Long, Long> m2) {
		int n = m2.size();
		assertEquals(n, m1.size());
		var c = new OutInt();
		m1.foreach((k, v) -> {
			assertTrue(m2.containsKey(k));
			assertEquals(m2.get(k), v);
			c.value++;
		});
		assertEquals(n, c.value);
		c.value = 0;
		for (var it = m1.iterator(); it.moveToNext(); ) {
			var k = it.key();
			var v = it.value();
			assertTrue(m2.containsKey(k));
			assertEquals(m2.get(k), v);
			c.value++;
		}
		assertEquals(n, c.value);
		for (int i = 0; i < KEY_RANGE; i++) {
			assertEquals(m2.containsKey((long)i), m1.containsKey(i));
			assertEquals(m2.get((long)i), m1.get(i));
		}
	}

	@Test

	public void testIntList() {
		var r = new SplittableRandom(0x5eed);
		var v1 = new IntList();
		var v2 = new ArrayList<Integer>();
		for (int i = 0; i < TEST_COUNT; i++) {
			int s = r.nextInt(100);
			if (s < 80 || v2.isEmpty()) {
				int v = r.nextInt();
				v1.add(v);
				v2.add(v);
			} else if (s < 99) {
				int j = r.nextInt(v2.size());
				v1.remove(j);
				v2.remove(j);
			} else {
				v1.clear();
				v2.clear();
			}
			checkList(v1, v2);
		}
	}

	@Test

	public void testLongList() {
		var r = new SplittableRandom(0x5eed);
		var v1 = new LongList();
		var v2 = new ArrayList<Long>();
		for (int i = 0; i < TEST_COUNT; i++) {
			int s = r.nextInt(100);
			if (s < 80 || v2.isEmpty()) {
				long v = r.nextLong();
				v1.add(v);
				v2.add(v);
			} else if (s < 99) {
				int j = r.nextInt(v2.size());
				v1.remove(j);
				v2.remove(j);
			} else {
				v1.clear();
				v2.clear();
			}
			checkList(v1, v2);
		}
	}

	@Test

	public void testFloatList() {
		var r = new SplittableRandom(0x5eed);
		var v1 = new FloatList();
		var v2 = new ArrayList<Float>();
		for (int i = 0; i < TEST_COUNT; i++) {
			int s = r.nextInt(100);
			if (s < 80 || v2.isEmpty()) {
				float v = r.nextFloat();
				v1.add(v);
				v2.add(v);
			} else if (s < 99) {
				int j = r.nextInt(v2.size());
				v1.remove(j);
				v2.remove(j);
			} else {
				v1.clear();
				v2.clear();
			}
			checkList(v1, v2);
		}
	}

	@Test
	public void hashContainersMatchJdkAcrossResizeAndClear() {
		var ints = new IntHashSet();
		var longs = new LongHashSet();
		var intMap = new IntHashMap<Integer>();
		var longMap = new LongHashMap<Long>();
		var keys = new HashSet<Integer>();
		var longKeys = new HashSet<Long>();
		var values = new HashMap<Integer, Integer>();
		var longValues = new HashMap<Long, Long>();
		// Exercise zero, duplicate insert, overwrite, removal and reuse after clear.
		for (int round = 0; round < 2; round++) {
			for (int i = 0; i < 2 * KEY_RANGE; i++) {
				int k = i % KEY_RANGE;
				assertEquals(keys.add(k), ints.add(k));
				assertEquals(longKeys.add((long)k), longs.add(k));
				assertEquals(values.put(k, i), intMap.put(k, i));
				assertEquals(longValues.put((long)k, (long)i), longMap.put(k, (long)i));
			}
			checkSet(ints, keys);
			checkSet(longs, longKeys);
			checkMap(intMap, values);
			checkMap(longMap, longValues);
			for (int k = 0; k < KEY_RANGE; k += 2) {
				assertEquals(keys.remove(k), ints.remove(k));
				assertEquals(longKeys.remove((long)k), longs.remove(k));
				assertEquals(values.remove(k), intMap.remove(k));
				assertEquals(longValues.remove((long)k), longMap.remove(k));
			}
			checkSet(ints, keys);
			checkSet(longs, longKeys);
			checkMap(intMap, values);
			checkMap(longMap, longValues);
			ints.clear();
			longs.clear();
			intMap.clear();
			longMap.clear();
			keys.clear();
			longKeys.clear();
			values.clear();
			longValues.clear();
			checkSet(ints, keys);
			checkSet(longs, longKeys);
			checkMap(intMap, values);
			checkMap(longMap, longValues);
		}
	}

	@Regression
	@Test
	public void testIntHashSet() {
		var r = new SplittableRandom(0x5eed);
		var s1 = new IntHashSet();
		var s2 = new HashSet<Integer>();
		for (int i = 0; i < TEST_COUNT; i++) {
			int s = r.nextInt(100);
			if (s < 50) {
				int k = r.nextInt(KEY_RANGE);
				s1.add(k);
				s2.add(k);
			} else if (s < 99) {
				int k = r.nextInt(KEY_RANGE);
				s1.remove(k);
				s2.remove(k);
			} else {
				s1.clear();
				s2.clear();
			}
			checkSet(s1, s2);
		}
	}

	@Regression
	@Test
	public void testLongHashSet() {
		var r = new SplittableRandom(0x5eed);
		var s1 = new LongHashSet();
		var s2 = new HashSet<Long>();
		for (int i = 0; i < TEST_COUNT; i++) {
			int s = r.nextInt(100);
			if (s < 50) {
				long k = r.nextInt(KEY_RANGE);
				s1.add(k);
				s2.add(k);
			} else if (s < 99) {
				long k = r.nextInt(KEY_RANGE);
				s1.remove(k);
				s2.remove(k);
			} else {
				s1.clear();
				s2.clear();
			}
			checkSet(s1, s2);
		}
	}

	@Regression
	@Test
	public void testIntHashMap() {
		var r = new SplittableRandom(0x5eed);
		var m1 = new IntHashMap<Integer>();
		var m2 = new HashMap<Integer, Integer>();
		for (int i = 0; i < TEST_COUNT; i++) {
			int s = r.nextInt(100);
			if (s < 50) {
				int k = r.nextInt(KEY_RANGE);
				assertEquals(m2.put(k, i), m1.put(k, i));
			} else if (s < 99) {
				int k = r.nextInt(KEY_RANGE);
				m1.remove(k);
				m2.remove(k);
			} else {
				m1.clear();
				m2.clear();
			}
			checkMap(m1, m2);
		}
	}

	@Regression
	@Test
	public void testLongHashMap() {
		var r = new SplittableRandom(0x5eed);
		var m1 = new LongHashMap<Long>();
		var m2 = new HashMap<Long, Long>();
		for (int i = 0; i < TEST_COUNT; i++) {
			int s = r.nextInt(100);
			if (s < 50) {
				long k = r.nextInt(KEY_RANGE);
				assertEquals(m2.put(k, (long)i), m1.put(k, (long)i));
			} else if (s < 99) {
				long k = r.nextInt(KEY_RANGE);
				m1.remove(k);
				m2.remove(k);
			} else {
				m1.clear();
				m2.clear();
			}
			checkMap(m1, m2);
		}
	}
}
