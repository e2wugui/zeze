package Zeze.Dbh2;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Future;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;
import Zeze.Raft.ProxyAgent;
import Zeze.Util.TaskSpec;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.jspecify.annotations.Nullable;

/**
 * 共享桶 Raft 客户端连接池：被客户端 {@link Dbh2AgentManager} 与协调器 {@link CommitServer} 复用。
 * 热路径无锁查找、慢路径锁外建连与关连、周期回收超期闲置的旧桶代理。
 */
public final class BucketClientPool extends ReentrantLock {
	private static final Logger logger = LogManager.getLogger(BucketClientPool.class);
	private static final long IDLE_RECLAIM_PERIOD_MS = 60_000L;

	private final ProxyAgent proxyAgent;
	private final Dbh2Config dbh2Config;
	private final long idleTimeoutMs;
	private final Supplier<Set<String>> activeMainRaftsSupplier;
	private final ConcurrentHashMap<String, Dbh2Agent> agents = new ConcurrentHashMap<>();
	private final ConcurrentHashMap<String, Long> agentActiveTimes = new ConcurrentHashMap<>();
	private volatile @Nullable Future<?> idleReclaimTask;
	private volatile boolean stopped;

	public BucketClientPool(Dbh2Config dbh2Config, long idleTimeoutMs,
							Supplier<Set<String>> activeMainRaftsSupplier) {
		this.dbh2Config = dbh2Config;
		this.idleTimeoutMs = idleTimeoutMs;
		this.activeMainRaftsSupplier = activeMainRaftsSupplier;
		this.proxyAgent = new ProxyAgent(dbh2Config.getRpcTimeout());
	}

	public BucketClientPool(Dbh2Config dbh2Config, long idleTimeoutMs) {
		this(dbh2Config, idleTimeoutMs, Collections::emptySet);
	}

	public ProxyAgent getProxyAgent() {
		return proxyAgent;
	}

	public void start() throws Exception {
		proxyAgent.start();
	}

	public Dbh2Agent openBucket(String raftString) {
		if (stopped)
			throw new IllegalStateException("BucketClientPool stopped.");
		var agent = agents.get(raftString);
		if (agent != null
				&& agentActiveTimes.computeIfPresent(raftString, (__, ___) -> System.currentTimeMillis()) != null
				&& agents.get(raftString) == agent) {
			startIdleReclaim();
			return agent;
		}
		logger.info("openBucket: new Dbh2Agent");
		Dbh2Agent created;
		try {
			created = new Dbh2Agent(raftString, proxyAgent, dbh2Config);
		} catch (Exception e) {
			throw new RuntimeException(e);
		}
		Dbh2Agent winner = null;
		boolean needCloseCreated = false;
		lock();
		try {
			if (stopped) {
				needCloseCreated = true;
			} else {
				var existing = agents.putIfAbsent(raftString, created);
				if (existing != null) {
					winner = existing;
					needCloseCreated = true;
				} else {
					winner = created;
				}
				agentActiveTimes.put(raftString, System.currentTimeMillis());
			}
		} finally {
			unlock();
		}
		if (needCloseCreated) {
			try {
				created.close();
			} catch (Exception ex) {
				logger.warn("openBucket close loser/stopped agent fail", ex);
			}
			if (winner == null)
				throw new IllegalStateException("BucketClientPool stopped.");
		}
		startIdleReclaim();
		return winner;
	}

	private void startIdleReclaim() {
		if (null != idleReclaimTask)
			return;
		lock();
		try {
			if (null == idleReclaimTask && !stopped) {
				idleReclaimTask = TaskSpec.ofAction(this::reclaimIdleAgents)
						.name("BucketClientPool.IdleReclaim")
						.schedulePeriodNow(IDLE_RECLAIM_PERIOD_MS, IDLE_RECLAIM_PERIOD_MS);
			}
		} finally {
			unlock();
		}
	}

	private void reclaimIdleAgents() {
		if (!tryLock())
			return;
		var toClose = new ArrayList<Dbh2Agent>();
		try {
			if (stopped)
				return;
			var now = System.currentTimeMillis();
			var mainRafts = activeMainRaftsSupplier.get();
			for (var e : agents.entrySet()) {
				var raft = e.getKey();
				if (mainRafts.contains(raft))
					continue;
				var expired = new boolean[1];
				agentActiveTimes.compute(raft, (k, active) -> {
					if (active == null || now - active < idleTimeoutMs)
						return active;
					expired[0] = true;
					return null;
				});
				if (!expired[0])
					continue;
				var agent = agents.remove(raft);
				if (null != agent)
					toClose.add(agent);
			}
		} finally {
			unlock();
		}
		for (var agent : toClose) {
			try {
				agent.close();
			} catch (Exception ex) {
				logger.error("reclaim idle agent close fail", ex);
			}
		}
	}

	public void stop() throws Exception {
		boolean alreadyStopped;
		Future<?> reclaimTask;
		ArrayList<Dbh2Agent> snapshot;
		lock();
		try {
			alreadyStopped = stopped;
			stopped = true;
			reclaimTask = idleReclaimTask;
			idleReclaimTask = null;
			snapshot = new ArrayList<>(agents.values());
			agents.clear();
			agentActiveTimes.clear();
		} finally {
			unlock();
		}
		if (reclaimTask != null)
			reclaimTask.cancel(false);
		Exception first = null;
		if (!alreadyStopped) {
			try {
				proxyAgent.stop();
			} catch (Exception e) {
				first = e;
				logger.error("stop proxyAgent fail", e);
			}
		}
		for (var agent : snapshot) {
			try {
				agent.close();
			} catch (Exception e) {
				if (first == null)
					first = e;
				logger.error("stop Dbh2Agent fail", e);
			}
		}
		if (first != null)
			throw first;
	}
}
