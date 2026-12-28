package Zeze.Raft.RocksRaft;

import org.jspecify.annotations.Nullable;

import java.util.Iterator;
import java.util.Map;
import java.util.Set;
import java.util.function.BiConsumer;
import Zeze.Serialize.ByteBuffer;

/**
 * Map 容器基类：持久化 PMap 存储，事务内经 getMap 读取含未提交日志的最新值。
 */
public abstract class CollMap<K, V> extends Collection implements Iterable<Map.Entry<K, V>> {
	protected CollMap() {
	}

	protected CollMap(int variableId) {
		super(variableId);
	}

	public org.pcollections.PMap<K, V> map = Zeze.Collections.Persistents.map();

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

	public final org.pcollections.PMap<K, V> getMap() {
		if (isManaged()) {
			var t = Transaction.getCurrent();
			if (t == null)
				return map;
			var log = t.getLog(requireParent().objectId() + variableId());
			if (log == null)
				return map;
			@SuppressWarnings("unchecked")
			var mapLog = (LogMap<K, V>)log;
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

	public void forEach(BiConsumer<? super K, ? super V> action) {
		getMap().forEach(action);
	}

	@Override
	public String toString() {
		var sb = new StringBuilder();
		ByteBuffer.BuildString(sb, getMap());
		return sb.toString();
	}
}
