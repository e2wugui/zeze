package demo;

import Zeze.DynamicFixtures;
import Zeze.Metadata.Schema;
import Zeze.Builtin.Collections.Queue.QueueValue;
import Zeze.Builtin.Timer.OnlineTimerData;
import Zeze.Builtin.Timer.TimerCustomData;

import java.util.Objects;
import java.io.File;
import Benchmark.ABasicSimpleAddOneThread;
import Zeze.Application;
import Zeze.Arch.LoadConfig;
import Zeze.Arch.ProviderApp;
import Zeze.Arch.ProviderDirectService;
import Zeze.Arch.ProviderModuleBinds;
import Zeze.Arch.ProviderService;
import Zeze.Collections.BoolList;
import Zeze.Collections.LinkedMap;
import Zeze.Component.TestBean;
import Zeze.Config;
import Zeze.Game.Bag;
import Zeze.Game.ProviderDirectWithTransmit;
import Zeze.Game.ProviderWithOnline;
import Zeze.Netty.FreeMarker;
import Zeze.Netty.HttpServer;
import Zeze.Netty.Thymeleaf;
import Zeze.Services.Daemon;
import Zeze.Services.RocketMQ.Producer;
import org.apache.rocketmq.client.ClientConfig;
import org.jspecify.annotations.Nullable;

public class App extends AbstractApp {
	public static void main(String[] args) throws Exception {
		System.err.println(System.getProperties().get("user.dir"));
		var instance = startInstance();
		int i = 0;
		if (args.length == 0) {
			//noinspection InfiniteLoopStatement
			while (true) {
				//noinspection BusyWait
				Thread.sleep(1000);
				var result = instance.Zeze.newProcedure(() -> {
					instance.demo_Module1.getTable1().get(1L);
					return 0L;
				}, "Global Access").call();
				++i;
				System.err.println(i + "-" + result);
			}
		}
		//stopInstance();
	}

	private static final Singleton<App> singleton = new Singleton<>();

	public static App getInstance() {
		return singleton.get();
	}

	public static App startInstance() throws Exception {
		return singleton.start(() -> create(Config.load("./zeze.xml"), 10000), App::startSession);
	}

	public static App startInstance(Config config) throws Exception {
		return singleton.start(() -> create(config), App::startSession);
	}

	private void startSession() throws Exception {
		start();
		harness.TestEnvLauncherListener.closeWithSession(this::stop);
	}

	public static void stopInstance() throws Exception {
		singleton.stop();
	}

	private final int httpPort;
	public final ProviderWithOnline provider;
	public final ProviderApp providerApp;
	public final HttpServer HttpServer;
	public final BoolList.Module BoolListModule;
	public final LinkedMap.Module LinkedMapModule;
	public final Bag.Module BagModule;
	public final Producer RocketMQProducer;

	@Override
	public HttpServer getHttpServer() {
		return Objects.requireNonNull(super.getHttpServer());
	}

	public static class MyHttpServer extends HttpServer {
		private final @Nullable FreeMarker freeMarker;

		public MyHttpServer(Application zeze) throws Exception {
			super(zeze);
			var webDir = new File("web");
			freeMarker = webDir.isDirectory() ? new FreeMarker(webDir) : null;
		}

		@Override
		public @Nullable FreeMarker getFreeMarker() {
			return freeMarker;
		}

		@Override
		public @Nullable Thymeleaf getThymeleaf() {
			return super.getThymeleaf(); //TODO
		}
	}

	private static void adjustTableConf(Config.TableConf conf) {
		if (conf.getRealCacheCapacity() < ABasicSimpleAddOneThread.AddCount) {
			conf.setCacheCapacity(ABasicSimpleAddOneThread.AddCount);
			conf.setCacheFactor(1.0f);
		}
	}

	public static App create() throws Exception {
		return create(Config.load("./zeze.xml"));
	}

	public static App create(Config config) throws Exception {
		return create(config, 0);
	}

	public static App create(Config config, int httpPort) throws Exception {
		System.setProperty(Daemon.propertyNameClearInUse, "true");
		// 普通性能测试需要大缓存。显式配置的表保留自己的容量和倍率。
		adjustTableConf(config.getDefaultTableConf());
		var core = new Core(harness.TestDatabaseConfig.apply(config));
		try {
			var provider = new ProviderWithOnline();
			var providerApp = new ProviderApp(core.Zeze, provider,
					new ProviderService("Server", core.Zeze), "DemoApp#", new ProviderDirectWithTransmit(),
					new ProviderDirectService("ServerDirect", core.Zeze), "DemoLinkd", new LoadConfig());
			var httpServer = new MyHttpServer(core.Zeze);
			return assemble(new App(core, provider, providerApp, httpServer, httpPort));
		} catch (Throwable e) {
			core.Zeze.closeUninitialized(e);
			throw e;
		}
	}

	private App(Core core, ProviderWithOnline provider, ProviderApp providerApp, HttpServer httpServer, int httpPort) throws Exception {
		super(core, httpServer, provider::create);
		this.httpPort = httpPort;
		this.provider = provider;
		this.providerApp = providerApp;
		this.HttpServer = httpServer;
		DynamicFixtures.collections(Zeze);
		Zeze.registerExtensions(Schema.module()
				.extend(QueueValue.REGISTRY, Bean1.SCHEMA)
				.extend(TimerCustomData.REGISTRY, TestBean.SCHEMA)
				.extend(OnlineTimerData.REGISTRY, TestBean.SCHEMA)
				.build().extensions());
		HttpServer.enableHttpSession(); // 点亮 Netty.HttpSession Cookie 会话（含表注册）；需在 initialize 之后、start 之前
		LinkedMapModule = new LinkedMap.Module(Zeze);
		BoolListModule = new BoolList.Module(Zeze);
		BagModule = new Bag.Module(providerApp, null);
		RocketMQProducer = new Producer(Zeze, "testRocketMQ", new ClientConfig());
		afterApplicationStop(() -> RocketMQProducer.UnRegisterZezeTables(Zeze));
		afterApplicationStop(() -> BagModule.UnRegisterZezeTables(Zeze));
		afterApplicationStop(() -> LinkedMapModule.UnRegisterZezeTables(Zeze));
		afterApplicationStop(BoolListModule::UnRegister);
		onStop(RocketMQProducer::stop);
	}

	public void start() throws Exception {
		startManaged(() -> {
			startComponent(provider::start, provider::stop);
			startModules();
			startHttp(null, httpPort);
			Zeze.endStart();
			startService();
			providerApp.startLast(ProviderModuleBinds.load(""), modules);
		});
	}
}
