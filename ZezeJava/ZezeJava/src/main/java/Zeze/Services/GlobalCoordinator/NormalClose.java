package Zeze.Services.GlobalCoordinator;

import Zeze.Net.Rpc;
import Zeze.Transaction.EmptyBean;

/** NormalClose协议：客户端正常退出时通知GlobalCoordinator释放该会话的全部获取。 */
public class NormalClose extends Rpc<EmptyBean, EmptyBean> {
	public static final int ProtocolId_ = Zeze.Util.StableHash.hash32(NormalClose.class.getName());
	public static final long TypeId_ = ProtocolId_ & 0xffff_ffffL;

	static {
		register(TypeId_, NormalClose.class);
	}

	@Override
	public int getModuleId() {
		return 0;
	}

	@Override
	public int getProtocolId() {
		return ProtocolId_;
	}

	public NormalClose() {
		Argument = EmptyBean.instance;
		Result = EmptyBean.instance;
	}
}
