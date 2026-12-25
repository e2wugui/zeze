package Zeze.Transaction;

import java.io.IOException;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.SocketTimeoutException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import Zeze.Application;
import Zeze.Config;
import Zeze.Services.Daemon;
import Zeze.Util.BootClock;
import Zeze.Util.Task;
import harness.Fast;
import harness.Regression;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import static org.junit.jupiter.api.Assertions.*;

@Fast
public class TestDaemonShutdownKeepsUnregistered {
	private static final long INSTANCE_ID = 881;

	private static Application app(String name) throws Exception {
		var conf = new Config();
		conf.setNoDatabase(true);
		conf.setServiceManager("disable");
		return new Application(name, conf);
	}

	private static AchillesHeelDaemon createWithPeer(Application app, DatagramSocket peer,
												   GlobalAgentBase... agents) throws Exception {
		Task.tryInitThreadPool();
		peer.setSoTimeout(2500);
		return new AchillesHeelDaemon(app, agents, new AchillesHeelDaemon.Peer(peer.getLocalPort(), INSTANCE_ID));
	}

	private static <T extends Daemon.Command> T receive(DatagramSocket peer, Class<T> type) throws Exception {
		long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
		do {
			var cmd = Daemon.receiveCommand(peer);
			if (type.isInstance(cmd))
				return type.cast(cmd);
		} while (System.nanoTime() - deadline < 0);
		throw new AssertionError("Missing UDP command " + type.getSimpleName());
	}

	private static void acknowledge(DatagramSocket peer, Daemon.Command cmd) throws Exception {
		acknowledge(peer, cmd, 0);
	}

	private static void acknowledge(DatagramSocket peer, Daemon.Command cmd, int code) throws Exception {
		Daemon.sendCommand(peer, java.util.Objects.requireNonNull(cmd.peer),
				new Daemon.CommonResult(cmd.reliableSerialNo, INSTANCE_ID, code));
	}

	private static void configure(DatagramSocket peer, AchillesHeelDaemon daemon, GlobalAgentBase... agents)
			throws Exception {
		acknowledge(peer, receive(peer, Daemon.Register.class));
		for (int i = 0; i < agents.length; i++) {
			agents[i].globalCacheManagerHashIndex = i;
			daemon.onInitialize(agents[i]);
		}
		var confirmed = new java.util.HashSet<Integer>();
		long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(4);
		while (confirmed.size() < agents.length && System.nanoTime() - deadline < 0) {
			var config = receive(peer, Daemon.GlobalOn.class);
			assertTrue(config.globalIndex >= 0 && config.globalIndex < agents.length);
			acknowledge(peer, config);
			confirmed.add(config.globalIndex);
		}
		assertEquals(agents.length, confirmed.size());
	}

	private static void stop(DatagramSocket peer, AchillesHeelDaemon daemon, ExecutorService executor) throws Exception {
		var stopped = executor.submit(daemon::stopAndJoin);
		acknowledge(peer, receive(peer, Daemon.Unregister.class));
		stopped.get(5, TimeUnit.SECONDS);
	}

	private static class Agent extends GlobalAgentBase {
		Agent(Application app) {
			super(app);
		}

		@Override public void keepAlive() { }
	}

	@Regression
	@Test
	@Timeout(12)
	public void reportsActualActivityAndKeepsTheWholeProtectedBudget() throws Exception {
		var app = app("ProcessDaemonActivity");
		var agent = new GlobalAgentBase(app) {
			@Override public void keepAlive() { }
		};
		try (var peer = new DatagramSocket(0, InetAddress.getLoopbackAddress());
			 var executor = Executors.newSingleThreadExecutor()) {
			var daemon = createWithPeer(app, peer, agent);
			try {
				var register = receive(peer, Daemon.Register.class);
				assertEquals(INSTANCE_ID, register.instanceId);
				acknowledge(peer, register);
				agent.initialize(100, 100, 60_000);
				daemon.onInitialize(agent);
				var on = receive(peer, Daemon.GlobalOn.class);
				assertEquals(agent.getActiveTime(), on.activeTime);
				assertEquals(8000, on.globalConfig.serverDaemonTimeout);
				assertEquals(67000, on.globalConfig.serverReleaseTimeout);
				acknowledge(peer, on);

				daemon.start();
				var first = receive(peer, Daemon.ActiveTime.class);
				assertEquals(on.activeTime, first.activeTime);
				assertEquals(first.activeTime, receive(peer, Daemon.ActiveTime.class).activeTime,
						"周期发送本身不能刷新 GCM 活跃时间");
				var newActivity = System.currentTimeMillis();
				agent.setActiveTime(newActivity);
				var deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(4);
				var report = receive(peer, Daemon.ActiveTime.class);
				while (report.activeTime != newActivity && System.nanoTime() - deadline < 0)
					report = receive(peer, Daemon.ActiveTime.class);
				assertEquals(newActivity, report.activeTime);

				stop(peer, daemon, executor);
			} finally {
				daemon.stopAndJoin();
			}
		}
	}

	@Test
	@Timeout(12)
	public void shutdownRetriesUnregisterWhileLocalChecksAreBlocked() throws Exception {
		var inKeepAlive = new CountDownLatch(1);
		var finishKeepAlive = new CountDownLatch(1);
		var check = new java.util.concurrent.CompletableFuture<Boolean>();
		var app = app("ProcessDaemonUnregister");
		long leaseDurNs = TimeUnit.SECONDS.toNanos(30);
		long staleSend = BootClock.bootTimeNanos() - TimeUnit.SECONDS.toNanos(5);
		var agent = new GlobalAgentBase(app) {
			@Override public boolean isLeaseEnabled() { return true; }
			@Override public boolean isLeaseActiveOrDraining() { return true; }
			@Override public long getLeaseDeadlineBootNanos() { return BootClock.bootTimeNanos() + leaseDurNs; }
			@Override public long getLastConfirmedSendBootNanos() { return staleSend; }
			@Override public long getLeaseDurationNanos() { return leaseDurNs; }

			@Override
			public void keepAlive() {
				inKeepAlive.countDown();
				try {
					check.complete(finishKeepAlive.await(6, TimeUnit.SECONDS));
				} catch (InterruptedException e) {
					check.completeExceptionally(e);
					Thread.currentThread().interrupt();
				}
			}
		};
		agent.setActiveTime(System.currentTimeMillis() - agent.getConfig().serverKeepAliveIdleTimeout - 1);
		try (var peer = new DatagramSocket(0, InetAddress.getLoopbackAddress());
			 var executor = Executors.newSingleThreadExecutor()) {
			var daemon = createWithPeer(app, peer, agent);
			try {
				configure(peer, daemon, agent);
				daemon.start();
				assertTrue(inKeepAlive.await(4, TimeUnit.SECONDS));
				var stopped = executor.submit(daemon::stopAndJoin);
				var first = receive(peer, Daemon.Unregister.class);
				agent.setActiveTime(System.currentTimeMillis()); // 晚到的成功回调只更新本地状态。
				// 丢弃第一次 ACK，重发须使用相同请求号。
				var retry = assertInstanceOf(Daemon.Unregister.class, Daemon.receiveCommand(peer));
				assertEquals(first.reliableSerialNo, retry.reliableSerialNo);
				assertFalse(check.isDone(), "重发前本地检查已退出");
				acknowledge(peer, retry);
				finishKeepAlive.countDown();
				stopped.get(5, TimeUnit.SECONDS);
				assertTrue(check.get(1, TimeUnit.SECONDS), "本地检查等待放行超时");
			} finally {
				finishKeepAlive.countDown();
				daemon.stopAndJoin();
			}
		}
	}

	@Test
	@Timeout(15)
	public void reportsBothShardsWhileLocalCheckWaitsForAgentLock() throws Exception {
		var app = app("ProcessDaemonReportIsolation");
		var entersCheck = new CountDownLatch(1);
		long leaseDurNs = TimeUnit.SECONDS.toNanos(30);
		long staleSend = BootClock.bootTimeNanos() - TimeUnit.SECONDS.toNanos(5);
		var first = new Agent(app) {
			@Override public boolean isLeaseEnabled() { return true; }
			@Override public boolean isLeaseActiveOrDraining() { return true; }
			@Override public long getLeaseDeadlineBootNanos() { return BootClock.bootTimeNanos() + leaseDurNs; }
			@Override public long getLastConfirmedSendBootNanos() { return staleSend; }
			@Override public long getLeaseDurationNanos() { return leaseDurNs; }

			@Override
			public void keepAlive() {
				entersCheck.countDown();
				lock();
				unlock();
			}
		};
		var second = new Agent(app);
		try (var peer = new DatagramSocket(0, InetAddress.getLoopbackAddress());
			 var executor = Executors.newSingleThreadExecutor()) {
			var daemon = createWithPeer(app, peer, first, second);
			try {
				configure(peer, daemon, first, second);
				first.lock();
				try {
					daemon.start();
					assertTrue(entersCheck.await(2, TimeUnit.SECONDS));
					var fresh = System.currentTimeMillis();
					first.setActiveTime(fresh);
					second.setActiveTime(fresh);
					int shards = 0;
					long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(4);
					while (shards != 3 && System.nanoTime() - deadline < 0) {
						var report = receive(peer, Daemon.ActiveTime.class);
						assertTrue(report.globalIndex == 0 || report.globalIndex == 1, "shard=" + report.globalIndex);
						if (report.activeTime == fresh)
							shards |= 1 << report.globalIndex;
					}
					assertEquals(3, shards, "本地检查卡在分片 0 时，两分片都应继续上报新活动");
				} finally {
					first.unlock();
				}
				stop(peer, daemon, executor);
			} finally {
				daemon.stopAndJoin();
			}
		}
	}

	@Test
	@Timeout(15)
	public void rejectsStartupOnNegativeRegisterOrGlobalOnAcknowledgment() throws Exception {
		for (var rejectRegister : new boolean[]{true, false}) {
			var app = app("ProcessDaemonStartupRejected" + rejectRegister);
			var agent = new Agent(app);
			try (var peer = new DatagramSocket(0, InetAddress.getLoopbackAddress());
				 var executor = Executors.newSingleThreadExecutor()) {
				var daemon = createWithPeer(app, peer, agent);
				try {
					var started = executor.submit(() -> { daemon.start(); return null; });
					var register = receive(peer, Daemon.Register.class);
					assertFalse(started.isDone());
					acknowledge(peer, register, rejectRegister ? 1 : 0);
					if (!rejectRegister) {
						daemon.onInitialize(agent);
						var on = receive(peer, Daemon.GlobalOn.class);
						assertFalse(started.isDone());
						acknowledge(peer, on, 2);
					}
					var failed = assertThrows(ExecutionException.class, () -> started.get(3, TimeUnit.SECONDS));
					var cause = assertInstanceOf(IOException.class, failed.getCause());
					assertTrue(cause.getMessage().contains(rejectRegister ? "rejected Register" : "rejected GlobalOn"));
					stop(peer, daemon, executor);
				} finally {
					daemon.stopAndJoin();
				}
			}
		}
	}

	@Test
	@Timeout(8)
	public void startupTimesOutWithoutConfirmation() throws Exception {
		var app = app("ProcessDaemonStartupUnconfirmed");
		app.getConfig().setGlobalCacheManagerLoginTimeout(500);
		try (var peer = new DatagramSocket(0, InetAddress.getLoopbackAddress());
			 var executor = Executors.newSingleThreadExecutor()) {
			var daemon = createWithPeer(app, peer, new Agent(app));
			try {
				receive(peer, Daemon.Register.class);
				assertThrows(SocketTimeoutException.class, daemon::start);
				stop(peer, daemon, executor);
			} finally {
				daemon.stopAndJoin();
			}
		}
	}

	@Test
	@Timeout(12)
	public void startupWaitsForTheLatestConfigurationAndCurrentInstance() throws Exception {
		var app = app("ProcessDaemonLatestConfiguration");
		var agent = new Agent(app);
		try (var peer = new DatagramSocket(0, InetAddress.getLoopbackAddress());
			 var executor = Executors.newFixedThreadPool(2)) {
			var daemon = createWithPeer(app, peer, agent);
			try {
				var started = executor.submit(() -> {
					daemon.start();
					return null;
				});
				acknowledge(peer, receive(peer, Daemon.Register.class));
				daemon.onInitialize(agent);
				var old = receive(peer, Daemon.GlobalOn.class);
				agent.initialize(100, 100, 60_001);
				daemon.onInitialize(agent);
				var deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(4);
				var latest = receive(peer, Daemon.GlobalOn.class);
				while (latest.reliableSerialNo == old.reliableSerialNo && System.nanoTime() - deadline < 0)
					latest = receive(peer, Daemon.GlobalOn.class);
				assertNotEquals(old.reliableSerialNo, latest.reliableSerialNo);
				// 外部守护进程按总空闲时间判定终止，GlobalOn 的 release 字段携带 kill 阈值。
				assertEquals(agent.getConfig().serverKillTimeout, latest.globalConfig.serverReleaseTimeout);
				acknowledge(peer, old);
				Daemon.sendCommand(peer, java.util.Objects.requireNonNull(latest.peer),
						new Daemon.CommonResult(latest.reliableSerialNo, INSTANCE_ID - 1, 0));
				assertThrows(java.util.concurrent.TimeoutException.class, () -> started.get(400, TimeUnit.MILLISECONDS));
				acknowledge(peer, latest);
				started.get(2, TimeUnit.SECONDS);
				stop(peer, daemon, executor);
			} finally {
				daemon.stopAndJoin();
			}
		}
	}

	@Regression
	@Test
	@Timeout(12)
	public void delayedReleaseDoesNotEvictAfterActivityRecovers() throws Exception {
		var app = app("ProcessDaemonDelayedRelease");
		var halted = new CountDownLatch(1);
		var checks = new java.util.concurrent.atomic.AtomicInteger();
		long leaseDurNs = TimeUnit.SECONDS.toNanos(30);
		var deadlineRef = new java.util.concurrent.atomic.AtomicLong(BootClock.bootTimeNanos() + leaseDurNs);
		var agent = new Agent(app) {
			@Override public boolean isLeaseEnabled() { return true; }

			@Override
			public boolean isLeaseActiveOrDraining() {
				checks.incrementAndGet();
				return true;
			}

			@Override
			public long getLeaseDeadlineBootNanos() {
				return deadlineRef.get();
			}

			@Override
			public long getLastConfirmedSendBootNanos() {
				return BootClock.bootTimeNanos();
			}

			@Override
			public long getLeaseDurationNanos() {
				return leaseDurNs;
			}

			@Override
			public void markTaintedAndHalt(String reason) {
				halted.countDown();
			}
		};
		try (var peer = new DatagramSocket(0, InetAddress.getLoopbackAddress());
			 var executor = Executors.newSingleThreadExecutor()) {
			var daemon = createWithPeer(app, peer, agent);
			try {
				configure(peer, daemon, agent);
				daemon.start();
				var report = receive(peer, Daemon.ActiveTime.class);
				agent.setActiveTime(System.currentTimeMillis());
				Daemon.sendCommand(peer, java.util.Objects.requireNonNull(report.peer), new Daemon.Release(INSTANCE_ID, 0));
				// 下一轮进入证明发包后至少有一次完整的本地巡检。
				int target = checks.get() + 2;
				long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
				while (checks.get() < target && System.nanoTime() - deadline < 0)
					Thread.sleep(10);
				assertTrue(checks.get() >= target, "活动更新后未完成巡检");
				assertEquals(1L, halted.getCount(), "迟到的 Release 不得驱逐/熔断租约仍有效的分片");
				deadlineRef.set(BootClock.bootTimeNanos() - 1);
				assertTrue(halted.await(2, TimeUnit.SECONDS), "真实的单调租约到期仍须触发 halt");
				stop(peer, daemon, executor);
			} finally {
				daemon.stopAndJoin();
			}
		}
	}
}
