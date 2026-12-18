package Zeze.Services;

import org.jspecify.annotations.Nullable;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import Zeze.Component.Threading;
import Zeze.Config;
import Zeze.Net.ProtocolHandle;
import Zeze.Net.Rpc;
import Zeze.Services.ServiceManager.AbstractAgent;
import Zeze.Services.ServiceManager.AutoKey;
import Zeze.Services.ServiceManager.BAllocateIdArgument;
import Zeze.Services.ServiceManager.BAllocateIdResult;
import Zeze.Services.ServiceManager.BEditService;
import Zeze.Services.ServiceManager.BServerLoad;
import Zeze.Services.ServiceManager.BSubscribeArgument;
import Zeze.Services.ServiceManager.BUnSubscribeArgument;
import Zeze.Services.ServiceManager.Id128UdpClient;

/** 只实现被测路径需要的行为，其余入口不可用。 */
final class Tid128TestAgent extends AbstractAgent {
	@Nullable Id128UdpClient client;

	Tid128TestAgent() {
		config = new Config(); // 默认无global：getDefaultTid128AllocCount()=0(自适应)，对齐本测试的档位/毒化路径
	}

	void setTid128UdpClient(Id128UdpClient client) {
		this.client = client;
		this.tid128UdpClient = client; // protected字段，子类内可访问。
	}

	@Override
	protected void allocate(AutoKey autoKey, int pool) {
		throw new UnsupportedOperationException();
	}

	@Override
	protected boolean allocateAsync(String globalName, int allocCount,
									ProtocolHandle<Rpc<BAllocateIdArgument, BAllocateIdResult>> callback) {
		throw new UnsupportedOperationException();
	}

	@Override
	public void start() {
		throw new UnsupportedOperationException();
	}

	@Override
	public void waitReady() {
		throw new UnsupportedOperationException();
	}

	@Override
	public void editService(BEditService arg) {
		throw new UnsupportedOperationException();
	}

	@Override
	public CompletableFuture<List<SubscribeState>> subscribeServicesAsync(BSubscribeArgument info) {
		throw new UnsupportedOperationException();
	}

	@Override
	public void unSubscribeService(BUnSubscribeArgument arg) {
		throw new UnsupportedOperationException();
	}

	@Override
	public boolean setServerLoad(BServerLoad load) {
		throw new UnsupportedOperationException();
	}

	@Override
	public Threading getThreading() {
		throw new UnsupportedOperationException();
	}

	@Override
	public void close() {
		throw new UnsupportedOperationException();
	}
}
