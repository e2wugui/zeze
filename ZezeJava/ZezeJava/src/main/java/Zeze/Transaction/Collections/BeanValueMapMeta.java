package Zeze.Transaction.Collections;

import java.util.function.Supplier;

import Zeze.Transaction.Bean;

/** {@link Map2Meta} 和 {@link SortedMap2Meta} 共用的 Bean 值元数据。 */
sealed abstract class BeanValueMapMeta<K, V extends Bean> extends Meta2<K, V> permits Map2Meta, SortedMap2Meta {
	public final int valueEncodeType;
	private final Supplier<V> valueFactory;

	BeanValueMapMeta(Class<K> keyClass, Class<V> valueClass, Supplier<V> valueFactory) {
		super(keyClass, valueClass);
		valueEncodeType = MetaRules.beanEncodeType(valueClass);
		this.valueFactory = valueFactory;
	}

	V createValue() {
		return valueFactory.get();
	}
}
