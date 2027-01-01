package Zeze;

import java.io.File;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.LinkedHashMap;

import Zeze.Metadata.SchemaManager;
import Zeze.Serialize.ByteBuffer;
import Zeze.Transaction.Database;
import Zeze.Transaction.DatabaseMemory;
import Zeze.Transaction.DatabaseMongoDb;
import Zeze.Transaction.DatabaseMySql;
import Zeze.Transaction.DatabasePostgreSQL;
import Zeze.Transaction.DatabaseProvider;
import Zeze.Transaction.DatabaseRedis;
import Zeze.Transaction.DatabaseRelationalMapping;
import Zeze.Transaction.DatabaseRocksDb;
import Zeze.Transaction.DatabaseSqlServer;
import Zeze.Transaction.DatabaseTikv;
import Zeze.Transaction.Table;
import Zeze.Util.Cleanup;
import Zeze.Util.FileMutex;
import Zeze.Util.Task;
import org.jspecify.annotations.Nullable;

/**
 * 数据库实例、Provider 共享、本地 RocksDB 目录锁、inUse 启动登记、开库/关库及 Schema 存储端口管理。
 */
final class DatabaseManager {
	private final Application app;
	private final Config conf;
	private final HashMap<String, Database> databases = new LinkedHashMap<>();
	private final EnumMap<Config.DbType, DatabaseProvider> databaseProviders = new EnumMap<>(Config.DbType.class);
	private @Nullable DatabaseRocksDb localDatabase;
	private @Nullable FileMutex localDatabaseMutex; // 受 Application 锁保护
	private final ArrayList<Database> startedDatabases = new ArrayList<>(); // 受 Application 锁保护
	private final ArrayList<Database> databasesInUse = new ArrayList<>(); // 仅记录本实例成功取得的启动登记。

	DatabaseManager(Application app, Config conf) {
		this.app = app;
		this.conf = conf;
	}

	void initDatabases() throws Exception {
		createDatabases(conf, app, databases);
		localDatabase = app.isNoDatabase() ? null
				: (DatabaseRocksDb)getDatabase(localDatabaseName(conf.getServerId()));
	}

	SchemaManager.Store schemaStore() {
		return new ApplicationSchemaStore();
	}

	DatabaseProvider getDatabaseProvider(Config.DbType type) {
		return databaseProviders.computeIfAbsent(type, DatabaseProvider::load);
	}

	HashMap<String, Database> getDatabases() {
		return databases;
	}

	Database getDatabase(String name) {
		var db = databases.get(name);
		if (db == null)
			throw new IllegalStateException("database not exist name=" + name);
		return db;
	}

	Database databaseForTable(String dbName, Table table) {
		if (table.isMemory() && localDatabase != null)
			return localDatabase;
		var database = getDatabase(dbName);
		if (database == localDatabase)
			throw new IllegalStateException("reserved database name=" + dbName);
		return database;
	}

	void startConfiguredAndMarkInUse(boolean clearInUseBeforeStart) throws Exception {
		for (var provider : databaseProviders.values())
			provider.start();
		for (var db : databases.values()) {
			if (db != localDatabase)
				startDatabase(db);
		}
		if (clearInUseBeforeStart)
			clearInUse(conf, startedDatabases);

		var serverId = conf.getServerId();
		for (var db : startedDatabases) {
			db.requireDirectOperates().setInUse(serverId, conf.getGlobalCoordinatorHostNameOrAddress());
			databasesInUse.add(db);
		}
	}

	void openLocalDatabaseIfPresent() throws IOException, InterruptedException {
		if (localDatabase == null)
			return;
		var directory = localDatabase.getDatabaseUrl();
		var mutex = FileMutex.acquire(directory + ".lock",
			"zeze_local dir (serverId=" + conf.getServerId() + ")");
		try {
			LocalDatabaseDirectory.prepare(Path.of(directory));
		} catch (Throwable failure) {
			mutex.close();
			throw failure;
		}
		localDatabaseMutex = mutex;
		startDatabase(localDatabase);
	}

	private void startDatabase(Database database) {
		// Database.start 负责自身的部分启动失败，成功后才移交给 Application。
		database.start();
		startedDatabases.add(database);
	}

	Database.Operates lockDefaultDatabase() throws InterruptedException {
		var operations = getDatabase(conf.getDefaultTableConf().getDatabaseName()).requireDirectOperates();
		while (!operations.tryLock()) {
			Application.logger.info("lock default database fail. sleep and try again...");
			//noinspection BusyWait
			Thread.sleep(1000);
		}
		return operations;
	}

	void openAll() throws Exception {
		for (var e : databases.entrySet()) {
			var timeBegin = System.nanoTime();
			var db = e.getValue();
			db.open(app);
			Application.logger.info("open {} tables from database '{}' ({} ms)",
				db.getTables().size(), e.getKey(), (System.nanoTime() - timeBegin) / 1_000_000);
		}
	}

	void alterRelationalTables() {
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

	void validateLeaseFenceSupport() {
		// 范式 D 多 GS 强校验（覆盖异步、同步与 Raft GlobalCoordinator）：禁止无数据库栅栏能力的远端存储（如 TiKV Raw 模式）
		for (var db : databases.values()) {
			if (!db.isLocalSingleProcess() && !db.supportsLeaseFence()) {
				throw new IllegalStateException(
						"Database does not support Paradigm-D lease fence under multi-GS GlobalCoordinator: "
								+ db.getDatabaseUrl());
			}
		}
	}

	void closeAll(boolean clearOwnedInUse, Cleanup errors, Runnable afterDatabasesClosed) {
		if (clearOwnedInUse)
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
			afterDatabasesClosed.run();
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
			var table = app.getTable(tableName);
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

	// ==================== 数据库工厂与独立运维操作 ====================

	static Database createDatabase(Application zeze, Config.DatabaseConf conf) throws Exception {
		return switch (conf.getDatabaseType()) {
			case Memory -> new DatabaseMemory(zeze, conf);
			case MySql -> new DatabaseMySql(zeze, conf);
			case SqlServer -> new DatabaseSqlServer(zeze, conf);
			case Tikv -> new DatabaseTikv(zeze, conf);
			case RocksDb -> {
				if (zeze.getConfig().hasGlobal())
					throw new IllegalStateException("RocksDb Can Not Work With GlobalCoordinator.");
				yield new DatabaseRocksDb(zeze, conf);
			}
			case Dbh2 -> zeze.getDatabaseProvider(conf.getDatabaseType()).createDatabase(zeze, conf);
			case Redis -> new DatabaseRedis(zeze, conf);
			case PostgreSQL -> new DatabasePostgreSQL(zeze, conf);
			case MongoDb -> new DatabaseMongoDb(zeze, conf);
		};
	}

	static void createDatabases(Config conf, Application zeze, HashMap<String, Database> map) throws Exception {
		var hasDatabase = !zeze.isNoDatabase();
		var localName = localDatabaseName(conf.getServerId());
		var localRoot = hasDatabase ? new File(".").getCanonicalFile().toPath() : null;
		for (var db : conf.getDatabaseConfMap().values()) {
			if (localRoot != null) {
				if (localName.equals(db.getName()))
					throw new IllegalStateException("reserved database name=" + localName);
				if (db.getDatabaseType() == Config.DbType.RocksDb) {
					var dir = new File(db.getDatabaseUrl().split("\\?", 2)[0]).getCanonicalFile().toPath();
					if (dir.startsWith(localRoot) && dir.getNameCount() > localRoot.getNameCount()
							&& dir.getName(localRoot.getNameCount()).toString().matches("(?i)zeze_local_[0-9]+"))
						throw new IllegalStateException("reserved database directory=" + dir);
				}
			}
			map.put(db.getName(), createDatabase(zeze, db));
		}
		if (hasDatabase) {
			var localConf = new Config.DatabaseConf();
			localConf.setName(localName);
			localConf.setDatabaseUrl(localName);
			localConf.setDatabaseType(Config.DbType.RocksDb);
			localConf.setDisableOperates(true);
			map.put(localName, new DatabaseRocksDb(zeze, localConf));
		}
	}

	static String localDatabaseName(int serverId) {
		return "zeze_local_" + serverId;
	}

	static void clearInUse(Config conf, Iterable<Database> databases) {
		// 不close：实例所有权在调用方（Application.stop的db.close步骤自会关）。
		for (var db : databases)
			db.requireDirectOperates().clearInUse(conf.getServerId(), conf.getGlobalCoordinatorHostNameOrAddress());
	}

	static void clearInUseAndIAmSureAppStopped(Config conf, Application zeze) throws Exception {
		// 清理所有用户配置的数据库，不构造也不触碰自动生成的本地 RocksDB。
		var created = new ArrayList<Database>();
		int started = 0;
		var providers = new EnumMap<Config.DbType, DatabaseProvider>(Config.DbType.class);
		var startedProviders = new ArrayList<DatabaseProvider>();
		var errors = new Cleanup();
		try {
			for (var dbConf : conf.getDatabaseConfMap().values()) {
				if (dbConf.getDatabaseType() == Config.DbType.Dbh2) {
					var provider = providers.computeIfAbsent(dbConf.getDatabaseType(), DatabaseProvider::load);
					created.add(provider.createDatabase(null, conf, dbConf));
				} else
					created.add(createDatabase(zeze, dbConf));
			}
			if (!providers.isEmpty()) {
				Task.tryInitThreadPool(conf, null, null);
				for (var provider : providers.values()) {
					provider.start();
					startedProviders.add(provider);
				}
			}
			for (var db : created) {
				db.start();
				started++;
			}
			for (var db : created)
				errors.run(() -> db.requireDirectOperates().clearInUse(conf.getServerId(), conf.getGlobalCoordinatorHostNameOrAddress()));
		} catch (Throwable failure) {
			errors.add(failure);
		} finally {
			while (started > 0)
				errors.run(created.get(--started)::close);
			for (var provider : startedProviders.reversed())
				errors.run(provider::stop);
		}
		errors.throwIfFailed();
	}

	static void dropMysqlOperatesProcedures(Config conf) {
		for (var dbConf : conf.getDatabaseConfMap().values()) {
			if (dbConf.getDatabaseType() == Config.DbType.MySql) {
				var db = new DatabaseMySql(null, dbConf);
				db.start();
				try (db) {
					db.dropOperatesProcedures();
				}
			}
		}
	}

	static void dropSqlServerOperatesProcedures(Config conf) {
		for (var dbConf : conf.getDatabaseConfMap().values()) {
			if (dbConf.getDatabaseType() == Config.DbType.SqlServer) {
				var db = new DatabaseSqlServer(null, dbConf);
				db.start();
				try (db) {
					db.dropOperatesProcedures();
				}
			}
		}
	}

	static void clearOpenDatabaseFlag(Config conf) {
		var databaseName = conf.getDefaultTableConf().getDatabaseName();
		var defDbConf = conf.getDatabaseConfMap().get(databaseName);
		if (defDbConf == null)
			throw new IllegalStateException("database not exist name=" + databaseName);
		if (defDbConf.getDatabaseType() == Config.DbType.MySql) {
			var db = new DatabaseMySql(null, defDbConf);
			db.start();
			try (db) {
				db.requireDirectOperates().unlock();
			}
		}
	}
}
