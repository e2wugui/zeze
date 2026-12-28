package Zeze.Dbh2;

import java.util.ArrayList;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import Zeze.Builtin.Dbh2.Commit.BPrepareBatches;
import Zeze.Builtin.Dbh2.Commit.Commit;
import Zeze.Builtin.Dbh2.Commit.Resolve;
import Zeze.Config;
import Zeze.IModule;
import Zeze.Net.AsyncSocket;
import Zeze.Net.Connector;
import Zeze.Transaction.LeaseFence;
import Zeze.Transaction.Procedure;
import Zeze.Util.OutObject;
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
	 * 发包前建连/发送失败异常：字节尚未送达对端 CommitServer，客户端可安全切换至下一个健康实例。
	 */
	public static final class PreSendConnectException extends RuntimeException {
		public PreSendConnectException(String message, @Nullable Throwable cause) {
			super(message, cause);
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

	private final ConcurrentHashMap<String, Connector> agents = new ConcurrentHashMap<>();
	private final ConcurrentHashMap<String, Long> lastUsedNanos = new ConcurrentHashMap<>();
	private final ReentrantLock connectLock = new ReentrantLock();
	private final boolean autoReconnect;
	private final int connectTimeoutMs;
	private volatile boolean stopped;
	private volatile @Nullable Future<?> idleReclaimTask;

	public static class Service extends Zeze.Net.Service {
		public Service(Config config) {
			super(eServiceName, config);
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
		this.autoReconnect = autoReconnect;
		this.connectTimeoutMs = Math.max(500, connectTimeoutMs);
		service = new Service(new Config());
		var socketOptions = service.getConfig().getSocketOptions();
		if (socketOptions.getInputBufferMaxProtocolSize() < CommitService.MIN_COMMIT_BUFFER_SIZE)
			socketOptions.setInputBufferMaxProtocolSize(CommitService.MIN_COMMIT_BUFFER_SIZE);
		if (socketOptions.getOutputBufferMaxSize() < CommitService.MIN_COMMIT_BUFFER_SIZE)
			socketOptions.setOutputBufferMaxSize(CommitService.MIN_COMMIT_BUFFER_SIZE);
		RegisterProtocols(service);
	}

	public boolean isConnected(String host, int port) {
		var c = agents.get(host + "_" + port);
		return c != null && c.isHandshakeDone();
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
			agents.computeIfAbsent(name, __ -> {
				var out = new OutObject<Connector>();
				if (service.getConfig().tryGetOrAddConnector(host, port, autoReconnect, out)) {
					try {
						//noinspection DataFlowIssue
						out.value.start();
					} catch (Exception e) {
						service.getConfig().removeConnector(out.value);
						throw new RuntimeException(e);
					}
				}
				return Objects.requireNonNull(out.value);
			});
			lastUsedNanos.put(name, System.nanoTime());
		} finally {
			connectLock.unlock();
		}
	}

	/** 移除并停止已下线的 CommitServer 连接器（由 Master 自动发现推送摘除时调用）。 */
	public void removeConnector(String host, int port) {
		var name = host + "_" + port;
		Connector removed;
		connectLock.lock();
		try {
			removed = agents.remove(name);
			lastUsedNanos.remove(name);
			if (removed != null)
				service.getConfig().removeConnector(removed);
		} finally {
			connectLock.unlock();
		}
		if (removed != null) {
			try {
				removed.stop();
			} catch (Exception ex) {
				logger.warn("remove CommitAgent connector fail: {}", name, ex);
			}
		}
	}

	private AsyncSocket connect(String host, int port, int timeoutMs) {
		if (stopped)
			throw new IllegalStateException("CommitAgent stopped.");
		var name = host + "_" + port;
		var connector = agents.get(name);
		if (connector == null) {
			connectLock.lock();
			try {
				if (stopped)
					throw new IllegalStateException("CommitAgent stopped.");
				connector = agents.computeIfAbsent(name, __ -> {
					var out = new OutObject<Connector>();
					if (service.getConfig().tryGetOrAddConnector(host, port, autoReconnect, out)) {
						try {
							//noinspection DataFlowIssue
							out.value.start();
						} catch (Exception e) {
							service.getConfig().removeConnector(out.value);
							throw new RuntimeException(e);
						}
					}
					return Objects.requireNonNull(out.value);
				});
				if (!autoReconnect && idleReclaimTask == null && !stopped) {
					idleReclaimTask = TaskSpec.ofAction(this::reclaimIdleConnectors)
							.name("CommitAgent.IdleReclaim")
							.schedulePeriodNow(IDLE_RECLAIM_PERIOD_MS, IDLE_RECLAIM_PERIOD_MS);
				}
			} finally {
				connectLock.unlock();
			}
		} else if (!autoReconnect && !connector.isConnected()) {
			connector.start();
		}
		lastUsedNanos.put(name, System.nanoTime());
		return connector.GetReadySocket(Math.max(1_000L, timeoutMs));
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
				var last = lastUsedNanos.get(name);
				if (last == null || now - last < IDLE_CONNECTOR_TIMEOUT_NANOS)
					continue;
				var removed = agents.remove(name);
				if (removed != null) {
					lastUsedNanos.remove(name);
					service.getConfig().removeConnector(removed);
					toStop.add(removed);
				}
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
		connectLock.lock();
		try {
			stopped = true;
			reclaim = idleReclaimTask;
			idleReclaimTask = null;
			agents.clear();
			lastUsedNanos.clear();
		} finally {
			connectLock.unlock();
		}
		if (reclaim != null)
			reclaim.cancel(false);
		service.stop();
	}

	public int resolve(String host, int port, long tid, int rpcTimeout) {
		var r = new Resolve();
		r.Argument.setTid(tid);
		r.SendForWait(connect(host, port, rpcTimeout), rpcTimeout).await();
		if (r.getResultCode() != 0)
			throw new RuntimeException("resolve error=" + IModule.getErrorCode(r.getResultCode()));
		return r.Result.getDecision();
	}

	public void commit(String host, int port, BPrepareBatches.Data batches, int rpcTimeout) {
		int waitConnectMs = Math.min(connectTimeoutMs, Math.max(500, rpcTimeout));
		AsyncSocket so;
		try {
			so = connect(host, port, waitConnectMs);
		} catch (Throwable ex) {
			throw new PreSendConnectException("connect to CommitServer failed: " + host + ":" + port, ex);
		}
		if (so == null || so.isClosed())
			throw new PreSendConnectException("CommitServer socket not ready: " + host + ":" + port, null);
		var r = new Commit();
		r.Argument = batches;
		r.SendForWait(so, rpcTimeout).await();
		long rc = r.getResultCode();
		if (rc == 0)
			return;
		if (rc == errorCode(eServerDraining))
			throw new ServerDrainingException(host + ":" + port);
		if (rc == Procedure.FailSend || rc == Procedure.ErrorSendFail)
			throw new PreSendConnectException("send to CommitServer failed before transmit: "
					+ host + ":" + port + " rc=" + rc, null);
		if (rc == errorCode(eFenceRejected))
			throw new LeaseFence.FenceRejectedException(0L, -1, 0L, "dbh2 commit server rejected lease fence");
		if (rc == errorCode(eEpochMismatch))
			throw new CommitRocks.EpochMismatchException(new RuntimeException("dbh2 commit server epoch mismatch"));
		if (rc == errorCode(eBucketMigrating))
			throw new CommitRocks.BucketMigratingException(new RuntimeException("dbh2 commit server bucket migrating"));
		if (rc == errorCode(ePreCommitConflict))
			throw new CommitRocks.PreCommitConflictException(new RuntimeException("dbh2 commit server pre-commit conflict"));
		throw new RuntimeException("commit error=" + IModule.getErrorCode(rc));
	}
}
