package Zeze.Transaction.Collections;

import java.util.concurrent.ConcurrentHashMap;

import Zeze.Serialize.SerializeHelper;
import Zeze.Util.Reflect;

/** PList1 的元数据，提供非 Bean 元素的编解码器。 */
public final class List1Meta<V> extends Meta1<V> {
	private static final ConcurrentHashMap<Class<?>, List1Meta<?>> metas = new ConcurrentHashMap<>();

	final SerializeHelper.CodecFuncs<V> valueCodec;

	private List1Meta(Class<V> valueClass) {
		valueCodec = SerializeHelper.createCodec(valueClass);
	}

	public static <V> List1Meta<V> get(Class<V> valueClass) {
		var valueType = Reflect.boxedClass(valueClass);
		//noinspection unchecked
		return (List1Meta<V>)metas.computeIfAbsent(valueType, vc -> {
			MetaRules.checkNonBeanValue("PList1 (List1Change)",
					"in-place modifications never managed, silently lost, use PList2", vc);
			return new List1Meta<>(vc);
		});
	}
}
