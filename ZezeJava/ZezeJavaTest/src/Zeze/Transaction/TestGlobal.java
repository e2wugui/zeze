package Zeze.Transaction;

import static java.util.Objects.requireNonNull;

import org.jspecify.annotations.NullMarked;

import org.junit.jupiter.api.Test;

import java.util.Objects;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.CyclicBarrier;

import Zeze.Config;
import Zeze.Transaction.Transaction;
import demo.Module1.BValue;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import Zeze.Transaction.Bean;
import Zeze.Transaction.LogSpecial;
import Zeze.Transaction.Procedure;
import org.junit.jupiter.api.Assertions;

@NullMarked
public class TestGlobal {
	public static class PrintLog extends LogSpecial<BValue, BValue> {
		private static final Logger logger = LogManager.getLogger(TestGlobal.class);

		private static volatile int lastInt = -1;
		private final int oldInt;
		private final int appId;
		private final boolean eq;

		public PrintLog(Bean bean, BValue value, int appId) {
			super(bean, 0, value);
			assert getValue() != null;
			oldInt = getValue().getInt_1();
			eq = lastInt == oldInt;
			this.appId = appId;
		}

		@Override
		public long getLogKey() {
			return requireNonNull(getBelong()).objectId() + Bean.OBJECT_ID_STEP - 1;
		}

		@Override
		public void commit() {
			if (eq) {
				logger.debug("xxxeq {} {}", oldInt, appId);
			} else {
				//logger.debug("xxx {} {}", oldInt, appId);
			}

			lastInt = oldInt;
		}
	}

	// testNone（2026-09-20审核删除）：纯打印类名哈希的零断言壳，无语义可守卫。

	@Test
	public final void test2App() throws Exception {
		demo.App app1 = new demo.App();
		demo.App app2 = new demo.App();
		var config1 = Config.load("zeze.xml");
		config1.setServerId(1);
		var config2 = Config.load("zeze.xml");
		config2.setServerId(2);
		var commitService = config2.getServiceConf("Zeze.Dbh2.Commit");
		if (commitService != null)
			commitService.forEachAcceptor(a -> a.setPort(a.getPort() + config2.getServerId()));
		config1.getServiceConfMap().remove("TestServer");
		config2.getServiceConfMap().remove("TestServer");
		// 双App：仅RocksDb豁免（独立目录破坏共享集群语义+目录锁，且其重定向强制摘Global——本类测的
		// 正是Global语义）；MySQL/PG/MongoDb/Dbh2共享库=多App集群生产拓扑，放行重定向。
		harness.TestDatabaseConfig.keepOriginal(config1, Zeze.Config.DbType.RocksDb);
		harness.TestDatabaseConfig.keepOriginal(config2, Zeze.Config.DbType.RocksDb);

		try {
			app1.Start(config1);
			app2.Start(config2);
			Assertions.assertEquals(Procedure.Success, requireNonNull(app1.Zeze).newProcedure(() -> {
				requireNonNull(app1.demo_Module1).getTable1().getOrAdd(6785L);
				return Procedure.Success;
			}, "RemoveClean").call());
			Assertions.assertEquals(Procedure.Success, requireNonNull(app2.Zeze).newProcedure(() -> {
				requireNonNull(app2.demo_Module1).getTable1().getOrAdd(6785L);
				return Procedure.Success;
			}, "RemoveClean").call());

			// 只删除一个app里面的记录就够了。
			Assertions.assertEquals(Procedure.Success, requireNonNull(app1.Zeze).newProcedure(() -> {
				requireNonNull(app1.demo_Module1).getTable1().remove(6785L);
				return Procedure.Success;
			}, "RemoveClean").call());

			var start = new CyclicBarrier(2);
			int count = 2000;
			var first = Zeze.Util.TaskSpec.ofFunc0(() -> concurrentAdd(app1, count, 1, start)).submitNow();
			long countAll;
			try {
				var second = Zeze.Util.TaskSpec.ofFunc0(() -> concurrentAdd(app2, count, 2, start)).submitNow();
				try {
					int success0 = first.get(21, TimeUnit.MINUTES);
					int success1 = second.get(21, TimeUnit.MINUTES);
					Assertions.assertTrue(success0 > 0, "app1 made no progress");
					Assertions.assertTrue(success1 > 0, "app2 made no progress");
					countAll = success0 + success1;
				} finally {
					second.cancel(true);
				}
			} finally {
				first.cancel(true);
			}

			Assertions.assertEquals(Procedure.Success, requireNonNull(app1.Zeze).newProcedure(() -> {
				int last1 = Objects.requireNonNull(requireNonNull(app1.demo_Module1).getTable1().get(6785L)).getInt_1();
				Assertions.assertEquals(countAll, last1);
				return Procedure.Success;
			}, "CheckResult1").call());
			Assertions.assertEquals(Procedure.Success, requireNonNull(app2.Zeze).newProcedure(() -> {
				int last2 = Objects.requireNonNull(requireNonNull(app2.demo_Module1).getTable1().get(6785L)).getInt_1();
				Assertions.assertEquals(countAll, last2);
				return Procedure.Success;
			}, "CheckResult2").call());
		} finally {
			try {
				app2.Stop();
			} finally {
				app1.Stop();
			}
		}
	}

	private static int concurrentAdd(demo.App app, int count, int appId, CyclicBarrier start) throws Exception {
		start.await(60, TimeUnit.SECONDS);
		// 分批提交+等待：一次性压入 count 个任务时，两 app 对同一行(6785)的公平记录锁队列
		// 深度巨大，240个默认池worker全部阻塞在公平锁/Lockey/acquire等待上，而GCM服务端
		// AsyncLock状态机的延续任务排在同一条FIFO队列里（2026-09-03取证：ThreadPoolQueueSize=3632、
		// Pendings冻结、连Perf日志都停），唤醒被永久饿死——池自死锁。
		// 分批(batchSize=100)限制在途窗口：保留跨app全局锁竞争语义，队列深度远低于饥饿临界点；
		// 批级有界等待：若再现停滞则显式失败而非永久挂起。
		final int batchSize = 100;
		int success = 0;
		for (int base = 0; base < count; base += batchSize) {
			int n = Math.min(batchSize, count - base);
			@SuppressWarnings("unchecked")
			Future<Long>[] tasks = new Future[n];
			try {
				for (int i = 0; i < n; ++i) {
					tasks[i] = Zeze.Util.TaskSpec.ofProcedure(requireNonNull(app.Zeze).newProcedure(() -> {
						BValue b = requireNonNull(app.demo_Module1).getTable1().getOrAdd(6785L);
						b.setInt_1(b.getInt_1() + 1);
						PrintLog log = new PrintLog(b, b, appId);
						//noinspection DataFlowIssue
						Transaction.getCurrent().putLog(log);
						return Procedure.Success;
					}, "ConcurrentAdd" + appId)).submitNow();
				}
				long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60);
				for (var task : tasks) {
					long result = task.get(deadline - System.nanoTime(), TimeUnit.NANOSECONDS);
					if (result == Procedure.Success)
						success++;
					else
						Assertions.assertEquals(Procedure.AbortException, result, "app " + appId + ", batch " + base);
				}
			} finally {
				for (var task : tasks) {
					if (task != null)
						task.cancel(true);
				}
			}
		}
		return success;
	}
}
