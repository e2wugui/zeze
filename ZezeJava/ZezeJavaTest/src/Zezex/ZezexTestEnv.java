package Zezex;

import java.util.Objects;
import org.jspecify.annotations.Nullable;
import java.util.ArrayList;
import ClientGame.App.Transport;
import ClientGame.Login.BRole;
import ClientGame.Login.CreateRole;
import ClientGame.Login.GetRoleList;
import Zeze.Builtin.Game.Online.Logout;
import Zeze.Builtin.LoginQueue.BLoginToken;
import Zeze.Config;
import Zeze.Net.ConnectorConf;
import Zeze.Net.ServiceConf;
import Zeze.Services.LoginQueue;
import Zeze.Transaction.DatabaseMemory;
import Zeze.Net.AcceptorConf;
import org.junit.jupiter.api.Assertions;

/**
 * Zezex 系测试的进程内组网脚手架：clients/links/servers 集合与 LoginQueue 的启停、全链路 RPC 助手。
 * 消费方：TestRoleTimer、TestGameTimer、Benchmark.BenchRoleTimer、TestOnline、TestOnlineSpec。
 * 支持两种用法：
 * 1. 方法级：prepareNewEnvironment(clientCount,...) + stopAll()，每方法独立环境（TestOnline/TestOnlineSpec/BenchRoleTimer）。
 * 2. 类级共享：@BeforeAll prepareNewEnvironment(0,...)（只起 links/servers），每方法 rebuildClients(count, mode)
 *    重建客户端（provider 常驻上报后 token 秒回，client 重建 ~百ms）；方法失败 markDirty()，下一方法
 *    检测 isDirty() 后整体 stopAll+prepare 重建，保留失败隔离（TestRoleTimer/TestGameTimer）。
 */
public final class ZezexTestEnv {

	public final ArrayList<ClientGame.App> clients = new ArrayList<>();
	public final ArrayList<Zezex.App> links = new ArrayList<>();
	public final ArrayList<Game.App> servers = new ArrayList<>();

	private @Nullable LoginQueue loginQueue;
	private int loginQueuePort;
	private boolean dirty; // 类级共享用法：上一方法失败时置位，下一方法据此整体重建环境

	public boolean isDirty() {
		return dirty;
	}

	public void markDirty() {
		dirty = true;
	}

	public boolean isPrepared() {
		return loginQueue != null;
	}

	int loginQueuePort() {
		return loginQueuePort;
	}

	public void prepareNewEnvironment(int clientCount, int linkCount, int serverCount) throws Exception {
		prepareNewEnvironment(clientCount, linkCount, serverCount, 40);
	}

	static Config loadConfig(String file, int serverCount, int agentPort) {
		var config = Config.load(file);
		var agent = Objects.requireNonNull(config.getServiceConf("LoginQueueAgent"));
		var original = Objects.requireNonNull(agent.findConnector("127.0.0.1", 5021));
		agent.removeConnector(original);
		agent.addConnector(new ConnectorConf("127.0.0.1", agentPort, original.isAutoReconnect()));
		// 多个游戏服必须共享 Online 路由表，RocksDb 的独立目录无法提供共享存储。
		if (serverCount > 1)
			harness.TestDatabaseConfig.keepOriginal(config, Config.DbType.RocksDb);
		return harness.TestDatabaseConfig.apply(config);
	}

	// serverIdBase：server 的 serverId 起点（provider 端口不受影响，仍从 20000 起排），默认 40；TestOnline 等旧组网用 50。
	public void prepareNewEnvironment(int clientCount, int linkCount, int serverCount, int serverIdBase) throws Exception {
		stopAll();

		// DatabaseMemory 是 JVM 级全局静态库（server.xml 的 Memory 库 DatabaseUrl 均为空串，全 JVM 共一个），
		// 不 clear 会跨环境残留三个全局键：角色名（_trolename 全局唯一索引）、命名 timerId、Online.Shared 登录状态。
		// 残留表现为：本环境 getRole 拿到上个环境的旧角色、createRole 撞全局角色名、scheduleOnlineNamed 对
		// shared 在线的遗留角色走 "not online but transmit" 假成功。clear() 把"每个环境一个干净的库"显式化。
		// integrationTest 串行执行无并发库使用者（先例：Infinite.Simulate 循环 clear）。
		DatabaseMemory.clear();

		try {
			loginQueue = new LoginQueue(loginQueueConfig(), 100, false);
			loginQueue.start();
			loginQueuePort = loginQueue.getClientService().getOneAcceptorAddress().getValue();
			int agentPort = loginQueue.getAgentService().getOneAcceptorAddress().getValue();
			for (int i = 0; i < linkCount; ++i) {
				var link = Zezex.App.create(loadConfig("linkd.xml", serverCount, agentPort),
						-(i + 1), 12000 + i, 15000 + i);
				links.add(link);
				link.start();
			}
			for (int i = 0; i < serverCount; ++i) {
				var server = Game.App.create(loadConfig("server.xml", serverCount, agentPort),
						serverIdBase + i, 20000 + i);
				servers.add(server);
				// 角色定时器测试使用自定义数据，独立运行时也必须由本服声明。
				server.Zeze.registerExtensions(Zeze.Metadata.Schema.module()
						.extend(Zeze.Builtin.Timer.TimerCustomData.REGISTRY, Zeze.Component.TestBean.SCHEMA)
						.extend(Zeze.Builtin.Timer.OnlineTimerData.REGISTRY, Zeze.Component.TestBean.SCHEMA)
						.build().extensions());
				server.start();
			}
			for (var link : links)
				harness.TestEnv.waitServerRegisteredRange(link.Zeze, serverIdBase, serverCount); // 等所有provider注册可见（替代盲等1秒）

			// 跨环境残留三全局键的存储无关清理：DatabaseMemory.clear（上方）在MySQL重定向下
			// 够不着真实存储（只清了不再使用的静态桶）。servers启动后、首个用例前执行；
			// Takeover租约表不在清单——启动期claim行须保留（renew对缺行自愈重写）。
			if (serverCount > 0)
				clearGlobalResidueTables(servers.get(0).Zeze);

			startClients(clientCount, Transport.TCP);
		} catch (Throwable e) {
			new Zeze.Util.Cleanup(e).run(this::stopAll);
			throw e;
		}
	}

	/** 类级共享用法：停掉旧客户端并按指定口味重建（环境 links/servers/LoginQueue 不动）。 */
	public void rebuildClients(int clientCount, Transport mode) throws Exception {
		stopClients();
		startClients(clientCount, mode);
	}

	/** 存储无关的全局残留键清理（角色名唯一索引/命名timerId/Online.Shared登录态，见
	 * prepareNewEnvironment内注释）；表未注册（模块未装载）时跳过。 */
	private static void clearGlobalResidueTables(Zeze.Application zeze) throws Exception {
		for (var name : new String[]{
				"Game_Login_trolename",            // 角色名全局唯一索引（ZezexJava server）
				"Zeze_Builtin_Timer_tNodeRoot",    // 命名timerId（Simulate同款清理对）
				"Zeze_Builtin_Timer_tNodes",
				"Zeze_Builtin_Game_Online_tOnlineShared" // Online.Shared 登录态
		}) {
			var table = zeze.getTable(name);
			if (table != null)
				Infinite.App.clearDbTable((Zeze.Transaction.TableX<?, ?>)table);
		}
	}

	private static Config loginQueueConfig() {
		var queueConf = new ServiceConf();
		queueConf.addAcceptor(new AcceptorConf(0, "127.0.0.1"));
		var serverConf = new ServiceConf();
		serverConf.addAcceptor(new AcceptorConf(0, "127.0.0.1"));
		var config = new Config();
		config.getServiceConfMap().put("LoginQueue", queueConf);
		config.getServiceConfMap().put("LoginQueueServer", serverConf);
		return config;
	}

	public void stopClients() throws Exception {
		var errors = new Zeze.Util.Cleanup();
		for (var client : clients.reversed())
			errors.run(client::stop);
		clients.clear();
		errors.throwIfFailed();
	}

	private void startClients(int clientCount, Transport mode) throws Exception {
		for (int i = 0; i < clientCount; ++i)
			clients.add(ClientGame.App.create(loginQueuePort, mode));
		clients.parallelStream().forEach(client -> {
			try {
				client.start();
			} catch (Exception e) {
				throw new RuntimeException(e);
			}
		});
	}

	public void stopAll() throws Exception {
		var errors = new Zeze.Util.Cleanup();
		errors.run(this::stopClients);
		for (var server : servers.reversed())
			errors.run(server::stopBeforeModules);
		for (var server : servers.reversed())
			errors.run(server::stop);
		for (var link : links.reversed())
			errors.run(link::stop);
		if (loginQueue != null)
			errors.run(loginQueue::stop);
		loginQueue = null;
		links.clear();
		servers.clear();
		dirty = false;
		errors.throwIfFailed();
	}

	public static void auth(BLoginToken.Data token, ClientGame.App app, String account) {
		app.ClientGame_Login.auth(token, account);
	}

	public static @Nullable BRole getRole(ClientGame.App app) {
		var get = new GetRoleList();
		get.SendForWait(app.ClientService.GetSocket(), 30_000).await();
		Assertions.assertEquals(0, get.getResultCode());
		if (get.Result.getRoleList().isEmpty())
			return null;
		return get.Result.getRoleList().getFirst();
	}

	public static long createRole(ClientGame.App app, String role) {
		var createRole = new CreateRole();
		createRole.Argument.setName(role);
		createRole.SendForWait(app.ClientService.GetSocket(), 30_000).await();
		Assertions.assertEquals(0, createRole.getResultCode());
		return createRole.Result.getId();
	}

	public static void login(ClientGame.App app, long roleId) {
		var login = new Zeze.Builtin.Game.Online.Login();
		login.Argument.setRoleId(roleId);
		login.SendForWait(Objects.requireNonNull(app.ClientService).GetSocket(), 30_000).await();
		Assertions.assertEquals(0, login.getResultCode());
	}

	public static void logout(ClientGame.App app, @SuppressWarnings("unused") long roleIdForLogOnly) {
		// 满负载下Logout应答可能迟到于30s rpc超时（第六轮round 6误红：await抛RpcTimeoutException，
		// 服务端无责）。有界重试：首发若已生效，重试会返回NotLogin(7)——0与NotLogin都表示已登出；
		// 其余错误码与异常直断言/抛出（不可重试）。
		for (int attempt = 1; ; ++attempt) {
			var logout = new Logout();
			try {
				logout.SendForWait(Objects.requireNonNull(app.ClientService).GetSocket(), 30_000).await();
			} catch (java.util.concurrent.CompletionException e) {
				if (e.getCause() instanceof Zeze.Net.RpcTimeoutException && attempt < 6) {
					try {
						//noinspection BusyWait
						Thread.sleep(500);
					} catch (InterruptedException ie) {
						Thread.currentThread().interrupt();
						throw new RuntimeException(ie);
					}
					continue;
				}
				throw e;
			}
			var rc = logout.getResultCode();
			if (rc == 0 || rc == Zeze.Arch.AbstractOnline.ResultCodeNotLogin)
				return;
			Assertions.assertEquals(0, rc, "logout resultCode");
			return;
		}
	}
}
