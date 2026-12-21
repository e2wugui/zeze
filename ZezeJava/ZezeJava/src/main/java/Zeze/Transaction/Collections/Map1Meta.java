package Zeze.Transaction.Collections;

import java.util.concurrent.ConcurrentHashMap;

import Zeze.Serialize.SerializeHelper;
import Zeze.Util.Reflect;

/** PMap1 和 GTable1 行内 Map 的元数据，提供键值编解码器。 */
public final class Map1Meta<K, V> extends Meta2<K, V> {
	private static final ConcurrentHashMap<Class<?>, ConcurrentHashMap<Class<?>, Map1Meta<?, ?>>> metas
		= new ConcurrentHashMap<>();

	public final SerializeHelper.CodecFuncs<V> valueCodec;

	private Map1Meta(Class<K> keyClass, Class<V> valueClass) {
		super(keyClass, valueClass);
		valueCodec = SerializeHelper.createCodec(valueClass);
	}

	public static <K, V> Map1Meta<K, V> get(Class<K> keyClass, Class<V> valueClass) {
		var keyType = Reflect.boxedClass(keyClass);
		var valueType = Reflect.boxedClass(valueClass);
		var map = metas.computeIfAbsent(keyType, kc -> {
			checkNonBeanKey("PMap1/GTable1 (Map1Change)", kc);
			return new ConcurrentHashMap<>();
		});
		var meta = map.get(valueType);
		if (meta == null) {
			meta = map.computeIfAbsent(valueType, ignored -> {
				checkNonBeanValue1("PMap1/GTable1 (Map1Change)", "use PMap2/GTable2", valueType);
				return new Map1Meta<>(keyType, valueType);
			});
		}
		//noinspection unchecked
		return (Map1Meta<K, V>)meta;
	}
}
