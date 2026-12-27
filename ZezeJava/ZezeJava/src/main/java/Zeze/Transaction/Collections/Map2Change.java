package Zeze.Transaction.Collections;

import java.util.HashMap;

import Zeze.Transaction.Bean;
import org.jspecify.annotations.Nullable;

/** PMap2 的消费日志：结构变化与最终仍在容器中的值 Bean 原位修改。 */
public final class Map2Change<K, V extends MapValueBean> extends Map2ChangeBase<K, V, Map2Meta<K, V>> {
	Map2Change(int varId, @Nullable Bean self, Map2Meta<K, V> meta, @Nullable HashMap<K, @Nullable V> modified) {
		super(varId, self, meta, modified);
	}

	@Override
	<T extends @Nullable Object> HashMap<K, T> newMap() {
		return new HashMap<>();
	}

	@Override
	boolean isCurrentValue(Bean source, K key, Bean value) {
		return ((PMap2<?, ?>)source).map.get(key) == value;
	}
}
