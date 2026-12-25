package Zeze.Services.GlobalCacheManager;

import Zeze.Net.Binary;
import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import Zeze.Serialize.Serializable;
import Zeze.Util.Id128;
import org.jspecify.annotations.Nullable;

/** 全局键状态bean：globalKey、锁状态与被降级方事务Id。 */
public class BGlobalKeyState implements Serializable {
	public Binary globalKey = Binary.Empty;
	public int state;
	public @Nullable Id128 reducedTid; // 被降级方的事务Id

	@Override
	public void decode(IByteBuffer bb) {
		globalKey = bb.ReadBinary();
		state = bb.ReadUInt();
		reducedTid = Id128.readRawFrom(bb);
	}

	@Override
	public void encode(ByteBuffer bb) {
		bb.WriteBinary(globalKey);
		bb.WriteUInt(state);
		var tid = reducedTid;
		(tid != null ? tid : Id128.Zero).encodeRaw(bb);
	}

	private static final ByteBuffer.PreAllocSize _PRE_ALLOC_SIZE_ = new ByteBuffer.PreAllocSize();

	@Override
	public int preAllocSize() {
		return _PRE_ALLOC_SIZE_.get(globalKey.size());
	}

	@Override
	public void preAllocSize(int size) {
		_PRE_ALLOC_SIZE_.record(size, globalKey.size());
	}

	@Override
	public String toString() {
		return globalKey + ":" + state;
	}
}
