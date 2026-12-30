package Zeze.Services;

import org.jspecify.annotations.Nullable;

import java.net.InetAddress;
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
import Zeze.Services.GlobalCoordinator.KeepAlive;
import Zeze.Services.GlobalCoordinator.Login;
import Zeze.Transaction.DispatchMode;
import Zeze.Transaction.TransactionLevel;
import Zeze.Util.DaemonTimer;
import Zeze.Util.LongConcurrentHashMap;
import Zeze.Util.Task;
import harness.Fast;

/**
 * 守住 GlobalCoordinator 守护接线（由 {@link DaemonTimer} 承载）：
 * <ol>
 * <li>真实定时器 tick 端到端驱动扫描与超时会话 kick；</li>
 * <li>守护由 {@code achillesHeelDaemonTimer} 字段承载。</li>
 * </ol>
 */
@Fast
public class TestGlobalDaemonOffScheduler {
	private static final int SERVER_ID_A = 9301;

	private static int port;
	private static @Nullable RawClient clientA;
	private static @Nullable GlobalCoordinatorServer global;

	private interface Cond {
		boolean get() throws Exception;
	}

	private static final class RawClient extends Service {
		RawClient(String name) {
			super(name, new Zeze.Config());
			AddFactoryHandle(Login.TypeId_, new ProtocolFactoryHandle<>(
					Login::new, null, TransactionLevel.None, DispatchMode.Direct));
			AddFactoryHandle(KeepAlive.TypeId_, new ProtocolFactoryHandle<>(
					KeepAlive::new, null, TransactionLevel.None, DispatchMode.Direct));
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
		var timer = daemonTimer();
		var period = DaemonTimer.class.getDeclaredField("periodMs");
		period.setAccessible(true);
		Assertions.assertEquals(500L, period.getLong(timer));
		timer.setPeriodMs(250);
		global.start(InetAddress.getLoopbackAddress(), 0, new Zeze.Config());
		var ssField = GlobalCoordinatorServer.class.getDeclaredField("serverSocket");
		ssField.setAccessible(true);
		var ss = (TcpSocket)java.util.Objects.requireNonNull(ssField.get(global));
		port = java.util.Objects.requireNonNull(ss.getLocalInet()).getPort();
	}

	@AfterAll
	public static void tearDown() throws Exception {
		if (clientA != null)
			clientA.stop();
		if (global != null) {
			try {
				global.stop();
			} finally {
				daemonTimer().setPeriodMs(500);
			}
		}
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

	private static DaemonTimer daemonTimer() throws Exception {
		var field = GlobalCoordinatorServer.class.getDeclaredField("achillesHeelDaemonTimer");
		field.setAccessible(true);
		return (DaemonTimer)field.get(global);
	}

	private static boolean scanRunning() throws Exception {
		return daemonTimer().isBusy();
	}

	private static long holderSessionId(ReentrantLock holder) throws Exception {
		var field = holder.getClass().getDeclaredField("sessionId");
		field.setAccessible(true);
		return field.getLong(holder);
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

	@Test
	@Timeout(90)
	public void testDaemonScanRunsOffSchedulerThread() throws Exception {
		clientA = new RawClient("UnitTest.GlobalOffScheduler.A");
		var socketA = clientA.connect();
		var login = new Login();
		login.Argument.serverId = SERVER_ID_A;
		login.Argument.globalCoordinatorHashIndex = 0;
		Assertions.assertTrue(login.SendForWait(socketA, 10_000).await(10_000), "login await");
		Assertions.assertFalse(login.isTimeout(), "login timeout");
		Assertions.assertEquals(0, login.getResultCode(), "login resultCode");

		var holder = sessionHolder(SERVER_ID_A);
		Assertions.assertNotEquals(0L, holderSessionId(holder), "登录后会话必须绑定socket");

		holder.lock();
		try {
			staleSession(holder);
			Assertions.assertTrue(waitUntil(holder::hasQueuedThreads, 12_000),
					"真实tick必须在12s内派发扫描");
			Assertions.assertTrue(scanRunning(), "扫描在飞标志必须置位");
		} finally {
			holder.unlock();
		}

		Assertions.assertTrue(waitUntil(() -> !scanRunning(), 10_000), "扫描必须结束");
		Assertions.assertTrue(waitUntil(() -> holderSessionId(holder) == 0L, 10_000), "kick必须清零sessionId");

		var clientA2 = new RawClient("UnitTest.GlobalOffScheduler.A2");
		try {
			var socketA2 = clientA2.connect();
			var login2 = new Login();
			login2.Argument.serverId = SERVER_ID_A;
			login2.Argument.globalCoordinatorHashIndex = 0;
			Assertions.assertTrue(login2.SendForWait(socketA2, 10_000).await(10_000), "login2 await");
			Assertions.assertEquals(0, login2.getResultCode(), "login2 resultCode");
			var holder2 = sessionHolder(SERVER_ID_A);
			Assertions.assertNotSame(holder, holder2, "范式 D 新登录必须创建全新不可复用会话对象");
			holder2.lock();
			try {
				staleSession(holder2);
				Assertions.assertTrue(waitUntil(holder2::hasQueuedThreads, 12_000),
						"新一轮tick必须在12s内驱动扫描");
				Assertions.assertTrue(scanRunning(), "扫描在飞标志必须置位");
			} finally {
				holder2.unlock();
			}

			Assertions.assertTrue(waitUntil(() -> !scanRunning(), 10_000), "扫描必须结束");
			Assertions.assertEquals(0L, holderSessionId(holder2), "kick必须清零sessionId");
		} finally {
			clientA2.stop();
		}
	}
}
