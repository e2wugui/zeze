package harness;

import java.util.List;
import java.util.ServiceLoader;
import Zeze.Config;
import Zeze.Transaction.Database;
import org.jspecify.annotations.Nullable;

/** 可选测试数据库扩展。只在选中对应后端时加载，构造器不启动服务。 */
public interface TestDatabaseProvider {
	Config.DbType getType();

	/** 仅配置调用方筛选出的共享数据库，保留应用自己的库名和事务选项。 */
	void configure(Config config, List<Config.DatabaseConf> databases, @Nullable String url);

	/** 返回本次启动的服务。无需启动或复用外部服务时返回 null，测试会话只关闭自己启动的服务。 */
	@Nullable AutoCloseable startEnvironment() throws Exception;

	/** 验证实际打开的数据库及测试环境。 */
	void verify(Database database, boolean environmentEnabled);

	static TestDatabaseProvider load(String backend) {
		for (var provider : ServiceLoader.load(TestDatabaseProvider.class)) {
			if (provider.getType().name().equals(backend))
				return provider;
		}
		throw new IllegalStateException("zeze.test.database=" + backend
				+ " 未找到对应的测试数据库扩展，请检查测试运行时类路径");
	}
}
