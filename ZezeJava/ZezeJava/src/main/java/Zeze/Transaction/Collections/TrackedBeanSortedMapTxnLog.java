package Zeze.Transaction.Collections;

import Zeze.Transaction.Bean;
import org.jspecify.annotations.Nullable;

/** 有序映射的 Bean 值按对象身份判断变化；不持有编解码元数据。 */
final class TrackedBeanSortedMapTxnLog<K extends Comparable<K>, V extends Bean> extends TrackedSortedMapTxnLog<K, V> {
	TrackedBeanSortedMapTxnLog(PSortedMap<K, V> source, org.pcollections.PSortedMap<K, V> value) {
		super(source, value);
	}

	@Override
	protected boolean isValueChanged(@Nullable V oldValue, V newValue) {
		return oldValue != newValue;
	}

	@Override
	public TrackedBeanSortedMapTxnLog<K, V> beginSavepoint() {
		return new TrackedBeanSortedMapTxnLog<>(source, getValue());
	}
}
