package Zeze;

import java.lang.reflect.Modifier;
import java.nio.file.Files;
import java.nio.file.Path;
import Zeze.Arch.Gen.GenModule;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import Zeze.Net.Acceptor;
import Zeze.Net.Service;
import Zeze.Net.ServiceConf;
import Zeze.Util.Action0;
import Zeze.Util.Task;
import harness.Fast;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * 验证重建后的 App 生命周期契约：
 * - 生成的 AbstractApp 字段为 public final 且不带 @Nullable；
 * - Application.stop 幂等转入 eStopped 并拒绝后续 start；
 * - App 实例为一次性对象（stop 幂等，stop 后禁止再次 start）；
 * - 构造组装失败时干净抛出异常且不残留状态；
 * - Game.App.generateRedirectSources 离线生成无需构造 App 实例。
 */
@Fast
public class TestAppLifecycleContract {
	@TempDir
	Path tempDir;

	@Test
	public void generatedAbstractAppFieldsArePublicFinalNonNull() throws Exception {
		for (var name : new String[]{"Zeze", "TestServer", "demo_Module1", "demo_web"}) {
			var field = demo.AbstractApp.class.getDeclaredField(name);
			int mod = field.getModifiers();
			Assertions.assertTrue(Modifier.isPublic(mod) && Modifier.isFinal(mod),
					"demo.AbstractApp." + name + " 须为 public final");
			Assertions.assertFalse(field.getAnnotatedType().isAnnotationPresent(Nullable.class),
					"demo.AbstractApp." + name + " 不得标 @Nullable");
		}
		for (var name : new String[]{"Zeze", "Server", "ServerDirect", "Game_Login", "Game_Rank"}) {
			var field = Game.AbstractApp.class.getDeclaredField(name);
			int mod = field.getModifiers();
			Assertions.assertTrue(Modifier.isPublic(mod) && Modifier.isFinal(mod),
					"Game.AbstractApp." + name + " 须为 public final");
			Assertions.assertFalse(field.getAnnotatedType().isAnnotationPresent(Nullable.class),
					"Game.AbstractApp." + name + " 不得标 @Nullable");
		}
		Assertions.assertThrows(NoSuchMethodException.class, () -> AppBase.class.getDeclaredMethod("getHttpServer"));
		Assertions.assertThrows(NoSuchMethodException.class, () -> AppBase.class.getDeclaredMethod("requireHttpServer"));
		for (var method : List.of("wireModules", "startModules", "startLastModules", "stopBeforeModules")) {
			Assertions.assertTrue(Modifier.isProtected(AppBase.class.getDeclaredMethod(method).getModifiers()), method);
			Assertions.assertThrows(NoSuchMethodException.class, () -> Game.AbstractApp.class.getDeclaredMethod(method));
		}
		Assertions.assertNotNull(demo.AbstractApp.class.getDeclaredMethod("getHttpServer"));
		Assertions.assertThrows(NoSuchMethodException.class, () -> Game.AbstractApp.class.getDeclaredMethod("getHttpServer"));
	}

	@Test
	public void stopBeforeStartTransitionsToStoppedIdempotently() throws Exception {
		var config = new Config();
		config.setServiceManager("disable");
		config.setNoDatabase(true);
		var zeze = new Application("CloseUninitializedTest", config);
		Assertions.assertEquals(Application.StartState.eUninitialized, zeze.getStartState());

		zeze.stop();
		zeze.stop(); // 幂等
		Assertions.assertEquals(Application.StartState.eStopped, zeze.getStartState());
		Assertions.assertThrows(IllegalStateException.class, zeze::start);
	}

	@Test
	public void demoAppIsSingleUseWithIdempotentStop() throws Exception {
		var config = new Config();
		int serverId = harness.FastServerIds.APP_LIFECYCLE_CONTRACT_ID;
		config.setServerId(serverId);
		config.setGlobalCoordinatorHostNameOrAddress("");
		var dbConf = new Config.DatabaseConf();
		dbConf.setName("");
		dbConf.setDatabaseType(Config.DbType.Memory);
		dbConf.setDatabaseUrl("app_lifecycle_contract_" + serverId);
		config.getDatabaseConfMap().put("", dbConf);
		var app = demo.App.create(config);
		try {
			Assertions.assertNotNull(app.Zeze);
			Assertions.assertNotNull(app.TestServer);
			Assertions.assertNotNull(app.demo_Module1);
			Assertions.assertNotNull(app.providerApp);
			Assertions.assertNotNull(app.HttpServer);
			Assertions.assertSame(app.Zeze, app.getZeze());
			app.stop();
			app.stop(); // 幂等
			var field = app.RocketMQProducer.getClass().getDeclaredField("checkExecutor");
			field.setAccessible(true);
			Assertions.assertNull(field.get(app.RocketMQProducer));
			var overload = Objects.requireNonNull(app.provider.getLoad()).getOverload();
			var pools = overload.getClass().getDeclaredField("threadPools");
			pools.setAccessible(true);
			Assertions.assertTrue(((List<?>)pools.get(overload)).isEmpty());
			Assertions.assertEquals(Application.StartState.eStopped, app.Zeze.getStartState());
			Assertions.assertThrows(IllegalStateException.class, app::start);
		} finally {
			app.stop();
		}
	}

	@Test
	public void demoAppCreateRejectsMissingServiceManager() {
		var config = new Config();
		config.setServerId(harness.FastServerIds.APP_LIFECYCLE_CONTRACT_ID);
		config.setServiceManager("disable");
		config.setNoDatabase(true);
		var service = new ServiceConf();
		config.getServiceConfMap().put("TestServer", service);
		var ex = Assertions.assertThrows(IllegalStateException.class, () -> demo.App.create(config));
		Assertions.assertTrue(ex.getMessage().contains("ServiceManager"), ex.getMessage());
		Assertions.assertSame(service, new Service("TestServer", config).getConfig());
	}

	@Test
	public void generateRedirectSourcesWorksWithoutAppInstance() throws Exception {
		Game.App.generateRedirectSources(tempDir.toString());
		var file = tempDir.resolve(GenModule.REDIRECT_PREFIX
				+ Game.Rank.ModuleRank.class.getName().replace('.', '_') + ".java");
		Assertions.assertTrue(Files.size(file) > 0, "离线生成文件不能为空");
	}

	private static final class TestApp extends AppBase {
		private final Application application;

		TestApp() throws Exception {
			this(false);
		}

		TestApp(boolean database) throws Exception {
			var config = new Config();
			config.setServiceManager("disable");
			config.setServerId(harness.FastServerIds.APP_LIFECYCLE_CONTRACT_ID);
			config.setNoDatabase(!database);
			if (database) {
				config.setTakeoverMode("off");
				var db = new Config.DatabaseConf();
				db.setDatabaseType(Config.DbType.Memory);
				db.setDatabaseUrl("managed_stop_guard_" + config.getServerId());
				config.getDatabaseConfMap().put("", db);
			}
			application = new Application("ManagedLifecycle", config, this);
		}

		@Override
		public Application getZeze() {
			return application;
		}

		private Action0 startup = this::startModules;
		final List<String> events = new ArrayList<>();

		void start(Action0 action) throws Exception {
			getLifecycleLock().lock();
			try {
				startup = action;
				start();
			} finally {
				getLifecycleLock().unlock();
			}
		}

		@Override
		protected void onStart() throws Exception {
			startup.run();
		}
	}

	public static class AssemblyModule implements IModule {
		@Override public String getFullName() { return "test.first"; }
		@Override public String getName() { return "first"; }
		@Override public int getId() { return 1; }
	}

	public static class FirstModule extends AssemblyModule {
		private final List<String> events;

		public FirstModule(TestApp app) {
			events = app.events;
		}

		@Override public String getFullName() { return "test.module" + getId(); }
		@Override public void Register() { events.add("register" + getId()); }
		@Override public void Initialize() { events.add("init" + getId()); }
		@Override public void Start() { events.add("start" + getId()); }
		@Override public void StartLast() { events.add("last" + getId()); }
		@Override public void StopBefore() { events.add("before" + getId()); }
		@Override public void Stop() { events.add("stop" + getId()); }
	}

	public static final class SecondModule extends FirstModule {
		public SecondModule(TestApp app) { super(app); }
		@Override public int getId() { return 2; }
	}

	@Test
	void moduleLifecycleUsesOneOrderAndStopsInReverse() throws Exception {
		try (var app = new TestApp()) {
			var created = app.createModules(new Class<?>[]{FirstModule.class, SecondModule.class});
			Assertions.assertThrows(IllegalStateException.class, () -> app.setModules(new AssemblyModule()));
			Assertions.assertThrows(IllegalStateException.class, app::startLastModules);
			app.wireModules();
			created[0] = created[1]; // 装配后修改构造期数组不影响生命周期
			app.start(() -> {
				app.startModules();
				app.startLastModules();
			});
			app.stopBeforeModules();
			app.stopBeforeModules();
			app.stop();
			Assertions.assertEquals(List.of("register1", "register2", "init1", "init2",
					"start1", "start2", "last1", "last2", "before2", "before1", "stop2", "stop1"), app.events);
		}
	}

	@Test
	void moduleStartupRejectsOutOfOrderAndReentrantCalls() throws Exception {
		try (var app = new TestApp()) {
			app.setModules(new FirstModule(app) {
				@Override
				public void Start() {
					super.Start();
					Assertions.assertThrows(IllegalStateException.class, app::startModules);
					Assertions.assertThrows(IllegalStateException.class, app::startLastModules);
					Assertions.assertThrows(IllegalStateException.class, app::stop);
					app.registerCleanup(() -> app.events.add("cleanup"));
				}

				@Override
				public void StartLast() {
					super.StartLast();
					Assertions.assertThrows(IllegalStateException.class, app::startLastModules);
				}
			});
			app.wireModules();
			app.start(() -> {
				Assertions.assertThrows(IllegalStateException.class, app::startLastModules);
				app.startModules();
				Assertions.assertThrows(IllegalStateException.class, app::startModules);
				app.startLastModules();
				Assertions.assertThrows(IllegalStateException.class, app::startModules);
			});
			app.stop();
			Assertions.assertEquals(List.of("register1", "init1", "start1", "last1", "before1", "cleanup", "stop1"),
					app.events);
		}
	}

	@Test
	void moduleStartupCanSkipLastPhase() throws Exception {
		try (var app = new TestApp()) {
			app.setModules(new FirstModule(app));
			app.wireModules();
			app.start(app::startModules);
			Assertions.assertTrue(app.isRunning());
			app.stop();
			Assertions.assertEquals(List.of("register1", "init1", "start1", "stop1"), app.events);
		}
	}

	@Test
	void emptyModulePhasesStillRunAtMostOnce() throws Exception {
		try (var app = new TestApp()) {
			app.start(() -> {
				Assertions.assertThrows(IllegalStateException.class, app::startLastModules);
				app.startModules();
				Assertions.assertThrows(IllegalStateException.class, app::startModules);
				app.startLastModules();
				Assertions.assertThrows(IllegalStateException.class, app::startLastModules);
			});
		}
	}

	@Test
	void missingModuleStartupRollsBackComponents() throws Exception {
		try (var app = new TestApp()) {
			app.setModules(new FirstModule(app));
			app.wireModules();
			Assertions.assertThrows(IllegalStateException.class, () -> app.start(() ->
					app.startComponent(() -> app.events.add("service"), () -> app.events.add("close"))));
			Assertions.assertEquals(List.of("register1", "init1", "service", "close"), app.events);
			Assertions.assertThrows(IllegalStateException.class, app::start);
		}
	}

	@Test
	void caughtModuleFailureStillRollsBackAttemptedPhases() throws Exception {
		for (boolean failLast : new boolean[]{false, true}) {
			try (var app = new TestApp()) {
				var failure = new IllegalArgumentException();
				app.setModules(new FirstModule(app) {
					@Override
					public void Start() {
						super.Start();
						if (!failLast)
							throw failure;
					}

					@Override
					public void StartLast() {
						super.StartLast();
						throw failure;
					}
				}, new SecondModule(app));
				app.wireModules();
				app.events.clear();
				Assertions.assertThrows(IllegalStateException.class, () -> app.start(() -> {
					Assertions.assertSame(failure, Assertions.assertThrows(IllegalArgumentException.class, () -> {
						app.startModules();
						app.startLastModules();
					}));
				}));
				Assertions.assertEquals(failLast
						? List.of("start1", "start2", "last1", "before1", "stop2", "stop1")
						: List.of("start1", "stop1"), app.events);
			}
		}
	}

	@Test
	void manualModulesNotifyOnceAndCollectFailures() throws Exception {
		try (var app = new TestApp()) {
			var first = new IllegalStateException("first");
			var second = new IllegalStateException("second");
			app.setModules(new AssemblyModule() {
				@Override public void StopBefore() { throw first; }
			}, new AssemblyModule() {
				@Override public String getFullName() { return "test.second"; }
				@Override public void StopBefore() { throw second; }
			});
			Assertions.assertThrows(IllegalStateException.class, () -> app.createModules(new Class<?>[0]));
			app.wireModules();
			app.start(() -> {
				app.startModules();
				app.startLastModules();
			});
			Assertions.assertSame(second, Assertions.assertThrows(IllegalStateException.class, app::stopBeforeModules));
			Assertions.assertArrayEquals(new Throwable[]{first}, second.getSuppressed());
			app.stopBeforeModules();
		}
	}

	@Test
	void stopAutomaticallyPairsBothModulePhases() throws Exception {
		try (var app = new TestApp()) {
			app.setModules(new FirstModule(app), new SecondModule(app));
			app.wireModules();
			app.start(() -> {
				app.startModules();
				app.startLastModules();
				Assertions.assertThrows(IllegalStateException.class, app::startLastModules);
			});
			app.events.clear();
			app.stop();
			Assertions.assertEquals(List.of("before2", "before1", "stop2", "stop1"), app.events);
		}
	}

	@Test
	void failedStartLastOnlyUnwindsAttemptedModules() throws Exception {
		try (var app = new TestApp()) {
			var failure = new IllegalStateException("last");
			var beforeFailure = new IllegalStateException("before");
			app.setModules(new FirstModule(app) {
				@Override public void StartLast() { throw failure; }
				@Override public void StopBefore() { super.StopBefore(); throw beforeFailure; }
			}, new SecondModule(app));
			app.wireModules();
			Assertions.assertSame(failure, Assertions.assertThrows(IllegalStateException.class, () -> app.start(() -> {
				app.startModules();
				app.events.clear();
				app.startLastModules();
			})));
			Assertions.assertArrayEquals(new Throwable[]{beforeFailure}, failure.getSuppressed());
			Assertions.assertEquals(List.of("before1", "stop2", "stop1"), app.events);
		}
	}

	@Test
	void managedRuntimeCannotBypassAssembly() throws Exception {
		try (var app = new TestApp()) {
			var zeze = app.getZeze();
			Assertions.assertSame(app, zeze.getAppBase());
			app.createModules(new Class<?>[]{AssemblyModule.class});
			Assertions.assertThrows(IllegalStateException.class, app::start);
			Assertions.assertThrows(IllegalStateException.class, zeze::start);
			Assertions.assertEquals(Application.StartState.eUninitialized, zeze.getStartState());
			app.wireModules();
			Assertions.assertThrows(IllegalStateException.class, () -> app.wireModules());
			var stopped = new AtomicInteger();
			app.registerCleanup(stopped::incrementAndGet);
			zeze.start();
			zeze.stop();
			Assertions.assertEquals(1, stopped.get());
			Assertions.assertThrows(IllegalStateException.class, app::start);
		}
	}

	@Test
	void transactionCannotPartiallyStopManagedComponents() throws Exception {
		Task.tryInitThreadPool();
		try (var app = new TestApp(true)) {
			var stopped = new AtomicInteger();
			app.registerCleanup(stopped::incrementAndGet);
			app.start();
			var zeze = app.getZeze();
			Assertions.assertEquals(0, zeze.newProcedure(() -> {
				Assertions.assertThrows(IllegalStateException.class, app::stop);
				Assertions.assertThrows(IllegalStateException.class, zeze::stop);
				return 0;
			}, "managedStopGuard").call());
			Assertions.assertEquals(0, stopped.get());
			Assertions.assertTrue(zeze.isStart());
			app.stop();
			Assertions.assertEquals(1, stopped.get());
		}
	}

	@Test
	void allModulesAreVisibleBeforeRegistrationAndFailureIsTerminal() throws Exception {
		try (var app = new TestApp()) {
			var sibling = new AssemblyModule();
			var expected = new IllegalStateException("initialize");
			var probe = new IModule() {
				@Override public String getFullName() { return "test.probe"; }
				@Override public String getName() { return "probe"; }
				@Override public int getId() { return 2; }

				@Override
				public void Register() {
					Assertions.assertSame(sibling, app.getModules().get(sibling.getFullName()));
					Assertions.assertThrows(IllegalStateException.class, app::start);
					Assertions.assertThrows(IllegalStateException.class, () -> app.wireModules());
				}

				@Override
				public void Initialize() {
					Assertions.assertSame(sibling, app.getModules().get(sibling.getFullName()));
					throw expected;
				}
			};
			app.setModules(probe, sibling);
			Assertions.assertThrows(IllegalStateException.class, app::start);
			Assertions.assertSame(expected, Assertions.assertThrows(IllegalStateException.class, app::wireModules));
			Assertions.assertThrows(IllegalStateException.class, app::start);
			Assertions.assertThrows(IllegalStateException.class, () -> app.wireModules());
		}
	}

	@Test
	void partiallyStartedComponentAndEarlierComponentsAreAllStopped() throws Exception {
		var app = new TestApp();
		var events = new ArrayList<String>();
		var failure = new IllegalArgumentException("module startup");
		var cleanup = new IllegalStateException("module cleanup");
		var thrown = Assertions.assertThrows(IllegalArgumentException.class, () -> app.start(() -> {
			app.startComponent(() -> events.add("start1"), () -> events.add("stop1"));
			app.startComponent(() -> {
				events.add("start2");
				throw failure;
			}, () -> {
				events.add("stop2");
				throw cleanup;
			});
		}));
		Assertions.assertSame(failure, thrown);
		Assertions.assertArrayEquals(new Throwable[]{cleanup}, thrown.getSuppressed());
		app.stop();
		Assertions.assertEquals(List.of("start1", "start2", "stop2", "stop1"), events);
		Assertions.assertEquals(Application.StartState.eStopped, app.getZeze().getStartState());
		Assertions.assertThrows(IllegalStateException.class, () -> app.start(() -> {}));
	}

	@Test
	void stopPreservesFailuresAndStopsApplication() throws Exception {
		var app = new TestApp();
		var first = new IllegalStateException("first");
		var second = new IllegalStateException("second");
		app.start(() -> {
			app.registerCleanup(() -> { throw second; });
			app.registerCleanup(() -> { throw first; });
		});
		Assertions.assertSame(first, Assertions.assertThrows(IllegalStateException.class, app::stop));
		Assertions.assertArrayEquals(new Throwable[]{second}, first.getSuppressed());
		Assertions.assertEquals(Application.StartState.eStopped, app.getZeze().getStartState());
		app.stop();
	}

	@Test
	void concurrentStartsAndStopsRunOnce() throws Exception {
		var app = new TestApp();
		var starts = new AtomicInteger();
		var stops = new AtomicInteger();
		try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
			for (Action0 action : List.<Action0>of(
					() -> app.start(() -> app.startComponent(starts::incrementAndGet, stops::incrementAndGet)),
					app::stop)) {
				var calls = new ArrayList<java.util.concurrent.Future<?>>();
				for (int i = 0; i < 12; ++i)
					calls.add(executor.submit(() -> { action.run(); return null; }));
				for (var call : calls)
					call.get(10, TimeUnit.SECONDS);
			}
		} finally {
			app.stop();
		}
		Assertions.assertEquals(1, starts.get());
		Assertions.assertEquals(1, stops.get());
		Assertions.assertThrows(IllegalStateException.class, () -> app.start(() -> {}));
	}

	@Test
	void secondListenerFailureReleasesFirstPort() throws Exception {
		Task.tryInitThreadPool();
		var service = new Service("LifecycleListeners");
		var conf = service;
		conf.addAcceptor(new Acceptor(0, "127.0.0.1"));
		conf.addAcceptor(new Acceptor(1, "127.0.0.1"));
		var listeners = new ArrayList<Acceptor>();
		conf.forEachAcceptor(listeners::add);
		try (var occupied = new ServerSocket()) {
			occupied.bind(new InetSocketAddress("127.0.0.1", 0));
			var first = listeners.get(0);
			first.setPort(0);
			first.start();
			var listener = (Zeze.Net.TcpSocket)Objects.requireNonNull(first.getSocket());
			int port = Objects.requireNonNull(listener.getLocalInet()).getPort();
			listeners.get(1).setPort(occupied.getLocalPort());
			var failure = Assertions.assertThrows(IllegalStateException.class, service::start);
			Assertions.assertInstanceOf(java.net.BindException.class, failure.getCause());
			Assertions.assertNull(listeners.get(0).getSocket());
			Assertions.assertFalse(listener.getChannel().isOpen());
			// Windows may defer port reuse until the selector deregisters the closed channel.
			long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
			for (;;) {
				try (var rebound = new ServerSocket()) {
					rebound.bind(new InetSocketAddress("127.0.0.1", port));
					break;
				} catch (java.net.BindException e) {
					if (System.nanoTime() >= deadline)
						throw e;
					Thread.sleep(10);
				}
			}
		} finally {
			service.stop();
		}
	}

	@Test
	void stoppingQueuedClientClosesConnectionAndCancelsToken() throws Exception {
		try (var queue = new ServerSocket()) {
			queue.bind(new InetSocketAddress("127.0.0.1", 0));
			queue.setSoTimeout(10_000);
			var config = new Config();
			config.setServiceManager("disable");
			config.setServerId(harness.FastServerIds.APP_LIFECYCLE_CONTRACT_ID);
			var app = ClientGame.App.create(config, queue.getLocalPort(), ClientGame.App.Transport.TCP);
			try {
				app.start();
				try (var connection = queue.accept()) {
					connection.setSoTimeout(10_000);
					app.stop();
					Assertions.assertTrue(app.onLinkConnectedFuture.isCancelled());
					Assertions.assertNull(app.Connector);
					// 消费已发出的握手帧，必须收到 EOF。
					connection.getInputStream().transferTo(java.io.OutputStream.nullOutputStream());
				}
			} finally {
				app.stop();
			}
		}
	}

	@Test
	void applicationShutdownStopsManagedComponents() throws Exception {
		try (var app = new TestApp()) {
			var calls = new AtomicInteger();
			app.start(() -> app.registerCleanup(calls::incrementAndGet));
			app.getZeze().shutdown();
			app.getZeze().shutdown();
			Assertions.assertEquals(1, calls.get());
			Assertions.assertEquals(Application.StartState.eStopped, app.getZeze().getStartState());
		}
	}

	@Test
	void directCloseUnpublishesSharedTestApp() throws Exception {
		var holder = new SharedTestApp<TestApp>();
		var order = new ArrayList<Application.StartState>();
		var first = holder.start(TestApp::new, app -> {
			app.registerCleanup(() -> order.add(app.getZeze().getStartState()));
			app.start(() -> {});
		});
		try (first) {
			Assertions.assertSame(first, holder.start(TestApp::new, unused -> Assertions.fail()));
		}
		Assertions.assertEquals(List.of(Application.StartState.eStarted), order);
		Assertions.assertEquals(Application.StartState.eStopped, first.getZeze().getStartState());
		Assertions.assertTrue(first.getZeze().getTables().isEmpty());
		Assertions.assertThrows(IllegalStateException.class, holder::get);
		try (var second = holder.start(TestApp::new, app -> app.start(() -> {}))) {
			first.stop();
			Assertions.assertSame(second, holder.get());
			holder.stop();
		}
		Assertions.assertThrows(IllegalStateException.class, holder::get);
	}

	@Test
	void closingUnstartedClientCancelsPendingLogin() throws Exception {
		var config = new Config();
		config.setServiceManager("disable");
		var client = ClientGame.App.create(config, 5020, ClientGame.App.Transport.TCP);
		client.close();
		Assertions.assertTrue(client.onLinkConnectedFuture.isCancelled());
		Assertions.assertThrows(IllegalStateException.class, client::start);
	}

	@Test
	void closeStopsDirectlyStartedApplication() throws Exception {
		var app = new TestApp();
		app.getZeze().start();
		Assertions.assertEquals(Application.StartState.eStarted, app.getZeze().getStartState());
		app.close();
		Assertions.assertEquals(Application.StartState.eStopped, app.getZeze().getStartState());
	}

	@Test
	void moduleIndexIsReadOnlyAndUsesFullName() throws Exception {
		try (var app = new TestApp()) {
			var module = new AssemblyModule();
			var supplied = new IModule[]{module};
			app.setModules(supplied);
			supplied[0] = new AssemblyModule();
			app.wireModules();
			Assertions.assertSame(module, app.getModule(module.getFullName()));
			Assertions.assertNull(app.getModule(module.getName()));
			Assertions.assertThrows(UnsupportedOperationException.class, () -> app.getModules().clear());
		}
	}

	@Test
	void httpServerStartRollbackAndCloseReleaseOwnedNetty() throws Exception {
		try (var occupied = new ServerSocket()) {
			occupied.bind(new InetSocketAddress("127.0.0.1", 0));
			try (var server = new Zeze.Netty.HttpServer()) {
				Assertions.assertThrows(java.net.BindException.class,
						() -> server.start("127.0.0.1", occupied.getLocalPort(), 1).sync());
				var ownedField = Zeze.Netty.HttpServer.class.getDeclaredField("ownedNetty");
				ownedField.setAccessible(true);
				var failedNetty = (Zeze.Netty.Netty)ownedField.get(server);
				server.close();
				Assertions.assertNull(ownedField.get(server));
				if (failedNetty != null)
					Assertions.assertTrue(failedNetty.getEventLoopGroup().isShutdown());
			}
			try (var server = new Zeze.Netty.HttpServer()) {
				server.start("127.0.0.1", 0, 1).sync();
				Assertions.assertTrue(server.getPort() > 0);
				var ownedField = Zeze.Netty.HttpServer.class.getDeclaredField("ownedNetty");
				ownedField.setAccessible(true);
				var netty = Objects.requireNonNull((Zeze.Netty.Netty)ownedField.get(server));
				Assertions.assertThrows(IllegalStateException.class, () -> server.start("127.0.0.1", 0, 1));
				Assertions.assertSame(netty, ownedField.get(server));
				server.close();
				Assertions.assertNull(ownedField.get(server));
				Assertions.assertTrue(netty.getEventLoopGroup().isShutdown());
			}
		}
	}

	@Test
	void simultaneousServiceStopWaitsAndClosesConnectorOnce() throws Exception {
		var service = new Service("LifecycleStop");
		var entered = new CountDownLatch(1);
		var resume = new CountDownLatch(1);
		var calls = new AtomicInteger();
		service.addConnector(new Zeze.Net.Connector("127.0.0.1", 1, false) {
			@Override
			public void start() {
			}

			@Override
			public void stop() {
				calls.incrementAndGet();
				entered.countDown();
				try {
					Assertions.assertTrue(resume.await(10, TimeUnit.SECONDS));
				} catch (InterruptedException e) {
					throw new AssertionError(e);
				}
			}
		});
		service.start();
		try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
			var first = executor.submit(() -> { service.stop(); return true; });
			Assertions.assertTrue(entered.await(10, TimeUnit.SECONDS));
			var second = executor.submit(() -> { service.stop(); return true; });
			try {
				Assertions.assertThrows(java.util.concurrent.TimeoutException.class,
						() -> second.get(100, TimeUnit.MILLISECONDS));
			} finally {
				resume.countDown();
			}
			first.get(10, TimeUnit.SECONDS);
			second.get(10, TimeUnit.SECONDS);
			Assertions.assertEquals(1, calls.get());
		} finally {
			service.stop();
		}
	}

	@Test
	void failingConnectorCannotSkipOtherConnectors() {
		var service = new Service("Cleanup");
		var stops = new AtomicInteger();
		for (int i = 1; i <= 2; i++) {
			service.addConnector(new Zeze.Net.Connector("localhost", i) {
				@Override
				public void stop() {
					stops.incrementAndGet();
					throw new IllegalStateException(getName());
				}
			});
		}
		var failure = Assertions.assertThrows(IllegalStateException.class, service::stop);
		Assertions.assertEquals(2, stops.get());
		Assertions.assertEquals(1, failure.getSuppressed().length);
	}

	@Test
	void httpServerRetryAfterAsyncBindFailureDoesNotDeadlock() throws Exception {
		try (var occupied = new ServerSocket()) {
			occupied.bind(new InetSocketAddress("127.0.0.1", 0));
			var ownedField = Zeze.Netty.HttpServer.class.getDeclaredField("ownedNetty");
			ownedField.setAccessible(true);
			try (var server = new Zeze.Netty.HttpServer()) {
				for (int i = 0; i < 15; i++) {
					Assertions.assertThrows(java.net.BindException.class,
							() -> server.start("127.0.0.1", occupied.getLocalPort(), 1).sync());
					server.start("127.0.0.1", 0, 1).sync();
					Assertions.assertTrue(server.getPort() > 0);
					server.close();
					Assertions.assertNull(ownedField.get(server));
				}
			}
		}
	}

	@Test
	void singletonConcurrentStartAndStopSerializeWithoutStaleOrStoppingError() throws Exception {
		var holder = new SharedTestApp<TestApp>();
		try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
			// 1. holder.stop() 与并发 holder.start() 串行等待停机完成并启动新实例。
			var stopEntered = new CountDownLatch(1);
			var releaseStop = new CountDownLatch(1);
			var first = holder.start(TestApp::new, app -> app.start(() -> app.registerCleanup(() -> {
				stopEntered.countDown();
				try {
					Assertions.assertTrue(releaseStop.await(10, TimeUnit.SECONDS));
				} catch (InterruptedException e) {
					throw new AssertionError(e);
				}
			})));
			Assertions.assertThrows(IllegalStateException.class,
					() -> holder.startFresh(TestApp::new, app -> app.start(() -> {})));
			var stopping = executor.submit(() -> { holder.stop(); return true; });
			Assertions.assertTrue(stopEntered.await(10, TimeUnit.SECONDS));
			var restarted = executor.submit(() -> holder.start(TestApp::new, app -> app.start(() -> {})));
			try {
				Assertions.assertThrows(java.util.concurrent.TimeoutException.class,
						() -> restarted.get(100, TimeUnit.MILLISECONDS));
			} finally {
				releaseStop.countDown();
			}
			stopping.get(10, TimeUnit.SECONDS);
			var second = restarted.get(10, TimeUnit.SECONDS);
			Assertions.assertNotSame(first, second);
			Assertions.assertEquals(Application.StartState.eStopped, first.getZeze().getStartState());
			Assertions.assertSame(second, holder.get());

			// 2. 直接 app.close() 与并发 holder.start() 等待停机完成并启动新实例。
			var closeEntered = new CountDownLatch(1);
			var releaseClose = new CountDownLatch(1);
			holder.stop();
			var third = holder.startFresh(TestApp::new, app -> app.start(() -> app.registerCleanup(() -> {
				closeEntered.countDown();
				try {
					Assertions.assertTrue(releaseClose.await(10, TimeUnit.SECONDS));
				} catch (InterruptedException e) {
					throw new AssertionError(e);
				}
			})));
			var closing = executor.submit(() -> { third.close(); return true; });
			Assertions.assertTrue(closeEntered.await(10, TimeUnit.SECONDS));
			var restartedAfterClose = executor.submit(() -> holder.start(TestApp::new, app -> app.start(() -> {})));
			try {
				Assertions.assertThrows(java.util.concurrent.TimeoutException.class,
						() -> restartedAfterClose.get(100, TimeUnit.MILLISECONDS));
			} finally {
				releaseClose.countDown();
			}
			closing.get(10, TimeUnit.SECONDS);
			var fourth = restartedAfterClose.get(10, TimeUnit.SECONDS);
			Assertions.assertNotSame(third, fourth);
			Assertions.assertEquals(Application.StartState.eStopped, third.getZeze().getStartState());
			holder.stop();

			// 3. 清理回调内同线程重入 holder.start() 须抛出 IllegalStateException。
			var reentrantError = new java.util.concurrent.atomic.AtomicReference<Throwable>();
			holder.start(TestApp::new, app -> app.start(() -> app.registerCleanup(() -> {
				try {
					holder.start(TestApp::new, next -> next.start(() -> {}));
				} catch (Throwable t) {
					reentrantError.set(t);
				}
			})));
			holder.stop();
			Assertions.assertInstanceOf(IllegalStateException.class, reentrantError.get());
			Assertions.assertThrows(IllegalStateException.class, holder::get);
		} finally {
			holder.stop();
		}
	}

	@Test
	void acceptorSetIpResolvesSpecialAddressConsistently() {
		var conf = new Zeze.Net.AcceptorConf(8080, "127.0.0.1");
		var acceptor = new Acceptor(8080, "127.0.0.1");
		var resolved = new Zeze.Net.AcceptorConf(8080, "@internal").getIp();
		conf.setIp("@internal");
		acceptor.setIp("@internal");
		Assertions.assertEquals(resolved, conf.getIp());
		Assertions.assertEquals(resolved, acceptor.getIp());
		Assertions.assertEquals(resolved + "_8080", conf.getName());
	}

	@Test
	void serviceManagerAgentRejectsRestartAfterStop() throws Exception {
		var config = new Config();
		config.setServerId(harness.FastServerIds.APP_LIFECYCLE_CONTRACT_ID);
		var agent = new Zeze.Services.ServiceManager.Agent(config);
		agent.stop();
		Assertions.assertThrows(IllegalStateException.class, agent::start);
	}

	@Test
	void raftAgentRejectsStartAfterStopWithoutLeakingResendTask() throws Exception {
		var raftConfig = Zeze.Raft.RaftConfig.loadFromSortedNames("-127.0.0.1_10004-127.0.0.1_10005-127.0.0.1_10006");
		var config = new Config();
		config.setServerId(harness.FastServerIds.APP_LIFECYCLE_CONTRACT_ID);
		var agent = new Zeze.Raft.Agent("StoppedRaftAgent", raftConfig, config);
		var client = Objects.requireNonNull(agent.getClient());
		agent.stop();
		Assertions.assertThrows(IllegalStateException.class, client::start);
		var resendField = Zeze.Raft.Agent.class.getDeclaredField("resendTask");
		resendField.setAccessible(true);
		Assertions.assertNull(resendField.get(agent));
	}

	@Test
	void id128UdpClientOpenFailureDoesNotRetainClosedSocket() throws Exception {
		var client = new Zeze.Services.ServiceManager.Id128UdpClient(null, "127.0.0.1", 0, () -> 1L);
		try {
			// port=0 在 DatagramSocket.connect 时抛 UncheckedIOException，不得残留已关闭 socket 引用。
			Assertions.assertThrows(java.io.UncheckedIOException.class, client::start);
			var udpField = Zeze.Services.ServiceManager.Id128UdpClient.class.getDeclaredField("udp");
			udpField.setAccessible(true);
			Assertions.assertNull(udpField.get(client));
		} finally {
			client.stop();
		}
	}

	@Test
	void redirectModuleGuardsUnboundAndDoubleBind() throws Exception {
		var config = new Config();
		config.setServiceManager("disable");
		config.setServerId(harness.FastServerIds.APP_LIFECYCLE_CONTRACT_ID);
		var dbConf = new Config.DatabaseConf();
		dbConf.setDatabaseType(Config.DbType.Memory);
		dbConf.setDatabaseUrl("mem://redirect-guard-" + java.util.UUID.randomUUID());
		config.getDatabaseConfMap().put("", dbConf);
		var zeze = new Application("RedirectGuardTest", config);
		var app = new AppBase() {
			@Override
			public Application getZeze() {
				return zeze;
			}
		};
		try {
			var timer = Zeze.Arch.Gen.GenModule.newUnboundRedirectModule(Zeze.Component.Timer.class, zeze);
			var redirectModule = (Zeze.Arch.Gen.GenModule.RedirectModule)timer;
			// 未绑定前调用 redirect 方法抛明确 IllegalStateException（而非 NPE）。
			var method = timer.getClass().getDeclaredMethod("redirectCancel", int.class, String.class);
			method.setAccessible(true);
			var invokeEx = Assertions.assertThrows(java.lang.reflect.InvocationTargetException.class,
					() -> method.invoke(timer, 1, "t1"));
			Assertions.assertInstanceOf(IllegalStateException.class, invokeEx.getCause());
			// 绑定一次后再次绑定抛出 IllegalStateException。
			var redirect = new Zeze.Arch.RedirectBase(null);
			redirectModule.bindRedirect(redirect);
			Assertions.assertThrows(IllegalStateException.class, () -> redirectModule.bindRedirect(redirect));
		} finally {
			app.stop();
		}
	}

}
