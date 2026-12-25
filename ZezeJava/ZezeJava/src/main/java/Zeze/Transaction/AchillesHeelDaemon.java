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
import Zeze.Services.GcmLeaseCoordinator;
import Zeze.Util.BootClock;
import Zeze.Util.Reflect;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.jspecify.annotations.Nullable;

/**
 * Server 与 GlobalCacheManager 失联时的记录锁安全守护：
 * <ul>
 *     <li>范式 D 分片：基于 {@link BootClock} 单调时钟精确唤醒，保活（3s）、10s 软保护主动 Checkpoint、30s 到期立即 {@code haltNow}；</li>
 *     <li>旧/Raft 分片：保持传统 Releaser + 致命保存出口兼容。</li>
 * </ul>
 */
public class AchillesHeelDaemon {
	private static final Logger logger = LogManager.getLogger(AchillesHeelDaemon.class);

	private final Application zeze;
	private final GlobalAgentBase[] agents;
	private final @Nullable ThreadDaemon td;
	private final @Nullable ProcessDaemon pd;
	private final AtomicBoolean tdStarted = new AtomicBoolean();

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
	}

	public void start() throws IOException, InterruptedException {
		startThreadDaemonEarly();
		if (pd != null) {
			pd.awaitReady();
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
		if (pd != null)
			pd.configure(agent);
	}

	/** 对单个范式 D 分片执行租约到期判定、心跳保活与软保护刷盘；返回建议的下次唤醒单调时刻。 */
	private long tickLeaseAgent(GlobalAgentBase agent, int index, long nowBoot) {
		if (!agent.isLeaseActiveOrDraining())
			return nowBoot + TimeUnit.MILLISECONDS.toNanos(200);
		long deadline = agent.getLeaseDeadlineBootNanos();
		if (nowBoot >= deadline && !GcmLeaseCoordinator.isUnsafeDebugLeaseDisabled()) {
			agent.markTaintedAndHalt("AchillesHeelDaemon detected lease expiry on shard=" + index);
			return nowBoot;
		}
		long durNanos = agent.getLeaseDurationNanos();
		long lastSend = agent.getLastConfirmedSendBootNanos();
		long idleNanos = nowBoot - lastSend;

		// 心跳周期：默认 3s，若测试缩短租约则按租约 1/10 自适应（下限 100ms）
		long keepAliveIdleNanos = Math.min(
				TimeUnit.MILLISECONDS.toNanos(AchillesHeelConfig.DEFAULT_LEASE_KEEP_ALIVE_IDLE_MS),
				Math.max(TimeUnit.MILLISECONDS.toNanos(100), durNanos / 10));
		if (idleNanos >= keepAliveIdleNanos) {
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

		long nextKeepAlive = lastSend + keepAliveIdleNanos;
		long nextWake = Math.min(deadline, Math.max(nowBoot + TimeUnit.MILLISECONDS.toNanos(50), nextKeepAlive));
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
		private boolean registered;
		private volatile long configurationVersion;
		private volatile @Nullable IOException transportFailure;
		private volatile boolean running = true;

		public ProcessDaemon(int peer, long instanceId) throws IOException {
			super("AchillesHeelChecks-" + zeze.getConfig().getServerId());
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

		public void configure(GlobalAgentBase agent) {
			synchronized (controlLock) {
				if (!running)
					return;
				var index = agent.globalCacheManagerHashIndex;
				long reportedActiveTime = Math.max(1L, System.currentTimeMillis() - agent.getLeaseElapsedMillis());
				configurations[index] = new GlobalOn(instanceId, serverId, index, reportedActiveTime,
						agent.getLeaseDaemonTimeoutMs(), agent.getLeaseKillTimeoutMs());
				configurationVersion++;
			}
		}

		public void awaitReady() throws IOException, InterruptedException {
			var deadline = System.nanoTime()
					+ TimeUnit.MILLISECONDS.toNanos(zeze.getConfig().getGlobalCacheManagerLoginTimeout());
			synchronized (controlLock) {
				while (running) {
					if (transportFailure != null)
						throw transportFailure;
					if (allConfirmed())
						return;
					var remaining = deadline - System.nanoTime();
					if (remaining <= 0)
						throw new SocketTimeoutException("External Daemon did not confirm Register and GlobalOn"
								+ ", serverId=" + serverId);
					TimeUnit.NANOSECONDS.timedWait(controlLock, remaining);
				}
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
				synchronized (controlLock) {
					config = configurations[i];
					if (config != null && confirmed[i] == config.reliableSerialNo)
						config = null;
				}
				if (periodic || config != null) {
					long reportedActiveTime = Math.max(1L, System.currentTimeMillis() - agents[i].getLeaseElapsedMillis());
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
				while (running) {
					var now = System.nanoTime();
					var version = configurationVersion;
					boolean periodic = now - nextReport >= 0;
					if (periodic)
						nextReport = now + TimeUnit.SECONDS.toNanos(1);
					if (registered) {
						if (periodic || publishedVersion != version) {
							publish(periodic);
							publishedVersion = version;
						}
					} else if (periodic) {
						sendOnce(registration);
					}
					Daemon.Command cmd;
					try {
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
					transportFailure = e instanceof IOException io ? io : new IOException("External Daemon UDP failed", e);
					synchronized (controlLock) {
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
					var failure = transportFailure;
					if (failure != null)
						throw failure;
					long nowBoot = BootClock.bootTimeNanos();
					long nextWake = nowBoot + TimeUnit.MILLISECONDS.toNanos(200);
					for (int i = 0; i < agents.length && running; i++) {
						try {
							var agent = agents[i];
							if (agent.isLeaseEnabled()) {
								nextWake = Math.min(nextWake, tickLeaseAgent(agent, i, nowBoot));
								continue;
							}
							var config = agent.getConfig();
							var rr = agent.checkReleaseTimeout(System.currentTimeMillis(), config.serverReleaseTimeout);
							if (rr == GlobalAgentBase.CheckReleaseResult.Timeout)
								haltOnReleaseTimeout(i);

							var idle = System.currentTimeMillis() - agent.getActiveTime();
							if (idle > config.serverDaemonTimeout && !Reflect.inDebugMode
									&& rr != GlobalAgentBase.CheckReleaseResult.Releasing) {
								logger.warn("ProcessDaemon startRelease globalIndex={}, idle={} > serverDaemonTimeout={}",
										i, idle, config.serverDaemonTimeout);
								agent.startRelease(zeze, null);
							}
							if (idle > config.serverKeepAliveIdleTimeout)
								agent.keepAlive();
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

		private void haltOnReleaseTimeout(int globalIndex) {
			logger.fatal("ProcessDaemon.AchillesHeelDaemon global release timeout. index={}", globalIndex);
			haltAfterCheckpoint(123123);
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
						if (!unregister())
							logger.warn("External Daemon did not confirm unregister, serverId={}", serverId);
					} finally {
						udpSocket.close();
					}
				}
				if (Thread.currentThread() != this)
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
				var nowMillis = System.currentTimeMillis();
				for (int i = 0; i < agents.length && running; i++) {
					try {
						var agent = agents[i];
						if (agent.isLeaseEnabled()) {
							nextWake = Math.min(nextWake, tickLeaseAgent(agent, i, nowBoot));
							continue;
						}
						var config = agent.getConfig();
						var rr = agent.checkReleaseTimeout(nowMillis, config.serverReleaseTimeout);
						if (rr == GlobalAgentBase.CheckReleaseResult.Timeout) {
							logger.fatal("global release timeout. index={}", i);
							Application.haltAfterCheckpoint(zeze, 123123);
						}

						var idle = nowMillis - agent.getActiveTime();
						if (idle > config.serverDaemonTimeout && !Reflect.inDebugMode) {
							if (rr != GlobalAgentBase.CheckReleaseResult.Releasing) {
								logger.warn("startRelease ServerDaemonTimeout={}", config.serverDaemonTimeout);
								agent.startRelease(zeze, null);
							}
						}

						if (idle > config.serverKeepAliveIdleTimeout) {
							try {
								agent.keepAlive();
							} catch (Throwable ex) {
								logger.error("AchillesHeelDaemon keepAlive exception. index={}", i, ex);
							}
						}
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
