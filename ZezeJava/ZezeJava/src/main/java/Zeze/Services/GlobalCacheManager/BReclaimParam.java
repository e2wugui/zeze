package Zeze.Services.GlobalCacheManager;

import java.util.ArrayList;
import Zeze.Net.Binary;
import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import Zeze.Serialize.Serializable;

/** Modify-Only RECLAIM 请求参数：切主期间健康 GS 仅上报在途 Modify 键集合，干净 Share 已本地 O(1) 清空。 */
public class BReclaimParam implements Serializable {
	public int serverId;
	public int globalCacheManagerHashIndex;
	public long instanceId;
	public long permissionEpoch;
	public long gcmTerm;
	public final ArrayList<Binary> modifyKeys = new ArrayList<>();

	@Override
	public void encode(ByteBuffer bb) {
		bb.WriteInt(serverId);
		bb.WriteInt(globalCacheManagerHashIndex);
		bb.WriteLong8(instanceId);
		bb.WriteLong(permissionEpoch);
		bb.WriteLong(gcmTerm);
		bb.WriteUInt(modifyKeys.size());
		for (var k : modifyKeys)
			bb.WriteBinary(k);
	}

	@Override
	public void decode(IByteBuffer bb) {
		serverId = bb.ReadInt();
		globalCacheManagerHashIndex = bb.ReadInt();
		instanceId = bb.ReadLong8();
		permissionEpoch = bb.ReadLong();
		gcmTerm = bb.ReadLong();
		int count = bb.ReadUInt();
		if (count < 0 || count > bb.size())
			throw new IllegalStateException("BReclaimParam invalid modifyKeys count=" + count + ", remain=" + bb.size());
		modifyKeys.clear();
		modifyKeys.ensureCapacity(Math.min(count, 4096));
		for (int i = 0; i < count; i++)
			modifyKeys.add(bb.ReadBinary());
	}

	@Override
	public int preAllocSize() {
		long est = 5L + 5L + 8L + 9L + 9L + 5L + (long)modifyKeys.size() * 16L;
		return est >= Integer.MAX_VALUE ? Integer.MAX_VALUE : (int)est;
	}

	@Override
	public String toString() {
		return "BReclaimParam{serverId=" + serverId
				+ ",shard=" + globalCacheManagerHashIndex
				+ ",instanceId=" + instanceId
				+ ",epoch=" + permissionEpoch
				+ ",gcmTerm=" + gcmTerm
				+ ",modifyKeys=" + modifyKeys.size() + '}';
	}
}
