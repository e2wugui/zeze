package Zeze.Services;

import static java.util.Objects.requireNonNull;

import org.jspecify.annotations.Nullable;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.parallel.ResourceAccessMode;
import org.junit.jupiter.api.parallel.ResourceLock;

import Zeze.Net.AsyncSocket;
import Zeze.Net.Connector;
import Zeze.Net.Service;
import Zeze.Services.GlobalCacheManagerServer;
import Zeze.Services.GlobalCacheManager.Acquire;
import Zeze.Services.GlobalCacheManager.KeepAlive;
import Zeze.Services.GlobalCacheManager.Login;
import Zeze.Transaction.DispatchMode;
import Zeze.Transaction.TransactionLevel;
import Zeze.Util.LongConcurrentHashMap;
import Zeze.Util.Task;
import harness.Fast;

/**
 * FND7-18：stop()取消守护定时器后若在飞扫描仍在跑就拆依赖，扫描的kick()会在拆除窗口内
 * 访问已停止的Service。组件化后由DaemonTimer.stop内聚"关门→cancel→限时等待在飞一轮"，
 * 且server引用已墓碑化（stop只停止对象不杀引用）——晚到扫描读到已停止Service时
 * GetSocket安全返回null，不再NPE。本测试钉死的行为不变：stop必须等在飞扫描结束。
 * <p>
 * 构造性场景（同步GCM单例，两个超时会话；时序由测试持有的会话锁控制）：
 * 1. A、B登录并置为超时会话；测试先占住两会话锁，等守护扫描到来阻塞在第一把锁上；
 * 2. 清空两个服务端socket的userState并关闭之——stop()的server.stop()关闭会话socket时
 *    会同步回调OnSocketClose→tryUnBindSocket抢会话锁（那会让stop自己阻塞、掩盖缺陷），
 *    清空userState后stop路径不再触碰会话锁，可自由跑到拆除段；
 * 3. 后台stop()：缺等待的形态毫秒级完成（cancel只挡住了派发）——断言1红；
 * 4. 放行会话锁：修复后扫描在拆依赖前完整跑完（A、B的sessionId都被kick清零）。
 */
@ResourceLock(value = "GlobalCacheManagerServer.instance", mode = ResourceAccessMode.READ_WRITE)
@Fast
public class TestGcmStopWaitsDaemon {
	private static final int PORT = 19718; // @Fast固定端口独占（与TestFnd717经ResourceLock串行）
	private static final int SERVER_ID_A = 9401;
	private static final int SERVER_ID_B = 9402;

	private static @Nullable RawClient clientA;
	private static @Nullable RawClient clientB;
	private static @Nullable GlobalCacheManagerServer gcm;
	private static @Nullable ExecutorService stopExecutor;

	/** 裸协议客户端：只需Login（kick由服务端单向发起）。 */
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
			var connector = new Connector("127.0.0.1", PORT, false);
			getConfig().addConnector(connector);
			start();
			return connector.WaitReady();
		}
	}

	@BeforeAll
	public static void setUp() throws Exception {
		Task.tryInitThreadPool();
		// 同步版是进程内单例；与TestGcmDaemonOffScheduler/TestReduceReplyAdmission/
		// TestGcmSyncReleaseGeneration经@ResourceLock(READ_WRITE)串行使用（默认READ不互斥），
		// TestEnvLauncherListener在test任务被关闭且只启动异步版。
		gcm = GlobalCacheManagerServer.getInstance();
		timer().setPeriodMs(250);
		gcm.start(null, PORT, null);
		stopExecutor = Executors.newSingleThreadExecutor(r -> new Thread(r, "UnitTest.GcmStopWait.stop"));
	}

	@AfterAll
	public static void tearDown() throws Exception {
		if (stopExecutor != null)
			stopExecutor.shutdownNow();
		for (var c : new @Nullable RawClient[]{clientA, clientB})
			if (c != null)
				c.stop();
		if (gcm != null) {
			try {
				gcm.stop();
			} finally {
				timer().setPeriodMs(5000);
			}
		}
	}

	private static Zeze.Util.DaemonTimer timer() throws Exception {
		var field = GlobalCacheManagerServer.class.getDeclaredField("achillesHeelDaemonTimer");
		field.setAccessible(true);
		return (Zeze.Util.DaemonTimer)field.get(gcm);
	}

	private static ReentrantLock sessionHolder(int serverId) throws Exception {
		var sessionsField = GlobalCacheManagerServer.class.getDeclaredField("sessions");
		sessionsField.setAccessible(true);
		@SuppressWarnings("unchecked")
		var sessions = (LongConcurrentHashMap<ReentrantLock>)sessionsField.get(gcm);
		var holder = sessions.get(serverId);
		Assertions.assertNotNull(holder, "session must exist, serverId=" + serverId);
		return holder;
	}

	private static void staleSession(ReentrantLock holder) throws Exception {
		var setActiveTime = holder.getClass().getDeclaredMethod("setActiveTime", long.class);
		setActiveTime.setAccessible(true);
		// 远早于globalDaemonTimeout（默认约75s），守护tick必然判定超时
		setActiveTime.invoke(holder, System.currentTimeMillis() - 10_000_000L);
	}

	private static long holderSessionId(ReentrantLock holder) throws Exception {
		var field = holder.getClass().getDeclaredField("sessionId");
		field.setAccessible(true);
		return field.getLong(holder);
	}

	private static Service serverService() throws Exception {
		var field = GlobalCacheManagerServer.class.getDeclaredField("server");
		field.setAccessible(true);
		return (Service)field.get(gcm);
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
		login.Argument.globalCacheManagerHashIndex = 0;
		Assertions.assertTrue(login.SendForWait(socket, 10_000).await(10_000), "login await, serverId=" + serverId);
		Assertions.assertFalse(login.isTimeout(), "login timeout");
		Assertions.assertEquals(0, login.getResultCode(), "login resultCode");
		return socket;
	}

	@Test
	@Timeout(90)
	public void testStopWaitsInFlightDaemonAndKicksAllStaleSessions() throws Exception {
		clientA = new RawClient("UnitTest.GcmStopWait.A");
		clientB = new RawClient("UnitTest.GcmStopWait.B");
		login(clientA, SERVER_ID_A);
		login(clientB, SERVER_ID_B);

		var holderA = sessionHolder(SERVER_ID_A);
		var holderB = sessionHolder(SERVER_ID_B);
		Assertions.assertNotEquals(0L, holderSessionId(holderA), "A登录后必须绑定socket");
		Assertions.assertNotEquals(0L, holderSessionId(holderB), "B登录后必须绑定socket");

		// 1. 两个超时会话；测试占住两把会话锁，守护扫描到来后阻塞在第一把上（本轮检查未完成）
		holderA.lock();
		holderB.lock();
		try {
			staleSession(holderA);
			staleSession(holderB);
			Assertions.assertTrue(waitUntil(() -> holderA.hasQueuedThreads() || holderB.hasQueuedThreads(), 12_000),
					"守护扫描未阻塞在会话锁上");

			// 2. 清空userState并关闭两个服务端socket：stop()的server.stop()关socket时同步回调
			//    OnSocketClose→tryUnBindSocket会抢会话锁（掩盖缺陷），清掉后stop路径不再触碰
			//    会话锁；holder.sessionId保持非零（未解绑），kick路径仍会查询server.GetSocket。
			var server = serverService();
			for (var holder : new ReentrantLock[]{holderA, holderB}) {
				var peer = server.GetSocket(holderSessionId(holder));
				Assertions.assertNotNull(peer, "会话socket必须仍在服务端socket表");
				peer.setUserState(null);
				peer.close();
			}

			var daemon = timer();
			var stopFuture = requireNonNull(stopExecutor).submit(() -> {
				requireNonNull(gcm).stop();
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
