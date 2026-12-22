package Zeze.Transaction.Collections;

import Zeze.Serialize.SerializeHelper;

/** PSortedMap1 的元数据，键有序，按值编解码。 */
public final class SortedMap1Meta<K extends Comparable<K>, V> extends Meta2<K, V> {
	private static final String FAMILY = "PSortedMap1 (SortedMap1Change)";
	private static final MapMetaCache<SortedMap1Meta<?, ?>> metas = new MapMetaCache<>(FAMILY, true,
			SortedMap1Meta::newChecked);

	final SerializeHelper.CodecFuncs<V> valueCodec;

	private SortedMap1Meta(Class<K> keyClass, Class<V> valueClass) {
		super(keyClass, valueClass);
		valueCodec = SerializeHelper.createCodec(valueClass);
	}

	private static <K extends Comparable<K>, V> SortedMap1Meta<K, V> newChecked(
			Class<?> keyType, Class<?> valueType) {
		MetaRules.checkNonBeanValue(FAMILY, "in-place modifications never managed, silently lost, use PSortedMap2", valueType);
		//noinspection unchecked
		return new SortedMap1Meta<>((Class<K>)keyType, (Class<V>)valueType);
	}

	public static <K extends Comparable<K>, V> SortedMap1Meta<K, V> get(
			Class<K> keyClass, Class<V> valueClass) {
		//noinspection unchecked
		return (SortedMap1Meta<K, V>)metas.get(keyClass, valueClass);
	}
}
