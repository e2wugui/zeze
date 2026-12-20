package Zeze.Util;

import Zeze.Net.Rpc;
import Zeze.Net.Service;
import Zeze.Transaction.DispatchMode;
import Zeze.Transaction.TransactionLevel;

/** 按名称申请 long 号段，返回起始 ID 和实际分配数量。 */
public final class AllocateId extends Rpc<BAllocateIdArgument, BAllocateIdResult> {
	// 固定为迁移前的类名哈希，兼容已部署的客户端和服务端。
	public static final int ProtocolId_ = -282549003;
	public static final long TypeId_ = ProtocolId_ & 0xffff_ffffL; // 4012418293

	static {
		register(TypeId_, AllocateId.class);
	}

	public static void registerClient(Service client) {
		client.AddFactoryHandle(TypeId_, new Service.ProtocolFactoryHandle<>(
				AllocateId::new, null, TransactionLevel.None, DispatchMode.Direct));
	}

	@Override
	public int getModuleId() {
		return 0;
	}

	@Override
	public int getProtocolId() {
		return ProtocolId_;
	}

	public AllocateId() {
		Argument = new BAllocateIdArgument();
		Result = new BAllocateIdResult();
	}
}
