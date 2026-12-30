package Zeze.Services.GlobalCoordinator;

import Zeze.Net.Rpc;
import Zeze.Transaction.EmptyBean;

/** Modify-Only RECLAIM 协议：热备 GlobalCoordinator 切主后由健康 GS 回报在途 Modify 键完成锁表无损重建。 */
public class Reclaim extends Rpc<BReclaimParam, EmptyBean> {
	// 单包版本收到首批就会结束恢复。使用独立协议号，混合版本不能把部分确认当成完整确认。
	public static final int ProtocolId_ = Zeze.Util.StableHash.hash32(Reclaim.class.getName() + ".Batched");
	public static final long TypeId_ = ProtocolId_ & 0xffff_ffffL;

	static {
		register(TypeId_, Reclaim.class);
	}

	@Override
	public int getModuleId() {
		return 0;
	}

	@Override
	public int getProtocolId() {
		return ProtocolId_;
	}

	public Reclaim() {
		Argument = new BReclaimParam();
		Result = EmptyBean.instance;
	}
}
