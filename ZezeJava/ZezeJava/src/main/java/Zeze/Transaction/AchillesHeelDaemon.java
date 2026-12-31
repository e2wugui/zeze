package Zeze.Transaction;

import java.io.IOException;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.net.SocketTimeoutException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.LockSupport;
import Zeze.Application;
import Zeze.Services.AchillesHeelConfig;
import Zeze.Services.Daemon;
import Zeze.Services.Daemon.GlobalOn;
import Zeze.Services.GlobalLeaseCoordinator;
import Zeze.Util.BootClock;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.jspecify.annotations.Nullable;

/**
 * Server 与 GlobalCoordinator 失联时的记录锁安全守护（范式 D · global-direct）：
 * 基于 {@link BootClock} 单调时钟精确唤醒，负责心跳保活（3s）、10s 软保护主动 Checkpoint，
 * 以及 30s 读租约到期立即 {@code haltNow}。
 */
public class AchillesHeelDaemon {
	private static final Logger logger = LogManager.getLogger(AchillesHeelDaemon.class);

	private final Application zeze;
	private final GlobalAgentBase[] agents;
	private final long[] lastKeepAliveAttemptBoot;
	private final @Nullable ThreadDaemon td;
	private final @Nullable ProcessDaemon pd;
	private final AtomicBoolean tdStarted = new AtomicBoolean();
	private final AtomicBoolean pdStarted = new AtomicBoolean();

	record Peer(int port, long instanceId) {
		static @Nullable Peer fromProperties() {
			var port = System.getProperty(Daemon.propertyNamePort);
			if (port == null)
				return null;
			var instanceId = Long.getLong(Daemon.propertyNameInstanceId, 0L);
			if (instanceId == 0)
				throw new IllegalStateException("Missing Daemon instance ID; deploy the same version of Daemon and GS");
			return new Peer(Integer.parseInt(port), instanceId);
		}
	}

	public AchillesHeelDaemon(Application zeze, GlobalAgentBase[] agents) throws Exception {
		this(zeze, agents, Peer.fromProperties());
	}

	AchillesHeelDaemon(Application zeze, GlobalAgentBase[] agents, @Nullable Peer peer) throws IOException {
		this.zeze = zeze;
		this.agents = agents.clone();
		this.lastKeepAliveAttemptBoot = new long[this.agents.length];
		if (peer != null) {
			pd = new ProcessDaemon(peer.port(), peer.instanceId());
			td = null;
			pd.transport.start();
		} else {
			pd = null;
			td = new ThreadDaemon();
		}
	}

	/** 在多 shard 建连前尽早启动线程守护，防止先连上的 shard 在后续 shard 慢连接期间无人看护。 */
	public void startThreadDaemonEarly() {
		if (td != null && tdStarted.compareAndSet(false, true))
			td.start();
		if (pd != null && pdStarted.compareAndSet(false, true))
			pd.start();
	}

	public void start() throws IOException, InterruptedException {
		if (td != null && tdStarted.compareAndSet(false, true))
			td.start();
		if (pd != null) {
			pd.awaitReady();
			if (pdStarted.compareAndSet(false, true))
				pd.start();
		}
	}

	public void stopAndJoin() {
		if (td != null)
			td.stopAndJoin();
		if (pd != null)
			pd.stopAndJoin();
	}

	public void deadlockReport() {
		if (pd != null) {
			try {
				Daemon.sendCommand(pd.udpSocket, pd.daemonSocketAddress, new Daemon.DeadlockReport(pd.instanceId, pd.serverId));
			} catch (IOException e) {
				logger.error("", e);
			}
		}
	}

	public void onInitialize(GlobalAgentBase agent) {
		// 未登录时巡检间隔为 200ms，短租约生效后必须立刻重算唤醒时间。
		if (pd != null) {
			pd.configure(agent);
			LockSupport.unpark(pd);
		} else if (td != null)
			LockSupport.unpark(td);
	}

	/** 对单个范式 D 分片执行租约到期判定、心跳保活与软保护刷盘；返回建议的下次唤醒单调时刻。 */
	long tickLeaseAgent(GlobalAgentBase agent, int index, long nowBoot) {
		if (!agent.isLeaseActiveOrDraining())
			return nowBoot + TimeUnit.MILLISECONDS.toNanos(200);
		long deadline = agent.getLeaseDeadlineBootNanos();
		if (nowBoot >= deadline && !GlobalLeaseCoordinator.isUnsafeDebugLeaseDisabled()) {
			agent.markTaintedAndHalt("AchillesHeelDaemon detected lease expiry on shard=" + index);
			return nowBoot;
		}
		if (zeze.isFatalStopping()) {
			// haltAfterCheckpoint 期间截止时间固定，严禁发 KeepAlive 续租或触发软保护刷盘
			return Math.min(deadline, nowBoot + TimeUnit.MILLISECONDS.toNanos(50));
		}
		long durNanos = agent.getLeaseDurationNanos();
		long lastSend = agent.getLastConfirmedSendBootNanos();
		long idleNanos = nowBoot - lastSend;

		// 与协调器的最短租约校验共用心跳下限，默认 3s。
		long minIdleNanos = TimeUnit.MILLISECONDS.toNanos(AchillesHeelConfig.MIN_LEASE_KEEP_ALIVE_IDLE_MS);
		long keepAliveIdleNanos = Math.min(
				TimeUnit.MILLISECONDS.toNanos(AchillesHeelConfig.DEFAULT_LEASE_KEEP_ALIVE_IDLE_MS),
				Math.max(minIdleNanos, durNanos / 10));
		long retrySpacingNanos = Math.min(TimeUnit.SECONDS.toNanos(1), keepAliveIdleNanos / 2);
		long lastAttempt = lastKeepAliveAttemptBoot[index];
		if (idleNanos >= keepAliveIdleNanos && (lastAttempt == 0L || nowBoot - lastAttempt >= retrySpacingNanos)) {
			lastKeepAliveAttemptBoot[index] = nowBoot;
			try {
				agent.keepAlive();
			} catch (Application.LeaseHaltedError halted) {
				throw halted;
			} catch (Throwable ex) {
				logger.error("AchillesHeelDaemon keepAlive exception. index={}", index, ex);
			}
		}

		// 10s 软保护：长时间失联但远未过期时，异步触发一次主动 Checkpoint 刷出已提交脏数据
		long softProtectNanos = Math.min(
				TimeUnit.MILLISECONDS.toNanos(AchillesHeelConfig.DEFAULT_SOFT_PROTECT_IDLE_MS),
				Math.max(TimeUnit.MILLISECONDS.toNanos(500), durNanos / 3));
		if (idleNanos >= softProtectNanos && agent.tryMarkSoftProtectTriggered()) {
			logger.warn("AchillesHeelDaemon soft-protect proactive checkpoint on shard={} idleMs={}",
					index, TimeUnit.NANOSECONDS.toMillis(idleNanos));
			zeze.checkpointRunThread();
		}

		long nextKeepAlive = Math.max(lastSend + keepAliveIdleNanos, lastKeepAliveAttemptBoot[index] + retrySpacingNanos);
		long nextWake = Math.min(deadline, Math.max(nowBoot + minIdleNanos / 2, nextKeepAlive));
		return nextWake;
	}

	private final class ProcessDaemon extends Thread {
		private final DatagramSocket udpSocket;
		private final SocketAddress daemonSocketAddress;
		private final long instanceId;
		private final int serverId = zeze.getConfig().getServerId();
		private final Thread transport;
		private final Daemon.Register registration;
		private final Object controlLock = new Object();
		private final @Nullable GlobalOn[] configurations = new GlobalOn[agents.length];
		private final long[] confirmed = new long[agents.length];
		// 启动时锚定一次墙钟与 BootClock 偏移，确保范式 D 上报给外部 Daemon 的 activeTime 严格单调且免疫 NTP 回拨
		private final long bootToWallBaseMs = System.currentTimeMillis() - BootClock.bootTimeMillis();
		private boolean registered;
		private volatile boolean ready;
		private volatile long configurationVersion;
		private volatile @Nullable IOException transportFailure;
		private volatile boolean running = true;

		public ProcessDaemon(int peer, long instanceId) throws IOException {
			super("AchillesHeelChecks-" + zeze.getConfig().getServerId());
			setDaemon(true);
			var loopback = InetAddress.getLoopbackAddress();
			daemonSocketAddress = new InetSocketAddress(loopback, peer);
			this.instanceId = instanceId;
			registration = new Daemon.Register(instanceId, serverId, agents.length);
			udpSocket = new DatagramSocket(0, loopback);
			try {
				udpSocket.setSoTimeout(200);
			} catch (IOException e) {
				udpSocket.close();
				throw e;
			}
			transport = Thread.ofPlatform().name("AchillesHeelUdp-" + serverId).daemon().unstarted(this::runTransport);
		}

		private long computeReportedActiveTime(GlobalAgentBase agent) {
			return agent.getReportedActiveTimeMillis(bootToWallBaseMs);
		}

		public void configure(GlobalAgentBase agent) {
			synchronized (controlLock) {
				if (!running)
					return;
				var index = agent.globalCoordinatorHashIndex;
				long reportedActiveTime = computeReportedActiveTime(agent);
				configurations[index] = new GlobalOn(instanceId, serverId, index, reportedActiveTime,
						agent.getLeaseDaemonTimeoutMs(), agent.getLeaseKillTimeoutMs());
				configurationVersion++;
			}
		}

		public void awaitReady() throws IOException, InterruptedException {
			var deadline = System.nanoTime()
					+ TimeUnit.MILLISECONDS.toNanos(zeze.getConfig().getGlobalCoordinatorLoginTimeout());
			synchronized (controlLock) {
				while (running) {
					if (transportFailure != null)
						throw transportFailure;
					if (allConfirmed()) {
						ready = true;
						return;
					}
					var remaining = deadline - System.nanoTime();
					if (remaining <= 0)
						throw new SocketTimeoutException("External Daemon did not confirm Register and GlobalOn"
								+ ", serverId=" + serverId);
					TimeUnit.NANOSECONDS.timedWait(controlLock, remaining);
				}
				if (transportFailure != null)
					throw transportFailure;
			}
			throw new IOException("External Daemon transport stopped, serverId=" + serverId);
		}

		private boolean allConfirmed() {
			if (!registered)
				return false;
			for (int i = 0; i < configurations.length; i++) {
				var config = configurations[i];
				if (config == null || confirmed[i] != config.reliableSerialNo)
					return false;
			}
			return true;
		}

		private void sendOnce(Daemon.Command cmd) {
			try {
				Daemon.sendCommandOnce(udpSocket, daemonSocketAddress, cmd);
			} catch (IOException e) {
				logger.warn("ProcessDaemon UDP send failed, command={}", cmd.command(), e);
			}
		}

		private void publish(boolean periodic) {
			for (int i = 0; i < agents.length && running; i++) {
				GlobalOn config;
				boolean hasConfig;
				synchronized (controlLock) {
					hasConfig = configurations[i] != null;
					config = configurations[i];
					if (config != null && confirmed[i] == config.reliableSerialNo)
						config = null;
				}
				// 严禁为尚未绑定 Login 的 UNBOUND 分片伪造当前时刻 ActiveTime，防止拉长外部 Daemon 硬杀预算
				if ((periodic || config != null) && (hasConfig || agents[i].getLastConfirmedSendBootNanos() > 0L)) {
					long reportedActiveTime = computeReportedActiveTime(agents[i]);
					sendOnce(new Daemon.ActiveTime(instanceId, serverId, i, reportedActiveTime));
				}
				if (config != null)
					sendOnce(config);
			}
		}

		private void acknowledge(Daemon.CommonResult result) throws IOException {
			synchronized (controlLock) {
				if (registration.reliableSerialNo == result.reliableSerialNo) {
					if (!registered) {
						checkResult("Register", result);
						registered = true;
						controlLock.notifyAll();
					}
					return;
				}
				for (int i = 0; i < configurations.length; i++) {
					var config = configurations[i];
					if (config != null && config.reliableSerialNo == result.reliableSerialNo) {
						if (confirmed[i] != result.reliableSerialNo) {
							checkResult("GlobalOn index=" + i, result);
							confirmed[i] = result.reliableSerialNo;
							controlLock.notifyAll();
						}
						return;
					}
				}
			}
		}

		private void checkResult(String command, Daemon.CommonResult result) throws IOException {
			if (result.code != 0)
				throw new IOException("External Daemon rejected " + command + ", serverId=" + serverId
						+ ", code=" + result.code);
		}

		private void runTransport() {
			try {
				var nextReport = System.nanoTime();
				long publishedVersion = -1;
				long periodNanos = TimeUnit.SECONDS.toNanos(1);
				int receiveTimeout = udpSocket.getSoTimeout();
				while (running) {
					var now = System.nanoTime();
					var version = configurationVersion;
					boolean periodic = now - nextReport >= 0;
					if (registered && publishedVersion != version) {
						// 短租约需要在强杀线前留出多次上报机会。分片共用 UDP，按最短租约调度。
						int periodMs = 1000;
						for (var agent : agents)
							periodMs = Math.min(periodMs, Math.max(1, agent.getLeaseDurationMs() / 4));
						periodNanos = TimeUnit.MILLISECONDS.toNanos(periodMs);
						periodic = true;
					}
					if (periodic)
						nextReport = now + periodNanos;
					if (registered) {
						if (periodic) {
							publish(periodic);
							publishedVersion = version;
						}
					} else if (periodic) {
						sendOnce(registration);
					}
					Daemon.Command cmd;
					try {
						long remain = nextReport - System.nanoTime();
						int timeout = Math.clamp(Math.ceilDiv(remain, 1_000_000L), 1, 200);
						if (timeout != receiveTimeout) {
							udpSocket.setSoTimeout(timeout);
							receiveTimeout = timeout;
						}
						cmd = Daemon.receiveCommand(udpSocket);
					} catch (SocketTimeoutException ignored) {
						continue;
					} catch (RuntimeException e) {
						logger.warn("ProcessDaemon received an invalid UDP command", e);
						continue;
					} catch (IOException e) {
						if (udpSocket.isClosed())
							throw e;
						logger.warn("ProcessDaemon could not receive a UDP command", e);
						continue;
					}
					if (!running || !daemonSocketAddress.equals(cmd.peer))
						continue;
					if (cmd instanceof Daemon.CommonResult result && result.instanceId == instanceId)
						acknowledge(result);
					else if (cmd instanceof Daemon.Release release && release.instanceId == instanceId
							&& release.globalIndex >= 0 && release.globalIndex < agents.length)
						LockSupport.unpark(this);
				}
			} catch (Exception e) {
				if (running) {
					var failure = e instanceof IOException io ? io : new IOException("External Daemon UDP failed", e);
					synchronized (controlLock) {
						transportFailure = failure;
						controlLock.notifyAll();
					}
					LockSupport.unpark(this);
				}
			}
		}

		@Override
		public void run() {
			try {
				while (running) {
					BootClock.refreshBootOffset();
					IOException failure;
					boolean isReady;
					synchronized (controlLock) {
						failure = transportFailure;
						isReady = ready;
					}
					if (failure != null && isReady)
						throw failure;
					long nowBoot = BootClock.bootTimeNanos();
					long nextWake = nowBoot + TimeUnit.MILLISECONDS.toNanos(200);
					for (int i = 0; i < agents.length && running; i++) {
						try {
							nextWake = Math.min(nextWake, tickLeaseAgent(agents[i], i, nowBoot));
						} catch (Application.LeaseHaltedError halted) {
							running = false;
							return;
						} catch (Throwable ex) {
							logger.error("ProcessDaemon.check globalIndex={}", i, ex);
						}
					}
					long parkNs = Math.max(1_000_000L, Math.min(TimeUnit.MILLISECONDS.toNanos(200),
							nextWake - BootClock.bootTimeNanos()));
					LockSupport.parkNanos(parkNs);
				}
			} catch (Application.LeaseHaltedError halted) {
				running = false;
			} catch (Throwable ex) {
				logger.fatal("ProcessDaemon.AchillesHeelDaemon ", ex);
				haltAfterCheckpoint(321321);
			}
		}

		private void haltAfterCheckpoint(int exitCode) {
			Application.haltAfterCheckpoint(zeze, exitCode);
		}

		private boolean unregister() {
			var request = new Daemon.Unregister(instanceId, serverId);
			var deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
			var nextSend = System.nanoTime();
			while (System.nanoTime() - deadline < 0) {
				var now = System.nanoTime();
				if (now - nextSend >= 0) {
					nextSend = now + TimeUnit.MILLISECONDS.toNanos(400);
					sendOnce(request);
				}
				try {
					var cmd = Daemon.receiveCommand(udpSocket);
					if (cmd instanceof Daemon.CommonResult result && daemonSocketAddress.equals(cmd.peer)
							&& result.instanceId == instanceId && result.reliableSerialNo == request.reliableSerialNo)
						return result.code == 0;
				} catch (SocketTimeoutException ignored) {
				} catch (IOException | RuntimeException e) {
					logger.warn("ProcessDaemon unregister reply failed", e);
				}
			}
			return false;
		}

		public synchronized void stopAndJoin() {
			running = false;
			synchronized (controlLock) {
				controlLock.notifyAll();
			}
			LockSupport.unpark(this);
			try {
				if (!udpSocket.isClosed()) {
					try {
						transport.join();
						var ga = zeze.getGlobalAgent();
						boolean leaseTainted = zeze.isHalted() || zeze.isFatalStopping()
								|| (ga != null && ga.isAnyLeaseTainted());
						if (!leaseTainted && !unregister())
							logger.warn("External Daemon did not confirm unregister, serverId={}", serverId);
					} finally {
						udpSocket.close();
					}
				}
				if (pdStarted.get() && Thread.currentThread() != this)
					join();
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
				logger.warn("ProcessDaemon.join interrupted", e);
			}
		}
	}

	private final class ThreadDaemon extends Thread {
		private volatile boolean running = true;

		public ThreadDaemon() {
			super("AchillesHeelDaemon-" + zeze.getConfig().getServerId());
			setDaemon(true);
		}

		@Override
		public void run() {
			while (running) {
				BootClock.refreshBootOffset();
				long nowBoot = BootClock.bootTimeNanos();
				long nextWake = nowBoot + TimeUnit.MILLISECONDS.toNanos(250);
				for (int i = 0; i < agents.length && running; i++) {
					try {
						nextWake = Math.min(nextWake, tickLeaseAgent(agents[i], i, nowBoot));
					} catch (Application.LeaseHaltedError halted) {
						running = false;
						return;
					} catch (Throwable ex) {
						logger.error("AchillesHeelDaemon loop exception. index={}", i, ex);
					}
				}
				if (!running)
					break;
				long parkNs = Math.max(1_000_000L, Math.min(TimeUnit.MILLISECONDS.toNanos(250),
						nextWake - BootClock.bootTimeNanos()));
				LockSupport.parkNanos(parkNs);
			}
		}

		public void stopAndJoin() {
			running = false;
			LockSupport.unpark(this);
			if (!tdStarted.get() || Thread.currentThread() == this)
				return;
			try {
				join();
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
				logger.error("ThreadDaemon.join", e);
			}
		}
	}
}
