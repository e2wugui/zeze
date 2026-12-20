package Zeze.Transaction;

import Zeze.Application;
import Zeze.Config;

/**
 * 由 ServiceLoader 发现的可选数据库后端。每个 Application 为同一类型的所有库共享一个实例。
 * 构造器只声明类型，共享资源在首次创建数据库时分配。
 */
public interface DatabaseProvider {
	Config.DbType getType();

	Database createDatabase(Application app, Config.DatabaseConf conf) throws Exception;

	/** 数据库创建完毕后，在开表前启动共享服务。 */
	void start() throws Exception;

	/** 关库后释放共享资源。构造应用失败时也会调用，此时可能尚未 start。 */
	void stop() throws Exception;
}
