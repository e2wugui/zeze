package Zeze.Transaction.Collections;

import java.util.Objects;

import java.util.AbstractCollection;
import java.util.AbstractSet;
import java.util.Comparator;
import java.util.ConcurrentModificationException;
import java.util.Iterator;
import java.util.Map;
import java.util.NavigableMap;
import java.util.NavigableSet;
import java.util.Set;
import java.util.SortedMap;

import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import Zeze.Transaction.TransactionLog;
import Zeze.Transaction.Transaction;
import org.jspecify.annotations.Nullable;
import org.pcollections.Empty;

/** 事务 SortedMap 基类：基于 pcollections 持久化有序映射的 NavigableMap 视图，托管下的修改经 SortedMapTxnLog 记账。 */
public abstract class PSortedMap<K extends Comparable<K>, V> extends Collection implements NavigableMap<K, V>, Iterable<Map.Entry<K, V>> {
	protected PSortedMap() {
	}

	protected PSortedMap(int variableId) {
		super(variableId);
	}

	org.pcollections.PSortedMap<K, V> map = Empty.sortedMap();

	public final org.pcollections.PSortedMap<K, V> getMap() {
		if (isManaged()) {
			var txn = Transaction.getCurrentVerifyRead(this);
			if (txn == null)
				return map;
			TransactionLog log = txn.getLog(requireParent().objectId() + variableId());
			if (log == null)
				return map;
			@SuppressWarnings("unchecked")
			var mapLog = (SortedMapTxnLog<K, V>)log;
			return mapLog.getValue();
		}
		return map;
	}

	@Override
	public abstract void encode(ByteBuffer bb);

	@Override
	public abstract void decode(IByteBuffer bb);

	public abstract ByteBuffer encodeKey(K key);

	public abstract K decodeKey(ByteBuffer bb);

	@Override
	public Iterator<Entry<K, V>> iterator() {
		return entrySet().iterator();
	}

	@Override
	public @Nullable Entry<K, V> lowerEntry(K key) {
		return getMap().lowerEntry(key);
	}

	@Override
	public @Nullable K lowerKey(K key) {
		return getMap().lowerKey(key);
	}

	@Override
	public @Nullable Entry<K, V> floorEntry(K key) {
		return getMap().floorEntry(key);
	}

	@Override
	public @Nullable K floorKey(K key) {
		return getMap().floorKey(key);
	}

	@Override
	public @Nullable Entry<K, V> ceilingEntry(K key) {
		return getMap().ceilingEntry(key);
	}

	@Override
	public @Nullable K ceilingKey(K key) {
		return getMap().ceilingKey(key);
	}

	@Override
	public @Nullable Entry<K, V> higherEntry(K key) {
		return getMap().higherEntry(key);
	}

	@Override
	public @Nullable K higherKey(K key) {
		return getMap().higherKey(key);
	}

	@Override
	public @Nullable Entry<K, V> firstEntry() {
		return getMap().firstEntry();
	}

	@Override
	public @Nullable Entry<K, V> lastEntry() {
		return getMap().lastEntry();
	}

	@Override
	public @Nullable Entry<K, V> pollFirstEntry() {
		var first = getMap().firstEntry();
		if (first != null)
			remove(first.getKey());
		return first;
	}

	@Override
	public @Nullable Entry<K, V> pollLastEntry() {
		var last = getMap().lastEntry();
		if (last != null)
			remove(last.getKey());
		return last;
	}

	@Override
	public NavigableMap<K, V> descendingMap() {
		return getMap().descendingMap();
	}

	@Override
	public NavigableSet<K> navigableKeySet() {
		return getMap().navigableKeySet();
	}

	@Override
	public NavigableSet<K> descendingKeySet() {
		return getMap().descendingKeySet();
	}

	@Override
	public NavigableMap<K, V> subMap(K fromKey, boolean fromInclusive, K toKey, boolean toInclusive) {
		return getMap().subMap(fromKey, fromInclusive, toKey, toInclusive);
	}

	@Override
	public NavigableMap<K, V> headMap(K toKey, boolean inclusive) {
		return getMap().headMap(toKey, inclusive);
	}

	@Override
	public NavigableMap<K, V> tailMap(K fromKey, boolean inclusive) {
		return getMap().tailMap(fromKey, inclusive);
	}

	@Override
	public @Nullable Comparator<? super K> comparator() {
		return getMap().comparator();
	}

	@Override
	public SortedMap<K, V> subMap(K fromKey, K toKey) {
		return getMap().subMap(fromKey, toKey);
	}

	@Override
	public SortedMap<K, V> headMap(K toKey) {
		return getMap().headMap(toKey);
	}

	@Override
	public SortedMap<K, V> tailMap(K fromKey) {
		return getMap().tailMap(fromKey);
	}

	@Override
	public K firstKey() {
		return getMap().firstKey();
	}

	@Override
	public K lastKey() {
		return getMap().lastKey();
	}

	@Override
	public int size() {
		return getMap().size();
	}

	@Override
	public boolean isEmpty() {
		return getMap().isEmpty();
	}

	@Override
	public boolean containsKey(Object key) {
		return getMap().containsKey(key);
	}

	@Override
	public boolean containsValue(Object value) {
		return getMap().containsValue(value);
	}

	@Override
	public @Nullable V get(Object key) {
		return getMap().get(key);
	}

	@Override
	public abstract @Nullable V put(K key, V value);

	@Override
	public abstract @Nullable V remove(Object key);

	public abstract boolean remove(Map.Entry<K, V> item);

	@Override
	public abstract void putAll(Map<? extends K, ? extends V> m);

	@Override
	public abstract void clear();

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

			@Override
			public boolean contains(Object key) {
				return PSortedMap.this.containsKey(key);
			}

			@Override
			public boolean remove(Object key) {
				return PSortedMap.this.remove(key) != null;
			}

			@Override
			public boolean removeAll(java.util.Collection<?> keys) {
				boolean changed = false;
				for (Object key : keys)
					changed |= remove(key);
				return changed;
			}

			@Override
			public boolean retainAll(java.util.Collection<?> keys) {
				Objects.requireNonNull(keys);
				var comparator = getMap().comparator();
				boolean changed = false;
				for (var it = iterator(); it.hasNext(); ) {
					K key = it.next();
					boolean retained = false;
					for (Object candidate : keys) {
						if (equivalentKey(comparator, key, candidate)) {
							retained = true;
							break;
						}
					}
					if (!retained) {
						it.remove();
						changed = true;
					}
				}
				return changed;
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
	public Set<Entry<K, V>> entrySet() {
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
						PSortedMap.this.remove(key);
						next = null;
					}
				};
			}

			@Override
			public int size() {
				return getMap().size();
			}

			@Override
			public boolean contains(Object item) {
				if (!(item instanceof Map.Entry<?, ?> entry))
					return false;
				//noinspection SuspiciousMethodCalls
				V value = getMap().get(entry.getKey());
				return value != null && value.equals(entry.getValue());
			}

			@Override
			public boolean remove(Object item) {
				if (!contains(item))
					return false;
				PSortedMap.this.remove(((Map.Entry<?, ?>)item).getKey());
				return true;
			}

			@Override
			public boolean removeAll(java.util.Collection<?> entries) {
				boolean changed = false;
				for (Object entry : entries)
					changed |= remove(entry);
				return changed;
			}

			@Override
			public boolean retainAll(java.util.Collection<?> entries) {
				Objects.requireNonNull(entries);
				var comparator = getMap().comparator();
				boolean changed = false;
				for (var it = iterator(); it.hasNext(); ) {
					var entry = it.next();
					boolean retained = false;
					for (Object candidate : entries) {
						if (candidate instanceof Map.Entry<?, ?> other
							&& equivalentKey(comparator, entry.getKey(), other.getKey())
							&& entry.getValue().equals(other.getValue())) {
							retained = true;
							break;
						}
					}
					if (!retained) {
						it.remove();
						changed = true;
					}
				}
				return changed;
			}
		};
	}

	@SuppressWarnings("unchecked")
	private static <K extends Comparable<K>> boolean equivalentKey(@Nullable Comparator<? super K> comparator,
																   K key, @Nullable Object candidate) {
		if (candidate == null)
			return false;
		try {
			return (comparator != null ? comparator.compare(key, (K)candidate) : key.compareTo((K)candidate)) == 0;
		} catch (ClassCastException ignored) {
			return false;
		}
	}

	@Override
	public int hashCode() {
		return getMap().hashCode();
	}

	@Override
	public boolean equals(@Nullable Object o) {
		// 按 Map 接口契约比较内容（序无关），确保与标准 Map 之间的对称性。
		return o instanceof java.util.Map && getMap().equals(o);
	}

	@Override
	public String toString() {
		var sb = new StringBuilder();
		ByteBuffer.BuildString(sb, getMap());
		return sb.toString();
	}
}
