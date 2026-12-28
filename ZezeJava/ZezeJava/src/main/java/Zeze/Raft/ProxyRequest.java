package Zeze.Raft;

import Zeze.Util.StableHash;
import Zeze.Net.Rpc;

/**
 * 代理协议。
 */
public class ProxyRequest extends Rpc<ProxyArgument, ProxyResult> {
	public static final int ProtocolId_ = StableHash.hash32(ProxyRequest.class.getName()); // -2041182489
	public static final long TypeId_ = ProtocolId_ & 0xffff_ffffL; // 2253784807

	public ProxyRequest() {
		Argument = new ProxyArgument();
		Result = new ProxyResult();
	}

	public ProxyRequest(ProxyArgument proxyArgument) {
		Argument = proxyArgument;
		Result = new ProxyResult();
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
