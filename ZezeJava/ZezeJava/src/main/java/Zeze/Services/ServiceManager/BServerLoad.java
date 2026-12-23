package Zeze.Services.ServiceManager;

import org.jspecify.annotations.Nullable;
import Zeze.Net.Binary;
import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import Zeze.Serialize.Serializable;

/** SetServerLoad协议bean：服务地址（ip+port）与附带参数。 */
public final class BServerLoad implements Serializable {
	public @Nullable String ip;
	public int port;
	public Binary param = Binary.Empty;

	public String getName() {
		return ip + "_" + port;
	}

	@Override
	public void decode(IByteBuffer bb) {
		ip = bb.ReadString();
		port = bb.ReadInt();
		param = bb.ReadBinary();
	}

	@Override
	public void encode(ByteBuffer bb) {
		bb.WriteString(ip);
		bb.WriteInt(port);
		bb.WriteBinary(param);
	}

	private static final ByteBuffer.PreAllocSize _PRE_ALLOC_SIZE_ = new ByteBuffer.PreAllocSize();

	@Override
	public int preAllocSize() {
		return _PRE_ALLOC_SIZE_.get(param.size());
	}

	@Override
	public void preAllocSize(int size) {
		_PRE_ALLOC_SIZE_.record(size, param.size());
	}

	@Override
	public String toString() {
		return "BServerLoad{ip='" + ip + "',port=" + port + ",param=" + param + '}';
	}
}
