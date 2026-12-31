package Zeze.Services;

import static Zeze.Services.GlobalCoordinatorConst.*;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Field;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.SocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import Zeze.Builtin.GlobalCoordinatorWithRaft.Acquire;
import Zeze.Builtin.GlobalCoordinatorWithRaft.KeepAlive;
import Zeze.Builtin.GlobalCoordinatorWithRaft.Login;
import Zeze.Builtin.GlobalCoordinatorWithRaft.NormalClose;
import Zeze.Builtin.GlobalCoordinatorWithRaft.ReLogin;
import Zeze.Config;
import Zeze.Net.AsyncSocket;
import Zeze.Net.Binary;
import Zeze.Net.Protocol;
import Zeze.Net.Selectors;
import Zeze.Net.Service;
import Zeze.Raft.RaftConfig;
import Zeze.Transaction.DatabaseMemory;
import Zeze.Util.Task;
import Zeze.Util.TimeThrottle;
import harness.Fast;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/**
 * 验证 Raft GlobalCoordinator 在途优雅关停（inFlightCloses）与在途吊销（inFlightRevokes）的语义隔离：
 * 1. inFlightCloses 期间，KeepAlive / Acquire / voluntaryRelease / ReLogin 均返回 NormalCloseUnbindFail，
 *    重发 NormalClose 返回 BindConflict，绝不误发 SessionRevoked 污点正常关停中的 GS；
 * 2. inFlightRevokes 期间，上述路径仍保持 fail-closed 返回 SessionRevoked，且两者严格互斥；
 * 3. sameEmptyRetry 干净替换走 inFlightCloses 而非 inFlightRevokes。
 */
@Fast
@Timeout(180)
public class TestRaftInFlightCloseVsRevokeSemantics {
	@BeforeAll
	public static void initPool() {
		Task.tryInitThreadPool();
		int cpu = Runtime.getRuntime().availableProcessors();
		if (Selectors.getInstance().getCount() < cpu)
			Selectors.getInstance().add(cpu - Selectors.getInstance().getCount());
	}

	private static Field findField(Class<?> cls, String name) throws NoSuchFieldException {
		for (Class<?> cur = cls; cur != null; cur = cur.getSuperclass()) {
			try {
				var f = cur.getDeclaredField(name);
				f.setAccessible(true);
				return f;
			} catch (NoSuchFieldException ignored) {
			}
		}
		throw new NoSuchFieldException(cls.getName() + "." + name);
	}

	private static Object readField(Object obj, String name) throws Exception {
		return Objects.requireNonNull(findField(obj.getClass(), name).get(obj));
	}

	private static int[] freeLocalPorts(int count) throws Exception {
		var sockets = new ServerSocket[count];
		int[] ports = new int[count];
		try {
			for (int i = 0; i < count; i++) {
				sockets[i] = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
				ports[i] = sockets[i].getLocalPort();
			}
		} finally {
			for (var s : sockets) {
				if (s != null)
					s.close();
			}
		}
		return ports;
	}

	private static String buildRaftXml(String raftName, int[] ports) {
		var sb = new StringBuilder();
		sb.append("<?xml version=\"1.0\" encoding=\"utf-8\"?>\n");
		sb.append("<raft Name=\"").append(raftName).append("\">\n");
		for (int port : ports)
			sb.append("  <node Host=\"127.0.0.1\" Port=\"").append(port).append("\"/>\n");
		sb.append("</raft>\n");
		return sb.toString();
	}

	private static Config memoryDbConfig(String dbUrl) {
		var cfg = new Config();
		cfg.getDatabaseConfMap().clear();
		var db = new Config.DatabaseConf();
		db.setName("");
		db.setDatabaseType(Config.DbType.Memory);
		db.setDatabaseUrl(dbUrl);
		cfg.getDatabaseConfMap().put("", db);
		return cfg;
	}

	private static AsyncSocket newFakeSocket(Service svc) {
		return new AsyncSocket(svc) {
			@Override
			public Type getType() {
				return Type.eServerSocket;
			}

			@Override
			protected void doClose(Throwable ex, boolean gracefully) {
			}

			@Override
			public boolean Send(byte[] bytes, int offset, int length) {
				return true;
			}

			@Override
			public TimeThrottle getTimeThrottle() {
				return null;
			}

			@Override
			public SocketAddress getRemoteAddress() {
				return new InetSocketAddress("127.0.0.1", 0);
			}

			@Override
			public boolean Send(Protocol<?> protocol) {
				return true;
			}
		};
	}

	private static GlobalCoordinatorWithRaft waitReadyLeader(List<GlobalCoordinatorWithRaft> nodes) throws Exception {
		long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
		while (System.nanoTime() < deadline) {
			for (var node : nodes) {
				var raft = node.getRocks().getRaft();
				if (raft != null && raft.isLeaderReady()
						&& (long)readField(node, "sessionsRebuiltTerm") == raft.getLogSequence().getTerm()) {
					return node;
				}
			}
			Thread.sleep(50);
		}
		throw new AssertionError("Raft leader did not become ready in time");
	}

	@Test
	public void testInFlightCloseDoesNotReturnSessionRevokedWhileRevokeStillDoes(@TempDir Path dir) throws Exception {
		String tag = UUID.randomUUID().toString();
		String dbUrl = "mem_r3_inflight_" + tag;
		String dep = "dep-r3-inflight-" + tag;
		int[] ports = freeLocalPorts(3);
		String xml = buildRaftXml("raft_r3_" + ports[0], ports);

		var dbConf = new Config.DatabaseConf();
		dbConf.setDatabaseType(Config.DbType.Memory);
		dbConf.setDatabaseUrl(dbUrl);
		var sharedDb = new DatabaseMemory(null, dbConf);
		var nodes = new ArrayList<GlobalCoordinatorWithRaft>(3);
		try {
			for (int i = 0; i < 3; i++) {
				var rc = RaftConfig.loadFromString(xml);
				rc.setDbHome(dir.resolve("n" + i).toString());
				nodes.add(new GlobalCoordinatorWithRaft(
						"127.0.0.1:" + ports[i], rc, memoryDbConfig(dbUrl),
						null, List.of(sharedDb), dep, 0, 1, 15_000, 20_000, 16));
			}
			var leader = waitReadyLeader(nodes);
			var dummyService = new Service("DummyR3Svc", (Config)null);

			var procLogin = GlobalCoordinatorWithRaft.class.getDeclaredMethod("ProcessLoginRequest", Login.class);
			var procReLogin = GlobalCoordinatorWithRaft.class.getDeclaredMethod("ProcessReLoginRequest", ReLogin.class);
			var procKeepAlive = GlobalCoordinatorWithRaft.class.getDeclaredMethod("ProcessKeepAliveRequest", KeepAlive.class);
			var procAcquire = GlobalCoordinatorWithRaft.class.getDeclaredMethod("ProcessAcquireRequest", Acquire.class);
			var procNormalClose = GlobalCoordinatorWithRaft.class.getDeclaredMethod("ProcessNormalCloseRequest", NormalClose.class);
			var tryClaimRevoke = GlobalCoordinatorWithRaft.class.getDeclaredMethod("tryClaimInFlightRevoke", long.class);
			procLogin.setAccessible(true);
			procReLogin.setAccessible(true);
			procKeepAlive.setAccessible(true);
			procAcquire.setAccessible(true);
			procNormalClose.setAccessible(true);
			tryClaimRevoke.setAccessible(true);

			// 1. 正常 Login 建立活跃会话
			var sock = newFakeSocket(dummyService);
			int serverId = 9301;
			long instId = 9301001L;
			var login = new Login() {
				@Override
				public void SendResult(Binary result) {
				}
			};
			login.Argument.setServerId(serverId);
			login.Argument.setInstanceId(instId);
			login.Argument.setGlobalCoordinatorHashIndex(0);
			login.Argument.setShardCount(1);
			login.setSender(sock);
			procLogin.invoke(leader, login);
			assertEquals(0L, login.getResultCode());
			long ep = login.Result.getPermissionEpoch();
			assertTrue(ep > 0);

			@SuppressWarnings("unchecked")
			var inFlightCloses = (Set<Long>)readField(leader, "inFlightCloses");
			@SuppressWarnings("unchecked")
			var inFlightRevokes = (Set<Long>)readField(leader, "inFlightRevokes");
			var holder = sock.getUserState();
			assertNotNull(holder);

			// 2. 模拟 NormalClose 正在提交（ep 位于 inFlightCloses）：
			//    所有并发请求均不得返回 SessionRevoked，避免误污点/停服正在优雅关停的客户端
			inFlightCloses.add(ep);
			try {
				assertFalse((Boolean)tryClaimRevoke.invoke(leader, ep),
						"inFlightCloses 与 inFlightRevokes 必须对同一 epoch 严格互斥");

				var ka = new KeepAlive() {
					@Override
					public void SendResult(Binary result) {
					}
				};
				ka.setSender(sock);
				procKeepAlive.invoke(leader, ka);
				assertEquals(NormalCloseUnbindFail, ka.getResultCode(),
						"inFlightCloses 期间在途 KeepAlive 必须返回 NormalCloseUnbindFail 而非 SessionRevoked");

				var acqMod = new Acquire() {
					@Override
					public void SendResult(Binary result) {
					}
				};
				acqMod.Argument.setGlobalKey(new Binary("r3-close-mod".getBytes(StandardCharsets.UTF_8)));
				acqMod.Argument.setState(StateModify);
				acqMod.setSender(sock);
				procAcquire.invoke(leader, acqMod);
				assertEquals(NormalCloseUnbindFail, acqMod.getResultCode(),
						"inFlightCloses 期间 Acquire(Modify) 必须返回 NormalCloseUnbindFail");
				assertFalse((Boolean)readField(holder, "everGranted"),
						"被 inFlightCloses 拒绝的 Acquire 不得置位 everGranted");

				var acqRel = new Acquire() {
					@Override
					public void SendResult(Binary result) {
					}
				};
				acqRel.Argument.setGlobalKey(new Binary("r3-close-rel".getBytes(StandardCharsets.UTF_8)));
				acqRel.Argument.setState(StateInvalid);
				acqRel.setSender(sock);
				procAcquire.invoke(leader, acqRel);
				assertEquals(NormalCloseUnbindFail, acqRel.getResultCode(),
						"inFlightCloses 期间 voluntaryRelease 必须返回 NormalCloseUnbindFail");

				var rl = new ReLogin() {
					@Override
					public void SendResult(Binary result) {
					}
				};
				rl.Argument.setServerId(serverId);
				rl.Argument.setInstanceId(instId);
				rl.Argument.setPermissionEpoch(ep);
				rl.Argument.setGlobalCoordinatorHashIndex(0);
				rl.Argument.setShardCount(1);
				rl.setSender(newFakeSocket(dummyService));
				procReLogin.invoke(leader, rl);
				assertEquals(NormalCloseUnbindFail, rl.getResultCode(),
						"inFlightCloses 期间 ReLogin 必须返回 NormalCloseUnbindFail");

				var dupNc = new NormalClose() {
					@Override
					public void SendResult(Binary result) {
					}
				};
				dupNc.setSender(sock);
				procNormalClose.invoke(leader, dupNc);
				assertEquals(BindConflict, dupNc.getResultCode(),
						"重复并发 NormalClose 必须返回 BindConflict 而非 SessionRevoked");
			} finally {
				inFlightCloses.remove(ep);
			}

			// 3. 模拟真正的后台吊销（ep 位于 inFlightRevokes）：仍严格维持 fail-closed 返回 SessionRevoked
			inFlightRevokes.add(ep);
			try {
				var kaRev = new KeepAlive() {
					@Override
					public void SendResult(Binary result) {
					}
				};
				kaRev.setSender(sock);
				procKeepAlive.invoke(leader, kaRev);
				assertEquals(SessionRevoked, kaRev.getResultCode());

				var ncRev = new NormalClose() {
					@Override
					public void SendResult(Binary result) {
					}
				};
				ncRev.setSender(sock);
				procNormalClose.invoke(leader, ncRev);
				assertEquals(SessionRevoked, ncRev.getResultCode());
			} finally {
				inFlightRevokes.remove(ep);
			}

			// 4. 同 instanceId 空会话重试（sameEmptyRetry）：走 inFlightCloses 干净替换且事后归还占位
			var sockRetry = newFakeSocket(dummyService);
			var retryLogin = new Login() {
				@Override
				public void SendResult(Binary result) {
				}
			};
			retryLogin.Argument.setServerId(serverId);
			retryLogin.Argument.setInstanceId(instId);
			retryLogin.Argument.setGlobalCoordinatorHashIndex(0);
			retryLogin.Argument.setShardCount(1);
			retryLogin.setSender(sockRetry);
			procLogin.invoke(leader, retryLogin);
			assertEquals(0L, retryLogin.getResultCode());
			assertTrue(retryLogin.Result.getPermissionEpoch() > ep);
			assertFalse(inFlightCloses.contains(ep));
			assertFalse(inFlightRevokes.contains(ep));
		} finally {
			for (var n : nodes) {
				try {
					n.close();
				} catch (Throwable ignored) {
				}
			}
			sharedDb.close();
		}
	}
}
