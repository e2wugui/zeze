package Zeze.Transaction.Collections;

import java.lang.invoke.MethodHandle;
import java.util.concurrent.ConcurrentHashMap;

import Zeze.Transaction.Bean;
import Zeze.Util.Reflect;
import Zeze.Util.Task;

/** PList2 的元数据，提供受管 Bean 元素的构造工厂。 */
public final class List2Meta<V extends Bean> extends Meta1<V> {
	private static final ConcurrentHashMap<Class<? extends Bean>, List2Meta<?>> metas = new ConcurrentHashMap<>();

	private final MethodHandle valueFactory;
	final int valueEncodeType;

	private List2Meta(Class<V> valueClass) {
		valueFactory = Reflect.getDefaultConstructor(valueClass);
		valueEncodeType = beanEncodeType(valueClass);
	}

	V createValue() {
		try {
			//noinspection unchecked
			return (V)valueFactory.invoke();
		} catch (Throwable e) {
			throw Task.forceThrow(e);
		}
	}

	public static <V extends Bean> List2Meta<V> get(Class<V> valueClass) {
		//noinspection unchecked
		return (List2Meta<V>)metas.computeIfAbsent(valueClass, vc -> {
			checkConcreteBeanValue("PList2 (List2Change)", vc);
			return new List2Meta<>(vc);
		});
	}
}
