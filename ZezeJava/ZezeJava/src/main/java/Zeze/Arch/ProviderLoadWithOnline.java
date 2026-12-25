package Zeze.Arch;

/**
 * 带在线表的 Provider 负载上报实现：在线数与登录次数取自 Online。
 */
public class ProviderLoadWithOnline extends LoadBase {
	public final Online online;

	public ProviderLoadWithOnline(Online online) {
		super(online.providerApp.zeze);
		this.online = online;
	}

	@Override
	public int getOnlineLocalCount() {
		return online.getLocalCount();
	}

	@Override
	public long getOnlineLoginTimes() {
		return online.getLoginTimes();
	}

	@Override
	public LoadConfig getLoadConfig() {
		return online.providerApp.requireDistribute().loadConfig;
	}

	@Override
	public String getServiceIp() {
		return online.providerApp.directIp;
	}

	@Override
	public int getServicePort() {
		return online.providerApp.directPort;
	}
}
