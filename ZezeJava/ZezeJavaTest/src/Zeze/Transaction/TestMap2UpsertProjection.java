package Zeze.Transaction;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicInteger;

import Zeze.Serialize.ByteBuffer;
import Zeze.Transaction.Collections.ChangeFixture;
import Zeze.Transaction.Collections.Map2DeltaTestSupport;
import Zeze.Transaction.Collections.PMap2;
import Zeze.Transaction.Collections.PSortedMap2;
import demo.Module1.BValue;
import harness.Fast;
import org.junit.jupiter.api.Test;

@Fast
public class TestMap2UpsertProjection {
	private static BValue bean(long value) {
		var bean = new BValue();
		bean.setLong2(value);
		return bean;
	}

	private static BeanChange fieldChange(BValue bean) {
		var log = new BeanChange(0, bean);
		var field = Map2TestSupport.longLog(2, bean.getLong2());
		ChangeTestSupport.addField(log, field);
		return log;
	}

	private static byte[] encode(Change log) {
		var out = ByteBuffer.Allocate();
		log.encode(out);
		return out.Copy();
	}

	@Test
	public void mapProjectionDeliversUpdatesOnceAndExcludesStaleAndRemovedValues() {
		var source = new PMap2<Integer, BValue>(Integer.class, BValue.class);
		var changed = bean(7);
		var oldReplacement = bean(2);
		var removed = bean(3);
		var replacement = bean(10);
		source.put(1, changed);
		source.put(2, oldReplacement);
		source.put(3, removed);
		var payload = Map2DeltaTestSupport.map(source, delta -> {
			delta.put(2, replacement);
			delta.remove(3);
		});
		ChangeTestSupport.attach(payload, source, fieldChange(changed));
		ChangeTestSupport.attach(payload, source, fieldChange(changed));
		ChangeTestSupport.attach(payload, source, fieldChange(oldReplacement));
		ChangeTestSupport.attach(payload, source, fieldChange(removed));
		var before = encode(payload);
		var values = new HashMap<Integer, BValue>();
		var removedKeys = new ArrayList<Integer>();
		payload.forEachModified(values::put, removedKeys::add);
		assertEquals(Map.of(2, replacement), values);
		assertEquals(List.of(3), removedKeys);
		var edits = new HashMap<Integer, BeanChange>();
		payload.forEachChanged((key, value, child) -> {
			assertSame(changed, value);
			assertSame(value, child.getSource());
			assertNull(edits.put(key, child));
			assertNull(values.put(key, value));
		});
		assertEquals(Set.of(1), edits.keySet());
		assertSame(changed, edits.get(1).getSource());
		assertEquals(Set.of(1, 2), values.keySet());
		assertSame(changed, values.get(1));
		assertSame(replacement, values.get(2));
		assertTrue(ChangeFixture.modifiedSnapshot(payload).containsKey(3));
		assertNull(ChangeFixture.modifiedSnapshot(payload).get(3), "removed 键以 null tombstone 表示");
		assertArrayEquals(before, encode(payload));
	}

	@Test
	public void sortedProjectionDeliversEachCompleteValueOnce() {
		var source = new PSortedMap2<Integer, BValue>(Integer.class, BValue.class);
		var changedValue = bean(7);
		source.put(1, changedValue);
		var replacement = bean(10);
		var payload = Map2DeltaTestSupport.sorted(source, delta -> delta.put(10, replacement));
		ChangeTestSupport.attach(payload, source, fieldChange(changedValue));
		var before = encode(payload);
		var values = new HashMap<Integer, BValue>();
		payload.forEachModified((key, value) -> assertNull(values.put(key, value), "each key must be delivered once"), values::remove);
		payload.forEachChanged((key, value, child) -> assertNull(values.put(key, value), "each key must be delivered once"));
		assertEquals(Set.of(1, 10), values.keySet());
		assertSame(changedValue, values.get(1));
		assertSame(replacement, values.get(10));
		assertArrayEquals(before, encode(payload));
		assertEquals(1, ChangeFixture.modifiedSnapshot(payload).size());
		assertEquals(1, ChangeFixture.changedSnapshot(payload).size());
	}

	@Test
	public void sortedProjectionKeepsCompleteValuesAndContainerComparator() {
		var source = new PSortedMap2<Integer, BValue>(Integer.class, BValue.class);
		Map2DeltaTestSupport.initSortedMap(source,
				org.pcollections.TreePMap.empty(Comparator.reverseOrder()));
		var second = bean(2);
		var fourth = bean(4);
		source.put(2, second);
		source.put(4, fourth);
		source.put(6, bean(6));
		var payload = Map2DeltaTestSupport.sorted(source, delta -> {
			delta.put(1, bean(1));
			delta.put(3, bean(3));
			delta.put(5, bean(5));
			delta.remove(6);
		});
		ChangeTestSupport.attach(payload, source, fieldChange(second));
		ChangeTestSupport.attach(payload, source, fieldChange(fourth));
		var before = encode(payload);
		var values = new HashMap<Integer, Long>();
		payload.forEachModified((key, value) -> assertNull(values.put(key, value.getLong2())), values::remove);
		var editKeys = new ArrayList<Integer>();
		payload.forEachChanged((key, value, child) -> {
			assertSame(value, child.getSource());
			assertNull(values.put(key, value.getLong2()));
			editKeys.add(key);
		});
		assertEquals(List.of(4, 2), editKeys);
		var failure = new Exception("stop traversal");
		var calls = new AtomicInteger();
		assertSame(failure, assertThrows(Exception.class, () -> payload.forEachChanged((key, value, child) -> {
			calls.incrementAndGet();
			throw failure;
		})));
		assertEquals(1, calls.get());
		assertEquals(Map.of(1, 1L, 2, 2L, 3, 3L, 4, 4L, 5, 5L), values);
		// 投影不保证联合顺序；各底层容器仍保留源比较器（modified 为 TreeMap：整体键序即比较器序）。
		assertEquals(List.of(6, 5, 3, 1), new ArrayList<>(ChangeFixture.modifiedSnapshot(payload).keySet()));
		assertEquals(List.of(4, 2), new ArrayList<>(ChangeFixture.changedSnapshot(payload).keySet()));
		assertTrue(ChangeFixture.modifiedSnapshot(payload).containsKey(6));
		assertNull(ChangeFixture.modifiedSnapshot(payload).get(6));
		assertArrayEquals(before, encode(payload));
	}

	@Test
	public void sortedProjectionKeepsComparatorKeyEquivalenceWhenFilteringUpdates() {
		var source = new PSortedMap2<String, BValue>(String.class, BValue.class);
		Map2DeltaTestSupport.initSortedMap(source,
				org.pcollections.TreePMap.empty(String.CASE_INSENSITIVE_ORDER));
		var oldReplacement = bean(1);
		var changed = bean(2);
		var removed = bean(3);
		var replacement = bean(10);
		source.put("Alpha", oldReplacement);
		source.put("Bravo", changed);
		source.put("Charlie", removed);
		var payload = Map2DeltaTestSupport.sorted(source, delta -> {
			delta.put("aLPHa", replacement);
			delta.remove("cHARLie");
		});
		ChangeTestSupport.attach(payload, source, fieldChange(changed));
		ChangeTestSupport.attach(payload, source, fieldChange(changed));
		ChangeTestSupport.attach(payload, source, fieldChange(oldReplacement));
		ChangeTestSupport.attach(payload, source, fieldChange(removed));
		var before = encode(payload);
		var values = new TreeMap<String, BValue>(String.CASE_INSENSITIVE_ORDER);
		payload.forEachModified((key, value) -> assertNull(values.put(key, value), "equivalent keys must be delivered once"), values::remove);
		payload.forEachChanged((key, value, child) -> assertNull(values.put(key, value), "equivalent keys must be delivered once"));
		assertEquals(2, values.size());
		assertSame(replacement, values.get("ALPHA"));
		assertSame(changed, values.get("BRAVO"));
		assertTrue(ChangeFixture.modifiedSnapshot(payload).containsKey("CHARLIE"), "tombstone 键等价（比较器折叠）必须命中");
		assertEquals(1, ChangeFixture.changedSnapshot(payload).size());
		assertArrayEquals(before, encode(payload));
	}

	@Test
	public void collectionRequiresSourceBeanAndKey() {
		var source = new PMap2<Integer, BValue>(Integer.class, BValue.class);
		var payload = Map2DeltaTestSupport.map(source, delta -> {});

		assertThrows(IllegalStateException.class, () -> ChangeTestSupport.attach(payload, source, new BeanChange(0, null)));
		assertThrows(IllegalStateException.class, () -> ChangeTestSupport.attach(payload, source, fieldChange(bean(7))));
		assertTrue(ChangeFixture.changedSnapshot(payload).isEmpty());
	}

	@Test
	public void collectionRejectsInvalidMapEditsWithoutChangingPayload() {
		var source = new PMap2<Integer, BValue>(Integer.class, BValue.class);
		var changedValue = bean(7);
		source.put(2, changedValue);
		var payload = Map2DeltaTestSupport.map(source, delta -> delta.put(1, bean(10)));
		ChangeTestSupport.attach(payload, source, fieldChange(changedValue));
		var before = encode(payload);
		assertThrows(IllegalStateException.class, () -> ChangeTestSupport.attach(payload, source, new BeanChange(0, null)));
		assertThrows(IllegalStateException.class, () -> ChangeTestSupport.attach(payload, source, fieldChange(bean(9))));
		assertArrayEquals(before, encode(payload));
		var values = new HashMap<Integer, Long>();
		payload.forEachModified((key, value) -> values.put(key, value.getLong2()), key -> fail());
		payload.forEachChanged((key, value, child) -> {
			assertSame(changedValue, value);
			assertNull(values.put(key, value.getLong2()));
		});
		assertEquals(Map.of(1, 10L, 2, 7L), values);
	}

	@Test
	public void collectionRejectsInvalidSortedMapEditsWithoutChangingPayload() {
		var source = new PSortedMap2<Integer, BValue>(Integer.class, BValue.class);
		var changedValue = bean(7);
		source.put(2, changedValue);
		var payload = Map2DeltaTestSupport.sorted(source, delta -> delta.put(1, bean(10)));
		ChangeTestSupport.attach(payload, source, fieldChange(changedValue));
		var before = encode(payload);
		assertThrows(IllegalStateException.class, () -> ChangeTestSupport.attach(payload, source, new BeanChange(0, null)));
		assertThrows(IllegalStateException.class, () -> ChangeTestSupport.attach(payload, source, fieldChange(bean(9))));
		assertArrayEquals(before, encode(payload));
		var values = new HashMap<Integer, Long>();
		payload.forEachModified((key, value) -> values.put(key, value.getLong2()), key -> fail());
		payload.forEachChanged((key, value, child) -> {
			assertSame(changedValue, value);
			assertNull(values.put(key, value.getLong2()));
		});
		assertEquals(Map.of(1, 10L, 2, 7L), values);
	}

	@Test
	public void mapEditsRetainCollectedValueAfterSourceReplacement() {
		var source = new PMap2<Integer, BValue>(Integer.class, BValue.class);
		var item = bean(7);
		source.put(1, item);
		var payload = ChangeFixture.wireChange(source);
		var edit = fieldChange(item);
		assertTrue(ChangeTestSupport.attach(payload, source, edit));
		source.put(1, bean(9));
		var seen = new ArrayList<Integer>();
		payload.forEachChanged((key, value, child) -> {
			assertSame(item, value);
			assertSame(edit, child);
			seen.add(key);
		});
		assertEquals(List.of(1), seen);
	}

	@Test
	public void sortedMapEditsRetainCollectedValueAfterSourceRemoval() {
		var source = new PSortedMap2<Integer, BValue>(Integer.class, BValue.class);
		var item = bean(7);
		source.put(1, item);
		var payload = ChangeFixture.wireChange(source);
		var edit = fieldChange(item);
		assertTrue(ChangeTestSupport.attach(payload, source, edit));
		source.remove(1);
		var seen = new ArrayList<Integer>();
		payload.forEachChanged((key, value, child) -> {
			assertSame(item, value);
			assertSame(edit, child);
			seen.add(key);
		});
		assertEquals(List.of(1), seen);
	}
}
