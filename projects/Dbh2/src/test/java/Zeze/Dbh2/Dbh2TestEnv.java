package Zeze.Dbh2;

import static java.util.Objects.requireNonNull;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import Zeze.Config;
import Zeze.Net.AcceptorConf;
import Zeze.Net.ServiceConf;
import Zeze.Raft.LogSequence;
import Zeze.Serialize.ByteBuffer;
import Zeze.Util.StableHash;
import Zeze.Transaction.Database.AbstractKVTable;
import Zeze.Util.Task;
import org.jspecify.annotations.Nullable;

/**
 * Dbh2 系测试的进程内组网脚手架：Master + 3 个 Dbh2Manager(raft 多 bucket) + 独立 CommitServer + Dbh2AgentManager + 4 张 KV 测试表。
 */
public final class Dbh2TestEnv {
	private static final String BUCKET_PORT_ID_PROPERTY = "Dbh2MasterDefaultBucketPortId";
	private static final String COMMIT_ROCKS_HOME_PROPERTY = "Dbh2CommitRocksHome";
	private static final java.util.concurrent.atomic.AtomicLong envCycle = new java.util.concurrent.atomic.AtomicLong();

	public Zeze.Dbh2.Master.@Nullable Main master;
	public final ArrayList<Dbh2Manager> managers = new ArrayList<>();
	public @Nullable CommitServer commitServer;
	public @Nullable Dbh2AgentManager dbh2AgentManager;
	public @Nullable Database database;
	public final ArrayList<AbstractKVTable> tables = new ArrayList<>();
	public final ByteBuffer value = ByteBuffer.Wrap(new byte[]{1, 2, 3, 4});
	private @Nullable String priorBucketPortId;
	private boolean bucketPortIdTouched;
	private @Nullable String priorCommitRocksHome;
	private @Nullable Path tempHome;

	private static Database newDatabase(Dbh2AgentManager dbh2AgentManager, @SuppressWarnings("SameParameterValue") String dbName) {
		var databaseConf = new Config.DatabaseConf();
		databaseConf.setDatabaseType(Config.DbType.Dbh2);
		databaseConf.setDatabaseUrl("dbh2://127.0.0.1:11000/" + dbName);
		databaseConf.setName("dbh2");
		var db = new Database(null, dbh2AgentManager, databaseConf);
		db.start();
		return db;
	}

	public void prepareNewEnvironment() throws Exception {
		priorBucketPortId = System.getProperty(BUCKET_PORT_ID_PROPERTY);
		System.setProperty(BUCKET_PORT_ID_PROPERTY, String.valueOf(18000 + envCycle.getAndIncrement() * 64));
		bucketPortIdTouched = true;
		Task.tryInitThreadPool();
		Zeze.Net.Selectors.getInstance().add(7);

		tempHome = Files.createTempDirectory("dbh2TestEnv");
		priorCommitRocksHome = System.getProperty(COMMIT_ROCKS_HOME_PROPERTY);
		System.setProperty(COMMIT_ROCKS_HOME_PROPERTY, requireNonNull(tempHome).resolve("CommitRocks").toString());
		master = new Zeze.Dbh2.Master.Main(tempHome.resolve("master").toString(), "zeze.xml");

		var commitConfig = new Config();
		commitConfig.setServiceManager("disable");
		var commitServiceConf = new ServiceConf();
		commitServiceConf.addAcceptor(new AcceptorConf(0, "127.0.0.1"));
		commitConfig.getServiceConfMap().put("Zeze.Dbh2.Commit", commitServiceConf);

		try {
			master.start();
			for (int i = 0; i < 3; ++i)
				managers.add(new Zeze.Dbh2.Dbh2Manager(tempHome.resolve("manager" + i).toString(), "zeze" + i + ".xml"));
			for (var manager : managers)
				manager.start();

			commitServer = new CommitServer(commitConfig, 100);
			// 方案 B：CommitServer 主动注册到 Master，客户端免配 CommitServerAddress 自动发现
			commitServer.connectMaster("127.0.0.1_11000");

			var clientXml = tempHome.resolve("client.xml");
			Files.writeString(clientXml, """
					<?xml version="1.0" encoding="utf-8"?>
					<zeze ServiceManager="disable">
						<CustomizeConf Name="Dbh2Config"/>
					</zeze>
					""");
			dbh2AgentManager = new Dbh2AgentManager(Config.load(clientXml.toString()));
			dbh2AgentManager.start();

			database = newDatabase(dbh2AgentManager, "dbh2TestDb");
			for (int i = 0; i < 4; ++i) {
				var tableName = "table" + i;
				tables.add((Database.AbstractKVTable)database.openTable(tableName, StableHash.hash32(tableName)));
			}
			for (var table : tables)
				table.waitReady();
		} catch (Throwable e) {
			stopAll();
			throw e;
		}
	}

	/** manager 持久化 home；仅 prepareNewEnvironment 与 stopAll 之间有效。 */
	public Path managerHome(int index) {
		return requireNonNull(tempHome).resolve("manager" + index);
	}

	public void stopAll() throws Exception {
		try {
			if (master != null)
				master.stop();
			for (var manager : managers)
				manager.stop();
			if (database != null)
				database.close();
			if (dbh2AgentManager != null)
				dbh2AgentManager.stop();
			if (commitServer != null)
				commitServer.close();
		} finally {
			if (bucketPortIdTouched) {
				bucketPortIdTouched = false;
				if (priorBucketPortId != null)
					System.setProperty(BUCKET_PORT_ID_PROPERTY, priorBucketPortId);
				else
					System.clearProperty(BUCKET_PORT_ID_PROPERTY);
				priorBucketPortId = null;
			}
			if (priorCommitRocksHome != null)
				System.setProperty(COMMIT_ROCKS_HOME_PROPERTY, priorCommitRocksHome);
			else
				System.clearProperty(COMMIT_ROCKS_HOME_PROPERTY);
			priorCommitRocksHome = null;
			managers.clear();
			tables.clear();
			master = null;
			commitServer = null;
			dbh2AgentManager = null;
			database = null;
			if (tempHome != null) {
				LogSequence.deleteDirectory(tempHome.toFile());
				tempHome = null;
			}
		}
	}
}
