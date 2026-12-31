package Zeze.Services.GlobalCoordinator;

import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import Zeze.Serialize.Serializable;

/** Login 应答 bean：GlobalCoordinator 下发的超时配置与范式 D 租约/栅栏身份参数。 */
public class BAchillesHeelConfig implements Serializable {
	public int maxNetPing;
	public int serverProcessTime;
	public int serverReleaseTimeout;
	/** 是否启用范式 D 租约与存储栅栏模式。 */
	public boolean leaseEnabled;
	/** 部署级全局单调递增授权代次（> 0）。 */
	public long permissionEpoch;
	/** 当前分片 GlobalCoordinator 任期号（> 0）。 */
	public long globalTerm;
	/** GS 本地单调读租约时长（毫秒，默认 30_000）。 */
	public int leaseDurationMs;
	/** 租约并发刷盘槽位上限（默认 64）。 */
	public int fenceSlotCount;
	/** 部署标识（用于 _ZezeLeaseFence_ 主键隔离）。 */
	public String deploymentId = "";
	/** 服务端自身配置的分片索引（0-based）。 */
	public int shardIndex;
	/** 服务端自身配置的分片总数（>= 1）。 */
	public int shardCount;

	@Override
	public void encode(ByteBuffer bb) {
		bb.WriteInt(maxNetPing);
		bb.WriteInt(serverProcessTime);
		bb.WriteInt(serverReleaseTimeout);
		bb.WriteBool(leaseEnabled);
		bb.WriteLong(permissionEpoch);
		bb.WriteLong(globalTerm);
		bb.WriteInt(leaseDurationMs);
		bb.WriteInt(fenceSlotCount);
		bb.WriteString(deploymentId);
		bb.WriteInt(shardIndex);
		bb.WriteInt(shardCount);
	}

	@Override
	public void decode(IByteBuffer bb) {
		maxNetPing = bb.ReadInt();
		serverProcessTime = bb.ReadInt();
		serverReleaseTimeout = bb.ReadInt();
		leaseEnabled = bb.ReadBool();
		permissionEpoch = bb.ReadLong();
		globalTerm = bb.ReadLong();
		leaseDurationMs = bb.ReadInt();
		fenceSlotCount = bb.ReadInt();
		deploymentId = bb.ReadString();
		if (bb.size() > 0) {
			shardIndex = bb.ReadInt();
			shardCount = bb.ReadInt();
		} else {
			shardIndex = 0;
			shardCount = 0;
		}
	}

	@Override
	public int preAllocSize() {
		return 5 + 5 + 5 + 1 + 9 + 9 + 5 + 5 + 16 + 5 + 5;
	}

	@Override
	public String toString() {
		return "BAchillesHeelConfig{maxNetPing=" + maxNetPing
				+ ",serverProcessTime=" + serverProcessTime
				+ ",serverReleaseTimeout=" + serverReleaseTimeout
				+ ",leaseEnabled=" + leaseEnabled
				+ ",permissionEpoch=" + permissionEpoch
				+ ",globalTerm=" + globalTerm
				+ ",leaseDurationMs=" + leaseDurationMs
				+ ",fenceSlotCount=" + fenceSlotCount
				+ ",deploymentId='" + deploymentId + '\''
				+ ",shardIndex=" + shardIndex
				+ ",shardCount=" + shardCount + '}';
	}
}
