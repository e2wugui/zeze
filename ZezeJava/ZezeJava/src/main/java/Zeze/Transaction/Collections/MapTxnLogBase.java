package Zeze.Transaction.Collections;

import java.util.Map;

import org.jspecify.annotations.Nullable;

/** 两种持久化映射共用的事务版本、结构增量及保存点合并规则。 */
abstract class MapTxnLogBase<K, V, S extends Collection> extends CollectionTxnLog<S> {
	/** 由追踪日志自身实现。每个键只留最后一次写入，null 表示删除。 */
	interface Delta<K, V> {
		@Nullable Map<K, @Nullable V> getModified();

		Map<K, @Nullable V> modifiedForWrite();

		default void noteReplacement(K key, V item, @Nullable V old) {
			// Map1 禁止 Bean 值，Map2 强制 MapValueBean。同值的不同 Bean 也必须完整替换。
			if (old != item && (old == null || item instanceof MapValueBean || !old.equals(item)))
				modifiedForWrite().put(key, item);
		}

		default void noteBatch(Map<? extends K, ? extends V> items, Map<K, V> old, Map<K, V> current) {
			items.forEach((k, v) -> noteReplacement(k, v, old.get(k)));
		}
	}

	private org.pcollections.PMap<K, V> value;

	MapTxnLogBase(S source, org.pcollections.PMap<K, V> value) {
		super(source);
		this.value = value;
	}

	@Nullable Delta<K, V> delta() {
		return null;
	}

	@Override
	public final boolean hasDelta() {
		return delta() != null;
	}

	public org.pcollections.PMap<K, V> getValue() {
		return value;
	}

	public final @Nullable V get(K key) {
		return value.get(key);
	}

	@Override
	public abstract MapTxnLogBase<K, V, S> beginSavepoint();

	public final @Nullable V put(K key, V item) {
		V old = value.get(key);
		value = value.plus(key, item);
		var delta = delta();
		if (delta != null)
			delta.noteReplacement(key, item, old);
		return old;
	}

	public final void putAll(Map<? extends K, ? extends V> items) {
		var old = value;
		value = old.plusAll(items);
		var delta = delta();
		if (delta != null && value != old)
			delta.noteBatch(items, old, value);
	}

	public final @Nullable V remove(K key) {
		V old = value.get(key);
		if (old != null)
			removeExisting(key);
		return old;
	}

	public final boolean remove(K key, @Nullable V expected) {
		V old = value.get(key);
		if (old == null || !old.equals(expected))
			return false;
		removeExisting(key);
		return true;
	}

	private void removeExisting(K key) {
		value = value.minus(key);
		var delta = delta();
		if (delta != null)
			delta.modifiedForWrite().put(key, null);
	}

	abstract org.pcollections.PMap<K, V> emptyMap();

	public final void clear() {
		var delta = delta();
		if (delta != null && !value.isEmpty()) {
			var modified = delta.modifiedForWrite();
			value.forEach((k, v) -> modified.put(k, null));
		}
		value = emptyMap();
	}

	@Override
	protected final void mergeFrom(CollectionTxnLog<?> child) {
		// 同一集合的嵌套保存点沿用父层的日志类型和采集模式。
		if (child.getClass() != getClass() || child.getSourceBean() != source)
			throw new IllegalStateException("map log changed inside savepoint");
		//noinspection unchecked
		var next = (MapTxnLogBase<K, V, S>)child;
		value = next.value;
		var delta = delta();
		if (delta != null) {
			var nested = next.delta();
			assert nested != null;
			var modified = nested.getModified();
			if (modified != null)
				delta.modifiedForWrite().putAll(modified);
		}
	}
}
