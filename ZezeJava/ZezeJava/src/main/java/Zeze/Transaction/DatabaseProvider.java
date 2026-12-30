package Zeze.Transaction;

import Zeze.Application;
import Zeze.Config;
import org.jspecify.annotations.Nullable;

/**
 * 由 ServiceLoader 发现的可选数据库后端。每个 Application 为同一类型的所有库共享一个实例。
 * 构造器只声明类型，共享资源在首次创建数据库时分配。
 */
public interface DatabaseProvider {
	Config.DbType getType();

	Database createDatabase(Application app, Config.DatabaseConf conf) throws Exception;

	/** 无 Application 宿主（如独立 GlobalCoordinator 控制面）按 Config 创建数据库。 */
	default Database createDatabase(@Nullable Application app, Config config, Config.DatabaseConf conf) throws Exception {
		if (app != null)
			return createDatabase(app, conf);
		throw new UnsupportedOperationException(
				"Standalone database creation without Application is not supported by " + getType());
	}

	/** 数据库创建完毕后，在开表前启动共享服务。 */
	void start() throws Exception;

	/** 关库后释放共享资源。构造应用失败时也会调用，此时可能尚未 start。 */
	void stop() throws Exception;
}
