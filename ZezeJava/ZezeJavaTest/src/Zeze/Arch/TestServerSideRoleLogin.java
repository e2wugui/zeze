package Zeze.Arch;

import java.net.SocketAddress;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import Zeze.AppBase;
import Zeze.Application;
import Zeze.Builtin.Game.Online.BNotify;
import Zeze.Builtin.LinkdBase.ReportError;
import Zeze.Builtin.Provider.BKick;
import Zeze.Builtin.Provider.Dispatch;
import Zeze.Builtin.Provider.Kick;
import Zeze.Builtin.Provider.LinkBroken;
import Zeze.Builtin.Provider.SetUserState;
import Zeze.Config;
import Zeze.Game.LinkBrokenArgument;
import Zeze.Game.Online;
import Zeze.Game.OnlineSpec;
import Zeze.Game.ProviderDirectWithTransmit;
import Zeze.Game.ProviderWithOnline;
import Zeze.Net.AsyncSocket;
import Zeze.Net.Binary;
import Zeze.Net.Connector;
import Zeze.Net.Protocol;
import Zeze.Net.Service;
import Zeze.Transaction.Procedure;
import Zeze.Transaction.Transaction;
import Zeze.Transaction.TransactionLevel;
import Zeze.Util.EventDispatcher;
import Zeze.Util.FuncLong;
import Zeze.Util.OutObject;
import Zeze.Util.Task;
import Zeze.Util.TaskSpec;
import Zeze.Util.TimeThrottle;
import demo.Module1.Protocol3;
import demo.Module1.Protocol4;
import harness.Fast;
import harness.FastServerIds;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.*;

@Fast
public class TestServerSideRoleLogin {

	private static final String ONLINE_SET = "alternate";
	private static final String ACCOUNT = "role-login-account";

	@Test
	void businessDispatchBindsTheNamedSetAndDeliversPushAndBroadcast() throws Exception {
		try (var env = new Env()) {
			long roleId = 101;
			var gateway = env.gateway("link");
			var client = gateway.connectClient();
			var unbound = gateway.connectClient();
			var online = env.namedOnline;
			var factory = new Service.ProtocolFactoryHandle<>(Protocol3.class, Protocol3.TypeId_);
			factory.Factory = Protocol3::new;
			factory.Level = TransactionLevel.None;
			factory.Handle = request -> {
				var session = ProviderUserSession.get(request);
				assertNull(session.getRoleId());
				assertEquals(Procedure.Success, online.login(session, roleId));
				env.run(() -> {
					assertEquals(1L, online.getLocalLoginVersion(roleId));
					assertTrue(online.isOnline(roleId));
					OnlineSpec.ofRole(online, roleId).send(new Protocol3());
					Transaction.whileCommit(() -> assertEquals(1, online.broadcast(new Protocol4())));
					return Procedure.Success;
				});
				return Procedure.Success;
			};
			env.providerService.AddFactoryHandle(Protocol3.TypeId_, factory);
			var request = gateway.dispatch(client, new Protocol3());
			assertEquals(Procedure.Success, env.provider.ProcessDispatch(request));
			assertEquals(1, online.getLoginTimes());
			assertEquals(SetUserState.TypeId_, typeId(gateway.providerSide.frames.element()));
			env.exchange();

			assertEquals(roleId, client.userSession().getRoleId());
			assertEquals(ONLINE_SET, client.userSession().getUserState().getOnlineSetName());
			var nextRequest = gateway.session(client);
			assertEquals(roleId, nextRequest.getRoleId());
			assertEquals(ONLINE_SET, nextRequest.getOnlineSetName());
			assertNull(env.online.getOnlineShared(roleId));
			assertEquals(List.of(Protocol3.TypeId_, Protocol4.TypeId_), client.sentTypes());
			assertTrue(unbound.frames.isEmpty());
		}
	}

	@Test
	void rejectsInvocationInsideTransaction() throws Exception {
		try (var env = new Env()) {
			long roleId = 1010;
			var gateway = env.gateway("link");
			var client = gateway.connectClient();
			var session = gateway.session(client);
			env.run(() -> {
				assertThrows(IllegalStateException.class, () -> env.online.login(session, roleId));
				return Procedure.Success;
			});
			assertTrue(gateway.providerSide.frames.isEmpty());
			assertNull(client.userSession().getRoleId());
			assertNull(env.online.getOnlineShared(roleId));
			assertEquals(0, env.online.getLocalCount());
		}
	}

	@ParameterizedTest
	@ValueSource(booleans = {false, true})
	void replacementKicksTheOldSessionAndRoutesSendsToTheNewSession(boolean differentLink) throws Exception {
		try (var env = new Env()) {
			long roleId = differentLink ? 103 : 102;
			var oldGateway = env.gateway("old-link");
			var newGateway = differentLink ? env.gateway("new-link") : oldGateway;
			var oldClient = oldGateway.connectClient();
			var newClient = newGateway.connectClient();
			// LinkSid is scoped to its Linkd. Different Linkds can allocate the same value.
			assertEquals(differentLink, oldClient.getSessionId() == newClient.getSessionId());
			var oldSession = oldGateway.session(oldClient);
			var newSession = newGateway.session(newClient);
			var queue = env.zeze.getQueueModule().open("Zeze.Game.Online.ReliableNotifyQueue:" + roleId, BNotify.class);
			assertEquals(Procedure.Success, env.online.login(oldSession, roleId));
			env.run(() -> {
				var online = env.online.getOrAddOnline(roleId);
				online.getReliableNotifyMark().add("old-subscription");
				online.setReliableNotifyConfirmIndex(2);
				online.setReliableNotifyIndex(3);
				queue.add(new BNotify());
				return Procedure.Success;
			});
			env.exchange();

			assertEquals(Procedure.Success, env.online.login(newSession, roleId));
			env.run(() -> {
				assertEquals(2L, env.online.getLoginVersion(roleId));
				assertEquals(2L, env.online.getLocalLoginVersion(roleId));
				assertEquals(0, queue.size());
				var online = env.online.getOnline(roleId);
				assertNotNull(online);
				assertEquals(0, online.getReliableNotifyConfirmIndex());
				assertEquals(0, online.getReliableNotifyIndex());
				assertTrue(online.getReliableNotifyMark().isEmpty());
				return Procedure.Success;
			});
			assertEquals(Kick.TypeId_, typeId(oldGateway.providerSide.frames.element()));
			env.exchange();
			assertEquals(1, env.online.getLocalCount());
			assertEquals(2, env.online.getLoginTimes());
			assertEquals(roleId, newClient.userSession().getRoleId());
			assertEquals(List.of(ReportError.TypeId_), oldClient.sentTypes());
			var report = new ReportError();
			var bytes = oldClient.frames.element().Wrap();
			bytes.ReadIndex += Protocol.HEADER_SIZE;
			report.decode(bytes);
			assertEquals(BKick.ErrorDuplicateLogin, report.Argument.getCode());

			oldClient.close(); // The kicked client disconnects and sends the old generation's LinkBroken.
			env.exchange();
			assertEquals(2L, env.online.getLoginVersion(roleId));
			OnlineSpec.ofRole(env.online, roleId).send(new Protocol3());
			env.exchange();
			assertEquals(List.of(Protocol3.TypeId_), newClient.sentTypes());
			assertEquals(List.of(ReportError.TypeId_), oldClient.sentTypes());
		}
	}

	@Test
	void repeatedLoginOnTheCurrentSessionRebindsAndRejectsCrossRoleOrCrossSet() throws Exception {
		try (var env = new Env()) {
			long roleId = 104;
			var gateway = env.gateway("link");
			var client = gateway.connectClient();
			assertEquals(Procedure.Success, env.online.login(gateway.session(client), roleId));
			env.exchange();
			var session = gateway.session(client);
			env.run(() -> {
				env.online.setLocalBean(roleId, "data", new BNotify());
				return Procedure.Success;
			});

			assertEquals(Procedure.LogicError, env.online.login(session, roleId + 1000));
			assertEquals(Procedure.LogicError, env.namedOnline.login(session, roleId));
			assertEquals(Procedure.Success, env.online.login(session, roleId));
			assertEquals(List.of(SetUserState.TypeId_, SetUserState.TypeId_), gateway.providerSide.sentTypes());
			env.exchange();

			assertEquals(roleId, gateway.session(client).getRoleId());
			assertEquals(2L, env.online.getLoginVersion(roleId));
			assertEquals(2, env.online.getLoginTimes());
			assertEquals(1, env.online.getLocalCount());
			env.run(() -> {
				assertNull(env.online.getLocalBean(roleId, "data"));
				return Procedure.Success;
			});
			assertTrue(client.frames.isEmpty()); // 同连接重登不发 Kick
		}
	}

	@ParameterizedTest
	@ValueSource(booleans = {false, true})
	void failedRepeatLoginClearsTheCommittedRoleOnTheCurrentLink(boolean named) throws Exception {
		try (var env = new Env()) {
			long roleId = named ? 110 : 111;
			var online = named ? env.namedOnline : env.online;
			var gateway = env.gateway("link");
			var client = gateway.connectClient();
			assertEquals(Procedure.Success, online.login(gateway.session(client), roleId));
			env.exchange();
			var session = gateway.session(client);
			assertEquals(roleId, session.getRoleId());

			env.loginEventResult.set(738);
			assertEquals(738, online.login(session, roleId));
			env.exchange();
			env.run(() -> {
				assertEquals(Online.eOffline, online.getState(roleId));
				assertEquals(1L, online.getLogoutVersion(roleId));
				assertNull(online.getLocalLoginVersion(roleId));
				return Procedure.Success;
			});
			assertEquals(0, online.getLocalCount());
			assertTrue(client.frames.isEmpty());
			var next = gateway.session(client);
			assertFalse(next.isLogin());
			assertNull(next.getRoleId());
			assertEquals("", next.getOnlineSetName());
			assertEquals(roleId, session.getRoleId()); // 旧请求保留入站快照
		}
	}

	@Test
	void supersededRepeatLoginDoesNotClearTheWinningBind() throws Exception {
		try (var env = new Env()) {
			long roleId = 112;
			var gateway = env.gateway("link");
			var client = gateway.connectClient();
			assertEquals(Procedure.Success, env.online.login(gateway.session(client), roleId));
			env.exchange();
			var rival = gateway.session(client);
			env.onLoginEvent.set(() -> {
				// 第二阶段进入登录事件时，第一阶段的离线状态应已提交并可以送达。
				env.exchange();
				assertFalse(gateway.session(client).isLogin());
				var winner = TaskSpec.ofFunc0(() -> env.online.login(rival, roleId))
						.name("competingRepeatLogin").submitNow();
				assertEquals(Procedure.Success, winner.get(5, TimeUnit.SECONDS));
				return Procedure.Success;
			});
			assertEquals(env.online.errorCode(Online.ResultCodeLoginSuperseded),
					env.online.login(gateway.session(client), roleId));
			env.exchange();
			assertEquals(roleId, gateway.session(client).getRoleId());
			assertEquals(2L, env.online.getLoginVersion(roleId));
			assertTrue(client.frames.isEmpty());
		}
	}

	@Test
	void failureFromTheLoginEventKeepsCommittedLogoutAndSkipsReplacementBind() throws Exception {
		try (var env = new Env()) {
			long roleId = 107;
			var gateway = env.gateway("link");
			var oldClient = gateway.connectClient();
			var replacement = gateway.connectClient();
			assertEquals(Procedure.Success, env.online.login(gateway.session(oldClient), roleId));
			env.exchange();

			env.loginEventResult.set(738);
			assertEquals(738, env.online.login(gateway.session(replacement), roleId));
			assertEquals(List.of(Kick.TypeId_), gateway.providerSide.sentTypes());
			env.exchange();

			assertNull(replacement.userSession().getRoleId());
			assertEquals(1, env.online.getLoginTimes());
			assertEquals(0, env.online.getLocalCount());
			env.run(() -> {
				assertEquals(Online.eOffline, env.online.getState(roleId));
				assertEquals(1L, env.online.getLogoutVersion(roleId));
				assertNull(env.online.getLocalLoginVersion(roleId));
				return Procedure.Success;
			});
		}
	}

	@Test
	void competingLoginBetweenPhasesReturnsSupersededAndPreservesRival() throws Exception {
		try (var env = new Env()) {
			long roleId = 108;
			var gateway = env.gateway("link");
			var initial = gateway.connectClient();
			var first = gateway.connectClient();
			var rival = gateway.connectClient();
			assertEquals(Procedure.Success, env.online.login(gateway.session(initial), roleId));
			env.exchange();

			var handlerThread = Thread.currentThread();
			var rivalRequest = gateway.session(rival);
			var rivalResult = new AtomicLong(-1);
			// 在第一阶段补登出提交前插入竞争者的完整登录，触发 redo 并校验 ResultCodeLoginSuperseded。
			env.onLogoutEvent.set(() -> {
				if (Thread.currentThread() != handlerThread)
					return;
				var future = TaskSpec.ofFunc0(() -> env.online.login(rivalRequest, roleId))
						.name("competingServerLogin").submitNow();
				try {
					rivalResult.set(future.get(5, TimeUnit.SECONDS));
				} catch (Exception e) {
					throw new AssertionError(e);
				}
			});

			assertEquals(env.online.errorCode(Online.ResultCodeLoginSuperseded),
					env.online.login(gateway.session(first), roleId));
			assertEquals(Procedure.Success, rivalResult.get());
			env.exchange();

			assertEquals(roleId, rival.userSession().getRoleId());
			assertNull(first.userSession().getRoleId());
			assertEquals(2L, env.online.getLoginVersion(roleId));
			assertEquals(1, env.online.getLocalCount());
			assertEquals(2, env.online.getLoginTimes());
		}
	}

	@Test
	void linkBrokenRunsDelayedLogoutInTheSelectedOnlineSet() throws Exception {
		try (var env = new Env()) {
			long roleId = 109;
			var gateway = env.gateway("link");
			var client = gateway.connectClient();
			var online = env.namedOnline;
			assertEquals(Procedure.Success, online.login(gateway.session(client), roleId));
			env.exchange();
			client.close();
			env.exchange();

			assertEquals(1, env.committedLinkBroken.get());
			assertTrue(env.delayedLogout.await(5, TimeUnit.SECONDS));
			env.run(() -> {
				assertEquals(Online.eOffline, online.getState(roleId));
				assertEquals(1L, online.getLogoutVersion(roleId));
				assertNull(online.getLocalLoginVersion(roleId));
				return Procedure.Success;
			});
			assertEquals(0, online.getLocalCount());
		}
	}

	@Test
	void lostLinkBrokenConvergesThroughPeriodicLinkChecks() throws Exception {
		try (var env = new Env()) {
			long roleId = 110;
			var gateway = env.gateway("link");
			var client = gateway.connectClient();
			var online = env.namedOnline;
			assertEquals(Procedure.Success, online.login(gateway.session(client), roleId));
			env.exchange();

			client.close();
			assertTrue(gateway.linkdSide.frames.removeIf(frame -> typeId(frame) == LinkBroken.TypeId_));
			var loginVersion = online.getLoginVersion(roleId);
			assertNotNull(loginVersion);
			env.run(() -> {
				assertEquals(Online.eLogined, online.getState(roleId));
				return Procedure.Success;
			});

			// Game.Online.verifyLocal 枚举已落库的本地登录记录。
			env.zeze.checkpointRun();
			online.setLocalActiveTimeout(250);
			online.setLocalCheckPeriod(25);
			online.start();
			try {
				long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
				do {
					env.exchange();
				} while (!env.delayedLogout.await(10, TimeUnit.MILLISECONDS) && System.nanoTime() < deadline);
			} finally {
				online.stop();
			}

			assertEquals(0, env.delayedLogout.getCount());
			assertEquals(0, env.committedLinkBroken.get());
			env.run(() -> {
				assertEquals(Online.eOffline, online.getState(roleId));
				assertEquals(loginVersion, online.getLogoutVersion(roleId));
				assertNull(online.getLocalLoginVersion(roleId));
				return Procedure.Success;
			});
		}
	}

	private static final class Env extends AppBase implements AutoCloseable {
		final Application zeze;
		final ProviderWithOnline provider = new ProviderWithOnline();
		final ProviderService providerService;
		final Online online;
		final Online namedOnline;
		final AtomicInteger loginEventResult = new AtomicInteger();
		final AtomicReference<@Nullable FuncLong> onLoginEvent = new AtomicReference<>();
		final AtomicReference<@Nullable Runnable> onLogoutEvent = new AtomicReference<>();
		final AtomicInteger committedLinkBroken = new AtomicInteger();
		final CountDownLatch delayedLogout = new CountDownLatch(1);
		final List<Gateway> gateways = new ArrayList<>();

		Env() throws Exception {
			Task.tryInitThreadPool();
			var conf = new Config();
			conf.setServiceManager("disable");
			conf.setServerId(FastServerIds.TEST_SERVER_SIDE_ROLE_LOGIN);
			conf.setTakeoverMode("off");
			conf.setOnlineLogoutDelay(200);
			conf.setDefaultTableConf(new Config.TableConf());
			var database = new Config.DatabaseConf();
			database.setDatabaseUrl(FastServerIds.URL_TEST_SERVER_SIDE_ROLE_LOGIN);
			conf.getDatabaseConfMap().put("", database);
			zeze = ProviderDirectTestSupport.newAppWithFakeAgent("ServerSideRoleLogin", conf);
			providerService = new ProviderService("TestRoleLogin.Provider", zeze) {
				@Override
				public AsyncSocket newWebsocketClient(String url, @Nullable Object state, @Nullable Connector connector) {
					return new WireSocket(this, connector);
				}
			};
			new ProviderApp(zeze, provider, providerService, "TestRoleLogin.Provider", new ProviderDirectWithTransmit(),
					new ProviderDirectService("TestRoleLogin.Direct", zeze), "TestRoleLogin.Linkd", new LoadConfig());
			zeze.initialize(this);
			provider.create(this, ONLINE_SET);
			var defaultSet = provider.getOnline();
			var alternate = provider.getOnline(ONLINE_SET);
			assertNotNull(defaultSet);
			assertNotNull(alternate);
			online = defaultSet;
			namedOnline = alternate;
			online.getLoginEvents().add(EventDispatcher.Mode.RunEmbed, (sender, arg) -> {
				var hook = onLoginEvent.getAndSet(null);
				return hook != null ? hook.call() : loginEventResult.get();
			});
			namedOnline.getLoginEvents().add(EventDispatcher.Mode.RunEmbed, (sender, arg) -> loginEventResult.get());
			online.getLogoutEvents().add(EventDispatcher.Mode.RunEmbed, (sender, arg) -> {
				var hook = onLogoutEvent.getAndSet(null);
				if (hook != null)
					hook.run();
				return Procedure.Success;
			});
			namedOnline.getLinkBrokenEvents().add(EventDispatcher.Mode.RunEmbed, (sender, arg) -> {
				var roleId = ((LinkBrokenArgument)arg).roleId;
				assertEquals(Online.eLinkBroken, namedOnline.getState(roleId));
				assertEquals(1L, namedOnline.getLocalLoginVersion(roleId));
				Transaction.whileCommit(committedLinkBroken::incrementAndGet);
				return Procedure.Success;
			});
			namedOnline.getLogoutEvents().add(EventDispatcher.Mode.RunEmbed, (sender, arg) -> {
				Transaction.whileCommit(delayedLogout::countDown);
				return Procedure.Success;
			});
			zeze.registerExtensions(java.util.List.of(new Zeze.Metadata.Schema.Extension(
					Zeze.Builtin.Game.Online.OnlineUserData.REGISTRY, Zeze.Builtin.Game.Online.BNotify.SCHEMA)));
			zeze.start();
			zeze.getTimer().start();
		}

		@Override
		public Application getZeze() {
			return zeze;
		}

		Gateway gateway(String name) {
			var gateway = new Gateway(this, name);
			gateways.add(gateway);
			return gateway;
		}

		long call(FuncLong action) {
			return zeze.newProcedure(action, "TestServerSideRoleLogin").call();
		}

		void run(FuncLong action) {
			assertEquals(Procedure.Success, call(action));
		}

		void exchange() throws Exception {
			for (var gateway : gateways) {
				gateway.deliver(gateway.providerSide, gateway.linkdSide, false);
				gateway.deliver(gateway.linkdSide, gateway.providerSide, true);
			}
		}

		@Override
		public void close() throws Exception {
			try {
				for (var gateway : gateways)
					gateway.close();
			} finally {
				zeze.stop();
			}
		}
	}

	/** In-memory sockets carry the actual encoded frames through Linkd and Provider handlers. */
	private static final class Gateway implements AutoCloseable {
		final Env env;
		final Connector connector;
		final LinkdProviderService peers;
		final LinkdService clients;
		final LinkdApp linkd;
		final WireSocket providerSide;
		final WireSocket linkdSide;

		Gateway(Env env, String name) {
			this.env = env;
			clients = new LinkdService(name + ".clients", env.zeze) {
				@Override
				public void OnSocketAccept(AsyncSocket socket) throws Exception {
					tryAccept(socket);
				}
			};
			clients.setSessionIdGenerator(new AtomicLong(1)::getAndIncrement);
			var providerPeers = new LinkdProviderService(name + ".peers", env.zeze) {
				void registerPeer(WireSocket socket) {
					socket.setUserState(newSession(socket));
					assertTrue(addSocket(socket));
				}
			};
			peers = providerPeers;
			linkd = new LinkdApp(name, env.zeze, new LinkdProvider(), peers, clients, new LoadConfig());
			linkdSide = new WireSocket(peers, null);
			providerPeers.registerPeer(linkdSide);
			connector = new Connector(false, name);
			connector.SetService(env.providerService);
			connector.start();
			providerSide = (WireSocket)connector.getSocket();
			assertNotNull(providerSide);
			connector.OnSocketHandshakeDone(providerSide);
			env.providerService.getLinks().put(name, connector);
		}

		WireSocket connectClient() throws Exception {
			var socket = new WireSocket(clients, null);
			clients.OnSocketAccept(socket);
			var session = socket.userSession();
			session.setAccount(ACCOUNT);
			session.setAuthed();
			session.bind(peers, socket, List.of(Online.ModuleId), linkdSide);
			return socket;
		}

		Dispatch dispatch(WireSocket client, Protocol<?> protocol) {
			var body = protocol.encode();
			body.ReadIndex += Protocol.HEADER_SIZE;
			var dispatch = LinkdService.createDispatch(client.userSession(), client,
					protocol.getModuleId(), protocol.getProtocolId(), body);
			dispatch.setSender(providerSide);
			return dispatch;
		}

		ProviderUserSession session(WireSocket client) {
			return new ProviderUserSession(dispatch(client, new Protocol3()));
		}

		void deliver(WireSocket from, WireSocket to, boolean useTransaction) throws Exception {
			for (Binary frame; (frame = from.frames.poll()) != null; ) {
				var handle = new OutObject<Service.ProtocolFactoryHandle<?>>();
				var protocol = Protocol.decode(to.service::findProtocolFactoryHandle, frame.Wrap(), handle);
				var factory = handle.value;
				assertNotNull(protocol);
				assertNotNull(factory);
				protocol.setSender(to);
				FuncLong action = () -> protocol.handle(to.service, factory);
				if (useTransaction && factory.Level != TransactionLevel.None)
					env.run(action);
				else
					assertEquals(Procedure.Success, action.call());
			}
		}

		@Override
		public void close() throws Exception {
			clients.stop();
			peers.stop();
			connector.stop();
			linkd.commandConsoleService.stop();
		}
	}

	private static long typeId(Binary frame) {
		var bb = frame.Wrap();
		return Protocol.makeTypeId(bb.ReadInt4(), bb.ReadInt4());
	}

	private static final class WireSocket extends AsyncSocket {
		final Service service;
		final @Nullable Connector connector;
		final ConcurrentLinkedQueue<Binary> frames = new ConcurrentLinkedQueue<>();

		WireSocket(Service service, @Nullable Connector connector) {
			super(service);
			this.service = service;
			this.connector = connector;
		}

		LinkdUserSession userSession() {
			var session = (LinkdUserSession)getUserState();
			assertNotNull(session);
			return session;
		}

		List<Long> sentTypes() {
			return frames.stream().map(TestServerSideRoleLogin::typeId).toList();
		}

		@Override
		public @Nullable Connector getConnector() {
			return connector;
		}

		@Override
		public Type getType() {
			return connector != null ? Type.eClient : Type.eServer;
		}

		@Override
		public boolean Send(byte[] bytes, int offset, int length) {
			return !isClosed() && frames.add(new Binary(Arrays.copyOfRange(bytes, offset, offset + length)));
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
		protected void doClose(@Nullable Throwable error, boolean gracefully) {
			try {
				service.OnSocketClose(this, error);
			} catch (Exception e) {
				throw new AssertionError(e);
			} finally {
				fireOnSocketDisposed();
			}
		}
	}
}
