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

/** HttpServer 管理会话启停，过期定时器只查找本应用的活动会话。 */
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
		var zeze = new TakeoverTestEnv.TestAppBase("TestHttpSessionModuleLifecycle", conf).getZeze();
		new ProviderApp(zeze);
		return zeze;
	}

	@Test
	public void sessionRestartsWithoutChangingApplicationModules() throws Exception {
		Task.tryInitThreadPool();
		var zeze = newApp();
		try {
			zeze.start(); // 表打开（enableHttpSession的openDynamicTable前提）
			var httpServer = new HttpServer(zeze);
			httpServer.enableHttpSession();
			var session = httpServer.getHttpSession();
			Assertions.assertNotNull(session);

			var app = requireNonNull(zeze.getAppBase());
			Assertions.assertNull(app.getModule(HttpSession.ModuleFullName));
			Assertions.assertNull(zeze.getHttpSession());
			session.start();
			session.start();
			Assertions.assertSame(session, zeze.getHttpSession());
			var other = new HttpSession(zeze);
			Assertions.assertThrows(IllegalStateException.class, other::start);
			other.stop();
			Assertions.assertSame(session, zeze.getHttpSession());
			session.stop();
			Assertions.assertNull(zeze.getHttpSession());
			session.start();
			Assertions.assertSame(session, zeze.getHttpSession());
			Assertions.assertNull(app.getModule(HttpSession.ModuleFullName));

			var cs = session.new CookieSession("wt4-lifecycle-sid");
			Assertions.assertThrows(IllegalStateException.class, () -> cs.getProperty("k"),
					"未知会话id在无事务路径按既有契约抛IllegalStateException（accessTable正常工作）");
		} finally {
			zeze.stop();
		}
	}
}
