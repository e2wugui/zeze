package Zeze.Dbh2.Master;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import Zeze.Builtin.Dbh2.Master.*;
import Zeze.Config;
import Zeze.Dbh2.Dbh2Config;
import Zeze.Net.AsyncSocket;
import Zeze.Net.Binary;
import Zeze.Net.Service;
import Zeze.Serialize.ByteBuffer;
import Zeze.Transaction.Database;
import Zeze.Transaction.DatabaseMySql;
import Zeze.Util.AutoKeyServer;
import Zeze.Util.DaemonTimer;
import Zeze.Util.OutObject;
import Zeze.Util.PropertiesHelper;
import Zeze.Util.RocksDatabase;
import Zeze.Util.Task;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.jspecify.annotations.Nullable;
import org.rocksdb.RocksDBException;

/**
 * Dbh2 Master 服务：单节点权威拓扑控制面，管理库表路由、单槽位桶迁移提交、Manager 调度与全局数据。
 */
public class Master extends AbstractMaster {
	private final ReentrantLock stateLock = new ReentrantLock();

	private static final Logger logger = LogManager.getLogger(Master.class);
	public static final String MasterDbName = "__master__";
	private static final byte[] BUCKET_ID_SEED_KEY = "__bucket_id__".getBytes(StandardCharsets.UTF_8);
	private static final byte[] MIGRATION_ID_SEED_KEY = "__migration_id__".getBytes(StandardCharsets.UTF_8);
	private static final String PORT_SEED_KEY_PREFIX = "port:";
	// 租期到期秒数（与 DatabaseMySql.OperatesMySql 保持一致），避免持锁进程崩溃导致永久死锁
	static final long LOCK_LEASE_SECONDS = 600L;

	private final ConcurrentHashMap<String, MasterDatabase> databases = new ConcurrentHashMap<>();
	private final String home;

	public static class Manager {
		public final AsyncSocket socket;
		public final BRegister.Data data;
		public double load;
		// 仅自动 Move 要求本次注册后已收到有效负载，未上报和实际零负载需区分。
		boolean loadReported;
		// 仅用于自动 Move。自上次有效报告起选中的新增副本，即使迁移失败也等下一次有效报告清零。
		private double estimatedIncomingLoad;
		public boolean ready;

		public Manager(AsyncSocket socket, BRegister.Data data) {
			this.socket = socket;
			this.data = data;
			this.ready = false;
		}

		String identity() {
			return data.getDbh2RaftAcceptorName() + "_" + data.getPort();
		}

		private double estimatedLoad() {
			return load + estimatedIncomingLoad;
		}
	}

	private final ArrayList<Manager> managers = new ArrayList<>();
	// Master 维护的活跃 CommitServer 注册表、客户端订阅者集合与单调连接高水位（防半开旧连接在较新连接关闭后复活死节点）
	private final LinkedHashMap<AsyncSocket, BCommitServerInfo.Data> commitServers = new LinkedHashMap<>();
	private final HashMap<String, Long> commitServerMaxSessionId = new HashMap<>();
	private final HashMap<String, Long> managerMaxSessionId = new HashMap<>();
	private final HashSet<AsyncSocket> commitServerSubscribers = new HashSet<>();
	private final HashSet<AsyncSocket> pendingNotifications = new HashSet<>();
	private long commitServersVersion = 0L;
	// TryLock 运行期单调租期截止点（免疫 NTP 墙钟跳变），首次访问时由持久化的 Unix 秒租期钳制初始化
	private boolean lockLeaseLoaded = false;
	private long lockExpireNanos = 0L;
	private final RocksDatabase masterDb;
	private final AutoKeyServer autoKeyServer;
	private final RocksDatabase.Table seedTable;
	private final RocksDatabase.Table zezeInstanceTable;
	private final RocksDatabase.Table zezeGlobalTable;
	private final RocksDatabase.Table zezeDataTable;
	private final Dbh2Config dbh2Config = new Dbh2Config();
	private final Config zezeConfig;

	// 周期清理超时未提交的在途迁移（仅在 CommitMigration 之前安全中止并回收孤儿目标桶）
	private final DaemonTimer staleMigrationMonitor = new DaemonTimer(
			"Zeze.Dbh2.Master.staleMigration", 60_000, this::abortStaleMigrations);

	public Dbh2Config getDbh2Config() {
		return dbh2Config;
	}

	public Config getZezeConfig() {
		return zezeConfig;
	}

	public Master(String home, Config zezeConfig) throws RocksDBException {
		this.home = home;
		this.zezeConfig = zezeConfig;
		zezeConfig.parseCustomize(dbh2Config);
		RocksDatabase openingMasterDb = null;
		try {
			openingMasterDb = new RocksDatabase(Path.of(home, MasterDbName).toString(),
					RocksDatabase.DbType.eOptimisticTransactionDb);
			masterDb = openingMasterDb;
			// 事务号段交付后即可能被桶持久化，Master 掉电后也不能重复分配。
			autoKeyServer = new AutoKeyServer(masterDb.getOrAddTable("autokey"), RocksDatabase.getSyncWriteOptions());
			seedTable = masterDb.getOrAddTable("seed");
			zezeInstanceTable = masterDb.getOrAddTable("instance");
			zezeDataTable = masterDb.getOrAddTable("data");
			zezeGlobalTable = masterDb.getOrAddTable("global");
			migrateGlobalMarker();

			var dbs = new File(home).listFiles();
			if (null != dbs) {
				for (var db : dbs) {
					if (!db.isDirectory() || db.getName().equals(MasterDbName))
						continue;
					databases.computeIfAbsent(db.getName(), dbName -> new MasterDatabase(this, dbName));
				}
			}
		} catch (Throwable ex) {
			for (var db : databases.values()) {
				try {
					db.close();
				} catch (Throwable cleanup) {
					ex.addSuppressed(cleanup);
				}
			}
			databases.clear();
			if (openingMasterDb != null) {
				try {
					openingMasterDb.close();
				} catch (Throwable cleanup) {
					ex.addSuppressed(cleanup);
				}
			}
			throw Task.forceThrow(ex);
		}
	}

	@Override
	public void RegisterProtocols(Service service) {
		super.RegisterProtocols(service);
		autoKeyServer.register(service);
	}

	private void abortStaleMigrations() {
		for (var db : databases.values()) {
			db.retryPendingDestroys();
			db.abortStaleMigrations();
		}
	}

	/** 启动超期在途迁移清理守护任务（由 Main.start() 调用，构造期不自动启动）。 */
	public void startStaleMigrationMonitor() {
		staleMigrationMonitor.start();
	}

	public String getHome() {
		return home;
	}

	public void close() {
		staleMigrationMonitor.stop();
		stateLock.lock();
		try {
			commitServerSubscribers.clear();
			pendingNotifications.clear();
		} finally {
			stateLock.unlock();
		}
		Throwable first = null;
		for (var db : databases.values()) {
			try {
				db.close();
			} catch (Throwable e) {
				logger.error("close MasterDatabase fail: {}", db.getDatabaseName(), e);
				if (first == null)
					first = e;
				else
					first.addSuppressed(e);
			}
		}
		databases.clear();
		try {
			masterDb.close();
		} catch (Throwable e) {
			logger.error("close masterDb fail", e);
			if (first == null)
				first = e;
			else
				first.addSuppressed(e);
		}
		if (first != null)
			throw Task.forceThrow(first);
	}

	public int nextBucketPortId(String acceptorName) throws RocksDBException {
		stateLock.lock();
		try {
			var seed = PropertiesHelper.getInt("Dbh2MasterDefaultBucketPortId", 10000);
			var seedKey = (PORT_SEED_KEY_PREFIX + acceptorName).getBytes(StandardCharsets.UTF_8);
			var seedValue = seedTable.get(RocksDatabase.getDefaultReadOptions(), seedKey);
			if (null != seedValue)
				seed = ByteBuffer.Wrap(seedValue).ReadInt();
			seed++;
			var bb = ByteBuffer.Allocate(5);
			bb.WriteInt(seed);
			seedTable.put(RocksDatabase.getSyncWriteOptions(), seedKey,
					0, seedKey.length, bb.Bytes, 0, bb.WriteIndex);
			return seed;
		} finally {
			stateLock.unlock();
		}
	}

	public long nextBucketId() throws RocksDBException {
		return nextSyncedLongSeed(BUCKET_ID_SEED_KEY);
	}

	public long nextMigrationId() throws RocksDBException {
		return nextSyncedLongSeed(MIGRATION_ID_SEED_KEY);
	}

	private long nextSyncedLongSeed(byte[] key) throws RocksDBException {
		stateLock.lock();
		try {
			long seed = 0L;
			var val = seedTable.get(RocksDatabase.getDefaultReadOptions(), key);
			if (null != val)
				seed = ByteBuffer.Wrap(val).ReadLong();
			seed++;
			var bb = ByteBuffer.Allocate(9);
			bb.WriteLong(seed);
			seedTable.put(RocksDatabase.getSyncWriteOptions(), key,
					0, key.length, bb.Bytes, 0, bb.WriteIndex);
			return seed;
		} finally {
			stateLock.unlock();
		}
	}

	public void tryRemoveManager(AsyncSocket manager) {
		stateLock.lock();
		try {
			for (int i = 0; i < managers.size(); ++i) {
				if (managers.get(i).socket == manager) {
					managers.remove(i);
					break;
				}
			}
		} finally {
			stateLock.unlock();
		}
	}

	/** 连接断开时统一清理 Manager、CommitServer 注册表与客户端订阅者，并在活跃协调器变化时推送通知。 */
	public void onSocketClose(AsyncSocket so) {
		tryRemoveManager(so);
		ArrayList<BCommitServerInfo.Data> activeAfter = null;
		ArrayList<AsyncSocket> subscribers = null;
		long broadcastVersion = 0L;
		stateLock.lock();
		try {
			commitServerSubscribers.remove(so);
			pendingNotifications.remove(so);
			var before = activeCommitServersLocked();
			var removed = commitServers.remove(so);
			if (removed != null && !removed.isDraining()) {
				logger.info("CommitServer disconnected: {}:{}", removed.getHost(), removed.getPort());
				var after = activeCommitServersLocked();
				if (!sameCommitServerList(before, after)) {
					broadcastVersion = ++commitServersVersion;
					activeAfter = after;
					subscribers = new ArrayList<>(commitServerSubscribers);
				}
			}
		} finally {
			stateLock.unlock();
		}
		if (activeAfter != null && subscribers != null)
			broadcastCommitServers(broadcastVersion, activeAfter, subscribers);
	}

	private ArrayList<BCommitServerInfo.Data> activeCommitServersLocked() {
		var seen = new HashSet<String>();
		var active = new ArrayList<BCommitServerInfo.Data>(commitServers.size());
		for (var info : commitServers.values()) {
			if (info.isDraining())
				continue;
			var key = info.getHost() + ':' + info.getPort();
			if (seen.add(key))
				active.add(info.copy());
		}
		return active;
	}

	private static boolean sameCommitServerList(List<BCommitServerInfo.Data> a, List<BCommitServerInfo.Data> b) {
		if (a.size() != b.size())
			return false;
		for (int i = 0; i < a.size(); ++i) {
			if (!a.get(i).getHost().equals(b.get(i).getHost()) || a.get(i).getPort() != b.get(i).getPort())
				return false;
		}
		return true;
	}

	private void broadcastCommitServers(long version, List<BCommitServerInfo.Data> active, List<AsyncSocket> subscribers) {
		if (subscribers.isEmpty())
			return;
		var notify = new NotifyCommitServers();
		notify.Argument.setVersion(version);
		for (var info : active)
			notify.Argument.getServers().add(info.copy());
		for (var sub : subscribers) {
			if (sub.isClosed())
				continue;
			try {
				if (notify.Send(sub))
					continue;
			} catch (Throwable ex) {
				logger.warn("NotifyCommitServers send fail to {}: {}", sub, ex.getMessage());
			}
			retryCommitNotification(sub);
		}
	}

	// 每条连接最多挂一个补发任务，执行时重新取最新版本，断开或关闭后停止。
	private void retryCommitNotification(AsyncSocket sub) {
		stateLock.lock();
		try {
			if (!commitServerSubscribers.contains(sub) || !pendingNotifications.add(sub))
				return;
		} finally {
			stateLock.unlock();
		}
		Zeze.Util.TaskSpec.ofAction(() -> {
			long version;
			List<BCommitServerInfo.Data> active;
			stateLock.lock();
			try {
				if (!pendingNotifications.remove(sub) || !commitServerSubscribers.contains(sub))
					return;
				version = commitServersVersion;
				active = activeCommitServersLocked();
			} finally {
				stateLock.unlock();
			}
			broadcastCommitServers(version, active, List.of(sub));
		}).name("Master.RetryCommitNotification").scheduleNow(1000);
	}

	@Override
	protected long ProcessRegisterCommitServerRequest(RegisterCommitServer r) {
		var arg = r.Argument;
		if (arg.getHost().isBlank() || arg.getPort() <= 0 || arg.getPort() > 65535)
			return Zeze.Transaction.Procedure.LogicError;
		var sender = r.getSender();
		if (sender == null)
			return 0;
		ArrayList<BCommitServerInfo.Data> activeAfter = null;
		ArrayList<AsyncSocket> subscribers = null;
		long broadcastVersion = 0L;
		boolean ignoredClosed = false;
		boolean ignoredStaleSocket = false;
		boolean ignoredRegression = false;
		var endpointKey = arg.getHost() + ':' + arg.getPort();
		stateLock.lock();
		try {
			if (sender.isClosed()) {
				ignoredClosed = true;
			} else {
				// 单调 sessionId 高水位：即使较新连接已正常关闭被 onSocketClose 移除，滞留的半开旧连接也永久无法绕过复活已排空节点
				long maxSid = commitServerMaxSessionId.getOrDefault(endpointKey, -1L);
				if (sender.getSessionId() < maxSid) {
					ignoredStaleSocket = true;
				} else {
					var existingSame = commitServers.get(sender);
					if (existingSame != null && existingSame.isDraining() && !arg.isDraining()) {
						ignoredRegression = true;
					} else {
						commitServerMaxSessionId.put(endpointKey, sender.getSessionId());
						var before = activeCommitServersLocked();
						// 若同 (host, port) 由旧连接重连注册，先清理旧连接条目避免幽灵重复
						commitServers.entrySet().removeIf(e -> e.getKey() != sender
								&& e.getValue().getHost().equals(arg.getHost())
								&& e.getValue().getPort() == arg.getPort());
						commitServers.put(sender, arg.copy());
						var after = activeCommitServersLocked();
						if (!sameCommitServerList(before, after)) {
							broadcastVersion = ++commitServersVersion;
							activeAfter = after;
							subscribers = new ArrayList<>(commitServerSubscribers);
						}
					}
				}
			}
		} finally {
			stateLock.unlock();
		}
		if (ignoredClosed)
			return 0;
		if (ignoredStaleSocket) {
			logger.warn("RegisterCommitServer ignored stale half-open socket (sid={}): {}:{}",
					sender.getSessionId(), arg.getHost(), arg.getPort());
			r.SendResult();
			return 0;
		}
		if (ignoredRegression) {
			logger.warn("RegisterCommitServer ignored draining=true->false regression on same socket: {}:{}",
					arg.getHost(), arg.getPort());
			r.SendResult();
			return 0;
		}
		logger.info("RegisterCommitServer: {}:{} draining={}", arg.getHost(), arg.getPort(), arg.isDraining());
		try {
			r.SendResult();
		} finally {
			if (activeAfter != null && subscribers != null)
				broadcastCommitServers(broadcastVersion, activeAfter, subscribers);
		}
		return 0;
	}

	@Override
	protected long ProcessSubscribeCommitServersRequest(SubscribeCommitServers r) {
		var sender = r.getSender();
		if (sender == null)
			return 0;
		stateLock.lock();
		try {
			if (sender.isClosed())
				return 0;
			commitServerSubscribers.add(sender);
			r.Result.setVersion(commitServersVersion);
			r.Result.getServers().addAll(activeCommitServersLocked());
		} finally {
			stateLock.unlock();
		}
		r.SendResult();
		return 0;
	}

	static class ManagerLoadComparator implements Comparator<Manager> {
		@Override
		public int compare(Manager o1, Manager o2) {
			return Double.compare(o1.load, o2.load);
		}
	}

	public Manager[] shadowReadyManager() {
		stateLock.lock();
		try {
			var readies = new ArrayList<Manager>();
			for (var manager : managers)
				if (manager.ready)
					readies.add(manager);
			return readies.toArray(new Manager[0]);
		} finally {
			stateLock.unlock();
		}
	}

	public ArrayList<Manager> choiceSmallLoadManagers() {
		stateLock.lock();
		try {
			Manager[] shadow = shadowReadyManager();
			Arrays.sort(shadow, new ManagerLoadComparator());
			return choiceSmallLoadManagers(shadow);
		} finally {
			stateLock.unlock();
		}
	}

	/** 在同一把锁内选址并累计预计新增负载。保留的副本已计入实测负载，选不齐副本时不累计。 */
	ArrayList<Manager> choiceBalanceMoveManagers(@Nullable AsyncSocket sender, Set<String> replicas, double bucketLoad) {
		stateLock.lock();
		try {
			var selected = new ArrayList<Manager>();
			var source = sender != null ? findManager(sender) : null;
			if (source == null || !source.ready || !source.loadReported || !replicas.contains(source.identity())
					|| !Double.isFinite(source.load) || !Double.isFinite(bucketLoad) || bucketLoad <= 0)
				return selected;
			double limit = dbh2Config.getSplitMaxManagerLoad();
			var candidates = shadowReadyManager();
			Arrays.sort(candidates, Comparator.comparingDouble(Manager::estimatedLoad));
			for (var candidate : candidates) {
				double estimated = candidate.estimatedLoad();
				if (candidate == source || !candidate.loadReported || !(estimated >= 0 && estimated < limit))
					continue;
				if (!replicas.contains(candidate.identity())
						&& estimated + bucketLoad >= Math.min(source.load, limit))
					continue;
				selected.add(candidate);
				if (selected.size() == dbh2Config.getRaftClusterCount()) {
					for (var manager : selected) {
						if (!replicas.contains(manager.identity()))
							manager.estimatedIncomingLoad += bucketLoad;
					}
					break;
				}
			}
			return selected;
		} finally {
			stateLock.unlock();
		}
	}

	static class ManagerBucketCountComparator implements Comparator<Manager> {
		@Override
		public int compare(Manager o1, Manager o2) {
			return Integer.compare(o1.data.getBucketCount(), o2.data.getBucketCount());
		}
	}

	public ArrayList<Manager> choiceManagers() {
		stateLock.lock();
		try {
			Manager[] shadow = shadowReadyManager();
			Arrays.sort(shadow, new ManagerBucketCountComparator());
			return choiceSmallLoadManagers(shadow);
		} finally {
			stateLock.unlock();
		}
	}

	public ArrayList<Manager> choiceSmallLoadManagers(Manager[] managers) {
		var result = new ArrayList<Manager>();
		var count = 0;
		for (var manager : managers) {
			if (manager.load < dbh2Config.getSplitMaxManagerLoad()) {
				result.add(manager);
				if (++count >= dbh2Config.getRaftClusterCount())
					break;
			}
		}
		return result;
	}

	public static boolean isValidTableName(@Nullable String name) {
		if (name == null || name.isEmpty() || ".".equals(name) || "..".equals(name))
			return false;
		for (int i = 0; i < name.length(); ++i) {
			char c = name.charAt(i);
			if (c == '/' || c == '\\' || c == ':' || c == '\0')
				return false;
		}
		return true;
	}

	static boolean isValidDatabaseName(@Nullable String name) {
		return isValidTableName(name) && !MasterDbName.equals(name);
	}

	@Override
	protected long ProcessCreateDatabaseRequest(CreateDatabase r) throws Exception {
		var dbNameArg = r.Argument.getDatabase();
		if (!isValidDatabaseName(dbNameArg)) {
			logger.warn("CreateDatabase rejected invalid database name: '{}'", dbNameArg);
			return errorCode(eDatabaseNotFound);
		}
		databases.computeIfAbsent(dbNameArg, dbName -> new MasterDatabase(this, dbName));
		r.SendResult();
		return 0;
	}

	@Override
	protected long ProcessCreateTableRequest(CreateTable r) throws Exception {
		var tableName = r.Argument.getTable();
		logger.info("CreateTable: db={}, table={}", r.Argument.getDatabase(), tableName);
		if (!isValidTableName(tableName)) {
			logger.warn("CreateTable rejected invalid table name: '{}'", tableName);
			return errorCode(eTableNotFound);
		}
		var database = databases.get(r.Argument.getDatabase());
		if (null == database)
			return errorCode(eDatabaseNotFound);
		var outIsNew = new OutObject<Boolean>();
		var table = database.createTable(tableName, outIsNew);
		if (null == table)
			return errorCode(eTooFewManager);
		r.Result = table.snapshot();
		if (Boolean.TRUE.equals(outIsNew.value))
			r.setResultCode(errorCode(eTableIsNew));
		r.SendResult();
		return 0;
	}

	@Override
	protected long ProcessGetBucketsRequest(GetBuckets r) throws Exception {
		var database = databases.get(r.Argument.getDatabase());
		if (null == database)
			return errorCode(eDatabaseNotFound);
		var table = database.getTable(r.Argument.getTable());
		if (null == table)
			return errorCode(eTableNotFound);
		var snapshot = table.snapshot();
		if (snapshot.getBuckets().isEmpty())
			return errorCode(eTableNotFound);
		r.Result = snapshot;
		r.SendResult();
		return 0;
	}

	@Override
	protected long ProcessBeginMigrationRequest(BeginMigration r) throws Exception {
		var database = databases.get(r.Argument.getDatabaseName());
		if (null == database)
			return errorCode(eDatabaseNotFound);
		return database.beginMigration(r);
	}

	@Override
	protected long ProcessCommitMigrationRequest(CommitMigration r) throws Exception {
		var database = databases.get(r.Argument.getDatabaseName());
		if (null == database)
			return errorCode(eDatabaseNotFound);
		return database.commitMigration(r);
	}

	@Override
	protected long ProcessAbortMigrationRequest(AbortMigration r) throws Exception {
		var database = databases.get(r.Argument.getDatabaseName());
		if (null == database)
			return errorCode(eDatabaseNotFound);
		return database.abortMigration(r);
	}

	@Override
	protected long ProcessQueryMigrationRequest(QueryMigration r) throws Exception {
		var database = databases.get(r.Argument.getDatabaseName());
		if (null == database)
			return errorCode(eDatabaseNotFound);
		return database.queryMigration(r);
	}

	@Override
	protected long ProcessRegisterRequest(Register r) throws Exception {
		if (r.Argument.getDbh2RaftAcceptorName().isBlank() || r.Argument.getPort() <= 0 || r.Argument.getPort() > 65535)
			return Zeze.Transaction.Procedure.LogicError;
		var sender = Objects.requireNonNull(r.getSender());
		var managerHostPort = r.Argument.getDbh2RaftAcceptorName() + "_" + r.Argument.getPort();
		stateLock.lock();
		try {
			if (sender.isClosed())
				return 0;
			long maxSid = managerMaxSessionId.getOrDefault(managerHostPort, -1L);
			if (sender.getSessionId() < maxSid) {
				logger.warn("Register ignored stale half-open Manager socket (sid={} < {}): {}",
						sender.getSessionId(), maxSid, managerHostPort);
				return errorCode(eManagerNotFound);
			}
			managerMaxSessionId.put(managerHostPort, sender.getSessionId());
			managers.removeIf(e -> e.socket == sender
					|| (e.data.getDbh2RaftAcceptorName() + "_" + e.data.getPort()).equals(managerHostPort));
			managers.add(new Manager(sender, r.Argument));
		} finally {
			stateLock.unlock();
		}
		var seenConfigs = new HashSet<String>();
		for (var db : databases.values()) {
			for (var table : db.getTables().entrySet()) {
				for (var raft : table.getValue().snapshotManagerRafts(managerHostPort)) {
					var concreteConfig = raft.raftConfig().replace("RaftName", raft.raftName());
					if (seenConfigs.add(concreteConfig)) {
						var dbh2Config = new BDbh2Config.Data();
						dbh2Config.setDatabase(db.getDatabaseName());
						dbh2Config.setTable(table.getKey());
						dbh2Config.setRaftConfig(concreteConfig);
						r.Result.getDbh2Configs().add(dbh2Config);
					}
				}
			}
		}
		r.SendResult();
		return 0;
	}

	private @Nullable Manager findManager(AsyncSocket sender) {
		for (var manager : managers)
			if (manager.socket == sender)
				return manager;
		return null;
	}

	public @Nullable Manager findManagerByIdentity(String managerHostPort) {
		stateLock.lock();
		try {
			for (var e : managers)
				if (e.ready && e.identity().equals(managerHostPort))
					return e;
			return null;
		} finally {
			stateLock.unlock();
		}
	}

	@Override
	protected long ProcessReportLoadRequest(ReportLoad r) throws Exception {
		stateLock.lock();
		try {
			var manager = findManager(Objects.requireNonNull(r.getSender()));
			if (null == manager)
				return errorCode(eManagerNotFound);
			var load = r.Argument.getLoad();
			manager.loadReported = Double.isFinite(load) && load >= 0;
			// 不完整报告只撤销自动 Move 资格，不能替代上次实测值或清除预计新增负载。
			if (manager.loadReported) {
				manager.load = load;
				manager.estimatedIncomingLoad = 0;
			}
			r.SendResult();
			return 0;
		} finally {
			stateLock.unlock();
		}
	}

	@Override
	protected long ProcessReportBucketCountRequest(ReportBucketCount r) throws Exception {
		stateLock.lock();
		try {
			var manager = findManager(Objects.requireNonNull(r.getSender()));
			if (null == manager)
				return errorCode(eManagerNotFound);
			manager.data.setBucketCount(r.Argument.getCount());
			r.SendResult();
			return 0;
		} finally {
			stateLock.unlock();
		}
	}

	@Override
	protected long ProcessCheckFreeManagerRequest(CheckFreeManager r) {
		var managers = choiceSmallLoadManagers();
		r.Result.setCount(managers.size());
		r.SendResult();
		return 0;
	}

	private static final byte[] emptyValue = new byte[0];

	// 旧版将全局标记与首个实例原子写入，最后一个实例退出时原子删除。
	// 无实例时保留 data 空键；已有独立标记时也不能再触碰该键。
	private void migrateGlobalMarker() throws RocksDBException {
		if (zezeGlobalTable.get(emptyValue) != null)
			return;
		try (var it = zezeInstanceTable.iterator()) {
			it.seekToFirst();
			if (!RocksDatabase.isValidOrThrow(it))
				return;
		}
		var marker = zezeDataTable.get(emptyValue);
		if (marker == null)
			throw new IllegalStateException("Dbh2 Master has registered instances but no global marker");
		try (var trans = masterDb.beginOptimisticTransaction(RocksDatabase.getSyncWriteOptions())) {
			zezeGlobalTable.put(trans, emptyValue, marker);
			zezeDataTable.delete(trans, emptyValue);
			trans.commit();
		}
	}

	@Override
	protected long ProcessSetInUseRequest(SetInUse r) throws Exception {
		r.setResultCode(errorCode(BSetInUse.eDefaultError));
		stateLock.lock();
		try (var trans = masterDb.beginOptimisticTransaction(RocksDatabase.getSyncWriteOptions())) {

			var bbKey = ByteBuffer.Allocate();
			bbKey.WriteInt(r.Argument.getLocalId());

			var existInstance = zezeInstanceTable.get(bbKey.Bytes, bbKey.ReadIndex, bbKey.size());
			if (null != existInstance) {
				r.setResultCode(errorCode(BSetInUse.eInstanceAlreadyExists));
				return errorCode(BSetInUse.eInstanceAlreadyExists);
			}
			r.setResultCode(errorCode(BSetInUse.eInsertInstanceError));
			zezeInstanceTable.put(trans, bbKey.Bytes, bbKey.ReadIndex, bbKey.size(),
					emptyValue, 0, emptyValue.length);

			var currentGlobal = zezeGlobalTable.get(emptyValue);
			if (null != currentGlobal) {
				if (0 != Arrays.compare(currentGlobal, r.Argument.getGlobal().getBytes(StandardCharsets.UTF_8))) {
					r.setResultCode(errorCode(BSetInUse.eGlobalNotSame));
					return errorCode(BSetInUse.eGlobalNotSame);
				}
			} else {
				r.setResultCode(errorCode(BSetInUse.eInsertGlobalError));
				zezeGlobalTable.put(trans, emptyValue, r.Argument.getGlobal().getBytes(StandardCharsets.UTF_8));
			}

			try (var it = zezeInstanceTable.iterator()) {
				for (it.seekToFirst(); RocksDatabase.isValidOrThrow(it); it.next()) {
					var exist = it.key();
					if (0 == Arrays.compare(bbKey.Bytes, bbKey.ReadIndex, bbKey.WriteIndex, exist, 0, exist.length))
						continue;
					if (r.Argument.getGlobal().isEmpty()) {
						r.setResultCode(errorCode(BSetInUse.eTooManyInstanceWithoutGlobal));
						return errorCode(BSetInUse.eTooManyInstanceWithoutGlobal);
					}
				}
			}
			trans.commit();
			r.setResultCode(errorCode(BSetInUse.eSuccess));
		} finally {
			stateLock.unlock();
			r.SendResult();
		}
		return 0;
	}

	@Override
	protected long ProcessClearInUseRequest(ClearInUse r) throws Exception {
		r.setResultCode(errorCode(BClearInUse.eDefaultError));
		stateLock.lock();
		try (var trans = masterDb.beginOptimisticTransaction(RocksDatabase.getSyncWriteOptions())) {

			var bbKey = ByteBuffer.Allocate();
			bbKey.WriteInt(r.Argument.getLocalId());

			r.setResultCode(errorCode(BClearInUse.eInstanceNotExists));
			zezeInstanceTable.delete(trans, bbKey.Bytes, bbKey.ReadIndex, bbKey.size());

			try (var it = zezeInstanceTable.iterator()) {
				for (it.seekToFirst(); RocksDatabase.isValidOrThrow(it); it.next()) {
					var exist = it.key();
					if (0 == Arrays.compare(bbKey.Bytes, bbKey.ReadIndex, bbKey.WriteIndex, exist, 0, exist.length))
						continue;
					trans.commit();
					r.setResultCode(errorCode(BClearInUse.eSuccess));
					return 0;
				}
			}
			zezeGlobalTable.delete(trans, emptyValue);
			trans.commit();
			r.setResultCode(errorCode(BClearInUse.eSuccess));
		} finally {
			stateLock.unlock();
			r.SendResult();
		}
		return 0;
	}

	@Override
	protected long ProcessSaveDataWithSameVersionRequest(SaveDataWithSameVersion r) throws Exception {
		r.setResultCode(errorCode(BSaveDataWithSameVersion.eDefaultError));
		stateLock.lock();
		try (var trans = masterDb.beginOptimisticTransaction(RocksDatabase.getSyncWriteOptions())) {
			var id = r.Argument.getKey();
			var exist = zezeDataTable.get(id.bytesUnsafe(), id.getOffset(), id.size());
			var bbData = ByteBuffer.Allocate();
			var newVersion = r.Argument.getVersion();
			if (null != exist) {
				var dvExist = Database.DataWithVersion.decode(exist);
				if (dvExist.version != r.Argument.getVersion()) {
					r.setResultCode(errorCode(BSaveDataWithSameVersion.eVersionMismatch));
					return errorCode(BSaveDataWithSameVersion.eVersionMismatch);
				}
				newVersion++;
				dvExist.version = newVersion;
				dvExist.data = ByteBuffer.Wrap(r.Argument.getData());
				dvExist.encode(bbData);
			} else {
				var dvInsert = new Database.DataWithVersion();
				dvInsert.version = r.Argument.getVersion();
				dvInsert.data = ByteBuffer.Wrap(r.Argument.getData());
				dvInsert.encode(bbData);
			}
			r.setResultCode(errorCode(BSaveDataWithSameVersion.eUpdateError));
			zezeDataTable.put(trans, id.bytesUnsafe(), id.getOffset(), id.size(),
					bbData.Bytes, bbData.ReadIndex, bbData.size());
			trans.commit();
			r.setResultCode(errorCode(BSaveDataWithSameVersion.eSuccess));
			r.Result.setVersion(newVersion);
			return 0;
		} finally {
			stateLock.unlock();
			r.SendResult();
		}
	}

	@Override
	protected long ProcessSetDbh2ReadyRequest(SetDbh2Ready r) throws Exception {
		stateLock.lock();
		try {
			var manager = findManager(Objects.requireNonNull(r.getSender()));
			if (null == manager)
				return errorCode(eManagerNotFound);
			manager.ready = true;
			r.SendResult();
		} finally {
			stateLock.unlock();
		}
		return 0;
	}

	@Override
	protected long ProcessGetDataWithVersionRequest(GetDataWithVersion r) throws Exception {
		stateLock.lock();
		try {
			var id = r.Argument.getKey();
			var exist = zezeDataTable.get(id.bytesUnsafe(), id.getOffset(), id.size());
			if (null == exist)
				return errorCode(BGetDataWithVersion.eDataNotExists);
			var dv = Database.DataWithVersion.decode(exist);
			r.Result.setData(new Binary(Objects.requireNonNull(dv.data)));
			r.Result.setVersion(dv.version);
			r.SendResult();
			return 0;
		} finally {
			stateLock.unlock();
		}
	}

	// version 保存 Unix 到期秒数，data 保存锁代次。释放时只清除租期，避免迟到的解锁命中新租约。
	private static long readLockId(Database.DataWithVersion record) {
		var data = record.data;
		if (data == null || data.size() == 0)
			return 0L;
		if (data.size() != Long.BYTES)
			throw new IllegalStateException("Invalid persisted Dbh2 lockId length: " + data.size());
		long id = ByteBuffer.Wrap(data).ReadLong8();
		if (id <= 0)
			throw new IllegalStateException("Invalid persisted Dbh2 lockId");
		return id;
	}

	private void saveLock(long lockId, long expireSec) throws RocksDBException {
		var record = new Database.DataWithVersion();
		var data = ByteBuffer.Allocate(Long.BYTES);
		data.WriteLong8(lockId);
		record.data = data;
		record.version = expireSec;
		var bb = ByteBuffer.encode(record);
		zezeDataTable.put(RocksDatabase.getSyncWriteOptions(), DatabaseMySql.keyOfLock, 0,
				DatabaseMySql.keyOfLock.length, bb.Bytes, bb.ReadIndex, bb.size());
	}

	long lockWallTimeMillis() {
		return System.currentTimeMillis();
	}

	@Override
	protected long ProcessTryLockRequest(TryLock r) throws Exception {
		stateLock.lock();
		try {
			// 运行期使用单调时钟 lockExpireNanos 判定锁租期（彻底免疫 NTP 跳变），
			// 同时持久化 Unix 到期秒数供 Master 重启恢复（启动首次加载将剩余租期钳制到 [0, LOCK_LEASE_SECONDS]）
			long nowNanos = System.nanoTime();
			long nowMillis = lockWallTimeMillis();
			long nowSec = nowMillis / 1000L;
			var record = Database.DataWithVersion.decode(zezeDataTable.get(DatabaseMySql.keyOfLock));
			if (!lockLeaseLoaded) {
				// 旧记录向下取整到秒，无法恢复授锁时的毫秒部分。按该秒最后一毫秒恢复，
				// 防止重启后提前授予下一代锁，同时限制时钟回拨造成的最长等待。
				long remainMillis = 0;
				if (record.version > 0 && record.version >= nowSec) {
					long seconds = Math.min(LOCK_LEASE_SECONDS, record.version - nowSec);
					remainMillis = Math.min(LOCK_LEASE_SECONDS * 1000, seconds * 1000 + 999 - nowMillis % 1000);
				}
				lockExpireNanos = nowNanos + TimeUnit.MILLISECONDS.toNanos(remainMillis);
				lockLeaseLoaded = true;
			}
			if ((lockExpireNanos - nowNanos) > 0)
				return errorCode(TryLock.eLockNotExists);

			long lockId = Math.incrementExact(readLockId(record));
			saveLock(lockId, nowSec + LOCK_LEASE_SECONDS);
			lockExpireNanos = nowNanos + TimeUnit.SECONDS.toNanos(LOCK_LEASE_SECONDS);
			r.Result.setLockId(lockId);
			r.SendResult();
			return 0;
		} finally {
			stateLock.unlock();
		}
	}

	@Override
	protected long ProcessUnLockRequest(UnLock r) throws Exception {
		stateLock.lock();
		try {
			var exist = zezeDataTable.get(DatabaseMySql.keyOfLock);
			if (exist == null)
				return errorCode(TryLock.eLockNotExists);
			var record = Database.DataWithVersion.decode(exist);
			long lockId = r.Argument.getLockId();
			if (lockId <= 0 || lockId != readLockId(record))
				return errorCode(UnLock.eLockIdMismatch);
			if (record.version != 0)
				saveLock(lockId, 0L);
			lockLeaseLoaded = true;
			lockExpireNanos = System.nanoTime();
			r.SendResult();
			return 0;
		} finally {
			stateLock.unlock();
		}
	}
}
