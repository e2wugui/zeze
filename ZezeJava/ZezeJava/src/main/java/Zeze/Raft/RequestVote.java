package Zeze.Raft;

import Zeze.Net.Rpc;
import Zeze.Util.StableHash;

/**
 * Raft 选举投票 Rpc：候选者增加 term 并携带最后日志位置，请求多数派授予投票。
 */
final class RequestVote extends Rpc<BRequestVoteArgument, BRequestVoteResult> {
	public static final int ProtocolId_ = StableHash.hash32(RequestVote.class.getName());
	public static final long TypeId_ = ProtocolId_ & 0xffff_ffffL;

	static {
		register(TypeId_, RequestVote.class);
	}

	public RequestVote() {
		Argument = new BRequestVoteArgument();
		Result = new BRequestVoteResult();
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
