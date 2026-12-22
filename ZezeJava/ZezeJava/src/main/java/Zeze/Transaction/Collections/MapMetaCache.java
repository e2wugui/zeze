package Zeze.Transaction.Collections;

import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiFunction;

import Zeze.Util.Reflect;

/** Map 系 Meta 的双层共享缓存；工厂与校验只在创建路径执行，命中路径零 Lambda 分配。 */
final class MapMetaCache<M> {
	private final String family;
	private final boolean boxValueClass;
	private final BiFunction<Class<?>, Class<?>, M> factory;
	private final ConcurrentHashMap<Class<?>, ConcurrentHashMap<Class<?>, M>> metas = new ConcurrentHashMap<>();

	MapMetaCache(String family, boolean boxValueClass, BiFunction<Class<?>, Class<?>, M> factory) {
		this.family = family;
		this.boxValueClass = boxValueClass;
		this.factory = factory;
	}

	M get(Class<?> keyClass, Class<?> valueClass) {
		var keyType = Reflect.boxedClass(keyClass);
		var valueType = boxValueClass ? Reflect.boxedClass(valueClass) : valueClass;
		// 命中先走 get 无锁读：computeIfAbsent 对桶内非首节点命中也会加 synchronized。
		var map = metas.get(keyType);
		if (map == null)
			map = metas.computeIfAbsent(keyType, this::createKeyMap);
		var meta = map.get(valueType);
		if (meta == null)
			meta = map.computeIfAbsent(valueType, vt -> factory.apply(keyType, vt));
		return meta;
	}

	private ConcurrentHashMap<Class<?>, M> createKeyMap(Class<?> keyType) {
		MetaRules.checkNonBeanKey(family, keyType);
		return new ConcurrentHashMap<>();
	}
}
