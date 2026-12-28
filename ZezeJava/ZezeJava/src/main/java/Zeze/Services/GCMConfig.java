package Zeze.Services;

import Zeze.Config;
import Zeze.Transaction.LeaseFence;
import org.w3c.dom.Element;

/**
 * 全局缓存管理器配置（XML 节点 {@code <GlobalCacheManager .../>}）。
 */
public final class GCMConfig implements Config.ICustomize {
	// 默认初始容量尽量避免运行时大表扩容。
	int initialCapacity = 10_000_000;

	int maxNetPing = 3_000;
	int serverProcessTime = 14_000;
	int serverReleaseTimeout = 60_000;
	int leaseDurationMs = AchillesHeelConfig.DEFAULT_LEASE_DURATION_MS;
	int gcmReclaimTimeoutMs = AchillesHeelConfig.DEFAULT_GCM_LEASE_RECLAIM_MS;
	int fenceSlotCount = LeaseFence.DEFAULT_SLOT_COUNT;
	String deploymentId = "";
	int shardIndex = 0;
	int shardCount = 1;
	String topologySpec = "";

	@Override
	public String getName() {
		return "GlobalCacheManager";
	}

	@Override
	public void parse(Element self) {
		var attr = self.getAttribute("InitialCapacity");
		if (!attr.isBlank())
			initialCapacity = Math.max(Integer.parseInt(attr), 31);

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
		attr = self.getAttribute("GcmReclaimTimeoutMs");
		if (!attr.isEmpty())
			gcmReclaimTimeoutMs = Integer.parseInt(attr);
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
