package Zeze.Transaction.Collections;

import java.util.Map;
import java.util.TreeMap;

import org.jspecify.annotations.Nullable;

/** 有序 Map 事务结构增量：记账使用源 Map 的比较器，普通值按 equals、Bean 按对象身份判断变化。 */
public class TrackedSortedMapTxnLog<K extends Comparable<K>, V> extends SortedMapTxnLog<K, V> {
	/** 结构增量：value 非 null 为替换项，null 为删除标记；沿用源 Map 比较器折叠等价键。 */
	private @Nullable Map<K, @Nullable V> modified;

	protected TrackedSortedMapTxnLog(PSortedMap<K, V> source, org.pcollections.PSortedMap<K, V> value) {
		super(source, value);
	}

	@Override
	public TrackedSortedMapTxnLog<K, V> beginSavepoint() {
		return new TrackedSortedMapTxnLog<>(source, getValue());
	}

	@Override
	public final boolean hasDelta() {
		return true;
	}

	public @Nullable Map<K, @Nullable V> getModified() {
		return modified;
	}

	private Map<K, @Nullable V> modifiedForWrite() {
		return modified != null ? modified : (modified = new TreeMap<>(getValue().comparator()));
	}

	public @Nullable V put(K key, V value) {
		V exist = super.put(key, value);
		noteReplacement(key, value, exist);
		return exist;
	}

	public void putAll(Map<? extends K, ? extends V> m) {
		var old = getValue();
		super.putAll(m);
		var newMap = getValue();
		if (newMap != old) {
			// 输入可能含比较器等价键，须按最终值记录；变化判定由子类覆写。
			for (K k : m.keySet()) {
				V v = newMap.get(k);
				noteReplacement(k, v, old.get(k));
			}
		}
	}

	private void noteReplacement(K key, V value, @Nullable V oldValue) {
		if (isValueChanged(oldValue, value))
			modifiedForWrite().put(key, value);
	}

	public @Nullable V remove(K key) {
		V old = super.remove(key);
		if (old != null)
			modifiedForWrite().put(key, null);
		return old;
	}

	public boolean remove(K key, V value) {
		if (super.remove(key, value)) {
			modifiedForWrite().put(key, null);
			return true;
		}
		return false;
	}

	public void clear() {
		for (var ks : getValue().keySet())
			modifiedForWrite().put(ks, null);
		super.clear();
	}

	@Override
	protected void mergeFrom(CollectionTxnLog<?> child) {
		super.mergeFrom(child);
		//noinspection unchecked
		var another = (TrackedSortedMapTxnLog<K, V>)child;
		mergeChangeNote(another);
	}

	private void mergeChangeNote(TrackedSortedMapTxnLog<K, V> another) {
		if (another.modified != null)
			modifiedForWrite().putAll(another.modified);
	}

	protected boolean isValueChanged(@Nullable V oldValue, V newValue) {
		return !java.util.Objects.equals(oldValue, newValue);
	}
}
