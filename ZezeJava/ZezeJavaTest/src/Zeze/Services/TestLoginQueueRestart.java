package Zeze.Services;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import Zeze.Builtin.LoginQueue.PutLoginToken;
import Zeze.Config;
import Zeze.Net.Service;
import Zeze.Services.TestLoginQueueCapacity.Socket;
import Zeze.Util.DaemonTimer;
import Zeze.Util.Task;
import harness.Fast;

/** 重启后周期广播恢复，上一轮已消耗的分配额度不应带入新服务。 */
@Fast
public class TestLoginQueueRestart {
	static {
		Task.tryInitThreadPool();
	}

	private static DaemonTimer allocateDaemonOf(LoginQueue lq) throws Exception {
		var field = LoginQueue.class.getDeclaredField("allocateDaemon");
		field.setAccessible(true);
		return (DaemonTimer)field.get(lq);
	}

	@Test
	public void testRestartRebuildsAllocateTickAndResetsThrottle() throws Exception {
		var broadcast = new java.util.concurrent.CountDownLatch(1);
		var restarted = new java.util.concurrent.atomic.AtomicBoolean();
		var config = new Config();
		var service = new Service("LoginQueueRestart", config);
		var lq = new TestLoginQueueCapacity.TimedQueue(config, 1) {
			@Override
			void broadcastQueuePositions() {
				super.broadcastQueuePositions();
				if (restarted.get())
					broadcast.countDown();
			}
		};
		try {
			lq.start();
			var daemon = allocateDaemonOf(lq);
			Assertions.assertFalse(daemon.isShutdown(), "start后分配tick必须处于运行态");

			TestLoginQueueCapacity.registerMockServer(lq, "links", new Socket(service), 10);
			Assertions.assertFalse(lq.tryOnAccept(new Socket(service)), "首次直通");
			Assertions.assertTrue(lq.tryOnAccept(new Socket(service)), "同秒额度耗尽");

			lq.stop();
			Assertions.assertTrue(daemon.isShutdown(), "stop必须关停分配tick");

			restarted.set(true);
			daemon.setPeriodMs(100);
			lq.start();
			Assertions.assertFalse(allocateDaemonOf(lq).isShutdown(),
					"restart后分配tick必须恢复运行（修复前：final字段已被cancel，永久失去分配tick与位置广播）");

			var client = new Socket(service);
			Assertions.assertFalse(lq.tryOnAccept(client), "重启后同秒仍可重新分配");
			Assertions.assertEquals(1, client.countSent(PutLoginToken.class));
			Assertions.assertTrue(lq.tryOnAccept(new Socket(service)), "重启后同秒额度仍受限");
			Assertions.assertTrue(broadcast.await(5, java.util.concurrent.TimeUnit.SECONDS), "重启后未执行周期广播");
		} finally {
			lq.stop();
		}
	}
}
