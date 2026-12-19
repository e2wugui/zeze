package Zeze.Util;

import harness.Fast;
import Zeze.Transaction.Bean;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

@Fast
@org.junit.jupiter.api.Order(20)
public class TestConsistentHash {
	@Test
	public void testConsistentHash() {
		var ring = new ConsistentHash<Integer>(null);
		Assertions.assertNull(ring.get(1));
		for (int node = 1; node <= 4; node++)
			ring.add(String.valueOf(node), node);
		int seen = 0;
		var owners = new int[4096];
		for (int key = 0; key < 1_000_000; key++) {
			var owner = ring.get(key);
			if (owner == null || owner < 1 || owner > 4)
				Assertions.fail("key " + key + " mapped to " + owner);
			seen |= 1 << owner;
			if (key < owners.length)
				owners[key] = owner;
		}
		Assertions.assertEquals(0b11110, seen);
		for (var key : new String[]{"1", "2", "3", "4"}) {
			var node = ring.get(Bean.hash32(key));
			Assertions.assertNotNull(node);
			Assertions.assertTrue(node >= 1 && node <= 4);
		}
		ring.add("5", 5);
		for (int key = 0; key < owners.length; key++) {
			var node = ring.get(key);
			Assertions.assertNotNull(node);
			Assertions.assertTrue(node == 5 || node == owners[key], "unrelated migration for " + key);
		}
		ring.remove(5);
		for (int key = 0; key < owners.length; key++)
			Assertions.assertEquals(owners[key], ring.get(key));
		for (int node = 1; node <= 4; node++)
			ring.remove(node);
		Assertions.assertNull(ring.get(1));
	}

	@Test
	public void testStable() {
		SortedMap.HashFunc<Integer, Integer> selector = (key, value, index) -> ((long)value << 32) + index;
		var forward = new ConsistentHash<>(selector);
		var reverse = new ConsistentHash<>(selector);
		for (int i = 0; i < 300; i++) {
			forward.add(String.valueOf(i), i);
			reverse.add(String.valueOf(299 - i), 299 - i);
		}
		assertSameMappings(forward, reverse, 300);
		for (int i = 0; i < 300; i += 2) {
			forward.remove(i);
			reverse.remove(298 - i);
			forward.remove(i + 300);
			reverse.remove(i + 300);
		}
		assertSameMappings(forward, reverse, 150);
		for (int i = 0; i < 300; i++) {
			forward.remove(i);
			reverse.remove(i);
		}
		assertSameMappings(forward, reverse, 0);
		Assertions.assertEquals(0, forward.circleKeySize());
		Assertions.assertEquals(0, forward.circleSize());
	}

	private static void assertSameMappings(ConsistentHash<Integer> a, ConsistentHash<Integer> b, int size) {
		Assertions.assertEquals(size, a.size());
		Assertions.assertEquals(size, b.size());
		Assertions.assertEquals(a.circleKeySize(), b.circleKeySize());
		Assertions.assertEquals(a.circleSize(), b.circleSize());
		for (int key = -2048; key < 2048; key++) {
			var node = a.get(key);
			if (size == 0)
				Assertions.assertNull(node);
			else {
				Assertions.assertNotNull(node);
				Assertions.assertTrue(node >= 0 && node < 300 && (size == 300 || node % 2 == 1));
			}
			Assertions.assertEquals(node, b.get(key), "key " + key);
		}
	}
}
