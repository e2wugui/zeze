package Zeze.Services.GlobalCacheManager;

import java.util.Objects;
import Zeze.Net.Binary;
import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import Zeze.Serialize.Serializable;
import Zeze.Util.Id128;
import org.jspecify.annotations.Nullable;

/** 全局键状态bean：globalKey、锁状态与被降级方事务Id。 */
public class BGlobalKeyState implements Serializable {
	public @Nullable Binary globalKey; // 没有初始化，使用时注意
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
		bb.WriteBinary(Objects.requireNonNull(globalKey));
		bb.WriteUInt(state);
		var tid = reducedTid;
		(tid != null ? tid : Id128.Zero).encodeRaw(bb);
	}

	private static final ByteBuffer.PreAllocSize _PRE_ALLOC_SIZE_ = new ByteBuffer.PreAllocSize();

	@Override
	public int preAllocSize() {
		var k = globalKey;
		return _PRE_ALLOC_SIZE_.get(k != null ? k.size() : 0);
	}

	@Override
	public void preAllocSize(int size) {
		var k = globalKey;
		_PRE_ALLOC_SIZE_.record(size, k != null ? k.size() : 0);
	}

	@Override
	public String toString() {
		return globalKey + ":" + state;
	}
}
