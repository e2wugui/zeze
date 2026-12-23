package Zeze.Services.Handshake;

import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import Zeze.Serialize.Serializable;

/** CHandshake参数bean：加密类型/参数与两个方向的压缩意向。 */
public final class BCHandshakeArgument implements Serializable {
	public int encryptType;
	public byte[] encryptParam = ByteBuffer.Empty;
	public int compressS2c = Constant.eCompressTypeDisable; // 默认的时候由服务器决定是否压缩。
	public int compressC2s = Constant.eCompressTypeDisable; // 默认的时候由服务器决定是否压缩。

	@Override
	public void decode(IByteBuffer bb) {
		encryptType = bb.ReadInt();
		encryptParam = bb.ReadBytes();

		// 兼容旧版
		if (!bb.isEmpty()) {
			compressS2c = bb.ReadInt();
			compressC2s = bb.ReadInt();
		} else {
			compressS2c = encryptType != Constant.eEncryptTypeDisable ? Constant.eCompressTypeMppc : Constant.eCompressTypeDisable;
			compressC2s = compressS2c;
		}
	}

	@Override
	public void encode(ByteBuffer bb) {
		bb.WriteInt(encryptType);
		bb.WriteBytes(encryptParam);
		bb.WriteInt(compressS2c);
		bb.WriteInt(compressC2s);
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
	@SuppressWarnings("ConstantConditions") // 保留对协议参数的防御输出。
	public String toString() {
		return "BCHandshakeArgument{encryptType=" + encryptType
				+ ",encryptParam=[" + (encryptParam != null ? encryptParam.length : -1)
				+ "],compressS2c/C2s=" + compressS2c + '/' + compressC2s + '}';
	}
}
