package Zeze.Dbh2;

import java.net.URL;
import java.util.List;
import java.util.Objects;
import javax.xml.parsers.DocumentBuilderFactory;
import Zeze.Config;
import Zeze.Net.Acceptor;
import Zeze.Net.ServiceConf;
import harness.TestDatabaseProvider;
import harness.TestEnv;
import org.jspecify.annotations.Nullable;

/** 为通用框架测试提供 Dbh2 客户端配置及可复用的提交服务。 */
public final class Dbh2TestProvider implements TestDatabaseProvider {
	private static final String HOST = "127.0.0.1";
	private static final int PORT = 7788;
	private static final String COMMIT_SERVICE = "Zeze.Dbh2.Commit";
	private final URL xml;

	public Dbh2TestProvider() {
		this(Objects.requireNonNull(Dbh2TestProvider.class.getResource("dbh2.xml"), "缺少 Dbh2 测试配置 dbh2.xml"));
	}

	Dbh2TestProvider(URL xml) {
		this.xml = xml;
	}

	@Override
	public Config.DbType getType() {
		return Config.DbType.Dbh2;
	}

	// 每个应用独立解析配置，避免共享可变的 DOM 元素和网络服务。
	private Config loadClient() {
		var client = new Config();
		try (var input = xml.openStream()) {
			var builder = DocumentBuilderFactory.newDefaultNSInstance().newDocumentBuilder();
			client.parse(builder.parse(input).getDocumentElement());
		} catch (Exception e) {
			throw new IllegalStateException("无法加载 Dbh2 测试配置 " + xml, e);
		}
		var source = client.getDatabaseConfMap().get("");
		if (source == null || source.getDatabaseType() != getType())
			throw new IllegalStateException(xml + " 必须配置默认 Dbh2 数据库");
		if (!source.getDatabaseUrl().startsWith("dbh2://"))
			throw new IllegalStateException(xml + " 的 DatabaseUrl 需要 dbh2:// 前缀");
		return client;
	}

	private static Dbh2Config settings(Config client) {
		var settings = new Dbh2Config();
		client.parseCustomize(settings);
		return settings;
	}

	private static ServiceConf commitService(int port) {
		var service = new ServiceConf();
		service.addAcceptor(new Acceptor(port, HOST));
		return service;
	}

	@Override
	public void configure(Config config, List<Config.DatabaseConf> databases, @Nullable String url) {
		if (url != null && !url.isBlank())
			throw new IllegalStateException("zeze.test.database=Dbh2 不接受 zeze.test.database.url，"
					+ "请在 dbh2.xml 中设置 DatabaseUrl");
		var client = loadClient();
		var dbh2 = settings(client);
		var dbh2Url = client.getDatabaseConfMap().get("").getDatabaseUrl();
		for (var db : databases) {
			db.setDatabaseType(getType());
			db.setDatabaseUrl(dbh2Url);
		}
		var section = client.getCustomizes().get(dbh2.getName());
		if (section != null)
			config.getCustomizes().put(dbh2.getName(), section);
		// 本地模式下每个应用独占一个动态端口，避免多应用共享配置时相互冲突。
		if (dbh2.isLocalCommit())
			config.getServiceConfMap().putIfAbsent(COMMIT_SERVICE, commitService(0));
	}

	private static boolean usesTestCommitServer(Dbh2Config client) {
		return !client.isLocalCommit() && HOST.equals(client.getCommitServerHost())
				&& client.getCommitServerPort() == PORT;
	}

	@Override
	public @Nullable AutoCloseable startEnvironment() throws Exception {
		if (!usesTestCommitServer(settings(loadClient())) || TestEnv.portReachable(HOST, PORT))
			return null;
		// 独立协调器使用本地提交，不继承客户端的远程提交配置。
		var server = new Config();
		server.getServiceConfMap().put(COMMIT_SERVICE, commitService(PORT));
		return new CommitServer(server);
	}

	@Override
	public void verify(Zeze.Transaction.Database database, boolean environmentEnabled) {
		if (!(database instanceof Database db))
			throw new AssertionError("预期 Dbh2 数据库，实际为 " + database.getClass().getName());
		if (environmentEnabled && usesTestCommitServer(db.getAgentManager().getDbh2Config())
				&& !TestEnv.portReachable(HOST, PORT))
			throw new AssertionError("Dbh2 远程提交服务未启动");
	}
}
