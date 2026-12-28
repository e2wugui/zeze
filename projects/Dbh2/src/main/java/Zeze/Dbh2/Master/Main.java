package Zeze.Dbh2.Master;

import Zeze.Config;
import Zeze.Util.ShutdownHook;
import Zeze.Util.Task;
import Zeze.Util.ZezeCounter;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.rocksdb.RocksDBException;
import static Zeze.Util.Args.requireInt;

/**
 * Dbh2 Master 服务进程入口。
 */
public class Main {
	private static final Logger logger = LogManager.getLogger(Main.class);

	private final MasterService service;
	private final Master master;

	public Master getMaster() {
		return master;
	}

	public MasterService getService() {
		return service;
	}

	public Main(String home, String configXml) throws RocksDBException {
		var config = Config.load(configXml);
		service = new MasterService(this, config);
		master = new Master(home, config);
		master.RegisterProtocols(service);
	}

	public void start() throws Exception {
		service.start();
		master.startStaleMigrationMonitor();
		ShutdownHook.add(this, this::stop);
	}

	public void stop() throws Exception {
		ShutdownHook.remove(this);
		try {
			service.stop();
		} finally {
			master.close();
		}
	}

	public static void main(String[] args) {
		try {
			Task.tryInitThreadPool();

			var selector = 1;

			for (int i = 1; i < args.length; ++i) {
				//noinspection SwitchStatementWithTooFewBranches,EnhancedSwitchMigration
				switch (args[i]) {
				case "-selector":
					selector = requireInt(args, ++i, "-selector");
					break;
				default:
					throw new RuntimeException("unknown option: " + args[i]);
				}
			}

			Zeze.Net.Selectors.getInstance().add(selector - 1);
			ZezeCounter.tryInit();

			new Main("master", args[0]).start();

			synchronized (Thread.currentThread()) {
				Thread.currentThread().wait();
			}
		} catch (Exception e) {
			logger.error("", e);
		}
	}
}
