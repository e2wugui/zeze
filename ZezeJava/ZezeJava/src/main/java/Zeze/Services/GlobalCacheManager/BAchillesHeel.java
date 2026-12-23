package Zeze.Services.GlobalCacheManager;

import org.jspecify.annotations.Nullable;
import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import Zeze.Serialize.Serializable;

/** Cleanup协议参数bean：serverId与安全验证字段。 */
public class BAchillesHeel implements Serializable {
	public int serverId; // 必须的。
	public @Nullable String secureKey; // 安全验证
	public int globalCacheManagerHashIndex; // 安全验证

	@Override
	public void decode(IByteBuffer bb) {
		serverId = bb.ReadInt();
		secureKey = bb.ReadString();
		globalCacheManagerHashIndex = bb.ReadInt();
	}

	@Override
	public void encode(ByteBuffer bb) {
		bb.WriteInt(serverId);
		bb.WriteString(secureKey);
		bb.WriteInt(globalCacheManagerHashIndex);
	}

	private static final ByteBuffer.PreAllocSize _PRE_ALLOC_SIZE_ = new ByteBuffer.PreAllocSize();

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
		return "BAchillesHeel{serverId=" + serverId + ",secureKey='" + secureKey +
				"',globalCacheManagerHashIndex=" + globalCacheManagerHashIndex + '}';
	}
}
