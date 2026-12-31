package Zeze.Dbh2;

import java.util.ArrayList;
import Zeze.Config;
import Zeze.Util.Task;

/**
 * Dbh2 压测服务端：拉起 master 与多个 manager 后运行 BenchClient。
 */
public class BenchServer {
	@SuppressWarnings("unused")
	private static Database newDatabase(Dbh2AgentManager dbh2AgentManager, String dbName) {
		var databaseConf = new Config.DatabaseConf();
		databaseConf.setDatabaseType(Config.DbType.Dbh2);
		databaseConf.setDatabaseUrl("dbh2://127.0.0.1:10999/" + dbName);
		databaseConf.setName("dbh2");
		var db = new Database(null, dbh2AgentManager, databaseConf);
		db.start();
		return db;
	}

	public static void main(String[] args) throws Exception {
		Task.tryInitThreadPool();

		var master = new Zeze.Dbh2.Master.Main("master", "zeze.xml");
		var managers = new ArrayList<Dbh2Manager>();
		try {
			master.start();
			for (int i = 0; i < 3; ++i)
				managers.add(new Zeze.Dbh2.Dbh2Manager("manager" + i, "zeze.xml"));
			for (var manager : managers)
				manager.start();

			BenchClient.main(args);
		} finally {
			master.stop();
			for (var manager : managers)
				manager.stop();
		}
	}
}
