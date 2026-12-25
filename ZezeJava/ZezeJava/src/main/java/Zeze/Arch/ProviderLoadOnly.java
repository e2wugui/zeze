package Zeze.Arch;

import Zeze.Application;

/**
 * 无在线表的 Provider 负载上报实现：在线数与登录次数恒为 0。
 */
public class ProviderLoadOnly extends LoadBase {

	public ProviderLoadOnly(Application zeze) {
		super(zeze);
	}

	private ProviderApp requireProviderApp() {
		var app = getZeze().getProviderApp();
		if (app == null)
			throw new IllegalStateException("zeze ProviderApp is not initialized");
		return app;
	}

	@Override
	public int getOnlineLocalCount() {
		return 0;
	}

	@Override
	public long getOnlineLoginTimes() {
		return 0;
	}

	@Override
	public LoadConfig getLoadConfig() {
		return requireProviderApp().requireDistribute().loadConfig;
	}

	@Override
	public String getServiceIp() {
		return requireProviderApp().directIp;
	}

	@Override
	public int getServicePort() {
		return requireProviderApp().directPort;
	}
}
