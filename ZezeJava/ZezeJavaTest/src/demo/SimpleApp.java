package demo;

import java.util.Objects;
import org.jspecify.annotations.Nullable;
import Zeze.AppBase;
import Zeze.Application;
import Zeze.Arch.LoadConfig;
import Zeze.Arch.ProviderApp;
import Zeze.Arch.ProviderDirectService;
import Zeze.Arch.ProviderModuleBinds;
import Zeze.Arch.ProviderService;
import Zeze.Config;
import Zeze.Game.ProviderDirectWithTransmit;
import Zeze.Game.ProviderWithOnline;
import Zeze.Game.Rank;

// 简单的无需读配置文件的App
public class SimpleApp extends AppBase {
	private final Application zeze;
	private final ProviderWithOnline provider;
	private final ProviderApp providerApp;
	public final Rank rank;

	public SimpleApp(int serverId) throws Exception {
		this(serverId, 20000 + serverId + 1, 20000, null);
	}

	public SimpleApp(int serverId, int directPort, int cacheSize) throws Exception {
		this(serverId, directPort, cacheSize, null);
	}

	/** redirectExempt：条件豁免的后端集合（keepOriginal(config, onlyWhen)语义），null=不豁免（默认放行重定向）。 */
	public SimpleApp(int serverId, int directPort, int cacheSize,
					 Config.DbType @Nullable [] redirectExempt) throws Exception {
		var config = Config.load("server.xml");
		var directConf = config.getServiceConfMap().get("ServerDirect");
		var direct = directConf.firstAcceptor();
		if (direct != null) {
			direct.setPort(directPort);
			direct.setIp("127.0.0.1");
		}
		var tableConf = new Config.TableConf();
		tableConf.setCacheCapacity(cacheSize);
		config.setDefaultTableConf(tableConf);
		config.setServerId(serverId); // 设置Provider服务器ID
		if (redirectExempt != null)
			harness.TestDatabaseConfig.keepOriginal(config, redirectExempt);
		zeze = new Application("SimpleApp", harness.TestDatabaseConfig.apply(config), this);
		provider = new ProviderWithOnline();
		providerApp = new ProviderApp(zeze, provider, new ProviderService("Server", zeze),
				"SimpleApp#", new ProviderDirectWithTransmit(),
				new ProviderDirectService("ServerDirect", zeze), "SimpleLinkd", new LoadConfig());
		provider.create(providerApp);
		rank = Zeze.Arch.Gen.GenModule.newUnboundRedirectModule(Rank.class, zeze);
		setModules(rank);
		wireModules();
	}

	@Override
	public final Application getZeze() {
		return zeze;
	}

	@Override
	protected void onStart() throws Exception {
		startModules();
		startComponent(provider::start, provider::stop);
		var service = providerApp.providerService;
		startComponent(service::start, service::stop);
		var direct = Objects.requireNonNull(providerApp.providerDirectService);
		startComponent(direct::start, direct::stop);
		beforeStartLast();
		providerApp.startLast(ProviderModuleBinds.load(""), getModules(), this::onProviderReady);
	}

	public ProviderApp getProviderApp() {
		return providerApp;
	}

	/** startLast 前的注入点（测试预置 LoginQueueAgent 等场景用）。 */
	protected void beforeStartLast() throws Exception {
	}

	/** ProviderApp.startLast 回调的模块后置启动钩子。 */
	protected void onProviderReady() throws Exception {
		startLastModules();
	}
}
