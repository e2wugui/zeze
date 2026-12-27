package Zeze.Transaction.Collections;

import java.util.Comparator;
import java.util.Map;
import java.util.TreeMap;

import Zeze.Transaction.Bean;
import org.jspecify.annotations.Nullable;

/** PSortedMap2 的消费日志：结构变化与最终仍在容器中的值 Bean 原位修改。 */
public final class SortedMap2Change<K extends Comparable<K>, V extends MapValueBean> extends Map2ChangeBase<K, V, SortedMap2Meta<K, V>> {
	private final @Nullable Comparator<? super K> comparator;

	SortedMap2Change(int varId, @Nullable Bean self,
			@Nullable Comparator<? super K> comparator, SortedMap2Meta<K, V> meta, @Nullable Map<K, @Nullable V> modified) {
		super(varId, self, meta, modified);
		this.comparator = comparator;
	}

	public @Nullable Comparator<? super K> comparator() {
		return comparator;
	}

	@Override
	<T extends @Nullable Object> Map<K, T> newMap() {
		return new TreeMap<>(comparator);
	}

	@Override
	boolean isCurrentValue(Bean source, K key, Bean value) {
		// 读取最终提交后的 map，保留源容器比较器的键等价关系。
		return ((PSortedMap2<?, ?>)source).map.get(key) == value;
	}
}
