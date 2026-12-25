package Zeze.Raft.RocksRaft;

import java.util.HashMap;
import java.util.Map;
import Zeze.Collections.Persistents;
import Zeze.Serialize.SerializeHelper;
import org.jspecify.annotations.Nullable;
import org.pcollections.PMap;

/**
 * Map 容器日志基类：在 LogBean 之上携带容器的当前值（PMap）、键编解码器与结构增量 modified（非 null 为 put、null 为 remove）。
 */
public abstract class LogMap<K, V> extends LogBean {
	private PMap<K, V> value = Persistents.map();
	private boolean liveValue; // true 表示 value 已绑定活容器视图（区别于未 setValue 或刚 decode）。
	protected final SerializeHelper.CodecFuncs<K> keyCodecFuncs;
	private final HashMap<K, @Nullable V> modified = new HashMap<>();

	protected LogMap(int typeId, SerializeHelper.CodecFuncs<K> keyCodecFuncs) {
		super(typeId);
		this.keyCodecFuncs = keyCodecFuncs;
	}

	public final PMap<K, V> getValue() {
		return value;
	}

	public final void setValue(PMap<K, V> value) {
		this.value = value;
		liveValue = true;
	}

	final boolean hasLiveValue() {
		return liveValue;
	}

	final void clearLiveValue() {
		liveValue = false;
	}

	final void copyValueFrom(LogMap<K, V> src) {
		value = src.value;
		liveValue = src.liveValue;
	}

	public final HashMap<K, @Nullable V> getModified() {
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
		getValue().forEach((k, v) -> modified.put(k, null));
		setValue(Persistents.map());
	}

	@Override
	public void endSavepoint(Savepoint currentSp) {
		var log = currentSp.getLog(getLogKey());
		if (log != null) {
			@SuppressWarnings("unchecked")
			var currentLog = (LogMap<K, V>)log;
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
