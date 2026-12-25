package Zeze.Services.GlobalCacheManager;

import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import Zeze.Serialize.Serializable;

/** ReLogin 应答 bean：确认当前租约有效并返回切主后是否需要执行 Modify-Only RECLAIM。 */
public class BReLoginResult implements Serializable {
	public boolean leaseEnabled;
	public long permissionEpoch;
	public long gcmTerm;
	public int leaseDurationMs;
	/** true 表示备 GCM 刚完成切主，要求客户端立即 shareGen++ 并上报在途 Modify 键。 */
	public boolean needReclaim;

	@Override
	public void encode(ByteBuffer bb) {
		bb.WriteBool(leaseEnabled);
		bb.WriteLong(permissionEpoch);
		bb.WriteLong(gcmTerm);
		bb.WriteInt(leaseDurationMs);
		bb.WriteBool(needReclaim);
	}

	@Override
	public void decode(IByteBuffer bb) {
		leaseEnabled = bb.ReadBool();
		permissionEpoch = bb.ReadLong();
		gcmTerm = bb.ReadLong();
		leaseDurationMs = bb.ReadInt();
		needReclaim = bb.ReadBool();
	}

	@Override
	public int preAllocSize() {
		return 1 + 9 + 9 + 5 + 1;
	}

	@Override
	public String toString() {
		return "BReLoginResult{leaseEnabled=" + leaseEnabled
				+ ",permissionEpoch=" + permissionEpoch
				+ ",gcmTerm=" + gcmTerm
				+ ",leaseDurationMs=" + leaseDurationMs
				+ ",needReclaim=" + needReclaim + '}';
	}
}
