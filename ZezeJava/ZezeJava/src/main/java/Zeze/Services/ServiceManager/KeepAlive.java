package Zeze.Services.ServiceManager;

import Zeze.Net.Rpc;
import Zeze.Util.StableHash;
import Zeze.Transaction.EmptyBean;

/** KeepAlive协议：SM会话保活RPC，空参数空结果。 */
public final class KeepAlive extends Rpc<EmptyBean, EmptyBean> {
	public static final int ProtocolId_ = StableHash.hash32(KeepAlive.class.getName()); // 1337189598
	public static final long TypeId_ = ProtocolId_ & 0xffff_ffffL; // 1337189598

	static {
		register(TypeId_, KeepAlive.class);
	}

	public static final int Success = 0;

	public KeepAlive() {
		Argument = EmptyBean.instance;
		Result = EmptyBean.instance;
	}

	@Override
	public int getModuleId() {
		return 0;
	}

	@Override
	public int getProtocolId() {
		return ProtocolId_;
	}
}
