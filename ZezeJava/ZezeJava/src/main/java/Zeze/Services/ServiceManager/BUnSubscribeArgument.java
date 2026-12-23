package Zeze.Services.ServiceManager;

import java.util.ArrayList;
import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import Zeze.Serialize.Serializable;

/** UnSubscribe请求bean：待退订的服务名列表。 */
public class BUnSubscribeArgument implements Serializable {
	public final ArrayList<String> serviceNames = new ArrayList<>();

	@Override
	public void encode(ByteBuffer bb) {
		bb.WriteUInt(serviceNames.size());
		for (var serviceName : serviceNames)
			bb.WriteString(serviceName);
	}

	@Override
	public void decode(IByteBuffer bb) {
		serviceNames.clear();
		for (var i = bb.ReadUInt(); i > 0; --i)
			serviceNames.add(bb.ReadString());
	}

	private static final ByteBuffer.PreAllocSize _PRE_ALLOC_SIZE_ = new ByteBuffer.PreAllocSize(128);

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
		return "BUnSubscribeArgument" + serviceNames;
	}
}
