package Zeze.Dbh2;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Function;

import Zeze.Builtin.Dbh2.BBucketMeta;
import Zeze.Builtin.Dbh2.Commit.BPrepareBatches;
import Zeze.Builtin.Dbh2.Walk;
import Zeze.Builtin.Dbh2.WalkKey;
import Zeze.Config;
import Zeze.Dbh2.Master.MasterAgent;
import Zeze.Dbh2.Master.MasterTable;
import Zeze.IModule;
import Zeze.Net.Binary;
import Zeze.Net.ServiceConf;
import Zeze.Net.TcpSocket;
import Zeze.Raft.ProxyAgent;
import Zeze.Serialize.ByteBuffer;
import Zeze.Transaction.Procedure;
import Zeze.Transaction.TableWalkHandleRaw;
import Zeze.Transaction.TableWalkKeyRaw;
import Zeze.Util.Action2;
import Zeze.Util.AutoKey;
import Zeze.Util.KVNotNull;
import Zeze.Util.OutObject;
import Zeze.Util.ShutdownHook;
import Zeze.Util.TaskSpec;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.jspecify.annotations.Nullable;

/**
 * 这个类管理到桶的raft-client-agent。
 * 实际上不能算池子，一个桶目前考虑只建立一个实例，多线程使用时共享同一个实例。
 */
public class Dbh2AgentManager extends ReentrantLock {
	private static final Logger logger = LogManager.getLogger(Dbh2AgentManager.class);
	// 提交记录只以 tid 为键，一个协调器只能使用同一个 Master 的号段。
	private record MasterConnection(String name, MasterAgent agent, AutoKey tids) {
		MasterAgent requireAgent(String masterName) {
			if (!name.equals(masterName))
				throw new IllegalStateException("Dbh2 Master already bound to " + name + ", requested " + masterName);
			return agent;
		}
	}

	private volatile @Nullable MasterConnection master;
	// master->database->tableBuckets
	private final ConcurrentHashMap<String, ConcurrentHashMap<String, ConcurrentHashMap<String, MasterTable.Data>>>
		buckets = new ConcurrentHashMap<>();
	// 各桶的 Raft 代理。
	private final ConcurrentHashMap<String, Dbh2Agent> agents = new ConcurrentHashMap<>();
	// 记录各桶 agent 最近活跃时间，供周期任务回收不在主表缓存中且超期闲置的死桶重定向 agent
	private final ConcurrentHashMap<String, Long> agentActiveTimes = new ConcurrentHashMap<>();
	private static final long IdleAgentReclaimTimeoutMs = 10 * 60_000L; // 远大于 rpcTimeout
	private static final long CommitServerIdleAgentReclaimTimeoutMs = 30 * 60_000L; // 独立 CommitServer 无主表路由缓存，使用更长宽限避免热连接抖动
	private static final long IdleAgentReclaimPeriodMs = 60_000L;
	private volatile @Nullable Future<?> idleReclaimTask;
	// 每表 reload 单调序号（防并发 reload 乱序回包将新路由覆写回旧快照）
	private final ConcurrentHashMap<String, AtomicLong> tableReloadSeqs = new ConcurrentHashMap<>();
	private final ConcurrentHashMap<String, Long> tableAppliedReloadSeqs = new ConcurrentHashMap<>();

	private final ProxyAgent proxyAgent;
	private final Dbh2Config dbh2Config = new Dbh2Config();
	private volatile @Nullable Commit commit;
	private volatile @Nullable CommitAgent commitAgent;
	private final HashMap<String, Future<?>> refreshMasterTableTasks = new HashMap<>();
	// stop 后置位且不可复位；后台刷新任务体持管理器锁仅用于启停与清理句柄，Master RPC 在锁外执行
	private volatile boolean stopped;

	public void startRefreshMasterTable(String masterName, String databaseName, String tableName) {
		String key = masterName + '\0' + databaseName + '\0' + tableName;
		lock();
		try {
			if (stopped)
				return;
			if (refreshMasterTableTasks.containsKey(key))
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
					// 无论成败均须在锁内复位，避免异常后永久阻塞后续刷新调度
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

	public Dbh2Config getDbh2Config() {
		return dbh2Config;
	}

	public Dbh2AgentManager(@Nullable Config config) throws Exception {
		this(config, -1, false);
	}

	public Dbh2AgentManager(@Nullable Config config, int serverId) throws Exception {
		this(config, serverId, false);
	}

	/** 构造独立 CommitServer 协调器实例：始终以本地 Commit 服务端模式启动，不受客户端默认 LocalCommit=false 影响。 */
	static Dbh2AgentManager newCommitServerManager(@Nullable Config config, int serverId) throws Exception {
		return new Dbh2AgentManager(config, serverId, true);
	}

	Dbh2AgentManager(@Nullable Config config, int serverId, boolean forceLocalCommit) throws Exception {
		if (null == config)
			config = Config.load();

		config.parseCustomize(dbh2Config);
		if (forceLocalCommit)
			dbh2Config.setLocalCommit(true);
		if (serverId != -1) // 为了测试能指定一个不一样的serverId用来连续运行测试。
			config.setServerId(serverId);
		if (dbh2Config.isLocalCommit()) {
			commit = new Commit(this, config);
		} else {
			if (dbh2Config.getCommitServerHost() == null)
				throw new IllegalArgumentException("Dbh2Config LocalCommit=false requires CommitServerAddress");
			commitAgent = new CommitAgent();
		}
		proxyAgent = new ProxyAgent(dbh2Config.getRpcTimeout());
	}

	long nextTransactionId(String masterName) {
		// 独立 CommitServer 不开业务库，第一次提交时才获得 Master 地址。
		openMasterAgent(masterName);
		return nextTransactionId();
	}

	public long nextTransactionId() {
		var connection = master;
		if (connection == null || stopped)
			throw new IllegalStateException("Dbh2 Master is not open");
		return connection.tids().next();
	}

	public KVNotNull<String, Integer> commitServiceAcceptor() {
		var c = commit;
		if (c == null || stopped)
			throw new IllegalStateException("Dbh2AgentManager stopped.");
		return c.commitServiceAcceptor();
	}

	private KVNotNull<String, Integer> choiceCommitServer() {
		return KVNotNull.create(Objects.requireNonNull(dbh2Config.getCommitServerHost()), dbh2Config.getCommitServerPort());
	}

	public void commit(BPrepareBatches.Data batches) {
		if (batches.getDatas().isEmpty())
			return;
		if (stopped)
			throw new IllegalStateException("Dbh2AgentManager stopped.");
		try {
			if (dbh2Config.isLocalCommit()) {
				var c = commit;
				if (c == null)
					throw new IllegalStateException("Dbh2AgentManager stopped.");
				var rocks = c.getRocks();
				if (rocks == null)
					throw new IllegalStateException("Dbh2 CommitRocks stopped.");
				var query = c.commitServiceAcceptor();
				rocks.commit(query.getKey(), query.getValue(), batches);
				return;
			}
			var ca = commitAgent;
			if (ca == null)
				throw new IllegalStateException("Dbh2AgentManager stopped.");
			var query = choiceCommitServer();
			// 超时须覆盖服务端同步 decide 与 deliver 全流程，避免误判已提交事务失败
			var staleTables = ca.commit(query.getKey(), query.getValue(), batches, (int)dbh2Config.getCommitRpcTimeout());
			if (!staleTables.isEmpty())
				scheduleRefreshEncodedTables(staleTables);
		} catch (CommitRocks.PreCommitConflictException ex) {
			// 写路径遇分桶重定向/失配导致 PreCommitConflict 时同步刷新客户端路由，确保上层重试不再重复打向旧桶
			reloadTablesBestEffort(batches, ex.getStaleTables());
			throw ex;
		}
	}

	private void scheduleRefreshEncodedTables(Collection<String> encodedTables) {
		for (var encoded : encodedTables) {
			var parts = encoded.split("\0", 3);
			if (parts.length == 3 && !parts[0].isEmpty() && !parts[1].isEmpty() && !parts[2].isEmpty())
				startRefreshMasterTable(parts[0], parts[1], parts[2]);
		}
	}

	private void reloadTablesBestEffort(BPrepareBatches.Data batches, Collection<String> encodedStaleTables) {
		if (stopped)
			return;
		var targets = new LinkedHashSet<String>();
		if (!encodedStaleTables.isEmpty()) {
			targets.addAll(encodedStaleTables);
		} else {
			for (var pb : batches.getDatas().values()) {
				if (!pb.getMaster().isEmpty() && !pb.getDatabase().isEmpty() && !pb.getTable().isEmpty())
					targets.add(CommitRocks.encodeStaleTableKey(pb.getMaster(), pb.getDatabase(), pb.getTable()));
			}
		}
		for (var encoded : targets) {
			var parts = encoded.split("\0", 3);
			if (parts.length != 3 || parts[0].isEmpty() || parts[1].isEmpty() || parts[2].isEmpty())
				continue;
			try {
				var conn = master;
				if (conn != null && conn.name().equals(parts[0]))
					reload(conn.agent(), parts[0], parts[1], parts[2]);
				else
					startRefreshMasterTable(parts[0], parts[1], parts[2]);
			} catch (Throwable ex) {
				logger.warn("reloadTablesBestEffort fail for {}.{}: {}", parts[1], parts[2], ex.getMessage());
			}
		}
	}

	// Dbh2Agent 嵌入服务器需要初始化；
	// CommitServer 独立服务器需要初始化；
	public void start() throws Exception {
		// 先启动 proxyAgent，确保 CommitRocks 首轮异步 redo 打开桶连接时代理层已就绪
		proxyAgent.start();
		if (dbh2Config.isLocalCommit()) {
			//noinspection DataFlowIssue
			commit.start();
			logger.info("Dbh2 local commit query endpoint: {}", commitServiceAcceptor());
		} else {
			//noinspection DataFlowIssue
			commitAgent.startAndWaitConnectionReady();
		}
		ShutdownHook.add(this, this::stop);
	}

	public void stop() throws Exception {
		boolean alreadyStopped;
		ArrayList<Future<?>> refreshTasks;
		Future<?> reclaimTask;
		MasterConnection connection;
		ArrayList<Dbh2Agent> agentsSnapshot;
		Commit commitSnapshot;
		CommitAgent commitAgentSnapshot;
		// 仅持锁置 stopped 并摘取句柄快照；严禁持管理器锁调用 commit.stop() -> redoDaemon.stop()，
		// 否则在途 redo worker 调用 openBucket() 获取本锁将触发 ABBA 死锁（阻塞长达 125s）。
		lock();
		try {
			alreadyStopped = stopped;
			stopped = true;
			refreshTasks = new ArrayList<>(refreshMasterTableTasks.values());
			refreshMasterTableTasks.clear();
			reclaimTask = idleReclaimTask;
			idleReclaimTask = null;
			connection = master;
			master = null;
			agentsSnapshot = new ArrayList<>(agents.values());
			agents.clear();
			agentActiveTimes.clear();
			buckets.clear();
			commitSnapshot = commit;
			commit = null;
			commitAgentSnapshot = commitAgent;
			commitAgent = null;
		} finally {
			unlock();
		}

		for (var refreshTask : refreshTasks)
			refreshTask.cancel(false);
		if (null != reclaimTask)
			reclaimTask.cancel(false);
		ShutdownHook.remove(this);
		// 逐项独立清理并在全部结束后重抛首个异常，避免单步失败导致其余连接或任务泄漏
		Exception first = null;
		if (!alreadyStopped) {
			try {
				proxyAgent.stop();
			} catch (Exception e) {
				first = e;
				logger.error("stop proxyAgent fail", e);
			}
		}
		if (connection != null) {
			try {
				connection.agent().stop();
			} catch (Exception e) {
				if (null == first)
					first = e;
				logger.error("stop masterAgent fail", e);
			}
		}
		for (var da : agentsSnapshot) {
			try {
				da.close();
			} catch (Exception e) {
				if (null == first)
					first = e;
				logger.error("stop agent fail", e);
			}
		}
		if (null != commitSnapshot) {
			try {
				commitSnapshot.stop();
			} catch (Exception e) {
				if (null == first)
					first = e;
				logger.error("stop commit fail", e);
			}
		}
		if (null != commitAgentSnapshot) {
			try {
				commitAgentSnapshot.stop();
			} catch (Exception e) {
				if (null == first)
					first = e;
				logger.error("stop commitAgent fail", e);
			}
		}
		if (null != first)
			throw first;
	}

	public MasterAgent openMasterAgent(String masterName) {
		if (stopped)
			throw new IllegalStateException("Dbh2AgentManager stopped.");
		var connection = master;
		if (connection != null)
			return connection.requireAgent(masterName);
		// 锁外建连，发布前复查 stopped 和并发建连的结果。
		var config1 = new Config();
		var serviceConf = new ServiceConf();
		int separator = masterName.lastIndexOf('_');
		if (separator <= 0)
			throw new IllegalArgumentException("Invalid Dbh2 Master: " + masterName);
		config1.getServiceConfMap().put(MasterAgent.eServiceName, serviceConf);
		serviceConf.tryGetOrAddConnector(masterName.substring(0, separator),
				Integer.parseInt(masterName.substring(separator + 1)), true, null);
		var newAgent = new MasterAgent(config1);
		newAgent.startAndWaitConnectionReady();
		lock();
		try {
			if (stopped) {
				newAgent.stop();
				throw new IllegalStateException("Dbh2AgentManager stopped.");
			}
			connection = master;
			if (connection != null) {
				newAgent.stop();
				return connection.requireAgent(masterName);
			}
			master = new MasterConnection(masterName, newAgent, newAgent.getAutoKey("Dbh2.TransactionId"));
			return newAgent;
		} finally {
			unlock();
		}
	}

	public MasterAgent openDatabase(
		String masterName,
		String databaseName) {
		var master = openMasterAgent(masterName);
		master.createDatabase(databaseName);
		return master;
	}

	public boolean createTable(
		@Nullable MasterAgent masterAgent, String masterName,
		String databaseName, String tableName) {
		var out = new OutObject<MasterTable.Data>();
		//noinspection DataFlowIssue
		var isNew = masterAgent.createTable(databaseName, tableName, out);
		putBuckets(Objects.requireNonNull(out.value), masterName, databaseName, tableName);
		return isNew;
	}

	public void createTableAsync(
		@Nullable MasterAgent masterAgent, String masterName,
		String databaseName, String tableName,
		Action2<Integer, Boolean> callback) {
		logger.info("createTableAsync: db={}, table={}", databaseName, tableName);
		Objects.requireNonNull(masterAgent).createTableAsync(databaseName, tableName, (rc, isNew, masterTable) -> {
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
		});
	}

	public void dumpAgents() {
		System.out.println("dump agents ...");
		for (var e : agents.keySet())
			System.out.println(e);
	}

	// 按表缓存 MasterTable 快照；建表窗口期返回的空快照不入缓存，待建表完成后再拉取
	private MasterTable.Data getBucketsCached(
		@Nullable MasterAgent masterAgent, ConcurrentHashMap<String, MasterTable.Data> database,
		String databaseName, String tableName) {
		var table = database.get(tableName);
		if (null != table)
			return table;
		// getBuckets 为阻塞 RPC，避免放入 computeIfAbsent 持桶锁
		//noinspection DataFlowIssue
		table = masterAgent.getBuckets(databaseName, tableName);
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

	public MasterTable.Data getTableBucketsSnapshot(
			@Nullable MasterAgent masterAgent, String masterName,
			String databaseName, String tableName) {
		var master = buckets.computeIfAbsent(masterName, __ -> new ConcurrentHashMap<>());
		var database = master.computeIfAbsent(databaseName, __ -> new ConcurrentHashMap<>());
		var table = getBucketsCached(masterAgent, database, databaseName, tableName);
		if (table.getBuckets().isEmpty())
			throw tableNotReady(databaseName, tableName);
		return table;
	}

	public String locateBucket(
		@Nullable MasterAgent masterAgent, String masterName,
		String databaseName, String tableName,
		Binary key) {
		var table = getTableBucketsSnapshot(masterAgent, masterName, databaseName, tableName);
		var bucket = table.locate(key);
		if (null == bucket)
			throw tableNotReady(databaseName, tableName);
		return bucket.getRaftConfig();
	}

	public Iterator<BBucketMeta.Data> locateBucketIterator(
		@Nullable MasterAgent masterAgent, String masterName,
		String databaseName, String tableName,
		Binary key, boolean desc) {
		var master = buckets.computeIfAbsent(masterName, __ -> new ConcurrentHashMap<>());
		var database = master.computeIfAbsent(databaseName, __ -> new ConcurrentHashMap<>());
		var table = getBucketsCached(masterAgent, database, databaseName, tableName);
		if (table.getBuckets().isEmpty())
			throw tableNotReady(databaseName, tableName);
		// 从 key 所在桶（含）开始迭代：asc 向后，desc 向前（空 key 表示全表降序）
		if (desc)
			return key.size() == 0
				? table.getBuckets().descendingMap().values().iterator()
				: table.getBuckets().headMap(key, true).descendingMap().values().iterator();
		return table.tailMap(key).values().iterator();
	}

	public Dbh2Agent openBucket(String raftString) {
		if (stopped)
			throw new IllegalStateException("Dbh2AgentManager stopped.");
		// 热路径无锁查找：避免高频 2PC 读写在全局管理器锁上串行化
		var agent = agents.get(raftString);
		if (agent != null) {
			agentActiveTimes.put(raftString, System.currentTimeMillis());
			startIdleReclaim();
			return agent;
		}
		// 锁外构造 Dbh2Agent（含配置解析与网络启动），发布阶段再加锁检查 stopped 与 CAS 去重，输者锁外关闭
		logger.info("openBucket: new Dbh2Agent: {}", raftString);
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
				logger.warn("openBucket close loser/stopped agent fail: {}", raftString, ex);
			}
			if (winner == null)
				throw new IllegalStateException("Dbh2AgentManager stopped.");
		}
		startIdleReclaim();
		return winner;
	}

	// 周期回收惰性启动，stop 时取消
	private void startIdleReclaim() {
		if (null != idleReclaimTask)
			return;
		lock();
		try {
			if (null == idleReclaimTask && !stopped)
				idleReclaimTask = TaskSpec.ofAction(this::reclaimIdleAgents)
					.schedulePeriodNow(IdleAgentReclaimPeriodMs, IdleAgentReclaimPeriodMs);
		} finally {
			unlock();
		}
	}

	// 回收不在主表缓存中且闲置超过阈值的死桶重定向 agent（仅跳过在役主表成员与近期活跃实例，锁外关闭避免长阻塞）
	private void reclaimIdleAgents() {
		// stop 持本锁取消并等待回收任务，任务体使用 tryLock 避免死锁
		if (!tryLock())
			return;
		var toClose = new ArrayList<Dbh2Agent>();
		try {
			if (stopped)
				return;
			var now = System.currentTimeMillis();
			var mainRafts = new HashSet<String>();
			for (var master : buckets.values())
				for (var database : master.values())
					for (var table : database.values())
						for (var bucket : table.buckets())
							mainRafts.add(bucket.getRaftConfig());
			long idleTimeoutMs = mainRafts.isEmpty() ? CommitServerIdleAgentReclaimTimeoutMs : IdleAgentReclaimTimeoutMs;
			for (var e : agents.entrySet()) {
				var raft = e.getKey();
				if (mainRafts.contains(raft))
					continue;
				var active = agentActiveTimes.get(raft);
				if (null == active || now - active < idleTimeoutMs)
					continue;
				var agent = agents.remove(raft);
				if (null != agent) {
					agentActiveTimes.remove(raft);
					logger.info("reclaim idle dead-bucket agent: {} idleMs={}", raft, now - active);
					toClose.add(agent);
				}
			}
		} finally {
			unlock();
		}
		for (var agent : toClose) {
			try {
				agent.close();
			} catch (Exception ex) {
				logger.error("reclaim idle agent close fail: {}", agent.getRaftConfigString(), ex);
			}
		}
	}

	private static String tableKey(String masterName, String databaseName, String tableName) {
		return masterName + '\0' + databaseName + '\0' + tableName;
	}

	public void reload(
		@Nullable MasterAgent masterAgent, String masterName,
		String databaseName, String tableName) {
		if (stopped)
			throw new IllegalStateException("Dbh2AgentManager stopped.");
		var tKey = tableKey(masterName, databaseName, tableName);
		long seq = tableReloadSeqs.computeIfAbsent(tKey, __ -> new AtomicLong()).incrementAndGet();
		// 锁外执行 Master RPC，防止网络阻塞时卡死 stop() 无法关闭 masterAgent
		//noinspection DataFlowIssue
		var masterTable = masterAgent.getBuckets(databaseName, tableName);
		logger.info("reload ... master={} db={} table={} buckets={}",
				masterName, databaseName, tableName, masterTable);
		putBucketsInternal(Objects.requireNonNull(masterTable), masterName, databaseName, tableName, seq);
	}

	public void putBuckets(
		MasterTable.Data buckets,
		String masterName,
		String databaseName,
		String tableName) {
		var tKey = tableKey(masterName, databaseName, tableName);
		long seq = tableReloadSeqs.computeIfAbsent(tKey, __ -> new AtomicLong()).incrementAndGet();
		putBucketsInternal(buckets, masterName, databaseName, tableName, seq);
	}

	private void putBucketsInternal(
		MasterTable.Data buckets,
		String masterName,
		String databaseName,
		String tableName,
		long seq) {
		if (buckets.getBuckets().isEmpty()) {
			logger.warn("putBuckets ignored empty snapshot: master={} db={} table={}",
					masterName, databaseName, tableName);
			return;
		}
		var tKey = tableKey(masterName, databaseName, tableName);
		lock();
		try {
			if (stopped)
				throw new IllegalStateException("Dbh2AgentManager stopped.");
			var prevApplied = tableAppliedReloadSeqs.get(tKey);
			if (prevApplied != null && seq < prevApplied)
				return; // 丢弃乱序迟到的旧 reload 快照
			tableAppliedReloadSeqs.put(tKey, seq);
			var master = this.buckets.computeIfAbsent(masterName, __ -> new ConcurrentHashMap<>());
			var database = master.computeIfAbsent(databaseName, __ -> new ConcurrentHashMap<>());
			// 仅更新路由表；旧桶 agent 留给 reclaimIdleAgents 延迟回收，严禁立即 close 斩断在途 2PC Prepare/Commit/Undo RPC
			database.put(tableName, buckets);
		} finally {
			unlock();
		}
	}

	// 把全局游标换算成针对目标桶的游标：桶外时asc从桶头、desc从桶尾开始；
	// 返回null表示该桶整体已在游标走过的范围内，跳过。
	private static @Nullable Binary bucketExclusive(Binary exclusiveKey, BBucketMeta.Data bucket, boolean desc) {
		if (exclusiveKey.size() == 0)
			return Binary.Empty;
		if (desc) {
			// desc交付严格小于游标的key：游标<=keyFirst时本桶无keyFirst..游标之间的可交付key，整桶跳过。
			if (exclusiveKey.compareTo(bucket.getKeyFirst()) <= 0)
				return null;
			var keyLast = bucket.getKeyLast();
			return keyLast.size() > 0 && exclusiveKey.compareTo(keyLast) >= 0 ? Binary.Empty : exclusiveKey;
		}
		if (exclusiveKey.compareTo(bucket.getKeyFirst()) < 0)
			return Binary.Empty;
		return bucket.getKeyLast().size() > 0 && exclusiveKey.compareTo(bucket.getKeyLast()) >= 0 ? null : exclusiveKey;
	}

	// 一页抓取结果：refused表示分桶拒绝需重定位；count为本页交付条数；lastKey为最后交付key（count>0时有效）。
	private record FetchResult(boolean refused,
							   boolean bucketEnd,
							   boolean stopped,
							   int count,
							   @Nullable Binary lastKey) {
	}

	private static final FetchResult REFUSED = new FetchResult(true, false, false, 0, null);

	private static FetchResult deliverWalkPage(Walk r, TableWalkHandleRaw callback,
											   Function<Binary, byte[]> callbackBytes) throws Exception {
		if (r.Result.isBucketRefuse())
			return REFUSED;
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
		return new FetchResult(false, r.Result.isBucketEnd(), stopped, count, lastKey);
	}

	private static FetchResult deliverWalkPage(WalkKey r, TableWalkKeyRaw callback,
											   Function<Binary, byte[]> callbackBytes) throws Exception {
		if (r.Result.isBucketRefuse())
			return REFUSED;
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
		return new FetchResult(false, r.Result.isBucketEnd(), stopped, count, lastKey);
	}

	@FunctionalInterface
	private interface PageFetcher {
		FetchResult fetch(Dbh2Agent agent, BBucketMeta.Data bucket, Binary exclusiveKey, int limit) throws Exception;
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

	// 抓取一页（可跨桶）：从exclusiveKey起按方向交付最多proposeLimit条（交付由fetcher执行），
	// 返回下一页游标；null表示全表走完。
	private @Nullable ByteBuffer walkPage(@Nullable MasterAgent masterAgent, String masterName, String databaseName, String tableName,
										  Binary exclusiveKey, int proposeLimit, boolean desc, byte @Nullable [] prefix,
										  PageFetcher fetch) throws Exception {
		var prefixBin = prefix != null && prefix.length > 0 ? new Binary(prefix) : null;
		var prefixUpper = prefixBin != null ? prefixUpperBound(prefix) : null;
		var locateKey = locateStartKeyForWalk(exclusiveKey, desc, prefixBin, prefixUpper);
		var bucketIt = locateBucketIterator(masterAgent, masterName, databaseName, tableName, locateKey, desc);
		if (!bucketIt.hasNext())
			return null;
		var bucket = bucketIt.next();
		var limit = proposeLimit;
		// 连续 refused 重定向上限 256 次，fetch 成功即清零，防止表路由长期陈旧导致死循环
		var refusedCount = 0;
		while (true) {
			if (isBucketPastPrefixRange(bucket, desc, prefixBin, prefixUpper))
				return null;
			var exclusiveForBucket = bucketExclusive(exclusiveKey, bucket, desc);
			if (exclusiveForBucket == null) {
				// 桶整体已在游标走过的范围：跳过。
				if (!bucketIt.hasNext())
					return null;
				bucket = bucketIt.next();
				continue;
			}
			var result = fetch.fetch(openBucket(bucket.getRaftConfig()), bucket, exclusiveForBucket, limit);
			if (result.refused) {
				if (++refusedCount > 255)
					throw new RuntimeException("walkPage bucket refused too many redirect: master="
						+ masterName + " database=" + databaseName + " table=" + tableName
						+ " refusedCount=" + refusedCount);
				if (refusedCount > 1) {
					try {
						Thread.sleep(Math.min(100L, refusedCount * 10L));
					} catch (InterruptedException ex) {
						Thread.currentThread().interrupt();
						throw new RuntimeException("walkPage interrupted during bucket refuse retry", ex);
					}
				}
				// 分桶后本地路由过期，重新装载并重定位
				reload(masterAgent, masterName, databaseName, tableName);
				locateKey = locateStartKeyForWalk(exclusiveKey, desc, prefixBin, prefixUpper);
				bucketIt = locateBucketIterator(masterAgent, masterName, databaseName, tableName, locateKey, desc);
				if (bucketIt.hasNext()) {
					bucket = bucketIt.next();
					continue;
				}
				return null;
			}
			refusedCount = 0;
			if (result.stopped)
				return ByteBuffer.Wrap(Objects.requireNonNull(result.lastKey));
			if (result.lastKey != null) {
				exclusiveKey = result.lastKey;
				limit -= result.count;
				if (limit <= 0)
					return ByteBuffer.Wrap(exclusiveKey); // 页满
			}
			if (!result.bucketEnd && result.count > 0) {
				// 非桶尾但未填满页（服务端不会发生，防御）：返回游标，避免死循环。
				return ByteBuffer.Wrap(exclusiveKey);
			}
			// 桶尾或空页：推进到下一个桶继续填页，全部桶走完才算表尾。
			if (!bucketIt.hasNext())
				return null;
			bucket = bucketIt.next();
		}
	}

	public long walk(@Nullable MasterAgent masterAgent,
					 String masterName, String databaseName, String tableName,
					 TableWalkHandleRaw callback,
					 boolean desc,
					 byte @Nullable [] prefix) throws Exception {
		var total = new long[1];
		var stopped = new boolean[1];
		var exclusiveKey = Binary.Empty;
		while (true) {
			var cursor = walkPage(masterAgent, masterName, databaseName, tableName, exclusiveKey, 5000, desc, prefix,
				(agent, bucket, exclusive, limit) -> {
					var r = agent.walk(exclusive, limit, desc, prefix, bucket.getKeyFirst(), bucket.getKeyLast());
					// 重发命中服务端去重存根返回 RaftApplied，结果完整可直接交付
					if (r.getResultCode() != 0 && r.getResultCode() != Zeze.Transaction.Procedure.RaftApplied)
						throw new RuntimeException("walk result=" + IModule.getErrorCode(r.getResultCode()));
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

	public @Nullable ByteBuffer walk(@Nullable MasterAgent masterAgent,
									 String masterName, String databaseName, String tableName,
									 @Nullable ByteBuffer exclusiveStartKey, int proposeLimit,
									 TableWalkHandleRaw callback,
									 boolean desc,
									 byte @Nullable [] prefix) throws Exception {
		return walkPage(masterAgent, masterName, databaseName, tableName,
			exclusiveStartKey != null ? new Binary(exclusiveStartKey) : Binary.Empty, proposeLimit, desc, prefix,
			(agent, bucket, exclusive, limit) -> {
				var r = agent.walk(exclusive, limit, desc, prefix, bucket.getKeyFirst(), bucket.getKeyLast());
				// 重发命中服务端去重存根返回 RaftApplied，结果完整可直接交付
				if (r.getResultCode() != 0 && r.getResultCode() != Zeze.Transaction.Procedure.RaftApplied)
					throw new RuntimeException("walk result=" + IModule.getErrorCode(r.getResultCode()));
				return deliverWalkPage(r, callback, Binary::copyIf);
			});
	}

	public long walkKey(@Nullable MasterAgent masterAgent,
						String masterName, String databaseName, String tableName,
						TableWalkKeyRaw callback,
						boolean desc,
						byte @Nullable [] prefix) throws Exception {
		var total = new long[1];
		var stopped = new boolean[1];
		var exclusiveKey = Binary.Empty;
		while (true) {
			var cursor = walkPage(masterAgent, masterName, databaseName, tableName, exclusiveKey, 5000, desc, prefix,
				(agent, bucket, exclusive, limit) -> {
					var r = agent.walkKey(exclusive, limit, desc, prefix, bucket.getKeyFirst(), bucket.getKeyLast());
					// 重发命中服务端去重存根返回 RaftApplied，结果完整可直接交付
					if (r.getResultCode() != 0 && r.getResultCode() != Zeze.Transaction.Procedure.RaftApplied)
						throw new RuntimeException("walkKey result=" + IModule.getErrorCode(r.getResultCode()));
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

	public @Nullable ByteBuffer walkKey(@Nullable MasterAgent masterAgent,
										String masterName, String databaseName, String tableName,
										@Nullable ByteBuffer exclusiveStartKey, int proposeLimit,
										TableWalkKeyRaw callback,
										boolean desc,
										byte @Nullable [] prefix) throws Exception {
		return walkPage(masterAgent, masterName, databaseName, tableName,
			exclusiveStartKey != null ? new Binary(exclusiveStartKey) : Binary.Empty, proposeLimit, desc, prefix,
			(agent, bucket, exclusive, limit) -> {
				var r = agent.walkKey(exclusive, limit, desc, prefix, bucket.getKeyFirst(), bucket.getKeyLast());
				// 重发命中服务端去重存根返回 RaftApplied，结果完整可直接交付
				if (r.getResultCode() != 0 && r.getResultCode() != Zeze.Transaction.Procedure.RaftApplied)
					throw new RuntimeException("walkKey result=" + IModule.getErrorCode(r.getResultCode()));
				return deliverWalkPage(r, callback, Binary::copyIf);
			});
	}
}
