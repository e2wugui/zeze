package Zeze.Util;

import static java.util.Objects.requireNonNull;

import org.jspecify.annotations.Nullable;

import harness.Fast;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.ArrayList;
import java.util.SplittableRandom;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import Zeze.Util.ConcurrentLruLike;
import Zeze.Util.Task;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

@Fast
public class TestConcurrentLruLike {
	private static final int MAX_NODES = 8640;
	private static final int SHRINK_TO = 8000;
	private @Nullable ConcurrentLruLike<?, ?> active;

	@org.junit.jupiter.api.AfterEach
	public void stopMaintenance() {
		if (active != null)
			active.close();
	}

	@org.junit.jupiter.api.BeforeEach
	public void before() {
		Task.tryInitThreadPool();
	}

	@Test
	public void testRemoveIfValueMatches() throws Exception {
		// period 调大，避免测试期间 lruHot 轮换/clean 干扰反射检查
		var lru = new ConcurrentLruLike<String, Object>("testRemoveIfValueMatches", 100, null, 600_000, 600_000, 16);
		active = lru;
		var v1 = new Object();
		Assertions.assertSame(v1, lru.getOrAdd("k", () -> v1));

		// 值不匹配：不删
		Assertions.assertFalse(lru.remove("k", new Object()));
		Assertions.assertSame(v1, lru.get("k"));

		// key 不存在：不删
		Assertions.assertFalse(lru.remove("absent", v1));

		// 值匹配：删除成功，dataMap 与 lru 记录同步清理
		Assertions.assertTrue(lru.remove("k", v1));
		Assertions.assertNull(lru.get("k"));
		Assertions.assertFalse(lruHotContains(lru, "k"));

		// 已删除后再条件删除返回 false
		Assertions.assertFalse(lru.remove("k", v1));

		// 竞态场景：删除后同 key 已重建新值，按旧值条件删除不得误删新映射
		var v2 = new Object();
		Assertions.assertSame(v2, lru.getOrAdd("k", () -> v2));
		Assertions.assertFalse(lru.remove("k", v1));
		Assertions.assertSame(v2, lru.get("k"));
		Assertions.assertTrue(lru.remove("k", v2));
		Assertions.assertNull(lru.get("k"));
		Assertions.assertFalse(lruHotContains(lru, "k"));

		// 普通 remove(key) 行为不变：删除并清 lru 记录
		var v3 = new Object();
		Assertions.assertSame(v3, lru.getOrAdd("k2", () -> v3));
		Assertions.assertSame(v3, lru.remove("k2"));
		Assertions.assertNull(lru.get("k2"));
		Assertions.assertFalse(lruHotContains(lru, "k2"));
	}

	@SuppressWarnings("unchecked")
	private static boolean lruHotContains(ConcurrentLruLike<?, ?> lru, Object key) throws Exception {
		var f = ConcurrentLruLike.class.getDeclaredField("lruHot");
		f.setAccessible(true);
		return ((Map<Object, ?>)f.get(lru)).containsKey(key);
	}

	@Test
	public void testCleanNowNotStuckOnBusyOldestNode() throws Exception {
		// 最老node的回调恒失败（模拟TaskOneByOneByKeyLru的队列忙/残留队列），新node的key可删。
		// 修复前：cleanNow只盯最老node，warn+sleep忙等无限循环，后面的可删条目永远轮不到，且调度线程被占死。
		var ref = new AtomicReference<@Nullable ConcurrentLruLike<String, Object>>();
		// period调大，避免测试期间后台newLruHot轮换/clean干扰；多代node由反射显式创建。
		var lru = new ConcurrentLruLike<String, Object>("testCleanNowNotStuck", 2,
				(k, v) -> !k.startsWith("busy") && requireNonNull(ref.get()).remove(k) != null,
				600_000, 600_000, 16);
		active = lru;
		ref.set(lru);

		// 老node：全部删不掉
		lru.getOrAdd("busy1", Object::new);
		lru.getOrAdd("busy2", Object::new);
		LruTestActions.invokeNewLruHot(lru);
		// 新node：可删条目，总量5 > capacity 2
		lru.getOrAdd("e1", Object::new);
		lru.getOrAdd("e2", Object::new);
		lru.getOrAdd("e3", Object::new);
		LruTestActions.invokeNewLruHot(lru); // 再换一代hot，保证最老的busy node不是hot

		var cleaner = new FutureTask<Void>(() -> {
			LruTestActions.invokeCleanNow(lru);
			return null;
		});
		Thread.ofPlatform().daemon().name("testCleanNowNotStuck-cleaner").start(cleaner);
		cleaner.get(3, TimeUnit.SECONDS);

		// busy条目保留（回调失败），可删条目被驱逐，总量降回capacity以内
		Assertions.assertNotNull(lru.get("busy1"));
		Assertions.assertNotNull(lru.get("busy2"));
		Assertions.assertNull(lru.get("e1"));
		Assertions.assertNull(lru.get("e2"));
		Assertions.assertNull(lru.get("e3"));
	}

	/**
	 * FND3-09 回归：get/getOrAdd 与 remove 的 check-then-act 竞态。
	 * 迟到的 adjustLru（携带并发remove完成后的过期引用，仅剩陈旧的lruNode字段）
	 * 不得把死条目登记进热点节点——否则死条目永久滞留节点，节点永不为空，
	 * cleanNow 对它反复回调/warn。
	 */
	@Test
	public void testAdjustLruNotRegisterDeadItem() throws Exception {
		// period 调大，避免测试期间 lruHot 轮换/clean 干扰
		var lru = new ConcurrentLruLike<String, Object>("testAdjustLruDead", 100, null, 600_000, 600_000, 16);
		active = lru;
		var v = new Object();
		Assertions.assertSame(v, lru.getOrAdd("k", () -> v));
		var hot0 = lruHotOf(lru);
		LruTestActions.invokeNewLruHot(lru);
		var hot1 = lruHotOf(lru);

		// 模拟并发remove完整完成后的状态：dataMap删除+节点摘除，仅剩item.lruNode陈旧字段。
		// get已在remove前读到该条目，随后执行的就是下面这个"迟到"的adjustLru。
		var item = dataMapOf(lru).remove("k");
		hot0.remove("k", item);
		Assertions.assertNull(lru.get("k"));
		invokeAdjustLru(lru, "k", item);

		Assertions.assertNull(hot1.get("k"), "死条目不得登记进热点节点");
	}

	/**
	 * FND3-09 对偶分支回归：迁移撞上热点内同key的过期占坑登记时，
	 * 必须摘除占坑者并完成登记；直接放弃会让活条目永久脱离所有节点（lruNode停留null），
	 * 容量驱逐对它永久失效。
	 */
	@Test
	public void testAdjustLruEvictStaleOccupant() throws Exception {
		var lru = new ConcurrentLruLike<String, Object>("testAdjustLruStaleOccupant", 100, null, 600_000, 600_000, 16);
		active = lru;
		var v = new Object();
		Assertions.assertSame(v, lru.getOrAdd("k", () -> v));
		var hot0 = lruHotOf(lru);
		LruTestActions.invokeNewLruHot(lru);
		var hot1 = lruHotOf(lru);

		// 占坑的过期条目（dataMap无此映射）
		var stale = newLruItem(new Object(), hot1);
		hot1.put("k", stale);

		var item = dataMapOf(lru).get("k");
		invokeAdjustLru(lru, "k", item);

		Assertions.assertSame(item, hot1.get("k"), "活条目必须完成登记（否则永久脱离LRU）");
	}

	/** FND3-09：cleanNow（无回调路径）必须摘除节点内的过期登记，否则节点永不为空。 */
	@Test
	public void testCleanNowRemovesStaleEntry() throws Exception {
		var lru = new ConcurrentLruLike<String, Object>("testCleanStale", 2, null, 600_000, 600_000, 16);
		active = lru;
		var hot0 = lruHotOf(lru);
		// 过期登记滞留在最老节点（dataMap无此映射）
		hot0.put("ghost", newLruItem(new Object(), hot0));
		LruTestActions.invokeNewLruHot(lru); // hot1
		// 活条目超容量（2>capacity），驱动cleanNow处理老节点
		lru.getOrAdd("a", Object::new);
		lru.getOrAdd("b", Object::new);
		lru.getOrAdd("c", Object::new);
		LruTestActions.invokeCleanNow(lru);

		Assertions.assertFalse(hot0.containsKey("ghost"), "过期登记必须被摘除");
		// 活条目都在当前热点，不应被驱逐
		Assertions.assertNotNull(lru.get("a"));
		Assertions.assertNotNull(lru.get("b"));
		Assertions.assertNotNull(lru.get("c"));
	}

	/** FND3-09：cleanNow（回调路径）对过期登记不得执行回调，直接摘除。 */
	@Test
	public void testCleanNowNotCallbackOnStaleEntry() throws Exception {
		var ref = new AtomicReference<@Nullable ConcurrentLruLike<String, Object>>();
		var calledKeys = ConcurrentHashMap.newKeySet();
		var lru = new ConcurrentLruLike<String, Object>("testCleanStaleCb", 2, (k, v) -> {
			calledKeys.add(k);
			return requireNonNull(ref.get()).remove(k) != null;
		}, 600_000, 600_000, 16);
		active = lru;
		ref.set(lru);
		var hot0 = lruHotOf(lru);
		hot0.put("ghost", newLruItem(new Object(), hot0));
		LruTestActions.invokeNewLruHot(lru); // hot1
		lru.getOrAdd("a", Object::new);
		lru.getOrAdd("b", Object::new);
		lru.getOrAdd("c", Object::new);
		LruTestActions.invokeNewLruHot(lru); // hot2：hot1成为可清理的普通节点

		LruTestActions.invokeCleanNow(lru);

		Assertions.assertFalse(calledKeys.contains("ghost"), "不得对死值执行回调");
		Assertions.assertFalse(hot0.containsKey("ghost"), "过期登记必须被摘除");
		Assertions.assertTrue(calledKeys.contains("a"), "活条目正常走回调驱逐");
	}

	/** FND3-09：shrink迁移不得把死条目搬进队头节点（应随被poll的节点一起废弃）。 */
	@Test
	public void testTryPollLruQueueNotMigrateDeadEntry() throws Exception {
		var lru = new ConcurrentLruLike<String, Object>("testShrinkNotMigrateDead", 100, null, 600_000, 600_000, 16);
		active = lru;
		var liveV = new Object();
		Assertions.assertSame(liveV, lru.getOrAdd("live", () -> liveV));
		var hot0 = lruHotOf(lru);
		// 死条目滞留在hot0（dataMap无此映射），lruNode字段指向hot0
		hot0.put("dead", newLruItem(new Object(), hot0));

		// 节点数超过MAX_NODE_COUNT(8640)触发shrink
		int count = MAX_NODES + 1 - lruQueueOf(lru).size();
		for (int i = 0; i < count; i++)
			LruTestActions.invokeNewLruHot(lru);
		Assertions.assertEquals(MAX_NODES + 1, lruQueueOf(lru).size());
		invokeTryPollLruQueue(lru);

		var head = lruQueueOf(lru).peek();
		Assertions.assertSame(dataMapOf(lru).get("live"), requireNonNull(head).get("live"), "活条目应迁移到队头");
		Assertions.assertNull(head.get("dead"), "死条目不得迁移进队头");
	}

	/**
	 * FND3-09 并发压力回归：多线程 get/getOrAdd/remove（含按值删除）+ 超容量驱逐
	 * （cleanNow自身的remove就会与并发get对撞，是幽灵条目的常规制造者）。
	 * 结束后清空全部活条目，所有节点必须完全排空：残留即竞态漏掉的死条目。
	 */
	@Test
	public void testConcurrentGetRemoveNoResidue() throws Exception {
		var lru = new ConcurrentLruLike<String, Object>("testStressNoResidue", 8, null, 50, 100, 16);
		active = lru;
		var keys = new String[64];
		for (var i = 0; i < keys.length; i++)
			keys[i] = "k" + i;
		var start = new CyclicBarrier(8);
		var workers = new ArrayList<FutureTask<Void>>();
		for (int t = 0; t < 8; t++) {
			var rnd = new SplittableRandom(1234 + t);
			var worker = new FutureTask<Void>(() -> {
				start.await(5, TimeUnit.SECONDS);
				long begin = System.nanoTime();
				while (System.nanoTime() - begin < TimeUnit.MILLISECONDS.toNanos(1500)) {
					var k = keys[rnd.nextInt(keys.length)];
					switch (rnd.nextInt(4)) {
					case 0 -> lru.get(k);
					case 1 -> lru.getOrAdd(k, Object::new);
					case 2 -> lru.remove(k);
					default -> {
						var v = lru.get(k);
						if (v != null)
							lru.remove(k, v);
					}
					}
				}
				return null;
			});
			workers.add(worker);
			Thread.ofPlatform().daemon().name("testStressNoResidue-" + t).start(worker);
		}
		for (var worker : workers)
			worker.get(10, TimeUnit.SECONDS);

		// 清空所有活条目后，节点内不得有任何残留登记（允许短暂等待消化瞬态）
		for (var k : keys)
			lru.remove(k);
		var deadline = System.currentTimeMillis() + 5000;
		int residue;
		do {
			residue = 0;
			for (var node : lruQueueOf(lru))
				residue += node.size();
			if (residue > 0)
				Thread.sleep(100);
		} while (residue > 0 && System.currentTimeMillis() < deadline);
		Assertions.assertEquals(0, residue, "并发get/remove后节点不得有残留登记（幽灵条目）");
	}

	/**
	 * FND3-09 加固回归：get取得旧item后，remove与getOrAdd已经删除并重建同key，
	 * 迟到的adjust不得摘掉新活item的登记。登记如今在锁内读取当前hot，
	 * 不再注入旧的目标node；除了保留新值，还检验新映射仍受轮转后的容量驱逐管理。
	 */
	@Test
	public void testAdjustLruNotEvictLiveOccupant() throws Exception {
		// period 调大，避免测试期间 lruHot 轮换/clean 干扰
		var lru = new ConcurrentLruLike<String, Object>("testAdjNotEvictLive", 100, null, 600_000, 600_000, 16);
		try {
			var v1 = new Object();
			Assertions.assertSame(v1, lru.getOrAdd("k", () -> v1));
			var hot0 = lruHotOf(lru);
			var itemA = dataMapOf(lru).get("k"); // get在并发remove前取得的引用，延迟到重建后才adjust。
			LruTestActions.invokeNewLruHot(lru);
			var hot1 = lruHotOf(lru);
			Assertions.assertSame(v1, lru.remove("k"));
			var v2 = new Object();
			Assertions.assertSame(v2, lru.getOrAdd("k", () -> v2));
			var itemC = dataMapOf(lru).get("k");
			invokeAdjustLru(lru, "k", itemA);

			Assertions.assertNull(hot0.get("k"), "旧节点条目已由真实remove摘除");
			Assertions.assertSame(v2, lru.get("k", false));
			Assertions.assertSame(itemC, hot1.get("k"), "迟到旧引用不得摘掉新活条目的登记");
			Assertions.assertNotSame(itemA, hot1.get("k"), "死条目不得完成登记");

			// 新值从热点轮转为普通节点后，必须仍可驱逐；extra留在新热点，维持容量压力。
			LruTestActions.invokeNewLruHot(lru);
			var extra = new Object();
			lru.getOrAdd("extra", () -> extra);
			lru.setCapacity(1);
			LruTestActions.invokeCleanNow(lru);
			Assertions.assertNull(lru.get("k", false), "保留下来的新值仍须受容量驱逐管理");
			Assertions.assertSame(extra, lru.get("extra", false));
		} finally {
			lru.close();
		}
	}

	/**
	 * FND3-09 加固回归：shrink 迁移的占坑协议与 adjustLru 一致。
	 * 当前结构下重建只登记进当前热点、必新于 head，活占坑按证不可达；
	 * 本用例直接构造该状态钉住防御分支：占坑的活条目登记不得被盲摘。
	 */
	@Test
	@SuppressWarnings("unchecked")
	public void testTryPollLruQueueNotEvictLiveOccupant() throws Exception {
		var lru = new ConcurrentLruLike<String, Object>("testShrinkNotEvictLive", 100, null, 600_000, 600_000, 16);
		active = lru;
		var dataMap = dataMapOf(lru);
		var queue = lruQueueOf(lru);
		queue.clear();

		// 迁移方 r：活映射，登记在被 poll 的节点里
		var pollNode = new ConcurrentHashMap<String, Object>();
		var r = newLruItem(new Object(), pollNode);
		pollNode.put("k", r);
		dataMap.put("k", r);

		var rigged = new InterleavingHot();
		rigged.interleave = () -> {
			try {
				dataMap.remove("k", r);
				var itemC = newLruItem(new Object(), rigged);
				dataMap.put("k", itemC);
				rigged.put("k", itemC);
			} catch (Exception e) {
				throw new RuntimeException(e);
			}
		};

		// 队列构型（MAX_NODE_COUNT=8640, SHRINK_NODE_COUNT=8000）：
		// pollNode + 640 空节点将被 poll；rigged 位于 poll 边界（poll 后成为 peek），再补足 7999 个占位
		queue.add(pollNode);
		for (var i = 0; i < MAX_NODES - SHRINK_TO; i++)
			queue.add(new ConcurrentHashMap<String, Object>());
		queue.add((ConcurrentHashMap<String, Object>)(ConcurrentHashMap<?, ?>)rigged);
		for (var i = 0; i < SHRINK_TO - 1; i++)
			queue.add(new ConcurrentHashMap<String, Object>());

		invokeTryPollLruQueue(lru);

		Assertions.assertSame(rigged, (ConcurrentHashMap<?, ?>)queue.peek());
		Assertions.assertSame(dataMap.get("k"), rigged.get("k"), "占坑的活条目登记不得被误摘");
		Assertions.assertNotSame(r, rigged.get("k"), "被取代的条目不得迁移进队头");
	}

	@Test
	public void sparseHotEntriesAreEvictedAfterCapacityReduction() throws Exception {
		var lru = new ConcurrentLruLike<String, Object>("shrinking", 100, null, 20, 40, 1024);
		active = lru;
		var removed = new CountDownLatch(1);
		lru.setTryRemoveCallback((key, value) -> {
			if (!lru.remove(key, value))
				return false;
			removed.countDown();
			return true;
		});
		for (int i = 0; i < 3; i++)
			lru.getOrAdd("k" + i, Object::new);
		lru.setCapacity(2);
		Assertions.assertTrue(removed.await(5, TimeUnit.SECONDS), "降容后应自动轮转稀疏热点并驱逐");
		Assertions.assertTrue(lru.walkKey(key -> true) <= 2);
	}

	@Test
	public void testSmallCapacityWithLargeInitialCapacityStillRotatesAndEvicts() throws Exception {
		// capacity=2 而 initialCapacity=1024（lruInitialCapacity=204，原轮转门槛 102）：
		// 超容时热点必须自动轮转以便 cleanNow 驱逐旧项，而不是永久滞留在 lruHot。
		var lru = new ConcurrentLruLike<String, Object>("smallCap", 2, null, 20, 40, 1024);
		try {
			lru.getOrAdd("k1", Object::new);
			lru.getOrAdd("k2", Object::new);
			lru.getOrAdd("k3", Object::new);
			var deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
			while (lru.walkKey(key -> true) > 2 && System.nanoTime() < deadline)
				Thread.sleep(20);
			Assertions.assertTrue(lru.walkKey(key -> true) <= 2, "超容后热点应自动轮转并驱逐至容量以内");
		} finally {
			lru.close();
		}
	}

	/** rigged 热点节点：首次 putIfAbsent 前执行 interleave，在挂起点注入并发交错。 */
	@SuppressWarnings("serial")
	private static final class InterleavingHot extends ConcurrentHashMap<Object, Object> {
		private static final long serialVersionUID = 1L;
		private volatile boolean armed = true;
		private volatile @Nullable Runnable interleave;

		@Override
		public @Nullable Object putIfAbsent(Object key, Object value) {
			if (armed) {
				armed = false;
				requireNonNull(interleave).run();
			}
			return super.putIfAbsent(key, value);
		}
	}

	@SuppressWarnings("unchecked")
	private static ConcurrentHashMap<String, Object> dataMapOf(ConcurrentLruLike<?, ?> lru) throws Exception {
		var f = ConcurrentLruLike.class.getDeclaredField("dataMap");
		f.setAccessible(true);
		return (ConcurrentHashMap<String, Object>)f.get(lru);
	}

	@SuppressWarnings("unchecked")
	static ConcurrentHashMap<String, Object> lruHotOf(ConcurrentLruLike<?, ?> lru) throws Exception {
		var f = ConcurrentLruLike.class.getDeclaredField("lruHot");
		f.setAccessible(true);
		return (ConcurrentHashMap<String, Object>)f.get(lru);
	}

	@SuppressWarnings("unchecked")
	private static ConcurrentLinkedQueue<ConcurrentHashMap<String, Object>> lruQueueOf(ConcurrentLruLike<?, ?> lru)
			throws Exception {
		var f = ConcurrentLruLike.class.getDeclaredField("lruQueue");
		f.setAccessible(true);
		return (ConcurrentLinkedQueue<ConcurrentHashMap<String, Object>>)f.get(lru);
	}

	private static Object newLruItem(Object value, Object node) throws Exception {
		var c = Class.forName("Zeze.Util.ConcurrentLruLike$LruItem");
		var ctor = c.getDeclaredConstructors()[0];
		ctor.setAccessible(true);
		return ctor.newInstance(value, node);
	}

	private static void invokeAdjustLru(ConcurrentLruLike<?, ?> lru, Object key, Object item)
			throws Exception {
		var m = ConcurrentLruLike.class.getDeclaredMethod("adjustLru", Object.class,
				Class.forName("Zeze.Util.ConcurrentLruLike$LruItem"));
		m.setAccessible(true);
		m.invoke(lru, key, item);
	}

	private static void invokeTryPollLruQueue(ConcurrentLruLike<?, ?> lru) throws Exception {
		var m = ConcurrentLruLike.class.getDeclaredMethod("tryPollLruQueue");
		m.setAccessible(true);
		m.invoke(lru);
	}
}
