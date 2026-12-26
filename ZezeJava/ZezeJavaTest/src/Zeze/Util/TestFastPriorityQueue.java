package Zeze.Util;

import static java.util.Objects.requireNonNull;

import harness.Fast;
import Zeze.Util.FastPriorityQueue;
import Zeze.Util.FastPriorityQueueNode;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

@Fast
public class TestFastPriorityQueue {
	public static final class Node implements FastPriorityQueueNode<Node> {
		private int value;
		private int index;

		public Node(int value) {
			this.value = value;
		}

		@Override
		public int getQueueIndex() {
			return index;
		}

		@Override
		public void setQueueIndex(int index) {
			this.index = index;
		}

		@Override
		public boolean hasHigherPriority(Node lower) {
			return value < lower.value;
		}
	}

	@Test
	public void firstHandlesZeroCapacityBeforeAndAfterUse() {
		var queue = new FastPriorityQueue<Node>(0, 8);
		Assertions.assertNull(queue.first());
		var node = new Node(1);
		queue.enqueue(node);
		Assertions.assertSame(node, queue.first());
		Assertions.assertSame(node, queue.dequeue());
		Assertions.assertNull(queue.first());
		queue.resize(0);
		Assertions.assertNull(queue.first());
	}

	@Test
	public void test() {
		var testCount = 10000;
		var fq = new FastPriorityQueue<Node>(0, Integer.MAX_VALUE);
		var nodes = new Node[testCount];
		for (int i = 0; i < testCount; i++)
			nodes[i] = new Node(i);
		java.util.Collections.shuffle(java.util.Arrays.asList(nodes), new java.util.Random(0x51ed));

		Assertions.assertEquals(0, fq.maxSize());
		for (int i = 0; i < testCount; i++)
			fq.enqueue(nodes[i]);
		Assertions.assertEquals(testCount, fq.count());

		for (int i = 0; i < testCount; i++)
			Assertions.assertTrue(fq.contains(nodes[i]));
		Assertions.assertFalse(fq.contains(new Node(0)));
		Assertions.assertTrue(fq.isValidQueue());
		for (int i = 0; i < testCount; i++) {
			nodes[i].value = testCount - nodes[i].value - 1;
			fq.updatePriority(nodes[i]);
		}

		int n = 0;
		var nodeMark = new boolean[testCount];
		for (var node : fq) {
			Assertions.assertFalse(nodeMark[node.getQueueIndex()]);
			nodeMark[node.getQueueIndex()] = true;
			n++;
		}
		Assertions.assertEquals(testCount, n);

		Assertions.assertEquals(0, requireNonNull(fq.first()).value);
		var node = new Node(Integer.MIN_VALUE);
		fq.enqueue(node);
		Assertions.assertEquals(Integer.MIN_VALUE, requireNonNull(fq.first()).value);
		fq.remove(node);
		node.value = Integer.MAX_VALUE;
		fq.enqueue(node);
		fq.remove(node);

		Assertions.assertEquals(testCount, fq.count());
		for (int i = 0; i < testCount; i++)
			Assertions.assertEquals(i, fq.dequeue().value);
		Assertions.assertEquals(0, fq.count());

		var duplicate = new Node(2);
		fq.enqueue(duplicate);
		fq.enqueue(new Node(2));
		fq.enqueue(new Node(1));
		Assertions.assertEquals(1, fq.dequeue().value);
		Assertions.assertEquals(2, fq.count());
		Assertions.assertTrue(fq.contains(duplicate));
		fq.clear();
		Assertions.assertEquals(0, fq.count());
		Assertions.assertFalse(fq.contains(duplicate));
	}
}
