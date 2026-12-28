package Zeze.Dbh2;

import java.util.concurrent.locks.ReentrantLock;
import Zeze.Config;
import Zeze.Dbh2.Master.MasterAgent;
import Zeze.Net.ServiceConf;
import Zeze.Util.AutoKey;
import Zeze.Util.KVNotNull;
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
	private final ReentrantLock masterLock = new ReentrantLock();
	private volatile @Nullable MasterConnection master;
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
		this.bucketPool = new BucketClientPool(dbh2Config, IDLE_AGENT_TIMEOUT_MS);
		this.commit = new Commit(this, config);
		try {
			// 先启 ProxyAgent，再启 CommitService 监听与异步 redo
			bucketPool.start();
			commit.start();
			ShutdownHook.add(this, this::close);
			logger.info("CommitServer started: serverId={} endpoint={}",
					config.getServerId(), commit.commitServiceAcceptor());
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

	@Override
	public long nextTransactionId(String masterName) {
		if (stopped)
			throw new IllegalStateException("CommitServer stopped.");
		var conn = master;
		if (conn != null) {
			conn.requireAgent(masterName);
			return conn.tids().next();
		}
		int separator = masterName.lastIndexOf('_');
		if (separator <= 0)
			throw new IllegalArgumentException("Invalid Dbh2 Master: " + masterName);
		var cfg = new Config();
		var sc = new ServiceConf();
		cfg.getServiceConfMap().put(MasterAgent.eServiceName, sc);
		sc.tryGetOrAddConnector(masterName.substring(0, separator),
				Integer.parseInt(masterName.substring(separator + 1)), true, null);
		var newAgent = new MasterAgent(cfg);
		newAgent.startAndWaitConnectionReady();
		masterLock.lock();
		try {
			if (stopped) {
				newAgent.stop();
				throw new IllegalStateException("CommitServer stopped.");
			}
			conn = master;
			if (conn != null) {
				newAgent.stop();
				conn.requireAgent(masterName);
				return conn.tids().next();
			}
			conn = new MasterConnection(masterName, newAgent, newAgent.getAutoKey("Dbh2.TransactionId"));
			master = conn;
		} finally {
			masterLock.unlock();
		}
		return conn.tids().next();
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

	@Override
	public void close() throws Exception {
		MasterConnection conn;
		masterLock.lock();
		try {
			if (stopped)
				return;
			stopped = true;
			conn = master;
			master = null;
		} finally {
			masterLock.unlock();
		}
		ShutdownHook.remove(this);
		Exception first = null;
		try {
			commit.stop();
		} catch (Exception e) {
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
			synchronized (Thread.currentThread()) {
				Thread.currentThread().wait();
			}
		}
	}
}
