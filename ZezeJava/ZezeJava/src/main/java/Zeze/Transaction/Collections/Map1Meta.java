package Zeze.Transaction.Collections;

import Zeze.Serialize.SerializeHelper;

/** PMap1 和 GTable1 行内 Map 的元数据，提供键值编解码器。 */
public final class Map1Meta<K, V> extends Meta2<K, V> {
	private static final String FAMILY = "PMap1/GTable1 (Map1Change)";
	private static final MapMetaCache<Map1Meta<?, ?>> metas
			= new MapMetaCache<>(FAMILY, true, Map1Meta::newChecked);

	public final SerializeHelper.CodecFuncs<V> valueCodec;

	private Map1Meta(Class<K> keyClass, Class<V> valueClass) {
		super(keyClass, valueClass);
		valueCodec = SerializeHelper.createCodec(valueClass);
	}

	private static <K, V> Map1Meta<K, V> newChecked(Class<?> keyType, Class<?> valueType) {
		MetaRules.checkNonBeanValue(FAMILY, "in-place modifications never managed, silently lost, use PMap2/GTable2", valueType);
		//noinspection unchecked
		return new Map1Meta<>((Class<K>)keyType, (Class<V>)valueType);
	}

	public static <K, V> Map1Meta<K, V> get(Class<K> keyClass, Class<V> valueClass) {
		//noinspection unchecked
		return (Map1Meta<K, V>)metas.get(keyClass, valueClass);
	}
}
