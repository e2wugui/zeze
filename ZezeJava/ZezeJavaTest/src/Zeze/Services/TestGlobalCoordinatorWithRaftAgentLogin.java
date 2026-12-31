package Zeze.Services;

import static java.util.Objects.requireNonNull;

import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import Zeze.Application;
import Zeze.Builtin.GlobalCoordinatorWithRaft.KeepAlive;
import Zeze.Builtin.GlobalCoordinatorWithRaft.Login;
import Zeze.Builtin.GlobalCoordinatorWithRaft.NormalClose;
import Zeze.Builtin.GlobalCoordinatorWithRaft.ReLogin;
import Zeze.Config;
import Zeze.Net.AsyncSocket;
import Zeze.Net.TcpSocket;
import Zeze.Raft.Agent;
import Zeze.Raft.LeaderIs;
import Zeze.Transaction.DispatchMode;
import Zeze.Transaction.GlobalAgentBase;
import Zeze.Transaction.TransactionLevel;
import Zeze.Util.BootClock;
import Zeze.Util.Reflect;
import Zeze.Util.Task;
import Zeze.Util.TaskCompletionSource;
import harness.Fast;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/**
 * GlobalCoordinatorWithRaftAgent.RaftAgent 登录/重登重试、切主等待与停机清理行为验证：
 * 1. 稳定 Leader 下首次 Login/ReLogin 返回 BindSocketFail 时无需切主即可自动退避重试成功，
 *    且携带 debugMode 与配置的 GlobalCoordinatorLoginTimeout；
 * 2. waitLoginSuccess() 期间触发 startNewLogin() 替换 future 并完成新 future 时正常返回，
 *    不抛 CancellationException 也不触发 FastFail；
 * 3. close() 期间存在待决 Login 时无递归、无重试定时器泄漏，且等待线程立即退出。
 */
@Fast
public class TestGlobalCoordinatorWithRaftAgentLogin {

	private static Application newTestApp(int serverId, int loginTimeoutMs) throws Exception {
		var config = new Config();
		config.setServerId(serverId);
		config.setNoDatabase(true);
		config.setServiceManager("disable");
		config.setGlobalCoordinatorLoginTimeout(loginTimeoutMs);
		return new Application("UnitTest.RaftGlobalAgentLogin." + serverId, config);
	}

	private static LeaderIs newLeaderIs(String leaderId, long term) throws Exception {
		var leaderIs = new LeaderIs();
		Object arg = leaderIs.Argument;
		var setLeaderId = arg.getClass().getDeclaredMethod("setLeaderId", String.class);
		setLeaderId.setAccessible(true);
		setLeaderId.invoke(arg, leaderId);
		var setTerm = arg.getClass().getDeclaredMethod("setTerm", long.class);
		setTerm.setAccessible(true);
		setTerm.invoke(arg, term);
		var setLeader = arg.getClass().getDeclaredMethod("setLeader", boolean.class);
		setLeader.setAccessible(true);
		setLeader.invoke(arg, true);
		return leaderIs;
	}

	// 确认指定登录 Future 已有实际等待者，避免 stop / 替换早于 waitLoginSuccess。
	private static void awaitLoginWaiter(GlobalCoordinatorWithRaftAgent.RaftAgent agent) throws Exception {
		var login = GlobalCoordinatorWithRaftAgent.RaftAgent.class.getDeclaredField("loginFuture");
		login.setAccessible(true);
		var future = login.get(agent);
		var head = TaskCompletionSource.class.getDeclaredField("waitHead");
		head.setAccessible(true);
		var deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
		while (head.get(future) == null) {
			Assertions.assertTrue(System.nanoTime() < deadline, "no waiter on login future");
			Thread.sleep(1);
		}
	}

	@Test
	@Timeout(60)
	public void testStableLeaderRetriesLoginAndReLoginAfterBindSocketFail(@TempDir Path tempDir) throws Exception {
		Task.tryInitThreadPool();
		var loginAttempts = new AtomicInteger();
		var reloginAttempts = new AtomicInteger();
		var observedDebugMode = new AtomicBoolean();
		var serverSocketRef = new AtomicReference<@Nullable AsyncSocket>();
		var portRef = new AtomicInteger();

		var fakeServer = new HandshakeServer("UnitTest.FakeRaftGlobalServer", new Config()) {
			{
				AddFactoryHandle(Login.TypeId_, new ProtocolFactoryHandle<>(Login::new, rpc -> {
					observedDebugMode.set(rpc.Argument.isDebugMode());
					if (loginAttempts.incrementAndGet() == 1) {
						rpc.SendResultCode(GlobalCoordinatorConst.LoginBindSocketFail);
						return 0L;
					}
					rpc.Result.setMaxNetPing(1500);
					rpc.Result.setServerProcessTime(10_000);
					rpc.Result.setServerReleaseTimeout(60_000);
					rpc.Result.setLeaseEnabled(true);
					rpc.Result.setPermissionEpoch(1L);
					rpc.Result.setLeaseDurationMs(30_000);
					rpc.Result.setFenceSlotCount(64);
					rpc.Result.setDeploymentId("test-raft-login-retry");
					rpc.SendResultCode(0);
					return 0L;
				}, TransactionLevel.None, DispatchMode.Direct));
				AddFactoryHandle(ReLogin.TypeId_, new ProtocolFactoryHandle<>(ReLogin::new, rpc -> {
					if (reloginAttempts.incrementAndGet() == 1) {
						rpc.SendResultCode(GlobalCoordinatorConst.BindConflict);
						return 0L;
					}
					rpc.SendResultCode(0);
					return 0L;
				}, TransactionLevel.None, DispatchMode.Direct));
				AddFactoryHandle(NormalClose.TypeId_, new ProtocolFactoryHandle<>(NormalClose::new, rpc -> {
					rpc.SendResultCode(0);
					return 0L;
				}, TransactionLevel.None, DispatchMode.Direct));
				AddFactoryHandle(LeaderIs.TypeId_, new ProtocolFactoryHandle<>(LeaderIs::new, null,
						TransactionLevel.None, DispatchMode.Direct));
			}

			@Override
			public void OnHandshakeDone(AsyncSocket so) throws Exception {
				super.OnHandshakeDone(so);
				serverSocketRef.set(so);
				newLeaderIs("127.0.0.1_" + portRef.get(), 1L).Send(so);
			}
		};

		GlobalCoordinatorWithRaftAgent globalCoordAgent = null;
		try {
			var listener = (TcpSocket)fakeServer.newServerSocket(new InetSocketAddress("127.0.0.1", 0), null);
			int port = requireNonNull(listener.getLocalInet()).getPort();
			portRef.set(port);
			var raftXml = tempDir.resolve("raft-global-retry.xml");
			Files.writeString(raftXml, """
					<?xml version="1.0" encoding="utf-8"?>
					<raft Name="test_raft_global_login_retry">
						<node Host="127.0.0.1" Port="%d"/>
					</raft>
					""".formatted(port));

			var app = newTestApp(7001, 12_345);
			globalCoordAgent = new GlobalCoordinatorWithRaftAgent(app, new String[]{raftXml.toString()});
			// start() -> waitLoginSuccess()：首次 Login 收到 LoginBindSocketFail 后，稳定 Leader 不再发 LeaderIs，
			// RaftAgent 必须自动退避重试并在第二次 Login 完成后返回。
			globalCoordAgent.start();

			var raftAgent = globalCoordAgent.getAgents()[0];
			Assertions.assertEquals(2, loginAttempts.get(), "Login must retry on LoginBindSocketFail");
			Assertions.assertEquals(1L, raftAgent.getLoginTimes().get());
			Assertions.assertEquals(GlobalLeaseCoordinator.isUnsafeDebugLeaseDisabled(), observedDebugMode.get(),
					"Login must carry GlobalLeaseCoordinator.isUnsafeDebugLeaseDisabled()");

			// 触发同一 Leader 新 term 的 ReLogin：首次返回 BindConflict，无需再次切主即可重试成功。
			var so = requireNonNull(serverSocketRef.get());
			newLeaderIs("127.0.0.1_" + port, 2L).Send(so);
			long deadline = System.currentTimeMillis() + 15_000;
			while (raftAgent.getLoginTimes().get() < 2 && System.currentTimeMillis() < deadline)
				Thread.sleep(50);
			Assertions.assertEquals(2L, raftAgent.getLoginTimes().get(), "ReLogin must retry and succeed");
			Assertions.assertEquals(2, reloginAttempts.get(), "ReLogin must retry on BindConflict");
			raftAgent.waitLoginSuccess();
		} finally {
			if (globalCoordAgent != null)
				globalCoordAgent.stop();
			fakeServer.stop();
		}
	}

	@Test
	@Timeout(60)
	public void replacedLoginCannotBindAfterItsInitialGenerationCheck(@TempDir Path tempDir) throws Exception {
		Task.tryInitThreadPool();
		var old = new CompletableFuture<Login>();
		var current = new CompletableFuture<Login>();
		var port = new AtomicInteger();
		var server = new HandshakeServer("UnitTest.RaftLoginGeneration", new Config()) {
			{
				AddFactoryHandle(Login.TypeId_, new ProtocolFactoryHandle<>(Login::new, rpc -> {
					rpc.Result.setLeaseEnabled(true);
					rpc.Result.setPermissionEpoch(1);
					rpc.Result.setLeaseDurationMs(30_000);
					rpc.Result.setFenceSlotCount(64);
					if (!old.complete(rpc))
						current.complete(rpc);
					return 0;
				}, TransactionLevel.None, DispatchMode.Direct));
				AddFactoryHandle(NormalClose.TypeId_, new ProtocolFactoryHandle<>(NormalClose::new, rpc -> {
					rpc.SendResultCode(0);
					return 0;
				}, TransactionLevel.None, DispatchMode.Direct));
				AddFactoryHandle(LeaderIs.TypeId_, new ProtocolFactoryHandle<>(LeaderIs::new, null,
						TransactionLevel.None, DispatchMode.Direct));
			}

			@Override
			public void OnHandshakeDone(AsyncSocket so) throws Exception {
				super.OnHandshakeDone(so);
				newLeaderIs("127.0.0.1_" + port.get(), 1).Send(so);
			}
		};
		try (var threads = Executors.newVirtualThreadPerTaskExecutor()) {
			var listener = (TcpSocket)server.newServerSocket(new InetSocketAddress("127.0.0.1", 0), null);
			port.set(requireNonNull(listener.getLocalInet()).getPort());
			var xml = tempDir.resolve("generation.xml");
			Files.writeString(xml, """
					<raft Name="test_raft_login_generation">
						<node Host="127.0.0.1" Port="%d"/>
					</raft>
					""".formatted(port.get()));
			var app = newTestApp(harness.FastServerIds.takeoverPoolNext(), 15_000);
			var global = new GlobalCoordinatorWithRaftAgent(app, new String[]{xml.toString()});
			try {
				var agent = global.getAgents()[0];
				requireNonNull(agent.getRaftClient().getClient()).start();
				var first = old.get(5, TimeUnit.SECONDS);
				Future<Long> observed;
				agent.lock();
				try {
					first.SendResultCode(0);
					awaitQueued(agent, 1);
					var change = agent.getClass().getDeclaredMethod("raftOnSetLeader", Agent.class);
					change.setAccessible(true);
					change.invoke(agent, agent.getRaftClient());
					observed = threads.submit(() -> {
						agent.lock();
						try {
							return agent.getLoginTimes().get();
						} finally {
							agent.unlock();
						}
					});
					awaitQueued(agent, 2);
				} finally {
					agent.unlock();
				}
				Assertions.assertEquals(0, observed.get(5, TimeUnit.SECONDS));
				current.get(5, TimeUnit.SECONDS).SendResultCode(0);
				agent.waitLoginSuccess();
				Assertions.assertEquals(1, agent.getLoginTimes().get());
			} finally {
				global.stop();
			}
		} finally {
			server.stop();
		}
	}

	private static void awaitQueued(GlobalCoordinatorWithRaftAgent.RaftAgent agent, int count) {
		var deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
		while (agent.getQueueLength() < count) {
			Assertions.assertTrue(System.nanoTime() < deadline, "login callback did not reach the lock");
			Thread.yield();
		}
	}

	@Test
	@Timeout(6)
	public void waitLoginHonorsConfiguredTimeout(@TempDir Path tempDir) throws Exception {
		Task.tryInitThreadPool();
		var raftXml = tempDir.resolve("raft-login-timeout.xml");
		Files.writeString(raftXml, """
				<raft Name="test_raft_login_timeout"><node Host="127.0.0.1" Port="19635"/></raft>
				""");
		var app = newTestApp(harness.FastServerIds.takeoverPoolNext(), 200);
		var global = new GlobalCoordinatorWithRaftAgent(app, new String[]{raftXml.toString()});
		try {
			var agent = global.getAgents()[0];
			long start = System.nanoTime();
			var failure = Assertions.assertThrows(IllegalStateException.class, agent::waitLoginSuccess);
			long elapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
			Assertions.assertEquals("login timeout.", failure.getMessage());
			Assertions.assertTrue(elapsed >= 150 && elapsed < 3000, "login wait ms=" + elapsed);
		} finally {
			global.stop();
			app.stop();
		}
	}

	@Test
	@Timeout(20)
	public void synchronousSendRejectionRetriesWithoutLeaderChange(@TempDir Path tempDir) throws Exception {
		Task.tryInitThreadPool();
		var raftXml = tempDir.resolve("raft-login-retry.xml");
		Files.writeString(raftXml, """
				<raft Name="test_raft_login_retry"><node Host="127.0.0.1" Port="19634"/></raft>
				""");
		for (boolean bound : new boolean[]{false, true}) {
			var app = newTestApp(harness.FastServerIds.takeoverPoolNext(), 15_000);
			var global = new GlobalCoordinatorWithRaftAgent(app, new String[]{raftXml.toString()});
			var agent = global.getAgents()[0];
			try {
				if (bound) {
					var init = GlobalAgentBase.class.getDeclaredMethod("initBoundLeaseLocked", long.class,
							String.class, int.class, int.class, long.class);
					init.setAccessible(true);
					agent.lock();
					try {
						init.invoke(agent, 1L, "dep-retry", 30_000, 4, BootClock.bootTimeNanos());
					} finally {
						agent.unlock();
					}
				}
				var client = agent.getRaftClient();
				var field = Agent.class.getDeclaredField("pending");
				field.setAccessible(true);
				var pending = (Zeze.Util.ConcurrentHashMapOrdered<?, ?>)requireNonNull(field.get(client));
				// 不启动网络连接，两个未决请求可稳定触发 Agent.send 的同步拒绝。
				client.send(new KeepAlive(), p -> 0);
				client.send(new KeepAlive(), p -> 0);
				client.setPendingLimit(1);
				var change = agent.getClass().getDeclaredMethod("raftOnSetLeader", Agent.class);
				change.setAccessible(true);
				change.invoke(agent, client);
				Assertions.assertEquals(2, pending.size());
				client.setPendingLimit(-1);
				long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
				while (pending.size() < 3 && System.nanoTime() < deadline)
					Thread.sleep(10);
				Assertions.assertEquals(3, pending.size());
				int loginCount = 0;
				for (var rpc : pending) {
					if (bound ? rpc instanceof ReLogin : rpc instanceof Login)
						loginCount++;
				}
				Assertions.assertEquals(1, loginCount);
			} finally {
				agent.markReleased();
				global.stop();
				app.stop();
			}
		}
	}

	@Test
	@Timeout(60)
	public void testWaitLoginSuccessSurvivesStartNewLoginWithoutFastFail(@TempDir Path tempDir) throws Exception {
		Task.tryInitThreadPool();
		var raftXml = tempDir.resolve("raft-global-replace.xml");
		Files.writeString(raftXml, """
				<?xml version="1.0" encoding="utf-8"?>
				<raft Name="test_raft_global_replace_future">
					<node Host="127.0.0.1" Port="19631"/>
				</raft>
				""");
		var app = newTestApp(7002, 5000);
		var globalCoordAgent = new GlobalCoordinatorWithRaftAgent(app, new String[]{raftXml.toString()});
		var workers = Executors.newSingleThreadExecutor();
		try {
			var raftAgent = globalCoordAgent.getAgents()[0];
			var waiter = workers.submit(() -> {
				raftAgent.waitLoginSuccess();
				return Boolean.TRUE;
			});

			awaitLoginWaiter(raftAgent);
			var startNewLogin = GlobalCoordinatorWithRaftAgent.RaftAgent.class.getDeclaredMethod("startNewLogin");
			startNewLogin.setAccessible(true);
			@SuppressWarnings("unchecked")
			var replacement = (TaskCompletionSource<Boolean>)requireNonNull(startNewLogin.invoke(raftAgent));
			awaitLoginWaiter(raftAgent);
			replacement.setResult(true);

			Assertions.assertTrue(waiter.get(10, TimeUnit.SECONDS),
					"waitLoginSuccess must re-read replaced future and succeed instead of throwing CancellationException");

			var lastErrorTimeField = Zeze.Transaction.GlobalAgentBase.class.getDeclaredField("lastErrorTime");
			lastErrorTimeField.setAccessible(true);
			Assertions.assertEquals(0L, lastErrorTimeField.getLong(raftAgent),
					"leader switch future replacement must not trigger FastFail");
		} finally {
			workers.shutdownNow();
			globalCoordAgent.stop();
		}
	}

	@Test
	@Timeout(60)
	public void testCloseWithPendingLoginDoesNotRecurseAndUnblocksWaiter(@TempDir Path tempDir) throws Exception {
		Task.tryInitThreadPool();
		var raftXml = tempDir.resolve("raft-global-close.xml");
		Files.writeString(raftXml, """
				<?xml version="1.0" encoding="utf-8"?>
				<raft Name="test_raft_global_close_pending">
					<node Host="127.0.0.1" Port="19632"/>
				</raft>
				""");
		var app = newTestApp(7003, 15_000);
		var globalCoordAgent = new GlobalCoordinatorWithRaftAgent(app, new String[]{raftXml.toString()});
		var workers = Executors.newSingleThreadExecutor();
		try {
			var raftAgent = globalCoordAgent.getAgents()[0];
			var onSetLeader = GlobalCoordinatorWithRaftAgent.RaftAgent.class
					.getDeclaredMethod("raftOnSetLeader", Zeze.Raft.Agent.class);
			onSetLeader.setAccessible(true);
			onSetLeader.invoke(raftAgent, raftAgent.getRaftClient());

			var pendingField = Zeze.Raft.Agent.class.getDeclaredField("pending");
			pendingField.setAccessible(true);
			var pending = (Zeze.Util.ConcurrentHashMapOrdered<?, ?>)requireNonNull(
					pendingField.get(raftAgent.getRaftClient()));
			Assertions.assertEquals(1, pending.size(), "Login rpc must be pending");
			var pendingLogin = (Login)pending.iterator().next();
			Assertions.assertEquals(15_000, pendingLogin.getTimeout(),
					"Login must apply GlobalCoordinatorLoginTimeout");
			Assertions.assertEquals(GlobalLeaseCoordinator.isUnsafeDebugLeaseDisabled(), pendingLogin.Argument.isDebugMode(),
					"Login must carry GlobalLeaseCoordinator.isUnsafeDebugLeaseDisabled()");

			var waiter = workers.submit(() -> {
				try {
					raftAgent.waitLoginSuccess();
					return null;
				} catch (Throwable e) {
					return e;
				}
			});

			awaitLoginWaiter(raftAgent);
			long closeAt = System.currentTimeMillis();
			Assertions.assertDoesNotThrow(globalCoordAgent::stop);

			var ex = waiter.get(10, TimeUnit.SECONDS);
			long elapsedAfterClose = System.currentTimeMillis() - closeAt;
			Assertions.assertNotNull(ex, "waitLoginSuccess must fail after close");
			Assertions.assertInstanceOf(IllegalStateException.class, ex);
			Assertions.assertTrue(requireNonNull(ex.getMessage()).contains("closed"),
					"expect closed error, but: " + ex.getMessage());
			Assertions.assertTrue(elapsedAfterClose < 5_000,
					"waitLoginSuccess must exit immediately on close, elapsed=" + elapsedAfterClose);

			var retryTaskField = GlobalCoordinatorWithRaftAgent.RaftAgent.class.getDeclaredField("loginRetryTask");
			retryTaskField.setAccessible(true);
			Assertions.assertNull(retryTaskField.get(raftAgent), "no retry timer may leak after close");
		} finally {
			workers.shutdownNow();
			globalCoordAgent.stop();
		}
	}

	@Test
	@Timeout(20)
	public void testWaitLoginSuccessHonorsInterruptAndRestoresFlag(@TempDir Path tempDir) throws Exception {
		Task.tryInitThreadPool();
		var raftXml = tempDir.resolve("raft-global-interrupt.xml");
		Files.writeString(raftXml, """
				<?xml version="1.0" encoding="utf-8"?>
				<raft Name="test_raft_global_interrupt">
					<node Host="127.0.0.1" Port="19633"/>
				</raft>
				""");
		var app = newTestApp(7004, 15_000);
		var globalCoordAgent = new GlobalCoordinatorWithRaftAgent(app, new String[]{raftXml.toString()});
		try {
			var raftAgent = globalCoordAgent.getAgents()[0];
			long startMs = System.currentTimeMillis();
			Thread.currentThread().interrupt();
			try {
				var ex = Assertions.assertThrows(IllegalStateException.class, raftAgent::waitLoginSuccess,
						"R10 F7: waitLoginSuccess must fail fast on interrupt instead of swallowing InterruptedException");
				Assertions.assertTrue(requireNonNull(ex.getMessage()).contains("interrupted"));
				Assertions.assertTrue(Thread.currentThread().isInterrupted(),
						"R10 F7: waitLoginSuccess must preserve thread interrupt flag");
				Assertions.assertTrue(System.currentTimeMillis() - startMs < 2_000,
						"R10 F7: interrupted waitLoginSuccess must not block for loginTimeout");
			} finally {
				Thread.interrupted(); // 清理当前测试线程中断标记，避免污染同线程后续用例
			}
		} finally {
			globalCoordAgent.stop();
		}
	}
}
