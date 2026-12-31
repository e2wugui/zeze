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
		directConf.forEachAcceptor2((a) -> {
			a.setPort(directPort);
			a.setIp("127.0.0.1");
			return false;
		});
		var tableConf = new Config.TableConf();
		tableConf.setCacheCapacity(cacheSize);
		config.setDefaultTableConf(tableConf);
		config.setServerId(serverId); // 设置Provider服务器ID
		if (redirectExempt != null)
			harness.TestDatabaseConfig.keepOriginal(config, redirectExempt);
		zeze = new Application("SimpleApp", harness.TestDatabaseConfig.apply(config));
		try {
			provider = new ProviderWithOnline();
			providerApp = new ProviderApp(zeze, provider, new ProviderService("Server", zeze),
					"SimpleApp#", new ProviderDirectWithTransmit(),
					new ProviderDirectService("ServerDirect", zeze), "SimpleLinkd", new LoadConfig());
			provider.create(this);
			zeze.initialize(this);
			rank = Rank.create(this);
			initializeModules(rank);
		} catch (Throwable failure) {
			zeze.closeUninitialized(failure);
			throw failure;
		}
	}

	@Override
	public final Application getZeze() {
		return zeze;
	}

	public void start() throws Exception {
		startManaged(() -> {
			startComponent(provider::start, provider::stop);
			var service = providerApp.providerService;
			startComponent(service::start, service::stop);
			var direct = Objects.requireNonNull(providerApp.providerDirectService);
			startComponent(direct::start, direct::stop);
			beforeStartLast();
			providerApp.startLast(ProviderModuleBinds.load(""), modules, this::startLastModules);
		});
	}

	public ProviderApp getProviderApp() {
		return providerApp;
	}

	/** startLast 前的注入点（测试预置 LoginQueueAgent 等场景用）。 */
	protected void beforeStartLast() throws Exception {
	}

	/** ProviderApp.startLast 回调的模块后置启动钩子。 */
	protected void startLastModules() throws Exception {
	}
}
