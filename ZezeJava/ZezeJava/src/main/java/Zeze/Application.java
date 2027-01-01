package Zeze;

import java.util.Objects;

import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.nio.charset.Charset;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Properties;
import java.util.TimeZone;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.IntConsumer;

import Zeze.Arch.ProviderApp;
import Zeze.Arch.RedirectBase;
import Zeze.Component.AutoKey;
import Zeze.Component.DelayRemove;
import Zeze.Component.SafeBatch;
import Zeze.Component.Takeover;
import Zeze.Component.Timer;
import Zeze.Metadata.Schema;
import Zeze.Metadata.SchemaManager;
import Zeze.Metadata.SchemaSnapshot;
import Zeze.Netty.HttpSession;
import Zeze.Serialize.ByteBuffer;
import Zeze.Services.Daemon;
import Zeze.Services.GlobalCoordinatorWithRaftAgent;
import Zeze.Services.ServiceManager.AbstractAgent;
import Zeze.Services.ServiceManager.Agent;
import Zeze.Services.ServiceManagerAgentWithRaft;
import Zeze.Transaction.AchillesHeelDaemon;
import Zeze.Transaction.Checkpoint;
import Zeze.Transaction.Database;
import Zeze.Transaction.DatabaseProvider;
import Zeze.Transaction.DatabaseRelationalMapping;
import Zeze.Transaction.DatabaseRocksDb;
import Zeze.Transaction.DispatchMode;
import Zeze.Transaction.GlobalAgent;
import Zeze.Transaction.IGlobalAgent;
import Zeze.Transaction.Locks;
import Zeze.Transaction.Procedure;
import Zeze.Transaction.ProcedureLockWatcher;
import Zeze.Transaction.Table;
import Zeze.Transaction.TableKey;
import Zeze.Transaction.Transaction;
import Zeze.Transaction.TransactionLevel;
import Zeze.Util.Action0;
import Zeze.Util.Cleanup;
import Zeze.Util.BootClock;
import Zeze.Util.DeadlockBreaker;
import Zeze.Util.FileMutex;
import Zeze.Util.FuncLong;
import Zeze.Util.LongConcurrentHashMap;
import Zeze.Util.ShutdownHook;
import Zeze.Util.Str;
import Zeze.Util.Task;
import Zeze.Util.TaskOneByOneByKey;
import Zeze.Util.TaskSpec;
import Zeze.Util.ZezeCounter;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.jspecify.annotations.Nullable;
import org.jetbrains.annotations.UnmodifiableView;

/**
 * Zeze 应用核心：组装数据库、表、锁、组件（Timer/AutoKey/Queue 等）与服务管理器，编排 start/stop 生命周期。
 */
public final class Application extends ReentrantLock {
	static final Logger logger = LogManager.getLogger(Application.class);

	// 终检点后等待在飞flush归零/被中断时重join检查点线程的上限，超时告警继续关库。
	private static final long CHECKPOINT_DRAIN_TIMEOUT_MILLIS = 30_000;
	private static final SecureRandom instanceIdRandom = new SecureRandom();

	/**
	 * 仅在单测通过 {@link #setHaltHandlerForTest(IntConsumer)} 拦截 {@code Runtime.halt} 时抛出，
	 * 保证被拦截的 halt 路径与生产 {@code Runtime.getRuntime().halt()} 一样立即中止后续执行。
	 */
	public static final class LeaseHaltedError extends Error {
		private final int exitCode;

		public LeaseHaltedError(int exitCode, String message) {
			super(message);
			this.exitCode = exitCode;
		}

		public int getExitCode() {
			return exitCode;
		}
	}

	private final String projectName;
	private final Config conf;
	private final long instanceId;
	private final long exitedInstanceId;
	private volatile IntConsumer haltHandler = Runtime.getRuntime()::halt;
	private volatile boolean customHaltHandler;
	private final AtomicBoolean halted = new AtomicBoolean();
	private final HashMap<String, Database> databases = new LinkedHashMap<>();
	private final EnumMap<Config.DbType, DatabaseProvider> databaseProviders = new EnumMap<>(Config.DbType.class);
	private final @Nullable DatabaseRocksDb localDatabase;
	private @Nullable FileMutex localDatabaseMutex;
	private final ArrayList<Database> startedDatabases = new ArrayList<>();
	private final ArrayList<Database> databasesInUse = new ArrayList<>(); // 仅记录本实例成功取得的启动登记。
	private final LongConcurrentHashMap<Table> tables = new LongConcurrentHashMap<>();
	private final ConcurrentHashMap<String, Table> tableNameMap = new ConcurrentHashMap<>();
	private final Locks locks = new Locks();
	private final @Nullable AbstractAgent serviceManager;
	private AutoKey.@Nullable Module autoKey;
	private @Nullable Timer timer;
	private @Nullable SafeBatch safeBatch;
	private Zeze.Collections.Queue.@Nullable Module queueModule;
	private @Nullable DelayRemove delayRemove;
	private volatile @Nullable Takeover takeover;
	private @Nullable IGlobalAgent globalAgent;
	private @Nullable AchillesHeelDaemon achillesHeelDaemon;
	private @Nullable DeadlockBreaker deadlockBreaker;
	// stop 置 null 后需立即对事务/Reduce 线程可见，防止终检点后继续登记脏集。
	private volatile @Nullable Checkpoint checkpoint;
	private @Nullable Future<?> flushWhenReduceTimerTask;
	private final SchemaManager schemas;
	private final ProcedureLockWatcher procedureLockWatcher;

	public enum StartState {
		eUninitialized,
		eStarting,
		eStarted,
		eStopping,
		eStopped, // 终态，构造期组件已拆除，实例不可复用。
	}

	private volatile StartState startState = StartState.eUninitialized;
	private @Nullable RedirectBase redirect;

	public RedirectBase requireRedirect() {
		var r = redirect;
		if (r == null)
			throw new IllegalStateException("Application redirect is not initialized");
		return r;
	}

	private final @Nullable AppBase appBase;
	private @Nullable ProviderApp providerApp;
	private final AtomicReference<@Nullable HttpSession> httpSession = new AtomicReference<>();

	// 停机持有 Application 锁等待租约守护线程，守护线程提交检点不能再请求该锁。
	private final Object checkpointGate = new Object();
	private @Nullable Future<?> checkpointFuture;

	private static final ConcurrentHashMap<String, Application> instances = new ConcurrentHashMap<>();

	public static @Nullable Application getAppInstance(String projectName) {
		return instances.get(projectName);
	}

	public ProcedureLockWatcher getProcedureLockWatcher() {
		return procedureLockWatcher;
	}

	DatabaseProvider getDatabaseProvider(Config.DbType type) {
		return databaseProviders.computeIfAbsent(type, DatabaseProvider::load);
	}

	public Application(String solutionName) throws Exception {
		this(solutionName, null);
	}

	public static @Nullable AbstractAgent createServiceManager(Config conf,
															   String raftSessionNamePrefix) throws Exception {
		return switch (conf.getServiceManager()) {
			case "raft" -> {
				var smConf = conf.getServiceManagerConf();
				if (smConf == null)
					throw new IllegalStateException("ServiceManager=raft requires a ServiceManagerConf node");
				yield new ServiceManagerAgentWithRaft(conf, raftSessionNamePrefix + "#" + conf.getServerId());
			}
			case "disable" -> null;
			default -> new Agent(conf);
		};
	}

	public Application(String projectName, @Nullable Config config) throws Exception {
		this(projectName, config, null);
	}

	/** 构造期间只保存归属，不回调尚未完成构造的 App。 */
	public Application(String projectName, @Nullable Config config, @Nullable AppBase appBase) throws Exception {
		this.appBase = appBase;
		this.projectName = projectName;
		conf = config != null ? config : Config.load();
		schemas = new SchemaManager(new ApplicationSchemaStore());
		if (conf.getServerId() > 0x3FFF) // 16383 encoded size = 2 bytes
			throw new IllegalStateException("serverId too big. > 16383.");
		long propInstanceId = Long.getLong(Daemon.propertyNameInstanceId, 0L);
		if (propInstanceId == 0L) {
			do
				propInstanceId = instanceIdRandom.nextLong();
			while (propInstanceId == 0L);
		}
		this.instanceId = propInstanceId;
		this.exitedInstanceId = Long.getLong(Daemon.propertyNameExitedInstanceId, 0L);
		procedureLockWatcher = new ProcedureLockWatcher(this);

		serviceManager = createServiceManager(conf, projectName);
		conf.createDatabase(this, databases);
		localDatabase = isNoDatabase() ? null
				: (DatabaseRocksDb)getDatabase(Config.localDatabaseName(conf.getServerId()));
		if (!isNoDatabase()) {
			autoKey = new AutoKey.Module(this);
			queueModule = new Zeze.Collections.Queue.Module(this);
			delayRemove = new DelayRemove(this);
			takeover = new Takeover(this);
		}
	}

	public @Nullable AppBase getAppBase() {
		return appBase;
	}

	/** 会话表和过期定时器按应用唯一，生命周期由 HttpServer 管理。 */
	public @Nullable HttpSession getHttpSession() {
		return httpSession.get();
	}

	public void attachHttpSession(HttpSession session) {
		var existing = httpSession.compareAndExchange(null, session);
		if (existing != null && existing != session)
			throw new IllegalStateException("Another HttpSession is already active");
	}

	public void detachHttpSession(HttpSession session) {
		httpSession.compareAndSet(session, null);
	}

	public @Nullable ProviderApp getProviderApp() {
		return providerApp;
	}

	/** 每个实例只允许在启动前附着一次。构造失败后不可复用部分登记的表和扩展。 */
	public void attachProvider(ProviderApp provider) {
		lock();
		try {
			if (provider.zeze != this)
				throw new IllegalArgumentException("Provider belongs to a different Application");
			if (startState != StartState.eUninitialized || providerApp != null)
				throw new IllegalStateException("Provider must be attached once before startup");
			providerApp = provider;
			redirect = new RedirectBase(provider);
			if (!isNoDatabase()) {
				try {
					timer = Timer.create(this);
					safeBatch = new SafeBatch(this);
				} catch (Throwable failure) {
					startState = StartState.eStopped;
					throw failure;
				}
			}
		} finally {
			unlock();
		}
	}

	public boolean isNoDatabase() {
		return conf.isNoDatabase() || conf.getServerId() < 0;
	}

	public HashMap<String, Database> getDatabases() {
		return databases;
	}

	public Config getConfig() {
		return conf;
	}

	public boolean isStart() {
		return startState == StartState.eStarted;
	}

	public @Nullable AbstractAgent getServiceManager() {
		return serviceManager;
	}

	public AbstractAgent requireServiceManager() {
		var sm = serviceManager;
		if (sm == null)
			throw new IllegalStateException("Application ServiceManager is not initialized");
		return sm;
	}

	// 未启用 GlobalCoordinator 时返回 null。
	public @Nullable IGlobalAgent getGlobalAgent() {
		return globalAgent;
	}

	// 未启动或停机时返回 null。
	public @Nullable Checkpoint getCheckpoint() {
		return checkpoint;
	}

	public Locks getLocks() {
		return locks;
	}

	/** 当前装配的只读快照，供开表使用。 */
	public @Nullable SchemaSnapshot getSchemaSnapshot() {
		return schemas.current();
	}

	/** 最近一次预检或发布读到的数据库快照，可能包含本次未装配的表。 */
	public @Nullable SchemaSnapshot getStoredSchema() {
		return schemas.stored();
	}

	public void registerExtensions(java.util.List<Schema.Extension> definitions) {
		lock();
		try {
			if (startState != StartState.eUninitialized)
				throw new IllegalStateException("Register dynamic extensions before startup");
			schemas.registerExtensions(definitions);
		} finally {
			unlock();
		}
	}

	/** 供框架测试在启动前注入手写结构。 */
	void setSchemas(SchemaSnapshot manual) {
		lock();
		try {
			if (startState != StartState.eUninitialized)
				throw new IllegalStateException("Set manual schemas before startup");
			schemas.setManual(manual);
		} finally {
			unlock();
		}
	}

	public String getProjectName() {
		return projectName;
	}

	/** 进程实例唯一标识（优先沿用 Daemon 注入值，否则由密码学随机数生成非 0 64-bit 值）。 */
	public long getInstanceId() {
		return instanceId;
	}

	/** 外部 Daemon 确认已退出的上一代子进程实例标识（死亡证明；非 Daemon 重启为 0）。 */
	public long getExitedInstanceId() {
		return exitedInstanceId;
	}

	/** 仅供同 JVM 对抗测试拦截 Runtime.halt；传 null 恢复默认 JVM halt。 */
	public void setHaltHandlerForTest(@Nullable IntConsumer handler) {
		if (handler == null) {
			customHaltHandler = false;
			haltHandler = Runtime.getRuntime()::halt;
			halted.set(false);
		} else {
			halted.set(false);
			haltHandler = handler;
			customHaltHandler = true;
		}
	}

	public boolean isHalted() {
		return halted.get();
	}

	/**
	 * 范式 D 不可逆立即熔断：生产环境直接 {@link Runtime#halt(int)}（永不正常返回，并发线程全部阻断）；
	 * 测试环境回调已注册拦截器并抛出 {@link LeaseHaltedError} 阻止调用方继续执行。
	 */
	public void haltNow(int exitCode, String reason) {
		fatalStopping = true;
		// 必须在长达 200ms 的日志刷盘窗口之前立即将 globalAgent 摘要置为 tainted，阻断一切并发读旁路与刷盘！
		var ga = globalAgent;
		if (ga != null)
			ga.markSummaryTainted();
		if (halted.compareAndSet(false, true)) {
			if (!customHaltHandler) {
				try {
					// 兜底硬杀看门狗：防止日志刷盘阻塞磁盘/锁导致 Runtime.halt 被无限推迟。
					// 线程资源耗尽时 watchdog.start() 可能抛 OOM，必须保护在 try 内并由 finally 保证必然 halt。
					try {
						var watchdog = Thread.ofPlatform().daemon(true).name("HaltNowWatchdog").unstarted(() -> {
							try {
								Thread.sleep(200);
							} catch (InterruptedException ignored) {
							}
							Runtime.getRuntime().halt(exitCode);
						});
						watchdog.start();
					} catch (Throwable ignored) {
					}
					try {
						logger.fatal("HALT NOW serverId={} instanceId={} exitCode={} reason={}",
								conf.getServerId(), instanceId, exitCode, reason);
					} catch (Throwable ignored) {
					}
					try {
						LogManager.shutdown();
					} catch (Throwable ignored) {
					}
				} finally {
					Runtime.getRuntime().halt(exitCode);
				}
			} else {
				try {
					logger.fatal("HALT NOW serverId={} instanceId={} exitCode={} reason={}",
							conf.getServerId(), instanceId, exitCode, reason);
				} catch (Throwable ignored) {
				}
				haltHandler.accept(exitCode);
			}
		}
		if (customHaltHandler)
			throw new LeaseHaltedError(exitCode, reason);
		// 生产环境下败者线程绝不允许正常返回越过门禁，挂起直至胜者/看门狗终止进程。
		for (; ; )
			java.util.concurrent.locks.LockSupport.park();
	}

	public @Nullable AchillesHeelDaemon getAchillesHeelDaemon() {
		return achillesHeelDaemon;
	}

	public Database addTable(String dbName, Table table) {
		var db = databaseForTable(dbName, table);
		// 先通过 ID/名称唯一性校验再发布索引，避免失败时留下半注册状态。
		// 调用方持 Application 锁或处于单线程启动期。
		if (tables.containsKey(table.getId()))
			throw new IllegalStateException("duplicate table id=" + table.getId());
		if (tableNameMap.containsKey(table.getName()))
			throw new IllegalStateException("duplicate table name=" + table.getName());
		db.addTable(table);
		TableKey.tables.put(table.getId(), table.getName());
		tables.put(table.getId(), table);
		tableNameMap.put(table.getName(), table);
		return db;
	}

	private Database databaseForTable(String dbName, Table table) {
		if (table.isMemory() && localDatabase != null)
			return localDatabase;
		var database = getDatabase(dbName);
		if (database == localDatabase)
			throw new IllegalStateException("reserved database name=" + dbName);
		return database;
	}

	public StartState getStartState() {
		return startState;
	}

	private void openCheckedTable(Database database, Table table, Schema.TableDef definition) {
		try {
			var operations = lockDefaultDatabase();
			try {
				schemas.openTable(table.getName(), definition, (pending, previous) -> {
					database.openDynamicTable(this, table, pending, previous);
					if (database instanceof DatabaseRelationalMapping && table.isRelationalMapping())
						table.tryAlter();
				});
			} finally {
				operations.unlock();
			}
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			throw new IllegalStateException(e);
		} catch (Exception e) {
			throw Zeze.Util.Task.forceThrow(e);
		}
	}

	public void openDynamicTable(String dbName, Table table) {
		var definition = Schema.tableDefOf(table);
		lock();
		try {
			var previousName = TableKey.tables.get(table.getId());
			var database = addTable(dbName, table);
			try {
				if (definition == null || table.isMemory())
					database.openDynamicTable(this, table);
				else
					openCheckedTable(database, table, definition);
			} catch (Throwable failure) {
				tables.remove(table.getId(), table);
				tableNameMap.remove(table.getName(), table);
				if (previousName != null)
					TableKey.tables.replace(table.getId(), table.getName(), previousName);
				else
					TableKey.tables.remove(table.getId(), table.getName());
				new Cleanup(failure).run(() -> database.removeTable(table));
				throw failure;
			}
		} finally {
			unlock();
		}
	}

	/**
	 * 反注册尚未打开或已关闭的表。内存表也能和持久化表共享脏记录集，统一由 Application 在最终检查点后关闭，
	 * 模块应在 stop() 返回后再反注册。重复反注册或传入同 ID 的其他实例无效。
	 */
	public void removeTable(String dbName, Table table) {
		// stop 持锁等待在飞提交，提交线程不能在此反过来等待 stop。
		if (tables.get(table.getId()) != table)
			return;
		checkTableRemoval(table);
		lock();
		try {
			if (tables.get(table.getId()) != table)
				return;
			checkTableRemoval(table); // 与 start/openDynamicTable 串行后复查。
			var db = databaseForTable(dbName, table);
			// 停机时 Database.close 已经清空库内索引。
			if (startState != StartState.eStopping && startState != StartState.eStopped
					&& db.getTable(table.getName()) != table)
				throw new IllegalArgumentException("wrong database for table=" + table.getName());
			tables.remove(table.getId(), table);
			tableNameMap.remove(table.getName(), table);
			db.removeTable(table);
		} finally {
			unlock();
		}
	}

	private static void checkTableRemoval(Table table) {
		if (table.isOpen())
			throw new IllegalStateException("Cannot unregister open table " + table.getName()
					+ " before Application.stop() completes");
	}

	public @Nullable Table getTable(int id) {
		return tables.get(id);
	}

	public @Nullable Table getTable(String name) {
		return tableNameMap.get(name);
	}

	public @UnmodifiableView Map<String, Table> getTables() {
		return Collections.unmodifiableMap(tableNameMap);
	}

	public Database getDatabase(String name) {
		var db = databases.get(name);
		if (db == null)
			throw new IllegalStateException("database not exist name=" + name);
		return db;
	}

	public AutoKey getAutoKey(String name) {
		var ak = autoKey;
		if (ak == null)
			throw new IllegalStateException("Application AutoKey is not initialized");
		return ak.getOrAdd(name);
	}

	public Timer getTimer() {
		var t = timer;
		if (t == null)
			throw new IllegalStateException("Application Timer is not initialized or has been removed");
		return t;
	}

	public @Nullable Timer getTimerOrNull() {
		return timer;
	}

	public SafeBatch getSafeBatch() {
		var sb = safeBatch;
		if (sb == null)
			throw new IllegalStateException("Application SafeBatch is not initialized or has been removed");
		return sb;
	}

	public @Nullable SafeBatch getSafeBatchOrNull() {
		return safeBatch;
	}

	public Zeze.Collections.Queue.Module getQueueModule() {
		var qm = queueModule;
		if (qm == null)
			throw new IllegalStateException("Application QueueModule is not initialized or has been removed");
		return qm;
	}


	public DelayRemove getDelayRemove() {
		var dr = delayRemove;
		if (dr == null)
			throw new IllegalStateException("Application DelayRemove is not initialized or has been removed");
		return dr;
	}

	public Takeover getTakeover() {
		var tk = takeover;
		if (tk == null)
			throw new IllegalStateException("Application Takeover is not initialized or has been removed");
		return tk;
	}

	public @Nullable Takeover getTakeoverOrNull() {
		return takeover;
	}

	public Procedure newProcedure(FuncLong action, @Nullable String actionName) {
		return newProcedure(action, actionName, TransactionLevel.Serializable);
	}

	public Procedure newProcedure(FuncLong action, @Nullable String actionName,
								  @Nullable TransactionLevel level) {
		if (!isStart()) {
			throw new IllegalStateException("App Not Start: " + startState
				+ ", action=" + (actionName != null && !actionName.isEmpty() ? actionName : action.getClass()));
		}
		return new Procedure(this, action, actionName, level);
	}

	public void endStart() {
		if (delayRemove != null)
			delayRemove.continueJobs();
	}

	// 检查数据库元数据兼容性，暂不发布新元数据。
	void assembleAndPrecheckSchema() throws Exception {
		schemas.prepare(tableNameMap.values());
	}

	void publishSchema() throws Exception {
		schemas.publish();
	}

	private final class ApplicationSchemaStore implements SchemaManager.Store {
		private Database.Operates operations() {
			return getDatabase(conf.getDefaultTableConf().getDatabaseName()).requireDirectOperates();
		}

		private ByteBuffer key() {
			return ByteBuffer.encodeString("zeze.Schemas.V4." + conf.getServerId());
		}

		@Override
		public long appVersion() {
			return conf.getAppVersion();
		}

		@Override
		public boolean allowReuseVariableIdWithSameType() {
			return conf.getAllowSchemasReuseVariableIdWithSameType();
		}

		@Override
		public SchemaManager.@Nullable StoredData read() {
			var stored = operations().getDataWithVersion(key());
			return stored != null && stored.data != null
					? new SchemaManager.StoredData(stored.data, stored.version) : null;
		}

		@Override
		public boolean compareAndSave(ByteBuffer data, long expectedVersion) {
			var versionRc = operations().saveDataWithSameVersion(key(), data, expectedVersion);
			return versionRc == null || versionRc.getValue();
		}

		@Override
		public void backupTable(String tableName, int previousVersion) throws Exception {
			var table = getTable(tableName);
			if (table != null && table.isMemory())
				return;
			var db = table != null ? registeredDatabase(table)
					: getDatabase(conf.getTableConf(tableName).getDatabaseName());
			db.renameTable(tableName, "zeze_backup_" + tableName + "_" + previousVersion);
		}

		@Override
		public String description() {
			return "serverId=" + conf.getServerId();
		}

		// 预检早于 Table.open()，此时 Table.getDatabase() 尚不可用。动态表也可能沿用模板的选库配置。
		private Database registeredDatabase(Table table) {
			for (var db : databases.values()) {
				if (db.getTable(table.getName()) == table)
					return db;
			}
			throw new IllegalStateException("No registered database for table " + table.getName());
		}
	}

	private Database.Operates lockDefaultDatabase() throws InterruptedException {
		var operations = getDatabase(conf.getDefaultTableConf().getDatabaseName()).requireDirectOperates();
		while (!operations.tryLock()) {
			logger.info("lock default database fail. sleep and try again...");
			//noinspection BusyWait
			Thread.sleep(1000);
		}
		return operations;
	}

	private void atomicOpenDatabase() throws Exception {
		var operations = lockDefaultDatabase();
		try {
			assembleAndPrecheckSchema();
			openDatabases();
			alterRelationalTables();
			publishSchema();
		} finally {
			operations.unlock();
		}
	}

	private void openDatabases() throws Exception {
		for (var e : databases.entrySet()) {
			var timeBegin = System.nanoTime();
			var db = e.getValue();
			db.open(this);
			logger.info("open {} tables from database '{}' ({} ms)",
				db.getTables().size(), e.getKey(), (System.nanoTime() - timeBegin) / 1_000_000);
		}
	}

	private void alterRelationalTables() {
		for (var db : databases.values()) {
			if (!(db instanceof DatabaseRelationalMapping))
				continue;
			for (var table : db.getTables()) {
				if (!table.isRelationalMapping())
					continue;
				table.tryAlter();
			}
		}
	}

	private static final AtomicReference<@Nullable String> lastStartupClasspath = new AtomicReference<>();

	public static void logSystemProperties() {
		logSystemProperties(true);
	}

	private static void logSystemProperties(boolean explicit) {
		var rt = Runtime.getRuntime();
		logger.info("java.version={}; os={},{},{}; cpu.cores={}; jvm.heap={}/{}M; file.encoding={}; timezone.offset={}",
			System.getProperty("java.version"), System.getProperty("os.name"), System.getProperty("os.version"),
			System.getProperty("os.arch"), rt.availableProcessors(), rt.totalMemory() >> 20,
			rt.maxMemory() >> 20, Charset.defaultCharset().displayName(), TimeZone.getDefault().getRawOffset());
		logger.info("user.name={}; user.dir={}", System.getProperty("user.name"), System.getProperty("user.dir"));
		// 同一 JVM 启动多个实例时，长类路径只在变化时重复打印。显式诊断始终输出全文。
		var classpath = System.getProperty("java.class.path");
		if (explicit || (logger.isInfoEnabled() && !Objects.equals(lastStartupClasspath.getAndSet(classpath), classpath)))
			logger.info("java.class.path={}", classpath);
		logger.info("sun.java.command={}", System.getProperty("sun.java.command"));
		int i = 0;
		for (var arg : ManagementFactory.getRuntimeMXBean().getInputArguments())
			logger.info("jvm.arg[{}]={}", i++, arg);
	}

	public static boolean logZezeVersion() throws IOException {
		var logged = false;
		var urls = Application.class.getClassLoader().getResources("zeze.git.properties");
		while (urls.hasMoreElements()) {
			try (var is = urls.nextElement().openStream()) {
				var p = new Properties();
				p.load(is);
				logger.log(logged ? Level.WARN : Level.INFO, "Zeze Version={}, BuildTime={}, Rev={}",
					p.getProperty("git.build.version"), p.getProperty("git.build.time"),
					p.getProperty("git.commit.id.full"));
				logged = true;
			}
		}
		return logged;
	}

	void shutdown() throws Exception {
		stop();
	}

	private void addShutdownHook() {
		ShutdownHook.add(this, () -> {
			logger.info("zeze({}) ShutdownHook begin", this.projectName);
			shutdown();
			logger.info("zeze({}) ShutdownHook end", this.projectName);
		});
	}

	public void start() throws Exception {
		if (appBase != null)
			appBase.start();
		else
			startRuntime();
	}

	void startRuntime() throws Exception {
		lock();
		try {
			if (startState == StartState.eStarted)
				return;
			if (startState != StartState.eUninitialized)
				throw new IllegalStateException("Application '" + getProjectName()
					+ " startState = " + startState);
			startState = StartState.eStarting;

			try {
				startUnderLock();
			} catch (Throwable failure) {
				// 启动失败也按正常停机顺序释放已取得的资源。
				new Cleanup(failure).run(this::stopRuntime);
				throw failure;
			}

			startState = StartState.eStarted;

			if (null != instances.putIfAbsent(getProjectName(), this))
				logger.warn("Project {} already exists", getProjectName());
		} finally {
			unlock();
		}
	}

	/** 停机须在事务及其回调之外执行。 */
	public void stop() throws Exception {
		if (appBase != null)
			appBase.stop();
		else
			stopRuntime();
	}

	static void checkStopAllowed() {
		// 必须在加锁前拒绝，另一停机线程可能正持锁等待当前提交结束。
		if (Transaction.getCurrent() != null)
			throw new IllegalStateException("Application.stop() must run outside a transaction and its callbacks");
	}

	void stopRuntime() throws Exception {
		checkStopAllowed();
		lock();
		try {
			if (startState == StartState.eStopped || startState == StartState.eStopping)
				return;
			var errors = new Cleanup();
			try {
				if (startState != StartState.eUninitialized)
					stopUnderLock(errors);
			} finally {
				clearTablesOnStop();
				startState = StartState.eStopped;
			}
			errors.throwIfFailed();
		} finally {
			unlock();
		}
	}

	// 由公开 start/stop 持有 Application 的原有锁后调用。
	private void startUnderLock() throws Exception {
		schemas.activateExtensions();
		// JVM 共享运行环境，由进程管理，单个 Application.stop 不关闭。
		Task.tryInitThreadPool(conf, null, null);
		ZezeCounter.tryInit();
		logSystemProperties(false);
		logZezeVersion();
		var serverId = conf.getServerId();
		logger.info("Start ServerId={}", serverId);

		var hasDatabase = !isNoDatabase();
		if (hasDatabase) {
			for (var provider : databaseProviders.values())
				provider.start();
			for (var db : databases.values()) {
				if (db != localDatabase)
					startDatabase(db);
			}
			if ("true".equalsIgnoreCase(System.getProperty(Daemon.propertyNameClearInUse))) {
				conf.clearInUse(startedDatabases);
			}

			for (var db : startedDatabases) {
				db.requireDirectOperates().setInUse(serverId, conf.getGlobalCoordinatorHostNameOrAddress());
				databasesInUse.add(db);
			}
			addShutdownHook();

			if (localDatabase != null)
				openLocalDatabase(localDatabase);
		} else {
			addShutdownHook();
		}

		var serviceManagerConf = conf.getServiceConf(Agent.defaultServiceName);
		// Raft SM 地址来自 raftXml，无 ServiceConf 节点时也需启动。
		var isRaftServiceManager = "raft".equals(conf.getServiceManager());
		if ((serviceManagerConf != null || isRaftServiceManager) && serviceManager != null) {
			serviceManager.start();
			try {
				serviceManager.waitReady();
			} catch (Exception ex) {
				// Raft 首次选主可能导致等待失败，重试一次。
				//noinspection ConstantValue
				if (ex instanceof InterruptedException)
					Thread.currentThread().interrupt();
				serviceManager.waitReady();
			}
		}

		if (hasDatabase) {
			atomicOpenDatabase();

			var hosts = Str.trim(conf.getGlobalCoordinatorHostNameOrAddress().split(";"));
			if (hosts.length > 0) {
				// 范式 D 多 GS 强校验（覆盖异步、同步与 Raft GlobalCoordinator）：禁止无数据库栅栏能力的远端存储（如 TiKV Raw 模式）
				for (var db : databases.values()) {
					if (!db.isLocalSingleProcess() && !db.supportsLeaseFence()) {
						throw new IllegalStateException(
								"Database does not support Paradigm-D lease fence under multi-GS GlobalCoordinator: "
										+ db.getDatabaseUrl());
					}
				}
			}

			// Checkpoint 与 DeadlockBreaker 先于 GlobalCoordinator 连接就绪，确保早期分片立即可受 AchillesHeelDaemon 守护。
			deadlockBreaker = new DeadlockBreaker(this);
			var cp = new Checkpoint(this, conf.getCheckpointMode(), databases.values(), serverId);
			checkpoint = cp;
			cp.start(conf.getCheckpointPeriod());

			if (hosts.length > 0) {
				var isRaft = hosts[0].endsWith(".xml");
				if (!isRaft) {
					var impl = new GlobalAgent(this, hosts, conf.getGlobalCoordinatorPort());
					globalAgent = impl;
					achillesHeelDaemon = new AchillesHeelDaemon(this, impl.getAgents());
					achillesHeelDaemon.startThreadDaemonEarly();
					impl.start();
				} else {
					var impl = new GlobalCoordinatorWithRaftAgent(this, hosts);
					globalAgent = impl;
					achillesHeelDaemon = new AchillesHeelDaemon(this, impl.getAgents());
					achillesHeelDaemon.startThreadDaemonEarly();
					impl.start();
				}
			}

			// 外部监管确认（ProcessDaemon）及兜底启动。
			if (achillesHeelDaemon != null)
				achillesHeelDaemon.start();

			// 启动返回前完成租约 claim，依赖已建立的 Checkpoint；后续组件通过 addScope 注册。
			var tk = takeover;
			if (tk != null) {
				tk.start();
				// 会话断开时 SM 广播 Suspect，触发故障接管。
				var sm = serviceManager;
				if (sm != null)
					sm.setOnSuspect(deadServerId -> tk.tryTransfer(deadServerId));
			}

			var dr = delayRemove;
			if (dr != null)
				dr.start();
			if (timer != null)
				timer.loadCustomClassAnd();
			if (deadlockBreaker != null)
				deadlockBreaker.start();
		}
	}

	private void stopUnderLock(Cleanup errors) {
		Future<?> running;
		synchronized (checkpointGate) {
			startState = StartState.eStopping;
			running = checkpointFuture;
			checkpointFuture = null;
		}
		// 只移除本实例的注册，避免删除同名实例。
		instances.remove(getProjectName(), this);

		if (running != null) {
			// 检查点任务失败不能中断后续停机步骤。
			errors.run(running::get);
		}

		if (deadlockBreaker != null) {
			errors.run(deadlockBreaker::shutdown);
			deadlockBreaker = null;
		}

		errors.run(() -> ShutdownHook.remove(this));
		logger.info("Stop ServerId={}", conf.getServerId());

		var tk = takeover;
		if (tk != null) // 早期释放：正常关闭刷新租约宽限期，一个TTL后可被接管（缩容；数据库尚未关闭）。
			errors.run(tk::release);

		// 先停止事务生产组件并等待在途任务，再进入 DRAINING 关提交闸门、完成终检点，最后撤销 GlobalCoordinator 权限。
		// 整个排空与终检点期间 AchillesHeelDaemon 保持存活，确保若停机挂起超过租约仍会立即熔断！
		if (delayRemove != null) {
			errors.run(delayRemove::stop);
			delayRemove = null;
		}

		if (safeBatch != null) {
			errors.run(safeBatch::stop);
			safeBatch = null;
		}
		if (timer != null) {
			errors.run(timer::stop);
			timer = null;
		}

		if (globalAgent != null)
			errors.run(globalAgent::beginDraining);

		if (globalAgent != null && checkpoint != null)
			errors.run(this::checkpointRun);

		var cp = checkpoint;
		boolean flushDrainedCleanly = true;
		if (cp != null) {
			// 先撤销入口，再由 stopAndJoin 关闸排空提交，避免终检点遗漏迟到的脏集。
			checkpoint = null;
			var cpDrained = new boolean[]{true};
			errors.run(() -> {
				try {
					cp.stopAndJoin();
				} catch (Throwable ex) {
					cpDrained[0] = false;
					// 中断后线程可能仍在 flush，关库前有界重等。
					logger.error("checkpoint stopAndJoin interrupted/failed, bounded re-join before close", ex);
					cp.joinIgnoreInterrupt(CHECKPOINT_DRAIN_TIMEOUT_MILLIS);
				}
			});
			if (!cpDrained[0])
				flushDrainedCleanly = false;
			// 同时等待业务线程和 Reduce 发起的 flush，避免关库与 RocksDB 事务并发。
			if (!cp.waitNoActiveFlush(CHECKPOINT_DRAIN_TIMEOUT_MILLIS)) {
				flushDrainedCleanly = false;
				logger.error("checkpoint active flush not drained in {}ms, refuse NormalClose to keep DB lease fence",
						CHECKPOINT_DRAIN_TIMEOUT_MILLIS);
			}
			if (cp.hasUnresolvedDirtySets()) {
				flushDrainedCleanly = false;
				logger.error("checkpoint left unresolved dirty record sets on stop, refuse NormalClose to keep DB lease fence");
			}
		}

		if (flushWhenReduceTimerTask != null) {
			var task = flushWhenReduceTimerTask;
			errors.run(() -> task.cancel(false));
			flushWhenReduceTimerTask = null;
		}

		if (globalAgent != null) {
			var ga = globalAgent;
			if (!flushDrainedCleanly) {
				// 存在在途/未排空落盘时严禁发 NormalClose 跳过 DB 栅栏吊销，必须先污点熔断再关闭连接
				errors.run(() -> ga.markAllTaintedAndHalt(
						"Application.stop checkpoint flush not cleanly drained"));
			}
			errors.run(ga::stop);
		}

		// 确认 NormalClose 交权完成（RELEASED）后再停止守护线程。
		if (achillesHeelDaemon != null) {
			errors.run(achillesHeelDaemon::stopAndJoin);
			achillesHeelDaemon = null;
		}

		if (serviceManager != null)
			errors.run(serviceManager::close);

		boolean leaseTaintedOnStop = globalAgent != null && globalAgent.isAnyLeaseTainted();
		if (!isHalted() && !leaseTaintedOnStop)
			clearOwnedDatabaseRegistrations(errors);
		else
			databasesInUse.clear();

		try {
			for (var database : startedDatabases.reversed()) {
				errors.run(() -> {
					database.close();
					if (database == localDatabase && localDatabaseMutex != null)
						LocalDatabaseDirectory.deleteOwned(Path.of(database.getDatabaseUrl()));
				});
			}
		} finally {
			// 推迟置空 globalAgent 至全部数据库/TableX.cache 关闭后，确保停服窗口内并发读仍经由 RELEASED 门禁 fail-closed
			globalAgent = null;
			startedDatabases.clear();
			if (localDatabaseMutex != null) {
				errors.run(localDatabaseMutex::close);
				localDatabaseMutex = null;
			}
		}

		for (var provider : new ArrayList<>(databaseProviders.values()).reversed())
			errors.run(provider::stop);
		databaseProviders.clear();
	}

	// 停机时 Database.close 已统一关表，这里只清空应用表索引和内置模块引用。
	private void clearTablesOnStop() {
		httpSession.set(null);
		tables.clear();
		tableNameMap.clear();
		queueModule = null;
		autoKey = null;
		takeover = null;
	}

	private void openLocalDatabase(DatabaseRocksDb database) throws IOException, InterruptedException {
		var directory = database.getDatabaseUrl();
		var mutex = FileMutex.acquire(directory + ".lock",
			"zeze_local dir (serverId=" + conf.getServerId() + ")");
		try {
			LocalDatabaseDirectory.prepare(Path.of(directory));
		} catch (Throwable failure) {
			mutex.close();
			throw failure;
		}
		localDatabaseMutex = mutex;
		startDatabase(database);
	}

	private void startDatabase(Database database) {
		// Database.start 负责自身的部分启动失败，成功后才移交给 Application。
		database.start();
		startedDatabases.add(database);
	}

	private void clearOwnedDatabaseRegistrations(Cleanup errors) {
		for (int i = databasesInUse.size() - 1; i >= 0; --i) {
			var database = databasesInUse.get(i);
			errors.run(() -> {
				database.requireDirectOperates().clearInUse(
					conf.getServerId(), conf.getGlobalCoordinatorHostNameOrAddress());
			});
		}
		databasesInUse.clear();
	}

	public void checkpointRun() {
		// 单次快照读取，避免 stop 在判空与调用间清空字段。
		var cp = checkpoint;
		if (cp != null)
			cp.runOnce();
	}

	private volatile boolean fatalStopping;

	public boolean isFatalStopping() {
		return fatalStopping;
	}

	/**
	 * 在现有 GlobalCoordinator 权限预算内停止提交、排空并重试保存；watchdog 须先于锁与 I/O 启动。
	 * 截止时间固定，不随心跳续期；不发送 NormalClose，由 Reduce 或 GlobalCoordinator 超时回收权限。
	 *
	 * @apiNote 框架内部致命退出专用入口，业务代码禁止直接调用；调用后不可逆置 {@code fatalStopping=true}
	 * 并最终直接调用 {@link Runtime#halt(int)}（跳过 JVM shutdown hook）。
	 */
	public static void haltAfterCheckpoint(Application zeze, int exitCode) {
		long remaining = HALT_DEADLINE_MS;
		var global = zeze.getGlobalAgent();
		if (global != null) {
			if (global.isAnyLeaseTainted()) {
				zeze.haltNow(exitCode, "haltAfterCheckpoint lease already tainted");
				return;
			}
			long deadline = global.getMinLeaseDeadlineBootNanos();
			if (deadline != Long.MAX_VALUE) {
				long nowBoot = BootClock.bootTimeNanos();
				// 严防并发 taint 将 deadline 置为 Long.MIN_VALUE 后减法有符号下溢反转成正数！
				if (deadline == Long.MIN_VALUE || nowBoot >= deadline) {
					remaining = 0L;
				} else {
					long leaseRemainMs = TimeUnit.NANOSECONDS.toMillis(deadline - nowBoot);
					remaining = Math.min(remaining, leaseRemainMs);
				}
			}
		}
		zeze.fatalStopping = true;
		// 权限已过期时不得继续保存。
		if (remaining <= 0) {
			zeze.haltNow(exitCode, "haltAfterCheckpoint deadline/lease expired");
			return;
		}
		haltWithDeadline(remaining, () -> {
			var cp = zeze.getCheckpoint();
			if (cp != null)
				cp.saveBeforeFatalExit();
		}, () -> zeze.haltNow(exitCode, "haltAfterCheckpoint completed/timeout"));
		// 即使 HaltDeadlineWatchdog 抢先赢得本地 CAS 正处于 200ms 日志刷盘窗口，调用线程也绝不可正常返回
		zeze.haltNow(exitCode, "haltAfterCheckpoint ensure non-return");
	}

	/** 最终保存上限，包含在现有权限释放预算内。 */
	public static final long HALT_DEADLINE_MS = 30_000;

	/** 主路径尽力保存，独立 watchdog 保证按时终止；CAS 保证终止动作至多执行一次。 */
	static void haltWithDeadline(long deadlineMs, Action0 bestEffort, Runnable halt) {
		var halted = new java.util.concurrent.atomic.AtomicBoolean();
		Runnable haltOnce = () -> {
			if (halted.compareAndSet(false, true))
				halt.run();
		};
		var watchdog = Thread.ofPlatform().daemon(true).name("HaltDeadlineWatchdog").unstarted(() -> {
			try {
				Thread.sleep(deadlineMs);
			} catch (InterruptedException ignored) {
				return; // 主路径已先完成终止动作
			}
			haltOnce.run();
		});
		try {
			watchdog.start();
		} catch (Throwable startError) {
			haltOnce.run();
			return;
		}
		try {
			bestEffort.run();
		} catch (Throwable ex) {
			try {
				logger.fatal("haltWithDeadline best effort fail", ex);
			} catch (Throwable ignored) {
			}
		}
		haltOnce.run();
		watchdog.interrupt(); // 主路径已完成终止动作。
	}

	public void checkpointRunThread() {
		synchronized (checkpointGate) {
			var cp = checkpoint;
			var f = checkpointFuture;
			// 任务可能在 submit 返回前完成，不能由任务清空字段。
			if (startState == StartState.eStarted && cp != null && (f == null || f.isDone()))
				checkpointFuture = TaskSpec.ofAction(cp::runOnce)
					.name("CheckpointRunThread").submitNow();
		}
	}

	/** @deprecated 请直接使用 {@link Task#getOneByOne()}。 */
	@Deprecated
	@SuppressWarnings("MethodMayBeStatic")
	public TaskOneByOneByKey getTaskOneByOneByKey() {
		return Task.getOneByOne();
	}

	/**
	 * @deprecated 请使用 {@code TaskSpec.ofProcedure(newProcedure(func, actionName)).executeOneByOne(oneByOneKey)}。
	 */
	@Deprecated
	public void runTaskOneByOneByKey(Object oneByOneKey, @Nullable String actionName, FuncLong func) {
		TaskSpec.ofProcedure(newProcedure(func, actionName))
			.dispatchMode(DispatchMode.Normal).executeOneByOne(oneByOneKey);
	}

	/**
	 * @deprecated 请使用 {@code TaskSpec.ofProcedure(newProcedure(func, actionName)).executeOneByOne(oneByOneKey)}。
	 */
	@Deprecated
	public void runTaskOneByOneByKey(int oneByOneKey, @Nullable String actionName, FuncLong func) {
		TaskSpec.ofProcedure(newProcedure(func, actionName))
			.dispatchMode(DispatchMode.Normal).executeOneByOne(oneByOneKey);
	}

	/**
	 * @deprecated 请使用 {@code TaskSpec.ofProcedure(newProcedure(func, actionName)).executeOneByOne(oneByOneKey)}。
	 */
	@Deprecated
	public void runTaskOneByOneByKey(long oneByOneKey, @Nullable String actionName, FuncLong func) {
		TaskSpec.ofProcedure(newProcedure(func, actionName))
			.dispatchMode(DispatchMode.Normal).executeOneByOne(oneByOneKey);
	}
}
