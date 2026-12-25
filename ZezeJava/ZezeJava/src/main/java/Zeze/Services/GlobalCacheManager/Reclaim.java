package Zeze.Services.GlobalCacheManager;

import Zeze.Net.Rpc;
import Zeze.Transaction.EmptyBean;

/** Modify-Only RECLAIM 协议：热备 GCM 切主后由健康 GS 回报在途 Modify 键完成锁表无损重建。 */
public class Reclaim extends Rpc<BReclaimParam, EmptyBean> {
	public static final int ProtocolId_ = Zeze.Transaction.Bean.hash32(Reclaim.class.getName());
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
