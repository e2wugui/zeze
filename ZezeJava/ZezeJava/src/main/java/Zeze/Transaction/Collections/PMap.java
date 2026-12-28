package Zeze.Transaction.Collections;

import java.util.AbstractCollection;
import java.util.AbstractSet;
import java.util.ConcurrentModificationException;
import java.util.Iterator;
import java.util.Map;
import java.util.Set;
import java.util.function.BiConsumer;

import Zeze.Serialize.ByteBuffer;
import Zeze.Transaction.TransactionLog;
import Zeze.Transaction.Transaction;

import org.jspecify.annotations.Nullable;
import Zeze.Collections.Persistents;

/**
 * 事务 Map 基类：基于 pcollections 持久化映射的 Map 视图，托管下的修改经 MapTxnLog 记账。
 * 迭代采用创建时刻快照语义，不因容器后续修改抛 CME；仅迭代器 {@code remove()} 做身份 fail-fast 校验。
 */
public abstract class PMap<K, V> extends Collection implements Map<K, V>, Iterable<Map.Entry<K, V>> {
	protected PMap() {
	}

	protected PMap(int variableId) {
		super(variableId);
	}

	org.pcollections.PMap<K, V> map = Persistents.map();

	@Override
	public final @Nullable V get(Object key) {
		return getMap().get(key);
	}

	@Override
	public abstract @Nullable V put(K key, V value);

	@Override
	public abstract void putAll(Map<? extends K, ? extends V> m);

	@Override
	public abstract @Nullable V remove(Object key);

	public abstract boolean remove(Map.Entry<K, V> item);

	@Override
	public abstract void clear();

	public final void copyTo(Map.Entry<K, V>[] array, int arrayIndex) {
		for (var e : getMap().entrySet())
			array[arrayIndex++] = e;
	}

	public final org.pcollections.PMap<K, V> getMap() {
		if (isManaged()) {
			var txn = Transaction.getCurrentVerifyRead(this);
			if (txn == null)
				return map;
			TransactionLog log = txn.getLog(requireParent().objectId() + variableId());
			if (log == null)
				return map;
			//noinspection unchecked
			var mapLog = (MapTxnLog<K, V>)log;
			return mapLog.getValue();
		}
		return map;
	}

	@Override
	public final int size() {
		return getMap().size();
	}

	@Override
	public final boolean containsValue(Object v) {
		return getMap().containsValue(v);
	}

	@Override
	public final boolean containsKey(Object key) {
		return getMap().containsKey(key);
	}

	@Override
	public boolean isEmpty() {
		return getMap().isEmpty();
	}

	@Override
	public Set<K> keySet() {
		return new AbstractSet<>() {
			@Override
			public Iterator<K> iterator() {
				return new Iterator<>() {
					private final Iterator<Entry<K, V>> it = entrySet().iterator();

					@Override
					public boolean hasNext() {
						return it.hasNext();
					}

					@Override
					public K next() {
						return it.next().getKey();
					}

					@Override
					public void remove() {
						it.remove();
					}
				};
			}

			@Override
			public int size() {
				return getMap().size();
			}
		};
	}

	@Override
	public java.util.Collection<V> values() {
		return new AbstractCollection<>() {
			@Override
			public Iterator<V> iterator() {
				return new Iterator<>() {
					private final Iterator<Entry<K, V>> it = entrySet().iterator();

					@Override
					public boolean hasNext() {
						return it.hasNext();
					}

					@Override
					public V next() {
						return it.next().getValue();
					}

					@Override
					public void remove() {
						it.remove();
					}
				};
			}

			@Override
			public int size() {
				return getMap().size();
			}
		};
	}

	@Override
	public Set<Map.Entry<K, V>> entrySet() {
		return new AbstractSet<>() {
			@Override
			public Iterator<Entry<K, V>> iterator() {
				return new Iterator<>() {
					private final Iterator<Map.Entry<K, V>> it = getMap().entrySet().iterator();
					private @Nullable Entry<K, V> next;

					@Override
					public boolean hasNext() {
						return it.hasNext();
					}

					@Override
					public Entry<K, V> next() {
						return next = it.next();
					}

					@Override
					public void remove() {
						if (next == null)
							throw new IllegalStateException("iterator remove() before next()");
						// 校验当前键值与迭代条目身份一致，防止外部结构性修改导致误删或静默失效。
						var key = next.getKey();
						if (getMap().get(key) != next.getValue())
							throw new ConcurrentModificationException("structural modification during iteration");
						PMap.this.remove(key);
						next = null;
					}
				};
			}

			@Override
			public int size() {
				return getMap().size();
			}
		};
	}

	@Override
	public Iterator<Map.Entry<K, V>> iterator() {
		return entrySet().iterator();
	}

	@Override
	public void forEach(BiConsumer<? super K, ? super V> action) {
		getMap().forEach(action);
	}

	@Override
	public int hashCode() {
		return getMap().hashCode();
	}

	@Override
	public boolean equals(@Nullable Object o) {
		// 按 Map 接口契约比较内容，确保与标准 Map 之间的对称性。
		return o instanceof java.util.Map && getMap().equals(o);
	}

	@Override
	public String toString() {
		var sb = new StringBuilder();
		ByteBuffer.BuildString(sb, getMap());
		return sb.toString();
	}
}
