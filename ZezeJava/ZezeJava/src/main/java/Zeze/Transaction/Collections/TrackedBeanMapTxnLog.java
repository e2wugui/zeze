package Zeze.Transaction.Collections;

import Zeze.Transaction.Bean;
import org.jspecify.annotations.Nullable;

/** 映射的 Bean 值按对象身份判断变化；不持有编解码元数据。 */
final class TrackedBeanMapTxnLog<K, V extends Bean> extends TrackedMapTxnLog<K, V> {
	TrackedBeanMapTxnLog(PMap<K, V> source, org.pcollections.PMap<K, V> value) {
		super(source, value);
	}

	@Override
	protected boolean isValueChanged(@Nullable V oldValue, V newValue) {
		return oldValue != newValue;
	}

	@Override
	public TrackedBeanMapTxnLog<K, V> beginSavepoint() {
		return new TrackedBeanMapTxnLog<>(source, getValue());
	}
}
