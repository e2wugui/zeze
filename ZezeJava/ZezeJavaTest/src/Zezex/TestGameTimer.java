package Zezex;

import Zeze.Component.TimerContext;
import Zeze.Component.TimerHandle;
import Zeze.Component.TimerSpec;
import Zeze.Util.Task;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.TestMethodOrder;
import org.junit.jupiter.api.Test;

/**
 * Role Online/Offline Timer 走 Game.App 全链路的测试。类级共享环境（单server，online timer 要求登录驻留在本server）：
 * 方法1 用 TCP 客户端、方法2 用 websocket 客户端（ZezexTestEnv.ClientStartMode），每方法只重建客户端。
 */
@org.junit.jupiter.api.parallel.Isolated // ZezexTestEnv固定端口(5020-5022族)串行，套件内并行互撞bind
@TestMethodOrder(MethodOrderer.MethodName.class)
public class TestGameTimer {

	static final ZezexTestEnv env = new ZezexTestEnv();

	/** 上一方法失败（dirty）则整体重建保留失败隔离；绿路径只重建客户端（~百ms）。单server：online timer 要求登录驻留在本server，双server会走transmit转发且不触发（原方法1即(2,2,1)）。 */
	private static void prepareMethod(ZezexTestEnv.ClientStartMode mode) throws Exception {
		if (!env.isPrepared() || env.isDirty()) {
			if (env.isPrepared())
				env.stopAll();
			env.prepareNewEnvironment(0, 2, 1);
		}
		env.rebuildClients(2, mode);
	}

	@AfterAll
	static void teardownEnv() throws Exception {
		env.stopAll();
	}

	public static class TestOnlineTimerHandle implements TimerHandle {
		@Override
		public void onTimer(TimerContext context) {
			RoleTimerChecks.record(context);
		}
	}

	public static class TestOfflineTimerHandle implements TimerHandle {
		@Override
		public void onTimer(TimerContext context) {
			RoleTimerChecks.record(context);
		}
	}

	@Test
	public void testRoleTimer1() throws Exception {
		Task.tryInitThreadPool();
		try {
			prepareMethod(ZezexTestEnv.ClientStartMode.TCP);
			var checks = new RoleTimerChecks(env, "account0", "role0", 3);
			checks.onlineThenRelogin(TimerSpec.ofDelay(1).period(1).times(5)
					.endTime(System.currentTimeMillis() + 2_000), 5, TestOnlineTimerHandle.class);
			checks.named(TimerSpec.ofDelay(100).period(100).times(5).endTime(System.currentTimeMillis() + 2_000), 5,
					TimerSpec.ofDelay(100).period(100).times(5).endTime(System.currentTimeMillis() + 5_000),
					() -> TimerSpec.ofDelay(100).period(100).times(10).endTime(System.currentTimeMillis() + 5_000),
					10, TestOnlineTimerHandle.class);
			ZezexTestEnv.logout(env.clients.get(1), checks.roleId);
		} catch (Throwable e) {
			env.markDirty();
			throw e;
		}
	}

	@Test
	public void testRoleTimer2() throws Exception {
		Task.tryInitThreadPool();
		try {
			prepareMethod(ZezexTestEnv.ClientStartMode.WEBSOCKET);
			var checks = new RoleTimerChecks(env, "account1", "role1", 3);
			checks.offlineThenRelogin(() -> TimerSpec.ofDelay(100).period(100).times(10)
					.endTime(System.currentTimeMillis() + 5_000), 1, 10, TestOfflineTimerHandle.class);
			ZezexTestEnv.logout(env.clients.get(1), checks.roleId);
		} catch (Throwable e) {
			env.markDirty();
			throw e;
		}
	}
}
