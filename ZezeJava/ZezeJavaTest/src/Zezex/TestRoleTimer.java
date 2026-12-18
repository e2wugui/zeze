package Zezex;

import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import Zeze.Application;
import Zeze.Component.TestBean;
import Zeze.Component.TimerContext;
import Zeze.Component.TimerHandle;
import Zeze.Component.TimerSpec;
import Zeze.Transaction.Procedure;
import Zeze.Util.Task;
import Zeze.Transaction.Transaction;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.TestMethodOrder;
import org.junit.jupiter.api.Test;

@org.junit.jupiter.api.parallel.Isolated // ZezexTestEnv固定端口(5020-5022族)串行，套件内并行互撞bind
@TestMethodOrder(MethodOrderer.MethodName.class)
public class TestRoleTimer {
	static final ZezexTestEnv env = new ZezexTestEnv();

	// 类级共享环境：4方法共用 links/servers/LoginQueue，每方法只重建客户端；方法间用独立账号隔离
	// Memory 库角色（getRole().getFirst() 不会拿到别的方法的旧角色+历史timer）。
	// 拓扑必须单server：online timer 的注册要求角色登录驻留在本server（getLocalLoginVersion），
	// 双server下登录会按模块分配落到另一个server，scheduleOnline 走 "not online but transmit"
	// 转发且转发后不触发（test1/cron1 的 online timer 全灭）。test2/cron2 的 offline timer
	// 不依赖登录驻留，原(2,2,2)的第二个server从未被引用，统一到(0,2,1)无损失。
	private static void prepareMethod() throws Exception {
		if (!env.isPrepared() || env.isDirty()) {
			if (env.isPrepared())
				env.stopAll();
			env.prepareNewEnvironment(0, 2, 1);
		}
		env.rebuildClients(2, ZezexTestEnv.ClientStartMode.TCP);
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

	private static volatile CompletableFuture<TimerContext> nullData;

	public static class NullCustomDataHandle implements TimerHandle {
		@Override
		public void onTimer(TimerContext context) {
			var event = nullData;
			Transaction.whileCommit(() -> event.complete(context));
		}
	}

	@Test
	public void testRoleTimer1() throws Exception {
		checkRole("account0", "role0", true, false);
	}

	@Test
	public void testRoleTimerCron1() throws Exception {
		checkRole("account1", "new_role0", true, true);
	}

	@Test
	public void testRoleTimer2() throws Exception {
		checkRole("account3", "role1", false, false);
	}

	@Test
	public void testRoleTimerCron2() throws Exception {
		checkRole("account2", "new_role1", false, true);
	}

	private static void checkRole(String account, String roleName, boolean online, boolean cron) throws Exception {
		Task.tryInitThreadPool();
		try {
			prepareMethod();
			var checks = new RoleTimerChecks(env, account, roleName, 30);
			if (online && !cron) {
				nullData = new CompletableFuture<>();
				var id = new String[1];
				Assertions.assertEquals(Procedure.Success, checks.app.newProcedure(() -> {
					id[0] = checks.app.getTimer().getRoleTimer().scheduleOnline(checks.roleId,
							TimerSpec.ofDelay(1), NullCustomDataHandle.class, null);
					return Procedure.Success;
				}, "roleTimer.nullData").call());
				var event = nullData.get(30, TimeUnit.SECONDS);
				Assertions.assertEquals(id[0], event.timerId);
				Assertions.assertEquals(checks.roleId, event.roleId);
				Assertions.assertNull(event.customData);
			}
			int times = cron ? 2 : 5;
			var spec = cron ? TimerSpec.ofCron("*/1 * * * * ?").times(times)
					: TimerSpec.ofDelay(1).period(1).times(times);
			if (online) {
				checks.onlineThenRelogin(spec, times, TestOnlineTimerHandle.class);
				checks.named(cron ? TimerSpec.ofCron("*/1 * * * * ?").times(2)
								: TimerSpec.ofDelay(5).period(5).times(5), times,
						cron ? TimerSpec.ofCron("*/1 * * * * ?").times(2) : TimerSpec.ofDelay(1).period(1).times(5),
						() -> TimerSpec.ofDelay(1).period(1).times(5), 5, TestOnlineTimerHandle.class);
			} else
				checks.offlineThenRelogin(() -> spec, times, times, TestOfflineTimerHandle.class);
			ZezexTestEnv.logout(env.clients.get(1), checks.roleId);
		} catch (Throwable t) {
			env.markDirty();
			throw t;
		}
	}
}

// 两套真实登录路径共享定时器断言，客户端及服务端的启停由各自测试类管理。
final class RoleTimerChecks {
	private static final String NAME = "MyNamedTimer";
	private final ZezexTestEnv env;
	private final String account;
	private final int timeout;
	final Application app;
	final long roleId;

	RoleTimerChecks(ZezexTestEnv env, String account, String roleName, int timeout) {
		this.env = env;
		this.account = account;
		this.timeout = timeout;
		app = env.servers.getFirst().getZeze();
		var first = env.clients.getFirst();
		auth(first);
		var role = ZezexTestEnv.getRole(first);
		roleId = role != null ? role.getId() : ZezexTestEnv.createRole(first, roleName);
		ZezexTestEnv.login(first, roleId);
	}

	private void auth(ClientGame.App client) {
		ZezexTestEnv.auth(Objects.requireNonNull(client.onLinkConnectedFuture).get(30, TimeUnit.SECONDS), client, account);
	}

	static void record(TimerContext context) {
		var bean = (TestBean)Objects.requireNonNull(context.customData);
		if (bean.checkLiving())
			Transaction.whileCommit(bean::addValue);
	}

	private void await(TestBean bean, int expected) {
		Assertions.assertTrue(bean.getFuture().get(timeout, TimeUnit.SECONDS));
		Assertions.assertEquals(expected, bean.getTestValue());
	}

	private void relogin() {
		var second = env.clients.get(1);
		auth(second);
		ZezexTestEnv.login(second, roleId);
	}

	void onlineThenRelogin(TimerSpec spec, int times, Class<? extends TimerHandle> handler) {
		var timer = app.getTimer();
		var roles = timer.getRoleTimer();
		var bean = new TestBean();
		bean.resetFuture(times);
		var pending = new TestBean();
		var id = new String[1];
		Assertions.assertEquals(Procedure.Success, app.newProcedure(() -> {
			id[0] = roles.scheduleOnline(roleId, spec, handler, bean);
			// 计满的定时器不能证明踢旧逻辑，再留一个不会自然到期的旧会话注册。
			Assertions.assertTrue(roles.scheduleOnlineNamed(roleId, NAME, TimerSpec.ofDelay(60_000), handler, pending));
			return Procedure.Success;
		}, "roleTimer.online").call());
		await(bean, times);
		Assertions.assertEquals(Procedure.Success, app.newProcedure(() -> {
			Assertions.assertFalse(timer.isOnlineTimerIdOccupied(id[0]));
			Assertions.assertTrue(timer.isOnlineTimerIdOccupied(NAME));
			Assertions.assertFalse(roles.scheduleOnlineNamed(roleId, NAME, spec, handler, pending));
			return Procedure.Success;
		}, "roleTimer.beforeKick").call());
		relogin();
		Assertions.assertEquals(Procedure.Success, app.newProcedure(() -> {
			Assertions.assertFalse(timer.isOnlineTimerIdOccupied(NAME), "旧会话注册必须移除");
			return Procedure.Success;
		}, "roleTimer.afterKick").call());
		Assertions.assertEquals(times, bean.getTestValue());
		Assertions.assertEquals(0, pending.getTestValue());
	}

	void named(TimerSpec first, int times, TimerSpec duplicate, Supplier<TimerSpec> replacement, int replacementTimes,
			   Class<? extends TimerHandle> handler) {
		var timer = app.getTimer();
		var roles = timer.getRoleTimer();
		var original = new TestBean();
		original.resetFuture(times);
		var rejected = new TestBean();
		Assertions.assertEquals(Procedure.Success, app.newProcedure(() -> {
			Assertions.assertTrue(roles.scheduleOnlineNamed(roleId, NAME, first, handler, original));
			// 同事务拒绝重复注册，不让快速到期与第二次注册竞速。跨事务占名另在踢旧前验证。
			Assertions.assertFalse(roles.scheduleOnlineNamed(roleId, NAME, duplicate, handler, rejected));
			return Procedure.Success;
		}, "roleTimer.duplicate").call());
		await(original, times);
		var fresh = new TestBean();
		fresh.resetFuture(replacementTimes);
		Assertions.assertEquals(Procedure.Success, app.newProcedure(() -> {
			Assertions.assertFalse(timer.isOnlineTimerIdOccupied(NAME));
			Assertions.assertTrue(roles.scheduleOnlineNamed(roleId, NAME, replacement.get(), handler, fresh));
			return Procedure.Success;
		}, "roleTimer.reuse").call());
		await(fresh, replacementTimes);
		Assertions.assertEquals(Procedure.Success, app.newProcedure(() -> {
			Assertions.assertFalse(timer.isOnlineTimerIdOccupied(NAME));
			return Procedure.Success;
		}, "roleTimer.finished").call());
		Assertions.assertEquals(times, original.getTestValue());
		Assertions.assertEquals(0, rejected.getTestValue());
		Assertions.assertEquals(replacementTimes, fresh.getTestValue());
	}

	void offlineThenRelogin(Supplier<TimerSpec> spec, int waitFor, int times, Class<? extends TimerHandle> handler) {
		ZezexTestEnv.logout(env.clients.getFirst(), roleId);
		var timer = app.getTimer();
		var roles = timer.getRoleTimer();
		var bean = new TestBean();
		bean.resetFuture(waitFor);
		var pending = new TestBean();
		var ids = new String[2];
		Assertions.assertEquals(Procedure.Success, app.newProcedure(() -> {
			ids[0] = roles.scheduleOffline(roleId, spec.get(), handler, bean);
			ids[1] = roles.scheduleOffline(roleId, TimerSpec.ofDelay(60_000), handler, pending);
			Assertions.assertNotNull(timer.getTimerIndex(ids[1]));
			return Procedure.Success;
		}, "roleTimer.offline").call());
		Assertions.assertTrue(bean.getFuture().get(timeout, TimeUnit.SECONDS));
		Assertions.assertEquals(Procedure.Success, app.newProcedure(() -> {
			if (waitFor == times)
				Assertions.assertNull(timer.getTimerIndex(ids[0]));
			Assertions.assertNotNull(timer.getTimerIndex(ids[1]));
			return Procedure.Success;
		}, "roleTimer.offlineComplete").call());
		relogin();
		Assertions.assertEquals(Procedure.Success, app.newProcedure(() -> {
			Assertions.assertNull(timer.getTimerIndex(ids[0]));
			Assertions.assertNull(timer.getTimerIndex(ids[1]), "重新登录必须取消剩余离线定时器");
			return Procedure.Success;
		}, "roleTimer.relogin").call());
		int fired = bean.getTestValue();
		Assertions.assertTrue(fired >= waitFor && fired <= times, "离线提交次数 " + fired);
		Assertions.assertEquals(0, pending.getTestValue());
	}
}
