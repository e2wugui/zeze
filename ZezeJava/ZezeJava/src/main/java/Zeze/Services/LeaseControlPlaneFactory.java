package Zeze.Services;

import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumMap;
import java.util.List;
import java.util.ServiceLoader;
import Zeze.Config;
import Zeze.Transaction.Database;
import Zeze.Transaction.DatabaseProvider;
import Zeze.Util.Task;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.jspecify.annotations.Nullable;

/**
 * 范式 D 控制面与受管数据库打开工厂：从 {@link GlobalLeaseCoordinator} 拆出纯静态的数据库创建、
 * 主库确定性选择与 fail-closed 校验逻辑。
 */
final class LeaseControlPlaneFactory {
	private static final Logger logger = LogManager.getLogger(LeaseControlPlaneFactory.class);

	private LeaseControlPlaneFactory() {
	}

	static LeaseControlPlane openControlPlane(
			@Nullable Config config,
			@Nullable LeaseControlPlane injectedControlPlane,
			@Nullable Collection<Database> injectedDatabases,
			String deploymentId,
			List<Database> owned,
			List<DatabaseProvider> ownedProviders) {
		String preferredDbName = config != null && config.getDefaultTableConf() != null
				? config.getDefaultTableConf().getDatabaseName() : null;
		if (injectedControlPlane != null)
			return injectedControlPlane;
		if (injectedDatabases != null && !injectedDatabases.isEmpty()) {
			var primary = pickPrimaryDatabase(injectedDatabases, preferredDbName);
			if (primary == null)
				requireNoFailOpenPersistentDisableOperates(injectedDatabases);
			return primary != null
					? new DatabaseLeaseControlPlane(primary, injectedDatabases)
					: new InMemoryLeaseControlPlane(injectedDatabases);
		}
		if (config == null || config.getDatabaseConfMap().isEmpty())
			return new InMemoryLeaseControlPlane();

		var opened = new ArrayList<Database>();
		var providers = new EnumMap<Config.DbType, DatabaseProvider>(Config.DbType.class);
		try {
			for (var dbConf : config.getDatabaseConfMap().values()) {
				if (dbConf.getDatabaseType() == Config.DbType.RocksDb)
					continue;
				var db = createDatabaseForGlobal(config, dbConf, providers, ownedProviders);
				if (db != null) {
					opened.add(db);
					owned.add(db);
				}
			}
			for (var provider : ownedProviders)
				provider.start();

			var primary = pickPrimaryDatabase(opened, preferredDbName);
			// 仅当存在持久化库、命名内存库或显式 deploymentId 时共享控制面；
			// 匿名默认 Memory("") 且未显式指定 deploymentId 时使用隔离内存控制面（保留 D-Direct 栅栏吊销），
			// 避免同 JVM 并行测试加载默认 zeze.xml 互相抢占 globalTerm。
			boolean unnamedDefaultMemoryOnly = deploymentId.isEmpty()
					&& primary != null
					&& primary.getConf().getDatabaseType() == Config.DbType.Memory
					&& primary.getConf().getDatabaseUrl().isEmpty()
					&& opened.stream().allMatch(db ->
							db.getConf().getDatabaseType() == Config.DbType.Memory
									&& db.getConf().getDatabaseUrl().isEmpty());
			if (primary != null && !unnamedDefaultMemoryOnly)
				return new DatabaseLeaseControlPlane(primary, opened);
			if (primary == null)
				requireNoFailOpenPersistentDisableOperates(opened);
			return new InMemoryLeaseControlPlane(opened);
		} catch (Throwable ex) {
			closeQuietly(owned);
			stopProvidersQuietly(ownedProviders);
			throw Task.forceThrow(ex);
		}
	}

	/**
	 * 确定性选择控制面主库：若配置中存在持久化共享库，仅允许从持久化库中选择（绝不静默降级到 Memory 导致跨进程脑裂）；
	 * 否则在剩余库中优先 defaultTableConf 指定库，其次默认 "" 库，再按库名字典序取最小。
	 */
	static @Nullable Database pickPrimaryDatabase(Collection<Database> dbs, @Nullable String preferredName) {
		boolean hasPersistent = false;
		for (var db : dbs) {
			if (!db.isLocalSingleProcess() && db.getConf().getDatabaseType() != Config.DbType.Memory) {
				hasPersistent = true;
				break;
			}
		}
		Database preferred = null;
		Database defaultEmpty = null;
		Database smallest = null;
		for (var db : dbs) {
			if (db.isLocalSingleProcess() || db.getConf().isDisableOperates())
				continue;
			if (hasPersistent && db.getConf().getDatabaseType() == Config.DbType.Memory)
				continue;
			var name = db.getConf().getName();
			if (preferredName != null && !preferredName.isEmpty() && preferredName.equals(name))
				preferred = db;
			if (name.isEmpty())
				defaultEmpty = db;
			if (smallest == null || name.compareTo(smallest.getConf().getName()) < 0)
				smallest = db;
		}
		if (preferred != null)
			return preferred;
		if (defaultEmpty != null)
			return defaultEmpty;
		return smallest;
	}

	static void requireNoFailOpenPersistentDisableOperates(Collection<Database> dbs) {
		for (var db : dbs) {
			if (!db.isLocalSingleProcess()
					&& db.getConf().getDatabaseType() != Config.DbType.Memory
					&& db.getConf().isDisableOperates()) {
				throw new IllegalStateException(
						"All persistent databases have DisableOperates=true; Paradigm-D LeaseControlPlane refuses "
								+ "fail-open fallback to InMemoryLeaseControlPlane: "
								+ db.getClass().getSimpleName() + " url=" + db.getDatabaseUrl());
			}
		}
	}

	private static @Nullable Database createDatabaseForGlobal(
			Config config,
			Config.DatabaseConf dbConf,
			EnumMap<Config.DbType, DatabaseProvider> providers,
			List<DatabaseProvider> ownedProviders) throws Exception {
		return switch (dbConf.getDatabaseType()) {
			case Memory -> new Zeze.Transaction.DatabaseMemory(null, dbConf);
			case MySql -> new Zeze.Transaction.DatabaseMySql(null, dbConf);
			case PostgreSQL -> new Zeze.Transaction.DatabasePostgreSQL(null, dbConf);
			case SqlServer -> new Zeze.Transaction.DatabaseSqlServer(null, dbConf);
			case MongoDb -> new Zeze.Transaction.DatabaseMongoDb(null, dbConf);
			case Tikv -> {
				if (!dbConf.isDistTxn()) {
					throw new IllegalStateException(
							"TiKV Raw mode is forbidden under Paradigm-D multi-GS lease fence; set distTxn=true: "
									+ dbConf.getDatabaseUrl());
				}
				yield new Zeze.Transaction.DatabaseTikv(null, dbConf);
			}
			case Dbh2 -> {
				var provider = providers.computeIfAbsent(Config.DbType.Dbh2, type -> {
					var loaded = loadDatabaseProvider(type);
					ownedProviders.add(loaded);
					return loaded;
				});
				yield provider.createDatabase(null, config, dbConf);
			}
			case RocksDb -> null;
			case Redis -> throw new IllegalStateException(
					"Redis is forbidden under Paradigm-D multi-GS lease fence (no cross-slot atomic tx): "
							+ dbConf.getDatabaseUrl());
		};
	}

	private static DatabaseProvider loadDatabaseProvider(Config.DbType type) {
		for (var provider : ServiceLoader.load(DatabaseProvider.class)) {
			if (provider.getType() == type)
				return provider;
		}
		throw new IllegalStateException("DatabaseType=" + type + " requires the " + type
				+ " module on the runtime classpath");
	}

	static void closeQuietly(List<Database> dbs) {
		for (var db : dbs) {
			try {
				db.close();
			} catch (Throwable ex) {
				logger.error("Close GlobalCoordinator-owned database failed: {}", db.getDatabaseUrl(), ex);
			}
		}
	}

	static void stopProvidersQuietly(List<DatabaseProvider> providers) {
		for (var provider : providers) {
			try {
				provider.stop();
			} catch (Throwable ex) {
				logger.error("Stop GlobalCoordinator-owned database provider failed: {}", provider.getType(), ex);
			}
		}
	}
}
