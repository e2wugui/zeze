package Zeze.Raft;

import Zeze.Net.Rpc;
import Zeze.Util.StableHash;

/**
 * Raft 快照安装 Rpc：leader 向日志落后到 firstIndex 的 follower 分块传输已提交快照。
 */
final class InstallSnapshot extends Rpc<BInstallSnapshotArgument, BInstallSnapshotResult> {
	public static final int ProtocolId_ = StableHash.hash32(InstallSnapshot.class.getName());
	public static final long TypeId_ = ProtocolId_ & 0xffff_ffffL;

	static {
		register(TypeId_, InstallSnapshot.class);
	}

	public InstallSnapshot() {
		Argument = new BInstallSnapshotArgument();
		Result = new BInstallSnapshotResult();
	}

	@Override
	public int getModuleId() {
		return 0;
	}

	@Override
	public int getProtocolId() {
		return ProtocolId_;
	}

	public static final int ResultCodeTermError = 1;
	public static final int ResultCodeOldInstall = 2;
	public static final int ResultCodeNewOffset = 3;
	public static final int ResultCodeSnapshottingConflict = 4;
	// 同边界安装正在收尾时拒绝新块，leader 侧按失败收口并在下次心跳重试。
	public static final int ResultCodeFinalizingConflict = 5;
}
