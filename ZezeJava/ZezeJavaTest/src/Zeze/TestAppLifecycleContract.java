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
 * - Application.closeUninitialized 幂等转入 eStopped 并拒绝后续 start；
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
		Assertions.assertThrows(NoSuchMethodException.class, () -> AppBase.class.getDeclaredMethod("startLastModules"));
		Assertions.assertNotNull(demo.AbstractApp.class.getDeclaredMethod("getHttpServer"));
		Assertions.assertThrows(NoSuchMethodException.class, () -> Game.AbstractApp.class.getDeclaredMethod("getHttpServer"));
	}

	@Test
	public void closeUninitializedTransitionsToStoppedIdempotently() throws Exception {
		var config = new Config();
		config.setServiceManager("disable");
		config.setNoDatabase(true);
		var zeze = new Application("CloseUninitializedTest", config);
		Assertions.assertEquals(Application.StartState.eUninitialized, zeze.getStartState());

		var err = new IllegalStateException("assembly failed");
		zeze.closeUninitialized(err);
		zeze.closeUninitialized(err); // 幂等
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
			Assertions.assertTrue(((java.util.concurrent.ExecutorService)field.get(app.RocketMQProducer)).isShutdown());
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
	public void demoAppCreateFailureRollsBackCleanly() {
		var config = new Config();
		config.setServerId(harness.FastServerIds.APP_LIFECYCLE_CONTRACT_ID);
		config.setServiceManager("disable");
		config.setNoDatabase(true);
		var service = new ServiceConf();
		config.getServiceConfMap().put("TestServer", service);
		var ex = Assertions.assertThrows(IllegalStateException.class, () -> demo.App.create(config));
		Assertions.assertTrue(ex.getMessage().contains("ServiceManager"), ex.getMessage());
		var zeze = Objects.requireNonNull(Objects.requireNonNull(service.getService()).getZeze());
		Assertions.assertEquals(Application.StartState.eStopped, zeze.getStartState());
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
			var config = new Config();
			config.setServiceManager("disable");
			config.setServerId(harness.FastServerIds.APP_LIFECYCLE_CONTRACT_ID);
			config.setNoDatabase(true);
			application = new Application("ManagedLifecycle", config);
		}

		@Override
		public Application getZeze() {
			return application;
		}

		void start(Action0 startup) throws Exception {
			startManaged(startup);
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
			app.onStop(() -> { throw second; });
			app.onStop(() -> { throw first; });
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
		var conf = service.getConfig();
		conf.addAcceptor(new Acceptor(0, "127.0.0.1"));
		conf.addAcceptor(new Acceptor(1, "127.0.0.1"));
		var listeners = new ArrayList<Acceptor>();
		conf.forEachAcceptor(listeners::add);
		try (var occupied = new ServerSocket()) {
			occupied.bind(new InetSocketAddress("127.0.0.1", 0));
			var first = listeners.get(0);
			first.setPort(0);
			first.start();
			int port = Objects.requireNonNull(((Zeze.Net.TcpSocket)Objects.requireNonNull(first.getSocket()))
					.getLocalInet()).getPort();
			listeners.get(1).setPort(occupied.getLocalPort());
			var failure = Assertions.assertThrows(IllegalStateException.class, service::start);
			Assertions.assertInstanceOf(java.net.BindException.class, failure.getCause());
			Assertions.assertNull(listeners.get(0).getSocket());
			try (var rebound = new ServerSocket()) {
				rebound.bind(new InetSocketAddress("127.0.0.1", port));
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
			var app = ClientGame.App.create(config, queue.getLocalPort());
			try {
				app.start(ClientGame.App.Transport.TCP);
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
			app.getZeze().initialize(app);
			var calls = new AtomicInteger();
			app.start(() -> app.onStop(calls::incrementAndGet));
			app.getZeze().shutdown();
			app.getZeze().shutdown();
			Assertions.assertEquals(1, calls.get());
			Assertions.assertEquals(Application.StartState.eStopped, app.getZeze().getStartState());
		}
	}

	@Test
	void directCloseUnpublishesSingletonAndNotifiesOnce() throws Exception {
		var holder = new AppBase.Singleton<TestApp>();
		var calls = new AtomicInteger();
		var order = new ArrayList<Application.StartState>();
		var first = holder.start(TestApp::new, app -> {
			app.onStop(() -> order.add(app.getZeze().getStartState()));
			app.start(() -> {});
		});
		try (first) {
			Assertions.assertSame(first, holder.start(TestApp::new, unused -> Assertions.fail()));
			first.runBeforeStop(calls::incrementAndGet);
			first.runBeforeStop(calls::incrementAndGet);
		}
		Assertions.assertEquals(1, calls.get());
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
	void onAssembleFailureRunsRegisteredCleanupAndStopsZeze() throws Exception {
		var cleaned = new AtomicInteger();
		var failure = new IllegalStateException("assemble failed");
		var app = new AppBase() {
			final Application application;

			{
				var config = new Config();
				config.setServiceManager("disable");
				config.setServerId(harness.FastServerIds.APP_LIFECYCLE_CONTRACT_ID);
				config.setNoDatabase(true);
				application = new Application("AssembleFailure", config);
			}

			@Override
			public Application getZeze() {
				return application;
			}

			@Override
			protected void onAssemble() {
				onStop(cleaned::incrementAndGet);
				throw failure;
			}
		};
		var thrown = Assertions.assertThrows(IllegalStateException.class, app::initializeModules);
		Assertions.assertSame(failure, thrown);
		Assertions.assertEquals(1, cleaned.get());
		Assertions.assertEquals(Application.StartState.eStopped, app.getZeze().getStartState());
	}

	@Test
	void closeStopsDirectlyStartedApplication() throws Exception {
		var app = new TestApp();
		app.getZeze().initialize(app);
		app.getZeze().start();
		Assertions.assertEquals(Application.StartState.eStarted, app.getZeze().getStartState());
		app.close();
		Assertions.assertEquals(Application.StartState.eStopped, app.getZeze().getStartState());
	}

	@Test
	void addModuleUsesFullNameKey() throws Exception {
		try (var app = new TestApp()) {
			var module = new IModule() {
				@Override
				public String getFullName() {
					return "pkg.Sample";
				}

				@Override
				public String getName() {
					return "Sample";
				}

				@Override
				public int getId() {
					return 9999;
				}
			};
			app.addModule(module);
			Assertions.assertSame(module, app.getModules().get("pkg.Sample"));
			Assertions.assertNull(app.getModules().get("Sample"));
			app.removeModule(module);
			Assertions.assertNull(app.getModules().get("pkg.Sample"));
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
		service.getConfig().addConnector(new Zeze.Net.Connector("127.0.0.1", 1, false) {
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
		var conf = new ServiceConf();
		var stops = new AtomicInteger();
		for (int i = 1; i <= 2; i++) {
			conf.addConnector(new Zeze.Net.Connector("localhost", i) {
				@Override
				public void stop() {
					stops.incrementAndGet();
					throw new IllegalStateException(getName());
				}
			});
		}
		var failure = Assertions.assertThrows(IllegalStateException.class, conf::stop);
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
		var holder = new AppBase.Singleton<TestApp>();
		try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
			// 1. holder.stop() 与并发 holder.start() 串行等待停机完成并启动新实例。
			var stopEntered = new CountDownLatch(1);
			var releaseStop = new CountDownLatch(1);
			var first = holder.start(TestApp::new, app -> app.start(() -> app.onStop(() -> {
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
			var third = holder.startFresh(TestApp::new, app -> app.start(() -> app.onStop(() -> {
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

			// 3. onStop 回调内同线程重入 holder.start() 须抛出 IllegalStateException。
			var reentrantError = new java.util.concurrent.atomic.AtomicReference<Throwable>();
			holder.start(TestApp::new, app -> app.start(() -> app.onStop(() -> {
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
	void constructorOnStopRunsWhenLaterConstructorStepFails() throws Exception {
		var cleaned = new AtomicInteger();
		var failure = new IllegalStateException("ctor failed");
		var app = new TestApp();
		app.getZeze().initialize(app);
		app.onStop(cleaned::incrementAndGet);
		AppBase.rollbackUninitialized(app.getZeze(), failure);
		Assertions.assertEquals(1, cleaned.get());
		Assertions.assertEquals(Application.StartState.eStopped, app.getZeze().getStartState());

		var config = new Config();
		config.setServiceManager("disable");
		config.setServerId(harness.FastServerIds.APP_LIFECYCLE_CONTRACT_ID);
		config.setNoDatabase(true);
		var unattached = new Application("UnattachedRollback", config);
		AppBase.rollbackUninitialized(unattached, failure);
		Assertions.assertEquals(Application.StartState.eStopped, unattached.getStartState());
	}
}
