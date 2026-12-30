package Zeze.Services.GlobalCoordinator;

import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import Zeze.Serialize.Serializable;

/** ReLogin 应答 bean：确认当前租约有效并返回切主后是否需要执行 Modify-Only RECLAIM。 */
public class BReLoginResult implements Serializable {
	public boolean leaseEnabled;
	public long permissionEpoch;
	public long globalTerm;
	public int leaseDurationMs;
	/** true 表示备 GlobalCoordinator 刚完成切主，要求客户端立即 shareGen++ 并上报在途 Modify 键。 */
	public boolean needReclaim;
	/** 当前 GlobalCoordinator 的接收上限。客户端还须按自身发送队列上限缩小批次。 */
	public int reclaimMaxBytes;

	@Override
	public void encode(ByteBuffer bb) {
		bb.WriteBool(leaseEnabled);
		bb.WriteLong(permissionEpoch);
		bb.WriteLong(globalTerm);
		bb.WriteInt(leaseDurationMs);
		bb.WriteBool(needReclaim);
		bb.WriteInt(reclaimMaxBytes);
	}

	@Override
	public void decode(IByteBuffer bb) {
		leaseEnabled = bb.ReadBool();
		permissionEpoch = bb.ReadLong();
		globalTerm = bb.ReadLong();
		leaseDurationMs = bb.ReadInt();
		needReclaim = bb.ReadBool();
		reclaimMaxBytes = bb.ReadInt();
	}

	@Override
	public int preAllocSize() {
		return 1 + 9 + 9 + 5 + 1 + 5;
	}

	@Override
	public String toString() {
		return "BReLoginResult{leaseEnabled=" + leaseEnabled
				+ ",permissionEpoch=" + permissionEpoch
				+ ",globalTerm=" + globalTerm
				+ ",leaseDurationMs=" + leaseDurationMs
				+ ",needReclaim=" + needReclaim + '}';
	}
}
