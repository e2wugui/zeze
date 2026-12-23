package Zeze.Services.ServiceManager;

import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import Zeze.Serialize.Serializable;

/**
 * Identify/Suspect 参数：serverId + version（进程数据格式版本，接管梯队依据）。
 * Identify 上报时由 GS 填自己的 config.getAppMainVersion()；Suspect 广播时填死者的 version。
 */
public class BIdentify implements Serializable {
	public int serverId;
	public long version;

	@Override
	public void encode(ByteBuffer bb) {
		bb.WriteInt(serverId);
		bb.WriteLong(version);
	}

	@Override
	public void decode(IByteBuffer bb) {
		serverId = bb.ReadInt();
		// 旧版 Identify/Suspect 只有 serverId，按初始梯队版本 0 处理。
		version = bb.isEmpty() ? 0 : bb.ReadLong();
	}

	private static final ByteBuffer.PreAllocSize _PRE_ALLOC_SIZE_ = new ByteBuffer.PreAllocSize(24);

	@Override
	public int preAllocSize() {
		return _PRE_ALLOC_SIZE_.get();
	}

	@Override
	public void preAllocSize(int size) {
		_PRE_ALLOC_SIZE_.record(size);
	}

	@Override
	public String toString() {
		return "BIdentify{serverId=" + serverId + ", version=" + version + '}';
	}
}
