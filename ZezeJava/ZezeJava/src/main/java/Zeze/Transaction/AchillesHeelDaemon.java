package Zeze.Transaction;

import java.io.IOException;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.net.SocketTimeoutException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;
import Zeze.Application;
import Zeze.Services.Daemon;
import Zeze.Services.Daemon.GlobalOn;
import Zeze.Util.Reflect;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.jspecify.annotations.Nullable;

/**
 * Server 与 GlobalCacheManager 失联时的记录锁安全守护：周期保活、超时触发本地锁释放（Releaser），
 * 并在超过释放预算前走致命保存退出，保证先于 GlobalDaemonTimeout 放弃锁权（支持线程内与外部进程两种模式）。
 */
public class AchillesHeelDaemon {
	private static final Logger logger = LogManager.getLogger(AchillesHeelDaemon.class);

	private final Application zeze;
	private final GlobalAgentBase [] agents;
	private final @Nullable ThreadDaemon td;
	private final @Nullable ProcessDaemon pd;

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

	public AchillesHeelDaemon(Application zeze, GlobalAgentBase [] agents) throws Exception {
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

	public void start() throws IOException, InterruptedException {
		if (td != null)
			td.start();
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

	private final class ProcessDaemon extends Thread {
		private final DatagramSocket udpSocket;
		private final SocketAddress daemonSocketAddress;
		private final long instanceId;
		private final int serverId = zeze.getConfig().getServerId();
		private final Thread transport;
		private final Daemon.Register registration;
		private final Object controlLock = new Object();
		// 配置由 GCM 回调发布，应答由 UDP 线程处理，启动线程等待两者配对。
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
				var config = agent.getConfig();
				var index = agent.globalCacheManagerHashIndex;
				configurations[index] = new GlobalOn(instanceId, serverId, index, agent.getActiveTime(),
						config.serverDaemonTimeout, config.serverKillTimeout);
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
				if (periodic || config != null)
					sendOnce(new Daemon.ActiveTime(instanceId, serverId, i, agents[i].getActiveTime()));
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
						// Release 仅唤醒本地检查，收到时可能已有新的 GCM 活动。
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
					var failure = transportFailure;
					if (failure != null)
						throw failure;
					for (int i = 0; i < agents.length && running; i++) {
						try {
							var agent = agents[i];
							var config = agent.getConfig();
							var rr = agent.checkReleaseTimeout(System.currentTimeMillis(), config.serverReleaseTimeout);
							if (rr == GlobalAgentBase.CheckReleaseResult.Timeout)
								haltOnReleaseTimeout(i);

							// 使用锁释放检查后的最新活动，覆盖 Release 迟到和外部 Daemon 失联。
							var idle = System.currentTimeMillis() - agent.getActiveTime();
							if (idle > config.serverDaemonTimeout && !Reflect.inDebugMode
									&& rr != GlobalAgentBase.CheckReleaseResult.Releasing) {
								logger.warn("ProcessDaemon startRelease globalIndex={}, idle={} > serverDaemonTimeout={}",
										i, idle, config.serverDaemonTimeout);
								agent.startRelease(zeze, null);
							}
							if (idle > config.serverKeepAliveIdleTimeout)
								agent.keepAlive();
						} catch (Throwable ex) {
							logger.error("ProcessDaemon.check globalIndex={}", i, ex);
						}
					}
					LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(200));
				}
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
					// 按发送周期重试，直到停机等待期限。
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
						// 等 UDP 线程交出接收权。即使本地检查仍卡住，也可以注销。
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
		// 停机只唤醒巡检间隔，不中断正在执行的检查或清理。
		private final CountDownLatch stopped = new CountDownLatch(1);

		public ThreadDaemon() {
			super("AchillesHeelDaemon");
			setDaemon(true);
		}

		@Override
		public void run() {
			while (stopped.getCount() != 0) {
				var now = System.currentTimeMillis();
				for (int i = 0; i < agents.length; i++) {
					try {
						var agent = agents[i];
						var config = agent.getConfig();
						var rr = agent.checkReleaseTimeout(now, config.serverReleaseTimeout);
						if (rr == GlobalAgentBase.CheckReleaseResult.Timeout) {
							logger.fatal("global release timeout. index={}", i);

							Application.haltAfterCheckpoint(zeze, 123123);
						}

						var idle = now - agent.getActiveTime();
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
					} catch (Throwable ex) {
						// 单 agent 异常隔离并继续巡检其余 agent；释放超时仍由上面的 fatal 出口处理。
						logger.error("AchillesHeelDaemon loop exception. index={}", i, ex);
					}
				}
				try {
					stopped.await(1, TimeUnit.SECONDS);
				} catch (InterruptedException e) {
					logger.warn("sleep", e);
				}
			}
		}

		public void stopAndJoin() {
			stopped.countDown();
			try {
				join();
			} catch (InterruptedException e) {
				logger.error("ThreadDaemon.join", e);
			}
		}
	}
}
