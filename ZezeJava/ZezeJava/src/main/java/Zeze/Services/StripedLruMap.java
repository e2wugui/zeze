package Zeze.Services;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.PriorityQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.ToLongFunction;
import org.jspecify.annotations.Nullable;

/**
 * 64 分片无全局锁近似 LRU 映射：
 * <ul>
 *     <li>热路径命中仅做一次分片 CHM 读与调用方条目上的粗粒度 tick 写，无全局锁、无双份节点内存；</li>
 *     <li>容量计数通过 {@link LongAdder} 精确维护（插入 +1、删除 -1），避免扫描全部 CHM；</li>
 *     <li>冷条目选取采用分片轮询 + 小顶/大顶堆保留最久未访问的 top-K 候选，避免全量排序。</li>
 * </ul>
 */
final class StripedLruMap<K, V> {
	static final int STRIPE_COUNT = 64;
	private static final int STRIPE_MASK = STRIPE_COUNT - 1;

	private final ConcurrentHashMap<K, V>[] stripes;
	private final LongAdder count = new LongAdder();
	private final AtomicLong tickGenerator = new AtomicLong(1L);

	@SuppressWarnings("unchecked")
	StripedLruMap(int initialCapacity) {
		int perStripe = Math.max(16, Math.min(1024, (initialCapacity + STRIPE_MASK) / STRIPE_COUNT));
		stripes = (ConcurrentHashMap<K, V>[])new ConcurrentHashMap<?, ?>[STRIPE_COUNT];
		for (int i = 0; i < STRIPE_COUNT; i++)
			stripes[i] = new ConcurrentHashMap<>(perStripe);
	}

	private static int stripeIndex(Object key) {
		int h = key.hashCode();
		h ^= (h >>> 16);
		return h & STRIPE_MASK;
	}

	long currentTick() {
		return tickGenerator.get();
	}

	long advanceTick() {
		return tickGenerator.incrementAndGet();
	}

	int size() {
		long s = count.sum();
		return s <= 0L ? 0 : (s > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int)s);
	}

	@Nullable V get(K key) {
		return stripes[stripeIndex(key)].get(key);
	}

	V getOrCreate(K key, Function<K, V> factory) {
		var map = stripes[stripeIndex(key)];
		var existing = map.get(key);
		if (existing != null)
			return existing;
		boolean[] created = new boolean[1];
		var result = map.computeIfAbsent(key, k -> {
			created[0] = true;
			return factory.apply(k);
		});
		if (created[0])
			count.increment();
		return result;
	}

	/** 仅当 key 不存在时插入 value；插入成功返回 true，已存在返回 false。 */
	boolean putIfAbsent(K key, V value) {
		var map = stripes[stripeIndex(key)];
		if (map.putIfAbsent(key, value) == null) {
			count.increment();
			return true;
		}
		return false;
	}

	boolean remove(K key, V expected) {
		var map = stripes[stripeIndex(key)];
		if (map.remove(key, expected)) {
			count.decrement();
			return true;
		}
		return false;
	}

	private record TickSnapshot<V>(V value, long tick) {
	}

	/**
	 * 从 {@code startStripe} 起轮询分片，最多检查 {@code maxScanEntries} 个满足 {@code filter} 的候选条目，
	 * 使用快照 tick 比较挑出最久未访问（tick 最小）的不超过 {@code targetCount} 个条目，
	 * 按最冷在前顺序写入 {@code out}。
	 *
	 * @return 下次轮询建议起始分片号
	 */
	int collectColdestCandidates(int startStripe, int targetCount, int maxScanEntries,
								 Predicate<V> filter, ToLongFunction<V> tickGetter, ArrayList<V> out) {
		if (targetCount <= 0 || maxScanEntries <= 0)
			return startStripe;
		// 大顶堆：堆顶是当前保留集合中快照 tick 最大（最新）的条目；不可变快照避免并发更新破坏堆序。
		var heap = new PriorityQueue<TickSnapshot<V>>(targetCount + 1,
				Comparator.<TickSnapshot<V>>comparingLong(TickSnapshot::tick).reversed());
		int scanned = 0;
		int totalVisited = 0;
		int maxTotalVisits = Math.max(maxScanEntries * 8, 2048);
		int nextStripe = startStripe & STRIPE_MASK;
		for (int i = 0; i < STRIPE_COUNT && scanned < maxScanEntries && totalVisited < maxTotalVisits; i++) {
			int idx = (startStripe + i) & STRIPE_MASK;
			nextStripe = (idx + 1) & STRIPE_MASK;
			var map = stripes[idx];
			if (map.isEmpty())
				continue;
			for (var v : map.values()) {
				if (++totalVisited > maxTotalVisits)
					break;
				if (!filter.test(v))
					continue;
				if (++scanned > maxScanEntries)
					break;
				long tick = tickGetter.applyAsLong(v);
				if (heap.size() < targetCount) {
					heap.offer(new TickSnapshot<>(v, tick));
				} else {
					var newestInHeap = heap.peek();
					if (newestInHeap != null && tick < newestInHeap.tick()) {
						heap.poll();
						heap.offer(new TickSnapshot<>(v, tick));
					}
				}
			}
		}
		int n = heap.size();
		if (n == 0)
			return nextStripe;
		var sorted = new ArrayList<TickSnapshot<V>>(n);
		while (!heap.isEmpty())
			sorted.add(heap.poll());
		out.ensureCapacity(out.size() + n);
		// 逆序输出，使最冷（tick 最小）的条目排在前面优先被驱逐。
		for (int i = n - 1; i >= 0; i--)
			out.add(sorted.get(i).value());
		return nextStripe;
	}
}
