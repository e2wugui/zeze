package Zeze.Raft.RocksRaft;

import org.jspecify.annotations.Nullable;

/**
 * Map 容器日志基类：在 LogBean 之上携带容器的当前值（PMap）。
 */
public abstract class LogMap<K, V> extends LogBean {
	private org.pcollections.@Nullable PMap<K, V> value;

	public LogMap(int typeId) {
		super(typeId);
	}

	public final org.pcollections.@Nullable PMap<K, V> getValue() {
		return value;
	}

	final org.pcollections.PMap<K, V> requireValue() {
		var v = value;
		if (v == null)
			throw new IllegalStateException("LogMap value is not initialized");
		return v;
	}

	public final void setValue(org.pcollections.@Nullable PMap<K, V> value) {
		this.value = value;
	}

	@Override
	public void collect(Changes changes, Bean recent, Log vlog) {
		throw new UnsupportedOperationException("Collect Not Implement.");
	}
}
