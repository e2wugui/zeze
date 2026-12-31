package Zeze.Transaction;

import org.jspecify.annotations.Nullable;

import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.SocketAddress;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import harness.Fast;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import Zeze.Application;
import Zeze.Config;
import Zeze.Services.Daemon;
import Zeze.Util.BootClock;

/**
 * 守护线程抗异常与越界 UDP 报文防护测试（范式 D 单轨租约巡检）：
 * <ol>
 *     <li>ProcessDaemon 收到越界 globalIndex 的 {@link Daemon.Release} 毒包必须丢弃并持续存活；</li>
 *     <li>ThreadDaemon / ProcessDaemon 中某分片 {@code keepAlive()} 或租约巡检抛出异常不得阻断其他分片巡检与保活。</li>
 * </ol>
 */
@Fast
@Timeout(15)
public class TestAchillesHeelDaemonReleaseRange {
	private @Nullable Application app;
	private @Nullable AchillesHeelDaemon daemon;
	private @Nullable DatagramSocket peer;
	private @Nullable SocketAddress daemonAddress;
	private static final long INSTANCE_ID = 17;

	@Test
	void idleLeaseSchedulesRenewalBeforeExpiry() throws Exception {
		var config = new Config();
		config.setServiceManager("disable");
		config.setNoDatabase(true);
		config.setServerId(7311);
		app = new Application("TestAchillesHeelDaemonReleaseRange", config);
		for (var window : new int[][]{{500, 100}, {2000, 200}, {30000, 3000}}) {
			var calls = new AtomicInteger();
			var agent = new GlobalAgentBase(app) {
				@Override
				public void keepAlive() {
					calls.incrementAndGet();
				}

				@Override
				public void markTaintedAndHalt(String reason) {
					Assertions.fail(reason);
				}
			};
			long start = BootClock.bootTimeNanos();
			agent.initBoundLeaseLocked(1, "idle", window[0], 4, start);
			var checker = new AchillesHeelDaemon(app, new GlobalAgentBase[]{agent}, null);
			long wake = checker.tickLeaseAgent(agent, 0, start);
			Assertions.assertEquals(start + TimeUnit.MILLISECONDS.toNanos(window[1]), wake);
			Assertions.assertEquals(0, calls.get());
			long retry = checker.tickLeaseAgent(agent, 0, wake);
			Assertions.assertEquals(1, calls.get());
			Assertions.assertTrue(retry > wake && retry < agent.getLeaseDeadlineBootNanos());
			checker.tickLeaseAgent(agent, 0, retry);
			Assertions.assertEquals(2, calls.get());
		}
	}

	private GlobalAgentBase setup(AtomicInteger checks, AtomicInteger halts) throws Exception {
		peer = new DatagramSocket(0, InetAddress.getLoopbackAddress());
		peer.setSoTimeout(3000);
		var config = new Config();
		config.setServiceManager("disable");
		config.setNoDatabase(true); // 仅需要守护线程骨架，不需要数据库
		config.setServerId(7311);
		app = new Application("TestAchillesHeelDaemonReleaseRange", config);
		var lastSendBoot = new java.util.concurrent.atomic.AtomicLong(BootClock.bootTimeNanos());
		long leaseDurNs = TimeUnit.SECONDS.toNanos(30);
		var agent = new GlobalAgentBase(app) {
			@Override
			public boolean isLeaseActiveOrDraining() {
				checks.incrementAndGet();
				return true;
			}

			@Override
			public long getLeaseDeadlineBootNanos() {
				return BootClock.bootTimeNanos() + leaseDurNs;
			}

			@Override
			public long getLastConfirmedSendBootNanos() {
				return lastSendBoot.get();
			}

			@Override
			public long getLeaseDurationNanos() {
				return leaseDurNs;
			}

			@Override
			public void markTaintedAndHalt(String reason) {
				halts.incrementAndGet();
			}

			@Override
			public void keepAlive() {
			}
		};
		agent.lastConfirmedSendBootNanos = lastSendBoot.get();
		startProcessDaemon(agent);
		return agent;
	}

	private void startProcessDaemon(GlobalAgentBase... agents) throws Exception {
		var socket = java.util.Objects.requireNonNull(peer);
		daemon = new AchillesHeelDaemon(java.util.Objects.requireNonNull(app), agents,
				new AchillesHeelDaemon.Peer(socket.getLocalPort(), INSTANCE_ID));
		var register = Assertions.assertInstanceOf(Daemon.Register.class, Daemon.receiveCommand(socket));
		daemonAddress = register.peer;
		acknowledge(socket, register);
		for (int i = 0; i < agents.length; i++) {
			agents[i].globalCoordinatorHashIndex = i;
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
		}
	}

	@Test
	public void testReleaseOutOfRangePoisonPacket() throws Exception {
		var checks = new AtomicInteger();
		var halts = new AtomicInteger();
		var agent = setup(checks, halts);
		var socket = java.util.Objects.requireNonNull(peer);
		var address = java.util.Objects.requireNonNull(daemonAddress);
		for (var index : new int[]{-1, 1, 100, Integer.MAX_VALUE, Integer.MIN_VALUE})
			Daemon.sendCommand(socket, address, new Daemon.Release(INSTANCE_ID, index));
		assertProgress(socket, agent, checks, halts);

		Daemon.sendCommand(socket, address, new Daemon.Release(INSTANCE_ID, 0));
		assertProgress(socket, agent, checks, halts);
	}

	// 周期巡检也会唤醒。只验证发包后传输、巡检均继续且健康分片不被误 halt。
	private static void assertProgress(DatagramSocket socket, GlobalAgentBase agent,
									   AtomicInteger checks, AtomicInteger halts) throws Exception {
		long before = agent.lastConfirmedSendBootNanos;
		agent.renewLeaseLocked(Math.max(BootClock.bootTimeNanos(), before + TimeUnit.MILLISECONDS.toNanos(50)));
		int target = checks.get() + 2;
		long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
		while (System.nanoTime() - deadline < 0) {
			if (Daemon.receiveCommand(socket) instanceof Daemon.ActiveTime report && checks.get() >= target) {
				Assertions.assertEquals(0, report.globalIndex);
				Assertions.assertEquals(0, halts.get(), "健康分片不应触发 halt");
				return;
			}
		}
		Assertions.fail("未收到活动时间上报或巡检未继续，checks=" + checks.get());
	}

	private static Application newNoDbApp(String name) throws Exception {
		var config = new Config();
		config.setServiceManager("disable");
		config.setNoDatabase(true);
		config.setServerId(7311);
		return new Application(name, config);
	}

	private static void assertKeepAliveAttempted(AtomicInteger ka0, AtomicInteger ka1) throws InterruptedException {
		long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
		while (ka0.get() <= 0 || ka1.get() <= 0) {
			if (System.nanoTime() - deadline > 0)
				Assertions.fail("两分片保活均应被继续尝试 ka0=" + ka0.get() + " ka1=" + ka1.get());
			Thread.sleep(50);
		}
	}

	private static GlobalAgentBase newStubAgent(Application app, boolean failKeepAlive,
												boolean failTickCheck, CountDownLatch softProtectLatch,
												AtomicInteger keepAliveCalls) {
		long leaseDurNs = TimeUnit.SECONDS.toNanos(30);
		long staleSend = BootClock.bootTimeNanos() - TimeUnit.SECONDS.toNanos(12);
		return new GlobalAgentBase(app) {
			@Override
			public boolean isLeaseActiveOrDraining() {
				if (failTickCheck)
					throw new RuntimeException("simulated tick failure");
				return true;
			}

			@Override
			public long getLeaseDeadlineBootNanos() {
				return BootClock.bootTimeNanos() + leaseDurNs;
			}

			@Override
			public long getLastConfirmedSendBootNanos() {
				return staleSend;
			}

			@Override
			public long getLeaseDurationNanos() {
				return leaseDurNs;
			}

			@Override
			public boolean tryMarkSoftProtectTriggered() {
				softProtectLatch.countDown();
				return false; // 避免在 noDatabase 桩应用上触发实际 checkpointRunThread
			}

			@Override
			public void keepAlive() {
				keepAliveCalls.incrementAndGet();
				if (failKeepAlive)
					throw new IllegalStateException("too many pending");
			}
		};
	}

	@Test
	public void testThreadDaemonKeepAliveFailureDoesNotBlockSoftProtectOrOtherAgents() throws Exception {
		app = newNoDbApp("TestAchillesHeelDaemon.threadKeepAlive");
		var soft0 = new CountDownLatch(1);
		var soft1 = new CountDownLatch(1);
		var ka0 = new AtomicInteger();
		var ka1 = new AtomicInteger();
		var agent0 = newStubAgent(app, true, false, soft0, ka0);
		var agent1 = newStubAgent(app, false, false, soft1, ka1);

		daemon = new AchillesHeelDaemon(app, new GlobalAgentBase[]{agent0, agent1}, null);
		daemon.start();

		Assertions.assertTrue(soft0.await(5, TimeUnit.SECONDS),
				"ThreadDaemon 中 agent0.keepAlive 抛异常不得阻断 agent0 后续软保护检查");
		Assertions.assertTrue(soft1.await(5, TimeUnit.SECONDS),
				"ThreadDaemon 中 agent0.keepAlive 抛异常不得阻断 agent1 巡检");
		assertKeepAliveAttempted(ka0, ka1);
	}

	@Test
	public void testThreadDaemonIsolatesPerAgentException() throws Exception {
		app = newNoDbApp("TestAchillesHeelDaemon.threadPerAgent");
		var soft0 = new CountDownLatch(1);
		var soft1 = new CountDownLatch(1);
		var ka0 = new AtomicInteger();
		var ka1 = new AtomicInteger();
		var agent0 = newStubAgent(app, false, true, soft0, ka0);
		var agent1 = newStubAgent(app, false, false, soft1, ka1);

		daemon = new AchillesHeelDaemon(app, new GlobalAgentBase[]{agent0, agent1}, null);
		daemon.start();

		Assertions.assertTrue(soft1.await(5, TimeUnit.SECONDS),
				"ThreadDaemon 中 agent0 异常不得跳过后续分片 agent1 的巡检");
	}

	@Test
	public void testProcessDaemonKeepAliveFailureDoesNotBlockSoftProtect() throws Exception {
		peer = new DatagramSocket(0, InetAddress.getLoopbackAddress());
		peer.setSoTimeout(3000);
		app = newNoDbApp("TestAchillesHeelDaemon.processKeepAlive");
		var soft0 = new CountDownLatch(1);
		var soft1 = new CountDownLatch(1);
		var ka0 = new AtomicInteger();
		var ka1 = new AtomicInteger();
		var agent0 = newStubAgent(app, true, false, soft0, ka0);
		var agent1 = newStubAgent(app, false, false, soft1, ka1);

		startProcessDaemon(agent0, agent1);

		Assertions.assertTrue(soft0.await(5, TimeUnit.SECONDS),
				"ProcessDaemon 中 agent0.keepAlive 抛异常不得阻断 agent0 后续软保护检查");
		Assertions.assertTrue(soft1.await(5, TimeUnit.SECONDS),
				"ProcessDaemon 中 agent0.keepAlive 抛异常不得阻断 agent1 巡检");
		assertKeepAliveAttempted(ka0, ka1);
	}
}
