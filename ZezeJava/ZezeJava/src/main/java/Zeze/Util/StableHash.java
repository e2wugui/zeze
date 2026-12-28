package Zeze.Util;

/** 跨版本稳定的字符串哈希，用于类型、协议、表标识及分布式路由。 */
public final class StableHash {
	private StableHash() {
	}

	// 持久化 TypeId 依赖此 Knuth 哈希算法，不得变更。
	public static long hash64(long initial, String name, int n) {
		long hashedValue = initial;
		for (int i = 0; i < n; i++)
			hashedValue = (hashedValue + name.charAt(i)) * 3074457345618258799L;
		return hashedValue;
	}

	public static long hash64(String name, int n) {
		return hash64(3074457345618258791L, name, n);
	}

	public static long hash64(String name) {
		return hash64(name, name.length());
	}

	public static long hash64(long initial, String name) {
		return hash64(initial, name, name.length());
	}

	public static long hash64(long initial, char c) {
		return (initial + c) * 3074457345618258799L;
	}

	public static int hash32(String name) {
		long hash64 = hash64(name);
		return (int)(hash64 ^ (hash64 >> 32));
	}
}
