package Zeze.Raft.RocksRaft;

import org.jspecify.annotations.Nullable;

/**
 * 可作为 CollMap2 或 CollSortedMap2 值的 Bean。定位键由集合维护，不参与持久化。
 * 未受管时只表示最近暂存的键，挂接成功后以所属映射为准。删除或替换不会清除旧值的键。
 */
public abstract class MapValueBean extends Bean {
	private transient @Nullable Object mapKey;

	public final @Nullable Object mapKey() {
		return mapKey;
	}

	final void bindMapKey(Object key) {
		mapKey = key;
	}
}
