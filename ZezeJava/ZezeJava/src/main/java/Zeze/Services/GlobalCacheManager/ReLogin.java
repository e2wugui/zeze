package Zeze.Services.GlobalCacheManager;

import Zeze.Net.Rpc;

/** ReLogin 协议：短断线重连或热备 GCM 切主后重新绑定会话并触发可选 Modify-Only RECLAIM。 */
public class ReLogin extends Rpc<BLoginParam, BReLoginResult> {
	public static final int ProtocolId_ = Zeze.Transaction.Bean.hash32(ReLogin.class.getName()); // 1197409195
	public static final long TypeId_ = ProtocolId_ & 0xffff_ffffL; // 1197409195

	static {
		register(TypeId_, ReLogin.class);
	}

	@Override
	public int getModuleId() {
		return 0;
	}

	@Override
	public int getProtocolId() {
		return ProtocolId_;
	}

	public ReLogin() {
		Argument = new BLoginParam();
		Result = new BReLoginResult();
	}
}
