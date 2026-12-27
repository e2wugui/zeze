package Zeze.Transaction.Collections;

import java.util.Objects;
import java.util.function.Supplier;

import Zeze.Util.Reflect;

/** PSortedMap2 的元数据，键有序，支持受管 Bean 的原位修改。 */
public final class SortedMap2Meta<K extends Comparable<K>, V extends MapValueBean> extends BeanValueMapMeta<K, V> {
	private static final String FAMILY = "PSortedMap2 (SortedMap2Change)";
	private static final MapMetaCache<SortedMap2Meta<?, ?>> metas
			= new MapMetaCache<>(FAMILY, false, SortedMap2Meta::newChecked);

	private SortedMap2Meta(Class<K> keyClass, Class<V> valueClass) {
		super(keyClass, valueClass, Meta1.defaultValueFactory(valueClass));
	}

	private SortedMap2Meta(Class<K> keyClass, Class<V> valueClass, Supplier<V> valueCtor) {
		super(keyClass, valueClass, valueCtor);
	}

	private static <K extends Comparable<K>, V extends MapValueBean> SortedMap2Meta<K, V> newChecked(
			Class<?> keyType, Class<?> valueType) {
		MetaRules.checkConcreteBeanValue(FAMILY, valueType);
		//noinspection unchecked
		return new SortedMap2Meta<>((Class<K>)keyType, (Class<V>)valueType);
	}

	public static <K extends Comparable<K>, V extends MapValueBean> SortedMap2Meta<K, V> get(
			Class<K> keyClass, Class<V> valueClass) {
		//noinspection unchecked
		return (SortedMap2Meta<K, V>)metas.get(keyClass, valueClass);
	}

	public static <K extends Comparable<K>, V extends MapValueBean> SortedMap2Meta<K, V> create(
			Class<K> keyClass, Class<V> valueClass, Supplier<V> valueCtor) {
		Objects.requireNonNull(valueCtor, "valueCtor");
		var keyType = Reflect.boxedClass(keyClass);
		MetaRules.checkNonBeanKey(FAMILY, keyType);
		MetaRules.rejectDynamicBeanBase(FAMILY, valueClass);
		return new SortedMap2Meta<>(keyType, valueClass, valueCtor);
	}
}
