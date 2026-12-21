package harness;

import java.util.Objects;
import org.jspecify.annotations.Nullable;
import java.util.HashSet;
import Zeze.Config;
import Zeze.Services.GlobalCacheManagerAsyncServer;
import Zeze.Services.ServiceManagerServer;
import Zeze.Util.Task;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.junit.platform.launcher.LauncherSession;
import org.junit.platform.launcher.LauncherSessionListener;
import org.junit.platform.launcher.TestExecutionListener;
import org.junit.platform.launcher.TestIdentifier;
import org.junit.platform.launcher.TestPlan;

/**
 * 在测试 JVM 内按需启动基础服务。通过 ServiceLoader 自动注册
 * （META-INF/services/org.junit.platform.launcher.LauncherSessionListener），
 * IDEA / gradle / ConsoleLauncher 三个入口统一生效。
 *
 * <ul>
 * <li>懒启动：会话开启时不启动（此时还不知道要跑哪些测试），注册 TestExecutionListener，
 *     等测试计划就绪（testPlanExecutionStarted，先于任何用例执行）后按标签决定——
 *     混合计划中非 fast 用例触发环境启动，环境供同一计划使用；纯 @Fast 计划（含 Fast + Extra 专项）零环境开销；</li>
 * <li>启动 ServiceManager(5001) 和 GlobalCacheManagerAsyncServer(5002)，Dbh2 远程提交模式另启 CommitServer(7788)。</li>
 * <li>端口已被占用（比如已有外部启动的同端口服务在跑）时不启动、直接复用，会话结束时也不负责关闭；</li>
 * <li>仅关闭自己启动的服务；同一 JVM 内多次执行测试计划只启动一次；</li>
 * <li>@Bench 的 A/B/C 事务场景同样依赖 SM/Global（见 build.gradle bench 任务），故免环境只认 fast 标签；</li>
 * <li>Gradle 的三个 Fast 任务由 build.gradle 设置 -Dzeze.test.env=off；
 *     懒启动机制下该属性退化为强制逃生门（设了就永不启动，与计划内容无关）。</li>
 * </ul>
 */
public class TestEnvLauncherListener implements LauncherSessionListener {
	public static final String ENV_OFF_PROPERTY = "zeze.test.env";
	public static final int SERVICE_MANAGER_PORT = 5001;
	public static final int GLOBAL_CACHE_MANAGER_PORT = 5002;
	// Dbh2远程提交模式的CommitServer端口：与ZezeJavaTest/zeze.xml的Zeze.Dbh2.Commit
	// Acceptor一致（TestDatabaseConfigTest漂移守卫校验）。与 projects/Dbh2/test 的部署配置相同。
	public static final int DBH2_COMMIT_SERVER_PORT = 7788;

	private static final Logger logger = LogManager.getLogger(TestEnvLauncherListener.class);

	private static @Nullable ServiceManagerServer serviceManager;

	// 主SM实例访问器：测试用它做"Identify已在SM侧生效"的确定性同步（轮询会话identifyServerId，
	// 对齐TestTakeoverIdentifySuspect的修法）——WaitReady只等TCP连接不够（30轮压测实证）。
	// 复用外部SM形态（5001被占，本listener未自启）返回null：调用方（TestTakeoverTimerDemoApp
	// .awaitIdentifyEffect）以assumeTrue跳过（2026-11-12 soak@dbh2复用外部SM批，原requireNonNull
	// 在访问器内即抛NPE，跳过逻辑够不着）。
	public static @Nullable ServiceManagerServer serviceManager() {
		return serviceManager;
	}
	private static @Nullable GlobalCacheManagerAsyncServer globalCacheManager;
	private static boolean globalCacheManagerStarted;
	// Dbh2远程提交模式的进程内CommitServer（仅zeze.test.database=Dbh2时启动）：
	// 协调端点常驻，被中断的2pc由其自治恢复；本地CommitRocks落cwd跨车道持久，
	// 后继车道/批次start时redoTimer重放前任未决事务——跨生命周期自愈。
	private static @Nullable AutoCloseable dbh2CommitServer;
	private static boolean envStarted;

	@Override
	public void launcherSessionOpened(LauncherSession session) {
		if ("off".equalsIgnoreCase(System.getProperty(ENV_OFF_PROPERTY)))
			return;
		session.getLauncher().registerTestExecutionListeners(new TestExecutionListener() {
			@Override
			public void testPlanExecutionStarted(TestPlan testPlan) {
				if (!envStarted && hasNonFastTest(testPlan))
					startEnv();
			}
		});
	}

	// @Fast 的契约是自包含（不依赖 SM/GCM/外部数据库）；fast 之外的测试（含 @Bench）按约定需要环境。
	// 按 isTest() 粒度判断：类级标签会落到每个方法标识上，非 fast 类里的 fast 方法不会误触发。
	private static boolean hasNonFastTest(TestPlan testPlan) {
		var pending = testPlan.getRoots();
		while (!pending.isEmpty()) {
			var next = new HashSet<TestIdentifier>();
			for (var id : pending) {
				if (id.isTest() && id.getTags().stream().noneMatch(tag -> "fast".equals(tag.getName())))
					return true;
				next.addAll(testPlan.getChildren(id));
			}
			pending = next;
		}
		return false;
	}

	// 本地提交和自备远程服务均无需测试环境占用 7788。
	static boolean usesTestCommitServer(Config client) {
		var section = client.getCustomizes().get("Dbh2Config");
		return section != null && "false".equalsIgnoreCase(section.getAttribute("LocalCommit"))
				&& ("127.0.0.1:" + DBH2_COMMIT_SERVER_PORT).equals(section.getAttribute("CommitServerAddress"));
	}

	private static synchronized void startEnv() {
		if (envStarted)
			return;
		envStarted = true;
		try {
			Task.tryInitThreadPool();
			if (!TestEnv.portReachable("127.0.0.1", SERVICE_MANAGER_PORT)) {
				// 与 ServiceManagerServer.main 无参默认一致（Conf 由构造函数内部 parseCustomize，无需在此解析）
				var config = Config.load();
				serviceManager = new ServiceManagerServer(null, SERVICE_MANAGER_PORT, config);
			}
			if (!TestEnv.portReachable("127.0.0.1", GLOBAL_CACHE_MANAGER_PORT)) {
				globalCacheManager = new GlobalCacheManagerAsyncServer();
				globalCacheManager.start(null, GLOBAL_CACHE_MANAGER_PORT, null);
				globalCacheManagerStarted = true;
			}
			// 客户端由 dbh2.xml 决定提交方式。独立的 CommitServer 从 zeze.xml 读取监听地址。
			if ("Dbh2".equals(System.getProperty("zeze.test.database"))
					&& usesTestCommitServer(Config.load(TestDatabaseConfig.DBH2_XML))
					&& !TestEnv.portReachable("127.0.0.1", DBH2_COMMIT_SERVER_PORT)) {
				// 只有选用 Dbh2 的测试运行时才装载该模块。
				dbh2CommitServer = Class.forName("Zeze.Dbh2.CommitServer").asSubclass(AutoCloseable.class)
						.getConstructor().newInstance();
			}
		} catch (Exception e) {
			throw new IllegalStateException("启动测试环境失败，请检查 SM(5001)、GCM(5002)"
					+ " 及启用 Dbh2 时的 CommitServer(7788) 端口", e);
		}
	}

	@Override
	public void launcherSessionClosed(LauncherSession session) {
		if (dbh2CommitServer != null) {
			var server = dbh2CommitServer;
			dbh2CommitServer = null;
			try {
				server.close();
			} catch (Exception e) {
				logger.error("close Dbh2CommitServer failed", e);
			}
		}
		if (globalCacheManagerStarted) {
			globalCacheManagerStarted = false;
			try {
				Objects.requireNonNull(globalCacheManager).stop();
			} catch (Exception e) {
				logger.error("close GlobalCacheManagerAsyncServer failed", e);
			}
			globalCacheManager = null;
		}
		if (serviceManager != null) {
			var sm = serviceManager;
			serviceManager = null;
			try {
				sm.close();
			} catch (Exception e) {
				logger.error("close ServiceManagerServer failed", e);
			}
		}
	}
}
