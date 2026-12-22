package Zeze.Transaction.Collections;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeMap;

import Zeze.Transaction.Bean;
import Zeze.Transaction.BeanChange;
import org.jspecify.annotations.Nullable;

/** 编码边界测试需要构造不完整的增量，所有权测试需要检查实际借用的容器。 */
public final class ChangeFixture {
	private ChangeFixture() {
	}

	public static <K, V extends Bean> Map2Change<K, V> wireChange(PMap2<K, V> map) {
		return new Map2Change<>(map.variableId(), null, map.getMeta(), null);
	}

	public static <K extends Comparable<K>, V extends Bean> SortedMap2Change<K, V> wireChange(PSortedMap2<K, V> map) {
		return new SortedMap2Change<>(map.variableId(), null, map.comparator(), map.getMeta(), null);
	}

	public static <K, V extends Bean> Map2Change<K, V> replacement(PMap2<K, V> map, K key, V value) {
		var values = new HashMap<K, @Nullable V>();
		values.put(key, value);
		return new Map2Change<>(map.variableId(), null, map.getMeta(), values);
	}

	public static <V extends Bean> List2Change<V> clearChange(PList2<V> list) {
		return new List2Change<>(list.variableId(), list, list.meta,
				new ArrayList<>(List2TestSupport.<V>clearOperation()), null);
	}

	public static <K, V extends Bean> Map<K, @Nullable V> modifiedSnapshot(Map2Change<K, V> change) {
		return new LinkedHashMap<>(change.modifiedForRead());
	}

	public static <K extends Comparable<K>, V extends Bean> Map<K, @Nullable V> modifiedSnapshot(SortedMap2Change<K, V> change) {
		var result = new TreeMap<K, @Nullable V>(change.comparator());
		result.putAll(change.modifiedForRead());
		return result;
	}

	/** 仅用于验证容器身份，禁止修改借用的内容。 */
	public static <K, V extends Bean> Map<K, @Nullable V> borrowedModified(Map2Change<K, V> change) {
		return change.modifiedForRead();
	}

	public static <K extends Comparable<K>, V extends Bean> Map<K, @Nullable V> borrowedModified(SortedMap2Change<K, V> change) {
		return change.modifiedForRead();
	}

	public static <K> Map<K, BeanChange> changedSnapshot(Map2Change<K, ?> change) {
		return copyChanged(change);
	}

	public static <K extends Comparable<K>> Map<K, BeanChange> changedSnapshot(SortedMap2Change<K, ?> change) {
		return copyChanged(change);
	}

	static <K> Map<K, BeanChange> copyChanged(Map2ChangeBase<K, ?, ?> change) {
		// 保留源比较器的键等价关系，测试读取的快照不持有内部索引。
		var result = change.<BeanChange>newMap();
		change.forEachChanged((key, value, child) -> result.put(key, child));
		return result;
	}

	/** 编码边界测试可写入无效下标，直接修改载荷。 */
	public static Map<BeanChange, Integer> writableEdits(List2Change<?> change) {
		return change.changedForWrite();
	}

	public static <K, V> Map<K, @Nullable V> modifiedSnapshot(Map1Change<K, V> change) {
		var result = new LinkedHashMap<K, @Nullable V>();
		change.forEachModified(result::put, key -> result.put(key, null));
		return result;
	}

	public static <K extends Comparable<K>, V> Map<K, @Nullable V> modifiedSnapshot(SortedMap1Change<K, V> change) {
		var result = new TreeMap<K, @Nullable V>(change.comparator());
		change.forEachModified(result::put, key -> result.put(key, null));
		return result;
	}

	public static <V> Map<V, @Nullable Boolean> modifiedSnapshot(Set1Change<V> change) {
		var result = new LinkedHashMap<V, @Nullable Boolean>();
		change.forEachModified(item -> result.put(item, true), item -> result.put(item, null));
		return result;
	}
}
