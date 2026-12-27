package Zeze.Transaction.Collections;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;

import Zeze.Serialize.ByteBuffer;
import Zeze.Transaction.BeanChange;
import Zeze.Transaction.Changes;
import Zeze.Transaction.EmptyBean;
import Zeze.Transaction.LogDynamic;
import Zeze.Util.IntHashMap;
import harness.Fast;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

@Fast
public class TestChangeReadAccess {
	@Test
	public void listenerApiDoesNotExposeBuildersOrMutableContainers() {
		var builders = Set.of("addChild", "finishCollect", "collect", "setValue", "getVariablesOrNew");
		for (var type : List.of(Changes.Record.class, BeanChange.class, List1Change.class, List2Change.class,
				Map1Change.class, SortedMap1Change.class, Map2Change.class, SortedMap2Change.class,
				Set1Change.class, LogOne.class, LogDynamic.class)) {
			for (var method : type.getMethods()) {
				assertFalse(builders.contains(method.getName()), method::toString);
				var result = method.getReturnType();
				assertFalse(Map.class.isAssignableFrom(result) || Collection.class.isAssignableFrom(result)
						|| IntHashMap.class.isAssignableFrom(result), method::toString);
			}
		}
	}

	@Test
	public void sortedSnapshotPreservesKeyEquivalenceAndIsIndependent() {
		var values = new java.util.TreeMap<String, Integer>(String.CASE_INSENSITIVE_ORDER);
		values.put("Key", 1);
		var change = new SortedMap1Change<>(1, null, SortedMap1Meta.get(String.class, Integer.class), values);
		var snapshot = ChangeFixture.modifiedSnapshot(change);
		assertEquals(1, snapshot.get("KEY"));
		snapshot.clear();
		assertEquals(1, values.size());
	}

	@Test
	public void emptyReadsLeaveEncodingUnchanged() {
		var root = new BeanChange(0, null);
		var list = new List2Change<>(1, null, List2Meta.get(EmptyBean.class), null, null);
		var map = new Map2Change<>(2, null, Map2Meta.get(Integer.class, demo.Bean1.class), null);
		var set = new Set1Change<>(3, null, Set1Meta.get(Integer.class), null);
		var before = ByteBuffer.Allocate();
		var nodes = List.of(root, list, map, set);
		nodes.forEach(node -> node.encode(before));
		assertNull(root.getVariableChange(1));
		assertEquals(0, root.getVariableCount());
		root.forEachVariable(field -> fail());
		assertEquals(0, list.getOperationCount());
		assertEquals(0, list.getChangedCount());
		assertThrows(IndexOutOfBoundsException.class, () -> list.getOperation(0));
		list.forEachChanged((child, index) -> fail());
		map.forEachModified((key, value) -> fail(), key -> fail());
		map.forEachChanged((key, value, child) -> fail());
		set.forEachModified(item -> fail(), item -> fail());
		var after = ByteBuffer.Allocate();
		nodes.forEach(node -> node.encode(after));
		assertArrayEquals(before.Copy(), after.Copy());
	}
}
