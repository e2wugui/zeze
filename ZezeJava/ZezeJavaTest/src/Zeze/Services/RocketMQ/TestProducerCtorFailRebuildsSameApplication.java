package Zeze.Services.RocketMQ;

import harness.Extra;
import Zeze.Application;
import Zeze.Config;
import harness.Fast;
import harness.FastServerIds;
import org.apache.rocketmq.client.ClientConfig;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceLock;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** 先复制客户端配置，再登记 tSent。构造失败不得留下登记，也不得移除已有实例的表。 */
@Fast
@ResourceLock("rocketmq.producer.processSlot") // 与其他构造 Producer 的用例串行（共享进程级 liveInstances 计数）
@Extra
public class TestProducerCtorFailRebuildsSameApplication {
	// 独立serverId+派生url：本用例只触登记路径不start（无缓存目录），派生url防Memory桶互撞。
	private static final int SERVER_ID = FastServerIds.TEST_PRODUCER_CTOR_FAIL_REBUILDS;

	private Application app;

	private static Application newApp() throws Exception {
		var conf = new Config();
		conf.setServiceManager("disable");
		conf.setServerId(SERVER_ID);
		conf.setDefaultTableConf(new Config.TableConf()); // 裸Config不会补默认值
		var dbConf = new Config.DatabaseConf();
		dbConf.setDatabaseType(Config.DbType.Memory);
		dbConf.setDatabaseUrl("rocketmq_ctor_rollback_" + SERVER_ID);
		conf.getDatabaseConfMap().putIfAbsent("", dbConf);
		return new Application("TestProducerCtorRollback", conf);
	}

	@BeforeEach
	public void setUp() throws Exception {
		app = newApp();
	}

	@AfterEach
	public void tearDown() throws Exception {
		app.stop();
	}

	// 计数仅用于诊断，多实例合法，单凭下次构造成功无法证明计数已经归还。
	private static int liveInstances() throws ReflectiveOperationException {
		var field = Producer.class.getDeclaredField("liveInstances");
		field.setAccessible(true);
		return ((java.util.concurrent.atomic.AtomicInteger)field.get(null)).get();
	}

	@Test
	public void invalidConfigLeavesTableAvailableForRebuild() throws Exception {
		int before = liveInstances();
		var failure = new RuntimeException("injected config read failure");
		// 注入点：copyRoutingIdentity在RegisterZezeTables之前调用，且首个读取就是getNamesrvAddr。
		var boom = new ClientConfig() {
			@Override
			public String getNamesrvAddr() {
				throw failure;
			}
		};
		assertSame(failure, assertThrows(RuntimeException.class, () -> new Producer(app, "testCtorRollback", boom)));
		assertEquals(before, liveInstances());
		var p = assertDoesNotThrow(() -> new Producer(app, "testCtorRollback", new ClientConfig()),
				"配置读取失败后应能在同一个应用中重建 Producer");
		p.stop();
		// 关闭未启动的 Producer 也应移除本地表登记。
		var p2 = assertDoesNotThrow(() -> new Producer(app, "testCtorRollback", new ClientConfig()),
				"未启动就 stop 也应允许重新登记表");
		p2.stop();
	}

	/** 对照（防矫枉过正）：失败点在RegisterZezeTables自身（duplicate table，注册未发生）时，
	 * 失败构造的回滚不得摘掉注册者的活表——否则在线Producer的tSent被静默移出注册表。 */
	@Test
	public void ctorFailAtRegisterKeepsExistingTable() throws Exception {
		int before = liveInstances();
		var p1 = new Producer(app, "testCtorFailAtReg", new ClientConfig());
		try {
			var ex = assertThrows(IllegalStateException.class,
					() -> new Producer(app, "testCtorFailAtReg", new ClientConfig()),
					"在线实例的表仍注册中，第二次构造应在RegisterZezeTables处失败");
			assertTrue(ex.getMessage().contains("duplicate table"), ex::getMessage);
			assertEquals(before, liveInstances());
			assertSame(p1._tSent, app.getTable(p1._tSent.getId()),
					"注册未发生的失败构造不得反注册在线实例的tSent（removeTable按id/name删）");
		} finally {
			p1.stop();
		}
		assertEquals(before, liveInstances());
		var p3 = Assertions.assertDoesNotThrow(() -> new Producer(app, "testCtorFailAtReg", new ClientConfig()),
				"失败释放计数后重建可行（既有契约不回归）");
		p3.stop();
	}
}
