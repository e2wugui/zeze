package Zeze.Transaction.Collections;

import java.util.concurrent.ConcurrentHashMap;

import Zeze.Serialize.IByteBuffer;
import Zeze.Serialize.SerializeHelper;
import Zeze.Transaction.Bean;
import Zeze.Util.Reflect;

/** PMap1 和 GTable1 行内 Map 的日志元数据，按值记录变更。 */
public final class Map1Meta<K, V> extends Meta2<K, V> {
	// 线上日志类型号的哈希前缀，须保持原样。
	private static final long headHash = Bean.hash64("Zeze.Transaction.Collections.LogMap1<");

	private static final ConcurrentHashMap<Class<?>, ConcurrentHashMap<Class<?>, Map1Meta<?, ?>>> metas
		= new ConcurrentHashMap<>();

	public final SerializeHelper.CodecFuncs<V> valueCodec;

	private Map1Meta(Class<K> keyClass, Class<V> valueClass) {
		super("LogMap1:", headHash, keyClass, valueClass);
		valueCodec = SerializeHelper.createCodec(valueClass);
	}

	public static <K, V> Map1Meta<K, V> get(Class<K> keyClass, Class<V> valueClass) {
		var keyType = Reflect.boxedClass(keyClass);
		var valueType = Reflect.boxedClass(valueClass);
		var map = metas.computeIfAbsent(keyType, kc -> {
			checkNonBeanKey("PMap1/GTable1 (LogMap1)", kc);
			return new ConcurrentHashMap<>();
		});
		var meta = map.get(valueType);
		if (meta == null) {
			meta = map.computeIfAbsent(valueType, ignored -> {
				checkNonBeanValue1("PMap1/GTable1 (LogMap1)", "use PMap2/GTable2", valueType);
				return new Map1Meta<>(keyType, valueType);
			});
		}
		//noinspection unchecked
		return (Map1Meta<K, V>)meta;
	}

	@Override
	public LogMap1<K, V> decode(int variableId, IByteBuffer input) {
		return LogMap1.decode(variableId, this, input);
	}
}
