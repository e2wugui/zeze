package Zeze.Transaction.Collections;

import java.util.concurrent.ConcurrentHashMap;

import Zeze.Serialize.SerializeHelper;
import Zeze.Util.Reflect;

/** PSortedMap1 的元数据，键有序，按值编解码。 */
public final class SortedMap1Meta<K extends Comparable<K>, V> extends Meta2<K, V> {
	private static final ConcurrentHashMap<Class<?>, ConcurrentHashMap<Class<?>, SortedMap1Meta<?, ?>>> metas
		= new ConcurrentHashMap<>();

	final SerializeHelper.CodecFuncs<V> valueCodec;

	private SortedMap1Meta(Class<K> keyClass, Class<V> valueClass) {
		super(keyClass, valueClass);
		valueCodec = SerializeHelper.createCodec(valueClass);
	}

	public static <K extends Comparable<K>, V> SortedMap1Meta<K, V> get(
			Class<K> keyClass, Class<V> valueClass) {
		var keyType = Reflect.boxedClass(keyClass);
		var valueType = Reflect.boxedClass(valueClass);
		var map = metas.computeIfAbsent(keyType, kc -> {
			checkNonBeanKey("PSortedMap1 (SortedMap1Change)", kc);
			return new ConcurrentHashMap<>();
		});
		var meta = map.get(valueType);
		if (meta == null) {
			meta = map.computeIfAbsent(valueType, ignored -> {
				checkNonBeanValue1("PSortedMap1 (SortedMap1Change)", "use PSortedMap2", valueType);
				return new SortedMap1Meta<>(keyType, valueType);
			});
		}
		//noinspection unchecked
		return (SortedMap1Meta<K, V>)meta;
	}
}
