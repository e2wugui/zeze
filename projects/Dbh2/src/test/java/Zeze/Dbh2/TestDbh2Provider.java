package Zeze.Dbh2;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import Zeze.Application;
import Zeze.Config;
import harness.Fast;
import harness.FastServerIds;
import harness.TestDatabaseProvider;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

@Fast
public class TestDbh2Provider {
	@TempDir
	Path directory;

	private Dbh2TestProvider provider(String elements) throws Exception {
		var xml = Files.writeString(directory.resolve("client.xml"),
				"<zeze ServerId=\"123\">" + elements + "</zeze>");
		return new Dbh2TestProvider(xml.toUri().toURL());
	}

	@Test
	void discoversTestExtensionWithItsClientSettings() {
		var extension = TestDatabaseProvider.load("Dbh2");
		assertInstanceOf(Dbh2TestProvider.class, extension);
		var config = new Config();
		var db = new Config.DatabaseConf();
		extension.configure(config, List.of(db), null);
		assertEquals(Config.DbType.Dbh2, db.getDatabaseType());
		assertTrue(db.getDatabaseUrl().startsWith("dbh2://"));
		var settings = new Dbh2Config();
		config.parseCustomize(settings);
		assertFalse(settings.getCommitServers().isEmpty());
		assertTrue(settings.getCommitServers().getFirst().getValue() > 0);
		assertNull(config.getServiceConf("Zeze.Dbh2.Commit"));
	}

	@Test
	void redirectsOnlySharedDatabasesAndPreservesApplicationSettings() throws Exception {
		var extension = provider("""
				<DatabaseConf Name="" DatabaseType="Dbh2" DatabaseUrl="dbh2://localhost:12345/test"/>
				<CustomizeConf Name="Dbh2Config" LocalCommit="false" CommitServerAddress="localhost:12346" RpcTimeout="1000"/>
				""");
		var config = new Config();
		config.setServerId(FastServerIds.TEST_DBH2_PROVIDER);
		config.setServiceManager("disable");
		config.setGlobalCacheManagerHostNameOrAddress("127.0.0.1");
		var shared = new Config.DatabaseConf();
		shared.setName("shared");
		shared.setDatabaseName("test_database");
		shared.setDistTxn(true);
		shared.setDisableOperates(true);
		var targets = List.of(shared, new Config.DatabaseConf());
		extension.configure(config, targets, null);
		for (var db : targets) {
			assertEquals(Config.DbType.Dbh2, db.getDatabaseType());
			assertEquals("dbh2://localhost:12345/test", db.getDatabaseUrl());
			assertNull(db.getDruidConf());
		}
		assertEquals("shared", shared.getName());
		assertEquals("test_database", shared.getDatabaseName());
		assertTrue(shared.isDistTxn());
		assertTrue(shared.isDisableOperates());
		assertEquals(FastServerIds.TEST_DBH2_PROVIDER, config.getServerId());
		assertEquals("disable", config.getServiceManager());
		assertEquals("127.0.0.1", config.getGlobalCacheManagerHostNameOrAddress());
		var settings = new Dbh2Config();
		config.parseCustomize(settings);
		assertEquals(1, settings.getCommitServers().size());
		assertEquals("localhost", settings.getCommitServers().getFirst().getKey());
		assertEquals(12346, settings.getCommitServers().getFirst().getValue());
		assertEquals(1000, settings.getRpcTimeout());
		assertNull(extension.startEnvironment(), "自备远程提交服务时不启动本地服务");
	}

	@Test
	void supportsMultiInstanceCommitServerAddress() throws Exception {
		var extension = provider("""
				<DatabaseConf DatabaseType="Dbh2" DatabaseUrl="dbh2://localhost:12345/test"/>
				<CustomizeConf Name="Dbh2Config" CommitServerAddress="127.0.0.1:12346,127.0.0.1:12347"/>
				""");
		assertNull(extension.startEnvironment());
		var config = new Config();
		extension.configure(config, List.of(new Config.DatabaseConf()), null);
		assertNull(config.getServiceConf("Zeze.Dbh2.Commit"));
		var settings = new Dbh2Config();
		config.parseCustomize(settings);
		assertEquals(2, settings.getCommitServers().size());
		assertEquals(12346, settings.getCommitServers().get(0).getValue());
		assertEquals(12347, settings.getCommitServers().get(1).getValue());
	}

	@Test
	void rejectsInvalidProfilesBeforeRedirectingDatabases() throws Exception {
		var config = new Config();
		var db = new Config.DatabaseConf();
		var targets = List.of(db);
		assertThrows(IllegalStateException.class,
				() -> new Dbh2TestProvider().configure(config, targets, "dbh2://127.0.0.1:1/other"));
		var missing = new Dbh2TestProvider(directory.resolve("missing.xml").toUri().toURL());
		assertThrows(IllegalStateException.class, () -> missing.configure(config, targets, null));
		for (var element : List.of(
				"<!-- <DatabaseConf DatabaseType=\"Dbh2\" DatabaseUrl=\"dbh2://localhost:12345/test\"/> -->",
				"<DatabaseConf DatabaseType=\"Memory\"/>",
				"<DatabaseConf DatabaseType=\"Dbh2\" DatabaseUrl=\"http://localhost:12345/test\"/>")) {
			var extension = provider(element);
			assertThrows(IllegalStateException.class, () -> extension.configure(config, targets, null));
		}
		assertEquals(Config.DbType.Memory, db.getDatabaseType());
		assertEquals("", db.getDatabaseUrl());
		assertTrue(config.getCustomizes().isEmpty());
	}

	@Test
	void missingOptionalBackendNamesTheRequiredModule() throws Exception {
		var conf = new Config();
		conf.setNoDatabase(true);
		conf.setServerId(FastServerIds.TEST_DBH2_PROVIDER);
		conf.setServiceManager("disable");
		var app = new Application("MissingBackend", conf);
		var thread = Thread.currentThread();
		var loader = thread.getContextClassLoader();
		try {
			app.start();
			var db = new Config.DatabaseConf();
			db.setDatabaseType(Config.DbType.Dbh2);
			// 限制本次 ServiceLoader 查找只能看到 JDK 模块。
			thread.setContextClassLoader(ClassLoader.getPlatformClassLoader());
			var failure = assertThrows(IllegalStateException.class, () -> Config.createDatabase(app, db));
			assertTrue(failure.getMessage().contains("DatabaseType=Dbh2"));
		} finally {
			thread.setContextClassLoader(loader);
			app.stop();
		}
	}
}
