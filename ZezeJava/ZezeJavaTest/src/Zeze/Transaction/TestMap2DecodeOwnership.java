package Zeze.Transaction;

import Zeze.Transaction.Collections.ChangeFixture;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.Set;

import Zeze.Serialize.ByteBuffer;
import Zeze.Transaction.Collections.Map2DeltaTestSupport;
import Zeze.Transaction.Collections.PMap2;
import Zeze.Transaction.Collections.PSortedMap2;
import demo.Module1.BValue;
import harness.Fast;
import org.junit.jupiter.api.Test;

@Fast
public class TestMap2DecodeOwnership {
	private static byte[] encode(Change log) {
		var buffer = ByteBuffer.Allocate();
		log.encode(buffer);
		return buffer.Copy();
	}

	private static BValue bean(long value) {
		var bean = new BValue();
		bean.setLong2(value);
		return bean;
	}

	private static <M extends Bean & java.util.Map<String, BValue>> void assertReplay(
			byte[] bytes, java.util.function.Supplier<M> factory) {
		var follower = factory.get();
		follower.put("deleted", bean(3));
		var input = ByteBuffer.Wrap(bytes);
		follower.applyDelta(input);
		assertTrue(input.isEmpty());
		assertEquals(Set.of("replacement"), follower.keySet());
		assertEquals(7L, follower.get("replacement").getLong2());

		for (byte[] bad : new byte[][]{Arrays.copyOf(bytes, bytes.length - 1), new byte[0]}) {
			var target = factory.get();
			var keep = bean(99);
			target.put("keep", keep);
			assertThrows(IllegalStateException.class, () -> target.applyDelta(ByteBuffer.Wrap(bad)));
			assertEquals(Set.of("keep"), target.keySet());
			assertSame(keep, target.get("keep"));
			assertEquals(99L, keep.getLong2());
		}
	}

	@Test
	public void mapApplyDeltaLeavesSourceBorrowedContainersUntouchedAndRejectsTruncatedStream() {
		var map = new PMap2<String, BValue>(String.class, BValue.class);
		map.put("deleted", bean(3));
		var replacement = bean(7);
		var payload = Map2DeltaTestSupport.map(map, delta -> {
			delta.remove("deleted");
			delta.put("replacement", replacement);
		});
		var borrowedModified = ChangeFixture.borrowedModified(payload);
		var bytes = encode(payload);

		assertReplay(bytes, () -> new PMap2<>(String.class, BValue.class));

		assertSame(map, payload.getSource());
		assertSame(borrowedModified, ChangeFixture.borrowedModified(payload));
		assertEquals(Set.of("replacement", "deleted"), borrowedModified.keySet());
		assertSame(replacement, borrowedModified.get("replacement"));
		assertNull(borrowedModified.get("deleted"));
		assertArrayEquals(bytes, encode(payload));
	}

	@Test
	public void sortedMapApplyDeltaLeavesSourceBorrowedContainersUntouchedAndRejectsTruncatedStream() {
		var map = new PSortedMap2<String, BValue>(String.class, BValue.class);
		map.put("deleted", bean(3));
		var replacement = bean(7);
		var payload = Map2DeltaTestSupport.sorted(map, delta -> {
			delta.remove("deleted");
			delta.put("replacement", replacement);
		});
		var borrowedModified = ChangeFixture.borrowedModified(payload);
		var bytes = encode(payload);

		assertReplay(bytes, () -> new PSortedMap2<>(String.class, BValue.class));

		assertSame(map, payload.getSource());
		assertSame(borrowedModified, ChangeFixture.borrowedModified(payload));
		assertEquals(Set.of("replacement", "deleted"), borrowedModified.keySet());
		assertSame(replacement, borrowedModified.get("replacement"));
		assertNull(borrowedModified.get("deleted"));
		assertArrayEquals(bytes, encode(payload));
	}
}
