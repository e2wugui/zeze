package Zeze.Transaction.Collections;

import java.util.HashMap;
import java.util.Map;

import org.jspecify.annotations.Nullable;

/** Map 事务结构增量：共享增删、保存点与合并规则，普通值按 equals、Bean 按对象身份判断变化。 */
public class TrackedMapTxnLog<K, V> extends MapTxnLog<K, V> {

	/** 结构增量：value 非 null 为替换项，null 为删除标记，单槽位天然保持互斥。 */
	private @Nullable HashMap<K, @Nullable V> modified;

	protected TrackedMapTxnLog(PMap<K, V> source, org.pcollections.PMap<K, V> value) {
		super(source, value);
	}

	@Override
	public TrackedMapTxnLog<K, V> beginSavepoint() {
		return new TrackedMapTxnLog<>(source, getValue());
	}

	@Override
	public final boolean hasDelta() {
		return true;
	}

	public @Nullable HashMap<K, @Nullable V> getModified() {
		return modified;
	}

	private HashMap<K, @Nullable V> modifiedForWrite() {
		return modified != null ? modified : (modified = new HashMap<>());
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
			// 仅记录值实际变化的键，避免无变更项触发监听；判定语义由各子类覆写。
			for (var e : m.entrySet()) {
				K k = e.getKey();
				noteReplacement(k, e.getValue(), old.get(k));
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
		var another = (TrackedMapTxnLog<K, V>)child;
		mergeChangeNote(another);
	}

	private void mergeChangeNote(TrackedMapTxnLog<K, V> another) {
		if (another.modified != null)
			modifiedForWrite().putAll(another.modified);
	}

	protected boolean isValueChanged(@Nullable V oldValue, V newValue) {
		return !java.util.Objects.equals(oldValue, newValue);
	}
}
