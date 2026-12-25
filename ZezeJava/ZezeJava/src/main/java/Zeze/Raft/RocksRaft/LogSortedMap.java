package Zeze.Raft.RocksRaft;

import java.util.Map;
import java.util.TreeMap;
import Zeze.Serialize.SerializeHelper;
import org.jspecify.annotations.Nullable;
import org.pcollections.Empty;
import org.pcollections.PSortedMap;
import org.pcollections.TreePMap;

/**
 * SortedMap 容器日志基类：在 LogBean 之上携带容器的当前值（{@link PSortedMap}）、键编解码器与按自然键序归并的结构增量 modified。
 */
public abstract class LogSortedMap<K extends Comparable<K>, V> extends LogBean {
	private PSortedMap<K, V> value = Empty.sortedMap();
	private boolean liveValue; // true 表示 value 已绑定活容器视图（区别于未 setValue 或刚 decode）。
	protected final SerializeHelper.CodecFuncs<K> keyCodecFuncs;
	/** 结构增量按自然键序合并等价键。 */
	private final Map<K, @Nullable V> modified = new TreeMap<>();

	protected LogSortedMap(int typeId, SerializeHelper.CodecFuncs<K> keyCodecFuncs) {
		super(typeId);
		this.keyCodecFuncs = keyCodecFuncs;
	}

	public final PSortedMap<K, V> getValue() {
		return value;
	}

	final void setValue(PSortedMap<K, V> value) {
		this.value = value;
		liveValue = true;
	}

	final boolean hasLiveValue() {
		return liveValue;
	}

	final void clearLiveValue() {
		liveValue = false;
	}

	final void copyValueFrom(LogSortedMap<K, V> src) {
		value = src.value;
		liveValue = src.liveValue;
	}

	public final Map<K, @Nullable V> getModified() {
		return modified;
	}

	public final @Nullable V get(K key) {
		return getValue().get(key);
	}

	public final void add(K key, V value) {
		put(key, value);
	}

	public final void put(K key, V value) {
		setValue(getValue().plus(key, value));
		modified.put(key, value);
	}

	public final void putAll(Map<? extends K, ? extends V> items) {
		if (items.isEmpty())
			return;
		setValue(getValue().plusAll(items));
		items.forEach(modified::put);
	}

	public final void remove(K key) {
		setValue(getValue().minus(key));
		modified.put(key, null);
	}

	public final void clear() {
		var cur = getValue();
		if (cur.isEmpty())
			return;
		cur.forEach((k, v) -> modified.put(k, null));
		var comp = cur.comparator();
		setValue(comp != null ? TreePMap.empty(comp) : Empty.sortedMap());
	}

	@Override
	public void endSavepoint(Savepoint currentSp) {
		var log = currentSp.getLog(getLogKey());
		if (log != null) {
			@SuppressWarnings("unchecked")
			var currentLog = (LogSortedMap<K, V>)log;
			currentLog.copyValueFrom(this);
			currentLog.modified.putAll(modified);
		} else
			currentSp.putLog(this);
	}

	@Override
	public void collect(Changes changes, Bean recent, Log vlog) {
		throw new UnsupportedOperationException("Collect Not Implement.");
	}
}
