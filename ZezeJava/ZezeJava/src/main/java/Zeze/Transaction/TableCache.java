package Zeze.Transaction;

import java.util.ArrayList;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.LongAdder;
import java.util.concurrent.locks.ReentrantLock;
import Zeze.Application;
import Zeze.Util.Factory;
import Zeze.Util.TaskSpec;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.jspecify.annotations.Nullable;
import static Zeze.Services.GlobalCoordinatorConst.StateInvalid;
import static Zeze.Services.GlobalCoordinatorConst.StateRemoved;

/**
 * 表记录分块近似 LRU 缓存：用定时轮换的 ConcurrentHashMap 热点块替代全局链表以提高并发，
 * 直接持有 Record1 避免额外包装层，并负责超容量清理与过期块收缩。
 */
public class TableCache<K extends Comparable<K>, V extends Bean> {
	private static final Zeze.Util.ZezeCounter.LongObserver evictAcquireObserver =
			Zeze.Util.ZezeCounter.instance.getRunTimeObserver("TableCache.evictAcquire");

	private static final Logger logger = LogManager.getLogger(TableCache.class);
	private static final int MAX_NODE_COUNT = 8640; // LRU 节点数上限，超出触发 shrink
	private static final int SHRINK_NODE_COUNT = 8000; // shrink 目标节点数
	private static final int CLEAN_TIME_LIMIT_PERIODS = 3; // 单次 cleanNow 时界（CacheCleanPeriod 的倍数）

	private final TableX<K, V> table;
	private final ConcurrentHashMap<K, Record1<K, V>> dataMap;
	private final ConcurrentLinkedQueue<ConcurrentHashMap<K, Record1<K, V>>> lruQueue = new ConcurrentLinkedQueue<>();
	// 只保护 LRU 登记、轮换和退役。持有时不执行工厂、不取记录锁或 cleanNowLock。
	private final Object lruGate = new Object();
	private volatile ConcurrentHashMap<K, Record1<K, V>> lruHot;
	private @Nullable Future<?> timerNewHot;
	private @Nullable Future<?> timerClean;
	private final LongAdder sizeCounter = new LongAdder();
	private final ReentrantLock cleanNowLock = new ReentrantLock();

	LongAdder getSizeCounter() {
		return sizeCounter;
	}

	public long size() {
		return table.isMemory() ? sizeCounter.sum() : dataMap.size();
	}

	TableCache(Application ignoredApp, TableX<K, V> table) {
		this.table = table;
		dataMap = new ConcurrentHashMap<>(getCacheInitialCapacity());
		newLruHot();
		var newLruHotPeriod = table.getTableConf().getCacheNewLruHotPeriod();
		timerNewHot = TaskSpec.ofAction(this::onTimerNewHot).schedulePeriodNow(newLruHotPeriod, newLruHotPeriod);
		var cleanPeriod = this.table.getTableConf().getCacheCleanPeriod();
		try {
			timerClean = TaskSpec.ofAction(this::cleanNow).schedulePeriodNow(cleanPeriod, cleanPeriod);
		} catch (Throwable e) {
			// 第二个定时器注册失败时取消已注册的 timerNewHot，防止缓存对象泄漏。
			timerNewHot.cancel(false);
			throw e;
		}
	}

	final ConcurrentHashMap<K, Record1<K, V>> getDataMap() {
		return dataMap;
	}

	private int getCacheInitialCapacity() {
		// 31 from c# document
		// 这样写，当配置修改，可以使用的时候马上生效。
		return Math.max(table.getTableConf().getCacheInitialCapacity(), 31);
	}

	public long walkKey(TableWalkKey<K> callback) throws Exception {
		table.assertGlobalLeaseValid();
		long cw = 0;
		for (var k : dataMap.keySet()) {
			table.assertGlobalLeaseValid();
			++cw;
			if (!callback.handle(k))
				return callback.endWalk(cw);
		}
		table.assertGlobalLeaseValid();
		return callback.endWalk(cw);
	}

	private int getLruInitialCapacity() {
		int c = getCacheInitialCapacity();
		return Math.min(c, table.getTableConf().getCacheMaxLruInitialCapacity());
	}

	private void newLruHot() {
		var newLru = new ConcurrentHashMap<K, Record1<K, V>>(getLruInitialCapacity());
		synchronized (lruGate) {
			lruQueue.add(newLru);
			lruHot = newLru;
		}
	}

	/** timerNewHot 周期体：热点块轮换 + lruQueue 收缩。 */
	void onTimerNewHot() {
		if (lruHot.size() > table.getTableConf().getCacheNewAccessHotThreshold())
			newLruHot();
		// 不阻塞定时线程：cleanNow 持锁时跳过，下一拍重试。
		if (cleanNowLock.tryLock()) {
			try {
				tryPollLruQueue();
			} finally {
				cleanNowLock.unlock();
			}
		}
	}

	public final Record1<K, V> getOrAdd(K key, Factory<Record1<K, V>> valueFactory) {
		var result = dataMap.get(key);
		if (result == null)
			result = dataMap.computeIfAbsent(key, k -> {
				var created = valueFactory.create();
				if (created == null)
					throw new IllegalStateException("TableCache valueFactory returned null");
				return created;
			});

		// 首次登记也在工厂返回、主映射发布之后进行，避免写回已退役的热点块。
		if (result.getLruNode() != lruHot) {
			synchronized (lruGate) {
				if (result.getLruNode() != lruHot)
					adjustLru(key, result, lruHot);
			}
		}
		return result;
	}

	private void adjustLru(K key, Record1<K, V> result,
						   ConcurrentHashMap<K, Record1<K, V>> curLruHot) {
		var oldNode = result.getAndSetLruNodeNull();
		if (oldNode != null)
			oldNode.remove(key, result);
		registerLru(key, result, curLruHot);
	}

	// 在 lruGate 内登记。remove 和同键重建可以并发改变主映射，必须按实例校验和摘除。
	private boolean registerLru(K key, Record1<K, V> result,
								ConcurrentHashMap<K, Record1<K, V>> node) {
		while (dataMap.get(key) == result) {
			var prev = node.putIfAbsent(key, result);
			if (prev == null || prev == result) {
				result.setLruNode(node);
				if (dataMap.get(key) == result)
					return true;
				node.remove(key, result);
				return false;
			}
			if (dataMap.get(key) == prev)
				return false;
			node.remove(key, prev);
		}
		return false;
	}

	/**
	 * 内部特殊使用，不调整 Lru。
	 */
	final @Nullable Record1<K, V> get(K key) {
		return dataMap.get(key);
	}

	@SuppressWarnings("ConstantConditions") // poll 在队列被清空时确实允许返回 null。
	private void tryPollLruQueue() {
		if (lruQueue.size() <= MAX_NODE_COUNT)
			return;

		var timeBegin = System.nanoTime();
		int recordCount = 0, nodeCount = 0;
		var polls = new ArrayList<ConcurrentHashMap<K, Record1<K, V>>>(lruQueue.size() - SHRINK_NODE_COUNT);
		while (lruQueue.size() > SHRINK_NODE_COUNT) {
			// 大概，删除超过一天的节点。
			synchronized (lruGate) {
				var node = lruQueue.poll();
				if (node == null)
					break;
				polls.add(node);
			}
			nodeCount++;
		}

		// 把被删除掉的node里面的记录迁移到当前最老(head)的node里面。
		var head = lruQueue.peek();
		assert head != null;
		for (var poll : polls) {
			for (var e : poll.entrySet()) {
				var r = e.getValue();
				synchronized (lruGate) {
					if (r.compareAndSetLruNodeNull(poll) && registerLru(e.getKey(), r, head))
						recordCount++;
				}
			}
		}
		logger.info("({}){}: shrank {} nodes, moved {} records, {} ms, result: {}/{}",
				table.getZeze().getConfig().getServerId(), table.getName(), nodeCount, recordCount,
				(System.nanoTime() - timeBegin) / 1_000_000, lruQueue.size(), MAX_NODE_COUNT);
	}

	public void cleanNow() throws Exception {
		cleanNowLock.lock();
		try {
			var capacity = table.getTableConf().getRealCacheCapacity();
			if (capacity >= 0) {
				var timeBegin = System.nanoTime();
				// 单次清理设时界，避免最老块持续无法驱逐时占满调度池线程，剩余留待下轮。
				var cleanPeriod = table.getTableConf().getCacheCleanPeriod();
				long timeLimitMs = Math.max(cleanPeriod, 1) * (long)CLEAN_TIME_LIMIT_PERIODS;
				long deadline = System.currentTimeMillis() + timeLimitMs;
				int recordCount = 0, nodeCount = 0;
				while (dataMap.size() > capacity && table.getZeze().isStart()) { // 超出容量，循环尝试
					if (System.currentTimeMillis() >= deadline) {
						logger.info("({}){}: cleanNow reach time limit {} ms, cleaned {} records, {} nodes, remain {}/{}, wait next schedule",
								table.getZeze().getConfig().getServerId(), table.getName(),
								timeLimitMs, recordCount, nodeCount, dataMap.size(), capacity);
						break;
					}

					var node = lruQueue.peek();
					if (node == null || node == lruHot) // 热点。不回收。
						break;

					for (var e : node.entrySet()) {
						if (dataMap.get(e.getKey()) != e.getValue()) {
							// 过期残留直接摘除，避免节点永不为空。
							node.remove(e.getKey(), e.getValue());
							continue;
						}
						if (tryRemoveRecord(e))
							recordCount++;
					}
					synchronized (lruGate) {
						if (node.isEmpty()) {
							lruQueue.poll();
							nodeCount++;
							continue;
						}
					}
					logger.info("remain {} records when clean oldest lruNode", node.size());
					// 出现回收不了，一般是批量修改数据，此时启动一次Checkpoint。
					var checkpoint = table.getZeze().getCheckpoint();
					if (checkpoint != null)
						checkpoint.runOnce();
					//noinspection BusyWait
					Thread.sleep(table.getTableConf().getCacheCleanPeriodWhenExceedCapacity());
				}
				if (recordCount > 0 || nodeCount > 0) {
					logger.info("({}){}: cleaned {} records, {} nodes, {} ms, result: {}/{}",
							table.getZeze().getConfig().getServerId(), table.getName(), recordCount, nodeCount,
							(System.nanoTime() - timeBegin) / 1_000_000, dataMap.size(), capacity);
				}
			}
			tryPollLruQueue();
		} finally {
			cleanNowLock.unlock();
		}
	}

	void close() {
		if (timerClean != null) {
			try {
				timerClean.cancel(true);
			} catch (Throwable e) { // logger.error
				logger.error("timerClean.cancel exception:", e);
			}
			timerClean = null;
		}
		if (timerNewHot != null) {
			try {
				timerNewHot.cancel(true);
			} catch (Throwable e) { // logger.error
				logger.error("timerNewHot.cancel exception:", e);
			}
			timerNewHot = null;
		}
	}

	// 调用方须持有 r.fairLock（驱逐路径还持 lockey 写锁与 rrs 锁）；并发读见 StateRemoved 会重走 getOrAdd。
	void remove(K k, Record1<K, V> r) {
		dataMap.remove(k, r);
		r.setState(StateRemoved);
		// 即使 r 已非当前映射，也须按 (k, r) 摘除旧 LRU 条目。
		var oldNode = r.getLruNode();
		if (oldNode != null)
			oldNode.remove(k, r);
	}

	private boolean tryRemoveRecordUnderLock(Map.Entry<K, Record1<K, V>> p) {
		var record = p.getValue();
		// 冷块扫描到取锁之间可能已换成同键新记录。GlobalCoordinator 按键释放，必须先核对实例。
		if (dataMap.get(p.getKey()) != record || record.getState() == StateRemoved)
			return false;
		if (record.getDirty())
			return false;

		if (table.isMemory()) {
			// 内存表驱逐只回收缓存驻留，本地 Storage 和逻辑条目计数保持原值。
			remove(p.getKey(), record);
			return true;
		}

		if (record.isFreshAcquire())
			return false;

		int prevState = record.getState();
		if (prevState != StateInvalid) {
			record.setState(StateInvalid); // 先改本地状态，避免 VerifyGlobalRecordState 误报
			// 记录已确认干净并置为 StateInvalid 且即将摘除，必须在发 Acquire(StateInvalid) 网络 RPC 之前就移出 modifyKeys，
			// 防止服务端释放后立即切主时，本端 RECLAIM 上报陈旧 Modify 键与新持有者冲突误触发 SessionRevoked。
			if (prevState == Zeze.Services.GlobalCoordinatorConst.StateModify) {
				var ga = table.getZeze().getGlobalAgent();
				if (ga != null)
					ga.onModifyReleased(table.encodeGlobalKey(p.getKey()));
			}
			try {
				// sync/raft 版 GlobalServer 需同步等待以保证 lockey 顺序，此处记录同步 acquire 耗时。
				var evictBegin = Zeze.Util.ZezeCounter.ENABLE ? System.nanoTime() : 0;
				record.acquire(StateInvalid, false, false);
				if (evictBegin != 0)
					evictAcquireObserver.observe(System.nanoTime() - evictBegin);
			} catch (Application.LeaseHaltedError halted) {
				throw halted;
			} catch (Throwable e) { // logger.error
				logger.debug("Acquire({}:{}) exception:", record.getTable().getName(), record.getObjectKey(), e);
				// 服务端可能已置 StateInvalid，本地保持 Invalid 保证安全。
			}
		}

		remove(p.getKey(), record);
		return true;
	}

	private boolean tryRemoveRecord(Map.Entry<K, Record1<K, V>> p) {
		// lockey 第一优先，和事务并发。
		final TableKey tkey = new TableKey(table.getId(), p.getKey());
		final Locks locks = table.getZeze().getLocks();
		final Lockey lockey = locks.get(tkey);
		if (!lockey.tryEnterWriteLock(0))
			return false;
		try {
			// record.lock 和事务并发。
			if (!p.getValue().tryEnterFairLockWhenIdle())
				return false;
			try {
				// rrs.lock
				var rrs = p.getValue().getRelativeRecordSet();
				if (!rrs.tryLockWhenIdle())
					return false;
				try {
					if (rrs.getMergeTo() != null)
						return false; // 刚刚被合并或者删除（flushed）的记录认为是活跃的，不删除。

					if (rrs.getRecordSet() != null && rrs.getRecordSet().size() > 1)
						return false; // 只包含自己的时候才可以删除，多个记录关联起来时不删除。

					return tryRemoveRecordUnderLock(p);
				} finally {
					rrs.unlock();
				}
			} finally {
				p.getValue().exitFairLock();
			}
		} finally {
			lockey.exitWriteLock();
		}
	}
}
