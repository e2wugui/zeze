package Zeze.Dbh2;

import Zeze.Application;
import Zeze.Config;
import Zeze.Transaction.DatabaseProvider;
import org.jspecify.annotations.Nullable;

/** 同一应用的所有 Dbh2 库共用 Master 连接、事务号段和提交服务。 */
public final class Dbh2Provider implements DatabaseProvider {
	private @Nullable Dbh2AgentManager manager;

	@Override
	public Config.DbType getType() {
		return Config.DbType.Dbh2;
	}

	@Override
	public Database createDatabase(Application app, Config.DatabaseConf conf) throws Exception {
		return createDatabase(app, app.getConfig(), conf);
	}

	@Override
	public Database createDatabase(@Nullable Application app, Config config, Config.DatabaseConf conf) throws Exception {
		if (manager == null)
			manager = new Dbh2AgentManager(config);
		return new Database(app, manager, conf);
	}

	@Override
	public void start() throws Exception {
		if (manager != null)
			manager.start();
	}

	@Override
	public void stop() throws Exception {
		if (manager != null)
			manager.stop();
	}
}
