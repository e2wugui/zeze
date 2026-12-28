package Zeze.Raft.RocksRaft;

import org.jspecify.annotations.Nullable;

import java.util.Iterator;
import java.util.Map;
import java.util.Set;
import Zeze.Serialize.ByteBuffer;
import org.pcollections.Empty;
import org.pcollections.PSortedMap;

/**
 * 与 {@link CollMap} 完全对应，但底层使用 {@link org.pcollections.PSortedMap}，
 * 因此 key 必须实现 {@link Comparable}。所有读写 API 行为与 CollMap 一致，
 * 区别仅在于迭代顺序按键升序。
 */
public abstract class CollSortedMap<K extends Comparable<K>, V> extends Collection
		implements Iterable<Map.Entry<K, V>> {
	protected CollSortedMap() {
	}

	protected CollSortedMap(int variableId) {
		super(variableId);
	}

	PSortedMap<K, V> map = Empty.sortedMap();

	public final @Nullable V get(K key) {
		return getMap().get(key);
	}

	public abstract void add(K key, V value);

	public abstract void put(K key, V value);

	public abstract void remove(K key);

	public abstract void clear();

	public Set<Map.Entry<K, V>> entrySet() {
		return getMap().entrySet();
	}

	public final PSortedMap<K, V> getMap() {
		if (isManaged()) {
			var t = Transaction.getCurrent();
			if (t == null)
				return map;
			var log = t.getLog(requireParent().objectId() + variableId());
			if (log == null)
				return map;
			@SuppressWarnings("unchecked")
			var mapLog = (LogSortedMap<K, V>)log;
			return mapLog.getValue();
		}
		return map;
	}

	public final boolean containsValue(Object v) {
		//noinspection SuspiciousMethodCalls
		return getMap().containsValue(v);
	}

	public final boolean containsKey(Object key) {
		//noinspection SuspiciousMethodCalls
		return getMap().containsKey(key);
	}

	public java.util.Collection<V> values() {
		return getMap().values();
	}

	public Set<K> keys() {
		return getMap().keySet();
	}

	public final int size() {
		return getMap().size();
	}

	@Override
	public Iterator<Map.Entry<K, V>> iterator() {
		return getMap().entrySet().iterator();
	}

	@Override
	public String toString() {
		var sb = new StringBuilder();
		ByteBuffer.BuildString(sb, getMap());
		return sb.toString();
	}
}
