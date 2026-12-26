package Zeze.Arch;

import harness.FastServerIds;
import java.util.List;
import java.util.concurrent.AbstractExecutorService;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import Zeze.Application;
import Zeze.Builtin.Provider.BLoad;
import Zeze.Config;
import Zeze.Util.Task;
import harness.Fast;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.Logger;
import org.apache.logging.log4j.core.appender.AbstractAppender;
import org.apache.logging.log4j.core.config.Property;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

/**
 * FND8-90回归：LoadBase.onTimerTask的自续链重排曾位于各分支尾部、无try/finally——
 * 方法体任何一点抛运行时异常（抽象计数器实现抛错、report网络路径抛错、
 * maxOnlineNew配0时128行除零）重排即被跳过，ofAction吞异常记一条日志后链永久断，
 * 负载上报静默停止到进程重启（消费端用冻结快照做分配决策）。修复：对齐
 * Online.verifyLocal的try/finally形态——各分支只决定下一次延迟，重排统一收口到
 * finally（异常兜底默认消化延迟）；除法Math.max(1,maxOnlineNew)纵深防护；
 * setMaxOnlineNew拒绝<=0。孪生：ProviderOverload.ThreadPoolMonitor检测体
 * try/finally续链+提交失败记error（曾为吞噬进Future的零日志静默断链）。
 */
@Fast
public class TestLoadBaseChainResilience {

	// a6专属serverId段（不start不建缓存目录，防御性错开）。
	private static final AtomicInteger NextServerId = new AtomicInteger(FastServerIds.TEST_LOAD_BASE_CHAIN_RESILIENCE);

	private static Application newApp(String name) throws Exception {
		var conf = new Config();
		conf.setServiceManager("disable");
		conf.setServerId(NextServerId.getAndIncrement());
		conf.setDefaultTableConf(new Config.TableConf());
		var dbConf = new Config.DatabaseConf();
		dbConf.setDatabaseUrl("load_base_chain_" + conf.getServerId()); // 构造期模块注册需要，不start不真用
		conf.getDatabaseConfMap().putIfAbsent("", dbConf);
		return new Application(name, conf);
	}

	/** 计数与抛错可控的轻量LoadBase：report覆写为空，不触网络。 */
	private static final class TestLoad extends LoadBase {
		final AtomicInteger ticks = new AtomicInteger();
		final List<Integer> loginRates = new CopyOnWriteArrayList<>();
		final AtomicInteger failedAt = new AtomicInteger(-1);
		final AtomicBoolean throwOnce = new AtomicBoolean();
		final LoadConfig config = new LoadConfig();

		TestLoad(Application zeze) {
			super(zeze);
		}

		@Override
		public int getOnlineLocalCount() {
			if (throwOnce.compareAndSet(true, false)) {
				failedAt.set(ticks.get());
				throw new RuntimeException("a6 fnd890 boom");
			}
			return ticks.incrementAndGet();
		}

		@Override
		public long getOnlineLoginTimes() {
			return ticks.get(); // 每拍新增一次，延迟两秒时整数速率为 0
		}

		@Override
		public LoadConfig getLoadConfig() {
			return config;
		}

		@Override
		public String getServiceIp() {
			return "127.0.0.1";
		}

		@Override
		public int getServicePort() {
			return 0;
		}

		@Override
		public void report(int overload, int online, int onlineNew) {
			loginRates.add(onlineNew);
		}
	}

	private static java.util.concurrent.Future<?> pending(TestLoad load) throws Exception {
		var timer = LoadBase.class.getDeclaredField("timerTask");
		timer.setAccessible(true);
		synchronized (load) {
			return (java.util.concurrent.Future<?>)timer.get(load);
		}
	}

	// 推进实际登记的单次任务。每拍必须由前一拍的 finally 产生，禁止直接调用 onTimerTask。
	private static void tick(TestLoad load) throws Exception {
		var task = pending(load);
		harness.ScheduledActions.firePending(task, 2);
		Assertions.assertNotSame(task, pending(load), "tick must schedule its successor");
	}

	private static void stopAndDrain(TestLoad load) throws Exception {
		load.stop();
		var task = pending(load);
		int ticks = load.ticks.get();
		harness.ScheduledActions.firePending(task, 2);
		Assertions.assertFalse(task.isCancelled());
		Assertions.assertEquals(ticks, load.ticks.get());
		Assertions.assertSame(task, pending(load), "stop must prevent scheduling a successor");
	}

	/** 主回归：某拍抛运行时异常后链条必须继续（finally统一重排），不再永久断链。 */
	@Test
	public void testChainSurvivesTickException() throws Exception {
		Task.tryInitThreadPool();
		var load = new TestLoad(newApp("LoadBaseChain1"));
		load.start(1);
		try {
			tick(load);
			Assertions.assertEquals(1, load.ticks.get());
			load.throwOnce.set(true);
			tick(load);
			Assertions.assertEquals(1, load.failedAt.get());
			tick(load);
			tick(load);
			Assertions.assertEquals(3, load.ticks.get());
		} finally {
			stopAndDrain(load);
		}
	}

	/**
	 * 加固一：maxOnlineNew=0（反射模拟旧对象/XML直配持有非法值）且onlineNewPerSecond>0时，
	 * 消化延迟除法不得除零断链（Math.max(1,..)纵深防护）。
	 */
	@Test
	public void testZeroMaxOnlineNewDivGuard() throws Exception {
		Task.tryInitThreadPool();
		var load = new TestLoad(newApp("LoadBaseChain2"));
		var field = LoadConfig.class.getDeclaredField("maxOnlineNew");
		field.setAccessible(true);
		field.set(load.config, 0); // 绕过setter，模拟校验前遗留的非法配置
		load.start(1);
		try {
			tick(load);
			tick(load);
			synchronized (load) {
				// 首拍 1 / max(1, 0) + 1 = 2 秒；若除零后由 finally 兜底 1 秒，次拍仍会报告 1。
				Assertions.assertEquals(List.of(1, 0), load.loginRates.stream().limit(2).toList());
			}
		} finally {
			stopAndDrain(load);
		}
	}

	/** 加固二：setMaxOnlineNew拒绝<=0（主源码零调用方，无兼容破坏）。 */
	@Test
	public void testMaxOnlineNewSetterRejectsNonPositive() {
		var config = new LoadConfig();
		Assertions.assertThrows(IllegalArgumentException.class, () -> config.setMaxOnlineNew(0));
		Assertions.assertThrows(IllegalArgumentException.class, () -> config.setMaxOnlineNew(-1));
		Assertions.assertDoesNotThrow(() -> config.setMaxOnlineNew(1));
	}

	/** 停机语义护栏：stop后链条不再重排（finally的stopped检查不复活链条）。 */
	@Test
	public void testStopStillTerminatesChain() throws Exception {
		Task.tryInitThreadPool();
		var load = new TestLoad(newApp("LoadBaseChain3"));
		load.start(1);
		try {
			tick(load);
			Assertions.assertEquals(1, load.ticks.get());
		} finally {
			stopAndDrain(load);
		}
	}

	@Test
	public void overloadProbeResumesAfterTransientRejection() throws Exception {
		var monitor = new ProviderOverload();
		var attempts = new AtomicInteger();
		var previous = new AtomicInteger();
		var recovered = new CountDownLatch(1);
		var afterClose = new CountDownLatch(1);
		try (var pool = new ScheduledThreadPoolExecutor(1) {
			@Override
			public void execute(Runnable command) {
				int n = attempts.incrementAndGet();
				if (n == 1)
					throw new RejectedExecutionException("busy");
				if (n > 2)
					afterClose.countDown();
				previous.set(monitor.getOverload());
				command.run();
				recovered.countDown();
			}
		}) {
			try {
				var config = new Config();
				Assertions.assertTrue(monitor.register(pool, config));
				Assertions.assertFalse(monitor.register(pool, config));
				Assertions.assertTrue(recovered.await(7, TimeUnit.SECONDS), "活池拒绝后必须继续探测");
				Assertions.assertEquals(BLoad.eOverload, previous.get());
				Assertions.assertEquals(BLoad.eWorkFine, monitor.getOverload());
			} finally {
				monitor.close();
			}
			Assertions.assertFalse(afterClose.await(2500, TimeUnit.MILLISECONDS));
		}
	}

	/** 孪生：ThreadPoolMonitor提交失败（池已关闭）留下error痕迹（曾零日志静默断链）。 */
	@Test
	public void testOverloadMonitorSubmitFailLogged() throws Exception {
		Task.tryInitThreadPool();
		var messages = new CopyOnWriteArrayList<String>();
		var appender = new AbstractAppender("load_base_chain_capture", null, null, true, Property.EMPTY_ARRAY) {
			@Override
			public void append(LogEvent event) {
				if (event.getLevel() == Level.ERROR)
					messages.add(event.getMessage().getFormattedMessage());
			}
		};
		appender.start();
		var log = (Logger)LogManager.getLogger(ProviderOverload.class);
		log.addAppender(appender);
		var providerOverload = new ProviderOverload();
		try {
			var closedPool = new AbstractExecutorService() {
				@Override
				public void shutdown() {
				}

				@Override
				public List<Runnable> shutdownNow() {
					return List.of();
				}

				@Override
				public boolean isShutdown() {
					return true;
				}

				@Override
				public boolean isTerminated() {
					return true;
				}

				@Override
				public boolean awaitTermination(long timeout, TimeUnit unit) {
					return true;
				}

				@Override
				public void execute(Runnable command) {
					throw new RejectedExecutionException("a6 pool closed");
				}
			};
			Assertions.assertTrue(providerOverload.register(closedPool, new Config()),
					"注册监控必须成功（构造即排首拍，延迟1~2秒）");
			long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
			while (messages.stream().noneMatch(m -> m.contains("submit fail"))) {
				if (System.nanoTime() - deadline >= 0)
					Assertions.fail("提交失败必须记error（修复前零日志静默断链）");
				//noinspection BusyWait
				Thread.sleep(20);
			}
		} finally {
			providerOverload.close();
			log.removeAppender(appender);
			appender.stop();
		}
	}
}
