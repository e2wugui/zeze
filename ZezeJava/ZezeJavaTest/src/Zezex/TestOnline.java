package Zezex;

import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import Zeze.Builtin.Game.Online.ReLogin;
import Zeze.Transaction.Procedure;
import Zeze.Util.Task;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Isolated;

import static org.junit.jupiter.api.Assertions.*;

@Isolated // ZezexTestEnv 使用固定的登录队列和 provider 端口。
public class TestOnline {
	private final ZezexTestEnv env = new ZezexTestEnv();

	private record Link(String name, long sid) {}
	private record Route(Link link, long version, int serverId) {}

	private Route route(long roleId) {
		var server = env.servers.getFirst();
		var online = Objects.requireNonNull(Objects.requireNonNull(server.Provider).getOnline());
		var result = new AtomicReference<Route>();
		assertEquals(Procedure.Success, server.getZeze().newProcedure(() -> {
			var shared = online.getLoginOnlineShared(roleId);
			if (shared == null)
				result.set(null);
			else {
				var link = shared.getLink();
				var owner = Objects.requireNonNull(online.getLoginOnline(roleId));
				result.set(new Route(new Link(link.getLinkName(), link.getLinkSid()),
						shared.getLoginVersion(), owner.getServerId()));
			}
			return Procedure.Success;
		}, "readLoginRoute").call());
		return result.get();
	}

	private static void authenticate(ClientGame.App client) {
		var token = Objects.requireNonNull(client.onLinkConnectedFuture).get(30, TimeUnit.SECONDS);
		ZezexTestEnv.auth(token, client, "account0");
	}

	@Test
	public void reconnectAndReplacementChangeCurrentRouteUntilLogout() throws Exception {
		Task.tryInitThreadPool();
		try {
			env.prepareNewEnvironment(2, 2, 2, 50);
			var first = env.clients.getFirst();
			authenticate(first);
			var role = ZezexTestEnv.getRole(first);
			var roleId = role != null ? role.getId() : ZezexTestEnv.createRole(first, "role0");
			ZezexTestEnv.login(first, roleId);
			var initial = route(roleId);
			assertNotNull(initial, "初次登录未建立路由");
			var owner = env.servers.stream()
					.filter(s -> s.getZeze().getConfig().getServerId() == initial.serverId())
					.findFirst().orElseThrow();
			assertEquals(Boolean.TRUE, owner.Game_Fight.areYouFight.get(30, TimeUnit.SECONDS));

			var previous = first;
			previous.start(ClientGame.App.Transport.TCP);
			previous.stop();
			previous.stop();
			assertEquals(Zeze.Application.StartState.eStopped, previous.Zeze.getStartState());
			assertThrows(IllegalStateException.class, () -> previous.start(ClientGame.App.Transport.TCP));
			first = ClientGame.App.create(env.loginQueuePort());
			env.clients.set(0, first);
			first.start(ClientGame.App.Transport.TCP);
			authenticate(first);
			relogin(first, roleId);
			var reconnected = route(roleId);
			assertNotNull(reconnected, "重登后无路由");
			assertNotEquals(initial.link(), reconnected.link());
			assertTrue(reconnected.version() > initial.version());

			var second = env.clients.get(1);
			authenticate(second);
			ZezexTestEnv.login(second, roleId);
			var replacement = route(roleId);
			assertNotNull(replacement, "第二客户端登录后无路由");
			assertNotEquals(reconnected.link(), replacement.link(), "旧连接仍是当前路由");
			assertTrue(replacement.version() > reconnected.version());
			ZezexTestEnv.logout(second, roleId);
			assertNull(route(roleId), "注销后仍有登录路由");
		} finally {
			env.stopAll();
		}
	}

	private static void relogin(ClientGame.App app, long roleId) {
		var relogin = new ReLogin();
		relogin.Argument.setRoleId(roleId);
		relogin.SendForWait(app.ClientService.GetSocket(), 30_000).await();
		assertEquals(0, relogin.getResultCode());
	}
}
