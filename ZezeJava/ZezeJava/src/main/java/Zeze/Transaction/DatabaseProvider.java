package Zeze.Transaction;

import java.util.ServiceLoader;
import Zeze.Application;
import Zeze.Config;
import org.jspecify.annotations.Nullable;

/**
 * 由 ServiceLoader 发现的可选数据库后端。每个 Application 为同一类型的所有库共享一个实例。
 * 构造和 createDatabase 只组装对象，共享资源在 start 取得。
 */
public interface DatabaseProvider {
	static DatabaseProvider load(Config.DbType type) {
		for (var provider : ServiceLoader.load(DatabaseProvider.class)) {
			if (provider.getType() == type)
				return provider;
		}
		throw new IllegalStateException("DatabaseType=" + type + " requires the " + type
				+ " module on the runtime classpath");
	}

	Config.DbType getType();

	Database createDatabase(Application app, Config.DatabaseConf conf) throws Exception;

	/** 无 Application 宿主（如独立 GlobalCoordinator 控制面）按 Config 创建数据库。 */
	default Database createDatabase(@Nullable Application app, Config config, Config.DatabaseConf conf) throws Exception {
		if (app != null)
			return createDatabase(app, conf);
		throw new UnsupportedOperationException(
				"Standalone database creation without Application is not supported by " + getType());
	}

	/** 数据库构造完毕后、Database.start 之前启动共享服务。 */
	void start() throws Exception;

	/** 关库后释放共享资源，允许尚未启动或部分启动。 */
	void stop() throws Exception;
}
