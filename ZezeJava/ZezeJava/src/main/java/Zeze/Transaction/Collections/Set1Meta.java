package Zeze.Transaction.Collections;

import java.util.concurrent.ConcurrentHashMap;

import Zeze.Serialize.SerializeHelper;
import Zeze.Util.Reflect;

/** PSet1 的元数据，元素须为非 Bean 类型。 */
public final class Set1Meta<V> extends Meta1<V> {
	private static final ConcurrentHashMap<Class<?>, Set1Meta<?>> metas = new ConcurrentHashMap<>();

	final SerializeHelper.CodecFuncs<V> valueCodec;

	private Set1Meta(Class<V> valueClass) {
		valueCodec = SerializeHelper.createCodec(valueClass);
	}

	public static <V> Set1Meta<V> get(Class<V> valueClass) {
		var valueType = Reflect.boxedClass(valueClass);
		//noinspection unchecked
		return (Set1Meta<V>)metas.computeIfAbsent(valueType, vc -> {
			MetaRules.checkNonBeanValue("PSet1 (Set1Change)",
				"equals-without-hashCode misbehaves in hash set; Bean set unsupported by design", vc);
			return new Set1Meta<>(vc);
		});
	}
}
