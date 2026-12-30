package Zeze.Services.GlobalCoordinator;

import java.util.ArrayList;
import java.util.List;
import Zeze.Net.Binary;
import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import Zeze.Serialize.Serializable;

/** Modify-Only RECLAIM 请求参数：切主期间健康 GS 仅上报在途 Modify 键集合，干净 Share 已本地 O(1) 清空。 */
public class BReclaimParam implements Serializable {
	public int serverId;
	public int globalCoordinatorHashIndex;
	public long instanceId;
	public long permissionEpoch;
	public long globalTerm;
	public final ArrayList<Binary> modifyKeys = new ArrayList<>();
	/** 同一次连接内使用固定快照，offset 是本批之前已确认的键数。空快照仍发送一批。 */
	public int offset;
	public int totalKeys;

	// 协议头、RPC 头、会话号、身份字段、两个进度字段及数量的最大编码长度之和小于 96 字节。
	private static final int RESERVED_BYTES = 96;

	public int fillBatch(List<Binary> snapshot, int start, int maxBytes) {
		if (start < 0 || start > snapshot.size() || maxBytes < RESERVED_BYTES)
			throw new IllegalArgumentException("Invalid Reclaim offset or packet limit: " + start + "/" + maxBytes);
		offset = start;
		totalKeys = snapshot.size();
		modifyKeys.clear();
		int budget = maxBytes - RESERVED_BYTES;
		int end = start;
		while (end < totalKeys) {
			var key = snapshot.get(end);
			int prefix = ByteBuffer.WriteUIntSize(key.size());
			if (key.size() > budget - prefix) {
				if (end == start)
					throw new IllegalArgumentException("Reclaim key too large: " + key.size() + ", limit=" + maxBytes);
				break;
			}
			modifyKeys.add(key);
			budget -= prefix + key.size();
			end++;
		}
		return end;
	}

	@Override
	public void encode(ByteBuffer bb) {
		bb.WriteInt(serverId);
		bb.WriteInt(globalCoordinatorHashIndex);
		bb.WriteLong8(instanceId);
		bb.WriteLong(permissionEpoch);
		bb.WriteLong(globalTerm);
		bb.WriteUInt(offset);
		bb.WriteUInt(totalKeys);
		bb.WriteUInt(modifyKeys.size());
		for (var k : modifyKeys)
			bb.WriteBinary(k);
	}

	@Override
	public void decode(IByteBuffer bb) {
		serverId = bb.ReadInt();
		globalCoordinatorHashIndex = bb.ReadInt();
		instanceId = bb.ReadLong8();
		permissionEpoch = bb.ReadLong();
		globalTerm = bb.ReadLong();
		offset = bb.ReadUIntPositive();
		totalKeys = bb.ReadUIntPositive();
		int count = bb.ReadUIntPositive();
		if (count > bb.size() || count > totalKeys - offset || (count == 0 && totalKeys != 0))
			throw new IllegalStateException("BReclaimParam invalid modifyKeys count=" + count + ", remain=" + bb.size());
		modifyKeys.clear();
		modifyKeys.ensureCapacity(Math.min(count, 4096));
		for (int i = 0; i < count; i++)
			modifyKeys.add(bb.ReadBinary());
	}

	@Override
	public int preAllocSize() {
		long est = RESERVED_BYTES + (long)modifyKeys.size() * 16L;
		return est >= Integer.MAX_VALUE ? Integer.MAX_VALUE : (int)est;
	}

	@Override
	public String toString() {
		return "BReclaimParam{serverId=" + serverId
				+ ",shard=" + globalCoordinatorHashIndex
				+ ",instanceId=" + instanceId
				+ ",epoch=" + permissionEpoch
				+ ",globalTerm=" + globalTerm
				+ ",modifyKeys=" + modifyKeys.size() + '}';
	}
}
