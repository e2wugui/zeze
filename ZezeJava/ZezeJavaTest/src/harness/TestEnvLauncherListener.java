package harness;

import java.util.ArrayDeque;
import java.util.HashSet;
import Zeze.Config;
import Zeze.Services.GlobalCoordinatorServer;
import Zeze.Services.ServiceManagerServer;
import Zeze.Util.Task;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.junit.platform.launcher.LauncherSession;
import org.junit.platform.launcher.LauncherSessionListener;
import org.junit.platform.launcher.TestExecutionListener;
import org.junit.platform.launcher.TestIdentifier;
import org.junit.platform.launcher.TestPlan;
import org.jspecify.annotations.Nullable;

/**
 * 在测试 JVM 内按需启动基础服务。通过 ServiceLoader 自动注册
 * （META-INF/services/org.junit.platform.launcher.LauncherSessionListener），
 * IDEA / gradle / ConsoleLauncher 三个入口统一生效。
 *
 * <ul>
 * <li>懒启动：会话开启时不启动（此时还不知道要跑哪些测试），注册 TestExecutionListener，
 *     等测试计划就绪（testPlanExecutionStarted，先于任何用例执行）后按标签决定——
 *     混合计划中非 fast 用例触发环境启动，环境供同一计划使用；纯 @Fast 计划（含 Fast + Extra 专项）零环境开销；</li>
 * <li>启动 ServiceManager(5001)、GlobalCoordinatorServer(5002) 及所选数据库扩展的配套服务。</li>
 * <li>端口已被占用（比如已有外部启动的同端口服务在跑）时不启动、直接复用，会话结束时也不负责关闭；</li>
 * <li>按启动逆序关闭本次会话的资源，让应用在数据库和基础服务仍可用时完成最终检查点。</li>
 * <li>@Bench 的 A/B/C 事务场景同样依赖 SM/Global（见 build.gradle bench 任务），故免环境只认 fast 标签；</li>
 * <li>Gradle 的三个 Fast 任务由 build.gradle 设置 -Dzeze.test.env=off；
 *     懒启动机制下该属性退化为强制逃生门（设了就永不启动，与计划内容无关）。</li>
 * </ul>
 */
public class TestEnvLauncherListener implements LauncherSessionListener {
	public static final String ENV_OFF_PROPERTY = "zeze.test.env";
	public static final int SERVICE_MANAGER_PORT = 5001;
	public static final int GLOBAL_COORDINATOR_PORT = 5002;
	private static final Logger logger = LogManager.getLogger(TestEnvLauncherListener.class);

	private static @Nullable ServiceManagerServer serviceManager;

	// 主SM实例访问器：测试用它做"Identify已在SM侧生效"的确定性同步（轮询会话identifyServerId，
	// 对齐TestTakeoverIdentifySuspect的修法）——WaitReady只等TCP连接不够（30轮压测实证）。
	// 复用外部 SM 时返回 null，TestTakeoverTimerDemoApp.awaitIdentifyEffect 通过 assumeTrue 跳过。
	public static @Nullable ServiceManagerServer serviceManager() {
		return serviceManager;
	}

	private static final ArrayDeque<AutoCloseable> resources = new ArrayDeque<>();
	private static boolean envStarted;

	/** 跨用例共享的应用注册到当前测试会话。直跑应用时仍由自己的 JVM 退出钩子收尾。 */
	public static synchronized void closeWithSession(AutoCloseable application) {
		if (envStarted)
			resources.push(application);
	}

	@Override
	public void launcherSessionOpened(LauncherSession session) {
		if (!ForkedJvmExtension.isChildProcess())
			TestSchemas.initialize();
		if ("off".equalsIgnoreCase(System.getProperty(ENV_OFF_PROPERTY)))
			return;
		session.getLauncher().registerTestExecutionListeners(new TestExecutionListener() {
			@Override
			public void testPlanExecutionStarted(TestPlan testPlan) {
				if (hasNonFastTest(testPlan))
					startEnv();
			}
		});
	}

	// @Fast 的契约是自包含（不依赖 SM/GlobalCoordinator/外部数据库）；fast 之外的测试（含 @Bench）按约定需要环境。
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

	static Config prepareGlobalConfig(Config config, @Nullable String backend, @Nullable String url) {
		// 未选后端、显式 Memory 或与 GlobalCoordinator 互斥的 RocksDb（豁免 RocksDb 的多 App 测试沿用 Memory("") 与 GlobalCoordinator 协作）
		// 均保持默认 Memory 配置，不为 GlobalCoordinator 生成无用临时 RocksDb 目录。
		if (backend == null || Config.DbType.Memory.name().equals(backend)
				|| Config.DbType.RocksDb.name().equals(backend))
			return config;
		return TestDatabaseConfig.apply(config, backend, url);
	}

	private static synchronized void startEnv() {
		if (envStarted)
			return;
		try {
			Task.tryInitThreadPool();
			if (!TestEnv.portReachable("127.0.0.1", SERVICE_MANAGER_PORT)) {
				// 与 ServiceManagerServer.main 无参默认一致（Conf 由构造函数内部 parseCustomize，无需在此解析）
				var config = Config.load();
				serviceManager = new ServiceManagerServer(null, SERVICE_MANAGER_PORT, config);
				resources.push(serviceManager);
			}
			// 先启动数据库扩展配套服务（如 Dbh2 CommitServer），再启动同库 GlobalCoordinator；
			// LIFO 关闭顺序也确保 GlobalCoordinator 先停、数据库配套服务后停。
			var backend = System.getProperty("zeze.test.database");
			var provider = TestDatabaseConfig.extension(backend);
			if (provider != null) {
				var environment = provider.startEnvironment();
				if (environment != null)
					resources.push(environment);
			}
			if (!TestEnv.portReachable("127.0.0.1", GLOBAL_COORDINATOR_PORT)) {
				var global = new GlobalCoordinatorServer();
				var globalConfig = prepareGlobalConfig(Config.load(), backend, System.getProperty("zeze.test.database.url"));
				global.start(null, GLOBAL_COORDINATOR_PORT, globalConfig);
				resources.push(global::stop);
			}
			envStarted = true;
		} catch (Exception e) {
			stopEnv();
			throw new IllegalStateException("启动测试环境失败，请检查 SM(5001)、GlobalCoordinator(5002) 和测试数据库配置", e);
		}
	}

	@Override
	public void launcherSessionClosed(LauncherSession session) {
		stopEnv();
	}

	private static synchronized void stopEnv() {
		envStarted = false;
		while (!resources.isEmpty()) {
			var resource = resources.pop();
			try {
				resource.close();
			} catch (Exception e) {
				logger.error("close test resource {} failed", resource, e);
			}
		}
		serviceManager = null;
	}
}
