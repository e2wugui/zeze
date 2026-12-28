package Zeze.Raft;

import Zeze.Net.Rpc;
import Zeze.Util.StableHash;

/**
 * Raft 日志复制与心跳 Rpc（空 entries 即心跳）：leader 向 follower 同步日志、推进 commitIndex。
 */
final class AppendEntries extends Rpc<BAppendEntriesArgument, BAppendEntriesResult> {
	public static final int ProtocolId_ = StableHash.hash32(AppendEntries.class.getName());
	public static final long TypeId_ = ProtocolId_ & 0xffff_ffffL;

	static {
		register(TypeId_, AppendEntries.class);
	}

	public AppendEntries() {
		Argument = new BAppendEntriesArgument();
		Result = new BAppendEntriesResult();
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
