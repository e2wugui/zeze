package Zeze.Transaction.Collections;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import java.util.Map;

import Zeze.Serialize.ByteBuffer;
import Zeze.Transaction.Bean;
import Zeze.Transaction.Map2TestSupport;
import demo.Module1.BValue;
import harness.Fast;
import org.junit.jupiter.api.Test;

@Fast
public class TestMapDeltaLayout {
	private static void checkEncoding(byte[] expected, BeanChange log) {
		var bb = ByteBuffer.Allocate();
		log.encode(bb);
		assertArrayEquals(expected, bb.Copy());
		bb.WriteByte(42);
		bb.SkipUnknownField(ByteBuffer.BEAN);
		assertEquals(42, bb.ReadByte());
		assertTrue(bb.isEmpty());
	}

	@Test
	public void scalarMapsShareRemovalAndReplacementTags() {
		var plain = new Map1Change<>(1, null, Map1Meta.get(Integer.class, Integer.class), null);
		var sorted = new SortedMap1Change<>(1, null, null, SortedMap1Meta.get(Integer.class, Integer.class), null);
		byte[] mixed = {0x14, 0x10, 1, 0x15, 0, 1, 2, 7, 0};
		for (var changes : List.of(plain.getModified(), sorted.getModified())) {
			changes.put(1, null);
			changes.put(2, 7);
		}
		checkEncoding(mixed, plain);
		checkEncoding(mixed, sorted);
		checkScalar(new PMap1<>(Integer.class, Integer.class), mixed);
		checkScalar(new PSortedMap1<>(Integer.class, Integer.class), mixed);
		plain.getModified().remove(1);
		checkEncoding(new byte[]{0x25, 0, 1, 2, 7, 0}, plain);
		sorted.getModified().remove(2);
		checkEncoding(new byte[]{0x14, 0x10, 1, 0}, sorted);
	}

	private static <M extends Bean & Map<Integer, Integer>> void checkScalar(M map, byte[] mixed) {
		map.put(1, 9);
		var in = ByteBuffer.Wrap(mixed);
		map.applyDelta(in);
		assertTrue(in.isEmpty());
		assertEquals(Map.of(2, 7), map);
		// 拒绝旧布局、原位编辑和未完整结束的删除，均不得发布结构变化。
		for (byte[] bad : new byte[][]{{0x15, 0, 1, 3, 9, 0}, {0x24, 0x10, 2, 0},
				{0x35, 6, 1, 2, 0, 0}, {0x14, 0x10, 2}}) {
			assertThrows(IllegalStateException.class, () -> map.applyDelta(ByteBuffer.Wrap(bad)));
			assertEquals(Map.of(2, 7), map);
		}
	}

	@Test
	public void beanMapsShareStructureThenEditInPlace() {
		var plain = new Map2Change<>(1, null, Map2Meta.get(Integer.class, BValue.class), null);
		var sorted = new SortedMap2Change<>(1, null, null, SortedMap2Meta.get(Integer.class, BValue.class), null);
		var value = new BValue();
		value.setInt_1(7);
		var expected = ByteBuffer.Allocate();
		expected.Append(new byte[]{0x14, 0x10, 1, 0x15, 6, 1, 2});
		value.encode(expected);
		expected.Append(new byte[]{0x15, 6, 1, 3, 0x10, 8, 0, 0});
		var mixed = expected.Copy();
		var edit = new BeanChange(0, null);
		edit.getVariablesOrNew().put(1, Map2TestSupport.intLog(1, 8));
		for (var log : List.of(plain, sorted)) {
			log.getModified().put(1, null);
			log.getModified().put(2, value);
			log.getChangedWithKey().put(3, edit);
			checkEncoding(mixed, log);
		}
		checkBeans(new PMap2<>(Integer.class, BValue.class), mixed);
		checkBeans(new PSortedMap2<>(Integer.class, BValue.class), mixed);
	}

	private static <M extends Bean & Map<Integer, BValue>> void checkBeans(M map, byte[] mixed) {
		var existing = new BValue();
		map.put(1, new BValue());
		map.put(3, existing);
		var in = ByteBuffer.Wrap(mixed);
		map.applyDelta(in);
		assertTrue(in.isEmpty());
		assertFalse(map.containsKey(1));
		assertEquals(7, map.get(2).getInt_1());
		assertSame(map, map.get(2).parent());
		assertEquals(2, map.get(2).mapKey());
		assertSame(existing, map.get(3));
		assertEquals(8, existing.getInt_1());
		map.applyDelta(ByteBuffer.Wrap(new byte[]{0x35, 6, 1, 3, 0x10, 9, 0, 0}));
		assertSame(existing, map.get(3));
		assertEquals(9, existing.getInt_1());
	}
}
