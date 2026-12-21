package Zeze.Transaction.Collections;

import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

import Zeze.Transaction.Bean;
import Zeze.Util.Reflect;

/** PSortedMap2 的元数据，键有序，支持受管 Bean 的原位修改。 */
public final class SortedMap2Meta<K extends Comparable<K>, V extends Bean> extends BeanValueMapMeta<K, V> {
	private static final ConcurrentHashMap<Class<?>, ConcurrentHashMap<Class<?>, SortedMap2Meta<?, ?>>> metas
		= new ConcurrentHashMap<>();

	private SortedMap2Meta(Class<K> keyClass, Class<V> valueClass) {
		super(keyClass, valueClass, Reflect.getDefaultConstructor(valueClass));
	}

	private SortedMap2Meta(Class<K> keyClass, Class<V> valueClass, Supplier<V> valueCtor) {
		super(keyClass, valueClass, Reflect.supplierMH.bindTo(valueCtor));
	}

	public static <K extends Comparable<K>, V extends Bean> SortedMap2Meta<K, V> get(
			Class<K> keyClass, Class<V> valueClass) {
		var keyType = Reflect.boxedClass(keyClass);
		var map = metas.computeIfAbsent(keyType, kc -> {
			checkNonBeanKey("PSortedMap2 (SortedMap2Change)", kc);
			return new ConcurrentHashMap<>();
		});
		var meta = map.get(valueClass);
		if (meta == null) {
			meta = map.computeIfAbsent(valueClass, ignored -> {
				Meta1.checkConcreteBeanValue("PSortedMap2 (SortedMap2Change)", valueClass);
				return new SortedMap2Meta<>(keyType, valueClass);
			});
		}
		//noinspection unchecked
		return (SortedMap2Meta<K, V>)meta;
	}

	public static <K extends Comparable<K>, V extends Bean> SortedMap2Meta<K, V> create(
			Class<K> keyClass, Class<V> valueClass, Supplier<V> valueCtor) {
		Objects.requireNonNull(valueCtor, "valueCtor");
		var keyType = Reflect.boxedClass(keyClass);
		checkNonBeanKey("PSortedMap2 (SortedMap2Change)", keyType);
		Meta1.rejectDynamicBeanBase("PSortedMap2 (SortedMap2Change)", valueClass);
		return new SortedMap2Meta<>(keyType, valueClass, valueCtor);
	}
}
