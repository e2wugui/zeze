package Zeze.Component;

import static java.util.Objects.requireNonNull;

import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import Zeze.Arch.ProviderApp;
import Zeze.Builtin.HttpSession.tSession;
import Zeze.Transaction.Changes;
import Zeze.Application;
import Zeze.Netty.HttpSession;
import Zeze.Netty.HttpServer;
import Zeze.Util.Task;
import harness.Fast;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

/**
 * HttpSession 模块生命周期回归：
 * - ExpiredTimer 与模块表统一使用全名（ModuleFullName）登记与查询；
 * - stop() 移除模块后 start() 幂等补登记，close→start 重启后过期清理仍有效；
 * - 无事务路径 accessTable 行为不回归。
 */
@Fast
public class TestHttpSessionModuleLifecycle {

	@Test
	public void dailyCleanupSurvivesRepeatedFiring() throws Exception {
		try (var env = new TimerTestEnv("DailySessionCleanup")) {
			var server = new HttpServer(env.app);
			server.enableHttpSession();
			var sessions = (tSession)requireNonNull(env.app.getTable("Zeze_Builtin_HttpSession_tSession"));
			var removed = new LinkedBlockingQueue<Object>();
			sessions.getChangeListenerMap().addListener((key, record) -> {
				if (record.getState() == Changes.Record.Remove)
					removed.add(key);
			});
			var session = requireNonNull(server.getHttpSession());
			session.start();
			var id = HttpSession.GlobalHttpSessionExpiredTimer;
			for (var key : java.util.List.of("first", "second")) {
				env.transaction(() -> {
					sessions.getOrAdd(key).setExpireTime(1);
					sessions.getOrAdd("active").setExpireTime(Long.MAX_VALUE);
					return 0;
				});
				env.app.checkpointRun();
				var pending = requireNonNull(env.timer.timerFutures.get(id));
				TimerTestEnv.firePending(pending);
				Assertions.assertNotNull(env.timer.timerFutures.get(id));
				Assertions.assertNotSame(pending, env.timer.timerFutures.get(id));
				Assertions.assertEquals(key, removed.poll(10, TimeUnit.SECONDS));
				env.transaction(() -> {
					Assertions.assertNull(sessions.get(key));
					Assertions.assertNotNull(sessions.get("active"));
					return 0;
				});
			}
			session.stop();
		}
	}

	private static Application newApp() throws Exception {
		var conf = TakeoverTestEnv.newConf("dryrun", 600_000, 600_000);
		var zeze = new Application("TestHttpSessionModuleLifecycle", conf);
		new ProviderApp(zeze); // fake ProviderApp：建立redirect，initialize创建Timer
		zeze.initialize(new TakeoverTestEnv.TestAppBase(zeze));
		return zeze;
	}

	@Test
	public void testModuleRegisteredUnderFullNameAndReaddedAfterRestart() throws Exception {
		Task.tryInitThreadPool();
		var zeze = newApp();
		try {
			zeze.start(); // 表打开（enableHttpSession的openDynamicTable前提）
			var httpServer = new HttpServer(zeze);
			httpServer.enableHttpSession();
			var session = httpServer.getHttpSession();
			Assertions.assertNotNull(session);

			// 统一以模块全名（getFullName/ModuleFullName）登记与查询
			Assertions.assertSame(session, requireNonNull(zeze.getAppBase()).getModules().get(HttpSession.ModuleFullName),
					"模块表必须以全名（getFullName/ModuleFullName）登记");
			Assertions.assertNull(zeze.getAppBase().getModules().get(HttpSession.ModuleName),
					"短名键下不应存在条目");

			// stop注销（停止即注销语义保留），start幂等补登记（重启恢复）
			session.stop();
			Assertions.assertNull(zeze.getAppBase().getModules().get(HttpSession.ModuleFullName),
					"stop后模块必须注销（getModules查询方不再看到已停模块）");
			session.start();
			Assertions.assertSame(session, requireNonNull(zeze.getAppBase()).getModules().get(HttpSession.ModuleFullName),
					"close→start重启后模块必须回到注册表（否则过期清理失效）");

			// NY2-F7附带：无事务路径accessTable行为不回归（CookieSession经短Procedure访问表）
			var cs = session.new CookieSession("wt4-lifecycle-sid");
			Assertions.assertThrows(IllegalStateException.class, () -> cs.getProperty("k"),
					"未知会话id在无事务路径按既有契约抛IllegalStateException（accessTable正常工作）");
		} finally {
			zeze.stop();
		}
	}
}
