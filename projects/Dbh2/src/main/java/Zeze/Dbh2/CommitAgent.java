package Zeze.Dbh2;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import Zeze.Builtin.Dbh2.Commit.BPrepareBatches;
import Zeze.Builtin.Dbh2.Commit.BTransactionState;
import Zeze.Builtin.Dbh2.Commit.Commit;
import Zeze.Builtin.Dbh2.Commit.Query;
import Zeze.Config;
import Zeze.IModule;
import Zeze.Net.AsyncSocket;
import Zeze.Net.Connector;
import Zeze.Transaction.LeaseFence;
import Zeze.Util.OutObject;
import Zeze.Util.TaskSpec;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.jspecify.annotations.Nullable;

/**
 * Dbh2 客户端访问 Commit 服务的代理，提供事务状态查询与提交。
 */
public class CommitAgent extends AbstractCommitAgent {
	private static final Logger logger = LogManager.getLogger(CommitAgent.class);
	public static final String eServiceName = "Zeze.Dbh2.CommitAgent";
	private static final long IDLE_CONNECTOR_TIMEOUT_NANOS = TimeUnit.MINUTES.toNanos(10);
	private static final long IDLE_RECLAIM_PERIOD_MS = 60_000L;

	private final ConcurrentHashMap<String, Connector> agents = new ConcurrentHashMap<>();
	private final ConcurrentHashMap<String, Long> lastUsedNanos = new ConcurrentHashMap<>();
	private final ReentrantLock connectLock = new ReentrantLock();
	private final boolean autoReconnect;
	private volatile boolean stopped;
	private volatile @Nullable Future<?> idleReclaimTask;

	public static class Service extends Zeze.Net.Service {
		public Service(Config config) {
			super(eServiceName, config);
		}
	}

	private final Service service;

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
				if (idleReclaimTask == null && !stopped) {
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

	public CommitAgent() {
		this(true);
	}

	public CommitAgent(boolean autoReconnect) {
		this.autoReconnect = autoReconnect;
		service = new Service(new Config());
		var socketOptions = service.getConfig().getSocketOptions();
		if (socketOptions.getInputBufferMaxProtocolSize() < CommitService.MIN_COMMIT_BUFFER_SIZE)
			socketOptions.setInputBufferMaxProtocolSize(CommitService.MIN_COMMIT_BUFFER_SIZE);
		if (socketOptions.getOutputBufferMaxSize() < CommitService.MIN_COMMIT_BUFFER_SIZE)
			socketOptions.setOutputBufferMaxSize(CommitService.MIN_COMMIT_BUFFER_SIZE);
		RegisterProtocols(service);
	}

	public void startAndWaitConnectionReady() throws Exception {
		service.start();
		service.getConfig().forEachConnector(Connector::WaitReady);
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

	public BTransactionState.Data query(String host, int port, long tid, int rpcTimeout) {
		var r = new Query();
		r.Argument.setTid(tid);
		r.SendForWait(connect(host, port, rpcTimeout), rpcTimeout).await();
		if (r.getResultCode() != 0)
			throw new RuntimeException("query state error=" + IModule.getErrorCode(r.getResultCode()));
		return r.Result;
	}

	public List<String> commit(String host, int port, BPrepareBatches.Data batches, int rpcTimeout) {
		var r = new Commit();
		r.Argument = batches;
		r.SendForWait(connect(host, port, rpcTimeout), rpcTimeout).await();
		if (r.getResultCode() == errorCode(eFenceRejected))
			throw new LeaseFence.FenceRejectedException(0L, -1, 0L, "dbh2 commit server rejected lease fence");
		if (r.getResultCode() == errorCode(ePreCommitConflict))
			throw new CommitRocks.PreCommitConflictException(
					new RuntimeException("dbh2 commit server pre-commit conflict"),
					r.Result.getStaleTables());
		if (r.getResultCode() != 0)
			throw new RuntimeException("commit error=" + IModule.getErrorCode(r.getResultCode()));
		return r.Result.getStaleTables();
	}
}
