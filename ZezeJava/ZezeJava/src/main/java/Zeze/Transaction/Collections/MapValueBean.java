package Zeze.Transaction.Collections;

import Zeze.Transaction.Bean;
import org.jspecify.annotations.Nullable;

/**
 * 可作为 PMap2、PSortedMap2 或 GTable2 值的 Bean。手写值类型继承此类即可。
 * 定位键由集合维护，不参与持久化。未受管时只表示最近暂存的键，
 * 受管后由取得所有权的映射确定；删除或替换不会清除旧值的键。
 */
public abstract class MapValueBean extends Bean {
	private transient @Nullable Object mapKey;

	protected MapValueBean() {
	}

	protected MapValueBean(int variableId) {
		super(variableId);
	}

	public final @Nullable Object mapKey() {
		return mapKey;
	}

	final void bindMapKey(Object key) {
		mapKey = key;
	}
}
