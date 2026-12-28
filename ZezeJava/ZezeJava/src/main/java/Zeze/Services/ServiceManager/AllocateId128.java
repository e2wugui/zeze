package Zeze.Services.ServiceManager;

import Zeze.Net.Rpc;
import Zeze.Util.StableHash;
import org.jspecify.annotations.Nullable;
import Zeze.Services.ServiceManager.Id128UdpClient.FutureNode;

/** AllocateId128协议：Id128UdpClient/Server间经UDP申请Id128号段的编解码载体。 */
public final class AllocateId128 extends Rpc<BAllocateId128Argument, BAllocateId128Result> {
	public static final int ProtocolId_ = StableHash.hash32(AllocateId128.class.getName());
	public static final long TypeId_ = ProtocolId_ & 0xffff_ffffL;
	private final @Nullable FutureNode futureNode;

	static {
		register(TypeId_, AllocateId128.class);
	}

	@Override
	public int getModuleId() {
		return 0;
	}

	@Override
	public int getProtocolId() {
		return ProtocolId_;
	}

	public AllocateId128() {
		Argument = new BAllocateId128Argument();
		Result = new BAllocateId128Result();
		futureNode = null;
	}
	
	public AllocateId128(Id128UdpClient.FutureNode futureNode) {
		Argument = new BAllocateId128Argument();
		Result = new BAllocateId128Result();
		this.futureNode = futureNode;
	}

	public @Nullable FutureNode getFutureNode() {
		return futureNode;
	}
}
