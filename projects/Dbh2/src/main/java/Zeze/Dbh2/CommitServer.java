package Zeze.Dbh2;

import java.util.Collections;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.locks.ReentrantLock;
import Zeze.Config;
import Zeze.Dbh2.Master.MasterAgent;
import Zeze.Dbh2.Master.MasterTable;
import Zeze.Net.AsyncSocket;
import Zeze.Net.Connector;
import Zeze.Net.ServiceConf;
import Zeze.Util.AutoKey;
import Zeze.Util.KVNotNull;
import Zeze.Util.OutObject;
import Zeze.Util.ShutdownHook;
import Zeze.Util.Task;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.jspecify.annotations.Nullable;

/**
 * 独立多实例 Dbh2 2PC 协调器服务：
 * 每个实例以独立 {@code serverId} 持有自己的 {@link CommitRocks} 提交点存储与 {@link BucketClientPool}，
 * 通过共享 Master {@code AutoKey("Dbh2.TransactionId")} 分配全局唯一 tid，天然支持水平扩展多实例分担提交负载。
 */
public class CommitServer implements CommitRocks.CoordinatorHost, AutoCloseable {
	private static final Logger logger = LogManager.getLogger(CommitServer.class);
	private static final long IDLE_AGENT_TIMEOUT_MS = 30 * 60_000L;

	private record MasterConnection(String name, MasterAgent agent, AutoKey tids) {
		MasterAgent requireAgent(String masterName) {
			if (!name.equals(masterName))
				throw new IllegalStateException("CommitServer Master already bound to " + name + ", requested " + masterName);
			return agent;
		}
	}

	private final Dbh2Config dbh2Config = new Dbh2Config();
	private final BucketClientPool bucketPool;
	private final Commit commit;
	// 慢锁 masterInitLock 仅串行首次 Master 初始化；短锁 masterLock 仅保护 stopped/master/connectingAgent（绝不持锁做 I/O）
	private final ReentrantLock masterInitLock = new ReentrantLock();
	private final ReentrantLock masterLock = new ReentrantLock();
	private volatile @Nullable MasterConnection master;
	private @Nullable MasterAgent connectingAgent;
	private volatile boolean stopped;

	public CommitServer() throws Exception {
		this(null, -1);
	}

	public CommitServer(@Nullable Config config) throws Exception {
		this(config, -1);
	}

	public CommitServer(@Nullable Config config, int serverId) throws Exception {
		Task.tryInitThreadPool();
		if (config == null)
			config = Config.load();
		config.parseCustomize(dbh2Config);
		if (serverId != -1)
			config.setServerId(serverId);
		this.bucketPool = new BucketClientPool(dbh2Config, IDLE_AGENT_TIMEOUT_MS, Collections::emptySet, config);
		this.commit = new Commit(this, config);
		try {
			// 先启 ProxyAgent，再启 CommitService 监听与异步 redo
			bucketPool.start();
			commit.start();
			// 若配置中声明了 Zeze.Dbh2.Master.Agent，启动即自动连 Master 注册（支持方案 B 自动发现）
			var configuredMaster = extractConfiguredMasterName(config);
			if (configuredMaster != null)
				connectMaster(configuredMaster);
			ShutdownHook.add(this, this::close);
			logger.info("CommitServer started: serverId={} endpoint={} master={}",
					config.getServerId(), commit.commitServiceAcceptor(), configuredMaster);
		} catch (Throwable failure) {
			try {
				close();
			} catch (Throwable cleanup) {
				failure.addSuppressed(cleanup);
			}
			throw failure;
		}
	}

	@Override
	public Dbh2Config getDbh2Config() {
		return dbh2Config;
	}

	@Override
	public Dbh2Agent openBucket(String raftConfig) {
		return bucketPool.openBucket(raftConfig);
	}

	private static @Nullable String extractConfiguredMasterName(Config config) {
		var sc = config.getServiceConfMap().get(MasterAgent.eServiceName);
		if (sc == null)
			return null;
		var name = new String[1];
		sc.forEachConnector2(c -> {
			if (!c.getHostNameOrAddress().isBlank() && c.getPort() > 0)
				name[0] = c.getHostNameOrAddress() + "_" + c.getPort();
			return false;
		});
		return name[0];
	}

	/**
	 * 主动连接 Master 并注册自身端点（支持断线重连后自动重注册），供自动发现与 AutoKey 发号复用。
	 */
	public void connectMaster(String masterName) {
		ensureMasterConnection(masterName);
	}

	private MasterConnection ensureMasterConnection(String masterName) {
		if (stopped)
			throw new IllegalStateException("CommitServer stopped.");
		var conn = master;
		if (conn != null) {
			conn.requireAgent(masterName);
			return conn;
		}
		// 串行化首次 Master 建连但不持短锁 masterLock 做网络 I/O，确保并发 close() 毫秒级中断建连不挂死
		masterInitLock.lock();
		try {
			if (stopped)
				throw new IllegalStateException("CommitServer stopped.");
			conn = master;
			if (conn != null) {
				conn.requireAgent(masterName);
				return conn;
			}
			int separator = masterName.lastIndexOf('_');
			if (separator <= 0)
				throw new IllegalArgumentException("Invalid Dbh2 Master: " + masterName);
			var cfg = new Config();
			var sc = new ServiceConf();
			cfg.getServiceConfMap().put(MasterAgent.eServiceName, sc);
			var outConnector = new OutObject<Connector>();
			sc.tryGetOrAddConnector(masterName.substring(0, separator),
					Integer.parseInt(masterName.substring(separator + 1)), true, outConnector);
			var agentRef = new MasterAgent[1];
			var masterService = new MasterAgent.Service(cfg) {
				@Override
				protected void OnMasterConnected(AsyncSocket so) {
					var a = agentRef[0];
					if (a == null || stopped)
						return;
					var current = master;
					if (current != null && current.agent() != a)
						return;
					try {
						var ep = commit.commitServiceAcceptor();
						a.registerCommitServerAsync(so, ep.getKey(), ep.getValue(),
								CommitServer.this::isDraining,
								() -> !stopped && (master == null || master.agent() == a));
					} catch (Throwable ex) {
						logger.warn("CommitServer OnMasterConnected register fail", ex);
					}
				}
			};
			var newAgent = new MasterAgent(cfg, null, null, masterService);
			agentRef[0] = newAgent;
			try {
				masterLock.lock();
				try {
					if (stopped)
						throw new IllegalStateException("CommitServer stopped.");
					connectingAgent = newAgent;
					// 在短锁内异步启动连接（非阻塞），彻底消除 close() 先 stop 后 start 反向建连的窗口
					newAgent.getService().start();
				} finally {
					masterLock.unlock();
				}
				var connector = Objects.requireNonNull(outConnector.value);
				long deadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(5_000L);
				while (true) {
					if (stopped)
						throw new IllegalStateException("CommitServer stopped.");
					var ready = connector.TryGetReadySocket();
					if (ready != null && !ready.isClosed())
						break;
					long remainMs = TimeUnit.NANOSECONDS.toMillis(deadlineNanos - System.nanoTime());
					if (remainMs <= 0)
						throw new RuntimeException("CommitServer Master connect timeout: " + masterName);
					try {
						connector.GetReadySocket(Math.min(200L, remainMs));
						break;
					} catch (Throwable ex) {
						if (ex instanceof InterruptedException) {
							Thread.currentThread().interrupt();
							throw Task.forceThrow(ex);
						}
						if (stopped)
							throw new IllegalStateException("CommitServer stopped.", ex);
						if (!(ex instanceof TimeoutException))
							throw Task.forceThrow(ex);
					}
				}
			} catch (Throwable ex) {
				masterLock.lock();
				try {
					if (connectingAgent == newAgent)
						connectingAgent = null;
				} finally {
					masterLock.unlock();
				}
				try {
					newAgent.stop();
				} catch (Throwable cleanup) {
					ex.addSuppressed(cleanup);
				}
				throw Task.forceThrow(ex);
			}
			MasterConnection winning;
			boolean stopNew = false;
			masterLock.lock();
			try {
				if (connectingAgent == newAgent)
					connectingAgent = null;
				if (stopped) {
					stopNew = true;
					winning = null;
				} else {
					winning = new MasterConnection(masterName, newAgent, newAgent.getAutoKey("Dbh2.TransactionId"));
					master = winning;
				}
			} finally {
				masterLock.unlock();
			}
			if (stopNew) {
				newAgent.stop();
				throw new IllegalStateException("CommitServer stopped.");
			}
			// 首次建连后同步确认一次注册；若期间并发进入 draining 则补发一次 draining=true，
			// 任一步失败且连接仍存活时转交异步退避重试，避免 Master 长期滞留旧状态
			var ep = commit.commitServiceAcceptor();
			try {
				boolean sentDraining = isDraining();
				winning.agent().registerCommitServer(ep.getKey(), ep.getValue(), sentDraining);
				if (!sentDraining && isDraining() && !stopped)
					winning.agent().registerCommitServer(ep.getKey(), ep.getValue(), true);
			} catch (Throwable ex) {
				logger.warn("CommitServer initial registerCommitServer fail (falling back to async retry): {}", ex.getMessage());
				if (!stopped && master == winning) {
					var so = winning.agent().getService().GetSocket();
					if (so != null && !so.isClosed()) {
						winning.agent().registerCommitServerAsync(so, ep.getKey(), ep.getValue(),
								this::isDraining, () -> !stopped && master == winning);
					}
				}
			}
			return winning;
		} finally {
			masterInitLock.unlock();
		}
	}

	@Override
	public long nextTransactionId(String masterName) {
		return ensureMasterConnection(masterName).tids().next();
	}

	@Override
	public MasterTable.Data getMasterBuckets(String masterName, String database, String table) {
		return ensureMasterConnection(masterName).agent().getBuckets(database, table);
	}

	public KVNotNull<String, Integer> getAcceptorAddress() {
		return commit.commitServiceAcceptor();
	}

	public Commit getCommit() {
		return commit;
	}

	public @Nullable CommitRocks getRocks() {
		return commit.getRocks();
	}

	public boolean isDraining() {
		return commit.isDraining();
	}

	public int getInFlightCount() {
		var r = commit.getRocks();
		return r != null ? r.getInFlightCount() : 0;
	}

	public int countPendingCommits() throws org.rocksdb.RocksDBException {
		var r = commit.getRocks();
		return r != null ? r.countPendingCommits() : -1;
	}

	/**
	 * 为临时停机或重启排空本协调器。拒绝新 Commit 并返回 {@code eServerDraining}，
	 * 以便客户端改选其他实例。排空期间继续响应 {@code Resolve(tid)} 并加速重做。
	 *
	 * <p>即使本地排空成功，桶仍可能因 Abort 记录已过期或 Prepare 迟到而回查历史事务。
	 * 无论排空是否成功，重启时都必须使用原地址和对应的完整 CommitRocks 数据。
	 * 当前不支持协调器永久退役或更换地址。
	 *
	 * @return {@code true} 表示本协调器已无活跃提交请求和前台在途事务，且 {@code CommitIndex} 为空。
	 *         {@code false} 表示未完成排空或协调器已停止。
	 */
	public boolean drain(long timeoutMs) throws Exception {
		if (stopped)
			return false;
		commit.beginDrain();
		var r = commit.getRocks();
		if (r == null)
			return false;
		long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(Math.max(0L, timeoutMs));
		r.triggerFastRedoNow();
		// 异步带重试上报 Master 将自身标为 draining：既不同步阻塞 15s 击穿 drain 超时预算，也能在瞬态失败时自动补发
		var conn = master;
		if (conn != null) {
			var so = conn.agent().getService().GetSocket();
			if (so != null && !so.isClosed()) {
				try {
					var ep = commit.commitServiceAcceptor();
					conn.agent().registerCommitServerAsync(so, ep.getKey(), ep.getValue(),
							this::isDraining, () -> !stopped && master == conn);
				} catch (Throwable ex) {
					logger.warn("CommitServer drain notify Master fail: {}", ex.getMessage());
				}
			}
		}
		while (true) {
			if (stopped)
				return false;
			int active = commit.getActiveCommitCount();
			int inFlight = r.getInFlightCount();
			int pending = r.countPendingCommits(1);
			if (pending < 0 || stopped)
				return false;
			if (active == 0 && inFlight == 0 && pending == 0) {
				logger.info("CommitServer drained cleanly.");
				return true;
			}
			if ((deadline - System.nanoTime()) <= 0) {
				logger.warn("CommitServer drain timeout ({}ms): remaining active={} inFlight={} hasPending={}",
						timeoutMs, active, inFlight, pending > 0);
				return false;
			}
			//noinspection BusyWait
			Thread.sleep(50);
		}
	}

	@Override
	public void close() throws Exception {
		// 立即进入 draining 拒收新提交，避免短锁前后窗口接入新事务
		commit.beginDrain();
		MasterConnection conn;
		MasterAgent connecting;
		masterLock.lock();
		try {
			if (stopped)
				return;
			stopped = true;
			conn = master;
			master = null;
			connecting = connectingAgent;
			connectingAgent = null;
		} finally {
			masterLock.unlock();
		}
		ShutdownHook.remove(this);
		Exception first = null;
		if (connecting != null) {
			try {
				// 立即中止在途 startAndWaitConnectionReady，毫秒级唤醒并发建连线程
				connecting.stop();
			} catch (Exception e) {
				first = e;
				logger.error("CommitServer stop connecting masterAgent fail", e);
			}
		}
		try {
			commit.stop();
		} catch (Exception e) {
			if (first == null)
				first = e;
			logger.error("CommitServer stop commit fail", e);
		}
		if (conn != null) {
			try {
				conn.agent().stop();
			} catch (Exception e) {
				if (first == null)
					first = e;
				logger.error("CommitServer stop masterAgent fail", e);
			}
		}
		try {
			bucketPool.stop();
		} catch (Exception e) {
			if (first == null)
				first = e;
			logger.error("CommitServer stop bucketPool fail", e);
		}
		if (first != null)
			throw first;
	}

	public static void main(String[] args) throws Exception {
		var config = args.length > 0 ? Config.load(args[0]) : null;
		try (var server = new CommitServer(config)) {
			var serviceConf = server.getCommit().getService().getConfig();
			serviceConf.forEachAcceptor2(a -> {
				if (a.getPort() == 0) {
					logger.warn("CommitServer started with dynamic Port=0 (bound={}); configure a fixed port in production so bucket Resolve(tid) can reconnect after restart.",
							server.getAcceptorAddress());
				}
				return false;
			});
			ShutdownHook.add(server, () -> {
				try {
					server.drain(30_000L);
				} finally {
					server.close();
				}
			});
			synchronized (Thread.currentThread()) {
				Thread.currentThread().wait();
			}
		}
	}
}
