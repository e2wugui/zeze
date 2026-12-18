package Benchmark;

import java.util.Objects;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Vector;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import Zeze.Builtin.Game.Online.Logout;
import Zeze.Component.TimerContext;
import Zeze.Component.TimerHandle;
import Zeze.Component.TimerSpec;
import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import Zeze.Transaction.Bean;
import Zeze.Transaction.EmptyBean;
import Zeze.Transaction.Procedure;
import Zeze.Util.ConcurrentHashSet;
import Zeze.Util.Random;
import Zeze.Util.Task;
import Zeze.Util.TaskCompletionSource;
import Zeze.Util.TaskSpec;
import harness.Bench;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.junit.jupiter.api.Test;

// 吞吐基准：250客户端批量登录+定时器风暴。规模本身就是存在意义，功能面已被 Zezex.TestRoleTimer 小规模版覆盖。
// 从 TestRoleTimer 整体迁出（原方法 benchRoleTimer）：归 bench 车道（integrationTest 排除），避免拖慢全量功能测试。
// 组网与RPC复用 Zezex.ZezexTestEnv 脚手架。
@SuppressWarnings("NewClassNamingConvention")
@Bench
public class BenchRoleTimer {
	private static final Logger logger = LogManager.getLogger(BenchRoleTimer.class);

	private final Zezex.ZezexTestEnv env = new Zezex.ZezexTestEnv();

	static final ConcurrentHashMap<Long, ConcurrentHashSet<Integer>> batchContext = new ConcurrentHashMap<>();
	static volatile TaskCompletionSource<Boolean> batchFuture = new TaskCompletionSource<>();

	public static class ContextBatch extends Bean {
		private long roleId;
		private int id;

		public ContextBatch() {

		}

		public ContextBatch(long roleId, int id) {
			this.roleId = roleId;
			this.id = id;
		}

		public int getId() {
			return id;
		}

		public long getRoleId() {
			return roleId;
		}

		@Override
		public void encode(ByteBuffer bb) {
			bb.WriteLong(roleId);
			bb.WriteInt(id);
		}

		@Override
		public void decode(IByteBuffer bb) {
			roleId = bb.ReadLong();
			id = bb.ReadInt();
		}
	}

	public static class TimerBatch implements TimerHandle {
		@Override
		public void onTimer(TimerContext context) {
			var ctxBean = (ContextBatch)context.customData;
			assert ctxBean != null;
			var idSet = batchContext.get(ctxBean.getRoleId());
			if (null != idSet) {
				idSet.remove(ctxBean.getId());
				if (idSet.isEmpty()) {
					batchContext.remove(ctxBean.getRoleId());
					if (batchContext.isEmpty())
						batchFuture.setResult(true);
				}
			} else if (batchContext.isEmpty())
				batchFuture.setResult(true);
		}
	}

	private static void log(String msg) {
		logger.info("======================================== {} ========================================", msg);
	}

		@Test
		public void testBenchmark() throws Exception {
			Task.tryInitThreadPool();

			try {
				batchContext.clear();
				batchFuture = new TaskCompletionSource<>();
				var clientCount = 250;
				log("batch start.");
				env.prepareNewEnvironment(clientCount, 1, 1);
				log("batch prepareNewEnvironment done.");

				var loginFutures = new ArrayList<Future<?>>();
				var loginRoleIds = new Vector<Long>();
				for (var loginI = 0; loginI < clientCount; ++loginI) {
					var client = env.clients.get(loginI);
					int finalLoginI = loginI;
					loginFutures.add(TaskSpec.ofFunc0(() -> {
						// token 等待必须有超时兜底：LoginQueue 未接纳（backlog 溢出且不重连）或 token 排队滞留时，
						// 无超时 get() 要挂到 task-timeout 看门狗 interrupt（~2分钟）才解脱，且 OfAction 吞异常后静默继续。
						Zezex.ZezexTestEnv.auth(Objects.requireNonNull(client.onLinkConnectedFuture).get(30, TimeUnit.SECONDS), client, "account" + finalLoginI);
						var role = Zezex.ZezexTestEnv.getRole(client);
						var roleId = null != role ? role.getId() : Zezex.ZezexTestEnv.createRole(client, "role" + finalLoginI);
						Zezex.ZezexTestEnv.login(client, roleId);
						loginRoleIds.add(roleId);
						return roleId;
					}).name("login").submitNow());

					// 为了防止Task把线程全部占完，造成线程饥饿，这里每150个任务就等待完成一次。
					if ((loginI + 1) % 150 == 0) {
						for (var future : loginFutures)
							future.get();
						loginFutures.clear();
					}
				}
				for (var future : loginFutures)
					future.get();
				// ---- 当getRole出现超时时，这里的size居然是0，一个都没有登录成功！ ---
				log("batch login " + loginRoleIds.size() + " complete.");

				org.junit.jupiter.api.Assertions.assertEquals(clientCount, loginRoleIds.size());
				org.junit.jupiter.api.Assertions.assertEquals(clientCount, new java.util.HashSet<>(loginRoleIds).size());
				// 先公布所有待完成项，首批角色的回调不能提前满足全局完成条件。
				for (var roleId : loginRoleIds) {
					var ids = new ConcurrentHashSet<Integer>();
					for (int id = 0; id < 10; id++)
						ids.add(id);
					batchContext.put(roleId, ids);
				}
				var server0 = env.servers.getFirst();
				var timerRole0 = server0.getZeze().getTimer().getRoleTimer();

				for (var roleId : loginRoleIds) {
					org.junit.jupiter.api.Assertions.assertEquals(Procedure.Success, TaskSpec.ofProcedure(server0.getZeze().newProcedure(() -> {
						// 每个角色创建timer。
						for (var i = 0; i < 10; ++i) {
							timerRole0.scheduleOnline(roleId,
								TimerSpec.ofDelay(Random.getInstance().nextInt(1000) + 100),
								TimerBatch.class, new ContextBatch(roleId, i));
						}
						return Procedure.Success;
					}, "scheduleOnlineN")).call());
				}
				batchFuture.get(120, TimeUnit.SECONDS);
				org.junit.jupiter.api.Assertions.assertTrue(batchContext.isEmpty(), () -> "pending=" + batchContext);
				log("batch future done.");

				// 这里应该对成功login才logout，或者忽略logout结果，目前把这个错误暴露出来不忽略。
				var logoutFutures = new HashMap<Logout, TaskCompletionSource<EmptyBean>>();
				for (var client : env.clients) {
					var logout = new Logout();
					logoutFutures.put(logout, logout.SendForWait(Objects.requireNonNull(client.ClientService).GetSocket(), 30_000));
				}
				var logoutErrors = new HashMap<Long, Integer>();
				for (var future : logoutFutures.entrySet()) {
					try {
						future.getValue().await();
					} catch (Exception e) {
						logoutErrors.merge(-1L, 1, Integer::sum); // await异常（rpc超时等）
						continue;
					}
					var rc = future.getKey().getResultCode();
					if (rc != 0)
						logoutErrors.merge(rc, 1, Integer::sum);
				}
				org.junit.jupiter.api.Assertions.assertTrue(logoutErrors.isEmpty(), () -> "logout=" + logoutErrors);
				log("batch logout done.");
			} finally {
				env.stopAll();
			}
		}
	}
