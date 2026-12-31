package Zeze.Services.RocketMQ;

import harness.Extra;
import java.lang.reflect.Field;
import java.util.concurrent.atomic.AtomicInteger;
import Zeze.Application;
import Zeze.Config;
import harness.Fast;
import harness.FastServerIds;
import org.apache.rocketmq.client.ClientConfig;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceLock;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;

/** FND30 rocketmq-01：准备客户端时才计入 liveInstances，重复 stop 只能归还一次。 */
@Fast
@ResourceLock("rocketmq.producer.processSlot") // liveInstances 是进程级静态状态，与其它 Producer 测试串行
@Extra
public class TestProducerStopIdempotency {
	// 两个独立 serverId+派生 url：多实例拓扑=多 Application（对齐 TestProducerMultipleInstancesShareProcess），
	// 同一 Application 双注册会撞 duplicate table。
	private static final int SERVER_ID = FastServerIds.TEST_PRODUCER_STOP_IDEMPOTENCY;
	private static final int SERVER_ID2 = SERVER_ID + 1;
	private static final String GROUP = "testStopIdempotent";

	private Application app;
	private Application app2;

	private static Application newApp(int serverId, String name) throws Exception {
		var conf = new Config();
		conf.setServiceManager("disable");
		conf.setServerId(serverId);
		conf.setDefaultTableConf(new Config.TableConf()); // 裸Config不会补默认值
		var dbConf = new Config.DatabaseConf();
		dbConf.setDatabaseType(Config.DbType.Memory);
		dbConf.setDatabaseUrl("rocketmq_stop_idempotent_" + serverId);
		conf.getDatabaseConfMap().putIfAbsent("", dbConf);
		return new Application(name, conf);
	}

	@BeforeEach
	public void setUp() throws Exception {
		app = newApp(SERVER_ID, "TestProducerStopIdempotent1");
		app2 = newApp(SERVER_ID2, "TestProducerStopIdempotent2");
	}

	@AfterEach
	public void tearDown() throws Exception {
		app.stop();
		app2.stop();
	}

	@Test
	public void repeatedStopDoesNotDoubleDecrementLiveInstances() throws Exception {
		var before = liveInstances();
		var p1 = new Producer(app, GROUP, new ClientConfig());
		Producer p3 = null;
		try {
			var p2 = new Producer(app2, GROUP, new ClientConfig());
			assertEquals(before, liveInstances(), "构造不占用进程计数");
			p1.prepareClient();
			p2.prepareClient();
			assertEquals(before + 2, liveInstances());
			assertDoesNotThrow(p2::stop, "首次 stop 必须成功");
			assertDoesNotThrow(p2::stop,
					"重复 stop 必须无害（shutdown 族幂等，集成层有充分理由假设 stop 幂等）");
			assertEquals(before + 1, liveInstances(),
					"p1 仍在线：重复 stop 不得重复递减 liveInstances（修复前下漂到 " + (before)
							+ "，多实例告警判据被静默瓦解）");
			// p1 在线时重建：准备客户端时的计数应达 before+2（&gt;before+1），warn 判据成立——修复前仅 before+1 不告警。
			// stop 已自带 tSent 反注册（成对收口），同 app 重建无需手工补。
			p3 = assertDoesNotThrow(() -> new Producer(app2, GROUP, new ClientConfig()),
					"stop 幂等修复不得影响重建路径");
			p3.prepareClient();
			assertEquals(before + 2, liveInstances(), "p1+p3 双在线：准备客户端时的计数使 liveInstances>1 告警判据成立");
		} finally {
			if (p3 != null)
				p3.stop();
			p1.stop();
		}
		assertEquals(before, liveInstances(), "全部停机后计数归还基线");
	}

	// liveInstances 为 private static：读数走反射（告警判据的等价可观测量，不为测试放宽封装）。
	private static int liveInstances() throws Exception {
		Field field = Producer.class.getDeclaredField("liveInstances");
		field.setAccessible(true);
		return ((AtomicInteger)field.get(null)).get();
	}
}
