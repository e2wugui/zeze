package Zeze.Transaction.Collections;

import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

import Zeze.Transaction.Bean;

/** PList2 的元数据，提供受管 Bean 元素的构造工厂。 */
public final class List2Meta<V extends Bean> extends Meta1<V> {
	private static final ConcurrentHashMap<Class<? extends Bean>, List2Meta<?>> metas = new ConcurrentHashMap<>();

	private final Supplier<V> valueFactory;
	final int valueEncodeType;

	private List2Meta(Class<V> valueClass) {
		valueFactory = defaultValueFactory(valueClass);
		valueEncodeType = MetaRules.beanEncodeType(valueClass);
	}

	V createValue() {
		return valueFactory.get();
	}

	public static <V extends Bean> List2Meta<V> get(Class<V> valueClass) {
		//noinspection unchecked
		return (List2Meta<V>)metas.computeIfAbsent(valueClass, vc -> {
			MetaRules.checkConcreteBeanValue("PList2 (List2Change)", vc);
			return new List2Meta<>(vc);
		});
	}
}
