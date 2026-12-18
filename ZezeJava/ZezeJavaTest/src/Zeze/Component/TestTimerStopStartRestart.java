package Zeze.Component;

import harness.FastServerIds;
import java.util.concurrent.atomic.AtomicInteger;
import Zeze.AppBase;
import Zeze.Application;
import Zeze.Component.TimerContext;
import Zeze.Component.TimerHandle;
import Zeze.Component.TimerSpec;
import Zeze.Config;
import Zeze.Transaction.Procedure;
import Zeze.Util.TaskSpec;
import harness.Fast;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

/**
 * FND5-20 停机闸门的重启回归：Timer.start() 必须先置 started 再 loadTimer——
 * 否则装载事务在本线程同步提交时，whileCommit 里的安装被闸门全部拒绝，
 * stop→start 重启后存量定时器静默停摆（本用例即锁住该顺序）。
 * 场景：注册持久化周期定时器→验证触发→stop()→start()→断言重启后继续触发。
 * 自包含（禁用SM、独立serverId与db目录、无网络），标 @Fast。
 */
@Fast
public class TestTimerStopStartRestart {
	// 与其他 @Fast 测试错开 serverId：并行时 Application 本地缓存按 serverId 一份。
	private static final AtomicInteger NextServerId = new AtomicInteger(FastServerIds.TEST_TIMER_STOP_START_RESTART);

	public static class RestartCountHandle implements TimerHandle {
		static final java.util.concurrent.LinkedBlockingQueue<TimerContext> fired = new java.util.concurrent.LinkedBlockingQueue<>();

		@Override
		public void onTimer(TimerContext timerContext) {
			Zeze.Transaction.Transaction.whileCommit(() -> fired.add(timerContext));
		}
	}

	private static Application newApp() throws Exception {
		var conf = new Config();
		conf.setServiceManager("disable");
		conf.setServerId(NextServerId.getAndIncrement());
		conf.setDefaultTableConf(new Config.TableConf());
		var dbConf = new Config.DatabaseConf();
		dbConf.setDatabaseUrl("timer_restart_test_" + conf.getServerId());
		conf.getDatabaseConfMap().putIfAbsent("", dbConf);
		return new Application("TestTimerStopStartRestart" + conf.getServerId(), conf);
	}

	@Test
	public void testTimerFireAfterRestart() throws Exception {
		var zeze = newApp();
		// 走生产装配路径：fake ProviderApp 建立 zeze.redirect，initialize 创建 Application
		// 拥有的 Timer，start() 内完成 AutoKey 初始化（loadCustomClassAnd）。
		new Zeze.Arch.ProviderApp(zeze);
		var appBase = new AppBase() {
			@Override
			public Application getZeze() {
				return zeze;
			}
		};
		zeze.initialize(appBase);
		try {
			zeze.start();
			var timer = zeze.getTimer();
			timer.start();

			final int periodMs = 50;
			RestartCountHandle.fired.clear();
			var id = new String[1];
			Assertions.assertEquals(Procedure.Success, TaskSpec.ofProcedure(zeze.newProcedure(() -> {
				id[0] = timer.schedule(TimerSpec.ofDelay(1).period(periodMs), RestartCountHandle.class);
				return Procedure.Success;
			}, "test_restart_schedule")).call());

			var before = RestartCountHandle.fired.poll(2, java.util.concurrent.TimeUnit.SECONDS);
			Assertions.assertNotNull(before, "重启前未触发");
			Assertions.assertEquals(id[0], before.timerId);
			var previous = timer.timerFutures.get(id[0]);
			Assertions.assertNotNull(previous);
			timer.stop();
			Assertions.assertTrue(previous.isDone());
			Assertions.assertFalse(timer.timerFutures.containsKey(id[0]));
			RestartCountHandle.fired.clear();
			timer.start();
			var replacement = timer.timerFutures.get(id[0]);
			Assertions.assertNotNull(replacement, "装载期必须安装新调度");
			Assertions.assertNotSame(previous, replacement);
			var after = RestartCountHandle.fired.poll(3, java.util.concurrent.TimeUnit.SECONDS);
			Assertions.assertNotNull(after, "重启后未触发");
			Assertions.assertEquals(id[0], after.timerId);
			Assertions.assertTrue(after.happenTimes > before.happenTimes);
		} finally {
			zeze.stop();
		}
	}
}
