package Zeze.Dbh2;

import java.nio.file.Files;
import java.nio.file.Path;
import Zeze.Application;
import Zeze.Config;
import Zeze.Util.Task;
import harness.Extra;
import harness.Fast;
import harness.TestEnv;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * 独立多实例 CommitServer 的 Port=0 自动分配与并发实例隔离：
 * 未启动不发布死 0 端口；启动后发布真实绑定端口且可探测；同 JVM 多个 CommitServer 实例各得唯一端口。
 */
@Fast
@Extra
public class TestCommitAcceptorPort0AutoAssign {

	private static final String COMMIT_ROCKS_HOME_PROPERTY = "Dbh2CommitRocksHome";

	private static Path writeCommitServerConfig(Path tempDir, String name) throws Exception {
		var xml = tempDir.resolve(name);
		Files.writeString(xml, """
				<?xml version="1.0" encoding="utf-8"?>
				<zeze ServiceManager="disable">
					<ServiceConf Name="Zeze.Dbh2.Commit">
						<Acceptor Ip="127.0.0.1" Port="0"/>
					</ServiceConf>
				</zeze>
				""");
		return xml;
	}

	private static CommitServer newCommitServer(Path home, Path configXml, int serverId) throws Exception {
		var prior = System.getProperty(COMMIT_ROCKS_HOME_PROPERTY);
		System.setProperty(COMMIT_ROCKS_HOME_PROPERTY, home.toString());
		try {
			return new CommitServer(Config.load(configXml.toString()), serverId);
		} finally {
			if (null != prior)
				System.setProperty(COMMIT_ROCKS_HOME_PROPERTY, prior);
			else
				System.clearProperty(COMMIT_ROCKS_HOME_PROPERTY);
		}
	}

	private static Config applicationConfig(Path xml, String url) throws Exception {
		var config = Config.load(xml.toString());
		config.setNoDatabase(true);
		config.setServiceManager("disable");
		var db = config.getDatabaseConfMap().get("");
		db.setDatabaseType(Config.DbType.Dbh2);
		db.setDatabaseUrl(url);
		return config;
	}

	@Test
	public void failedOpenAllowsImmediateRetry(@TempDir Path dir) throws Exception {
		Zeze.Dbh2.Dbh2TestSchemas.initialize();
		Task.tryInitThreadPool();
		var commitXml = writeCommitServerConfig(dir, "commit.xml");
		try (var master = new Dbh2AgentStubSupport.LocalMaster(dir.resolve("master"));
			 var commitServer = newCommitServer(dir.resolve("commit"), commitXml, 844)) {
			var endpoint = commitServer.getAcceptorAddress();
			var clientXml = Dbh2AgentStubSupport.writeRemoteCommitConfig(
					dir, endpoint.getKey() + ":" + endpoint.getValue());
			var url = "dbh2://" + master.name.replace('_', ':') + "/";
			var failure = Assertions.assertThrows(RuntimeException.class,
					() -> new Application("Dbh2FailedOpen", applicationConfig(clientXml, url + "bad@name")));
			Assertions.assertTrue(failure.getMessage().contains("databaseName"));

			var app = new Application("Dbh2RetryOpen", applicationConfig(clientXml, url + "valid"));
			try {
				app.start();
				Assertions.assertTrue(TestEnv.portReachable(endpoint.getKey(), endpoint.getValue()));
			} finally {
				app.stop();
			}
		}
	}

	@Test
	public void testPort0PublishedAsActualBoundPort(@TempDir Path tempDir) throws Exception {
		Task.tryInitThreadPool();
		var cfg1 = writeCommitServerConfig(tempDir, "commit0a.xml");
		var cfg2 = writeCommitServerConfig(tempDir, "commit0b.xml");

		// 未启动的 Commit（Port=0）不得发布 0 端口
		var host = new Dbh2AgentStubSupport.SequencedCoordinatorHost();
		var prior = System.getProperty(COMMIT_ROCKS_HOME_PROPERTY);
		System.setProperty(COMMIT_ROCKS_HOME_PROPERTY, tempDir.resolve("rocksUnstarted").toString());
		Commit unstartedCommit;
		try {
			unstartedCommit = new Commit(host, Config.load(cfg1.toString()));
		} finally {
			if (null != prior)
				System.setProperty(COMMIT_ROCKS_HOME_PROPERTY, prior);
			else
				System.clearProperty(COMMIT_ROCKS_HOME_PROPERTY);
		}
		try {
			Assertions.assertThrows(RuntimeException.class, unstartedCommit::commitServiceAcceptor,
					"Port=0 未启动必须拒绝发布");
		} finally {
			unstartedCommit.stop();
			host.close();
		}

		try (var server1 = newCommitServer(tempDir.resolve("rocks1"), cfg1, 845);
			 var server2 = newCommitServer(tempDir.resolve("rocks2"), cfg2, 846)) {
			var ep1 = server1.getAcceptorAddress();
			var ep2 = server2.getAcceptorAddress();

			Assertions.assertEquals("127.0.0.1", ep1.getKey());
			Assertions.assertNotEquals(0, ep1.getValue(), "Port=0 启动后必须发布实际绑定端口");
			Assertions.assertNotEquals(0, ep2.getValue());
			Assertions.assertNotEquals(ep1.getValue(), ep2.getValue(), "同 JVM 两个 CommitServer 必须各得唯一端口");
			Assertions.assertTrue(TestEnv.portReachable(ep1.getKey(), ep1.getValue()), "端点 1 必须真实监听");
			Assertions.assertTrue(TestEnv.portReachable(ep2.getKey(), ep2.getValue()), "端点 2 必须真实监听");
		}
	}
}
