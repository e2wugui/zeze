package Zeze.Util;

import java.util.Arrays;
import java.util.HashMap;
import org.jspecify.annotations.Nullable;

/**
 * 字符串模糊匹配算法. 使用1-2-3-4哈希的倒排索引
 */
public final class StringFuzzySearch {
	@SuppressWarnings("CanBeFinal")
	public static boolean DEBUG = true;
	private long sidCounter;
	private final LongHashMap<String> strMap = new LongHashMap<>(); // key:sid
	private final HashMap<String, Long> strSet = new HashMap<>(); // value:sid
	private final IntHashMap<LongList> index1 = new IntHashMap<>(); // value: 权重(高 16 位) + sid(低 48 位)
	private final IntHashMap<LongList> index2 = new IntHashMap<>();
	private final LongHashMap<LongList> index3 = new LongHashMap<>();
	private final LongHashMap<LongList> index4 = new LongHashMap<>();

	// 只读,可加读锁
	public int size() {
		return strMap.size();
	}

	// 修改,需要加写锁
	public boolean add(final String s) {
		final int n = s.length();
		if (n == 0 || strSet.containsKey(s))
			return false;
		final var sid = ++sidCounter;
		strMap.put(sid, s);
		strSet.put(s, sid);
		final var v = ((long)(0xfff / n) << 48) + sid;
		for (int i = 0; i < n; i++)
			getOrAddList(index1, s.charAt(i)).add(v);
		for (int i = 1, j = s.charAt(0); i < n; i++)
			getOrAddList(index2, j = (j << 16) + s.charAt(i)).add(v);
		if (n >= 3) {
			var k = ((long)s.charAt(0) << 16) + s.charAt(1);
			for (int i = 2; i < n; i++)
				getOrAddList(index3, k = ((k << 16) + s.charAt(i)) & 0xffff_ffff_ffffL).add(v);
			if (n >= 4) {
				k = ((long)s.charAt(0) << 32) + ((long)s.charAt(1) << 16) + s.charAt(2);
				for (int i = 3; i < n; i++)
					getOrAddList(index4, k = (k << 16) + s.charAt(i)).add(v);
			}
		}
		return true;
	}

	private static LongList getOrAddList(IntHashMap<LongList> index, int key) {
		var list = index.get(key);
		if (list == null) {
			list = new LongList();
			index.put(key, list);
		}
		return list;
	}

	private static LongList getOrAddList(LongHashMap<LongList> index, long key) {
		var list = index.get(key);
		if (list == null) {
			list = new LongList();
			index.put(key, list);
		}
		return list;
	}

	// 修改,需要加写锁
	public boolean remove(final String s) {
		final var obj = strSet.remove(s);
		if (obj == null)
			return false;
		final long sid = obj;
		strMap.remove(sid);
		final int n = s.length();
		final var v = ((long)(0xfff / n) << 48) + sid;
		for (int i = 0; i < n; i++) {
			final var k = s.charAt(i);
			final var list = index1.get(k);
			if (list == null)
				throw new IllegalStateException("Missing index1 list for char key: " + (int)k);
			list.removeAndExchangeLast(list.indexOf(v));
			if (list.isEmpty())
				index1.remove(k);
		}
		for (int i = 1, j = s.charAt(0); i < n; i++) {
			final var list = index2.get(j = (j << 16) + s.charAt(i));
			if (list == null)
				throw new IllegalStateException("Missing index2 list for key: " + j);
			list.removeAndExchangeLast(list.indexOf(v));
			if (list.isEmpty())
				index2.remove(j);
		}
		if (n >= 3) {
			var k = ((long)s.charAt(0) << 16) + s.charAt(1);
			for (int i = 2; i < n; i++) {
				final var list = index3.get(k = ((k << 16) + s.charAt(i)) & 0xffff_ffff_ffffL);
				if (list == null)
					throw new IllegalStateException("Missing index3 list for key: " + k);
				list.removeAndExchangeLast(list.indexOf(v));
				if (list.isEmpty())
					index3.remove(k);
			}
			if (n >= 4) {
				k = ((long)s.charAt(0) << 32) + ((long)s.charAt(1) << 16) + s.charAt(2);
				for (int i = 3; i < n; i++) {
					final var list = index4.get(k = (k << 16) + s.charAt(i));
					if (list == null)
						throw new IllegalStateException("Missing index4 list for key: " + k);
					list.removeAndExchangeLast(list.indexOf(v));
					if (list.isEmpty())
						index4.remove(k);
				}
			}
		}
		return true;
	}

	// 只读,可加读锁
	public int search(final String s, final String [] res) {
		final int max = res.length;
		final int n = s.length();
		if (n == 0) // 空串不参与索引合并，后面 0x1_0000_0000L / n 会除零
			return 0;
		final var m = new LongHashMap<OutLong>();
		if (n >= 4) {
			var k = ((long)s.charAt(0) << 32) + ((long)s.charAt(1) << 16) + s.charAt(2);
			for (int i = 3; i < n; i++)
				merge(m, index4.get(k = (k << 16) + s.charAt(i)), 16);
		}
		if (n >= 3 && m.size() < max) {
			var k = ((long)s.charAt(0) << 16) + s.charAt(1);
			for (int i = 2; i < n; i++)
				merge(m, index3.get(k = ((k << 16) + s.charAt(i)) & 0xffff_ffff_ffffL), 9);
		}
		if (n >= 2 && m.size() < max) {
			for (int i = 1, j = s.charAt(0); i < n; i++)
				merge(m, index2.get(j = (j << 16) + s.charAt(i)), 4);
		}
		if (/*n >= 1 && */m.size() < max) {
			for (int i = 0; i < n; i++)
				merge(m, index1.get(s.charAt(i)), 1);
		}
		int i = 0, e = m.size();
		final var f = 0x1_0000_0000L / n;
		final var is = new long[e];
		for (final var it = m.iterator(); it.moveToNext(); ) {
			var score = it.value();
			if (score == null)
				throw new IllegalStateException("Missing fuzzy-search score for id: " + it.key());
			is[i++] = ((it.key() & 0xffff_ffff_ffffL) + (Math.min((score.value * f) >>> 32, 0xffff) << 48)) ^ Long.MIN_VALUE;
		}
		// 翻转符号位将无符号 packed(score16+sid48) 映射到有符号 long 排序
		Arrays.sort(is);
		for (i = 0; i < max && --e >= 0; i++) {
			final var v = is[e] ^ Long.MIN_VALUE;
			final var id = v & 0xffff_ffff_ffffL;
			final var str = strMap.get(id);
			if (str == null)
				throw new IllegalStateException("Missing string for id: " + id);
			res[i] = str;
			if (DEBUG)
				System.out.format("%5d %s\n", v >>> 48, res[i]);
		}
		return i;
	}

	private static void merge(final LongHashMap<OutLong> m, final @Nullable LongList list, final int f) {
		if (list != null) {
			for (int i = 0, n = list.size(); i < n; i++) {
				final var k = list.get(i);
				var score = m.get(k);
				if (score == null) {
					score = new OutLong();
					m.put(k, score);
				}
				score.value += (long)(int)(k >>> 48) * f;
			}
		}
	}

	@SuppressWarnings("SpellCheckingInspection")
	public static void main(final String[] args) throws Exception {
		final var sfs = new StringFuzzySearch();
		sfs.add("abc");
		sfs.add("abcdef");
		sfs.add("abcabc");
		sfs.add("bcd");
		sfs.add("a");
		System.out.println(sfs.search("abc", new String[5]));
		System.out.println("--------");
		System.out.println(sfs.search("def", new String[5]));
/*
		// 测试了一套网名库,813026条,9.75M(UTF-8编码,\n换行,中英文混合,中文较多)
		// 加载时长2.2秒(i7-8700),占JVM堆540M左右,预热后搜索一条不到0.1毫秒
		var t0 = System.nanoTime();
		for (var line : Files.readAllLines(java.nio.file.Path.of("names.txt"), StandardCharsets.UTF_8))
			sfs.add(line);
		t0 = System.nanoTime() - t0;
		System.gc();
		for (int i = 0; i < 1000; i++) {
			System.out.println("加载时间: " + t0 / 1_000_000 + "毫秒, 条目数: " + sfs.size());
			var t = System.nanoTime();
			System.out.println("搜索: zeze");
			System.out.println("结果:");
			sfs.search("zeze", new String[5]);
			System.out.println("搜索时长: " + (System.nanoTime() - t) + "纳秒");
			System.out.println("--------");
			t = System.nanoTime();
			System.out.println("搜索: 菠萝小王子");
			sfs.search("菠萝小王子", new String[5]);
			System.out.println("搜索时长: " + (System.nanoTime() - t) + "纳秒");
			System.out.println("--------");
			t = System.nanoTime();
			System.out.println("搜索: 天下第一网名");
			sfs.search("天下第一网名", new String[5]);
			System.out.println("搜索时长: " + (System.nanoTime() - t) + "纳秒");
			System.out.println("--------");
		}
		System.in.read();
*/
	}
}
