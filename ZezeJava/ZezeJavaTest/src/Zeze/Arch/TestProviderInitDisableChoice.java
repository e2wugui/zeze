package Zeze.Arch;

import static org.junit.jupiter.api.Assertions.*;

import java.net.SocketAddress;
import java.util.HashMap;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import Zeze.AppBase;
import Zeze.Application;
import Zeze.Builtin.Provider.AnnounceProviderInfo;
import Zeze.Builtin.Provider.BModule;
import Zeze.Builtin.Provider.Bind;
import Zeze.Builtin.Provider.SetDisableChoice;
import Zeze.Builtin.Provider.Subscribe;
import Zeze.Config;
import Zeze.Net.AsyncSocket;
import Zeze.Net.Connector;
import Zeze.Net.Protocol;
import Zeze.Net.Service;
import Zeze.Services.ServiceManager.BEditService;
import Zeze.Services.ServiceManager.BSubscribeArgument;
import Zeze.Util.Task;
import Zeze.Util.TimeThrottle;
import harness.Fast;
import harness.FastServerIds;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

@Fast
public class TestProviderInitDisableChoice {

	@Test
	void earlyHandshakeWaitsForRegisteredModules() throws Exception {
		try (var env = new Fixture()) {
			var service = env.providerService;
			var socket = env.linkSocket;
			service.OnHandshakeDone(socket);
			assertTrue(socket.binds.isEmpty());
			assertTrue(socket.subscriptions.isEmpty());

			env.providerApp.staticBinds.put(101, new BModule.Data(BModule.ChoiceTypeDefault, false));
			env.providerApp.dynamicModules.put(102, new BModule.Data(BModule.ChoiceTypeDefault, true));
			env.providerApp.startLast(ProviderModuleBinds.load(""), new HashMap<>());
			var bind = socket.binds.getFirst();
			var sub = socket.subscriptions.getFirst();
			assertTrue(bind.Argument.getModules().containsKey(101));
			assertTrue(sub.Argument.getModules().containsKey(102));
			assertFalse(service.providerStaticBindCompleted.isDone());
			assertFalse(service.providerDynamicSubscribeCompleted.isDone());
			java.util.Objects.requireNonNull(bind.getResponseHandle()).handle(bind);
			assertTrue(service.providerStaticBindCompleted.isDone());
			assertFalse(service.providerDynamicSubscribeCompleted.isDone());
			java.util.Objects.requireNonNull(sub.getResponseHandle()).handle(sub);
			assertTrue(service.providerDynamicSubscribeCompleted.isDone());

			var reconnect = env.replaceLinkSocket();
			service.OnHandshakeDone(reconnect);
			assertTrue(reconnect.binds.getFirst().Argument.getModules().containsKey(101));
			assertTrue(reconnect.subscriptions.getFirst().Argument.getModules().containsKey(102));
		}
	}

	@Test
	void initDisableChoicePreservedAcrossStartLastAndReconnect() throws Exception {
		try (var env = new Fixture()) {
			env.providerService.initDisableChoiceFromLinks(true);

			// startLast 之前握手：必须宣告 disableChoice=true，且不发送 SetDisableChoice。
			env.providerService.OnHandshakeDone(env.linkSocket);
			assertEquals(List.of(true), env.linkSocket.announces);
			assertTrue(env.linkSocket.setDisableChoices.isEmpty());

			// startLast 完成后：仍保持 initDisableChoiceFromLinks(true)，不得静默翻回 false。
			env.providerApp.startLast(ProviderModuleBinds.load(""), new HashMap<>());
			assertTrue(env.providerApp.isOnlineReady());
			assertTrue(env.providerApp.isUserDisableChoice());
			assertEquals(List.of(true), env.linkSocket.setDisableChoices);

			// Linkd 重连：AnnounceProviderInfo 与 SetDisableChoice 均应保持 true。
			var reconnect1 = env.replaceLinkSocket();
			env.providerService.OnHandshakeDone(reconnect1);
			assertEquals(List.of(true), reconnect1.announces);
			assertEquals(List.of(true), reconnect1.setDisableChoices);

			// 显式放量后：切换为 false，且后续 Linkd 重连不再先宣告 true。
			env.providerService.setDisableChoiceFromLinks(false);
			assertFalse(env.providerApp.isUserDisableChoice());
			assertEquals(List.of(true, false), reconnect1.setDisableChoices);

			var reconnect2 = env.replaceLinkSocket();
			env.providerService.OnHandshakeDone(reconnect2);
			assertEquals(List.of(false), reconnect2.announces,
					"after enabling choice, reconnect must announce disableChoice=false directly");
			assertEquals(List.of(false), reconnect2.setDisableChoices);
		}
	}

	@Test
	void reconnectCannotOverrideConcurrentDisableChoice() throws Exception {
		try (var env = new Fixture(); var threads = Executors.newVirtualThreadPerTaskExecutor()) {
			env.providerApp.startLast(ProviderModuleBinds.load(""), new HashMap<>());
			var reconnect = env.replaceLinkSocket();
			var sending = new CompletableFuture<Void>();
			var resume = new CompletableFuture<Void>();
			reconnect.beforeEnable = () -> {
				sending.complete(null);
				resume.orTimeout(10, TimeUnit.SECONDS).join();
			};
			var handshake = threads.submit(() -> {
				env.providerService.OnHandshakeDone(reconnect);
				return null;
			});
			try {
				sending.get(5, TimeUnit.SECONDS);
				var disable = threads.submit(() -> env.providerService.setDisableChoiceFromLinks(true));
				var deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
				while (!disable.isDone() && !env.providerApp.hasQueuedThreads()) {
					assertTrue(System.nanoTime() < deadline);
					Thread.yield();
				}
				resume.complete(null);
				disable.get(5, TimeUnit.SECONDS);
				handshake.get(5, TimeUnit.SECONDS);
				assertEquals(List.of(false, true), reconnect.setDisableChoices);
			} finally {
				resume.complete(null);
			}
		}
	}

	@Test
	void defaultInitDisableChoiceEnablesLinksAfterStartLast() throws Exception {
		try (var env = new Fixture()) {
			// 默认未调用 initDisableChoiceFromLinks：启动前禁止选择，startLast 后开启选择。
			env.providerService.OnHandshakeDone(env.linkSocket);
			assertEquals(List.of(true), env.linkSocket.announces);
			assertTrue(env.linkSocket.setDisableChoices.isEmpty());

			env.providerApp.startLast(ProviderModuleBinds.load(""), new HashMap<>());
			assertTrue(env.providerApp.isOnlineReady());
			assertFalse(env.providerApp.isUserDisableChoice());
			assertEquals(List.of(false), env.linkSocket.setDisableChoices);

			var reconnect = env.replaceLinkSocket();
			env.providerService.OnHandshakeDone(reconnect);
			assertEquals(List.of(false), reconnect.announces);
			assertEquals(List.of(false), reconnect.setDisableChoices);
		}
	}

	@Test
	void pendingSubscriptionRejectsConcurrentStartAndAllowsRetryAfterFailure() throws Exception {
		var sm = new ProviderDirectTestSupport.FakeAgent() {
			final CompletableFuture<Boolean> editLocked = new CompletableFuture<>();
			final CompletableFuture<Boolean> subscribeLocked = new CompletableFuture<>();
			final CompletableFuture<List<SubscribeState>> reply = new CompletableFuture<>();
			BooleanSupplier holdsLock = () -> false;

			@Override
			public void editService(BEditService edit) {
				editLocked.complete(holdsLock.getAsBoolean());
			}

			@Override
			public CompletableFuture<List<SubscribeState>> subscribeServicesAsync(BSubscribeArgument arg) {
				if (subscribeLocked.complete(holdsLock.getAsBoolean()))
					return reply; // 仅挂起第一次订阅。
				return super.subscribeServicesAsync(arg);
			}
		};
		try (var env = new Fixture(sm); var threads = Executors.newVirtualThreadPerTaskExecutor()) {
			var provider = env.providerApp;
			var binds = ProviderModuleBinds.load("");
			var failure = new IllegalStateException("subscription failed");
			var stale = env.linkSocket;
			env.providerService.OnHandshakeDone(stale);
			env.providerService.OnHandshakeDone(env.replaceLinkSocket());
			sm.holdsLock = provider::isHeldByCurrentThread;
			var first = threads.submit(() -> assertThrows(ExecutionException.class,
					() -> provider.startLast(binds, new HashMap<>())));
			try {
				assertFalse(sm.editLocked.get(5, TimeUnit.SECONDS), "不能持 ProviderApp 锁等待注册");
				assertFalse(sm.subscribeLocked.get(5, TimeUnit.SECONDS), "不能持 ProviderApp 锁等待订阅");
				assertFalse(provider.isStartLast());
				assertFalse(provider.isOnlineReady());
				var second = threads.submit(() -> assertThrows(IllegalStateException.class,
						() -> provider.startLast(binds, new HashMap<>())));
				assertTrue(second.get(5, TimeUnit.SECONDS).getMessage().contains("already called"));
			} finally {
				sm.reply.completeExceptionally(failure);
			}
			assertSame(failure, first.get(5, TimeUnit.SECONDS).getCause());
			assertFalse(provider.isStartLast());
			assertFalse(provider.isOnlineReady());
			assertTrue(env.linkSocket.setDisableChoices.isEmpty());
			assertTrue(env.linkSocket.binds.isEmpty());
			provider.startLast(binds, new HashMap<>());
			assertTrue(stale.binds.isEmpty());
			assertEquals(1, env.linkSocket.binds.size());
			assertEquals(1, env.linkSocket.subscriptions.size());
			assertTrue(provider.isStartLast());
			assertTrue(provider.isOnlineReady());
			assertEquals(List.of(false), env.linkSocket.setDisableChoices);
		}
	}

	@Test
	void moduleFailureKeepsLinksDisabledAndPreventsRestart() throws Exception {
		var failure = new Exception("module startup failed");
		try (var env = new Fixture() {
			@Override
			public void startLastModules() throws Exception {
				assertFalse(providerApp.isHeldByCurrentThread());
				assertTrue(providerApp.isStartLast());
				assertFalse(providerApp.isOnlineReady());
				throw failure;
			}
		}) {
			var binds = ProviderModuleBinds.load("");
			assertSame(failure, assertThrows(Exception.class, () -> env.providerApp.startLast(binds, new HashMap<>())));
			assertTrue(env.providerApp.isStartLast());
			assertFalse(env.providerApp.isOnlineReady());
			assertTrue(env.providerApp.isUserDisableChoice());
			assertTrue(env.linkSocket.setDisableChoices.isEmpty());
			assertThrows(IllegalStateException.class, () -> env.providerApp.startLast(binds, new HashMap<>()));
		}
	}

	private static class Fixture extends AppBase implements AutoCloseable {
		final Application app;
		final ProviderService providerService;
		final ProviderDirectService directService;
		final ProviderApp providerApp;
		final Connector linkConnector;
		RecordingSocket linkSocket;

		Fixture() throws Exception {
			this(new ProviderDirectTestSupport.FakeAgent());
		}

		Fixture(ProviderDirectTestSupport.FakeAgent agent) throws Exception {
			Task.tryInitThreadPool();
			int serverId = FastServerIds.takeoverPoolNext();
			var conf = new Config();
			conf.setServiceManager("disable");
			conf.setTakeoverMode("off");
			conf.setServerId(serverId);
			conf.setDefaultTableConf(new Config.TableConf());
			var dbConf = new Config.DatabaseConf();
			dbConf.setDatabaseType(Config.DbType.Memory);
			dbConf.setDatabaseUrl("provider_init_disable_choice_" + serverId);
			conf.getDatabaseConfMap().put("", dbConf);

			app = ProviderDirectTestSupport.newAppWithFakeAgent("ProviderInitDisableChoice" + serverId, conf, agent);
			providerService = new ProviderService("ProviderInitDisableChoice.links." + serverId, app);
			directService = new ProviderDirectService("ProviderInitDisableChoice.direct." + serverId, app);
			providerApp = new ProviderApp(app, new ProviderOnly(), providerService,
					"ProviderInitDisableChoice#", new ProviderDirect(), directService,
					"ProviderInitDisableChoice.linkd", new LoadConfig());

			linkConnector = new Connector("127.0.0.1", 0, false);
			linkSocket = attachSocket(linkConnector);
			providerService.getLinks().put(linkConnector.getName(), linkConnector);

			app.initialize(this);
			app.start();
		}

		RecordingSocket replaceLinkSocket() throws Exception {
			linkSocket = attachSocket(linkConnector);
			return linkSocket;
		}

		private RecordingSocket attachSocket(Connector connector) throws Exception {
			var socket = new RecordingSocket(providerService, connector);
			var field = Connector.class.getDeclaredField("socket");
			field.setAccessible(true);
			field.set(connector, socket);
			return socket;
		}

		@Override
		public Application getZeze() {
			return app;
		}

		@Override
		public void close() throws Exception {
			providerService.stop();
			directService.stop();
			app.stop();
		}
	}

	private static final class RecordingSocket extends AsyncSocket {
		private final Connector connector;
		Runnable beforeEnable = () -> { };
		final List<Bind> binds = new CopyOnWriteArrayList<>();
		final List<Subscribe> subscriptions = new CopyOnWriteArrayList<>();
		final List<Boolean> announces = new CopyOnWriteArrayList<>();
		final List<Boolean> setDisableChoices = new CopyOnWriteArrayList<>();

		RecordingSocket(Service service, Connector connector) {
			super(service);
			this.connector = connector;
		}

		@Override
		public Type getType() {
			return Type.eClient;
		}

		@Override
		public Connector getConnector() {
			return connector;
		}

		@Override
		public boolean Send(Protocol<?> protocol) {
			if (protocol instanceof AnnounceProviderInfo announce)
				announces.add(announce.Argument.isDisableChoice());
			else if (protocol instanceof Bind bind)
				binds.add(bind);
			else if (protocol instanceof Subscribe sub)
				subscriptions.add(sub);
			else if (protocol instanceof SetDisableChoice setDisableChoice) {
				if (!setDisableChoice.Argument.isDisableChoice())
					beforeEnable.run();
				setDisableChoices.add(setDisableChoice.Argument.isDisableChoice());
			}
			return true;
		}

		@Override
		public boolean Send(byte[] bytes, int offset, int length) {
			return true;
		}

		@Override
		public @Nullable SocketAddress getRemoteAddress() {
			return null;
		}

		@Override
		public @Nullable TimeThrottle getTimeThrottle() {
			return null;
		}

		@Override
		protected void doClose(@Nullable Throwable ex, boolean gracefully) {
		}
	}
}
