package Game;

import java.util.Objects;
import org.jspecify.annotations.Nullable;
import java.nio.file.Files;
import java.nio.file.Paths;
import Zeze.Arch.Gen.GenModule;
import Zeze.Arch.LoadConfig;
import Zeze.Arch.ProviderApp;
import Zeze.Arch.ProviderModuleBinds;
import Zeze.Builtin.Provider.BKick;
import Zeze.Collections.DepartmentTree;
import Zeze.Collections.LinkedMap;
import Zeze.Component.TimerContext;
import Zeze.Component.TimerHandle;
import Zeze.Component.TimerSpec;
import Zeze.Config;
import Zeze.Game.ProviderDirectWithTransmit;
import Zeze.Game.ProviderWithOnline;
import Zeze.Transaction.Transaction;
import Zeze.Util.JsonReader;
import Zeze.Util.TaskSpec;
import static Zeze.Util.Args.requireInt;
import static Zeze.Util.Args.requireValue;

public final class App extends AbstractApp {
	private static final Singleton<App> singleton = new Singleton<>();

	public static App getInstance() {
		return singleton.get();
	}

	/**
	 * @return 生成模式的源码根（已生成Redirect源码，不进入正常启动）；null=正常启动。
	 */
	public static @Nullable String startInstance(String[] args) throws Exception {
		var genFileSrcRoot = parseGenFileSrcRoot(args);
		if (genFileSrcRoot != null) {
			generateRedirectSources(genFileSrcRoot);
			return genFileSrcRoot;
		}
		singleton.start(() -> create(args), App::start);
		return null;
	}

	public static void stopInstance() throws Exception {
		singleton.stop();
	}

	/** 解析生成模式参数；不构造 Application，不读取 server.xml。 */
	public static @Nullable String parseGenFileSrcRoot(String[] args) {
		String genFileSrcRoot = System.getProperty("GenFileSrcRoot");
		for (int i = 0; i < args.length; ++i) {
			if ("-GenFileSrcRoot".equals(args[i]))
				genFileSrcRoot = requireValue(args, ++i, "-GenFileSrcRoot");
		}
		return genFileSrcRoot;
	}

	/** 离线生成 Redirect 子类源码（不构造 Game.App 实例）。 */
	public static void generateRedirectSources(String genFileSrcRoot) {
		GenModule.instance.generateRedirectSources(genFileSrcRoot, App.class, moduleClasses(),
				Boolean.getBoolean("GenFileTryCompile"));
	}

	public final ProviderWithOnline Provider;
	public final ProviderApp ProviderApp;
	public final ProviderDirectWithTransmit ProviderDirect;
	public final LinkedMap.Module LinkedMapModule;
	public final DepartmentTree.Module DepartmentTreeModule;

	@Nullable String coldTimerId;
	public int counterColdTimer;

	public ProviderWithOnline getProvider() {
		return Provider;
	}

	private static LoadConfig LoadConfig() {
		try {
			byte[] bytes = Files.readAllBytes(Paths.get("linkd.json"));
			return new JsonReader().buf(bytes).parse(LoadConfig.class);
		} catch (Exception e) {
			// e.printStackTrace();
		}
		return new LoadConfig();
	}

	public static App create(String[] args) throws Exception {
		int serverId = -1;
		int providerDirectPort = -1;
		for (int i = 0; i < args.length; ++i) {
			switch (args[i]) {
			case "-ServerId":
				serverId = requireInt(args, ++i, "-ServerId");
				break;
			case "-ProviderDirectPort":
				providerDirectPort = requireInt(args, ++i, "-ProviderDirectPort");
				break;
			case "-GenFileSrcRoot":
				requireValue(args, ++i, "-GenFileSrcRoot");
				break;
			}
		}
		return create(serverId, providerDirectPort);
	}

	public static App create(int serverId, int providerDirectPort) throws Exception {
		return create(Config.load("server.xml"), serverId, providerDirectPort);
	}

	/** 使用调用方提供的配置创建应用实例，serverId 与监听端口仍可由参数覆盖。 */
	public static App create(Config config, int serverId, int providerDirectPort) throws Exception {
		if (serverId != -1) {
			config.setServerId(serverId); // replace from args
		}
		var commitService = config.getServiceConf("Zeze.Dbh2.Commit");
		if (commitService != null) {
			commitService.forEachAcceptor(a -> {
				if (a.getPort() != 0) // 端口 0 由系统动态分配。
					a.setPort(a.getPort() + config.getServerId());
			});
		}
		if (providerDirectPort != -1) {
			final int port = providerDirectPort;
			config.getServiceConfMap().get("ServerDirect").forEachAcceptor((a) -> a.setPort(port));
		}
		var core = new Core(config);
		try {
			var provider = new ProviderWithOnline();
			provider.setControlKick(BKick.eControlReportClient);
			var providerDirect = new ProviderDirectWithTransmit();
			var providerApp = new ProviderApp(core.Zeze, provider, core.Server,
					"Game.Server.Module#",
					providerDirect, core.ServerDirect, "Game.Linkd", LoadConfig());
			return assemble(new App(core, provider, providerDirect, providerApp));
		} catch (Throwable e) {
			core.Zeze.closeUninitialized(e);
			throw e;
		}
	}

	private App(Core core, ProviderWithOnline provider,
				ProviderDirectWithTransmit providerDirect,
				ProviderApp providerApp) throws Exception {
		super(core, null, provider::create);
		this.Provider = provider;
		this.ProviderDirect = providerDirect;
		this.ProviderApp = providerApp;
		this.LinkedMapModule = new LinkedMap.Module(Zeze);
		this.DepartmentTreeModule = new DepartmentTree.Module(Zeze, LinkedMapModule);
		Zeze.getTimer().initializeOnlineTimer(ProviderApp);
		afterApplicationStop(() -> LinkedMapModule.UnRegisterZezeTables(Zeze));
		afterApplicationStop(() -> DepartmentTreeModule.UnRegisterZezeTables(Zeze));
	}

	public void start() throws Exception {
		startManaged(() -> {
			startModules();
			startComponent(Provider::start, Provider::stop);
			startService();
			ProviderApp.startLast(ProviderModuleBinds.load(), modules);

			counterColdTimer = 0;
			onStop(this::cancelColdTimer);
			var result = TaskSpec.ofProcedure(Zeze.newProcedure(() -> {
				var id = Zeze.getTimer().schedule(TimerSpec.ofDelay(2000).period(2000), ColdTimer.class, new BKick());
				Transaction.whileCommit(() -> coldTimerId = id);
				return 0;
			}, "coldTimer")).call();
			if (result != 0)
				throw new IllegalStateException("coldTimer failed: " + result);
		});
	}

	private void cancelColdTimer() {
		var timerId = coldTimerId;
		if (timerId != null) {
			var result = TaskSpec.ofProcedure(Zeze.newProcedure(() -> {
				Zeze.getTimer().cancel(timerId);
				return 0;
			}, "cancelColdTimer")).call();
			if (result != 0)
				throw new IllegalStateException("cancelColdTimer failed: " + result);
			coldTimerId = null;
		}
	}

	public static class ColdTimer implements TimerHandle {
		@Override
		public void onTimer(TimerContext context) throws Exception {
			var app = (Game.App)Objects.requireNonNull(context.timer.getZeze().getAppBase());
			var buf = (BKick)context.customData;
			//noinspection DataFlowIssue
			if (buf.getCode() != app.counterColdTimer)
				throw new RuntimeException("XYZ verify cold timer error." + buf.getCode() + " counter=" + app.counterColdTimer);
			buf.setCode(app.counterColdTimer + 1);
			Transaction.whileCommit(() -> app.counterColdTimer += 1);
		}
	}
}
