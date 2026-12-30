package Zeze.Services;

import static java.util.Objects.requireNonNull;

import org.jspecify.annotations.Nullable;

import java.net.InetAddress;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import Zeze.Net.AsyncSocket;
import Zeze.Net.Connector;
import Zeze.Net.Service;
import Zeze.Net.TcpSocket;
import Zeze.Services.GlobalCoordinator.Acquire;
import Zeze.Services.GlobalCoordinator.KeepAlive;
import Zeze.Services.GlobalCoordinator.Login;
import Zeze.Transaction.DispatchMode;
import Zeze.Transaction.TransactionLevel;
import Zeze.Util.LongConcurrentHashMap;
import Zeze.Util.Task;
import harness.Fast;

/**
 * 验证 {@link GlobalCoordinatorServer#stop()} 必须等待在飞的守护巡检结束后才拆除底层服务。
 */
@Fast
public class TestGlobalStopWaitsDaemon {
	private static final int SERVER_ID_A = 9401;
	private static final int SERVER_ID_B = 9402;

	private static int port;
	private static @Nullable RawClient clientA;
	private static @Nullable RawClient clientB;
	private static @Nullable GlobalCoordinatorServer global;
	private static @Nullable ExecutorService stopExecutor;

	private static final class RawClient extends Service {
		RawClient(String name) {
			super(name, new Zeze.Config());
			AddFactoryHandle(Login.TypeId_, new ProtocolFactoryHandle<>(
					Login::new, null, TransactionLevel.None, DispatchMode.Direct));
			AddFactoryHandle(KeepAlive.TypeId_, new ProtocolFactoryHandle<>(
					KeepAlive::new, null, TransactionLevel.None, DispatchMode.Direct));
			AddFactoryHandle(Acquire.TypeId_, new ProtocolFactoryHandle<>(
					Acquire::new, null, TransactionLevel.None, DispatchMode.Direct));
		}

		AsyncSocket connect() throws Exception {
			var connector = new Connector("127.0.0.1", port, false);
			getConfig().addConnector(connector);
			start();
			return connector.WaitReady();
		}
	}

	@BeforeAll
	public static void setUp() throws Exception {
		Task.tryInitThreadPool();
		global = new GlobalCoordinatorServer();
		global.getGlobalConfig().initialCapacity = 31;
		timer().setPeriodMs(250);
		global.start(InetAddress.getLoopbackAddress(), 0, new Zeze.Config());
		var ssField = GlobalCoordinatorServer.class.getDeclaredField("serverSocket");
		ssField.setAccessible(true);
		var ss = (TcpSocket)requireNonNull(ssField.get(global));
		port = requireNonNull(ss.getLocalInet()).getPort();
		stopExecutor = Executors.newSingleThreadExecutor(r -> new Thread(r, "UnitTest.GlobalStopWait.stop"));
	}

	@AfterAll
	public static void tearDown() throws Exception {
		if (stopExecutor != null)
			stopExecutor.shutdownNow();
		for (var c : new @Nullable RawClient[]{clientA, clientB})
			if (c != null)
				c.stop();
		if (global != null) {
			try {
				global.stop();
			} finally {
				timer().setPeriodMs(500);
			}
		}
	}

	private static Zeze.Util.DaemonTimer timer() throws Exception {
		var field = GlobalCoordinatorServer.class.getDeclaredField("achillesHeelDaemonTimer");
		field.setAccessible(true);
		return (Zeze.Util.DaemonTimer)field.get(global);
	}

	private static ReentrantLock sessionHolder(int serverId) throws Exception {
		var sessionsField = GlobalCoordinatorServer.class.getDeclaredField("sessions");
		sessionsField.setAccessible(true);
		@SuppressWarnings("unchecked")
		var sessions = (LongConcurrentHashMap<ReentrantLock>)sessionsField.get(global);
		var holder = sessions.get(serverId);
		Assertions.assertNotNull(holder, "session must exist, serverId=" + serverId);
		return holder;
	}

	private static void staleSession(ReentrantLock holder) throws Exception {
		var f = holder.getClass().getDeclaredField("activeBootNanos");
		f.setAccessible(true);
		f.setLong(holder, Zeze.Util.BootClock.bootTimeNanos() - java.util.concurrent.TimeUnit.SECONDS.toNanos(10_000));
	}

	private static long holderSessionId(ReentrantLock holder) throws Exception {
		var field = holder.getClass().getDeclaredField("sessionId");
		field.setAccessible(true);
		return field.getLong(holder);
	}

	private static Service serverService() throws Exception {
		var field = GlobalCoordinatorServer.class.getDeclaredField("server");
		field.setAccessible(true);
		return (Service)field.get(global);
	}

	private interface Cond {
		boolean get() throws Exception;
	}

	private static boolean waitUntil(Cond condition, long timeoutMs) throws Exception {
		long deadline = System.currentTimeMillis() + timeoutMs;
		while (System.currentTimeMillis() < deadline) {
			if (condition.get())
				return true;
			//noinspection BusyWait
			Thread.sleep(20);
		}
		return condition.get();
	}

	private static AsyncSocket login(RawClient client, int serverId) throws Exception {
		var socket = client.connect();
		var login = new Login();
		login.Argument.serverId = serverId;
		login.Argument.globalCoordinatorHashIndex = 0;
		Assertions.assertTrue(login.SendForWait(socket, 10_000).await(10_000), "login await, serverId=" + serverId);
		Assertions.assertFalse(login.isTimeout(), "login timeout");
		Assertions.assertEquals(0, login.getResultCode(), "login resultCode");
		return socket;
	}

	@Test
	@Timeout(90)
	public void testStopWaitsInFlightDaemonAndKicksAllStaleSessions() throws Exception {
		clientA = new RawClient("UnitTest.GlobalStopWait.A");
		clientB = new RawClient("UnitTest.GlobalStopWait.B");
		login(clientA, SERVER_ID_A);
		login(clientB, SERVER_ID_B);

		var holderA = sessionHolder(SERVER_ID_A);
		var holderB = sessionHolder(SERVER_ID_B);
		Assertions.assertNotEquals(0L, holderSessionId(holderA), "A登录后必须绑定socket");
		Assertions.assertNotEquals(0L, holderSessionId(holderB), "B登录后必须绑定socket");

		holderA.lock();
		holderB.lock();
		try {
			staleSession(holderA);
			staleSession(holderB);
			Assertions.assertTrue(waitUntil(() -> holderA.hasQueuedThreads() || holderB.hasQueuedThreads(), 12_000),
					"守护扫描未阻塞在会话锁上");

			var server = serverService();
			for (var holder : new ReentrantLock[]{holderA, holderB}) {
				var peer = server.GetSocket(holderSessionId(holder));
				Assertions.assertNotNull(peer, "会话socket必须仍在服务端socket表");
				peer.setUserState(null);
				peer.close();
			}

			var daemon = timer();
			var stopFuture = requireNonNull(stopExecutor).submit(() -> {
				requireNonNull(global).stop();
				return new long[]{holderSessionId(holderA), holderSessionId(holderB)};
			});
			Assertions.assertTrue(waitUntil(daemon::isShutdown, 1500), "stop未关闭定时器");
			Assertions.assertFalse(stopFuture.isDone(), "扫描被阻塞时stop不得返回");
			holderA.unlock();
			holderB.unlock();
			Assertions.assertArrayEquals(new long[2], stopFuture.get(30, TimeUnit.SECONDS),
					"stop返回时两个过期会话都应已解绑");
		} finally {
			if (holderA.isHeldByCurrentThread())
				holderA.unlock();
			if (holderB.isHeldByCurrentThread())
				holderB.unlock();
		}
	}
}
