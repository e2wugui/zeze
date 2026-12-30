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
import java.util.ServiceLoader;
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
import Zeze.Metadata.SchemaAssembler;
import Zeze.Metadata.SchemaCompatibility;
import Zeze.Metadata.SchemaSnapshot;
import Zeze.Metadata.SchemaCodecV4;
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
import Zeze.Transaction.TransactionLevel;
import Zeze.Util.Action0;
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
	private volatile @Nullable SchemaAssembler schemaAssembler;
	private volatile SchemaAssembler.@Nullable Assembly schemaAssembly;
	private volatile @Nullable SchemaSnapshot storedSchema;
	private final ProcedureLockWatcher procedureLockWatcher;

	public enum StartState {
		eUninitialized,
		eStarting,
		eStarted,
		eStopping,
		eStopped, // 终态，构造期组件已拆除，实例不可复用。
	}

	private volatile StartState startState = StartState.eUninitialized;
	public @Nullable RedirectBase redirect;

	public RedirectBase requireRedirect() {
		var r = redirect;
		if (r == null)
			throw new IllegalStateException("Application redirect is not initialized");
		return r;
	}

	private @Nullable AppBase appBase;
	private @Nullable ProviderApp providerApp;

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
		return databaseProviders.computeIfAbsent(type, key -> {
			for (var provider : ServiceLoader.load(DatabaseProvider.class)) {
				if (provider.getType() == key)
					return provider;
			}
			throw new IllegalStateException("DatabaseType=" + key + " requires the " + key
					+ " module on the runtime classpath");
		});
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
				if (smConf.getSessionName().isEmpty())
					smConf.setSessionName(raftSessionNamePrefix + "#" + conf.getServerId());
				yield new ServiceManagerAgentWithRaft(conf);
			}
			case "disable" -> null;
			default -> new Agent(conf);
		};
	}

	public Application(String projectName, @Nullable Config config) throws Exception {
		this.projectName = projectName;
		conf = config != null ? config : Config.load();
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

		Task.tryInitThreadPool(this.getConfig(), null, null); // 如需定制线程池，须在创建 Application 前初始化。

		serviceManager = createServiceManager(conf, projectName);
		boolean databasesCreated = false;
		try {
			conf.createDatabase(this, databases);
			databasesCreated = true; // createDatabase失败时由其自身回收已创建的库。
			localDatabase = isNoDatabase() ? null
				: (DatabaseRocksDb)getDatabase(Config.localDatabaseName(conf.getServerId()));
			ZezeCounter.tryInit();

			if (!isNoDatabase()) {
				autoKey = new AutoKey.Module(this);
				queueModule = new Zeze.Collections.Queue.Module(this);
				delayRemove = new DelayRemove(this);
				takeover = new Takeover(this);
			}
		} catch (Throwable failure) {
			closeConstructionResources(failure, databasesCreated);
			throw failure;
		}
	}

	private void closeConstructionResources(Throwable failure, boolean databasesCreated) {
		if (databasesCreated) {
			// 先逆序关闭数据库，再关闭后端共享资源和应用的服务管理器。
			var acquired = new ArrayList<>(databases.values());
			for (int i = acquired.size() - 1; i >= 0; --i)
				cleanupAfterFailure(failure, acquired.get(i)::close);
		}
		for (var provider : databaseProviders.values())
			cleanupAfterFailure(failure, provider::stop);
		if (serviceManager != null)
			cleanupAfterFailure(failure, serviceManager::close);
	}

	private static void cleanupAfterFailure(Throwable failure, Action0 close) {
		try {
			close.run();
		} catch (Throwable cleanupFailure) {
			if (failure != cleanupFailure)
				failure.addSuppressed(cleanupFailure);
		}
	}

	public @Nullable AppBase getAppBase() {
		return appBase;
	}

	public @Nullable ProviderApp getProviderApp() {
		return providerApp;
	}

	public void setProviderApp(ProviderApp providerApp) {
		this.providerApp = providerApp;
	}

	public void initialize(AppBase app) {
		lock();
		try {
			appBase = app;
			if (timer == null && !isNoDatabase() && redirect != null)
				timer = Timer.create(app);
			if (timer != null && safeBatch == null)
				safeBatch = new SafeBatch(this);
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

	/** @deprecated 使用 {@link #getSchemaSnapshot()}。 */
	@Deprecated
	public @Nullable SchemaSnapshot getSchemas() {
		return getSchemaSnapshot();
	}

	public @Nullable SchemaSnapshot getSchemaSnapshot() {
		var assembly = schemaAssembly;
		if (assembly != null)
			return assembly.snapshot();
		var assembler = schemaAssembler;
		return assembler != null ? assembler.manual() : null;
	}

	/** @deprecated 使用 {@link #getStoredSchema()}。 */
	@Deprecated
	public @Nullable SchemaSnapshot getSchemasPrevious() {
		return getStoredSchema();
	}

	/** 最近一次预检或发布读到的数据库快照，可能包含本次未装配的表。 */
	public @Nullable SchemaSnapshot getStoredSchema() {
		return storedSchema;
	}

	public void registerExtensions(java.util.List<Schema.Extension> definitions) {
		lock();
		try {
			if (startState == StartState.eStarting || isStart())
				throw new IllegalStateException("Register dynamic extensions before startup");
			if (schemaAssembler == null)
				schemaAssembler = new SchemaAssembler();
			schemaAssembler.registerExtensions(definitions);
		} finally {
			unlock();
		}
	}

	/** 替换手写输入，保留已注册扩展。完整装配在下次预检时执行。 */
	public void setSchemas(SchemaSnapshot manual) {
		lock();
		try {
			if (manual.appVersion() != conf.getAppVersion())
				manual = manual.toBuilder().appVersion(conf.getAppVersion()).build();
			schemaAssembler = schemaAssembler != null ? schemaAssembler.withManual(manual) : new SchemaAssembler(manual);
			schemaAssembly = null;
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
		var operations = getDatabase(conf.getDefaultTableConf().getDatabaseName()).requireDirectOperates();
		try {
			while (!operations.tryLock())
				Thread.sleep(1000);
			try {
				var current = java.util.Objects.requireNonNull(schemaAssembly);
				current.openTable(table.getName(), definition, pending -> {
					precheckSchema(pending);
					database.openDynamicTable(this, table, pending);
					if (database instanceof DatabaseRelationalMapping && table.isRelationalMapping())
						table.tryAlter();
					publishSchema(pending);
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
				else {
					if (schemaAssembler == null)
						schemaAssembler = new SchemaAssembler();
					if (schemaAssembly == null)
						schemaAssembly = schemaAssembler.assembleRuntime(java.util.List.of(), conf.getAppVersion());
					openCheckedTable(database, table, definition);
				}
			} catch (Throwable failure) {
				tables.remove(table.getId(), table);
				tableNameMap.remove(table.getName(), table);
				if (previousName != null)
					TableKey.tables.replace(table.getId(), table.getName(), previousName);
				else
					TableKey.tables.remove(table.getId(), table.getName());
				cleanupAfterFailure(failure, () -> database.removeTable(table));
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
		// A hand-written application can register generated components without a project subclass.
		if (schemaAssembler == null && tableNameMap.values().stream().anyMatch(t -> !t.isMemory() && Schema.tableDefOf(t) != null))
			schemaAssembler = new SchemaAssembler();
		if (schemaAssembler != null) {
			schemaAssembly = schemaAssembler.assembleRuntime(tableNameMap.values(), conf.getAppVersion());
			precheckSchema(schemaAssembly.snapshot());
		}
	}

	private void backupTables(java.util.List<SchemaCompatibility.Backup> backups) throws Exception {
		for (var backup : backups) {
			var name = backup.tableName();
			var table = getTable(name);
			if (table != null && table.isMemory())
				continue;
			var db = getDatabase(conf.getTableConf(name).getDatabaseName());
			db.renameTable(name, "zeze_backup_" + name + "_" + backup.previousVersion());
		}
	}

	private record StoredSchema(@Nullable SchemaSnapshot snapshot, long version) {
	}

	private ByteBuffer schemasKey() {
		return ByteBuffer.encodeString("zeze.Schemas.V4." + conf.getServerId());
	}

	private StoredSchema readSchema(Database.Operates operations, ByteBuffer key) {
		var stored = operations.getDataWithVersion(key);
		if (stored == null || stored.data == null)
			return new StoredSchema(null, 0);
		SchemaSnapshot previous;
		try {
			previous = SchemaCodecV4.decode(stored.data);
		} catch (Exception ex) {
			throw new IllegalStateException("Cannot decode V4 schemas for serverId=" + conf.getServerId(), ex);
		}
		return new StoredSchema(previous, stored.version);
	}

	private static boolean olderAppVersion(SchemaSnapshot current, @Nullable SchemaSnapshot previous) {
		if (previous == null || Long.compareUnsigned(current.appVersion(), previous.appVersion()) >= 0)
			return false;
		logger.info("Skipping schema upgrade for older app version");
		return true;
	}

	private void precheckSchema(SchemaSnapshot schemas) throws Exception {
		var operations = getDatabase(conf.getDefaultTableConf().getDatabaseName()).requireDirectOperates();
		storedSchema = null;
		var previous = readSchema(operations, schemasKey()).snapshot();
		storedSchema = previous;
		if (previous == null || olderAppVersion(schemas, previous))
			return;
		backupTables(SchemaCompatibility.precheck(previous, schemas, conf.getAllowSchemasReuseVariableIdWithSameType()));
	}

	/**
	 * DDL 全部成功后以 CAS 发布元数据，与 assembleAndPrecheckSchema 共用启动锁。
	 * DDL 成功但发布前崩溃时，tryAlter 根据物理列目录幂等重放。
	 */
	void publishSchema() throws Exception {
		var current = getSchemaSnapshot();
		if (current != null)
			publishSchema(current);
	}

	private void publishSchema(SchemaSnapshot schemas) throws Exception {
		var operations = getDatabase(conf.getDefaultTableConf().getDatabaseName()).requireDirectOperates();
		var key = schemasKey();
		while (true) {
			storedSchema = null;
			var stored = readSchema(operations, key);
			storedSchema = stored.snapshot();
			if (olderAppVersion(schemas, stored.snapshot()))
				return;
			// CAS 冲突后重新读取并合并历史，不重复备份已打开的表。
			var result = SchemaCompatibility.check(stored.snapshot(), schemas,
					conf.getAllowSchemasReuseVariableIdWithSameType());
			if (!result.changed())
				return;
			var newData = SchemaCodecV4.encode(result.snapshot());
			var versionRc = operations.saveDataWithSameVersion(key, newData, stored.version());
			if (versionRc == null || versionRc.getValue())
				return;
		}
	}

	private void atomicOpenDatabase() throws Exception {
		var defaultDb = getDatabase(conf.getDefaultTableConf().getDatabaseName());
		while (true) {
			if (!defaultDb.requireDirectOperates().tryLock()) {
				logger.info("lock default database fail. sleep and try again...");
				//noinspection BusyWait
				Thread.sleep(1000);
				continue;
			}
			try {
				assembleAndPrecheckSchema();

				for (var e : databases.entrySet()) {
					var timeBegin = System.nanoTime();
					var db = e.getValue();
					db.open(this);
					logger.info("open {} tables from database '{}' ({} ms)",
						db.getTables().size(), e.getKey(), (System.nanoTime() - timeBegin) / 1_000_000);
				}

				for (var db : getDatabases().values()) {
					if (!(db instanceof DatabaseRelationalMapping))
						continue;
					for (var table : db.getTables()) {
						if (!table.isRelationalMapping())
							continue;
						table.tryAlter();
					}
				}

				publishSchema();
			} finally {
				defaultDb.requireDirectOperates().unlock();
			}
			break;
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

	private void addShutdownHook() {
		ShutdownHook.add(this, () -> {
			logger.info("zeze({}) ShutdownHook begin", this.projectName);
			stop();
			logger.info("zeze({}) ShutdownHook end", this.projectName);
		});
	}

	public void start() throws Exception {
		lock();
		try {
			if (startState == StartState.eStarted)
				return;
			if (startState != StartState.eUninitialized)
				throw new IllegalStateException("Application '" + getProjectName()
					+ " startState = " + startState);
			startState = StartState.eStarting;

			startUnderLock();

			startState = StartState.eStarted;

			if (null != instances.putIfAbsent(getProjectName(), this))
				logger.warn("Project {} already exists", getProjectName());
		} finally {
			unlock();
		}
	}

	public void stop() throws Exception {
		lock();
		try {
			if (startState == StartState.eUninitialized || startState == StartState.eStopped)
				return;

			stopUnderLock();

			unregisterBuiltinTables();
			startState = StartState.eStopped;
		} finally {
			unlock();
		}
	}

	// 由公开 start/stop 持有 Application 的原有锁后调用。
	private void startUnderLock() throws Exception {
		logSystemProperties(false);
		logZezeVersion();
		var serverId = conf.getServerId();
		logger.info("Start ServerId={}", serverId);

		var hasDatabase = !isNoDatabase();
		if (hasDatabase) {
			if ("true".equalsIgnoreCase(System.getProperty(Daemon.propertyNameClearInUse))) {
				conf.clearInUse(databases);
			}

			for (var db : databases.values()) {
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

		for (var provider : databaseProviders.values())
			provider.start();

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

			try {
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
			} catch (Throwable e) {
				// GlobalCoordinator 建连或后续组件启动失败时统一撤回部分启动，避免残留存活租约、守护线程、setInUse 与 FileMutex。
				try {
					stop();
				} catch (Throwable stopError) {
					e.addSuppressed(stopError);
				}
				throw e;
			}
		}
	}

	private void stopUnderLock() {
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
			try {
				running.get();
			} catch (java.util.concurrent.ExecutionException e) {
				logger.error("checkpoint task exception (ignored to complete stop)", e);
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
			}
		}

		if (deadlockBreaker != null) {
			stopStep("deadlockBreaker.shutdown", deadlockBreaker::shutdown);
			deadlockBreaker = null;
		}

		ShutdownHook.remove(this);
		logger.info("Stop ServerId={}", conf.getServerId());

		var tk = takeover;
		if (tk != null) // 早期释放：正常关闭刷新租约宽限期，一个TTL后可被接管（缩容；数据库尚未关闭）。
			stopStep("takeover.release", tk::release);

		// 先停止事务生产组件并等待在途任务，再进入 DRAINING 关提交闸门、完成终检点，最后撤销 GlobalCoordinator 权限。
		// 整个排空与终检点期间 AchillesHeelDaemon 保持存活，确保若停机挂起超过租约仍会立即熔断！
		if (delayRemove != null) {
			stopStep("delayRemove.stop", delayRemove::stop);
			delayRemove = null;
		}

		if (safeBatch != null) {
			stopStep("safeBatch.stop", safeBatch::stop);
			safeBatch = null;
		}
		if (timer != null) {
			stopStep("timer.stop", timer::stop);
			timer = null;
		}

		if (globalAgent != null)
			stopStep("globalAgent.beginDraining", globalAgent::beginDraining);

		if (globalAgent != null && checkpoint != null)
			stopStep("checkpointRun before close commit gate", this::checkpointRun);

		var cp = checkpoint;
		boolean flushDrainedCleanly = true;
		if (cp != null) {
			// 先撤销入口，再由 stopAndJoin 关闸排空提交，避免终检点遗漏迟到的脏集。
			checkpoint = null;
			var cpDrained = new boolean[]{true};
			stopStep("checkpoint.stopAndJoin", () -> {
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
			stopStep("flushWhenReduceTimerTask.cancel", () -> task.cancel(false));
			flushWhenReduceTimerTask = null;
		}

		if (globalAgent != null) {
			var ga = globalAgent;
			if (!flushDrainedCleanly) {
				// 存在在途/未排空落盘时严禁发 NormalClose 跳过 DB 栅栏吊销，必须先污点熔断再关闭连接
				stopStep("globalAgent.markAllTaintedAndHalt", () -> ga.markAllTaintedAndHalt(
						"Application.stop checkpoint flush not cleanly drained"));
			}
			stopStep("globalAgent.stop", ga::stop);
		}

		// 确认 NormalClose 交权完成（RELEASED）后再停止守护线程。
		if (achillesHeelDaemon != null) {
			stopStep("achillesHeelDaemon.stopAndJoin", achillesHeelDaemon::stopAndJoin);
			achillesHeelDaemon = null;
		}

		if (serviceManager != null)
			stopStep("serviceManager.close", serviceManager::close);

		boolean leaseTaintedOnStop = globalAgent != null && globalAgent.isAnyLeaseTainted();
		if (!isHalted() && !leaseTaintedOnStop)
			clearOwnedDatabaseRegistrations();
		else
			databasesInUse.clear();

		try {
			for (var e : databases.entrySet()) {
				var database = e.getValue();
				stopStep("db.close '" + e.getKey() + '\'', () -> {
					database.close();
					if (database == localDatabase && localDatabaseMutex != null)
						LocalDatabaseDirectory.deleteOwned(Path.of(database.getDatabaseUrl()));
				});
			}
		} finally {
			// 推迟置空 globalAgent 至全部数据库/TableX.cache 关闭后，确保停服窗口内并发读仍经由 RELEASED 门禁 fail-closed
			globalAgent = null;
			if (localDatabaseMutex != null) {
				localDatabaseMutex.close();
				localDatabaseMutex = null;
			}
		}

		for (var provider : databaseProviders.values())
			stopStep(provider.getType() + ".stop", provider::stop);
		databaseProviders.clear();
	}

	// Database.close 已统一关表，这里只清理内置模块的注册索引。
	private void unregisterBuiltinTables() {
		if (queueModule != null) {
			var qm = queueModule;
			stopStep("queueModule.UnRegisterZezeTables", () -> qm.UnRegisterZezeTables(this));
			queueModule = null;
		}
		if (autoKey != null) {
			stopStep("autoKey.UnRegister", autoKey::UnRegister);
			autoKey = null;
		}
		var tk = takeover;
		if (tk != null) {
			stopStep("takeover.UnRegisterZezeTables", () -> tk.UnRegisterZezeTables(this));
			takeover = null;
		}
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
		database.openLocal();
	}

	private void clearOwnedDatabaseRegistrations() {
		for (int i = databasesInUse.size() - 1; i >= 0; --i) {
			var database = databasesInUse.get(i);
			stopStep("clearInUse '" + database.getConf().getName() + '\'', () -> {
				database.requireDirectOperates().clearInUse(
					conf.getServerId(), conf.getGlobalCoordinatorHostNameOrAddress());
			});
		}
		databasesInUse.clear();
	}

	// 隔离各停机步骤的异常，保证剩余资源仍能释放。
	static void stopStep(String name, Action0 action) {
		try {
			action.run();
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			logger.error("stop step '{}' interrupted, continue", name, e);
		} catch (Throwable e) {
			logger.error("stop step '{}' exception, continue", name, e);
		}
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
