package Zeze.Transaction.Collections;

import java.util.Map;
import java.util.TreeMap;

import org.jspecify.annotations.Nullable;

/** 有序 Map 事务结构增量：记账使用源 Map 的比较器，普通值按 equals、Bean 按对象身份判断变化。 */
final class TrackedSortedMapTxnLog<K extends Comparable<K>, V> extends SortedMapTxnLog<K, V> implements MapTxnLogBase.Delta<K, V> {
	/** 结构增量：value 非 null 为替换项，null 为删除标记；沿用源 Map 比较器折叠等价键。 */
	private @Nullable Map<K, @Nullable V> modified;

	TrackedSortedMapTxnLog(PSortedMap<K, V> source, org.pcollections.PSortedMap<K, V> value) {
		super(source, value);
	}

	@Override
	public TrackedSortedMapTxnLog<K, V> beginSavepoint() {
		return new TrackedSortedMapTxnLog<>(source, getValue());
	}

	@Override
	Delta<K, V> delta() {
		return this;
	}

	@Override
	public @Nullable Map<K, @Nullable V> getModified() {
		return modified;
	}

	@Override
	public Map<K, @Nullable V> modifiedForWrite() {
		return modified != null ? modified : (modified = new TreeMap<>(getValue().comparator()));
	}

	@Override
	public void noteBatch(Map<? extends K, ? extends V> items, Map<K, V> old, Map<K, V> current) {
		// 输入可含比较器等价键，逐键读取批量写入后的最终值。
		for (K key : items.keySet())
			noteReplacement(key, current.get(key), old.get(key));
	}
}
