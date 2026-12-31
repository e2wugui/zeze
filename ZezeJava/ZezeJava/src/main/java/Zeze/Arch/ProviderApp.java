package Zeze.Arch;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.ReentrantLock;
import Zeze.Application;
import Zeze.Builtin.Provider.BLoad;
import Zeze.Builtin.Provider.BModule;
import Zeze.Game.ProviderWithOnline;
import Zeze.IModule;
import Zeze.Services.ServiceManager.BEditService;
import Zeze.Util.Action0;
import Zeze.Util.IntHashMap;
import org.jspecify.annotations.Nullable;

/**
 * 记录实现一个Provider需要的对象，
 * 设置相关对象之间的引用，
 * 初始化。
 */
public class ProviderApp extends ReentrantLock {
	public final Application zeze;

	public final @Nullable ProviderImplement providerImplement;
	public final ProviderService providerService;
	public final String serverServiceNamePrefix;

	public final @Nullable ProviderDirect providerDirect;
	public final @Nullable ProviderDirectService providerDirectService;

	public final String linkdServiceName;

	// 这两个参数可以自动设置，但不够可靠，生产环境最好手动设置。
	public final String directIp;
	public volatile int directPort;

	public final @Nullable ProviderDistribute distribute;

	ProviderImplement requireProviderImplement() {
		var impl = providerImplement;
		if (impl == null)
			throw new IllegalStateException("ProviderApp is created without providerImplement");
		return impl;
	}

	ProviderDirectService requireProviderDirectService() {
		var service = providerDirectService;
		if (service == null)
			throw new IllegalStateException("ProviderApp is created without providerDirectService");
		return service;
	}

	ProviderDistribute requireDistribute() {
		var dist = distribute;
		if (dist == null)
			throw new IllegalStateException("ProviderApp is created without distribute");
		return dist;
	}

	// 三个非线程安全 map 的读写统一在 providerApp 锁（this）下进行。
	public final IntHashMap<BModule.Data> staticBinds = new IntHashMap<>();
	public final IntHashMap<BModule.Data> dynamicModules = new IntHashMap<>();
	public final IntHashMap<BModule.Data> modules = new IntHashMap<>();
	public final HashMap<String, IModule> builtinModules = new HashMap<>();

	private enum RegistrationState { eNew, eRegistering, eRegistered }

	private final AtomicReference<RegistrationState> registration = new AtomicReference<>(RegistrationState.eNew);
	private volatile boolean isOnlineReady = false;
	private volatile boolean isUserDisableChoice = true;

	public boolean isOnlineReady() {
		return isOnlineReady;
	}

	public boolean isUserDisableChoice() {
		return isUserDisableChoice;
	}

	public boolean isStartLast() {
		return registration.get() == RegistrationState.eRegistered;
	}

	public ProviderApp(Application zeze,
					   ProviderImplement server,
					   ProviderService toLinkdService,
					   String providerModulePrefixNameOnServiceManager,
					   ProviderDirect direct,
					   ProviderDirectService toOtherProviderService,
					   String linkdNameOnServiceManager,
					   LoadConfig loadConfig) {
		this.zeze = zeze;
		this.zeze.setProviderApp(this);
		this.zeze.redirect = new RedirectBase(this);

		this.providerImplement = server;
		this.providerImplement.providerApp = this;
		this.providerService = toLinkdService;
		this.providerService.providerApp = this;
		this.serverServiceNamePrefix = providerModulePrefixNameOnServiceManager;

		this.providerDirect = direct;
		this.providerDirect.providerApp = this;
		this.providerDirectService = toOtherProviderService;
		this.providerDirectService.providerApp = this;

		var kv = providerDirectService.getOnePassiveAddress();
		this.directIp = kv.getKey();
		this.directPort = kv.getValue();

		this.linkdServiceName = linkdNameOnServiceManager;

		this.providerImplement.RegisterProtocols(providerService);

		this.zeze.requireServiceManager().setOnSetServerLoad((serverLoad) -> {
			var ps = providerDirectService.providerByLoadName.get(serverLoad.getName());
			if (ps != null) {
				var load = new BLoad();
				load.decode(serverLoad.param.Wrap());
				ps.load = load;
			}
		});

		this.distribute = new ProviderDistribute(zeze, loadConfig, toOtherProviderService,
				zeze.getConfig().getAppVersion());
		this.zeze.requireServiceManager().setOnChanged(this::applyOnChanged);
		this.providerDirect.RegisterProtocols(providerDirectService);
	}

	void applyOnChanged(BEditService edit) {
		var refresh = false;
		for (var r : edit.getRemove()) {
			if (r.getServiceName().equals(linkdServiceName))
				refresh |= providerService.applyRemove(r);
			else if (r.getServiceName().startsWith(serverServiceNamePrefix)) {
				requireProviderDirectService().removeServer(r);
				requireDistribute().removeServer(r);
			}
		}
		for (var p : edit.getAdd()) {
			if (p.getServiceName().equals(linkdServiceName))
				refresh |= providerService.applyPut(p);
			else if (p.getServiceName().startsWith(serverServiceNamePrefix)) {
				requireProviderDirectService().addServer(p);
				requireDistribute().addServer(p);
			}
		}
		if (refresh)
			providerService.refreshLinkConnectors();
	}

	/**
	 * 这是为了发布打包的时候，用来构建模块配置，所有的变量都不需要使用。
	 */
	public ProviderApp(Application zeze) {
		this.zeze = zeze;
		this.zeze.setProviderApp(this);
		this.zeze.redirect = new RedirectBase(this);
		this.providerImplement = null;
		this.providerService = new ProviderService("fakeProviderService", this.zeze);
		this.serverServiceNamePrefix = "";
		this.providerDirect = null;
		this.providerDirectService = null;
		this.linkdServiceName = "";
		this.directIp = "";
		this.distribute = null;
	}

	public void buildProviderModuleBinds(ProviderModuleBinds binds,
										 Map<String, IModule> modules) {
		for (var builtin : builtinModules.values())
			modules.put(builtin.getFullName(), builtin);

		binds.buildStaticBinds(modules, zeze.getConfig().getServerId(), staticBinds);
		binds.buildDynamicBinds(modules, zeze.getConfig().getServerId(), dynamicModules);

		this.modules.putAll(staticBinds);
		this.modules.putAll(dynamicModules);

		// 上面的 buildStaticBinds & buildDynamicBinds 不包含所有模块，下面需要补充。
		// 用于ProviderDirect。
		var defaultModuleConfig = new BModule.Data(
				BModule.ChoiceTypeDefault,
				false);

		for (var module : modules.values()) {
			if (!this.modules.containsKey(module.getId())) { // 补充其它模块的信息
				var m = binds.getModules().get(module.getFullName());
				this.modules.put(module.getId(), m != null
						? new BModule.Data(m.getChoiceType(), m.isDynamic())
						: defaultModuleConfig);
			}
		}
	}

	void setUserDisableChoice(boolean userDisableChoice) {
		isUserDisableChoice = userDisableChoice;
	}

	/**
	 * 不要持有 ProviderApp 锁调用。注册和订阅完成后 isStartLast() 为 true，
	 * 即使后续模块启动失败也不能重入。模块与 Online 均启动成功后才发布就绪状态。
	 */
	public void startLast(ProviderModuleBinds binds, Map<String, IModule> modules) throws Exception {
		startLast(binds, modules, null);
	}

	public void startLast(ProviderModuleBinds binds, Map<String, IModule> modules,
						  @Nullable Action0 startLastModules) throws Exception {
		// SM 注册、订阅需要等网络应答。先独占启动权，成功后才允许 Redirect 等待直连就绪。
		if (!registration.compareAndSet(RegistrationState.eNew, RegistrationState.eRegistering))
			throw new IllegalStateException("ProviderApp.startLast() already called.");
		try {
			lock();
			try {
				buildProviderModuleBinds(binds, modules);
			} finally {
				unlock();
			}
			requireProviderImplement().registerModulesAndSubscribeLinkd();
		} catch (Throwable e) {
			registration.set(RegistrationState.eNew);
			throw e;
		}
		registration.set(RegistrationState.eRegistered);
		providerService.bindEarlyLinks();

		// SM 回投持 ProviderDirectService 锁读取模块，selector 关闭连接也要取该锁。
		// 这些启动步骤可能在事务中等待 selector 收发 GlobalCoordinator 请求，不能持有 ProviderApp 锁。
		zeze.getTimer().start();
		zeze.getSafeBatch().start();
		if (startLastModules != null)
			startLastModules.run();
		if (providerImplement instanceof ProviderWithOnline provider) {
			var online = provider.getOnline();
			if (online == null)
				throw new IllegalStateException("ProviderWithOnline online is not initialized");
			online.startAfter();
		}

		// 就绪发布和首次通知与 setDisableChoiceFromLinks 串行，避免覆盖运行期的选择开关。
		lock();
		try {
			setUserDisableChoice(providerService.isInitDisableChoice());
			isOnlineReady = true;
			providerService.trySetLinkChoice();
		} finally {
			unlock();
		}
		startLoginQueueAgent();
	}

	private void startLoginQueueAgent() throws Exception {
		var load = requireProviderImplement().getLoad();
		if (load == null)
			return;
		var agent = load.ensureLoginQueueAgent();
		if (agent != null)
			agent.start();
	}
}
