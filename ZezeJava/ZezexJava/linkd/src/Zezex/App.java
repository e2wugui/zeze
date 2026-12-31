package Zezex;

import java.nio.file.Files;
import java.nio.file.Paths;
import Zeze.Arch.LinkdApp;
import Zeze.Arch.LinkdProvider;
import Zeze.Arch.LoadConfig;
import Zeze.Config;
import Zeze.Netty.HttpServer;
import Zeze.Services.ReloadClassServer;
import Zeze.Services.RunClassServer;
import Zeze.Util.JsonReader;
import static Zeze.Util.Args.requireInt;

public final class App extends AbstractApp {
	private static final Singleton<App> singleton = new Singleton<>();

	public static App getInstance() {
		return singleton.get();
	}

	public static App startInstance(String[] args) throws Exception {
		return singleton.startFresh(() -> create(args), App::start);
	}

	public static void stopInstance() throws Exception {
		singleton.stop();
	}

	public final LinkdProvider LinkdProvider;
	public final LinkdApp LinkdApp;
	public final HttpServer httpServer;
	private final int webSocketPort;

	public HttpServer getHttpServer() {
		return httpServer;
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
		int linkPort = -1;
		int providerPort = -1;
		int webSocketPort = 0;
		for (int i = 0; i < args.length; ++i) {
			switch (args[i]) {
			case "-WebSocketPort":
				webSocketPort = requireInt(args, ++i, "-WebSocketPort");
				break;
			case "-LinkPort":
				linkPort = requireInt(args, ++i, "-LinkPort");
				break;
			case "-ProviderPort":
				providerPort = requireInt(args, ++i, "-ProviderPort");
				break;
			}
		}
		return create(Config.load("linkd.xml"), -1, linkPort, providerPort, webSocketPort);
	}

	public static App create(int serverId, int linkPort, int providerPort) throws Exception {
		return create(Config.load("linkd.xml"), serverId, linkPort, providerPort);
	}

	/** 使用调用方提供的配置创建应用实例，serverId 与监听端口仍可由参数覆盖。 */
	public static App create(Config config, int serverId, int linkPort, int providerPort) throws Exception {
		return create(config, serverId, linkPort, providerPort, 0);
	}

	public static App create(Config config, int serverId, int linkPort, int providerPort, int webSocketPort) throws Exception {
		if (linkPort < -1 || linkPort > 65535 || providerPort < -1 || providerPort > 65535
				|| webSocketPort < 0 || webSocketPort > 65535)
			throw new IllegalArgumentException("Invalid listener port");
		if (serverId != -1)
			config.setServerId(serverId);
		if (linkPort != -1) {
			config.getServiceConfMap().get("LinkdService").forEachAcceptor((a) -> a.setPort(linkPort));
		}
		if (providerPort != -1) {
			config.getServiceConfMap().get("ProviderService").forEachAcceptor((a) -> a.setPort(providerPort));
		}
		return createApp(config, core -> {
			var linkdProvider = new LinkdProvider();
			var linkdApp = new LinkdApp("Game.Linkd", core.Zeze, linkdProvider, core.ProviderService, core.LinkdService, LoadConfig());
			var httpServer = new HttpServer(core.Zeze);
			return new App(core, linkdProvider, linkdApp, httpServer, webSocketPort);
		});
	}

	private App(Core core, LinkdProvider linkdProvider, LinkdApp linkdApp, HttpServer httpServer, int webSocketPort) throws Exception {
		super(core);
		this.LinkdProvider = linkdProvider;
		this.LinkdApp = linkdApp;
		this.httpServer = httpServer;
		this.webSocketPort = webSocketPort;
	}

	public void start() throws Exception {
		startManaged(() -> {
			startModules();
			// /reloadClass 和 /runClass 能执行上传的代码。生产环境应移除或限制在可信管理网络。
			new ReloadClassServer(httpServer, "/reloadClass", "upload", "filename").start();
			new RunClassServer(httpServer, "/runClass", "clazz", "filename");
			LinkdService.getConfig().setHttpServer(httpServer);
			startComponent(() -> httpServer.start(null, webSocketPort, Integer.getInteger("zeze.http.threads", 2)).sync(), httpServer::close);
			startService();
			startComponent(() -> LinkdApp.registerService(null, httpServer.getPort()), LinkdApp::stop);
		});
	}
}
