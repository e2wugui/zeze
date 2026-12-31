package Zeze.Dbh2;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.ReentrantLock;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import Zeze.Builtin.Dbh2.Master.BDbh2Config;
import Zeze.Builtin.Dbh2.Master.CreateBucket;
import Zeze.Builtin.Dbh2.Master.DestroyBucket;
import Zeze.Config;
import Zeze.Dbh2.Master.MasterAgent;
import Zeze.Net.AsyncSocket;
import Zeze.Raft.LogSequence;
import Zeze.Raft.ProxyServer;
import Zeze.Raft.RaftConfig;
import Zeze.Util.AtomicOutputFile;
import Zeze.Util.DaemonTimer;
import Zeze.Util.KVNotNull;
import Zeze.Util.RocksDatabase;
import Zeze.Util.ShutdownHook;
import Zeze.Util.Task;
import Zeze.Util.TaskOneByOneByKey;
import Zeze.Util.TaskSpec;
import Zeze.Util.ZezeCounter;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.apache.logging.log4j.core.LoggerContext;
import org.jspecify.annotations.Nullable;
import org.rocksdb.RocksDBException;
import static Zeze.Util.Args.requireInt;

/**
 * Dbh2 管理器：管理单机上多个桶（Raft 节点）的启停、注册与负载调度。
 */
public class Dbh2Manager {
	private static final Logger logger = LogManager.getLogger(Dbh2Manager.class);

	private final Service masterService;
	private final MasterAgent masterAgent;
	private final ProxyServer proxyServer;

	static {
		var level = Level.toLevel(System.getProperty("logLevel"), Level.INFO);
		((LoggerContext)LogManager.getContext(false)).getConfiguration().getRootLogger().setLevel(level);
	}

	private final DaemonTimer loadMonitorTimer = new DaemonTimer("Dbh2Manager.loadMonitor", 120_000, this::loadMonitor);
	private final Dbh2Config dbh2Config = new Dbh2Config();

	private final String home;
	private final @Nullable String configXml;
	private final RocksDatabase database;

	private static final class RefLock extends ReentrantLock {
		int refs;
	}

	private final ConcurrentHashMap<String, Dbh2> dbh2s = new ConcurrentHashMap<>();
	private final ReentrantReadWriteLock lifecycleLock = new ReentrantReadWriteLock();
	// 统一按 raftName 加引用计数锁（与 proxyServer、bucketDir、共享库列族归属一致，归零自动移除零泄漏）
	private final ConcurrentHashMap<String, RefLock> bucketOpLocks = new ConcurrentHashMap<>();
	// Raft 名由 Master 单调分配。旧连接上已排队的创建只可能在本进程内迟到。
	private final Set<String> destroyedRafts = ConcurrentHashMap.newKeySet();
	// close 失败后实例已摘账，dropTable 失败后列族也可能已从缓存移除。
	// 此时空查不能证明已回收，等 Manager 重启重新打开共享库后再由 Master 重试。
	private final Set<String> uncertainCleanupRafts = ConcurrentHashMap.newKeySet();
	private final ConcurrentHashMap<String, Long> deadBucketFirstSeenNanos = new ConcurrentHashMap<>();
	private final AtomicBoolean dbClosed = new AtomicBoolean();
	private volatile boolean started;
	private volatile boolean stopped;

	private final TaskOneByOneByKey taskOneByOne = new TaskOneByOneByKey();

	private RefLock acquireBucketOpLock(String raftName) {
		var lock = bucketOpLocks.compute(raftName, (k, existing) -> {
			var rl = existing != null ? existing : new RefLock();
			rl.refs++;
			return rl;
		});
		lock.lock();
		return lock;
	}

	private void releaseBucketOpLock(String raftName, RefLock lock) {
		lock.unlock();
		bucketOpLocks.computeIfPresent(raftName, (k, rl) -> --rl.refs == 0 ? null : rl);
	}

	private boolean hasLiveBucketWithRaftName(String raftName) {
		for (var existing : dbh2s.values()) {
			if (raftName.equals(existing.getRaft().getName()))
				return true;
		}
		return false;
	}

	static int parsePortId(String raftName) {
		int idx = raftName.lastIndexOf('_');
		if (idx < 0 || idx + 1 >= raftName.length())
			throw new IllegalArgumentException("Invalid raftName (missing _port): " + raftName);
		return Integer.parseInt(raftName.substring(idx + 1));
	}

	private @Nullable Config loadDbh2Config() {
		return configXml != null ? Config.load(configXml) : null;
	}

	private Dbh2 openAndRegisterBucket(RaftConfig raftConfig) {
		var dbh2 = new Dbh2(this, Objects.requireNonNull(raftConfig.getName()),
				database, raftConfig, loadDbh2Config(), taskOneByOne);
		try {
			proxyServer.addRaft(dbh2.getRaft());
		} catch (Throwable ex) {
			try {
				dbh2.close();
			} catch (Throwable cleanup) {
				uncertainCleanupRafts.add(Objects.requireNonNull(raftConfig.getName()));
				ex.addSuppressed(cleanup);
			}
			throw ex;
		}
		return dbh2;
	}

	public MasterAgent getMasterAgent() {
		return masterAgent;
	}

	public Dbh2Config getDbh2Config() {
		return dbh2Config;
	}

	public TaskOneByOneByKey getTaskOneByOne() {
		return taskOneByOne;
	}

	private void createBucket(String databaseName, String tableName, String raftConfigStr) throws IOException {
		logger.info("CreateBucket: db={}, table={}", databaseName, tableName);
		var raftConfig = RaftConfig.loadFromString(raftConfigStr);
		var raftName = Objects.requireNonNull(raftConfig.getName());
		var portId = parsePortId(raftName);
		var sortedNames = raftConfig.getSortedNames();
		var bucketDir = Path.of(home, databaseName, tableName, String.valueOf(portId));
		var dbHome = new File(bucketDir.toFile(), raftName.replace(':', '_'));

		lifecycleLock.readLock().lock();
		try {
			if (stopped)
				throw new IllegalStateException("Dbh2Manager stopped.");
			var opLock = acquireBucketOpLock(raftName);
			try {
				if (stopped)
					throw new IllegalStateException("Dbh2Manager stopped.");
				requireCleanupCertain(raftName);
				if (destroyedRafts.contains(raftName))
					throw new IOException("bucket already destroyed: " + raftName);
				if (dbh2s.containsKey(sortedNames))
					return;
				if (hasLiveBucketWithRaftName(raftName))
					throw new IllegalStateException("duplicate raftName already active: " + raftName);
				//noinspection ResultOfMethodCallIgnored
				dbHome.mkdirs();
				raftConfig.setDbHome(dbHome.toString());
				var file = new File(raftConfig.getDbHome(), "raft.xml");
				AtomicOutputFile.writeAtomically(file.toPath(), raftConfigStr.getBytes(StandardCharsets.UTF_8));
				Dbh2 dbh2;
				try {
					dbh2 = openAndRegisterBucket(raftConfig);
				} catch (Throwable ex) {
					try {
						dropOrphanRaftTables(raftName);
						LogSequence.deletedDirectoryAndCheck(bucketDir.toFile());
					} catch (Throwable cleanup) {
						ex.addSuppressed(cleanup);
					}
					throw ex;
				}
				dbh2s.put(sortedNames, dbh2);
				logger.info("CreateBucket: add raftName = '{}'", dbh2.getRaft().getName());
			} finally {
				releaseBucketOpLock(raftName, opLock);
			}
		} finally {
			lifecycleLock.readLock().unlock();
		}
	}

	private void reportBucketCountQuietly() {
		if (stopped)
			return;
		TaskSpec.ofAction(() -> {
			if (stopped)
				return;
			try {
				masterAgent.reportBucketCount(dbh2s.size());
			} catch (Exception ex) {
				logger.warn("reportBucketCount fail: {}", ex.getMessage());
			}
		}).name("Dbh2Manager.ReportBucketCount").submitNow();
	}

	protected long ProcessCreateBucketRequest(CreateBucket r) throws Exception {
		createBucket(r.Argument.getDatabaseName(), r.Argument.getTableName(), r.Argument.getRaftConfig());
		r.SendResult();
		reportBucketCountQuietly();
		return 0;
	}

	void destroyBucket(String databaseName, String tableName, String raftConfigStr) throws IOException {
		var raftConfig = RaftConfig.loadFromString(raftConfigStr);
		var raftName = Objects.requireNonNull(raftConfig.getName());
		var portId = parsePortId(raftName);
		var sortedNames = raftConfig.getSortedNames();
		var bucketDir = Path.of(home, databaseName, tableName, String.valueOf(portId));
		logger.info("DestroyBucket: db={}, table={}, raftName='{}'", databaseName, tableName, raftName);
		lifecycleLock.readLock().lock();
		try {
			if (stopped)
				throw new IllegalStateException("Dbh2Manager stopped.");
			var opLock = acquireBucketOpLock(raftName);
			try {
				if (stopped)
					throw new IllegalStateException("Dbh2Manager stopped.");
				requireCleanupCertain(raftName);
				destroyedRafts.add(raftName);
				deadBucketFirstSeenNanos.remove(sortedNames);
				var dbh2 = dbh2s.remove(sortedNames);
				if (dbh2 != null)
					closeForCleanup(raftName, dbh2);
				dropOrphanRaftTables(raftName);
				LogSequence.deletedDirectoryAndCheck(bucketDir.toFile());
			} finally {
				releaseBucketOpLock(raftName, opLock);
			}
		} finally {
			lifecycleLock.readLock().unlock();
		}
	}

	private void requireCleanupCertain(String raftName) throws IOException {
		if (uncertainCleanupRafts.contains(raftName))
			throw new IOException("raft cleanup uncertain until Manager restart: " + raftName);
	}

	private void closeForCleanup(String raftName, Dbh2 target) {
		try {
			proxyServer.removeRaft(target.getRaft());
			target.close();
		} catch (Throwable ex) {
			uncertainCleanupRafts.add(raftName);
			throw ex;
		}
	}

	private void dropOrphanRaftTables(String raftName) throws IOException {
		requireCleanupCertain(raftName);
		if (hasLiveBucketWithRaftName(raftName))
			throw new IOException("raft still active: " + raftName);
		var raftsTable = raftName + ".rafts";
		var logsTable = raftName + ".logs";
		var uniquePrefix = raftName + ".unique.";
		var toDrop = new ArrayList<String>();
		for (var name : database.getTableMap().keySet()) {
			if (name.equals(raftsTable) || name.equals(logsTable) || name.startsWith(uniquePrefix))
				toDrop.add(name);
		}
		for (var name : toDrop) {
			try {
				database.dropTable(name);
			} catch (Throwable ex) {
				uncertainCleanupRafts.add(raftName);
				if (ex instanceof Error error)
					throw error;
				throw new IOException("drop raft table failed: " + name, ex);
			}
		}
	}

	protected long ProcessDestroyBucketRequest(DestroyBucket r) throws Exception {
		destroyBucket(r.Argument.getDatabaseName(), r.Argument.getTableName(), r.Argument.getRaftConfig());
		r.SendResult();
		reportBucketCountQuietly();
		return 0;
	}

	public static class Service extends MasterAgent.Service {
		private final @Nullable ProxyServer proxyServer;
		private volatile @Nullable Dbh2Manager manager;

		public Service(Config config) {
			super(config);
			proxyServer = null;
		}

		public Service(Config config, ProxyServer proxyServer) {
			super(config);
			this.proxyServer = proxyServer;
		}

		public void setManager(Dbh2Manager manager) {
			this.manager = manager;
		}

		@Override
		protected void OnMasterConnected(AsyncSocket so) {
			var m = manager;
			if (null == m || !m.started || m.stopped)
				return;
			if (m.reregisterQueued.compareAndSet(false, true)) {
				try {
					TaskSpec.ofAction(() -> {
						m.reregisterQueued.set(false);
						m.reRegister();
					}).name("Dbh2Manager.reRegister").submitNow();
				} catch (Throwable ex) {
					m.reregisterQueued.set(false);
					logger.warn("Dbh2Manager schedule reRegister fail", ex);
				}
			}
		}

		@Override
		public void OnSocketClose(AsyncSocket so, @Nullable Throwable e) throws Exception {
			super.OnSocketClose(so, e);
			var m = manager;
			if (null != m)
				m.onMasterSocketClosed(so);
		}

		public KVNotNull<String, Integer> getAcceptorAddress() {
			return null != proxyServer
					? proxyServer.getOneAcceptorAddress()
					: getOneAcceptorAddress();
		}
	}

	public Dbh2Manager(String home, String configXml) throws RocksDBException {
		this.home = home;
		this.configXml = configXml;
		var config = Config.load(configXml);
		config.parseCustomize(this.dbh2Config);
		proxyServer = createProxyServer(config, dbh2Config.getRpcTimeout());
		masterService = new Service(config, proxyServer);
		masterService.setManager(this);
		masterAgent = new MasterAgent(config, this::ProcessCreateBucketRequest, this::ProcessDestroyBucketRequest, masterService);
		database = new RocksDatabase(Paths.get(home, "db").toString());
	}

	static ProxyServer createProxyServer(Config config, int rpcTimeout) {
		var server = new ProxyServer(config, rpcTimeout);
		// 多个桶共用一个代理连接，避免连续的 Prepare 响应等待前一个小包的 ACK。
		server.enableNoDelayByDefault(config);
		return server;
	}

	private static void listRaftXmlFiles(File dir, ArrayList<File> out) {
		var listFile = dir.listFiles();
		if (null == listFile)
			return;
		for (var file : listFile) {
			if (file.isDirectory())
				listRaftXmlFiles(file, out);
			else if (file.isFile() && file.getName().equals("raft.xml"))
				out.add(file);
		}
	}

	public void start() throws Exception {
		ShutdownHook.add(this, this::stop);
		try {
			var raftXmlFiles = new ArrayList<File>();
			listRaftXmlFiles(new File(home), raftXmlFiles);
			logger.info("loading {} raftXmlFiles from '{}'", raftXmlFiles.size(), home);
			raftXmlFiles.parallelStream().forEach((raftXml) -> {
				try {
					var bytes = java.nio.file.Files.readAllBytes(raftXml.toPath());
					var raftStr = new String(bytes, StandardCharsets.UTF_8);
					var raftConfig = RaftConfig.loadFromString(raftStr);
					raftConfig.setDbHome(raftXml.getParent());
					var raftName = Objects.requireNonNull(raftConfig.getName());
					var sortedNames = raftConfig.getSortedNames();
					lifecycleLock.readLock().lock();
					try {
						if (stopped)
							throw new IllegalStateException("Dbh2Manager stopped.");
						var opLock = acquireBucketOpLock(raftName);
						try {
							if (stopped)
								throw new IllegalStateException("Dbh2Manager stopped.");
							if (!dbh2s.containsKey(sortedNames)) {
								var dbh2 = openAndRegisterBucket(raftConfig);
								dbh2s.put(sortedNames, dbh2);
								logger.info("start: add raftName = '{}'", dbh2.getRaft().getName());
							}
						} finally {
							releaseBucketOpLock(raftName, opLock);
						}
					} finally {
						lifecycleLock.readLock().unlock();
					}
				} catch (IOException ex) {
					throw new RuntimeException(ex);
				}
			});
			if (stopped)
				throw new IllegalStateException("Dbh2Manager stopped.");
			// 先启 ProxyServer 监听 Raft 端口，再连接 Master 注册，避免对外暴露未就绪端口
			proxyServer.start();
			if (stopped)
				throw new IllegalStateException("Dbh2Manager stopped.");
			masterAgent.startAndWaitConnectionReady();
			if (stopped)
				throw new IllegalStateException("Dbh2Manager stopped.");
			registerToMaster();
			if (stopped)
				throw new IllegalStateException("Dbh2Manager stopped.");
			started = true;
			// 若首次 registerToMaster 与 started=true 之间发生闪断（OnSocketClose 置 false），立即补偿重注册
			if (!masterRegisterReady && !stopped)
				reRegister();
			if (stopped)
				throw new IllegalStateException("Dbh2Manager stopped.");
			loadMonitorTimer.start();
			// Dekker 后置复核：stop() 先写 stopped=true 再停 timer，此处先启 timer 再检 stopped，杜绝尾部窗口泄漏定时任务
			if (stopped)
				throw new IllegalStateException("Dbh2Manager stopped.");
		} catch (Throwable ex) {
			try {
				stop();
			} catch (Throwable cleanup) {
				ex.addSuppressed(cleanup);
			}
			throw Task.forceThrow(ex);
		}
	}

	private final ReentrantLock registerStateLock = new ReentrantLock();
	private final AtomicBoolean reregisterQueued = new AtomicBoolean();
	private volatile @Nullable AsyncSocket registeredMasterSocket;
	private volatile boolean masterRegisterReady = false;

	void onMasterSocketClosed(@Nullable AsyncSocket so) {
		registerStateLock.lock();
		try {
			// 仅复位对应已注册连接（或强制复位 so==null），避免旧连接延迟关闭事件误清健康新连接的就绪态
			if (so == null || registeredMasterSocket == null || registeredMasterSocket == so) {
				registeredMasterSocket = null;
				masterRegisterReady = false;
			}
		} finally {
			registerStateLock.unlock();
		}
	}

	private synchronized void registerToMaster() throws Exception {
		if (stopped)
			return;
		boolean hasConnector = masterAgent.getService().getConfig().connectorCount() > 0;
		var regSocket = masterAgent.getService().GetSocket();
		if (hasConnector && (regSocket == null || regSocket.isClosed()))
			throw new IllegalStateException("master socket not connected");
		registerStateLock.lock();
		try {
			// 已在当前活跃连接上完成就绪则直接短路，避免抖动重连或与 loadMonitor 并发重复重置 Master ready=false
			if (masterRegisterReady && regSocket != null && regSocket == registeredMasterSocket && !regSocket.isClosed())
				return;
			registeredMasterSocket = null;
			masterRegisterReady = false;
		} finally {
			registerStateLock.unlock();
		}
		var acceptorAddress = masterService.getAcceptorAddress();
		int registeredCount = dbh2s.size();
		var dbh2sAtMaster = regSocket != null
				? masterAgent.register(regSocket, acceptorAddress.getKey(), acceptorAddress.getValue(), registeredCount)
				: masterAgent.register(acceptorAddress.getKey(), acceptorAddress.getValue(), registeredCount);
		var dbh2sAtMasterMiss = new HashMap<String, BDbh2Config.Data>();
		for (var dbh2 : dbh2sAtMaster.getDbh2Configs()) {
			var sortedNames = RaftConfig.loadFromString(dbh2.getRaftConfig()).getSortedNames();
			if (!dbh2s.containsKey(sortedNames))
				dbh2sAtMasterMiss.put(dbh2.getRaftConfig(), dbh2);
		}
		for (var dbh2 : dbh2sAtMasterMiss.values())
			createBucket(dbh2.getDatabase(), dbh2.getTable(), dbh2.getRaftConfig());
		// 补建和并发创建都可能改变注册时的桶数，必须在同一连接确认数量后再就绪。
		int currentCount = dbh2s.size();
		if (currentCount != registeredCount) {
			if (regSocket != null)
				masterAgent.reportBucketCount(regSocket, currentCount);
			else
				masterAgent.reportBucketCount(currentCount);
		}
		if (regSocket != null)
			masterAgent.setDbh2Ready(regSocket);
		else
			masterAgent.setDbh2Ready();
		// 仅在完成注册的同一条 Master 连接仍存活（或纯测试桩无 Connector）时置就绪，
		// 杜绝生产环境 regSocket==null 短路绕过存活校验导致假就绪
		registerStateLock.lock();
		try {
			if (!stopped && (!hasConnector || (regSocket != null && !regSocket.isClosed()
					&& regSocket == masterAgent.getService().GetSocket()))) {
				registeredMasterSocket = regSocket;
				masterRegisterReady = true;
			}
		} finally {
			registerStateLock.unlock();
		}
	}

	void reRegister() {
		if (stopped)
			return;
		try {
			registerToMaster();
		} catch (Exception e) {
			logger.error("re-register to master failed, wait for next reconnect or loadMonitor retry", e);
		}
	}

	private boolean isCurrentLoadRegistration(@Nullable AsyncSocket socket) {
		return !stopped && masterRegisterReady && registeredMasterSocket == socket
				&& (socket != null ? !socket.isClosed() : masterAgent.getService().getConfig().connectorCount() == 0)
				&& masterAgent.getService().GetSocket() == socket;
	}

	private void loadMonitor() throws Exception {
		if (stopped)
			return;
		if (!masterRegisterReady) {
			reRegister();
			if (!masterRegisterReady || stopped)
				return;
		}
		var reportSocket = registeredMasterSocket;
		if (!isCurrentLoadRegistration(reportSocket))
			return;
		var loadManager = 0.0;
		boolean loadComplete = true;
		var willSplit = new ArrayList<Dbh2>();
		var deadToReclaim = new ArrayList<KVNotNull<String, Dbh2>>();
		Dbh2 maxLoadDbh2 = null;
		double maxLoad = 0.0;
		var hasMigrating = false;
		long nowNanos = System.nanoTime();
		// 30 分钟宽限期：既可安全回收 Move 后的 DEAD 源桶，又避免常规重启的慢 Follower 尚未同步 LogFinalizeMigration 就沦为僵尸
		long deadGraceNanos = TimeUnit.MILLISECONDS.toNanos(Math.max(dbh2Config.getBucketMaxTime(), 30 * 60_000L));
		for (var entry : dbh2s.entrySet()) {
			var sortedNames = entry.getKey();
			var dbh2 = entry.getValue();
			try {
				var sm = dbh2.getStateMachine();
				var bucket = sm.getBucket();
				if (null == bucket) {
					loadComplete = false;
					continue;
				}
				var state = bucket.getState();
				if (state == Bucket.State.DEAD && sm.getTransactions().isEmpty()) {
					long firstSeen = deadBucketFirstSeenNanos.computeIfAbsent(sortedNames, __ -> nowNanos);
					if ((nowNanos - firstSeen) >= deadGraceNanos)
						deadToReclaim.add(KVNotNull.create(sortedNames, dbh2));
					continue;
				}
				deadBucketFirstSeenNanos.remove(sortedNames);
				var sample = sm.sampleLoad();
				if (sample.bucket() != bucket) {
					loadComplete = false;
					continue;
				}
				if (!sample.enabled() && (state == Bucket.State.SERVING || state == Bucket.State.MIGRATING
						|| state == Bucket.State.FROZEN))
					loadComplete = false;
				var load = sample.load();
				loadManager += load;
				if (!dbh2.getRaft().isLeaderReady())
					continue;
				if (state == Bucket.State.MIGRATING || state == Bucket.State.FROZEN) {
					hasMigrating = true;
					dbh2.resumeMigrationIfNeeded();
					continue;
				}
				if (state != Bucket.State.SERVING)
					continue;
				if (load > dbh2.getDbh2Config().getSplitLoad())
					willSplit.add(dbh2);
				if (load > maxLoad) {
					maxLoad = load;
					maxLoadDbh2 = dbh2;
				}
			} catch (Exception ex) {
				loadComplete = false;
				logger.warn("loadMonitor inspect bucket fail. raft={}", dbh2.getRaft().getName(), ex);
			}
		}
		if (!deadToReclaim.isEmpty()) {
			boolean reclaimedAny = false;
			for (var item : deadToReclaim) {
				if (reclaimDeadBucket(item.getKey(), item.getValue()))
					reclaimedAny = true;
			}
			if (reclaimedAny)
				reportBucketCountQuietly();
		}
		logger.info("loadMonitor manager={} load={} complete={} destroyedRafts={} uncertainCleanupRafts={}",
				home, loadManager, loadComplete, destroyedRafts.size(), uncertainCleanupRafts.size());
		// 注册期间可能补建桶，不能把旧窗口的统计作为新连接的首次报告。
		if (!isCurrentLoadRegistration(reportSocket))
			return;
		try {
			double reportedLoad = loadComplete ? loadManager : -1.0;
			if (reportSocket != null) {
				masterAgent.reportLoad(reportSocket, reportedLoad);
				// 校准并发创建、销毁的异步报告乱序或丢失。
				masterAgent.reportBucketCount(reportSocket, dbh2s.size());
			} else
				masterAgent.reportLoad(reportedLoad);
		} catch (Exception ex) {
			// 仅复位出错的对应 Master 连接，避免误清并发刚就绪的新连接
			if (reportSocket != null) {
				onMasterSocketClosed(reportSocket);
			} else {
				registerStateLock.lock();
				try {
					if (registeredMasterSocket == null)
						masterRegisterReady = false;
				} finally {
					registerStateLock.unlock();
				}
			}
			logger.warn("loadMonitor reportLoad fail, marking for reRegister: {}", ex.getMessage());
			return;
		}
		if (!willSplit.isEmpty()) {
			for (var split : willSplit)
				split.tryStartMigration(false);
		} else if (loadComplete && !hasMigrating && null != maxLoadDbh2 && isCurrentLoadRegistration(reportSocket)
				&& loadManager > maxLoadDbh2.getDbh2Config().getSplitMaxManagerLoad() * 0.6) {
			maxLoadDbh2.tryStartBalanceMove(maxLoad);
		}
	}

	/**
	 * 规范化校验待清理 DEAD 桶目录：
	 * <ul>
	 *   <li>严格位于 {@code home} 内部且非 {@code home} 自身；</li>
	 *   <li>仅当精确匹配 {@code {home}/{db}/{table}/{portId}/{raftName}} 标准布局时删除 {@code {portId}} 父目录；</li>
	 *   <li>非标准层级仅删除 {@code dbHome} 自身，绝不盲删父目录波及共享库或其它桶。</li>
	 * </ul>
	 */
	static @Nullable File resolveSafeDeadBucketDeleteDir(String home, String dbHome, String raftName,
														 Zeze.Builtin.Dbh2.BBucketMeta.@Nullable Data meta) {
		var homePath = Path.of(home).toAbsolutePath().normalize();
		var dbHomePath = Path.of(dbHome).toAbsolutePath().normalize();
		if (!dbHomePath.startsWith(homePath) || dbHomePath.equals(homePath))
			return null;
		if (meta != null && !meta.getDatabaseName().isBlank() && !meta.getTableName().isBlank()) {
			try {
				int portId = parsePortId(raftName);
				var expectedDbHome = homePath
						.resolve(meta.getDatabaseName())
						.resolve(meta.getTableName())
						.resolve(String.valueOf(portId))
						.resolve(raftName.replace(':', '_'))
						.normalize();
				if (dbHomePath.equals(expectedDbHome)) {
					var parent = dbHomePath.getParent();
					if (parent != null && parent.startsWith(homePath) && !parent.equals(homePath))
						return parent.toFile();
				}
			} catch (IllegalArgumentException ignored) {
				// 非标准 raftName 时回退仅删 dbHome 自身
			}
		}
		return dbHomePath.toFile();
	}

	private boolean reclaimDeadBucket(String sortedNames, Dbh2 target) {
		var raftName = target.getRaft().getName();
		var dbHome = target.getRaft().getRaftConfig().getDbHome();
		lifecycleLock.readLock().lock();
		try {
			if (stopped)
				return false;
			var opLock = acquireBucketOpLock(raftName);
			try {
				if (stopped || dbh2s.get(sortedNames) != target)
					return false;
				var bucket = target.getStateMachine().getBucket();
				if (bucket == null || bucket.getState() != Bucket.State.DEAD
						|| !target.getStateMachine().getTransactions().isEmpty()) {
					return false;
				}
				var deadMeta = bucket.getBucketMeta();
				var safeDir = dbHome != null ? resolveSafeDeadBucketDeleteDir(home, dbHome, raftName, deadMeta) : null;
				if (safeDir == null)
					return false;
				dbh2s.remove(sortedNames, target);
				deadBucketFirstSeenNanos.remove(sortedNames);
				closeForCleanup(raftName, target);
				dropOrphanRaftTables(raftName);
				LogSequence.deletedDirectoryAndCheck(safeDir);
				logger.info("reclaimDeadBucket reclaimed DEAD bucket raftName='{}'", raftName);
				return true;
			} catch (Throwable ex) {
				logger.warn("reclaimDeadBucket fail raftName='{}'", raftName, ex);
				return false;
			} finally {
				releaseBucketOpLock(raftName, opLock);
			}
		} finally {
			lifecycleLock.readLock().unlock();
		}
	}

	public void stop() throws Exception {
		stopped = true;
		ShutdownHook.remove(this);
		Throwable first = null;
		// 先停 proxyServer 与 masterAgent（立即可经 OnSocketDisposed 唤醒 loadMonitor/registerToMaster 在飞 Master RPC），
		// 再停 loadMonitorTimer 避免停机等待 125s 超时，仍与 start() 末尾 Dekker 复核严格配对
		try {
			proxyServer.stop();
		} catch (Throwable e) {
			first = e;
			logger.error("stop proxyServer fail", e);
		}
		try {
			masterAgent.stop();
		} catch (Throwable e) {
			if (first == null)
				first = e;
			else
				first.addSuppressed(e);
			logger.error("stop masterAgent fail", e);
		}
		try {
			loadMonitorTimer.stop();
		} catch (Throwable e) {
			if (first == null)
				first = e;
			else
				first.addSuppressed(e);
			logger.error("stop loadMonitorTimer fail", e);
		}
		lifecycleLock.writeLock().lock();
		try {
			for (var dbh2 : dbh2s.values()) {
				try {
					dbh2.close();
				} catch (Throwable e) {
					if (first == null)
						first = e;
					else
						first.addSuppressed(e);
					logger.error("stop close dbh2 fail. raft={}", dbh2.getRaft().getName(), e);
				}
			}
			dbh2s.clear();
			deadBucketFirstSeenNanos.clear();
			bucketOpLocks.clear();
			if (dbClosed.compareAndSet(false, true)) {
				try {
					database.close();
				} catch (Throwable e) {
					if (first == null)
						first = e;
					else
						first.addSuppressed(e);
					logger.error("stop close database fail", e);
				}
			}
		} finally {
			lifecycleLock.writeLock().unlock();
		}
		if (first != null)
			throw Task.forceThrow(first);
	}

	public static void main(String[] args) {
		try {
			Task.tryInitThreadPool();
			var selector = 1;
			for (int i = 2; i < args.length; ++i) {
				if ("-selector".equals(args[i]))
					selector = requireInt(args, ++i, "-selector");
				else
					throw new RuntimeException("unknown option: " + args[i]);
			}
			Zeze.Net.Selectors.getInstance().add(selector - 1);
			ZezeCounter.tryInit();
			var manager = new Dbh2Manager(args[0], args[1]);
			manager.start();
			synchronized (Thread.currentThread()) {
				Thread.currentThread().wait();
			}
		} catch (Exception e) {
			logger.error("", e);
		}
	}
}
