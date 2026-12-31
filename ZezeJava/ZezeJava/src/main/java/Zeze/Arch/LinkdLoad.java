package Zeze.Arch;

import Zeze.Builtin.Provider.BLoad;
import Zeze.Services.LoginQueueAgent;

/**
 * Linkd 侧负载上报：向 LoginQueueAgent 周期报告链接服务的在线数与负载。
 */
public class LinkdLoad extends LoadBase {
	private final LinkdApp linkdApp;
	private final String linkdIp;
	private int linkdPort;
	private int webSocketPort;

	void setPorts(int port, int webSocketPort) {
		linkdPort = port;
		this.webSocketPort = webSocketPort;
	}

	public LinkdLoad(LinkdApp linkdApp) {
		super(linkdApp.zeze);
		this.linkdApp = linkdApp;
		var kv = linkdApp.linkdService.getOnePassiveAddress();
		linkdIp = kv.getKey();
		linkdPort = kv.getValue();
		// 构造即创建，保证 choiceProvider 能尽早读取 secret。
		ensureLoginQueueAgent();
	}

	public String getLinkdIp() {
		return linkdIp;
	}

	public int getLinkdPort() {
		return linkdPort;
	}

	@Override
	public int getOnlineLocalCount() {
		return linkdApp.linkdService.getSocketCount();
	}

	@Override
	public long getOnlineLoginTimes() {
		return linkdApp.linkdService.getLoginTimes();
	}

	@Override
	public LoadConfig getLoadConfig() {
		return linkdApp.linkdProvider.requireDistributes().loadConfig;
	}

	@Override
	public String getServiceIp() {
		return linkdIp;
	}

	@Override
	public int getServicePort() {
		return linkdPort;
	}

	@Override
	protected void reportLoginQueueLoad(LoginQueueAgent loginQueueAgent, BLoad.Data load) {
		loginQueueAgent.reportLinkLoad(load, linkdPort, webSocketPort);
	}
}
