package Zeze.Raft.RocksRaft;

import Zeze.Util.Reflect;

import static Zeze.Util.StableHash.hash64;

/** 按泛型日志的稳定类型名计算编号，拼接格式须与已有 RocksRaft 日志一致。 */
public final class LogTypeId {
	private LogTypeId() {
	}

	// Map<K, V>
	public static int hashLog(long initial, Class<?> key, Class<?> value) {
		return hashLog(initial, Reflect.getStableName(key), Reflect.getStableName(value));
	}

	// Map<K, V>
	public static int hashLog(long initial, String key, String value) {
		var hash64 = hash64(initial, key);
		hash64 = hash64(hash64(hash64, ','), ' ');
		hash64 = hash64(hash64, value);
		hash64 = hash64(hash64, '>');
		return (int)(hash64 ^ (hash64 >> 32));
	}

	// List<V>、Set<V> 等单参数类型
	public static int hashLog(long initial, Class<?> value) {
		return hashLog(initial, Reflect.getStableName(value));
	}

	// List<V>、Set<V> 等单参数类型
	public static int hashLog(long initial, String value) {
		var hash64 = hash64(initial, value);
		hash64 = hash64(hash64, '>');
		return (int)(hash64 ^ (hash64 >> 32));
	}
}
