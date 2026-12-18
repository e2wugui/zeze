package Zeze.Util;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import harness.Fast;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import static org.junit.jupiter.api.Assertions.*;

@Fast
public class TestMutableContainerContracts {
	@Test
	public void partialReplacementInvalidatesReadSnapshots() {
		var list = new FewModifyList<>(List.of(1, 2));
		assertEquals(List.of(1, 2), list.snapshot());
		assertThrows(IllegalStateException.class, () -> list.replaceAll(value -> {
			if (value == 2)
				throw new IllegalStateException("operator failure");
			return value * 10;
		}));
		assertEquals(List.of(10, 2), list.snapshot());
		var map = new FewModifySortedMap<Integer, Integer>();
		map.put(1, 1);
		map.put(2, 2);
		assertEquals(1, map.get(1));
		assertThrows(IllegalStateException.class, () -> map.replaceAll((key, value) -> {
			if (key == 2)
				throw new IllegalStateException("operator failure");
			return value * 10;
		}));
		assertEquals(10, map.get(1));
	}

	@Test
	public void aliasedInsertionReadsTheOriginalSlice() {
		var ints = IntList.wrap(new int[] {1, 2, 3, 0, 0}, 3);
		ints.insert(0, ints.array(), 1, 1);
		assertArrayEquals(new int[] {2, 1, 2, 3}, ints.toArray());
		var longs = LongList.wrap(new long[] {1, 2, 3, 0, 0}, 3);
		longs.insert(0, longs.array(), 1, 1);
		assertArrayEquals(new long[] {2, 1, 2, 3}, longs.toArray());
		var floats = FloatList.wrap(new float[] {1, 2, 3, 0, 0}, 3);
		floats.insert(0, floats.array(), 1, 1);
		assertArrayEquals(new float[] {2, 1, 2, 3}, floats.toArray());
		var pairs = KVList.wrap(new @Nullable Object[] {1, 2, 3, null, null},
				new @Nullable Object[] {10, 20, 30, null, null}, 3);
		pairs.insert(0, pairs.keys(), pairs.values(), 1, 1);
		assertEquals(2, pairs.getKey(0));
		assertEquals(20, pairs.getValue(0));
		assertEquals(4, pairs.size());
		for (int i = 1; i <= 3; i++) {
			assertEquals(i, pairs.getKey(i));
			assertEquals(i * 10, pairs.getValue(i));
		}
	}

	@Test
	public void zeroAdditionReturnsAMutableValue() {
		var one = Id128.Zero.add(1);
		assertEquals(1, one.getLow());
		one.increment(1);
		assertEquals(2, one.getLow());
		assertEquals(0, Id128.Zero.getLow());
	}

	@Test
	public void selfRemovalClearsIdentitySet() {
		var set = new IdentityHashSet<Object>();
		for (int i = 0; i < 200; i++)
			set.add(new Object());
		assertTrue(set.removeAll(set));
		assertEquals(0, set.size());
		assertFalse(set.removeAll(set));
	}

	@Test
	@Timeout(15)
	public void concurrentNewCodesCannotExceedTheCap() throws Exception {
		var cap = new ResultCodeCap(2);
		assertTrue(cap.accept(0));
		var start = new CountDownLatch(1);
		try (var pool = Executors.newFixedThreadPool(16)) {
			var futures = new ArrayList<java.util.concurrent.Future<Boolean>>();
			for (int i = 1; i <= 16; i++) {
				long code = i;
				futures.add(pool.submit(() -> {
					assertTrue(start.await(5, TimeUnit.SECONDS));
					return cap.accept(code);
				}));
			}
			start.countDown();
			int accepted = 0;
			for (var future : futures)
				if (future.get(5, TimeUnit.SECONDS))
					accepted++;
			assertEquals(1, accepted);
			assertTrue(cap.accept(0));
		}
	}
}
