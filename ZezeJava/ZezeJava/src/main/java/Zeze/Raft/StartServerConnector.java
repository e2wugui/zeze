package Zeze.Raft;

import Zeze.Util.StableHash;
import Zeze.Transaction.EmptyBean;

/**
 * 这条Rpc由Agent使用，请求Raft节点启动其全部Connector（重连集群节点）。
 */
public class StartServerConnector extends RaftRpc<EmptyBean, EmptyBean> {
	public static final int ProtocolId_ = StableHash.hash32(StartServerConnector.class.getName());
	public static final long TypeId_ = ProtocolId_ & 0xffff_ffffL;

	static {
		register(TypeId_, StartServerConnector.class);
	}

	public StartServerConnector() {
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
