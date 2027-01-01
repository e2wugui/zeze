package Zeze.Services;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Field;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import Zeze.Builtin.GlobalCoordinatorWithRaft.BAcquiredState;
import Zeze.Builtin.GlobalCoordinatorWithRaft.BSessionLease;
import Zeze.Builtin.GlobalCoordinatorWithRaft.Login;
import Zeze.Config;
import Zeze.Net.AsyncSocket;
import Zeze.Net.Binary;
import Zeze.Net.Selectors;
import Zeze.Net.Service;
import Zeze.Raft.Raft;
import Zeze.Raft.RaftConfig;
import Zeze.Raft.RocksRaft.Procedure;
import Zeze.Raft.RocksRaft.Rocks;
import Zeze.Raft.RocksRaft.RocksMode;
import Zeze.Transaction.DatabaseMemory;
import Zeze.Util.LongConcurrentHashMap;
import Zeze.Util.Task;
import harness.Fast;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/**
 * 验证 Raft Login 提交结果三态判定（COMMITTED / NOT_COMMITTED / UNKNOWN）与控制面状态一致性：
 * 1. Procedure.CommitOutcome 准确区分回调非零、日志未入库、未决超时与成功提交；
 * 2. Login 分配 epoch 后若 Raft 确定 NOT_COMMITTED，控制面立即干净注销；
 * 3. Login 分配 epoch 后若 Raft 持久化超时 UNKNOWN，绝不提前注销控制面（避免“控制面已注销、Raft 滞留日志后续提交 ACTIVE”分裂）；
 * 4. Login 提交 ACTIVE 后若 bindInitialSocket 失败且补写 CLOSED 失败，绝不提前注销控制面并登记 CLOSING 交由对账收尾。
 */
@Fast
@Timeout(180)
public class TestRaftLoginCommitOutcomeReconciliation {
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

	private static void writeField(Object obj, String name, Object value) throws Exception {
		findField(obj.getClass(), name).set(obj, value);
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
		sb.append("<raft Name=\"").append(raftName)
				.append("\" AppendEntriesTimeout=\"1000\" LeaderHeartbeatTimer=\"1200\">\n");
		for (int port : ports)
			sb.append("  <node Host=\"127.0.0.1\" Port=\"").append(port).append("\"/>\n");
		sb.append("</raft>\n");
		return sb.toString();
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
			public Zeze.Util.TimeThrottle getTimeThrottle() {
				return null;
			}

			@Override
			public java.net.SocketAddress getRemoteAddress() {
				return new java.net.InetSocketAddress("127.0.0.1", 0);
			}

			@Override
			public boolean Send(Zeze.Net.Protocol<?> protocol) {
				return true;
			}
		};
	}

	private static void applyThroughLastIndex(Zeze.Raft.LogSequence seq) throws Exception {
		var readLog = Zeze.Raft.LogSequence.class.getDeclaredMethod("readLog", long.class);
		readLog.setAccessible(true);
		var tryApply = Zeze.Raft.LogSequence.class.getDeclaredMethod("tryApply", Zeze.Raft.RaftLog.class, long.class);
		tryApply.setAccessible(true);
		var lastLog = readLog.invoke(seq, seq.getLastIndex());
		assertNotNull(lastLog);
		tryApply.invoke(seq, lastLog, Long.MAX_VALUE);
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

	@Test
	public void testProcedureCommitOutcomeDistinguishesNotCommittedAndUnknown(@TempDir Path dir) throws Exception {
		var conf = RaftConfig.loadFromString("""
				<raft Name="127.0.0.1:17670" AppendEntriesTimeout="1000" LeaderHeartbeatTimer="1200">
					<node Host="127.0.0.1" Port="17670"/>
					<node Host="127.0.0.1" Port="17671"/>
					<node Host="127.0.0.1" Port="17672"/>
				</raft>
				""");
		conf.setDbHome(dir.resolve("raft-outcome").toString());
		try (var rocks = new Rocks(null, RocksMode.Pessimism, conf, new Config())) {
			rocks.registerTableTemplate("OutcomeTest", Integer.class, BAcquiredState.class);
			var table = Objects.requireNonNull(rocks.<Integer, BAcquiredState>getTableTemplate("OutcomeTest")).openTable(0);
			var raft = Objects.requireNonNull(rocks.getRaft());
			var seq = raft.getLogSequence();

			// 1. 回调返回非 0 -> NOT_COMMITTED
			var pNonZero = rocks.newProcedure(() -> -1L);
			assertEquals(-1L, pNonZero.call());
			assertEquals(Procedure.CommitOutcome.NOT_COMMITTED, pNonZero.getCommitOutcome());

			// 2. 非 Leader 快速失败 -> NOT_COMMITTED
			var pNotLeader = rocks.newProcedure(() -> {
				table.put(1, new BAcquiredState(1));
				return 0L;
			});
			assertEquals(Zeze.Transaction.Procedure.RaftRetry, pNotLeader.call());
			assertEquals(Procedure.CommitOutcome.NOT_COMMITTED, pNotLeader.getCommitOutcome());

			// 3. Leader 态真实写入日志但无 Follower 确认超时 -> UNKNOWN（且触发门禁与退位）
			raft.lock();
			try {
				seq.trySetTerm(1);
				writeField(raft, "state", Raft.RaftState.Leader);
			} finally {
				raft.unlock();
			}
			var pUnknown = rocks.newProcedure(() -> {
				table.put(2, new BAcquiredState(2));
				return 0L;
			});
			assertEquals(Zeze.Transaction.Procedure.RaftRetry, pUnknown.call());
			assertEquals(Procedure.CommitOutcome.UNKNOWN, pUnknown.getCommitOutcome());

			// 4. 门禁激活期间再发起事务 -> 入口拦截，NOT_COMMITTED
			var pFenced = rocks.newProcedure(() -> {
				table.put(3, new BAcquiredState(3));
				return 0L;
			});
			assertEquals(Zeze.Transaction.Procedure.RaftRetry, pFenced.call());
			assertEquals(Procedure.CommitOutcome.NOT_COMMITTED, pFenced.getCommitOutcome());
		}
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
	public void testLoginUnknownOutcomePreservesControlPlaneEpochAndStaysConsistent(@TempDir Path dir) throws Exception {
		String tag = UUID.randomUUID().toString();
		String dbUrl = "mem_r2_login_" + tag;
		String dep = "dep-r2-login-" + tag;
		int[] ports = freeLocalPorts(3);
		String xml = buildRaftXml("raft_r2_" + ports[0], ports);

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
			var followers = new ArrayList<GlobalCoordinatorWithRaft>();
			for (var n : nodes) {
				if (n != leader)
					followers.add(n);
			}
			var leaderRaft = Objects.requireNonNull(leader.getRocks().getRaft());
			var coord = leader.getLeaseCoordinator();
			var procLogin = GlobalCoordinatorWithRaft.class.getDeclaredMethod("ProcessLoginRequest", Login.class);
			procLogin.setAccessible(true);

			var dummyService = new Service("DummyR2LoginSvc", (Config)null);
			var cpField = findField(GlobalLeaseCoordinator.class, "controlPlane");
			var savedCp = (LeaseControlPlane)cpField.get(coord);

			// 场景 A：allocateEpoch 成功，但在 persistSessionLeaseState 写日志前退位（NOT_COMMITTED）-> 控制面应立即干净注销
			var allocatedA = new AtomicLong();
			var stepDownBeforeAppendCp = (LeaseControlPlane)java.lang.reflect.Proxy.newProxyInstance(
					LeaseControlPlane.class.getClassLoader(),
					new Class<?>[]{LeaseControlPlane.class},
					(proxy, method, args) -> {
						var res = method.invoke(savedCp, args);
						if (method.getName().equals("allocateEpochAndRegisterLease")) {
							allocatedA.set((Long)res);
							// 在 persistSessionLeaseState 写日志之前立即模拟退位，使其确定返回 NOT_COMMITTED
							writeField(leaderRaft, "state", Raft.RaftState.Follower);
						}
						return res;
					});
			cpField.set(coord, stepDownBeforeAppendCp);
			try {
				var fakeSocketA = newFakeSocket(dummyService);
				var loginA = new Login() {
					@Override
					public void SendResult(Binary result) {
					}
				};
				loginA.Argument.setServerId(9101);
				loginA.Argument.setInstanceId(9101001L);
				loginA.Argument.setGlobalCoordinatorHashIndex(0);
				loginA.Argument.setShardCount(1);
				loginA.setSender(fakeSocketA);
				procLogin.invoke(leader, loginA);
				assertEquals(Zeze.Transaction.Procedure.RaftRetry, loginA.getResultCode());
				assertTrue(allocatedA.get() > 0);
				assertTrue(coord.isEpochRevoked(allocatedA.get()),
						"NOT_COMMITTED 时控制面应立即干净注销新分配 epoch");
			} finally {
				cpField.set(coord, savedCp);
				writeField(leaderRaft, "state", Raft.RaftState.Leader);
			}

			// 场景 B（核心 R2 复现）：allocateEpoch 成功后两个 Follower 失联，persistSessionLeaseState(ACTIVE) 写入本地日志
			// 并两轮等待超时返回 UNKNOWN；此时绝不可注销控制面！
			var allocatedC = new AtomicLong();
			var killFollowersOnAllocCp = (LeaseControlPlane)java.lang.reflect.Proxy.newProxyInstance(
					LeaseControlPlane.class.getClassLoader(),
					new Class<?>[]{LeaseControlPlane.class},
					(proxy, method, args) -> {
						var res = method.invoke(savedCp, args);
						if (method.getName().equals("allocateEpochAndRegisterLease")) {
							allocatedC.set((Long)res);
							// 关闭两个 Follower，令随后的 persistSessionLeaseState(ACTIVE) 写入本地 Raft 日志但无法达成多数派，
							// 真实走完两轮超时返回 UNKNOWN！
							for (var f : followers)
								f.close();
						}
						return res;
					});
			cpField.set(coord, killFollowersOnAllocCp);
			try {
				var fakeSocketC = newFakeSocket(dummyService);
				var loginC = new Login() {
					@Override
					public void SendResult(Binary result) {
					}
				};
				loginC.Argument.setServerId(9103);
				loginC.Argument.setInstanceId(9103001L);
				loginC.Argument.setGlobalCoordinatorHashIndex(0);
				loginC.Argument.setShardCount(1);
				loginC.setSender(fakeSocketC);
				procLogin.invoke(leader, loginC);
				assertEquals(Zeze.Transaction.Procedure.RaftRetry, loginC.getResultCode());
				long epC = allocatedC.get();
				assertTrue(epC > 0);
				assertFalse(savedCp.isEpochRevoked(dep, epC),
						"UNKNOWN 提交命运绝不可提前注销控制面 epoch，避免与后续可能提交的 Raft SessionLease=ACTIVE 状态分裂");
				var activeList = savedCp.listShardActiveLeases(dep, 0);
				assertTrue(activeList.stream().anyMatch(r -> r.permissionEpoch() == epC),
						"控制面 activeLeases 必须继续保留命运未决的 epoch 等待后续对账");
				var pending = (java.util.Set<?>)readField(leader, "pendingLoginChecks");
				assertTrue(pending.contains(9103));
				long term = leaderRaft.getLogSequence().getTerm();
				leader.sessionScanLock.lock();
				try {
					leader.reconcileSteadySessions(term, Zeze.Util.BootClock.bootTimeNanos());
					assertTrue(pending.contains(9103), "未决日志应用前，磁盘查空不能清除待查项");
				} finally {
					leader.sessionScanLock.unlock();
				}

				// 验证该滞留日志后续若被应用到状态机，Raft SessionLease=ACTIVE(epC) 与控制面 activeLeases 完全一致！
				var seq = leaderRaft.getLogSequence();
				leaderRaft.lock();
				try {
					applyThroughLastIndex(seq);
				} finally {
					leaderRaft.unlock();
				}
				@SuppressWarnings("unchecked")
				var sessionLeases = (Zeze.Raft.RocksRaft.Table<Integer, BSessionLease>)readField(leader, "sessionLeases");
				var stored = sessionLeases.selectDirty(9103);
				assertNotNull(stored);
				assertEquals(epC, stored.getPermissionEpoch());
				assertEquals(1, stored.getState(), "滞留日志应用后 Raft 为 ACTIVE，与控制面 activeLeases 保持一致");
				assertFalse(savedCp.isEpochRevoked(dep, epC));
				leader.sessionScanLock.lock();
				try {
					leader.reconcileSteadySessions(term, Zeze.Util.BootClock.bootTimeNanos());
					assertFalse(leaderRaft.isLeader());
					assertTrue(pending.contains(9103), "已退位的旧任期不得结清待查项");
					assertNull(((Zeze.Util.LongConcurrentHashMap<?>)readField(leader, "sessions")).get(9103),
							"日志迟到应用不能让旧主重新发布 ACTIVE 会话");
				} finally {
					leader.sessionScanLock.unlock();
				}
			} finally {
				cpField.set(coord, savedCp);
			}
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

	@Test
	public void testLoginBindFailWithFailedClosePreservesControlPlaneAndTracksClosing(@TempDir Path dir) throws Exception {
		String tag = UUID.randomUUID().toString();
		String dbUrl = "mem_r2_bindfail_" + tag;
		String dep = "dep-r2-bindfail-" + tag;
		int[] ports = freeLocalPorts(3);
		String xml = buildRaftXml("raft_r2_bf_" + ports[0], ports);

		var dbConf = new Config.DatabaseConf();
		dbConf.setDatabaseType(Config.DbType.Memory);
		dbConf.setDatabaseUrl(dbUrl);
		var sharedDb = new DatabaseMemory(null, dbConf);
		var nodes = new ArrayList<GlobalCoordinatorWithRaft>(3);
		try {
			for (int i = 0; i < 3; i++) {
				var rc = RaftConfig.loadFromString(xml);
				rc.setDbHome(dir.resolve("bf-n" + i).toString());
				nodes.add(new GlobalCoordinatorWithRaft(
						"127.0.0.1:" + ports[i], rc, memoryDbConfig(dbUrl),
						null, List.of(sharedDb), dep, 0, 1, 15_000, 20_000, 16));
			}
			var leader = waitReadyLeader(nodes);
			var leaderRaft = Objects.requireNonNull(leader.getRocks().getRaft());
			var coord = leader.getLeaseCoordinator();
			var procLogin = GlobalCoordinatorWithRaft.class.getDeclaredMethod("ProcessLoginRequest", Login.class);
			procLogin.setAccessible(true);

			var dummyService = new Service("DummyR2BindFailSvc", (Config)null);
			var cpField = findField(GlobalLeaseCoordinator.class, "controlPlane");
			var savedCp = (LeaseControlPlane)cpField.get(coord);

			// 1. 先以同 serverId + instanceId 登录一个空会话（everGranted=false），使第二次同 instanceId 登录走 sameEmptyRetry：
			//    第二次 Login 在新 epoch 提交 ACTIVE 后、bindInitialSocket 前，必然同步调用 markLeaseClosedCleanly(oldEp)。
			var sock1 = newFakeSocket(dummyService);
			var login1 = new Login() {
				@Override
				public void SendResult(Binary result) {
				}
			};
			login1.Argument.setServerId(9201);
			login1.Argument.setInstanceId(9201001L);
			login1.Argument.setGlobalCoordinatorHashIndex(0);
			login1.Argument.setShardCount(1);
			login1.setSender(sock1);
			procLogin.invoke(leader, login1);
			assertEquals(0L, login1.getResultCode());
			long oldEp = login1.Result.getPermissionEpoch();
			assertTrue(oldEp > 0);

			// 2. 第二次 Login：在 markLeaseClosedCleanly(oldEp) 精确切入点占用 sock2 并令 leaderRaft 退位，
			//    确定性触发“ACTIVE 已提交 -> bindInitialSocket 失败 -> 补写 CLOSED 失败”。
			var sock2 = newFakeSocket(dummyService);
			var newEpHolder = new AtomicLong();
			var injectProxy = (LeaseControlPlane)java.lang.reflect.Proxy.newProxyInstance(
					LeaseControlPlane.class.getClassLoader(),
					new Class<?>[]{LeaseControlPlane.class},
					(proxy, method, args) -> {
						var res = method.invoke(savedCp, args);
						if (method.getName().equals("allocateEpochAndRegisterLease")) {
							newEpHolder.set((Long)res);
						} else if (method.getName().equals("markLeaseClosedCleanly")
								&& args.length >= 4 && ((Long)args[3]) == oldEp) {
							sock2.setUserState("occupied-before-bind");
							writeField(leaderRaft, "state", Raft.RaftState.Follower);
						}
						return res;
					});
			cpField.set(coord, injectProxy);
			try {
				var login2 = new Login() {
					@Override
					public void SendResult(Binary result) {
					}
				};
				login2.Argument.setServerId(9201);
				login2.Argument.setInstanceId(9201001L);
				login2.Argument.setGlobalCoordinatorHashIndex(0);
				login2.Argument.setShardCount(1);
				login2.setSender(sock2);
				procLogin.invoke(leader, login2);

				assertEquals(GlobalCoordinatorConst.LoginBindSocketFail, login2.getResultCode());
				long newEp = newEpHolder.get();
				assertTrue(newEp > oldEp);
				assertFalse(savedCp.isEpochRevoked(dep, newEp),
						"ACTIVE 已提交但补写 CLOSED 失败时，绝不可提前注销控制面 epoch");
				@SuppressWarnings("unchecked")
				var byEpoch = (LongConcurrentHashMap<Object>)readField(leader, "sessionsByEpoch");
				var holder = byEpoch.get(newEp);
				assertNotNull(holder, "stranded ACTIVE 会话应以 CLOSING 登记在 sessionsByEpoch 待对账");
				assertEquals("CLOSING", readField(holder, "leaseState").toString());
			} finally {
				cpField.set(coord, savedCp);
				writeField(leaderRaft, "state", Raft.RaftState.Leader);
			}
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
