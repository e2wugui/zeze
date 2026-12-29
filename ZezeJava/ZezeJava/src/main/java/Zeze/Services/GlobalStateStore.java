package Zeze.Services;

import Zeze.Net.Binary;
import org.jspecify.annotations.Nullable;

/**
 * 异步 GCM 全局锁表存储抽象：隔离热路径并发协议与底层内存/LRU+RocksDB 溢写实现。
 */
interface GlobalStateStore extends AutoCloseable {
	/** 命中返回现有 CacheState 并刷新 LRU 热度；未命中原子创建新条目（必要时置 IO_LOADING）。 */
	GlobalCacheManagerAsyncServer.CacheState getOrCreate(Binary key);

	/** 仅查询当前驻留在内存中的条目（不触发磁盘读）。 */
	GlobalCacheManagerAsyncServer.@Nullable CacheState getIfPresent(Binary key);

	/** 仅当当前映射仍指向 expected 时从内存移除。 */
	boolean remove(Binary key, GlobalCacheManagerAsyncServer.CacheState expected);

	/** 是否启用了 RocksDB 本地溢写。 */
	boolean isSpillEnabled();

	/** 启动至今是否已向 RocksDB 落过盘（未落盘前冷 miss 可直接跳过磁盘读）。 */
	boolean hasSpilledToDb();

	/** 当前常驻内存的锁条目数。 */
	int memorySize();

	/** 将 IO_LOADING 占位提交到专用存储 I/O 池异步从 RocksDB 加载。 */
	void loadAsync(GlobalCacheManagerAsyncServer.CacheState cs);

	/** 通知后台可能超出内存容量，必要时尽快触发驱逐（非阻塞）。 */
	default void notifyPossibleOverflow() {
	}

	/** 通知有会话已逻辑释放，可供后台按需触发冷库死会话清扫。 */
	default void onSessionRetired() {
	}

	/** 立即执行一次驱逐推进（供测试确定性触发）。 */
	default void triggerEvictNowForTest() {
	}

	/** 立即执行一次死会话冷库清扫（供测试确定性触发）。 */
	default void triggerSweepNowForTest() {
	}

	/** 穿透内存与 RocksDB 查询指定会话对 key 的有效状态（测试观测用）。 */
	int inspectKeyStateForTest(GlobalCacheManagerAsyncServer.CacheHolder holder, Binary key);

	default long getColdLoadCount() {
		return 0L;
	}

	default long getEvictedToDbCount() {
		return 0L;
	}

	default long getEvictedNoIoCount() {
		return 0L;
	}

	default long getSweptDeadDbKeysCount() {
		return 0L;
	}

	@Override
	void close();
}
