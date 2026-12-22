package Zeze.Transaction.Collections;

import java.util.LinkedHashMap;
import java.util.Map;

import Zeze.Transaction.Bean;
import Zeze.Transaction.BeanChange;
import Zeze.Util.OutInt;
import org.jspecify.annotations.Nullable;

/** 编码边界测试需要构造不完整的增量，所有权测试需要检查实际借用的容器。 */
public final class ChangeFixture {
	private ChangeFixture() {
	}

	public static <K, V extends Bean> Map<K, @Nullable V> modified(Map2Change<K, V> change) {
		return change.modifiedForRead();
	}

	public static <K extends Comparable<K>, V extends Bean> Map<K, @Nullable V> modified(SortedMap2Change<K, V> change) {
		return change.modifiedForRead();
	}

	public static <K> Map<K, BeanChange> changed(Map2Change<K, ?> change) {
		return changedSnapshot(change);
	}

	public static <K extends Comparable<K>> Map<K, BeanChange> changed(SortedMap2Change<K, ?> change) {
		return changedSnapshot(change);
	}

	static <K> Map<K, BeanChange> changedSnapshot(Map2ChangeBase<K, ?, ?> change) {
		// 保留源比较器的键等价关系，测试读取的快照不持有内部索引。
		var result = change.<BeanChange>newMap();
		change.forEachChanged((key, value, child) -> result.put(key, child));
		return result;
	}

	public static Map<BeanChange, OutInt> edits(List2Change<?> change) {
		return change.changedForWrite();
	}

	public static <K, V> Map<K, @Nullable V> modified(Map1Change<K, V> change) {
		var result = new LinkedHashMap<K, @Nullable V>();
		change.forEachModified(result::put, key -> result.put(key, null));
		return result;
	}

	public static <K extends Comparable<K>, V> Map<K, @Nullable V> modified(SortedMap1Change<K, V> change) {
		var result = new LinkedHashMap<K, @Nullable V>();
		change.forEachModified(result::put, key -> result.put(key, null));
		return result;
	}

	public static <V> Map<V, @Nullable Boolean> modified(Set1Change<V> change) {
		var result = new LinkedHashMap<V, @Nullable Boolean>();
		change.forEachModified(item -> result.put(item, true), item -> result.put(item, null));
		return result;
	}
}
