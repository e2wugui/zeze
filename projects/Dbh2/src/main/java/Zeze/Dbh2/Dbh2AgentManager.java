package Zeze.Dbh2;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Function;
import Zeze.Builtin.Dbh2.BBucketMeta;
import Zeze.Builtin.Dbh2.Commit.BPrepareBatches;
import Zeze.Builtin.Dbh2.Master.BCommitServerList;
import Zeze.Builtin.Dbh2.Walk;
import Zeze.Builtin.Dbh2.WalkKey;
import Zeze.Config;
import Zeze.Dbh2.Master.MasterAgent;
import Zeze.Dbh2.Master.MasterTable;
import Zeze.IModule;
import Zeze.Net.AsyncSocket;
import Zeze.Net.Binary;
import Zeze.Net.ServiceConf;
import Zeze.Serialize.ByteBuffer;
import Zeze.Transaction.Procedure;
import Zeze.Transaction.TableWalkHandleRaw;
import Zeze.Transaction.TableWalkKeyRaw;
import Zeze.Util.Action2;
import Zeze.Util.Action3;
import Zeze.Util.KVNotNull;
import Zeze.Util.OutObject;
import Zeze.Util.ShutdownHook;
import Zeze.Util.Task;
import Zeze.Util.TaskSpec;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.jspecify.annotations.Nullable;

/**
 * Dbh2 纯客户端连接管理器：
 * <ul>
 *   <li>管理到 Master 的路由缓存、到各桶的只读 {@link BucketClientPool}、以及到多实例 {@link CommitServer} 的负载均衡代理；</li>
 *   <li>彻底移除 LocalCommit 双模式分支，所有写事务统一经多实例 {@link CommitServer} 协调。</li>
 * </ul>
 */
public class Dbh2AgentManager extends ReentrantLock {
	private static final Logger logger = LogManager.getLogger(Dbh2AgentManager.class);
	private static final long IDLE_AGENT_RECLAIM_TIMEOUT_MS = 10 * 60_000L;
	// Master 重启后收到 (v=0, []) 时的宽限保护：宽限内保活既有健康 CommitServer，超宽限且全部断连则允许清空防永久空转
	private static final long MASTER_RESTART_EMPTY_GRACE_NANOS = 30_000_000_000L;

	private static final long CODE_EPOCH_MISMATCH = IModule.errorCode(AbstractDbh2.ModuleId, AbstractDbh2.eEpochMismatch);
	private static final long CODE_KEY_OUT_OF_RANGE = IModule.errorCode(AbstractDbh2.ModuleId, AbstractDbh2.eKeyOutOfRange);
	private static final long CODE_BUCKET_MIGRATING = IModule.errorCode(AbstractDbh2.ModuleId, AbstractDbh2.eBucketMigrating);

	private record MasterConnection(String name, MasterAgent agent) {
		MasterAgent requireAgent(String masterName) {
			if (!name.equals(masterName))
				throw new IllegalStateException("Dbh2 Master already bound to " + name + ", requested " + masterName);
			return agent;
		}
	}

	private volatile @Nullable MasterConnection master;
	private final ReentrantLock masterInitLock = new ReentrantLock();
	private volatile @Nullable AsyncSocket activeMasterSocket;
	private volatile long masterConnectedNanos;
	// master -> database -> table -> MasterTable.Data
	private final ConcurrentHashMap<String, ConcurrentHashMap<String, ConcurrentHashMap<String, MasterTable.Data>>>
			buckets = new ConcurrentHashMap<>();

	private final Dbh2Config dbh2Config = new Dbh2Config();
	private final BucketClientPool bucketPool;
	private final CommitAgent commitAgent;
	// 优先使用从 Master 订阅自动发现的活跃 CommitServer 列表；未开启自动发现前使用静态配置初始值
	private volatile List<KVNotNull<String, Integer>> commitServers;
	private volatile boolean discoveredFromMaster;
	private long lastCommitServersVersion = -1L;
	private final ReentrantLock commitConnectorLock = new ReentrantLock();
	private final AtomicLong lastFallbackSubscribeNanos = new AtomicLong();
	private final ReentrantLock emptyFallbackLock = new ReentrantLock();
	private final AtomicLong lastEmptyFallbackNanos = new AtomicLong();
	// 随机起始索引：避免 N 台业务服冷启动齐刷刷把首波请求压向第 1 台 CommitServer
	private final AtomicInteger nextCommitServerIndex = new AtomicInteger(
			ThreadLocalRandom.current().nextInt(0, Integer.MAX_VALUE));
	private final HashMap<String, Future<?>> refreshMasterTableTasks = new HashMap<>();
	private volatile boolean started;
	private volatile boolean stopped;

	public Dbh2AgentManager(@Nullable Config config) throws Exception {
		if (null == config)
			config = Config.load();
		config.parseCustomize(dbh2Config);
		this.commitServers = List.copyOf(dbh2Config.getCommitServers());
		this.commitAgent = new CommitAgent(true, dbh2Config.getCommitConnectTimeoutMs(),
				CommitAgent.configuredNoDelay(config));
		this.bucketPool = new BucketClientPool(dbh2Config, IDLE_AGENT_RECLAIM_TIMEOUT_MS,
				this::collectMainTableRafts, config);
	}

	private Set<String> collectMainTableRafts() {
		var set = new HashSet<String>();
		for (var m : buckets.values())
			for (var db : m.values())
				for (var table : db.values())
					for (var bucket : table.buckets())
						set.add(bucket.getRaftConfig());
		return set;
	}

	public Dbh2Config getDbh2Config() {
		return dbh2Config;
	}

	public List<KVNotNull<String, Integer>> getCommitServers() {
		return commitServers;
	}

	// 与 onMasterCommitServers 共用管理器锁，避免在匿名 Service 中误用连接服务自己的锁。
	boolean bindMasterSocket(MasterAgent agent, AsyncSocket so) {
		lock();
		try {
			if (stopped || so.isClosed())
				return false;
			var cur = master;
			if (cur != null && cur.agent() != agent)
				return false;
			var prev = activeMasterSocket;
			if (prev != null && prev.getSessionId() >= so.getSessionId())
				return false;
			activeMasterSocket = so;
			masterConnectedNanos = System.nanoTime();
			lastCommitServersVersion = -1L;
			return true;
		} finally {
			unlock();
		}
	}

	void onMasterCommitServers(BCommitServerList.Data list) {
		onMasterCommitServers(null, list);
	}

	/**
	 * 收到 Master 下发的活跃 CommitServer 列表（订阅响应或实时推送）：
	 * <ul>
	 *   <li>绑定当前活跃 Master socket，丢弃 Master 重启前旧连接滞留的乱序高版本推送；</li>
	 *   <li>按 Master 递增版本号单调演进，丢弃乱序到达的旧版本视图；</li>
	 *   <li>首次收到非空列表前保留静态地址，收到后以 Master 动态列表为准，串行对齐连接器。</li>
	 *   <li>切换后，空列表在 {@code version > 0} 时立即清空候选。Master 重启后的版本 0 空列表
	 *       仅在连接 Master 已满 30 秒且所有候选均断开时才清空候选。</li>
	 * </ul>
	 */
	void onMasterCommitServers(@Nullable AsyncSocket source, BCommitServerList.Data list) {
		var discovered = new ArrayList<KVNotNull<String, Integer>>(list.getServers().size());
		for (var info : list.getServers()) {
			if (!info.isDraining() && !info.getHost().isBlank() && info.getPort() > 0 && info.getPort() <= 65535)
				discovered.add(KVNotNull.create(info.getHost(), info.getPort()));
		}
		List<KVNotNull<String, Integer>> previous;
		List<KVNotNull<String, Integer>> next;
		lock();
		try {
			if (stopped)
				return;
			var activeSo = activeMasterSocket;
			if (source != null) {
				if (source.isClosed())
					return;
				if (activeSo == null) {
					// 首次绑定活跃 Master socket 时同步重置版本基线，杜绝此前旧会话残留高版本阻断 Master 重启后推送
					activeMasterSocket = source;
					masterConnectedNanos = System.nanoTime();
					lastCommitServersVersion = -1L;
					activeSo = source;
				} else if (source != activeSo) {
					return;
				}
			}
			long version = list.getVersion();
			if (version < lastCommitServersVersion)
				return;
			lastCommitServersVersion = version;
			if (!discovered.isEmpty()) {
				discoveredFromMaster = true;
				next = List.copyOf(new LinkedHashSet<>(discovered));
			} else if (discoveredFromMaster && (version > 0L || shouldClearOnRestartEmptyV0())) {
				next = List.of();
			} else {
				return;
			}
			previous = this.commitServers;
			if (previous.equals(next))
				return;
			this.commitServers = next;
		} finally {
			unlock();
		}
		reconcileCommitConnectors();
		logger.info("commitServers updated (v={}): {} -> {}", list.getVersion(), previous, next);
	}

	/** Master 重启后超过宽限期且原列表中全部 CommitServer 均已失联时，允许清空旧列表避免永久空转重连。 */
	private boolean shouldClearOnRestartEmptyV0() {
		long connectedAt = masterConnectedNanos;
		if (connectedAt == 0L || (System.nanoTime() - connectedAt) < MASTER_RESTART_EMPTY_GRACE_NANOS)
			return false;
		var current = this.commitServers;
		if (current.isEmpty())
			return false;
		for (var ep : current) {
			if (commitAgent.isConnected(ep.getKey(), ep.getValue()))
				return false;
		}
		return true;
	}

	private void reconcileCommitConnectors() {
		commitConnectorLock.lock();
		try {
			if (stopped)
				return;
			var desired = this.commitServers;
			var desiredKeys = new HashSet<String>(desired.size() * 2);
			for (var ep : desired)
				desiredKeys.add(ep.getKey() + "_" + ep.getValue());
			commitAgent.reconcileConnectors(desiredKeys, desired, started);
		} finally {
			commitConnectorLock.unlock();
		}
	}

	/** 面向多实例 CommitServer 的健康优先轮询选择。 */
	KVNotNull<String, Integer> chooseCommitServer() {
		var endpoints = this.commitServers;
		int size = endpoints.size();
		if (size == 0)
			throw new CommitRocks.PreCommitConflictException(
					new IllegalStateException("No active CommitServer available"));
		int start = Math.floorMod(nextCommitServerIndex.getAndIncrement(), size);
		if (size == 1)
			return endpoints.get(0);
		for (int i = 0; i < size; ++i) {
			var candidate = endpoints.get((start + i) % size);
			if (commitAgent.isConnected(candidate.getKey(), candidate.getValue()))
				return candidate;
		}
		return endpoints.get(start);
	}

	private List<KVNotNull<String, Integer>> orderedCommitCandidates() {
		var endpoints = this.commitServers;
		if (endpoints.isEmpty()) {
			// 启动竞态兜底：单飞 + 1s 节流同步补拉一次，避免全节点不可用时多线程同步轰炸 Master
			var conn = master;
			if (conn != null) {
				long now = System.nanoTime();
				long prev = lastEmptyFallbackNanos.get();
				if ((prev == 0L || (now - prev) >= 1_000_000_000L) && emptyFallbackLock.tryLock()) {
					try {
						if (this.commitServers.isEmpty()) {
							long t = System.nanoTime();
							long curPrev = lastEmptyFallbackNanos.get();
							if (curPrev == 0L || (t - curPrev) >= 1_000_000_000L) {
								lastEmptyFallbackNanos.set(t);
								try {
									var res = conn.agent().subscribeCommitServersWithSocket();
									onMasterCommitServers(res.getKey(), res.getValue());
								} catch (Throwable ex) {
									logger.warn("commit fallback subscribeCommitServers fail: {}", ex.getMessage());
								}
							}
						}
					} finally {
						emptyFallbackLock.unlock();
					}
				}
				endpoints = this.commitServers;
			}
		}
		int size = endpoints.size();
		if (size == 0)
			throw new CommitRocks.PreCommitConflictException(
					new IllegalStateException("No active CommitServer available (neither discovered from Master nor configured in CommitServerAddress)"));
		int start = Math.floorMod(nextCommitServerIndex.getAndIncrement(), size);
		if (size == 1)
			return endpoints;
		var ordered = new ArrayList<KVNotNull<String, Integer>>(size);
		var disconnected = new ArrayList<KVNotNull<String, Integer>>(size);
		for (int i = 0; i < size; ++i) {
			var ep = endpoints.get((start + i) % size);
			if (commitAgent.isConnected(ep.getKey(), ep.getValue()))
				ordered.add(ep);
			else
				disconnected.add(ep);
		}
		ordered.addAll(disconnected);
		return ordered;
	}

	public void commit(BPrepareBatches.Data batches) {
		if (batches.getDatas().isEmpty())
			return;
		if (stopped)
			throw new IllegalStateException("Dbh2AgentManager stopped.");
		var candidates = orderedCommitCandidates();
		int rpcTimeout = Math.toIntExact(dbh2Config.getCommitRpcTimeout());
		RuntimeException lastFailoverEx = null;
		for (int i = 0; i < candidates.size(); ++i) {
			var endpoint = candidates.get(i);
			try {
				try {
					commitAgent.commit(endpoint.getKey(), endpoint.getValue(), batches, rpcTimeout);
					return;
				} finally {
					// 若 endpoint 在提交期间被 Master 摘除，统一在 commitConnectorLock 内原子对齐，既防误删刚恢复的连接器也防泄漏孤儿连接器
					if (!this.commitServers.contains(endpoint))
						reconcileCommitConnectors();
				}
			} catch (CommitAgent.PreSendConnectException | CommitAgent.ServerDrainingException ex) {
				// 仅在字节尚未发出或对端明确处于 draining 拒收时安全切换下一个 CommitServer；
				// 已发包后的未知超时/断连绝不换节点重发，避免双写。
				if (lastFailoverEx != null)
					ex.addSuppressed(lastFailoverEx);
				lastFailoverEx = ex;
				if (i + 1 < candidates.size()) {
					logger.warn("commit pre-send failover from {}:{} to next CommitServer ({}/{}): {}",
							endpoint.getKey(), endpoint.getValue(), i + 1, candidates.size(), ex.getMessage());
				}
			} catch (CommitRocks.EpochMismatchException ex) {
				reloadTablesForBatches(batches);
				throw ex;
			} catch (CommitRocks.BucketMigratingException ex) {
				try {
					Thread.sleep(20);
				} catch (InterruptedException ie) {
					Thread.currentThread().interrupt();
					throw ex;
				}
				reloadTablesForBatches(batches);
				throw ex;
			} catch (CommitRocks.PreCommitConflictException | Zeze.Transaction.LeaseFence.FenceRejectedException ex) {
				throw ex;
			} catch (RuntimeException ex) {
				// 若冷桶已 Move 并被宽限回收导致提交超时/失败，及时刷新表路由确保后续重试命中新桶而不误触 TAINTED_HALT
				reloadTablesForBatches(batches);
				throw ex;
			}
		}
		// 全部候选均发包前/排空失败时，节流异步补拉 Master 活跃协调器列表兜底自愈
		triggerThrottledCommitServerResubscribe();
		throw Objects.requireNonNull(lastFailoverEx);
	}

	private void triggerThrottledCommitServerResubscribe() {
		var conn = master;
		var so = activeMasterSocket;
		if (stopped || conn == null || so == null || so.isClosed())
			return;
		long now = System.nanoTime();
		long prev = lastFallbackSubscribeNanos.get();
		if (prev != 0L && (now - prev) < 1_000_000_000L)
			return;
		if (lastFallbackSubscribeNanos.compareAndSet(prev, now)) {
			conn.agent().subscribeCommitServersAsync(so, this::onMasterCommitServers,
					() -> !stopped && activeMasterSocket == so);
		}
	}

	private static boolean isInterruptedThrowable(Throwable ex) {
		if (Thread.currentThread().isInterrupted())
			return true;
		var cur = ex;
		for (int depth = 0; cur != null && depth <= 32; depth++, cur = cur.getCause()) {
			if (cur instanceof InterruptedException)
				return true;
		}
		return false;
	}

	private void reloadTablesForBatches(BPrepareBatches.Data batches) {
		if (stopped || Thread.currentThread().isInterrupted())
			return;
		var targets = new LinkedHashSet<String>();
		for (var pb : batches.getDatas().values()) {
			if (!pb.getMaster().isEmpty() && !pb.getDatabase().isEmpty() && !pb.getTable().isEmpty())
				targets.add(tableKey(pb.getMaster(), pb.getDatabase(), pb.getTable()));
		}
		for (var encoded : targets) {
			if (stopped || Thread.currentThread().isInterrupted())
				break;
			var parts = encoded.split("\0", 3);
			if (parts.length != 3)
				continue;
			try {
				var conn = master;
				if (conn != null && conn.name().equals(parts[0]))
					reload(conn.agent(), parts[0], parts[1], parts[2]);
				else
					startRefreshMasterTable(parts[0], parts[1], parts[2]);
			} catch (Throwable ex) {
				if (isInterruptedThrowable(ex)) {
					Thread.currentThread().interrupt();
					break;
				}
				logger.warn("reloadTablesForBatches fail for {}.{}: {}", parts[1], parts[2], ex.getMessage());
			}
		}
	}

	public void start() throws Exception {
		bucketPool.start();
		commitAgent.start();
		started = true;
		reconcileCommitConnectors();
		ShutdownHook.add(this, this::stop);
	}

	public void stop() throws Exception {
		ArrayList<Future<?>> refreshTasks;
		MasterConnection connection;
		lock();
		try {
			stopped = true;
			refreshTasks = new ArrayList<>(refreshMasterTableTasks.values());
			refreshMasterTableTasks.clear();
			connection = master;
			master = null;
			buckets.clear();
		} finally {
			unlock();
		}

		for (var task : refreshTasks)
			task.cancel(false);
		ShutdownHook.remove(this);
		Exception first = null;
		try {
			commitAgent.stop();
		} catch (Exception e) {
			first = e;
			logger.error("stop commitAgent fail", e);
		}
		if (connection != null) {
			try {
				connection.agent().stop();
			} catch (Exception e) {
				if (first == null)
					first = e;
				logger.error("stop masterAgent fail", e);
			}
		}
		try {
			bucketPool.stop();
		} catch (Exception e) {
			if (first == null)
				first = e;
			logger.error("stop bucketPool fail", e);
		}
		if (first != null)
			throw first;
	}

	public void startRefreshMasterTable(String masterName, String databaseName, String tableName) {
		String key = tableKey(masterName, databaseName, tableName);
		lock();
		try {
			if (stopped || refreshMasterTableTasks.containsKey(key))
				return;
			var task = TaskSpec.ofAction(() -> {
				try {
					if (stopped)
						return;
					reload(openMasterAgent(masterName), masterName, databaseName, tableName);
				} catch (Exception e) {
					logger.warn("refresh master table fail. master={} database={} table={}",
							masterName, databaseName, tableName, e);
				} finally {
					lock();
					try {
						refreshMasterTableTasks.remove(key);
					} finally {
						unlock();
					}
				}
			}).scheduleNow(200);
			refreshMasterTableTasks.put(key, task);
		} finally {
			unlock();
		}
	}

	public MasterAgent openMasterAgent(String masterName) {
		if (stopped)
			throw new IllegalStateException("Dbh2AgentManager stopped.");
		var connection = master;
		if (connection != null)
			return connection.requireAgent(masterName);
		masterInitLock.lock();
		try {
			if (stopped)
				throw new IllegalStateException("Dbh2AgentManager stopped.");
			connection = master;
			if (connection != null)
				return connection.requireAgent(masterName);
			var config1 = new Config();
			var serviceConf = new ServiceConf();
			int separator = masterName.lastIndexOf('_');
			if (separator <= 0)
				throw new IllegalArgumentException("Invalid Dbh2 Master: " + masterName);
			config1.getServiceConfMap().put(MasterAgent.eServiceName, serviceConf);
			serviceConf.tryGetOrAddConnector(masterName.substring(0, separator),
					Integer.parseInt(masterName.substring(separator + 1)), true, null);
			var agentRef = new MasterAgent[1];
			var masterService = new MasterAgent.Service(config1) {
				@Override
				protected void OnMasterConnected(AsyncSocket so) {
					var a = agentRef[0];
					if (a == null || stopped)
						return;
					if (!bindMasterSocket(a, so))
						return;
					a.subscribeCommitServersAsync(so, Dbh2AgentManager.this::onMasterCommitServers,
							() -> !stopped && activeMasterSocket == so);
				}
			};
			var newAgent = new MasterAgent(config1, null, null, masterService);
			agentRef[0] = newAgent;
			newAgent.setCommitServersListener(this::onMasterCommitServers);
			try {
				newAgent.startAndWaitConnectionReady();
			} catch (Throwable ex) {
				try {
					newAgent.stop();
				} catch (Throwable cleanup) {
					ex.addSuppressed(cleanup);
				}
				throw ex;
			}
			boolean stopNew = false;
			lock();
			try {
				if (stopped) {
					stopNew = true;
				} else {
					master = new MasterConnection(masterName, newAgent);
				}
			} finally {
				unlock();
			}
			if (stopNew) {
				newAgent.stop();
				throw new IllegalStateException("Dbh2AgentManager stopped.");
			}
			// 首次建连同步拉取一次活跃 CommitServer 列表，避免首笔提交前还没收到异步推送
			try {
				var res = newAgent.subscribeCommitServersWithSocket();
				onMasterCommitServers(res.getKey(), res.getValue());
			} catch (Throwable ex) {
				logger.warn("initial subscribeCommitServers fail (will retry on reconnect/commit): {}", ex.getMessage());
			}
			return newAgent;
		} finally {
			masterInitLock.unlock();
		}
	}

	public MasterAgent openDatabase(String masterName, String databaseName) {
		var master = openMasterAgent(masterName);
		master.createDatabase(databaseName);
		return master;
	}

	public boolean createTable(@Nullable MasterAgent masterAgent, String masterName,
							   String databaseName, String tableName) {
		var out = new OutObject<MasterTable.Data>();
		var isNew = Objects.requireNonNull(masterAgent).createTable(databaseName, tableName, out);
		putBuckets(Objects.requireNonNull(out.value), masterName, databaseName, tableName);
		return isNew;
	}

	public void createTableAsync(@Nullable MasterAgent masterAgent, String masterName,
								 String databaseName, String tableName,
								 Action2<Integer, Boolean> callback) {
		createTableAsync(masterAgent, masterName, databaseName, tableName, callback, MasterAgent.CREATE_TABLE_TIMEOUT_MS);
	}

	void createTableAsync(@Nullable MasterAgent masterAgent, String masterName, String databaseName,
						  String tableName, Action2<Integer, Boolean> callback, int timeoutMs) {
		logger.info("createTableAsync: db={}, table={}", databaseName, tableName);
		Action3<Integer, Boolean, MasterTable.@Nullable Data> onResult = (rc, isNew, masterTable) -> {
			if (rc == 0) {
				try {
					putBuckets(Objects.requireNonNull(masterTable), masterName, databaseName, tableName);
					for (var bucket : masterTable.buckets())
						openBucket(bucket.getRaftConfig());
				} catch (RuntimeException e) {
					logger.warn("createTableAsync: preparing bucket agents failed. db={} table={}",
							databaseName, tableName, e);
					callback.run(stopped ? (int)Procedure.Closed : (int)Procedure.Exception, false);
					return;
				}
			}
			callback.run(rc, isNew);
		};
		if (timeoutMs == MasterAgent.CREATE_TABLE_TIMEOUT_MS)
			Objects.requireNonNull(masterAgent).createTableAsync(databaseName, tableName, onResult);
		else
			Objects.requireNonNull(masterAgent).createTableAsync(databaseName, tableName, onResult, timeoutMs);
	}

	private MasterTable.Data getBucketsCached(@Nullable MasterAgent masterAgent,
											  ConcurrentHashMap<String, MasterTable.Data> database,
											  String databaseName, String tableName) {
		var table = database.get(tableName);
		if (null != table)
			return table;
		table = Objects.requireNonNull(masterAgent).getBuckets(databaseName, tableName);
		if (!table.getBuckets().isEmpty()) {
			var old = database.putIfAbsent(tableName, table);
			if (null != old)
				table = old;
		}
		return table;
	}

	private static RuntimeException tableNotReady(String databaseName, String tableName) {
		return new RuntimeException("locateBucket: table not ready (empty buckets snapshot): "
				+ databaseName + '.' + tableName);
	}

	public MasterTable.Data getTableBucketsSnapshot(@Nullable MasterAgent masterAgent, String masterName,
													String databaseName, String tableName) {
		var master = buckets.computeIfAbsent(masterName, __ -> new ConcurrentHashMap<>());
		var database = master.computeIfAbsent(databaseName, __ -> new ConcurrentHashMap<>());
		var table = getBucketsCached(masterAgent, database, databaseName, tableName);
		if (table.getBuckets().isEmpty())
			throw tableNotReady(databaseName, tableName);
		return table;
	}

	public BBucketMeta.Data locateBucketMeta(@Nullable MasterAgent masterAgent, String masterName,
											 String databaseName, String tableName, Binary key) {
		var table = getTableBucketsSnapshot(masterAgent, masterName, databaseName, tableName);
		var bucket = table.locate(key);
		if (null == bucket)
			throw tableNotReady(databaseName, tableName);
		return bucket;
	}

	public String locateBucket(@Nullable MasterAgent masterAgent, String masterName,
							   String databaseName, String tableName, Binary key) {
		return locateBucketMeta(masterAgent, masterName, databaseName, tableName, key).getRaftConfig();
	}

	public Iterator<BBucketMeta.Data> locateBucketIterator(@Nullable MasterAgent masterAgent, String masterName,
														   String databaseName, String tableName,
														   Binary key, boolean desc) {
		var table = getTableBucketsSnapshot(masterAgent, masterName, databaseName, tableName);
		if (desc)
			return key.size() == 0
					? table.getBuckets().descendingMap().values().iterator()
					: table.getBuckets().headMap(key, true).descendingMap().values().iterator();
		return table.tailMap(key).values().iterator();
	}

	public Dbh2Agent openBucket(String raftString) {
		if (stopped)
			throw new IllegalStateException("Dbh2AgentManager stopped.");
		return bucketPool.openBucket(raftString);
	}

	private static String tableKey(String masterName, String databaseName, String tableName) {
		return masterName + '\0' + databaseName + '\0' + tableName;
	}

	public void reload(@Nullable MasterAgent masterAgent, String masterName,
					   String databaseName, String tableName) {
		if (stopped)
			throw new IllegalStateException("Dbh2AgentManager stopped.");
		var masterTable = Objects.requireNonNull(masterAgent).getBuckets(databaseName, tableName);
		logger.info("reload: master={} db={} table={} buckets={}",
				masterName, databaseName, tableName, masterTable.getBuckets().size());
		putBuckets(Objects.requireNonNull(masterTable), masterName, databaseName, tableName);
	}

	private static long tableEpochSum(MasterTable.Data table) {
		long sum = 0L;
		for (var b : table.buckets())
			sum += b.getEpoch();
		return sum;
	}

	private static long tableBucketIdSum(MasterTable.Data table) {
		long sum = 0L;
		for (var b : table.buckets())
			sum += b.getBucketId();
		return sum;
	}

	/**
	 * 基于拓扑演进的单调不变量（Split 使 epochSum >= +3，Move 使 epochSum +1 且 bucketIdSum 递增，永不回退）
	 * 合并路由快照，彻底消除并发 reload / 迟到 createTableAsync 的旧拓扑覆盖新拓扑问题。
	 */
	public void putBuckets(MasterTable.Data buckets, String masterName, String databaseName, String tableName) {
		if (buckets.getBuckets().isEmpty()) {
			logger.warn("putBuckets ignored empty snapshot: master={} db={} table={}",
					masterName, databaseName, tableName);
			return;
		}
		long incomingEpochSum = tableEpochSum(buckets);
		long incomingIdSum = tableBucketIdSum(buckets);
		lock();
		try {
			if (stopped)
				throw new IllegalStateException("Dbh2AgentManager stopped.");
			var m = this.buckets.computeIfAbsent(masterName, __ -> new ConcurrentHashMap<>());
			var db = m.computeIfAbsent(databaseName, __ -> new ConcurrentHashMap<>());
			var existing = db.get(tableName);
			if (existing != null) {
				long existingEpochSum = tableEpochSum(existing);
				if (incomingEpochSum < existingEpochSum)
					return;
				if (incomingEpochSum == existingEpochSum && incomingIdSum < tableBucketIdSum(existing))
					return;
			}
			db.put(tableName, buckets);
		} finally {
			unlock();
		}
	}

	// --- 分页跨桶 Walk（基于统一 Epoch 失效重定位 + 前缀区间剪枝） ---

	private static @Nullable Binary bucketExclusive(Binary exclusiveKey, BBucketMeta.Data bucket, boolean desc) {
		if (exclusiveKey.size() == 0)
			return Binary.Empty;
		if (desc) {
			if (exclusiveKey.compareTo(bucket.getKeyFirst()) <= 0)
				return null;
			var keyLast = bucket.getKeyLast();
			return keyLast.size() > 0 && exclusiveKey.compareTo(keyLast) >= 0 ? Binary.Empty : exclusiveKey;
		}
		if (exclusiveKey.compareTo(bucket.getKeyFirst()) < 0)
			return Binary.Empty;
		return bucket.getKeyLast().size() > 0 && exclusiveKey.compareTo(bucket.getKeyLast()) >= 0 ? null : exclusiveKey;
	}

	private static @Nullable Binary prefixUpperBound(byte[] prefix) {
		var bytes = prefix.clone();
		for (int i = bytes.length - 1; i >= 0; --i) {
			if (bytes[i] != -1) {
				++bytes[i];
				return new Binary(bytes, 0, i + 1);
			}
		}
		return null;
	}

	private static Binary locateStartKeyForWalk(Binary exclusiveKey, boolean desc,
												@Nullable Binary prefixBin, @Nullable Binary prefixUpper) {
		if (exclusiveKey.size() > 0)
			return exclusiveKey;
		if (prefixBin == null)
			return Binary.Empty;
		return desc ? (prefixUpper != null ? prefixUpper : Binary.Empty) : prefixBin;
	}

	private static boolean isBucketPastPrefixRange(BBucketMeta.Data bucket, boolean desc,
												   @Nullable Binary prefixBin, @Nullable Binary prefixUpper) {
		if (prefixBin == null)
			return false;
		if (desc)
			return bucket.getKeyLast().size() > 0 && bucket.getKeyLast().compareTo(prefixBin) <= 0;
		return prefixUpper != null && bucket.getKeyFirst().compareTo(prefixUpper) >= 0;
	}

	private record FetchResult(boolean needReload, boolean migrating, boolean bucketEnd,
							   boolean stopped, int count, @Nullable Binary lastKey) {
	}

	private static final FetchResult NEED_RELOAD = new FetchResult(true, false, false, false, 0, null);
	private static final FetchResult MIGRATING = new FetchResult(true, true, false, false, 0, null);

	private static boolean isEpochOrRangeMismatch(long rc) {
		return rc == CODE_EPOCH_MISMATCH || rc == CODE_KEY_OUT_OF_RANGE;
	}

	private static FetchResult deliverWalkPage(Walk r, TableWalkHandleRaw callback,
											   Function<Binary, byte[]> callbackBytes) throws Exception {
		long rc = r.getResultCode();
		if (rc == CODE_BUCKET_MIGRATING)
			return MIGRATING;
		if (isEpochOrRangeMismatch(rc))
			return NEED_RELOAD;
		if (rc != 0 && rc != Procedure.RaftApplied)
			throw new RuntimeException("walk result=" + IModule.getErrorCode(rc));
		Binary lastKey = null;
		var count = 0;
		var stopped = false;
		for (var keyValue : r.Result.getKeyValues()) {
			lastKey = keyValue.getKey();
			count++;
			if (!callback.handle(callbackBytes.apply(lastKey), callbackBytes.apply(keyValue.getValue()))) {
				stopped = true;
				break;
			}
		}
		return new FetchResult(false, false, r.Result.isBucketEnd(), stopped, count, lastKey);
	}

	private static FetchResult deliverWalkPage(WalkKey r, TableWalkKeyRaw callback,
											   Function<Binary, byte[]> callbackBytes) throws Exception {
		long rc = r.getResultCode();
		if (rc == CODE_BUCKET_MIGRATING)
			return MIGRATING;
		if (isEpochOrRangeMismatch(rc))
			return NEED_RELOAD;
		if (rc != 0 && rc != Procedure.RaftApplied)
			throw new RuntimeException("walkKey result=" + IModule.getErrorCode(rc));
		Binary lastKey = null;
		var count = 0;
		var stopped = false;
		for (var key : r.Result.getKeys()) {
			lastKey = key;
			count++;
			if (!callback.handle(callbackBytes.apply(key))) {
				stopped = true;
				break;
			}
		}
		return new FetchResult(false, false, r.Result.isBucketEnd(), stopped, count, lastKey);
	}

	@FunctionalInterface
	private interface PageRpcFetcher<R> {
		R sendRpc(Dbh2Agent agent, BBucketMeta.Data bucket, Binary exclusiveKey,
				  boolean hasExclusive, int limit);
	}

	@FunctionalInterface
	private interface PageDeliverer<R> {
		FetchResult deliver(R response) throws Exception;
	}

	private boolean isBucketRouteChanged(String masterName, String databaseName, String tableName, BBucketMeta.Data failedBucket) {
		var m = buckets.get(masterName);
		if (m == null)
			return false;
		var db = m.get(databaseName);
		if (db == null)
			return false;
		var table = db.get(tableName);
		if (table == null)
			return false;
		for (var b : table.buckets()) {
			if (b.getBucketId() == failedBucket.getBucketId()) {
				return b.getEpoch() != failedBucket.getEpoch()
						|| !b.getRaftConfig().equals(failedBucket.getRaftConfig());
			}
		}
		return true; // 失败桶已从最新拓扑中移除（如 Move 后被替换）
	}

	private <R> @Nullable ByteBuffer walkPage(@Nullable MasterAgent masterAgent, String masterName, String databaseName, String tableName,
											  @Nullable Binary exclusiveKey, int proposeLimit, boolean desc, byte @Nullable [] prefix,
											  PageRpcFetcher<R> rpcFetcher, PageDeliverer<R> deliverer) throws Exception {
		if (proposeLimit <= 0)
			return null;
		if (desc && exclusiveKey != null && exclusiveKey.size() == 0)
			return null;
		var prefixBin = prefix != null && prefix.length > 0 ? new Binary(prefix) : null;
		var prefixUpper = prefixBin != null ? prefixUpperBound(prefix) : null;
		var locateKey = locateStartKeyForWalk(exclusiveKey != null ? exclusiveKey : Binary.Empty, desc, prefixBin, prefixUpper);
		var bucketIt = locateBucketIterator(masterAgent, masterName, databaseName, tableName, locateKey, desc);
		if (!bucketIt.hasNext())
			return null;
		var bucket = bucketIt.next();
		var limit = proposeLimit;
		var retryCount = 0;
		while (true) {
			if (isBucketPastPrefixRange(bucket, desc, prefixBin, prefixUpper))
				return null;
			final Binary exclusiveForBucket;
			final boolean hasExclusiveForBucket;
			if (exclusiveKey == null) {
				exclusiveForBucket = Binary.Empty;
				hasExclusiveForBucket = false;
			} else if (exclusiveKey.size() == 0) {
				exclusiveForBucket = Binary.Empty;
				hasExclusiveForBucket = !desc && bucket.getKeyFirst().size() == 0;
			} else {
				var ex = bucketExclusive(exclusiveKey, bucket, desc);
				if (ex == null) {
					if (!bucketIt.hasNext())
						return null;
					bucket = bucketIt.next();
					continue;
				}
				exclusiveForBucket = ex;
				hasExclusiveForBucket = ex.size() > 0;
			}
			// 仅将桶 RPC 拉取纳入异常重载捕获，与用户 callback.handle 严格分离，杜绝吞业务异常或重复投递
			R rpcResponse;
			try {
				rpcResponse = rpcFetcher.sendRpc(openBucket(bucket.getRaftConfig()), bucket, exclusiveForBucket, hasExclusiveForBucket, limit);
			} catch (Exception ex) {
				if (stopped || masterAgent == null || isInterruptedThrowable(ex) || ++retryCount > 255) {
					if (isInterruptedThrowable(ex))
						Thread.currentThread().interrupt();
					throw Task.forceThrow(ex);
				}
				try {
					reload(masterAgent, masterName, databaseName, tableName);
					// 直接校验失败桶本身是否已演进/摘除，严防多桶表非首桶报错时误把前驱桶当成路由变化陷入死循环
					if (isBucketRouteChanged(masterName, databaseName, tableName, bucket)) {
						locateKey = locateStartKeyForWalk(exclusiveKey != null ? exclusiveKey : Binary.Empty, desc, prefixBin, prefixUpper);
						bucketIt = locateBucketIterator(masterAgent, masterName, databaseName, tableName, locateKey, desc);
						if (!bucketIt.hasNext())
							return null;
						bucket = bucketIt.next();
						continue;
					}
				} catch (Throwable reloadEx) {
					if (isInterruptedThrowable(reloadEx))
						Thread.currentThread().interrupt();
					ex.addSuppressed(reloadEx);
				}
				throw Task.forceThrow(ex);
			}
			var result = deliverer.deliver(rpcResponse);
			if (result.needReload) {
				if (++retryCount > 255)
					throw new RuntimeException("walkPage epoch/migrating retry limit exceeded: master="
							+ masterName + " database=" + databaseName + " table=" + tableName);
				if (result.migrating || retryCount > 1) {
					try {
						Thread.sleep(Math.min(100L, result.migrating ? 25L : retryCount * 10L));
					} catch (InterruptedException ex) {
						Thread.currentThread().interrupt();
						throw new RuntimeException("walkPage interrupted during retry", ex);
					}
				}
				reload(masterAgent, masterName, databaseName, tableName);
				locateKey = locateStartKeyForWalk(exclusiveKey != null ? exclusiveKey : Binary.Empty, desc, prefixBin, prefixUpper);
				bucketIt = locateBucketIterator(masterAgent, masterName, databaseName, tableName, locateKey, desc);
				if (bucketIt.hasNext()) {
					bucket = bucketIt.next();
					continue;
				}
				return null;
			}
			// 仅在真正推进了键时才清零 retryCount，防止多桶表前驱桶空扫绕过 255 次重试上限
			if (result.count > 0)
				retryCount = 0;
			if (result.stopped)
				return ByteBuffer.Wrap(Objects.requireNonNull(result.lastKey));
			if (result.lastKey != null) {
				exclusiveKey = result.lastKey;
				limit -= result.count;
				if (limit <= 0)
					return ByteBuffer.Wrap(exclusiveKey);
			}
			if (!result.bucketEnd && result.count > 0)
				return ByteBuffer.Wrap(Objects.requireNonNull(exclusiveKey));
			if (!bucketIt.hasNext())
				return null;
			bucket = bucketIt.next();
		}
	}

	private static Walk callAgentWalk(Dbh2Agent agent, Binary exclusive, boolean hasExclusive,
									  int limit, boolean desc, byte @Nullable [] prefix, BBucketMeta.Data bucket) {
		if (hasExclusive && exclusive.size() == 0)
			return agent.walk(exclusive, true, limit, desc, prefix, bucket.getBucketId(), bucket.getEpoch());
		return agent.walk(exclusive, limit, desc, prefix, bucket.getBucketId(), bucket.getEpoch());
	}

	private static WalkKey callAgentWalkKey(Dbh2Agent agent, Binary exclusive, boolean hasExclusive,
											int limit, boolean desc, byte @Nullable [] prefix, BBucketMeta.Data bucket) {
		if (hasExclusive && exclusive.size() == 0)
			return agent.walkKey(exclusive, true, limit, desc, prefix, bucket.getBucketId(), bucket.getEpoch());
		return agent.walkKey(exclusive, limit, desc, prefix, bucket.getBucketId(), bucket.getEpoch());
	}

	/** 全表遍历。回调收到的键值数组只读，修改键可能导致内部分页漏读或重复读取。 */
	public long walk(@Nullable MasterAgent masterAgent,
					 String masterName, String databaseName, String tableName,
					 TableWalkHandleRaw callback, boolean desc, byte @Nullable [] prefix) throws Exception {
		var total = new long[1];
		var stopped = new boolean[1];
		Binary exclusiveKey = null;
		while (true) {
			var cursor = walkPage(masterAgent, masterName, databaseName, tableName, exclusiveKey, 5000, desc, prefix,
					(agent, bucket, exclusive, hasExclusive, limit) ->
							callAgentWalk(agent, exclusive, hasExclusive, limit, desc, prefix, bucket),
					r -> {
						var result = deliverWalkPage(r, callback, Binary::bytesUnsafe);
						total[0] += result.count;
						stopped[0] = result.stopped;
						return result;
					});
			if (stopped[0] || cursor == null)
				return total[0];
			exclusiveKey = new Binary(cursor);
		}
	}

	/** 分页遍历。回调收到的键值数组只读，最后投递的键可能与返回的游标共享数组。 */
	public @Nullable ByteBuffer walk(@Nullable MasterAgent masterAgent,
									 String masterName, String databaseName, String tableName,
									 @Nullable ByteBuffer exclusiveStartKey, int proposeLimit,
									 TableWalkHandleRaw callback, boolean desc, byte @Nullable [] prefix) throws Exception {
		return walkPage(masterAgent, masterName, databaseName, tableName,
				exclusiveStartKey != null ? new Binary(exclusiveStartKey) : null, proposeLimit, desc, prefix,
				(agent, bucket, exclusive, hasExclusive, limit) ->
						callAgentWalk(agent, exclusive, hasExclusive, limit, desc, prefix, bucket),
				r -> deliverWalkPage(r, callback, Binary::copyIf));
	}

	/** 全表遍历键。回调收到的键数组只读，修改键可能导致内部分页漏读或重复读取。 */
	public long walkKey(@Nullable MasterAgent masterAgent,
						String masterName, String databaseName, String tableName,
						TableWalkKeyRaw callback, boolean desc, byte @Nullable [] prefix) throws Exception {
		var total = new long[1];
		var stopped = new boolean[1];
		Binary exclusiveKey = null;
		while (true) {
			var cursor = walkPage(masterAgent, masterName, databaseName, tableName, exclusiveKey, 5000, desc, prefix,
					(agent, bucket, exclusive, hasExclusive, limit) ->
							callAgentWalkKey(agent, exclusive, hasExclusive, limit, desc, prefix, bucket),
					r -> {
						var result = deliverWalkPage(r, callback, Binary::bytesUnsafe);
						total[0] += result.count;
						stopped[0] = result.stopped;
						return result;
					});
			if (stopped[0] || cursor == null)
				return total[0];
			exclusiveKey = new Binary(cursor);
		}
	}

	/** 分页遍历键。回调收到的键数组只读，最后投递的键可能与返回的游标共享数组。 */
	public @Nullable ByteBuffer walkKey(@Nullable MasterAgent masterAgent,
										String masterName, String databaseName, String tableName,
										@Nullable ByteBuffer exclusiveStartKey, int proposeLimit,
										TableWalkKeyRaw callback, boolean desc, byte @Nullable [] prefix) throws Exception {
		return walkPage(masterAgent, masterName, databaseName, tableName,
				exclusiveStartKey != null ? new Binary(exclusiveStartKey) : null, proposeLimit, desc, prefix,
				(agent, bucket, exclusive, hasExclusive, limit) ->
						callAgentWalkKey(agent, exclusive, hasExclusive, limit, desc, prefix, bucket),
				r -> deliverWalkPage(r, callback, Binary::copyIf));
	}
}
