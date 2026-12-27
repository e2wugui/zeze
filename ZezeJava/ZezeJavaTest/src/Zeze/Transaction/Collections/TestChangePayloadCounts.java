package Zeze.Transaction.Collections;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Supplier;
import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import Zeze.Serialize.NioByteBuffer;
import Zeze.Transaction.BeanChange;
import Zeze.Transaction.EmptyBean;
import Zeze.Transaction.Change;
import harness.Fast;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Fast
public class TestChangePayloadCounts {

	private record Family(String name, int[] sections, Consumer<IByteBuffer> applier, Supplier<Change> emptyChange) {
	}

	private static List<Family> families() {
		var list1Meta = List1Meta.get(Integer.class);
		var list2Meta = List2Meta.get(EmptyBean.class);
		var map1Meta = Map1Meta.get(Integer.class, Integer.class);
		var map2Meta = Map2Meta.get(Integer.class, demo.Bean1.class);
		var set1Meta = Set1Meta.get(Integer.class);
		var sorted1Meta = SortedMap1Meta.get(Integer.class, Integer.class);
		var sorted2Meta = SortedMap2Meta.get(Integer.class, demo.Bean1.class);
		return List.of(
				new Family("list values", new int[]{0x24f6}, input -> new PList1<>(list1Meta).applyDelta(input),
						() -> new PList1<>(list1Meta).createChange(null)),
				new Family("list beans", new int[]{0x24f6, 0x3506}, input -> new PList2<>(list2Meta).applyDelta(input),
						() -> new PList2<>(list2Meta).createChange(null)),
				new Family("map values", new int[]{0x14f0, 0x2500}, input -> new PMap1<>(map1Meta).applyDelta(input),
						() -> new PMap1<>(map1Meta).createChange(null)),
				new Family("map beans", new int[]{0x14f0, 0x2506, 0x3506}, input -> new PMap2<>(map2Meta).applyDelta(input),
						() -> new PMap2<>(map2Meta).createChange(null)),
				new Family("set", new int[]{0x14f0, 0x24f0}, input -> new PSet1<>(set1Meta).applyDelta(input),
						() -> new PSet1<>(set1Meta).createChange(null)),
				new Family("sorted values", new int[]{0x14f0, 0x2500}, input -> new PSortedMap1<>(sorted1Meta).applyDelta(input),
						() -> new PSortedMap1<>(sorted1Meta).createChange(null)),
				new Family("sorted beans", new int[]{0x14f0, 0x2506, 0x3506}, input -> new PSortedMap2<>(sorted2Meta).applyDelta(input),
						() -> new PSortedMap2<>(sorted2Meta).createChange(null)));
	}

	@Test
	public void unrepresentableCountsFailAtTheirOwnBoundary() {
		var checks = new ArrayList<Executable>();
		for (var family : families()) {
			for (int header : family.sections) {
				for (long count : new long[]{0xffff_ffffL, 1L << 31, 1L << 32, -1L}) {
					var bytes = ByteBuffer.Allocate();
					bytes.WriteByte(header >> 8); // 字段 Tag
					bytes.WriteByte(header & 0xff); // MAP 类型或 LIST 扩展长度头
					bytes.WriteULong(count);
					int expectedPosition = bytes.getWriteIndex();
					bytes.WriteByte(0x5a);
					for (var input : new IByteBuffer[]{ByteBuffer.Wrap(bytes.Copy()), NioByteBuffer.Wrap(bytes.Copy())}) {
						checks.add(() -> assertAll(family.name,
								() -> assertThrows(IllegalStateException.class, () -> family.applier.accept(input)),
								() -> assertEquals(expectedPosition, input.getReadIndex())));
					}
				}
			}
		}
		assertAll(checks);
	}

	@Test
	public void emptyPayloadsOnlyWriteBeanEnd() {
		var emptyBeanOut = ByteBuffer.Allocate();
		new BeanChange(0, null).encode(emptyBeanOut);
		assertArrayEquals(new byte[]{0}, emptyBeanOut.Copy(), "bean");
		var beanIn = ByteBuffer.Wrap(emptyBeanOut.Copy());
		new EmptyBean().applyDelta(beanIn);
		assertTrue(beanIn.isEmpty(), "bean");

		for (var family : families()) {
			var bytes = new byte[]{0};
			var output = ByteBuffer.Allocate();
			family.emptyChange.get().encode(output);
			assertArrayEquals(bytes, output.Copy(), family.name);
			var input = ByteBuffer.Wrap(bytes);
			family.applier.accept(input);
			assertTrue(input.isEmpty(), family.name);
		}
	}
}
