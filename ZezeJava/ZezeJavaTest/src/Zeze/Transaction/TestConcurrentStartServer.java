package Zeze.Transaction;

import org.jspecify.annotations.NullMarked;

import Zeze.Application;
import Zeze.Config;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.Future;
import java.util.ArrayList;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

@NullMarked
public class TestConcurrentStartServer {
	@Test
	public void testConcurrentStartServer() throws Exception {
		for (int round = 0; round < 3; round++)
			startTogether();
	}

	private static void startTogether() throws Exception {
		var apps = new Application[3];
		var gate = new CyclicBarrier(apps.length);
		var starts = new ArrayList<Future<Integer>>();
		var workers = Executors.newFixedThreadPool(apps.length);
		try {
			for (int i = 0; i < apps.length; i++) {
				int id = 20 + i;
				int index = i;
				starts.add(workers.submit(() -> {
					var conf = Config.load("zeze.xml");
					conf.setServerId(id);
					conf.getServiceConfMap().remove("TestServer");
					// RocksDb 的独立目录重定向会破坏共享集群语义。
					harness.TestDatabaseConfig.keepOriginal(conf, Config.DbType.RocksDb);
					gate.await(10, TimeUnit.SECONDS);
					// 并发注册相同模式和表，避免 demo.App 另外绑定固定 HTTP 端口。
					var zeze = new Application("ZezeJavaTest", harness.TestDatabaseConfig.apply(conf));
					apps[index] = zeze;
					zeze.setSchemas(new demo.Schemas());
					zeze.addTable("", new demo.Module1.tflush());
					zeze.start();
					zeze.endStart();
					Assertions.assertEquals(Application.StartState.eStarted, zeze.getStartState());
					return zeze.getConfig().getServerId();
				}));
			}
			long deadline = System.nanoTime() + TimeUnit.MINUTES.toNanos(2);
			for (int i = 0; i < apps.length; i++) {
				int id = 20 + i;
				var start = starts.get(i);
				int actual = Assertions.assertDoesNotThrow(
						() -> start.get(deadline - System.nanoTime(), TimeUnit.NANOSECONDS), "serverId=" + id);
				Assertions.assertEquals(id, actual);
			}
		} finally {
			workers.shutdownNow();
			try {
				Assertions.assertTrue(workers.awaitTermination(10, TimeUnit.SECONDS));
			} finally {
				Assertions.assertAll(java.util.Arrays.stream(apps)
						.filter(java.util.Objects::nonNull)
						.map(app -> (org.junit.jupiter.api.function.Executable)app::stop));
			}
		}
	}
}
