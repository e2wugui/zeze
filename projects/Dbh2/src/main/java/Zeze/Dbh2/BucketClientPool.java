package Zeze.Dbh2;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Future;
import java.util.concurrent.locks.ReentrantLock;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.function.Supplier;
import Zeze.Config;
import Zeze.Raft.ProxyAgent;
import Zeze.Util.TaskSpec;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.jspecify.annotations.Nullable;

/**
 * 共享桶 Raft 客户端连接池：被客户端 {@link Dbh2AgentManager} 与协调器 {@link CommitServer} 复用。
 * 热路径无锁查找、慢路径按桶单飞建连/回收（严守 ProxyAgent 节点唯一约束）、停机读写锁排空防停后泄漏。
 */
public final class BucketClientPool extends ReentrantLock {
	private static final Logger logger = LogManager.getLogger(BucketClientPool.class);
	private static final long IDLE_RECLAIM_PERIOD_MS = 60_000L;

	private static final class RefLock {
		final ReentrantLock lock = new ReentrantLock();
		int refs;
	}

	private final ProxyAgent proxyAgent;
	private final Dbh2Config dbh2Config;
	private final long idleTimeoutMs;
	private final Supplier<Set<String>> activeMainRaftsSupplier;
	private final ConcurrentHashMap<String, Dbh2Agent> agents = new ConcurrentHashMap<>();
	private final ConcurrentHashMap<String, Long> agentActiveTimes = new ConcurrentHashMap<>();
	private final ConcurrentHashMap<String, RefLock> keyLocks = new ConcurrentHashMap<>();
	// 锁序：stopRwLock -> keyLock -> this (pool mutex)，严格无环
	private final ReentrantReadWriteLock stopRwLock = new ReentrantReadWriteLock();
	private volatile @Nullable Future<?> idleReclaimTask;
	private volatile boolean stopped;

	public BucketClientPool(Dbh2Config dbh2Config, long idleTimeoutMs,
							Supplier<Set<String>> activeMainRaftsSupplier) {
		this(dbh2Config, idleTimeoutMs, activeMainRaftsSupplier, null);
	}

	BucketClientPool(Dbh2Config dbh2Config, long idleTimeoutMs,
					 Supplier<Set<String>> activeMainRaftsSupplier, @Nullable Config config) {
		this.dbh2Config = dbh2Config;
		this.idleTimeoutMs = idleTimeoutMs;
		this.activeMainRaftsSupplier = activeMainRaftsSupplier;
		this.proxyAgent = new ProxyAgent(dbh2Config.getRpcTimeout(), config);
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

	private RefLock acquireKeyLock(String key) {
		return keyLocks.compute(key, (__, prev) -> {
			var rl = prev != null ? prev : new RefLock();
			rl.refs++;
			return rl;
		});
	}

	private void releaseKeyLock(String key, RefLock target) {
		keyLocks.computeIfPresent(key, (__, cur) -> {
			if (cur != target)
				return cur;
			return --cur.refs <= 0 ? null : cur;
		});
	}

	public Dbh2Agent openBucket(String raftString) {
		if (stopped)
			throw new IllegalStateException("BucketClientPool stopped.");
		var agent = agents.get(raftString);
		if (agent != null) {
			agentActiveTimes.compute(raftString, (k, prev) -> agents.get(k) == agent ? System.currentTimeMillis() : prev);
			if (agents.get(raftString) == agent) {
				startIdleReclaim();
				return agent;
			}
		}
		stopRwLock.readLock().lock();
		try {
			if (stopped)
				throw new IllegalStateException("BucketClientPool stopped.");
			var keyLock = acquireKeyLock(raftString);
			try {
				keyLock.lock.lock();
				try {
					if (stopped)
						throw new IllegalStateException("BucketClientPool stopped.");
					var existing = agents.get(raftString);
					if (existing != null) {
						agentActiveTimes.put(raftString, System.currentTimeMillis());
						startIdleReclaim();
						return existing;
					}
					logger.info("openBucket: new Dbh2Agent");
					Dbh2Agent created;
					try {
						created = new Dbh2Agent(raftString, proxyAgent, dbh2Config);
					} catch (Exception e) {
						throw new RuntimeException(e);
					}
					lock();
					try {
						if (stopped) {
							try {
								created.close();
							} catch (Exception ex) {
								logger.warn("openBucket close stopped agent fail", ex);
							}
							throw new IllegalStateException("BucketClientPool stopped.");
						}
						agents.put(raftString, created);
						agentActiveTimes.put(raftString, System.currentTimeMillis());
					} finally {
						unlock();
					}
					startIdleReclaim();
					return created;
				} finally {
					keyLock.lock.unlock();
				}
			} finally {
				releaseKeyLock(raftString, keyLock);
			}
		} finally {
			stopRwLock.readLock().unlock();
		}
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
		if (stopped || !stopRwLock.readLock().tryLock())
			return;
		try {
			if (!tryLock())
				return;
			ArrayList<String> candidates = null;
			try {
				if (stopped)
					return;
				var now = System.currentTimeMillis();
				Set<String> mainRafts = null;
				for (var e : agents.entrySet()) {
					var raft = e.getKey();
					var active = agentActiveTimes.get(raft);
					if (active == null || now - active < idleTimeoutMs)
						continue;
					if (mainRafts == null)
						mainRafts = activeMainRaftsSupplier.get();
					if (mainRafts.contains(raft))
						continue;
					if (candidates == null)
						candidates = new ArrayList<>();
					candidates.add(raft);
				}
			} finally {
				unlock();
			}
			if (candidates == null)
				return;
			for (var raft : candidates) {
				if (stopped)
					return;
				var keyLock = acquireKeyLock(raft);
				try {
					if (!keyLock.lock.tryLock())
						continue;
					try {
						if (stopped || activeMainRaftsSupplier.get().contains(raft))
							continue;
						var removed = new Dbh2Agent[1];
						agentActiveTimes.compute(raft, (k, active) -> {
							if (active == null || System.currentTimeMillis() - active < idleTimeoutMs)
								return active;
							removed[0] = agents.remove(k);
							return null;
						});
						if (null != removed[0]) {
							// 在持 keyLock 内同步完成 close()（含 proxyAgent.removeAgent），
							// 严防同桶并发 openBucket 在 removeAgent 前抢先 addAgent 触发 duplicate agent node
							try {
								removed[0].close();
							} catch (Exception ex) {
								logger.error("reclaim idle agent close fail", ex);
							}
						}
					} finally {
						keyLock.lock.unlock();
					}
				} finally {
					releaseKeyLock(raft, keyLock);
				}
			}
		} finally {
			stopRwLock.readLock().unlock();
		}
	}

	public void stop() throws Exception {
		boolean alreadyStopped;
		Future<?> reclaimTask;
		lock();
		try {
			alreadyStopped = stopped;
			stopped = true;
			reclaimTask = idleReclaimTask;
			idleReclaimTask = null;
		} finally {
			unlock();
		}
		if (reclaimTask != null)
			reclaimTask.cancel(false);
		stopRwLock.writeLock().lock();
		try {
			ArrayList<Dbh2Agent> snapshot;
			lock();
			try {
				snapshot = new ArrayList<>(agents.values());
				agents.clear();
				agentActiveTimes.clear();
			} finally {
				unlock();
			}
			Exception first = null;
			// 先逐个关闭 Dbh2Agent（停止 resendTask 并从 proxyAgent 摘除），最后再停 proxyAgent，
			// 杜绝窗口内 Agent.resendTask 重启已停 proxyAgent 的 autoReconnect 连接器引发无限僵尸重连
			for (var agent : snapshot) {
				try {
					agent.close();
				} catch (Exception e) {
					if (first == null)
						first = e;
					logger.error("stop Dbh2Agent fail", e);
				}
			}
			if (!alreadyStopped) {
				try {
					proxyAgent.stop();
				} catch (Exception e) {
					if (first == null)
						first = e;
					logger.error("stop proxyAgent fail", e);
				}
			}
			if (first != null)
				throw first;
		} finally {
			stopRwLock.writeLock().unlock();
		}
	}
}
