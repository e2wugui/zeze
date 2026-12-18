package Zeze.Transaction;

import org.jspecify.annotations.Nullable;

import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.SocketAddress;
import java.util.concurrent.Executors;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import harness.Fast;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.parallel.Isolated;

import Zeze.Application;
import Zeze.Config;
import Zeze.Services.Daemon;
import Zeze.Transaction.AchillesHeelDaemon;
import Zeze.Transaction.GlobalAgentBase;
import Zeze.Util.Reflect;

/**
 * FND2-T1-1: ProcessDaemon 收到 Release 命令后直接 agents[r.globalIndex] 取 agent，
 * 无 [0, agents.length) 范围校验；Release 的解码（Daemon.Release.decode）接受任意 int。
 * 本地任意进程向 ProcessDaemon 的 loopback UDP 端口发送一个命令号=3、globalIndex 越界的
 * 报文，AIOOBE 逃逸到外层 catch (Throwable) → halt(321321)，单包杀死整个进程。
 * 修复后：越界包记 error 丢弃，处理体整体 try-catch 兜底，线程必须持续存活。
 */
@Fast
@Isolated("ProcessDaemon 使用 JVM 级属性")
@Timeout(15)
public class TestAchillesHeelDaemonReleaseRange {
	private @Nullable Application app;
	private @Nullable AchillesHeelDaemon daemon;
	private @Nullable DatagramSocket peer;
	private @Nullable SocketAddress daemonAddress;
	private final @Nullable String oldPort = System.getProperty(Daemon.propertyNamePort);
	private final @Nullable String oldInstanceId = System.getProperty(Daemon.propertyNameInstanceId);
	private static final long INSTANCE_ID = 17;

	private GlobalAgentBase setup(AtomicInteger checks, AtomicInteger releases) throws Exception {
		peer = new DatagramSocket(0, InetAddress.getLoopbackAddress());
		peer.setSoTimeout(3000);
		System.setProperty(Daemon.propertyNamePort, String.valueOf(peer.getLocalPort()));
		System.setProperty(Daemon.propertyNameInstanceId, Long.toString(INSTANCE_ID));
		var config = new Config();
		config.setServiceManager("disable");
		config.setNoDatabase(true); // 仅需要守护线程骨架，不需要数据库
		config.setServerId(7311);
		app = new Application("TestAchillesHeelDaemonReleaseRange", config);
		var agent = new GlobalAgentBase(app) {
			@Override
			protected void cancelPending() {
			}

			@Override
			public CheckReleaseResult checkReleaseTimeout(long now, int timeout) {
				checks.incrementAndGet();
				return CheckReleaseResult.NoRelease;
			}

			@Override
			public void keepAlive() {
			}

			@Override
			public void startRelease(Zeze.Application zeze, @Nullable Runnable endAction) {
				releases.incrementAndGet();
			}
		};
		startProcessDaemon(agent);
		return agent;
	}

	private void startProcessDaemon(GlobalAgentBase... agents) throws Exception {
		var socket = java.util.Objects.requireNonNull(peer);
		daemon = new AchillesHeelDaemon(java.util.Objects.requireNonNull(app), agents);
		var register = Assertions.assertInstanceOf(Daemon.Register.class, Daemon.receiveCommand(socket));
		daemonAddress = register.peer;
		acknowledge(socket, register);
		for (int i = 0; i < agents.length; i++) {
			agents[i].globalCacheManagerHashIndex = i;
			daemon.onInitialize(agents[i]);
		}
		var configs = new java.util.HashSet<Integer>();
		long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(4);
		while (configs.size() < agents.length && System.nanoTime() - deadline < 0) {
			if (Daemon.receiveCommand(socket) instanceof Daemon.GlobalOn on) {
				Assertions.assertTrue(on.globalIndex >= 0 && on.globalIndex < agents.length);
				acknowledge(socket, on);
				configs.add(on.globalIndex);
			}
		}
		Assertions.assertEquals(agents.length, configs.size());
		daemon.start();
	}

	private static void acknowledge(DatagramSocket peer, Daemon.Command cmd) throws Exception {
		Daemon.sendCommand(peer, java.util.Objects.requireNonNull(cmd.peer),
				new Daemon.CommonResult(cmd.reliableSerialNo, INSTANCE_ID, 0));
	}

	@AfterEach
	void tearDown() throws Exception {
		try {
			var socket = peer;
			var running = daemon;
			if (running == null)
				return;
			if (socket == null || daemonAddress == null) {
				running.stopAndJoin();
				return;
			}
			try (var executor = Executors.newSingleThreadExecutor()) {
				var stopped = executor.submit(running::stopAndJoin);
				long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
				while (System.nanoTime() - deadline < 0) {
					if (Daemon.receiveCommand(socket) instanceof Daemon.Unregister request) {
						acknowledge(socket, request);
						stopped.get(5, TimeUnit.SECONDS);
						return;
					}
				}
				Assertions.fail("未收到注销请求");
			}
		} finally {
			if (peer != null)
				peer.close();
			if (oldPort != null)
				System.setProperty(Daemon.propertyNamePort, oldPort);
			else
				System.clearProperty(Daemon.propertyNamePort);
			if (oldInstanceId != null)
				System.setProperty(Daemon.propertyNameInstanceId, oldInstanceId);
			else
				System.clearProperty(Daemon.propertyNameInstanceId);
		}
	}

	@Test
	public void testReleaseOutOfRangePoisonPacket() throws Exception {
		var checks = new AtomicInteger();
		var releases = new AtomicInteger();
		var agent = setup(checks, releases);
		var socket = java.util.Objects.requireNonNull(peer);
		var address = java.util.Objects.requireNonNull(daemonAddress);
		for (var index : new int[]{-1, 1, 100, Integer.MAX_VALUE, Integer.MIN_VALUE})
			Daemon.sendCommand(socket, address, new Daemon.Release(INSTANCE_ID, index));
		assertProgress(socket, agent, checks, releases);

		Daemon.sendCommand(socket, address, new Daemon.Release(INSTANCE_ID, 0));
		assertProgress(socket, agent, checks, releases);
	}

	// 周期巡检也会唤醒。只验证发包后传输、巡检均继续且健康分片不被释放。
	private static void assertProgress(DatagramSocket socket, GlobalAgentBase agent,
	                                   AtomicInteger checks, AtomicInteger releases) throws Exception {
		long activity = Math.max(System.currentTimeMillis(), agent.getActiveTime() + 1);
		agent.setActiveTime(activity);
		int target = checks.get() + 2;
		long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
		while (System.nanoTime() - deadline < 0) {
			if (Daemon.receiveCommand(socket) instanceof Daemon.ActiveTime report
					&& report.activeTime == activity && checks.get() >= target) {
				Assertions.assertEquals(0, report.globalIndex);
				Assertions.assertEquals(0, releases.get(), "健康分片不应释放");
				return;
			}
		}
		Assertions.fail("未收到活动时间 " + activity + " 或巡检未继续，checks=" + checks.get());
	}

	private static Application newNoDbApp(String name) throws Exception {
		var config = new Config();
		config.setServiceManager("disable");
		config.setNoDatabase(true);
		config.setServerId(7311);
		return new Application(name, config);
	}

	// 两分片保活计数等待式断言：daemon循环对同一agent先startRelease（开latch）后keepAlive（ka++），
	// latch通过后立即读计数会落在两语句的调度间隙里（满载GC/抢占拉宽间隙，累计3现裸断言红）。
	// 轮询至两分片均>0，有界超时；超时=真红（keepAlive每tick必调，1s tick下5s预算足够宽裕）。
	private static void assertKeepAliveAttempted(AtomicInteger ka0, AtomicInteger ka1) throws InterruptedException {
		long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
		while (ka0.get() <= 0 || ka1.get() <= 0) {
			if (System.nanoTime() - deadline > 0)
				Assertions.fail("两分片保活均应被继续尝试 ka0=" + ka0.get() + " ka1=" + ka1.get());
			Thread.sleep(50);
		}
	}

	private static GlobalAgentBase newStubAgent(Application app, boolean failKeepAlive,
												boolean failCheckRelease, CountDownLatch releaseLatch,
												AtomicInteger keepAliveCalls) {
		var agent = new GlobalAgentBase(app) {
			@Override
			protected void cancelPending() {
			}

			@Override
			public CheckReleaseResult checkReleaseTimeout(long now, int timeout) {
				if (failCheckRelease)
					throw new RuntimeException("simulated checkReleaseTimeout failure");
				return CheckReleaseResult.NoRelease;
			}

			@Override
			public void keepAlive() {
				keepAliveCalls.incrementAndGet();
				if (failKeepAlive)
					throw new IllegalStateException("too many pending");
			}

			@Override
			public void startRelease(Zeze.Application zeze, @Nullable Runnable endAction) {
				releaseLatch.countDown();
			}
		};
		agent.setActiveTime(0L);
		return agent;
	}

	@Test
	public void testThreadDaemonKeepAliveFailureDoesNotBlockStartReleaseOrOtherAgents() throws Exception {
		Assumptions.assumeFalse(Reflect.inDebugMode, "debug mode skips idle startRelease");
		System.clearProperty(Daemon.propertyNamePort);
		app = newNoDbApp("TestAchillesHeelDaemon.threadKeepAlive");
		var release0 = new CountDownLatch(1);
		var release1 = new CountDownLatch(1);
		var ka0 = new AtomicInteger();
		var ka1 = new AtomicInteger();
		var agent0 = newStubAgent(app, true, false, release0, ka0);
		var agent1 = newStubAgent(app, false, false, release1, ka1);

		daemon = new AchillesHeelDaemon(app, new GlobalAgentBase[]{agent0, agent1});
		daemon.start();

		Assertions.assertTrue(release0.await(5, TimeUnit.SECONDS),
				"ThreadDaemon 中 agent0.keepAlive 抛异常不得阻断 agent0.startRelease");
		Assertions.assertTrue(release1.await(5, TimeUnit.SECONDS),
				"ThreadDaemon 中 agent0.keepAlive 抛异常不得阻断 agent1.startRelease");
		assertKeepAliveAttempted(ka0, ka1);
	}

	@Test
	public void testThreadDaemonIsolatesPerAgentException() throws Exception {
		Assumptions.assumeFalse(Reflect.inDebugMode, "debug mode skips idle startRelease");
		System.clearProperty(Daemon.propertyNamePort);
		app = newNoDbApp("TestAchillesHeelDaemon.threadPerAgent");
		var release0 = new CountDownLatch(1);
		var release1 = new CountDownLatch(1);
		var ka0 = new AtomicInteger();
		var ka1 = new AtomicInteger();
		var agent0 = newStubAgent(app, false, true, release0, ka0);
		var agent1 = newStubAgent(app, false, false, release1, ka1);

		daemon = new AchillesHeelDaemon(app, new GlobalAgentBase[]{agent0, agent1});
		daemon.start();

		Assertions.assertTrue(release1.await(5, TimeUnit.SECONDS),
				"ThreadDaemon 中 agent0 异常不得跳过后续分片 agent1 的巡检与 startRelease");
	}

	@Test
	public void testProcessDaemonKeepAliveFailureDoesNotBlockStartRelease() throws Exception {
		Assumptions.assumeFalse(Reflect.inDebugMode, "debug mode skips idle startRelease");
		peer = new DatagramSocket(0, InetAddress.getLoopbackAddress());
		peer.setSoTimeout(3000);
		System.setProperty(Daemon.propertyNamePort, String.valueOf(peer.getLocalPort()));
		System.setProperty(Daemon.propertyNameInstanceId, Long.toString(INSTANCE_ID));
		app = newNoDbApp("TestAchillesHeelDaemon.processKeepAlive");
		var release0 = new CountDownLatch(1);
		var release1 = new CountDownLatch(1);
		var ka0 = new AtomicInteger();
		var ka1 = new AtomicInteger();
		var agent0 = newStubAgent(app, true, false, release0, ka0);
		var agent1 = newStubAgent(app, false, false, release1, ka1);

		startProcessDaemon(agent0, agent1);

		Assertions.assertTrue(release0.await(5, TimeUnit.SECONDS),
				"ProcessDaemon 中 agent0.keepAlive 抛异常不得阻断 agent0.startRelease");
		Assertions.assertTrue(release1.await(5, TimeUnit.SECONDS),
				"ProcessDaemon 中 agent0.keepAlive 抛异常不得阻断 agent1.startRelease");
		assertKeepAliveAttempted(ka0, ka1);
	}
}
