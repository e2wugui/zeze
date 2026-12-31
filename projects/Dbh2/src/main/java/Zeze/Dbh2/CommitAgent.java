package Zeze.Dbh2;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.locks.ReentrantLock;
import Zeze.Builtin.Dbh2.Commit.BPrepareBatches;
import Zeze.Builtin.Dbh2.Commit.Commit;
import Zeze.Builtin.Dbh2.Commit.Resolve;
import Zeze.Config;
import Zeze.IModule;
import Zeze.Net.AsyncSocket;
import Zeze.Net.Connector;
import Zeze.Net.Protocol;
import Zeze.Net.ProtocolHandle;
import Zeze.Transaction.LeaseFence;
import Zeze.Transaction.Procedure;
import Zeze.Util.KVNotNull;
import Zeze.Util.OutObject;
import Zeze.Util.Task;
import Zeze.Util.TaskCompletionSource;
import Zeze.Util.TaskSpec;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.jspecify.annotations.Nullable;

/**
 * 客户端/桶节点访问多实例 {@link CommitServer} 的代理，支持事务提交与原子 Resolve 裁决。
 */
public class CommitAgent extends AbstractCommitAgent {
	private static final Logger logger = LogManager.getLogger(CommitAgent.class);
	public static final String eServiceName = "Zeze.Dbh2.CommitAgent";
	private static final long IDLE_CONNECTOR_TIMEOUT_NANOS = TimeUnit.MINUTES.toNanos(10);
	private static final long IDLE_RECLAIM_PERIOD_MS = 60_000L;
	public static final int DEFAULT_CONNECT_TIMEOUT_MS = 3_000;

	/**
	 * 发包前建连/发送失败异常：字节尚未送达对端 CommitServer，客户端可安全切换至下一个健康实例；
	 * 继承 {@link CommitRocks.PreCommitConflictException} 确保全部实例发包前均不可达时被识别为确定性未落盘冲突，不误触发 TAINTED_HALT。
	 */
	public static final class PreSendConnectException extends CommitRocks.PreCommitConflictException {
		public PreSendConnectException(String message, @Nullable Throwable cause) {
			super(new RuntimeException(message, cause));
		}
	}

	/**
	 * 对端 CommitServer 正在优雅排空（draining）拒绝新事务：未建立提交点，客户端可安全切换至其他实例。
	 */
	public static final class ServerDrainingException extends CommitRocks.PreCommitConflictException {
		public ServerDrainingException(String endpoint) {
			super(new RuntimeException("dbh2 commit server draining: " + endpoint));
		}
	}

	private static final class ManagedConnector {
		final Connector connector;
		volatile boolean removed;
		int inFlight; // guarded by connectLock

		ManagedConnector(Connector connector) {
			this.connector = connector;
		}
	}

	private final ConcurrentHashMap<String, ManagedConnector> agents = new ConcurrentHashMap<>();
	private final ConcurrentHashMap<String, Long> lastUsedNanos = new ConcurrentHashMap<>();
	private final HashSet<ManagedConnector> drainingConnectors = new HashSet<>(); // guarded by connectLock
	private final ReentrantLock connectLock = new ReentrantLock();
	private final boolean autoReconnect;
	private final int connectTimeoutMs;
	private volatile boolean stopped;
	private volatile @Nullable Future<?> idleReclaimTask;

	public static class Service extends Zeze.Net.Service {
		public Service(Config config) {
			super(eServiceName, config);
			enableNoDelayByDefault(config);
			setNoProcedure(true);
		}

		@Override
		public <P extends Protocol<?>> void dispatchRpcResponse(P rpc, ProtocolHandle<P> responseHandle,
																ProtocolFactoryHandle<?> factoryHandle) throws Exception {
			// 响应回调仅无阻塞唤醒同步等待的 TaskCompletionSource，必须内联执行，
			// 杜绝经 DispatchMode.Normal 池回环在默认线程池饱和时触发自死锁
			responseHandle.handle(rpc);
		}
	}

	private final Service service;

	public CommitAgent() {
		this(true, DEFAULT_CONNECT_TIMEOUT_MS);
	}

	public CommitAgent(boolean autoReconnect) {
		this(autoReconnect, DEFAULT_CONNECT_TIMEOUT_MS);
	}

	public CommitAgent(boolean autoReconnect, int connectTimeoutMs) {
		this(autoReconnect, connectTimeoutMs, null);
	}

	// 各桶独立管理动态连接，不能将多个 Service 绑定到同一个 ServiceConf。
	static @Nullable Boolean configuredNoDelay(Config config) {
		var sc = config.getServiceConf(eServiceName);
		var value = sc != null ? sc.getSocketOptions().getNoDelay() : null;
		return value != null ? value : config.getDefaultServiceConf().getSocketOptions().getNoDelay();
	}

	CommitAgent(boolean autoReconnect, int connectTimeoutMs, @Nullable Boolean noDelay) {
		this.autoReconnect = autoReconnect;
		this.connectTimeoutMs = Math.max(500, connectTimeoutMs);
		var config = new Config();
		config.getDefaultServiceConf().getSocketOptions().setNoDelay(noDelay);
		service = new Service(config);
		var socketOptions = service.getConfig().getSocketOptions();
		if (socketOptions.getInputBufferMaxProtocolSize() < CommitService.MIN_COMMIT_BUFFER_SIZE)
			socketOptions.setInputBufferMaxProtocolSize(CommitService.MIN_COMMIT_BUFFER_SIZE);
		if (socketOptions.getOutputBufferMaxSize() < CommitService.MIN_COMMIT_BUFFER_SIZE)
			socketOptions.setOutputBufferMaxSize(CommitService.MIN_COMMIT_BUFFER_SIZE);
		RegisterProtocols(service);
	}

	public boolean isConnected(String host, int port) {
		var entry = agents.get(host + "_" + port);
		return entry != null && !entry.removed && entry.connector.isHandshakeDone();
	}

	/** 预建到指定 CommitServer 的连接（供客户端启动时预热多实例连接）。 */
	public void ensureConnector(String host, int port) {
		if (stopped)
			return;
		var name = host + "_" + port;
		if (agents.containsKey(name))
			return;
		connectLock.lock();
		try {
			if (stopped)
				return;
			getOrCreateLocked(name, host, port);
			lastUsedNanos.put(name, System.nanoTime());
		} finally {
			connectLock.unlock();
		}
	}

	private ManagedConnector getOrCreateLocked(String name, String host, int port) {
		return agents.computeIfAbsent(name, __ -> {
			var out = new OutObject<Connector>();
			if (service.getConfig().tryGetOrAddConnector(host, port, autoReconnect, out)) {
				try {
					//noinspection DataFlowIssue
					out.value.start();
				} catch (Exception e) {
					service.getConfig().removeConnector(out.value);
					try {
						out.value.stop();
					} catch (Throwable cleanup) {
						e.addSuppressed(cleanup);
					}
					throw new RuntimeException(e);
				}
			}
			return new ManagedConnector(Objects.requireNonNull(out.value));
		});
	}

	private void detachLocked(ManagedConnector removed, List<Connector> toStop) {
		removed.removed = true;
		service.getConfig().removeConnector(removed.connector);
		if (removed.inFlight == 0) {
			toStop.add(removed.connector);
		} else {
			// 仅关闭自动重连并取消待执行重连任务，不关闭存活 socket 以护送在途 RPC 完成
			removed.connector.setAutoReconnect(false);
			drainingConnectors.add(removed);
		}
	}

	/** 以 CommitAgent.agents 为唯一权威集合对齐目标连接器：移除多余旧连接（有在途 RPC 时延后关闭），必要时预建新连接。 */
	public void reconcileConnectors(Set<String> desiredKeys, List<KVNotNull<String, Integer>> desiredEndpoints, boolean ensureNew) {
		var toStop = new ArrayList<Connector>();
		try {
			connectLock.lock();
			try {
				if (stopped)
					return;
				var staleNames = new ArrayList<String>();
				for (var name : agents.keySet()) {
					if (!desiredKeys.contains(name))
						staleNames.add(name);
				}
				for (var stale : staleNames) {
					var removed = agents.remove(stale);
					lastUsedNanos.remove(stale);
					if (removed != null)
						detachLocked(removed, toStop);
				}
				if (ensureNew) {
					long now = System.nanoTime();
					for (var ep : desiredEndpoints) {
						var name = ep.getKey() + "_" + ep.getValue();
						try {
							getOrCreateLocked(name, ep.getKey(), ep.getValue());
							lastUsedNanos.put(name, now);
						} catch (Throwable ex) {
							logger.warn("reconcile create CommitAgent connector fail: {}", name, ex);
						}
					}
				}
			} finally {
				connectLock.unlock();
			}
		} finally {
			for (var c : toStop) {
				try {
					c.stop();
				} catch (Exception ex) {
					logger.warn("reconcile stop CommitAgent connector fail: {}", c.getName(), ex);
				}
			}
		}
	}

	/** 移除并停止已下线的 CommitServer 连接器（由 Master 自动发现推送摘除时调用；若有在途 RPC 则等最后一笔完成再关）。 */
	public void removeConnector(String host, int port) {
		var name = host + "_" + port;
		var toStop = new ArrayList<Connector>(1);
		connectLock.lock();
		try {
			var removed = agents.remove(name);
			lastUsedNanos.remove(name);
			if (removed != null)
				detachLocked(removed, toStop);
		} finally {
			connectLock.unlock();
		}
		for (var c : toStop) {
			try {
				c.stop();
			} catch (Exception ex) {
				logger.warn("remove CommitAgent connector fail: {}", name, ex);
			}
		}
	}

	private ManagedConnector acquireForUse(String host, int port) {
		if (stopped)
			throw new IllegalStateException("CommitAgent stopped.");
		var name = host + "_" + port;
		connectLock.lock();
		try {
			if (stopped)
				throw new IllegalStateException("CommitAgent stopped.");
			var entry = getOrCreateLocked(name, host, port);
			if (!autoReconnect && !entry.connector.isConnected())
				entry.connector.start();
			entry.inFlight++;
			lastUsedNanos.put(name, System.nanoTime());
			if (!autoReconnect && idleReclaimTask == null && !stopped) {
				idleReclaimTask = TaskSpec.ofAction(this::reclaimIdleConnectors)
						.name("CommitAgent.IdleReclaim")
						.schedulePeriodNow(IDLE_RECLAIM_PERIOD_MS, IDLE_RECLAIM_PERIOD_MS);
			}
			return entry;
		} finally {
			connectLock.unlock();
		}
	}

	private void releaseForUse(ManagedConnector entry) {
		Connector toStop = null;
		connectLock.lock();
		try {
			if (entry.inFlight > 0)
				entry.inFlight--;
			if (entry.inFlight == 0 && entry.removed && drainingConnectors.remove(entry))
				toStop = entry.connector;
		} finally {
			connectLock.unlock();
		}
		if (toStop != null) {
			try {
				toStop.stop();
			} catch (Exception ex) {
				logger.warn("stop drained CommitAgent connector fail: {}", toStop.getName(), ex);
			}
		}
	}

	private AsyncSocket awaitReadySocket(ManagedConnector entry, String name, int timeoutMs) {
		var ready = entry.connector.TryGetReadySocket();
		if (ready != null && !ready.isClosed())
			return ready;
		long deadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs);
		while (true) {
			if (stopped)
				throw new IllegalStateException("CommitAgent stopped.");
			if (entry.removed)
				throw new IllegalStateException("CommitAgent connector removed: " + name);
			long remainingMs = TimeUnit.NANOSECONDS.toMillis(deadlineNanos - System.nanoTime());
			if (remainingMs <= 0)
				throw new RuntimeException("CommitAgent connect timeout: " + name);
			try {
				return entry.connector.GetReadySocket(Math.min(200L, remainingMs));
			} catch (Throwable ex) {
				if (ex instanceof InterruptedException) {
					Thread.currentThread().interrupt();
					throw Task.forceThrow(ex);
				}
				if (stopped)
					throw new IllegalStateException("CommitAgent stopped.", ex);
				if (entry.removed)
					throw new IllegalStateException("CommitAgent connector removed: " + name, ex);
				if (!(ex instanceof TimeoutException))
					throw Task.forceThrow(ex);
			}
		}
	}

	private void reclaimIdleConnectors() {
		if (stopped || !connectLock.tryLock())
			return;
		var toStop = new ArrayList<Connector>();
		try {
			if (stopped)
				return;
			long now = System.nanoTime();
			for (var e : agents.entrySet()) {
				var name = e.getKey();
				if (e.getValue().inFlight > 0)
					continue;
				var expired = new boolean[1];
				lastUsedNanos.compute(name, (k, last) -> {
					if (last == null || now - last < IDLE_CONNECTOR_TIMEOUT_NANOS)
						return last;
					expired[0] = true;
					return null;
				});
				if (!expired[0])
					continue;
				var removed = agents.remove(name);
				if (removed != null)
					detachLocked(removed, toStop);
			}
		} finally {
			connectLock.unlock();
		}
		for (var c : toStop) {
			try {
				c.stop();
			} catch (Exception ex) {
				logger.warn("reclaim idle CommitAgent connector fail: {}", c.getName(), ex);
			}
		}
	}

	public void start() throws Exception {
		service.start();
	}

	public void stop() throws Exception {
		Future<?> reclaim;
		var toStop = new ArrayList<Connector>();
		connectLock.lock();
		try {
			stopped = true;
			reclaim = idleReclaimTask;
			idleReclaimTask = null;
			for (var entry : agents.values())
				entry.removed = true;
			agents.clear();
			lastUsedNanos.clear();
			for (var entry : drainingConnectors)
				toStop.add(entry.connector);
			drainingConnectors.clear();
		} finally {
			connectLock.unlock();
		}
		if (reclaim != null)
			reclaim.cancel(false);
		for (var c : toStop) {
			try {
				c.stop();
			} catch (Exception ex) {
				logger.warn("stop draining CommitAgent connector fail: {}", c.getName(), ex);
			}
		}
		service.stop();
	}

	public int resolve(String host, int port, long tid, int rpcTimeout) {
		var entry = acquireForUse(host, port);
		try {
			var r = new Resolve();
			r.Argument.setTid(tid);
			r.SendForWait(awaitReadySocket(entry, host + "_" + port, rpcTimeout), rpcTimeout).await();
			if (r.getResultCode() != 0)
				throw new RuntimeException("resolve error=" + IModule.getErrorCode(r.getResultCode()));
			return r.Result.getDecision();
		} finally {
			releaseForUse(entry);
		}
	}

	static TaskCompletionSource<Long> sendCommit(AsyncSocket so, BPrepareBatches.Data batches,
												 int rpcTimeout, String endpoint) {
		var r = new Commit();
		r.Argument = batches;
		var future = new TaskCompletionSource<Long>();
		boolean sent;
		try {
			sent = r.Send(so, resp -> {
				future.setResult(resp.getResultCode());
				return 0;
			}, rpcTimeout);
		} catch (Throwable ex) {
			// AsyncSocket.Send 在向传输层交接数据后还会做统计，抛异常时不能证明字节未发出。
			// 按提交结果未知处理，禁止切换协调器或由上层当作未提交冲突重试。
			throw new RuntimeException("commit send outcome unknown: " + endpoint, ex);
		}
		if (!sent) {
			// Rpc.Send 返回 false 精确保证字节未送出，可安全切换其他 CommitServer
			throw new PreSendConnectException("send to CommitServer returned false before transmit: " + endpoint, null);
		}
		return future;
	}

	public void commit(String host, int port, BPrepareBatches.Data batches, int rpcTimeout) {
		if (stopped)
			throw new IllegalStateException("CommitAgent stopped.");
		int waitConnectMs = Math.min(connectTimeoutMs, Math.max(500, rpcTimeout));
		ManagedConnector entry;
		try {
			entry = acquireForUse(host, port);
		} catch (Throwable ex) {
			if (stopped)
				throw new IllegalStateException("CommitAgent stopped.", ex);
			throw new PreSendConnectException("acquire connector to CommitServer failed: " + host + ":" + port, ex);
		}
		try {
			AsyncSocket so;
			try {
				so = awaitReadySocket(entry, host + "_" + port, waitConnectMs);
			} catch (Throwable ex) {
				if (stopped)
					throw new IllegalStateException("CommitAgent stopped.", ex);
				if (ex instanceof InterruptedException) {
					Thread.currentThread().interrupt();
					throw new RuntimeException("commit interrupted while connecting to " + host + ":" + port, ex);
				}
				throw new PreSendConnectException("connect to CommitServer failed: " + host + ":" + port, ex);
			}
			if (entry.removed || so == null || so.isClosed())
				throw new PreSendConnectException("CommitServer socket not ready: " + host + ":" + port, null);
			var future = sendCommit(so, batches, rpcTimeout, host + ":" + port);
			// 一旦 Rpc.Send 返回 true，后续断连（Procedure.ErrorSendFail）或超时（Procedure.Timeout）均为已发包后未知结果，
			// 绝不得抛出 PreSendConnectException 或触发 failover，彻底杜绝双写！
			final long rc;
			try {
				rc = future.getNonNull(rpcTimeout + Dbh2Agent.SendForWaitGraceMs, TimeUnit.MILLISECONDS);
			} catch (Throwable ex) {
				if (ex instanceof InterruptedException) {
					Thread.currentThread().interrupt();
					throw new RuntimeException("commit interrupted after transmit: " + host + ":" + port, ex);
				}
				throw new RuntimeException("commit await failed after transmit: " + host + ":" + port, ex);
			}
			if (rc == 0)
				return;
			if (rc == errorCode(eServerDraining))
				throw new ServerDrainingException(host + ":" + port);
			if (rc == errorCode(eFenceRejected))
				throw new LeaseFence.FenceRejectedException(0L, -1, 0L, "dbh2 commit server rejected lease fence");
			if (rc == errorCode(eEpochMismatch))
				throw new CommitRocks.EpochMismatchException(new RuntimeException("dbh2 commit server epoch mismatch"));
			if (rc == errorCode(eBucketMigrating))
				throw new CommitRocks.BucketMigratingException(new RuntimeException("dbh2 commit server bucket migrating"));
			if (rc == errorCode(ePreCommitConflict))
				throw new CommitRocks.PreCommitConflictException(new RuntimeException("dbh2 commit server pre-commit conflict"));
			throw new RuntimeException("commit error=" + IModule.getErrorCode(rc) + " raw=" + rc);
		} finally {
			releaseForUse(entry);
		}
	}
}
