package Zeze.Services.GlobalCoordinator;

import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import Zeze.Serialize.Serializable;

/** Login/ReLogin 参数 bean：serverId、分片序号、调试标记及范式 D 实例与代次身份。 */
public class BLoginParam implements Serializable {
	public int serverId;

	// GlobalCoordinator 本身没有编号。
	// 启用多个进程，使用 GlobalTableKey.GetHashCode() 分配负载后，报告错误需要这个来识别哪个进程。
	public int globalCoordinatorHashIndex;
	public boolean debugMode;
	/** GS 进程本次启动生成的唯一非零 64 位物理实例 ID。 */
	public long instanceId;
	/** 可选：由外部 Daemon 在确认上一代子进程退出 OS 后注入的死亡证明实例 ID（0 表示无）。 */
	public long exitedInstanceId;
	/** ReLogin 携带当前有效授权代次；Login 为 0。 */
	public long permissionEpoch;
	/** ReLogin 携带上次绑定的 GlobalCoordinator 任期号；Login 为 0。 */
	public long globalTerm;
	/** 客户端配置的分片总数（>=1；0 表示未携带，仅单分片部署兼容）。 */
	public int shardCount;

	@Override
	public void decode(IByteBuffer bb) {
		serverId = bb.ReadInt();
		globalCoordinatorHashIndex = bb.ReadInt();
		debugMode = bb.ReadBool();
		instanceId = bb.ReadLong8();
		exitedInstanceId = bb.ReadLong8();
		permissionEpoch = bb.ReadLong();
		globalTerm = bb.ReadLong();
		shardCount = bb.size() > 0 ? bb.ReadInt() : 0;
	}

	@Override
	public void encode(ByteBuffer bb) {
		bb.WriteInt(serverId);
		bb.WriteInt(globalCoordinatorHashIndex);
		bb.WriteBool(debugMode);
		bb.WriteLong8(instanceId);
		bb.WriteLong8(exitedInstanceId);
		bb.WriteLong(permissionEpoch);
		bb.WriteLong(globalTerm);
		bb.WriteInt(shardCount);
	}

	@Override
	public int preAllocSize() {
		return 5 + 5 + 1 + 8 + 8 + 9 + 9 + 5;
	}

	@Override
	public String toString() {
		return "BLoginParam{serverId=" + serverId
				+ ",globalCoordinatorHashIndex=" + globalCoordinatorHashIndex
				+ ",debugMode=" + debugMode
				+ ",instanceId=" + instanceId
				+ ",exitedInstanceId=" + exitedInstanceId
				+ ",permissionEpoch=" + permissionEpoch
				+ ",globalTerm=" + globalTerm
				+ ",shardCount=" + shardCount + '}';
	}
}
