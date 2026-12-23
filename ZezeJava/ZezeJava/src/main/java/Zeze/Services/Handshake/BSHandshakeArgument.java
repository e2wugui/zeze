package Zeze.Services.Handshake;

import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import Zeze.Serialize.Serializable;

/** SHandshake参数bean：加密参数、协商压缩与加密类型。 */
public final class BSHandshakeArgument implements Serializable {
	public byte[] encryptParam = ByteBuffer.Empty;
	public int compressS2c;
	public int compressC2s;
	public int encryptType;

	@Override
	public void decode(IByteBuffer bb) {
		encryptParam = bb.ReadBytes();
		compressS2c = bb.ReadInt();
		compressC2s = bb.ReadInt();

		// 兼容旧版
		if (!bb.isEmpty()) {
			encryptType = bb.ReadInt();
		} else {
			// eEncryptTypeAesNoSecureIp晚于该兼容路径引入，这里不需要考虑这个类型。
			encryptType = encryptParam.length != 0 ? Constant.eEncryptTypeAes : Constant.eEncryptTypeDisable;
		}
	}

	@Override
	public void encode(ByteBuffer bb) {
		bb.WriteBytes(encryptParam);
		bb.WriteInt(compressS2c);
		bb.WriteInt(compressC2s);
		bb.WriteInt(encryptType);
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
	@SuppressWarnings("ConstantConditions") // 保留对协议参数的防御输出。
	public String toString() {
		return "BSHandshakeArgument{encryptParam=[" + (encryptParam != null ? encryptParam.length : -1) +
				"],compressS2c/C2s=" + compressS2c + '/' + compressC2s + ",encryptType=" + encryptType + '}';
	}
}
