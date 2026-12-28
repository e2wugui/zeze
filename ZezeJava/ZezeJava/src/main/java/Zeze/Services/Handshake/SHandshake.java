package Zeze.Services.Handshake;

import Zeze.Net.Protocol;
import Zeze.Util.StableHash;

/** SHandshake协议：服务端对CHandshake的应答，回显加密类型/参数与协商压缩。 */
public final class SHandshake extends Protocol<BSHandshakeArgument> {
	public static final int ProtocolId_ = StableHash.hash32(SHandshake.class.getName()); // -723986006
	public static final long TypeId_ = ProtocolId_ & 0xffff_ffffL; // 3570981290

	static {
		register(TypeId_, SHandshake.class);
	}

	@Override
	public int getModuleId() {
		return 0;
	}

	@Override
	public int getProtocolId() {
		return ProtocolId_;
	}

	public SHandshake() {
		Argument = new BSHandshakeArgument();
	}
}
