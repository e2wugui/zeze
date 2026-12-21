package harness;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;
import Zeze.Config;
import Zeze.Transaction.DatabaseJdbc;
import Zeze.Transaction.DatabaseMySql;
import Zeze.Transaction.DatabasePostgreSQL;
import Zeze.Transaction.DatabaseSqlServer;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;

import static org.junit.jupiter.api.Assertions.*;

@Fast
public class TestDatabaseConfigTest {
	private record Backend(Config.DbType type, String url, String driver, Class<? extends DatabaseJdbc> adapter) {
		String name() {
			return type.name();
		}
	}

	// 预期值独立于JdbcTestBackend，防止配置与断言共同依赖一个错误映射。
	private static final List<Backend> BACKENDS = List.of(
			new Backend(Config.DbType.MySql, "jdbc:mysql://localhost/test", "com.mysql.cj.jdbc.Driver", DatabaseMySql.class),
			new Backend(Config.DbType.PostgreSQL, "jdbc:postgresql://localhost/test", "org.postgresql.Driver", DatabasePostgreSQL.class),
			new Backend(Config.DbType.SqlServer, "jdbc:sqlserver://localhost;databaseName=test",
					"com.microsoft.sqlserver.jdbc.SQLServerDriver", DatabaseSqlServer.class));

	private static Stream<Backend> backends() {
		return BACKENDS.stream();
	}

	private static Config config() {
		var config = new Config();
		var database = new Config.DatabaseConf();
		database.setName("shared");
		database.setDatabaseName("test_database");
		database.setDistTxn(true);
		database.setDisableOperates(true);
		config.getDatabaseConfMap().put("shared", database);
		return config;
	}

	private static void assertSharedMemory(Config config) {
		var db = config.getDatabaseConfMap().get("shared");
		assertEquals(Config.DbType.Memory, db.getDatabaseType());
		assertEquals("", db.getDatabaseUrl());
		assertNull(db.getDruidConf());
		assertEquals("test_database", db.getDatabaseName());
		assertTrue(db.isDistTxn());
		assertTrue(db.isDisableOperates());
	}

	@Test
	public void absentSelectionKeepsMemoryConfiguration() {
		var config = config();
		var database = config.getDatabaseConfMap().get("shared");
		assertSame(config, TestDatabaseConfig.apply(config, null, null));
		assertSame(database, config.getDatabaseConfMap().get("shared"));
		assertSharedMemory(config);
	}

	@ParameterizedTest
	@MethodSource("backends")
	void selectsJdbcBackendBeforeApplicationConstruction(Backend backend) {
		var config = config();
		var database = config.getDatabaseConfMap().get("shared");
		var other = new Config.DatabaseConf();
		other.setName("other");
		other.setDatabaseType(Config.DbType.Memory); // 显式参与选择，不再按 setter 调用历史区别对待。
		config.getDatabaseConfMap().put("other", other);
		assertSame(config, TestDatabaseConfig.apply(config, backend.name(), backend.url()));
		assertEquals(java.util.Set.of("shared", "other"), config.getDatabaseConfMap().keySet());
		for (var db : config.getDatabaseConfMap().values()) {
			assertEquals(backend.type(), db.getDatabaseType());
			assertEquals(backend.url(), db.getDatabaseUrl());
			var druid = db.getDruidConf();
			assertNotNull(druid);
			assertEquals(backend.driver(), druid.driverClassName);
			assertEquals(0, druid.initialSize);
			assertEquals(0, druid.minIdle);
			assertEquals(4, druid.maxActive);
			assertEquals(61_000L, druid.minEvictableIdleTimeMillis);
			assertEquals(10_000L, druid.maxWait);
		}
		assertSame(database, config.getDatabaseConfMap().get("shared"));
		assertEquals("shared", database.getName());
		assertEquals("test_database", database.getDatabaseName());
		assertTrue(database.isDistTxn());
		assertTrue(database.isDisableOperates());
		// 重复准备不替换已经选择的后端。
		assertSame(config, TestDatabaseConfig.apply(config, "unsupported", null));
	}

	@Test
	public void keepsIndependentMemoryBucketsAndOtherBackends() {
		var config = config();
		var memory = config.getDatabaseConfMap().get("shared");
		memory.setDatabaseUrl("independent_bucket");
		var rocks = new Config.DatabaseConf();
		rocks.setDatabaseType(Config.DbType.RocksDb);
		rocks.setDatabaseUrl("rocks_home");
		config.getDatabaseConfMap().put("rocks", rocks);
		assertSame(config, TestDatabaseConfig.apply(config, "unsupported", null));
		assertEquals(Config.DbType.Memory, memory.getDatabaseType());
		assertEquals("independent_bucket", memory.getDatabaseUrl());
		assertEquals(Config.DbType.RocksDb, rocks.getDatabaseType());
		assertEquals("rocks_home", rocks.getDatabaseUrl());
	}

	@Test
	public void rejectsUnsupportedBackendWithoutChangingConfiguration() {
		var config = config();
		assertThrows(IllegalStateException.class, () -> TestDatabaseConfig.apply(config, "Redis", "redis://localhost"));
		assertSharedMemory(config);
	}

	@Test
	public void rocksDbSelectionCreatesIndependentDirectoriesPerDatabase() {
		var config = config();
		config.setGlobalCacheManagerHostNameOrAddress("127.0.0.1");
		var other = new Config.DatabaseConf();
		other.setName("other");
		config.getDatabaseConfMap().put("other", other);
		assertSame(config, TestDatabaseConfig.apply(config, "RocksDb", null));
		var urls = new java.util.HashSet<String>();
		assertEquals(java.util.Set.of("shared", "other"), config.getDatabaseConfMap().keySet());
		for (var db : config.getDatabaseConfMap().values()) {
			assertEquals(Config.DbType.RocksDb, db.getDatabaseType());
			assertTrue(db.getDatabaseUrl().contains("test-rocksdb"), "目录集中在build/test-rocksdb下");
			assertTrue(urls.add(db.getDatabaseUrl()), "每个数据库必须独立目录（目录锁不互斥、状态不共享）");
		}
		assertNull(config.getDatabaseConfMap().get("shared").getDruidConf(), "RocksDb不动连接池配置");
		assertEquals("", config.getGlobalCacheManagerHostNameOrAddress(), "RocksDb连Global配置一起摘（createDatabase硬闸）");
		assertFalse(config.hasGlobal());
		// 已选后端不重复切换（对齐JDBC路径的空集早退语义）。
		assertSame(config, TestDatabaseConfig.apply(config, "unsupported", null));
	}

	@Test
	public void rocksDbSelectionRejectsUrl() {
		var config = config();
		assertThrows(IllegalStateException.class,
				() -> TestDatabaseConfig.apply(config, "RocksDb", "jdbc:mysql://localhost/test"));
		assertSharedMemory(config);
	}

	@Test
	public void mongoDbSelectionAppliesUrlToEverySwitchableDatabase() {
		var config = config();
		config.setGlobalCacheManagerHostNameOrAddress("127.0.0.1");
		var other = new Config.DatabaseConf();
		other.setName("other");
		config.getDatabaseConfMap().put("other", other);
		var url = "mongodb://127.0.0.1:27017/?replicaSet=rs0";
		assertSame(config, TestDatabaseConfig.apply(config, "MongoDb", url));
		assertEquals(java.util.Set.of("shared", "other"), config.getDatabaseConfMap().keySet());
		for (var db : config.getDatabaseConfMap().values()) {
			assertEquals(Config.DbType.MongoDb, db.getDatabaseType());
			assertEquals(url, db.getDatabaseUrl());
			assertNull(db.getDruidConf(), "MongoDb不动连接池配置");
		}
		// databaseName不被重定向触碰：fixture预置的保持预置值，未预置的保持DatabaseConf默认。
		assertEquals("test_database", config.getDatabaseConfMap().get("shared").getDatabaseName());
		assertEquals("zeze_mongodb", config.getDatabaseConfMap().get("other").getDatabaseName());
		assertEquals("127.0.0.1", config.getGlobalCacheManagerHostNameOrAddress(),
				"MongoDb与GCM无互斥硬闸，Global保持（区别于RocksDb分支）");
		// 已选后端不重复切换（对齐JDBC路径的空集早退语义）。
		assertSame(config, TestDatabaseConfig.apply(config, "unsupported", null));
	}

	@Test
	public void mongoDbSelectionRequiresUrlPrefix() {
		for (var badUrl : new String[]{null, "", "jdbc:mysql://localhost/test"}) {
			var config = config();
			assertThrows(IllegalStateException.class, () -> TestDatabaseConfig.apply(config, "MongoDb", badUrl));
			assertSharedMemory(config);
		}
	}

	private static String dbh2Client(Path dir) throws Exception {
		return Files.writeString(dir.resolve("client.xml"), """
				<zeze ServerId="123">
					<DatabaseConf Name="" DatabaseType="Dbh2" DatabaseUrl="dbh2://localhost:12345/test"/>
					<CustomizeConf Name="Dbh2Config" LocalCommit="false" CommitServerAddress="localhost:12346" RpcTimeout="1000"/>
				</zeze>
				""").toString();
	}

	@Test
	public void dbh2SelectionAppliesClientConfiguration(@TempDir Path dir) throws Exception {
		var config = config();
		config.setServerId(42);
		config.setGlobalCacheManagerHostNameOrAddress("127.0.0.1");
		var other = new Config.DatabaseConf();
		other.setName("other");
		config.getDatabaseConfMap().put("other", other);
		assertSame(config, TestDatabaseConfig.apply(config, "Dbh2", null, dbh2Client(dir)));
		assertEquals(java.util.Set.of("shared", "other"), config.getDatabaseConfMap().keySet());
		for (var db : config.getDatabaseConfMap().values()) {
			assertEquals(Config.DbType.Dbh2, db.getDatabaseType());
			assertEquals("dbh2://localhost:12345/test", db.getDatabaseUrl());
			assertNull(db.getDruidConf());
		}
		var customize = config.getCustomizes().get("Dbh2Config");
		assertNotNull(customize);
		assertEquals("false", customize.getAttribute("LocalCommit"));
		assertEquals("localhost:12346", customize.getAttribute("CommitServerAddress"));
		assertEquals("1000", customize.getAttribute("RpcTimeout"));
		assertEquals(42, config.getServerId());
		assertEquals("test_database", config.getDatabaseConfMap().get("shared").getDatabaseName());
		assertEquals("127.0.0.1", config.getGlobalCacheManagerHostNameOrAddress());
		assertSame(config, TestDatabaseConfig.apply(config, "unsupported", null));
	}

	@Test
	public void commitServerKeepsItsOwnConfiguration() {
		var server = Config.load();
		assertFalse(server.getCustomizes().containsKey("Dbh2Config"));
		assertFalse(TestEnvLauncherListener.usesTestCommitServer(server));
		var service = server.getServiceConf("Zeze.Dbh2.Commit");
		assertNotNull(service);
		assertEquals(1, service.acceptorCount());
		service.forEachAcceptor(a -> {
			assertEquals("127.0.0.1", a.getIp());
			assertEquals(TestEnvLauncherListener.DBH2_COMMIT_SERVER_PORT, a.getPort());
		});
	}

	@Test
	public void testCommitServerOnlyStartsForItsRemoteClients(@TempDir Path dir) throws Exception {
		var client = Config.load(dbh2Client(dir));
		assertFalse(TestEnvLauncherListener.usesTestCommitServer(client));
		var section = client.getCustomizes().get("Dbh2Config");
		section.setAttribute("CommitServerAddress", "127.0.0.1:" + TestEnvLauncherListener.DBH2_COMMIT_SERVER_PORT);
		assertTrue(TestEnvLauncherListener.usesTestCommitServer(client));
		section.setAttribute("LocalCommit", "true");
		assertFalse(TestEnvLauncherListener.usesTestCommitServer(client));
		section.removeAttribute("LocalCommit");
		assertFalse(TestEnvLauncherListener.usesTestCommitServer(client));
	}

	@Test
	public void dbh2SelectionRejectsUrlAndAllowsDisabledServiceManager(@TempDir Path dir) throws Exception {
		var config = config();
		assertThrows(IllegalStateException.class,
				() -> TestDatabaseConfig.apply(config, "Dbh2", "dbh2://127.0.0.1:1/other"));
		assertSharedMemory(config);
		config.setServiceManager("disable");
		assertSame(config, TestDatabaseConfig.apply(config, "Dbh2", null, dbh2Client(dir)));
		assertEquals("disable", config.getServiceManager());
		assertEquals(Config.DbType.Dbh2, config.getDatabaseConfMap().get("shared").getDatabaseType());
	}

	@Test
	public void dbh2ConfigurationIsOnlyReadForSelectedSharedDatabases(@TempDir Path dir) throws Exception {
		var file = dir.resolve("missing.xml");
		var config = config();
		assertSame(config, TestDatabaseConfig.apply(config, null, null, file.toString()));
		assertSharedMemory(config);
		var exempt = TestDatabaseConfig.keepOriginal(config());
		assertSame(exempt, TestDatabaseConfig.apply(exempt, "Dbh2", null, file.toString()));
		assertSharedMemory(exempt);
		assertThrows(IllegalStateException.class,
				() -> TestDatabaseConfig.apply(config, "Dbh2", null, file.toString()));
		for (var element : List.of(
				"<!-- <DatabaseConf DatabaseType=\"Dbh2\" DatabaseUrl=\"dbh2://localhost:12345/test\"/> -->",
				"<DatabaseConf DatabaseType=\"Memory\"/>",
				"<DatabaseConf DatabaseType=\"Dbh2\" DatabaseUrl=\"http://localhost:12345/test\"/>")) {
			Files.writeString(file, "<zeze>" + element + "</zeze>");
			assertThrows(IllegalStateException.class,
					() -> TestDatabaseConfig.apply(config, "Dbh2", null, file.toString()));
			assertSharedMemory(config);
		}
	}

	@Test
	public void keepOriginalExemptsRedirect() {
		var config = config();
		assertSame(config, TestDatabaseConfig.keepOriginal(config));
		assertSame(config, TestDatabaseConfig.apply(config, "MySql", "jdbc:mysql://localhost/test"));
		assertSame(config, TestDatabaseConfig.apply(config, "RocksDb", null));
		assertSharedMemory(config);
	}

	/** 条件豁免（Infinite.Simulate形态：仅RocksDb豁免，MySQL/PG/MongoDb/Dbh2共享库
	 * 正是多App集群的生产拓扑放行重定向）。只用显式backend实参断言apply行为——
	 * keepOriginal重载的返回值取环境属性（zeze.test.database），重定向批下ambient≠null
	 * 会使"未选择=豁免true"类断言翻红（六后端soak首验@Dbh2/@MySQL/@PG/@Mongo四批实锤，
	 * RocksDb/Memory批ambient∈豁免集恰好为真——环境耦合红仅现于特定后端）。 */
	@Test
	public void conditionalKeepOriginalExemptsOnlyListedBackends(@TempDir Path dir) throws Exception {
		// 未选择后端（Memory形态）：豁免。
		var config = config();
		TestDatabaseConfig.keepOriginal(config, Config.DbType.RocksDb);
		assertSame(config, TestDatabaseConfig.apply(config, null, null));

		// 所选∈集合：豁免。
		var rocks = config();
		TestDatabaseConfig.keepOriginal(rocks, Config.DbType.RocksDb);
		assertSame(rocks, TestDatabaseConfig.apply(rocks, "RocksDb", null));
		assertSharedMemory(rocks);

		// 所选∉集合：放行重定向（Memory空url库被切换）。
		var dbh2 = config();
		TestDatabaseConfig.keepOriginal(dbh2, Config.DbType.RocksDb);
		var applied = TestDatabaseConfig.apply(dbh2, "Dbh2", null, dbh2Client(dir));
		assertSame(dbh2, applied);
		assertEquals(Config.DbType.Dbh2, dbh2.getDatabaseConfMap().get("shared").getDatabaseType());
		assertEquals("dbh2://localhost:12345/test", dbh2.getDatabaseConfMap().get("shared").getDatabaseUrl());
	}

	@ParameterizedTest
	@MethodSource("backends")
	void rejectsMissingUrlWithoutChangingConfiguration(Backend backend) {
		for (var url : new @Nullable String[]{null, "", " "}) {
			var config = config();
			assertThrows(IllegalStateException.class, () -> TestDatabaseConfig.apply(config, backend.name(), url));
			assertSharedMemory(config);
		}
	}

	@Test
	void unselectedJdbcTestsHaveNoConfiguration() {
		for (var backend : BACKENDS)
			assertNull(TestDatabaseConfig.jdbcTestConf(backend.type(), null, null));
	}

	@ParameterizedTest
	@MethodSource("backends")
	void jdbcTestsSelectExactlyOneBackend(Backend backend) {
		for (var expected : BACKENDS) {
			var conf = TestDatabaseConfig.jdbcTestConf(expected.type(), backend.name(), backend.url());
			if (expected.type() == backend.type()) {
				assertNotNull(conf);
				assertEquals(expected.type(), conf.getDatabaseType());
				assertEquals(backend.url(), conf.getDatabaseUrl());
			} else
				assertNull(conf);
		}
	}

	@Test
	void explicitInvalidJdbcSelectionFailsEvenForAnotherBackend() {
		assertThrows(IllegalStateException.class,
				() -> TestDatabaseConfig.jdbcTestConf(Config.DbType.MySql, "SqlServer", null));
		assertThrows(IllegalStateException.class,
				() -> TestDatabaseConfig.jdbcTestConf(Config.DbType.MySql, "unknown", "jdbc:unknown:test"));
		assertThrows(IllegalStateException.class,
				() -> TestDatabaseConfig.jdbcTestConf(Config.DbType.MySql, null, "jdbc:mysql://localhost/test"));
	}

	@ParameterizedTest
	@CsvSource({"MySql,jdbc:postgresql://localhost/test", "PostgreSQL,jdbc:sqlserver://localhost",
			"SqlServer,jdbc:mysql://localhost/test"})
	void mismatchedUrlFailsWithoutChangingConfiguration(String backend, String url) {
		var config = config();
		assertThrows(IllegalStateException.class, () -> TestDatabaseConfig.apply(config, backend, url));
		assertSharedMemory(config);
	}

	@ParameterizedTest
	@MethodSource("backends")
	void selectedDriverAndAdapterAreAvailable(Backend backend) throws Exception {
		assertNotNull(Class.forName(backend.driver()));
		var conf = TestDatabaseConfig.jdbcConf(backend.name(), backend.url());
		conf.setDisableOperates(true);
		var database = JdbcTestBackend.of(backend.type()).create(conf);
		try {
			assertInstanceOf(backend.adapter(), database);
		} finally {
			database.close();
		}
	}
}
