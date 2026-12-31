package Zeze;

import harness.FastServerIds;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.util.concurrent.atomic.AtomicBoolean;

import Zeze.Util.DeadlockBreaker;
import harness.Fast;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** 清理步骤失败后继续完成停机，最终向调用方报告异常。 */
@Fast
public class TestStopStepIsolation {
	// 独立serverId+url：@Fast类并行时避免本地RocksCache目录互撞（对齐TestCheckpointRunThreadSentinel）。
	private static final int SERVER_ID = FastServerIds.TEST_STOP_STEP_ISOLATION;

	private Application app;

	@BeforeEach
	public void setUp() throws Exception {
		var conf = new Config();
		conf.setServiceManager("disable");
		conf.setServerId(SERVER_ID);
		conf.setDefaultTableConf(new Config.TableConf()); // 裸Config不会补默认值
		var dbConf = new Config.DatabaseConf();
		dbConf.setDatabaseType(Config.DbType.Memory);
		dbConf.setDatabaseUrl("stop_isolation_" + SERVER_ID);
		conf.getDatabaseConfMap().put("", dbConf);
		app = new Application("TestStopStepIsolation", conf);
		app.start();
	}

	@AfterEach
	public void tearDown() {
		if (app.getStartState() != Application.StartState.eStopped) {
			try {
				app.stop(); // 未修复时stop抛异常滞留eStopping：兜底再停一次清理
			} catch (Exception ignored) {
				// 旧代码遗留半停状态时尽力而为
			}
		}
	}

	@Test
	public void testStopCompletesWhenShutdownStepThrows() throws Exception {
		// start()创建的本地RocksCache目录（stop中段才删除），作为"后续步骤未被跳过"的哨兵。
		var cacheDir = new File("zeze_local_" + SERVER_ID);
		assertTrue(cacheDir.exists(), "前置：启动后本地RocksCache目录存在");

		var field = Application.class.getDeclaredField("deadlockBreaker");
		field.setAccessible(true);
		var original = (DeadlockBreaker)field.get(app);
		var invoked = new AtomicBoolean();
		try {
			field.set(app, new DeadlockBreaker(app) {
				@Override
				public void shutdown() {
					original.shutdown();
					invoked.set(true);
					throw new RuntimeException("simulated shutdown failure");
				}
			});
			assertEquals("simulated shutdown failure", assertThrows(RuntimeException.class, app::stop).getMessage());
			assertTrue(invoked.get(), "故障步骤必须实际执行");
		} finally {
			original.shutdown();
		}
		assertEquals(Application.StartState.eStopped, app.getStartState(),
				"终态必达eStopped，不得滞留eStopping");
		assertFalse(cacheDir.exists(), "失败步骤之后的收尾（LocalRocksCache关闭+目录删除）不得被跳过");
	}
}
