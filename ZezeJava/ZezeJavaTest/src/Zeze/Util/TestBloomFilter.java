package Zeze.Util;

import harness.Fast;
import java.nio.ByteBuffer;
import Zeze.Util.BloomFilter;
import Zeze.Util.LongHashSet;
import Zeze.Util.StableRandom;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

@Fast
public class TestBloomFilter implements BloomFilter.BitArray {
	private static final int HASH_COUNT = 6;
	private static final int BYTE_COUNT = 4096;
	private static final int KEY_COUNT = 2048;
	private static final int FAKE_KEY_COUNT = 20480;

	private final ByteBuffer bb = ByteBuffer.allocateDirect(BloomFilter.toPowerOfTwo(BYTE_COUNT));

	@Override
	public long getCapacity() {
		return bb.limit() * 8L;
	}

	@Override
	public void setBit(long index) {
		int i = (int)(index >>> 3);
		bb.put(i, (byte)(bb.get(i) | (1 << (index & 7))));
	}

	@Override
	public boolean getBit(long index) {
		return (bb.get((int)(index >>> 3)) & (1 << (index & 7))) != 0;
	}

	@Test
	public void testSimple() {
		var bf = new BloomFilter(this, HASH_COUNT);
		Assertions.assertFalse(bf.testKey(0L), "empty filter must reject every key");
		var sr = new StableRandom(1);
		var keys = new LongHashSet();
		for (int i = 0; i < KEY_COUNT; i++) {
			var v = sr.next64();
			keys.add(v);
			bf.addKey(v);
		}
		sr.setSeed(1);
		for (int i = 0; i < KEY_COUNT; i++) {
			var v = sr.next64();
			Assertions.assertTrue(keys.contains(v));
			Assertions.assertTrue(bf.testKey(v));
		}

		sr.setSeed(42);
		long err = 0;
		for (int i = 0; i < FAKE_KEY_COUNT; i++) {
			var v = sr.next64();
			while (keys.contains(v))
				v = sr.next64();
			err += bf.testKey(v) ? 1 : 0;
		}
		Assertions.assertTrue(err < FAKE_KEY_COUNT, "all non-members matched, seed=42");
		long expected = 0;
		for (int i = 0; i < bb.limit(); i++)
			expected += Integer.bitCount(Byte.toUnsignedInt(bb.get(i)));
		Assertions.assertTrue(expected > 0 && expected < getCapacity());
		Assertions.assertEquals(expected, bf.getTotalBits());
	}
}
