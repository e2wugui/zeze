package Zeze.Services.ServiceManager;

import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import Zeze.Serialize.Serializable;
import java.util.ArrayList;

/** Subscribe请求bean：订阅信息列表（每个serviceName只订阅一次，覆盖之前的）。 */
public class BSubscribeArgument implements Serializable {
	public final ArrayList<BSubscribeInfo> subs = new ArrayList<>(); // 每个serviceName只能订阅一次,覆盖之前的

	@Override
	public void encode(ByteBuffer bb) {
		bb.WriteUInt(subs.size());
		for (var sub : subs)
			sub.encode(bb);
	}

	@Override
	public void decode(IByteBuffer bb) {
		subs.clear();
		for (var i = bb.ReadUInt(); i > 0; --i)
			subs.add(new BSubscribeInfo(bb));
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
		return "BSubscribeArgument" + subs;
	}
}
