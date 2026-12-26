package Zeze.Component;

import harness.FastServerIds;
import java.lang.reflect.Field;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

import Zeze.AppBase;
import Zeze.Arch.ProviderApp;
import Zeze.Application;
import Zeze.Builtin.Timer.BAccountClientId;
import Zeze.Config;
import Zeze.Transaction.Procedure;
import Zeze.Util.Task;
import Zeze.Util.TaskSpec;
import harness.Fast;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

/**
 * FND8-72回归：offline timer的内部终止路径（打完/用户回调抛异常）经Timer.cancel的
 * onTimerCancel钩子同步清离线簿记（tRoleOfflineTimers/tAccountOfflineTimers），
 * 杜绝"index已删、簿记残留"使同名重调度putIfAbsent撞残留抛IllegalStateException
 * （调用方整个事务回滚，残留行跨进程重启存活直到下次登录才被清算）。
 * 附带护栏：显式cancelOffline的簿记判定前移后仍返回true（TimerScope.cancel契约）。
 * <p>
 * 进程内轻量环境（SM=disable+Memory库，serverId独占a6段29601+），全部真实API构造、
 * 无伪造表行。TimerRole钩子的归属反查走defaultOnline兜底分支（生产为Game.
 * ProviderWithOnline按onlineSetName定位），以反射布线（对齐TestTimerNamedIdUnique
 * 对受保护成员的既有手法）；等待一律轮询条件，不赌时序。
 */
@Fast
public class TestOfflineTimerBookkeeping {

	private record Callback(String id, String name) { }

	private static volatile Callback entered;

	public static class NormalHandle implements TimerHandle {
		@Override
		public void onTimer(TimerContext context) {
			entered = new Callback(context.timerId, context.timerName);
		}
	}

	public static class ThrowHandle implements TimerHandle {
		@Override
		public void onTimer(TimerContext context) {
			entered = new Callback(context.timerId, context.timerName);
			throw new RuntimeException("fnd872 boom");
		}
	}

	// Arch/Game Online的protected构造（load redirect入口）以命名子类放开，构造内为纯内存注册。
	private static final class TestArchOnline extends Zeze.Arch.Online {
		TestArchOnline(AppBase app) {
			super(app);
		}
	}

	private static final class TestGameOnline extends Zeze.Game.Online {
		TestGameOnline(AppBase app) {
			super(app);
		}
	}

	private static final class TestAppBase extends AppBase {
		private final Application zeze;

		TestAppBase(Application zeze) {
			this.zeze = zeze;
		}

		@Override
		public Application getZeze() {
			return zeze;
		}
	}

	// a6专属serverId段（上限16383内，避开默认0/100/300与Takeover伪造死者段777+）。
	private static final AtomicInteger NextServerId = new AtomicInteger(FastServerIds.TEST_OFFLINE_TIMER_BOOKKEEPING);

	private static final class Env implements AutoCloseable {
		final Application zeze;
		final Timer timer;
		final TimerAccount accountTimer;
		final TestArchOnline archOnline;
		final TimerRole roleTimer;
		final TestGameOnline gameOnline;
		final Zeze.Game.Online otherOnline;

		Env(String name) throws Exception {
			Task.tryInitThreadPool();
			var conf = new Config();
			conf.setServiceManager("disable");
			int serverId = NextServerId.getAndIncrement();
			conf.setServerId(serverId);
			conf.setDefaultTableConf(new Config.TableConf());
			var dbConf = new Config.DatabaseConf();
			dbConf.setDatabaseUrl("offline_timer_" + serverId); // 独立Memory桶
			conf.getDatabaseConfMap().putIfAbsent("", dbConf);
			conf.setTakeoverMode("dryrun");
			conf.setTakeoverTtl(600_000);
			conf.setTakeoverScanPeriod(600_000);

			zeze = new Application(name, conf);
			var providerApp = new ProviderApp(zeze); // fake ProviderApp：建立zeze.redirect，initialize创建App自有Timer
			var appBase = new TestAppBase(zeze);
			zeze.initialize(appBase);

			// 真实 Arch Online + TimerAccount。
			// Online必须在zeze.start()之前构造：其表在start时open。
			archOnline = new TestArchOnline(appBase);
			// 先装账号，再装角色。只构造 TimerAccount 不能让真实 OfflineHandle 找到它。
			timer = zeze.getTimer();
			var implField = ProviderApp.class.getDeclaredField("providerImplement");
			implField.setAccessible(true);
			implField.set(providerApp, new Zeze.Arch.ProviderWithOnline() {
				@Override
				public Zeze.Arch.Online getOnline() {
					return archOnline;
				}
			});
			timer.initializeOnlineTimer(providerApp);
			accountTimer = timer.getAccountTimer();
			gameOnline = new TestGameOnline(appBase);
			roleTimer = gameOnline.getTimerRole();
			var otherCtor = Zeze.Game.Online.class.getDeclaredConstructor(AppBase.class, String.class);
			otherCtor.setAccessible(true);
			otherOnline = otherCtor.newInstance(appBase, "other");
			// OfflineHandle.onTimerCancel的归属反查：providerImplement按onlineSetName定位Online
			// （生产由initializeOnlineTimer经完整ProviderApp建立），fake下反射布线。
			implField.set(providerApp, new Zeze.Game.ProviderWithOnline() {
				{
					online = gameOnline;
					onlineSetMap.put("", gameOnline);
					onlineSetMap.put("other", otherOnline);
				}
			});
			timer.initializeOnlineTimer(providerApp);
			zeze.start();
			timer.start();
		}

		@Override
		public void close() throws Exception {
			zeze.stop();
		}
	}

	// 轮询等待条件成立（条件在独立事务内求值），不赌时序。
	private static boolean await(Env env, Supplier<Boolean> cond) throws InterruptedException {
		long deadline = System.currentTimeMillis() + 10_000;
		while (System.currentTimeMillis() < deadline) {
			if (cond.get())
				return true;
			Thread.sleep(20);
		}
		return cond.get();
	}

	private static boolean indexGone(Env env, String timerId) {
		var gone = new boolean[1];
		Assertions.assertEquals(Procedure.Success, TaskSpec.ofProcedure(env.zeze.newProcedure(() -> {
			gone[0] = env.timer.getTimerIndex(timerId) == null;
			return 0;
		}, "offlineTimer.pollIndex")).call());
		return gone[0];
	}

	private static boolean roleBookkeepingGone(Env env, long roleId, String timerId) {
		var gone = new boolean[1];
		Assertions.assertEquals(Procedure.Success, TaskSpec.ofProcedure(env.zeze.newProcedure(() -> {
			var row = env.gameOnline._tRoleOfflineTimers().get(roleId);
			gone[0] = row == null || row.getOfflineTimers().get(timerId) == null;
			return 0;
		}, "offlineTimer.pollRoleBookkeeping")).call());
		return gone[0];
	}

	private static boolean accountBookkeepingGone(Env env, String account,
												  String clientId, String timerId) {
		var gone = new boolean[1];
		Assertions.assertEquals(Procedure.Success, TaskSpec.ofProcedure(env.zeze.newProcedure(() -> {
			var row = env.timer.tAccountOfflineTimers().get(new BAccountClientId(account, clientId));
			gone[0] = row == null || row.getOfflineTimers().get(timerId) == null;
			return 0;
		}, "offlineTimer.pollAccountBookkeeping")).call());
		return gone[0];
	}

	@Test
	public void testRoleOfflineFiredOutCleansBookkeeping() throws Exception {
		checkRole("offlineTimer.roleFiredOut", 16111L, NormalHandle.class);
	}

	@Test
	public void testRoleOfflineHandleExceptionCleansBookkeeping() throws Exception {
		checkRole("offlineTimer.roleThrow", 16112L, ThrowHandle.class);
	}

	@Test
	public void accountReloginReleasesOfflineNameOnlyOnCommit() throws Exception {
		String id = "offlineTimer.accountRelogin";
		try (var env = new Env(id)) {
			Supplier<Boolean> schedule = () -> env.accountTimer.scheduleOfflineNamed(id, "acc", "client",
					TimerSpec.ofDelay(60_000).times(1), NormalHandle.class, null);
			Assertions.assertEquals(Procedure.Success, env.zeze.newProcedure(() -> {
				Assertions.assertTrue(schedule.get());
				return Procedure.Success;
			}, "schedule").call());
			for (long result : new long[]{Procedure.LogicError, Procedure.Success}) {
				Assertions.assertFalse(accountBookkeepingGone(env, "acc", "client", id));
				Assertions.assertEquals(result, env.zeze.newProcedure(() -> {
					Assertions.assertNotNull(env.timer.getTimerIndex(id));
					Assertions.assertEquals(0, env.archOnline.getReloginEvents().triggerEmbed(env.archOnline,
							new Zeze.Arch.LoginArgument("acc", "client")));
					Assertions.assertNull(env.timer.getTimerIndex(id));
					return result;
				}, "relogin").call());
			}
			Assertions.assertTrue(accountBookkeepingGone(env, "acc", "client", id));
			Assertions.assertEquals(Procedure.Success, env.zeze.newProcedure(() -> {
				Assertions.assertTrue(schedule.get());
				return Procedure.Success;
			}, "reuseName").call());
		}
	}

	@Test
	public void testAccountOfflineFiredOutCleansBookkeeping() throws Exception {
		checkAccount("offlineTimer.accFiredOut", "a6acc1", "a6cid1", NormalHandle.class);
	}

	@Test
	public void testAccountOfflineHandleExceptionCleansBookkeeping() throws Exception {
		checkAccount("offlineTimer.accThrow", "a6acc2", "a6cid2", ThrowHandle.class);
	}

	private static void checkRole(String id, long role, Class<? extends TimerHandle> handle) throws Exception {
		try (var env = new Env(id)) {
			checkCleanup(env, id, handle,
					(spec, type) -> env.roleTimer.scheduleOfflineNamed(id, role, spec, type, null),
					() -> roleBookkeepingGone(env, role, id));
		}
	}

	private static void checkAccount(String id, String account, String client, Class<? extends TimerHandle> handle)
			throws Exception {
		try (var env = new Env(id)) {
			checkCleanup(env, id, handle,
					(spec, type) -> env.accountTimer.scheduleOfflineNamed(id, account, client, spec, type, null),
					() -> accountBookkeepingGone(env, account, client, id));
		}
	}

	private static void checkCleanup(Env env, String id, Class<? extends TimerHandle> handle,
			java.util.function.BiPredicate<TimerSpec, Class<? extends TimerHandle>> schedule,
			Supplier<Boolean> gone) throws Exception {
		entered = null;
		Assertions.assertEquals(Procedure.Success, env.zeze.newProcedure(() -> {
			var spec = TimerSpec.ofDelay(50);
			if (handle == ThrowHandle.class)
				spec.period(60_000).times(3); // 若未因异常取消，下一次调度应仍在。
			else
				spec.times(1);
			Assertions.assertTrue(schedule.test(spec, handle));
			Assertions.assertNotNull(env.timer.getTimerIndex(id));
			return 0;
		}, id + ".schedule").call());
		Assertions.assertTrue(await(env, () -> indexGone(env, id)), id);
		Assertions.assertEquals(new Callback(id, handle.getName()), entered);
		var ordinary = new Zeze.Builtin.Timer.BTimer(id, handle.getName(), 0);
		var data = new Zeze.Builtin.Timer.BOfflineAccountCustom(id, "acc", "client", 0, "anotherHandle");
		ordinary.getCustomData().setBean(data);
		Assertions.assertEquals(handle.getName(), new TimerContext(env.timer, ordinary, 1, 0, 0).timerName);
		Assertions.assertTrue(gone.get(), "清除离线簿记 " + id);
		Assertions.assertEquals(Procedure.Success, env.zeze.newProcedure(() -> {
			Assertions.assertTrue(schedule.test(TimerSpec.ofDelay(60_000).times(1), NormalHandle.class));
			return 0;
		}, id + ".reschedule").call());
		Assertions.assertFalse(gone.get(), "同名重调度须重建簿记 " + id);
	}

	/** 护栏：显式cancelOffline在钩子清理簿记后仍须返回true（TimerScope.cancel契约，判定已前移）。 */
	@Test
	public void testRoleCancelRespectsOnlineSetAndSystemRoutes() throws Exception {
		try (var env = new Env("OfflineTimerSetOwnership")) {
			Assertions.assertEquals(0, env.zeze.newProcedure(() -> {
				var owner = env.otherOnline.getTimerRole();
				Assertions.assertTrue(owner.scheduleOfflineNamed("offlineTimer.otherSet", 16113L,
						TimerSpec.ofDelay(60_000), NormalHandle.class, null));
				Assertions.assertFalse(env.roleTimer.cancelOffline("offlineTimer.otherSet", 16113L),
						"相同角色的另一onlineSet会话不能取消本集合任务");
				Assertions.assertNotNull(env.timer.getTimerIndex("offlineTimer.otherSet"));
				Assertions.assertTrue(owner.cancelOffline("offlineTimer.otherSet", 16113L), "匹配集合正常取消");
				Assertions.assertTrue(owner.scheduleOfflineNamed("offlineTimer.systemRoute", 16113L,
						TimerSpec.ofDelay(60_000), NormalHandle.class, null));
				Assertions.assertTrue(env.roleTimer.cancelOffline("offlineTimer.systemRoute"),
						"系统入口必须按已存归属路由到真实集合");
				Assertions.assertNull(env.timer.getTimerIndex("offlineTimer.systemRoute"));
				return 0;
			}, "offlineTimer.setOwnership").call());
		}
	}

	@Test
	public void testRoleExplicitCancelKeepsContract() throws Exception {
		var timerId = "offlineTimer.roleCancel";
		try (var env = new Env("OfflineTimerRoleCancel")) {
			var r = new boolean[2];
			Assertions.assertEquals(Procedure.Success, TaskSpec.ofProcedure(env.zeze.newProcedure(() -> {
				r[0] = env.roleTimer.scheduleOfflineNamed(timerId, 16113L,
						TimerSpec.ofDelay(60_000), NormalHandle.class, null);
				r[1] = env.roleTimer.cancelOffline(timerId, 16113L);
				return 0;
			}, "offlineTimer.roleExplicitCancel")).call());
			Assertions.assertTrue(r[0], "首次调度必须成功");
			Assertions.assertTrue(r[1], "cancelOffline对真实存在的timer必须返回true（契约不因判定前移破坏）");
			Assertions.assertTrue(roleBookkeepingGone(env, 16113L, timerId), "显式取消后簿记必须清除");
		}
	}
}
