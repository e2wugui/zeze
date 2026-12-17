package Zeze.Transaction.Collections;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Supplier;
import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import Zeze.Serialize.NioByteBuffer;
import Zeze.Transaction.EmptyBean;
import Zeze.Transaction.Log;
import harness.Fast;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Fast
public class TestLogPayloadCounts {

	private record Family(String name, int sections, Consumer<IByteBuffer> applier, Supplier<Log> emptyLog) {
	}

	private static List<Family> families() {
		var list1Meta = List1Meta.get(Integer.class);
		var list2Meta = List2Meta.get(EmptyBean.class);
		var map1Meta = Map1Meta.get(Integer.class, Integer.class);
		var map2Meta = Map2Meta.get(Integer.class, EmptyBean.class);
		var set1Meta = Set1Meta.get(Integer.class);
		var sorted1Meta = SortedMap1Meta.get(Integer.class, Integer.class);
		var sorted2Meta = SortedMap2Meta.get(Integer.class, EmptyBean.class);
		return List.of(
				new Family("list values", 1, input -> new PList1<>(list1Meta).applyDelta(input),
						() -> new PList1<>(list1Meta).createLogBean(null)),
				new Family("list beans", 2, input -> new PList2<>(list2Meta).applyDelta(input),
						() -> new PList2<>(list2Meta).createLogBean(null)),
				new Family("map values", 2, input -> new PMap1<>(map1Meta).applyDelta(input),
						() -> new PMap1<>(map1Meta).createLogBean(null)),
				new Family("map beans", 3, input -> new PMap2<>(map2Meta).applyDelta(input),
						() -> new PMap2<>(map2Meta).createLogBean(null)),
				new Family("set", 2, input -> new PSet1<>(set1Meta).applyDelta(input),
						() -> new PSet1<>(set1Meta).createLogBean(null)),
				new Family("sorted values", 2, input -> new PSortedMap1<>(sorted1Meta).applyDelta(input),
						() -> new PSortedMap1<>(sorted1Meta).createLogBean(null)),
				new Family("sorted beans", 3, input -> new PSortedMap2<>(sorted2Meta).applyDelta(input),
						() -> new PSortedMap2<>(sorted2Meta).createLogBean(null)));
	}

	@Test
	public void unrepresentableCountsFailAtTheirOwnBoundary() {
		var checks = new ArrayList<Executable>();
		for (var family : families()) {
			for (int section = 0; section < family.sections; section++) {
				for (int count : new int[]{-1, Integer.MIN_VALUE}) {
					var bytes = ByteBuffer.Allocate();
					for (int i = 0; i < family.sections; i++)
						bytes.WriteUInt(i == section ? count : 0);
					bytes.WriteByte(0x5a); // Later bytes must remain untouched after the invalid count.
					int expectedPosition = section + 5;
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
	public void emptyPayloadsKeepTheirExistingEncoding() {
		var emptyBeanOut = ByteBuffer.Allocate();
		new LogBean(0, null).encode(emptyBeanOut);
		assertArrayEquals(new byte[]{0}, emptyBeanOut.Copy(), "bean");
		var beanIn = ByteBuffer.Wrap(emptyBeanOut.Copy());
		new EmptyBean().applyDelta(beanIn);
		assertTrue(beanIn.isEmpty(), "bean");

		for (var family : families()) {
			var bytes = new byte[family.sections];
			var output = ByteBuffer.Allocate();
			family.emptyLog.get().encode(output);
			assertArrayEquals(bytes, output.Copy(), family.name);
			var input = ByteBuffer.Wrap(bytes);
			family.applier.accept(input);
			assertTrue(input.isEmpty(), family.name);
		}
	}
}
