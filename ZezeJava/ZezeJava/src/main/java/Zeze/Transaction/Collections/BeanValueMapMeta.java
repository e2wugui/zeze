package Zeze.Transaction.Collections;

import java.util.function.Supplier;

/** {@link Map2Meta} 和 {@link SortedMap2Meta} 共用的 Bean 值元数据。 */
sealed abstract class BeanValueMapMeta<K, V extends MapValueBean> extends Meta2<K, V> permits Map2Meta, SortedMap2Meta {
	public final int valueEncodeType;
	private final Supplier<V> valueFactory;

	BeanValueMapMeta(Class<K> keyClass, Class<V> valueClass, Supplier<V> valueFactory) {
		super(keyClass, valueClass);
		// 旧生成类和原始类型调用可以绕过泛型约束，在元数据进入缓存前拒绝。
		if (!MapValueBean.class.isAssignableFrom(valueClass))
			throw new IllegalArgumentException(valueClass.getName() + " must extend MapValueBean");
		valueEncodeType = MetaRules.beanEncodeType(valueClass);
		this.valueFactory = valueFactory;
	}

	V createValue() {
		return valueFactory.get();
	}
}
