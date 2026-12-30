package Zeze.Services;

import Zeze.Config;
import Zeze.Transaction.LeaseFence;
import org.w3c.dom.Element;

/**
 * 全局缓存管理器配置（XML 节点 {@code <GlobalCoordinator .../>}）。
 */
public final class GlobalConfig implements Config.ICustomize {
	// 初始容量改为轻量默认值，按需扩容，避免单机多实例/测试空表直接分配巨型数组。
	int initialCapacity = 4096;
	// 内存 LRU 上限（默认开启 LRU + RocksDB 本地溢写；<= 0 表示关闭溢写回退纯内存模式）。
	int cacheCapacity = 4_000_000;
	String spillRocksDbPath = "";
	int storeIoThreads = 0;
	long rocksDbBlockCacheMb = 256;
	long rocksDbWriteBufferMb = 128;
	int evictBatchSize = 512;
	int maxInFlightEvictBatches = 8;

	int maxNetPing = 3_000;
	int serverProcessTime = 14_000;
	int serverReleaseTimeout = 60_000;
	int leaseDurationMs = AchillesHeelConfig.DEFAULT_LEASE_DURATION_MS;
	int globalReclaimTimeoutMs = AchillesHeelConfig.DEFAULT_GLOBAL_LEASE_RECLAIM_MS;
	int fenceSlotCount = LeaseFence.DEFAULT_SLOT_COUNT;
	String deploymentId = "";
	int shardIndex = 0;
	int shardCount = 1;
	String topologySpec = "";

	@Override
	public String getName() {
		return "GlobalCoordinator";
	}

	@Override
	public void parse(Element self) {
		var attr = self.getAttribute("InitialCapacity");
		if (!attr.isBlank())
			initialCapacity = Math.max(Integer.parseInt(attr), 31);
		attr = self.getAttribute("CacheCapacity");
		if (!attr.isBlank())
			cacheCapacity = Integer.parseInt(attr);
		attr = self.getAttribute("SpillRocksDbPath");
		if (!attr.isBlank())
			spillRocksDbPath = attr;
		attr = self.getAttribute("StoreIoThreads");
		if (!attr.isBlank())
			storeIoThreads = Math.max(0, Integer.parseInt(attr));
		attr = self.getAttribute("RocksDbBlockCacheMb");
		if (!attr.isBlank())
			rocksDbBlockCacheMb = Math.max(8L, Long.parseLong(attr));
		attr = self.getAttribute("RocksDbWriteBufferMb");
		if (!attr.isBlank())
			rocksDbWriteBufferMb = Math.max(8L, Long.parseLong(attr));
		attr = self.getAttribute("EvictBatchSize");
		if (!attr.isBlank())
			evictBatchSize = Math.max(16, Integer.parseInt(attr));
		attr = self.getAttribute("MaxInFlightEvictBatches");
		if (!attr.isBlank())
			maxInFlightEvictBatches = Math.max(1, Integer.parseInt(attr));

		attr = self.getAttribute("MaxNetPing");
		if (!attr.isEmpty())
			maxNetPing = Integer.parseInt(attr);
		attr = self.getAttribute("ServerProcessTime");
		if (!attr.isEmpty())
			serverProcessTime = Integer.parseInt(attr);
		attr = self.getAttribute("ServerReleaseTimeout");
		if (!attr.isEmpty())
			serverReleaseTimeout = Integer.parseInt(attr);
		attr = self.getAttribute("LeaseDurationMs");
		if (!attr.isEmpty())
			leaseDurationMs = Integer.parseInt(attr);
		attr = self.getAttribute("GlobalReclaimTimeoutMs");
		if (!attr.isEmpty())
			globalReclaimTimeoutMs = Integer.parseInt(attr);
		attr = self.getAttribute("FenceSlotCount");
		if (!attr.isEmpty())
			fenceSlotCount = Integer.parseInt(attr);
		attr = self.getAttribute("DeploymentId");
		if (!attr.isEmpty())
			deploymentId = attr;
		attr = self.getAttribute("ShardIndex");
		if (!attr.isEmpty())
			shardIndex = Integer.parseInt(attr);
		attr = self.getAttribute("ShardCount");
		if (!attr.isEmpty())
			shardCount = Integer.parseInt(attr);
		attr = self.getAttribute("TopologySpec");
		if (!attr.isEmpty())
			topologySpec = attr;
	}
}
