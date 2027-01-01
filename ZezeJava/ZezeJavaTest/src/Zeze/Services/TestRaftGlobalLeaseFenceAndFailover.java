package Zeze.Services;

import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import Zeze.Application;
import Zeze.Config;
import Zeze.Net.Selectors;
import Zeze.Raft.RaftConfig;
import Zeze.Transaction.CheckpointMode;
import Zeze.Transaction.Procedure;
import Zeze.Util.BootClock;
import Zeze.Util.LongConcurrentHashMap;
import Zeze.Util.Task;
import demo.Module1.BValue;
import demo.Module1.tflush;
import harness.Fast;
import harness.FastServerIds;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/**
 * Raft GlobalCoordinator（GlobalCoordinatorWithRaft + GlobalCoordinatorWithRaftAgent）范式 D（global-direct）端到端测试：
 * <ol>
 *     <li>3 节点 Raft GlobalCoordinator 与双 GS 共享业务库，正常写入、跨服 Modify/Share 交接与 _ZezeLeaseFence_ 刷盘；</li>
 *     <li>模拟 Raft Leader 崩溃切主：新 Leader 从 Rocks SessionLease 表无损恢复活跃租约，健康 GS 自动 ReLogin 不 halt 且保留 Modify 锁；</li>
 *     <li>模拟 GS 挂起超时：新 Leader 守护先执行 D-Direct 写库 _ZezeLeaseFence_ = REVOKED 墓碑再放权，僵尸 Checkpoint 必被阻断并 halt，不覆盖新主数据；</li>
 *     <li>Raft Agent 读租约过期后立即在缓存读、selectCopy、selectDirty、walkMemory 全部熔断。</li>
 * </ol>
 */
@Fast
@Timeout(180)
public class TestRaftGlobalLeaseFenceAndFailover {
	private static final AtomicInteger nextId = new AtomicInteger(FastServerIds.TEST_RAFT_GLOBAL_LEASE_FENCE_AND_FAILOVER);

	private static Field findField(Class<?> cls, String name) throws NoSuchFieldException {
		for (Class<?> cur = cls; cur != null; cur = cur.getSuperclass()) {
			try {
				Field f = cur.getDeclaredField(name);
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

	private static String buildRaftXml(String raftName, int[] ports) {
		var sb = new StringBuilder();
		sb.append("<?xml version=\"1.0\" encoding=\"utf-8\"?>\n");
		sb.append("<raft Name=\"").append(raftName).append("\">\n");
		for (int port : ports) {
			sb.append("  <node Host=\"127.0.0.1\" Port=\"").append(port).append("\"/>\n");
		}
		sb.append("</raft>\n");
		return sb.toString();
	}

	private static Config globalConfigWithMemoryDb(String dbUrl) {
		var cfg = new Config();
		var db = new Config.DatabaseConf();
		db.setDatabaseType(Config.DbType.Memory);
		db.setDatabaseUrl(dbUrl);
		cfg.getDatabaseConfMap().put("", db);
		return cfg;
	}

	private static GlobalCoordinatorWithRaft waitLeader(ArrayList<GlobalCoordinatorWithRaft> nodes,
														 boolean[] closed) throws Exception {
		long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
		while (System.nanoTime() < deadline) {
			for (int i = 0; i < nodes.size(); i++) {
				if (closed[i])
					continue;
				var raft = nodes.get(i).getRocks().getRaft();
				if (raft != null && raft.isLeader()) {
					var leadership = (GlobalCoordinatorWithRaft.Leadership)readFieldOrNull(nodes.get(i), "leadership");
					if (leadership != null && leadership.term() == raft.getLogSequence().getTerm())
						return nodes.get(i);
				}
			}
			Thread.sleep(50);
		}
		throw new AssertionError("Raft GlobalCoordinator cluster did not elect a ready leader in time");
	}

	private static Object readFieldOrNull(Object obj, String name) throws Exception {
		return findField(obj.getClass(), name).get(obj);
	}

	private static final class RaftGsNode implements AutoCloseable {
		final Application app;
		final tflush table = new tflush();
		final AtomicInteger haltCode = new AtomicInteger();

		RaftGsNode(int serverId, Path raftXml, String dbUrl) throws Exception {
			var conf = new Config();
			conf.setServerId(serverId);
			conf.setServiceManager("disable");
			conf.setDefaultTableConf(new Config.TableConf());
			conf.setCheckpointMode(CheckpointMode.Table);
			conf.setCheckpointPeriod(3_600_000);
			conf.setGlobalCoordinatorHostNameOrAddress(raftXml.toAbsolutePath().toString());
			var db = new Config.DatabaseConf();
			db.setDatabaseType(Config.DbType.Memory);
			db.setDatabaseUrl(dbUrl);
			conf.getDatabaseConfMap().put("", db);
			app = new Application("RaftGlobalLeaseGs" + serverId, conf);
			app.setHaltHandlerForTest(haltCode::set);
			app.addTable("", table);
			app.start();
		}

		GlobalCoordinatorWithRaftAgent raftGlobalAgent() {
			return (GlobalCoordinatorWithRaftAgent)Objects.requireNonNull(app.getGlobalAgent());
		}

		GlobalCoordinatorWithRaftAgent.RaftAgent agent() {
			return raftGlobalAgent().getAgents()[0];
		}

		void write(long key, int val) {
			Assertions.assertEquals(Procedure.Success, app.newProcedure(() -> {
				table.getOrAdd(key).setInt_1(val);
				return Procedure.Success;
			}, "RaftWrite." + key).call());
		}

		int read(long key) {
			var out = new AtomicInteger(-1);
			Assertions.assertEquals(Procedure.Success, app.newProcedure(() -> {
				var v = table.get(key);
				out.set(v != null ? v.getInt_1() : -1);
				return Procedure.Success;
			}, "RaftRead." + key).call());
			return out.get();
		}

		int stored(long key) {
			BValue v = table.selectFromDatabase(key);
			return v != null ? v.getInt_1() : -1;
		}

		@Override
		public void close() throws Exception {
			try {
				app.stop();
			} catch (Application.LeaseHaltedError halted) {
				// 故障注入允许租约熔断；停机仍须完成，其他异常不得被掩盖。
				org.junit.jupiter.api.Assertions.assertTrue(app.isHalted());
				org.junit.jupiter.api.Assertions.assertEquals(Application.StartState.eStopped, app.getStartState());
				for (var error : halted.getSuppressed())
					org.junit.jupiter.api.Assertions.assertInstanceOf(Application.LeaseHaltedError.class, error);
			}
		}
	}

	@Test
	public void testRaftGlobalFailoverZombieFenceAndReadLeaseExpiry(@TempDir Path root) throws Exception {
		Task.tryInitThreadPool();
		int cpuCount = Runtime.getRuntime().availableProcessors();
		if (Selectors.getInstance().getCount() < cpuCount)
			Selectors.getInstance().add(cpuCount - Selectors.getInstance().getCount());

		int baseId = nextId.getAndAdd(2);
		String dbUrl = "raft_global_lease_fence_" + baseId;
		String depId = "dep-raft-" + baseId;
		int[] ports = RaftTestPorts.GLOBAL_LEASE_FENCE.freePorts();
		String raftXmlStr = buildRaftXml("raft_global_lease_" + baseId, ports);
		Path raftXmlFile = root.resolve("global.raft.xml");
		Files.writeString(raftXmlFile, raftXmlStr);

		var nodes = new ArrayList<GlobalCoordinatorWithRaft>(3);
		var closed = new boolean[3];
		try {
			for (int i = 0; i < 3; i++) {
				var raftConf = RaftConfig.loadFromString(raftXmlStr);
				String nodeName = null;
				for (var n : raftConf.getNodes().values()) {
					if (n.getPort() == ports[i])
						nodeName = n.getName();
				}
				Objects.requireNonNull(nodeName);
				raftConf.setDbHome(root.resolve("raft-node-" + i).toString());
				nodes.add(new GlobalCoordinatorWithRaft(
						nodeName, raftConf, globalConfigWithMemoryDb(dbUrl),
						null, null, depId, 0, 1, 30_000, 35_000, 64));
			}

			var leader1 = waitLeader(nodes, closed);
			int leader1Idx = nodes.indexOf(leader1);

			try (var a = new RaftGsNode(baseId, raftXmlFile, dbUrl);
				 var b = new RaftGsNode(baseId + 1, raftXmlFile, dbUrl)) {
				// 1. 验证范式 D 租约已生效且分配了全局单调 epoch
				Assertions.assertTrue(a.agent().isLeaseBound());
				Assertions.assertTrue(b.agent().isLeaseBound());
				long epochA = a.agent().getPermissionEpoch();
				long epochB = b.agent().getPermissionEpoch();
				Assertions.assertTrue(epochA > 0 && epochB > 0 && epochA != epochB);

				// 正常写入 + 跨服交接（触发带 _ZezeLeaseFence_ 槽位栅栏的刷盘）
				a.write(1L, 100);
				Assertions.assertEquals(100, b.read(1L));
				Assertions.assertEquals(100, b.stored(1L));

				// A 再次写入 150（未刷盘，持有 Modify）
				a.write(1L, 150);

				// 2. 模拟 Raft Leader 崩溃切主：关闭当前 Leader，剩余 2 节点选出新 Leader
				long loginsBeforeA = a.agent().getLoginTimes().get();
				long loginsBeforeB = b.agent().getLoginTimes().get();
				leader1.close();
				closed[leader1Idx] = true;

				var leader2 = waitLeader(nodes, closed);
				Assertions.assertNotSame(leader1, leader2);

				// 等待 A 与 B 自动 ReLogin 到新 Leader（保留相同 permissionEpoch，绝不 halt）
				long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
				while ((a.agent().getLoginTimes().get() <= loginsBeforeA
						|| b.agent().getLoginTimes().get() <= loginsBeforeB)
						&& System.nanoTime() < deadline) {
					Thread.sleep(50);
				}
				Assertions.assertTrue(a.agent().getLoginTimes().get() > loginsBeforeA,
						"GS A must complete ReLogin to new Raft leader");
				Assertions.assertTrue(b.agent().getLoginTimes().get() > loginsBeforeB,
						"GS B must complete ReLogin to new Raft leader");
				Assertions.assertFalse(a.app.isHalted(), "Healthy GS A must survive Raft leader failover");
				Assertions.assertFalse(b.app.isHalted(), "Healthy GS B must survive Raft leader failover");
				Assertions.assertEquals(epochA, a.agent().getPermissionEpoch(), "Raft failover must preserve epochA");
				Assertions.assertEquals(epochB, b.agent().getPermissionEpoch(), "Raft failover must preserve epochB");

				// 切主后新 Leader 完整保留了 A 的 Modify 锁：B 读 key=1 会触发对 A 的 Reduce，刷出 150
				Assertions.assertEquals(150, b.read(1L));
				Assertions.assertEquals(150, b.stored(1L));

				// 3. 模拟 A 挂起超时 -> 新 Leader D-Direct 吊销 A -> B 接管写 300 -> A 僵尸 Checkpoint 必被拦死
				a.write(1L, 200); // A 内存脏未刷盘
				Objects.requireNonNull(a.app.getAchillesHeelDaemon()).stopAndJoin();
				// 断开 A 与 Raft GlobalCoordinator 的网络连接（模拟网络分区/STW），避免 A 在后台重连收到 SessionRevoked 抢先 halt，
				// 确保后续 checkpointRun 100% 由数据库 _ZezeLeaseFence_ 墓碑阻断。
				a.agent().getRaftClient().stop();

				var sessions2 = (LongConcurrentHashMap<?>)readField(leader2, "sessions");
				var holderA = Objects.requireNonNull(sessions2.get(baseId));
				writeField(holderA, "activeBootNanos", BootClock.bootTimeNanos() - TimeUnit.SECONDS.toNanos(120));
				long curTerm = Objects.requireNonNull(leader2.getRocks().getRaft()).getLogSequence().getTerm();
				writeField(leader2, "leadership", new GlobalCoordinatorWithRaft.Leadership(
						curTerm, BootClock.bootTimeNanos() - TimeUnit.SECONDS.toNanos(120)));

				var daemonMethod = GlobalCoordinatorWithRaft.class.getDeclaredMethod("achillesHeelDaemon");
				daemonMethod.setAccessible(true);
				daemonMethod.invoke(leader2);

				// 校验新 Leader 已将 epochA D-Direct 吊销并从 sessions 摘除（兼容与后台守护定时器并发去重完成）
				long revokeDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
				while ((sessions2.get(baseId) != null || !leader2.getLeaseCoordinator().isEpochRevoked(epochA))
						&& System.nanoTime() < revokeDeadline) {
					Thread.sleep(20);
				}
				Assertions.assertTrue(leader2.getLeaseCoordinator().isEpochRevoked(epochA),
						"Raft leader must D-Direct revoke expired epochA");
				Assertions.assertNull(sessions2.get(baseId));

				// B 安全接管写 300 并刷盘
				b.write(1L, 300);
				b.app.checkpointRun();
				Assertions.assertEquals(300, b.stored(1L));

				// A 苏醒后本地租约仍有效，但尝试僵尸 Checkpoint 必撞 _ZezeLeaseFence_ 墓碑触发 halt，且 B 的 300 完好无损
				Assertions.assertTrue(a.agent().getLeaseDeadlineBootNanos() > BootClock.bootTimeNanos(),
						"Local lease on A must still be valid so DB fence is proven to be the blocker");
				Assertions.assertThrows(Application.LeaseHaltedError.class, () -> a.app.checkpointRun());
				Assertions.assertTrue(a.app.isHalted(), "Zombie GS A must halt when DB fence rejects flush");
				Assertions.assertEquals(300, b.stored(1L), "B's value 300 must not be overwritten by zombie A");

				// 4. 验证 Raft Agent 本地 30s 读租约过期熔断所有读旁路
				Objects.requireNonNull(b.app.getAchillesHeelDaemon()).stopAndJoin();
				var gaB = b.raftGlobalAgent();
				var agentB = b.agent();
				long expired = BootClock.bootTimeNanos() - TimeUnit.SECONDS.toNanos(1);
				writeField(agentB, "leaseDeadlineBootNanos", expired);
				writeField(readField(gaB, "leaseGuard"), "minLeaseDeadlineBootNanos", expired);

				Assertions.assertThrows(Application.LeaseHaltedError.class, () -> b.read(1L));
				Assertions.assertTrue(b.app.isHalted());

				resetHaltAndExpire(b, gaB, agentB, expired);
				Assertions.assertThrows(Application.LeaseHaltedError.class, () -> b.table.selectCopy(1L));

				resetHaltAndExpire(b, gaB, agentB, expired);
				Assertions.assertThrows(Application.LeaseHaltedError.class, () -> b.table.selectDirty(1L));

				resetHaltAndExpire(b, gaB, agentB, expired);
				Assertions.assertThrows(Application.LeaseHaltedError.class, () -> b.table.walkMemory((k, v) -> true));
			}
		} finally {
			for (int i = 0; i < nodes.size(); i++) {
				if (!closed[i]) {
					try {
						nodes.get(i).close();
					} catch (Throwable ignored) {
					}
				}
			}
		}
	}

	private static void resetHaltAndExpire(RaftGsNode node, GlobalCoordinatorWithRaftAgent ga,
										   GlobalCoordinatorWithRaftAgent.RaftAgent agent, long deadline) throws Exception {
		node.app.setHaltHandlerForTest(node.haltCode::set);
		writeField(readField(node.app, "processHalt"), "fatalStopping", false);
		var guard = readField(ga, "leaseGuard");
		writeField(guard, "anyTainted", false);
		writeField(agent, "leaseState", Zeze.Transaction.GlobalAgent.LeaseState.ACTIVE);
		writeField(agent, "leaseDeadlineBootNanos", deadline);
		writeField(guard, "minLeaseDeadlineBootNanos", deadline);
	}

	@Test
	public void testRaftLeaderReelectionReconcilesStaleSessionAndSerializesAcquireVsClose(@TempDir Path root)
			throws Exception {
		Task.tryInitThreadPool();
		int cpuCount = Runtime.getRuntime().availableProcessors();
		if (Selectors.getInstance().getCount() < cpuCount)
			Selectors.getInstance().add(cpuCount - Selectors.getInstance().getCount());

		int baseId = nextId.getAndAdd(2);
		String dbUrl = "raft_global_reelect_rw_" + baseId;
		String depId = "dep-raft-re-" + baseId;
		int[] ports = RaftTestPorts.GLOBAL_LEASE_FENCE.freePorts();
		String raftXmlStr = buildRaftXml("raft_global_re_" + baseId, ports);
		Path raftXmlFile = root.resolve("global.raft.xml");
		Files.writeString(raftXmlFile, raftXmlStr);

		var nodes = new ArrayList<GlobalCoordinatorWithRaft>(3);
		var closed = new boolean[3];
		try {
			for (int i = 0; i < 3; i++) {
				var raftConf = RaftConfig.loadFromString(raftXmlStr);
				String nodeName = null;
				for (var n : raftConf.getNodes().values()) {
					if (n.getPort() == ports[i])
						nodeName = n.getName();
				}
				Objects.requireNonNull(nodeName);
				raftConf.setDbHome(root.resolve("raft-re-node-" + i).toString());
				nodes.add(new GlobalCoordinatorWithRaft(
						nodeName, raftConf, globalConfigWithMemoryDb(dbUrl),
						null, null, depId, 0, 1, 30_000, 35_000, 64));
			}

			var leader = waitLeader(nodes, closed);
			long epoch1;
			try (var gsOld = new RaftGsNode(baseId, raftXmlFile, dbUrl)) {
				epoch1 = gsOld.agent().getPermissionEpoch();
				gsOld.write(1L, 100);
				gsOld.app.checkpointRun();
			}

			// 同 serverId 以新代次 epoch2 重新登录并持有 key=1 的 Modify 锁（模拟 B 任期内已接管并推进 epoch）
			try (var gsNew = new RaftGsNode(baseId, raftXmlFile, dbUrl)) {
				long epoch2 = gsNew.agent().getPermissionEpoch();
				Assertions.assertTrue(epoch2 > epoch1, "Re-login after NormalClose must allocate higher epoch");
				gsNew.write(1L, 200);

				// 1. P0-5 回归（A -> B -> A 重选）：向内存 sessions 注入上一任期遗留的陈旧 CacheHolder(ep=epoch1)，
				//    触发新任期 reconcileSessionsOnNewLeaderTerm + rebuildSessionsFromStorage
				@SuppressWarnings("unchecked")
				var sessions = (LongConcurrentHashMap<Object>)readField(leader, "sessions");
				var liveHolder = Objects.requireNonNull(sessions.get(baseId));
				var cacheHolderClass = liveHolder.getClass();
				var ctor = cacheHolderClass.getDeclaredConstructor(
						GlobalCoordinatorWithRaft.class, int.class, long.class, long.class);
				ctor.setAccessible(true);
				var staleHolderEp1 = ctor.newInstance(leader, baseId, 111L, epoch1);
				sessions.put(baseId, staleHolderEp1);

				var reconcileMethod = GlobalCoordinatorWithRaft.class.getDeclaredMethod("reconcileSessionsOnNewLeaderTerm");
				reconcileMethod.setAccessible(true);
				reconcileMethod.invoke(leader);

				var leaseStateField = cacheHolderClass.getDeclaredField("leaseState");
				leaseStateField.setAccessible(true);
				Assertions.assertEquals("REVOKING", leaseStateField.get(staleHolderEp1).toString(),
						"Stale CacheHolder(epoch1) from prior leader term must be frozen on new term");
				Assertions.assertNull(sessions.get(baseId),
						"Stale CacheHolder(epoch1) must be purged from sessions before rebuild");

				var rebuildMethod = GlobalCoordinatorWithRaft.class.getDeclaredMethod("rebuildSessionsFromStorage");
				rebuildMethod.setAccessible(true);
				rebuildMethod.invoke(leader);

				var rebuiltHolder = Objects.requireNonNull(sessions.get(baseId));
				var epochField = cacheHolderClass.getDeclaredField("permissionEpoch");
				epochField.setAccessible(true);
				Assertions.assertEquals(epoch2, epochField.getLong(rebuiltHolder),
						"Rebuilt session after leader re-election must preserve active epoch2");

				// 还原活 socket 绑定（模拟 gsNew ReLogin 到重选后的 leader），确认 gsNew 的 Modify 锁完好且未触发 EpochMismatch
				@SuppressWarnings("unchecked")
				var sessionsByEpoch = (LongConcurrentHashMap<Object>)readField(leader, "sessionsByEpoch");
				sessionsByEpoch.put(epoch2, liveHolder);
				sessions.put(baseId, liveHolder);
				gsNew.write(1L, 250);
				gsNew.app.checkpointRun();
				Assertions.assertEquals(250, gsNew.stored(1L));

				// 2. 切主会话重建门禁：sessionsRebuiltTerm 未对齐本任期前，ProcessAcquireRequest 必须返回 RaftRetry 防误清活锁
				long savedRebuiltTerm = (Long)readField(leader, "sessionsRebuiltTerm");
				writeField(leader, "sessionsRebuiltTerm", 0L);
				try {
					var gateAcq = new Zeze.Builtin.GlobalCoordinatorWithRaft.Acquire() {
						@Override
						public void SendResult(Zeze.Net.Binary result) {
						}
					};
					var sidFieldGate = liveHolder.getClass().getDeclaredField("sessionId");
					sidFieldGate.setAccessible(true);
					var liveSock = Objects.requireNonNull(leader.getRocks().requireRaft().getServer()
							.GetSocket(sidFieldGate.getLong(liveHolder)));
					gateAcq.Argument.setGlobalKey(new Zeze.Net.Binary("gate-check-key".getBytes(java.nio.charset.StandardCharsets.UTF_8)));
					gateAcq.Argument.setState(GlobalCoordinatorConst.StateModify);
					gateAcq.setSender(liveSock);
					var procAcqGate = GlobalCoordinatorWithRaft.class.getDeclaredMethod(
							"ProcessAcquireRequest", Zeze.Builtin.GlobalCoordinatorWithRaft.Acquire.class);
					procAcqGate.setAccessible(true);
					procAcqGate.invoke(leader, gateAcq);
					Assertions.assertEquals(Zeze.Transaction.Procedure.RaftRetry, gateAcq.getResultCode(),
							"ProcessAcquireRequest before sessionsRebuiltTerm ready must return RaftRetry");
				} finally {
					writeField(leader, "sessionsRebuiltTerm", savedRebuiltTerm);
				}
				gsNew.write(2L, 42);
				Assertions.assertEquals(42, gsNew.read(2L));

				// 3. P0-1 回归：3 节点 Raft 集群 isLeaderQuorumFresh 必须真实统计多数派（>=2），绝非 halfCount<=1 恒为 true
				var leaderRaft = Objects.requireNonNull(leader.getRocks().getRaft());
				Assertions.assertTrue(leaderRaft.isLeaderQuorumFresh(TimeUnit.SECONDS.toNanos(10)),
						"Healthy 3-node Raft leader must have fresh quorum within 10s");
				Assertions.assertFalse(leaderRaft.isLeaderQuorumFresh(0L),
						"3-node Raft leader MUST NOT unconditionally return true when quorum ACKs are stale");

				// 4. R3 P0-5 回归：退位窗口（activeLeaderTerm = -1L）对健康非吊销会话必须返回 RaftRetry，绝不可返回 SessionRevoked 误杀 GS
				var activeTermField = GlobalCoordinatorWithRaft.class.getDeclaredField("activeLeaderTerm");
				activeTermField.setAccessible(true);
				long savedTerm = (long)activeTermField.get(leader);
				var checkAliveMethod = liveHolder.getClass().getDeclaredMethod("checkAliveAndMarkGranted", long.class);
				checkAliveMethod.setAccessible(true);
				var resolveInactiveMethod = liveHolder.getClass().getDeclaredMethod("resolveInactiveErrorCode");
				resolveInactiveMethod.setAccessible(true);
				activeTermField.set(leader, -1L);
				try {
					long checkRc = (long)checkAliveMethod.invoke(liveHolder, Zeze.Util.BootClock.bootTimeNanos());
					Assertions.assertEquals(Zeze.Transaction.Procedure.RaftRetry, checkRc,
							"R3 P0-5: Step-down window must return RaftRetry instead of SessionRevoked");
					long inactiveRc = (long)resolveInactiveMethod.invoke(liveHolder);
					Assertions.assertEquals(Zeze.Transaction.Procedure.RaftRetry, inactiveRc,
							"R3 P0-5: resolveInactiveErrorCode must return RaftRetry on term mismatch");
				} finally {
					activeTermField.set(leader, savedTerm);
				}

				// 5. R3 P0-6 回归：过期任期延迟执行的 reconcile/rebuild 不得误杀当前任期健康会话
				var reconcileWithTerm = GlobalCoordinatorWithRaft.class.getDeclaredMethod(
						"reconcileSessionsOnNewLeaderTerm", long.class);
				reconcileWithTerm.setAccessible(true);
				var rebuildWithTerm = GlobalCoordinatorWithRaft.class.getDeclaredMethod(
						"rebuildSessionsFromStorage", long.class);
				rebuildWithTerm.setAccessible(true);
				reconcileWithTerm.invoke(leader, savedTerm - 1L);
				rebuildWithTerm.invoke(leader, savedTerm - 1L);
				Assertions.assertSame(liveHolder, sessions.get(baseId),
						"R3 P0-6: Stale-term reconcile/rebuild must NOT evict healthy current-term session");

				// 6. 已获权的 CacheHolder 从存储重建后必须保持 everGranted=true，杜绝重复 Login 走免吊销捷径
				sessions.remove(baseId, liveHolder);
				rebuildWithTerm.invoke(leader, savedTerm);
				var r4RebuiltHolder = sessions.get(baseId);
				Assertions.assertNotNull(r4RebuiltHolder);
				var everGrantedField = r4RebuiltHolder.getClass().getDeclaredField("everGranted");
				everGrantedField.setAccessible(true);
				Assertions.assertTrue((boolean)everGrantedField.get(r4RebuiltHolder),
						"R4 P1-4: Rebuilt CacheHolder must have everGranted=true");
				sessions.put(baseId, liveHolder);

				// 7. R4 P0-1 回归：被分区隔离（多数派过期）的旧 Raft Leader 严禁对看似超期的健康会话写库吊销
				var coordField = GlobalCoordinatorWithRaft.class.getDeclaredField("leaseCoordinator");
				coordField.setAccessible(true);
				var coord = (GlobalLeaseCoordinator)coordField.get(leader);
				var r4EpochField = liveHolder.getClass().getDeclaredField("permissionEpoch");
				r4EpochField.setAccessible(true);
				long liveEpoch = (long)r4EpochField.get(liveHolder);
				var activeBootField = liveHolder.getClass().getDeclaredField("activeBootNanos");
				activeBootField.setAccessible(true);
				long savedActiveBoot = (long)activeBootField.get(liveHolder);
				// 临时把所有 follower 连接器的 quorumAckTerm 归零模拟旧主被分区，同时把 liveHolder 拨至超期
				var savedAckTerms = new java.util.IdentityHashMap<Zeze.Raft.Server.ConnectorEx, Long>();
				var ackTermField = Zeze.Raft.Server.ConnectorEx.class.getDeclaredField("quorumAckTerm");
				ackTermField.setAccessible(true);
				leaderRaft.getServer().forEachConnector(c -> {
					if (c instanceof Zeze.Raft.Server.ConnectorEx cex) {
						try {
							savedAckTerms.put(cex, (long)ackTermField.get(cex));
							ackTermField.set(cex, 0L);
						} catch (IllegalAccessException e) {
							throw new RuntimeException(e);
						}
					}
				});
				activeBootField.set(liveHolder, savedActiveBoot - TimeUnit.MINUTES.toNanos(5));
				try {
					var collectMethod = GlobalCoordinatorWithRaft.class.getDeclaredMethod(
							"collectExpiredSessionsLocked", Zeze.Raft.Raft.class, long.class);
					collectMethod.setAccessible(true);
					Assertions.assertNull(collectMethod.invoke(leader, leaderRaft, savedTerm),
							"R4 P0-1: Partitioned Raft leader must return null from collectExpiredSessionsLocked");

					var revokeMethod = GlobalCoordinatorWithRaft.class.getDeclaredMethod(
							"revokeAndReleaseExpiredSession", liveHolder.getClass(), long.class, boolean.class);
					revokeMethod.setAccessible(true);
					revokeMethod.invoke(leader, liveHolder, savedTerm, true);
					Assertions.assertFalse(coord.isEpochRevoked(liveEpoch),
							"R4 P0-1: Partitioned old Raft leader MUST NOT write DB revoke tombstone for healthy GS");

					// 8. R5 P1-5 回归：分区旧 Raft 主面对看似超期的健康会话，checkAliveAndMarkGranted 必须返回 RaftRetry 而非 SessionRevoked
					long expiredPartitionRc = (long)checkAliveMethod.invoke(liveHolder, Zeze.Util.BootClock.bootTimeNanos());
					Assertions.assertEquals(Zeze.Transaction.Procedure.RaftRetry, expiredPartitionRc,
							"R5 P1-5: Partitioned old Raft leader must return RaftRetry (not SessionRevoked) for expired holder");
				} finally {
					activeBootField.set(liveHolder, savedActiveBoot);
					for (var e : savedAckTerms.entrySet())
						ackTermField.set(e.getKey(), e.getValue());
				}

				// 9. R5 P1-4 回归：Raft.isLeaderQuorumFresh(expectedTerm, maxAgeNanos) 必须严格绑定任期
				Assertions.assertTrue(leaderRaft.isLeaderQuorumFresh(savedTerm, TimeUnit.SECONDS.toNanos(10)),
						"R5 P1-4: isLeaderQuorumFresh(savedTerm) must be true on healthy leader");
				Assertions.assertFalse(leaderRaft.isLeaderQuorumFresh(savedTerm - 1L, TimeUnit.SECONDS.toNanos(10)),
						"R5 P1-4: isLeaderQuorumFresh(staleTerm) must be false");
				Assertions.assertFalse(leaderRaft.isLeaderQuorumFresh(savedTerm + 1L, TimeUnit.SECONDS.toNanos(10)),
						"R5 P1-4: isLeaderQuorumFresh(futureTerm) must be false");

				// 10. R5 P0-3 回归：旧任期 CacheHolder.reduce / reduceWaitLater 必须拒绝下发，严防跨任期偷锁
				var holderCtor5 = liveHolder.getClass().getDeclaredConstructor(
						GlobalCoordinatorWithRaft.class, int.class, long.class, long.class, long.class);
				holderCtor5.setAccessible(true);
				var staleHolder = holderCtor5.newInstance(leader, baseId, 9999L, liveEpoch, savedTerm - 1L);
				var reduceMethod = liveHolder.getClass().getDeclaredMethod(
						"reduce", Zeze.Net.Binary.class, long.class, Zeze.Net.ProtocolHandle.class);
				reduceMethod.setAccessible(true);
				var reduceLaterMethod = liveHolder.getClass().getDeclaredMethod(
						"reduceWaitLater", Zeze.Net.Binary.class, long.class);
				reduceLaterMethod.setAccessible(true);
				Assertions.assertFalse((boolean)reduceMethod.invoke(staleHolder, Zeze.Net.Binary.Empty, 0L, null),
						"R5 P0-3: Stale-term CacheHolder.reduce must return false immediately");
				Assertions.assertNull(reduceLaterMethod.invoke(staleHolder, Zeze.Net.Binary.Empty, 0L),
						"R5 P0-3: Stale-term CacheHolder.reduceWaitLater must return null immediately");

				// 11. R5 P0-2 & P0-4 回归：
				//     (a) 旧任期 socket 发起 NormalClose 必须返回 RaftRetry，严禁摘除当前任期 liveHolder 或释放新代锁
				//     (b) SessionLease 仍为 ACTIVE 但本地已标记吊销的 epoch，ProcessReLoginRequest 必须返回 SessionRevoked 绝不可复活
				var fakeSocket = new Zeze.Net.AsyncSocket(leaderRaft.getServer()) {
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
				fakeSocket.setUserState(staleHolder);
				var normalCloseRpc = new Zeze.Builtin.GlobalCoordinatorWithRaft.NormalClose() {
					@Override
					public void SendResult(Zeze.Net.Binary result) {
						// no-op for unit test; resultCode is recorded on this RPC
					}
				};
				normalCloseRpc.setSender(fakeSocket);
				var procNormalClose = GlobalCoordinatorWithRaft.class.getDeclaredMethod(
						"ProcessNormalCloseRequest", Zeze.Builtin.GlobalCoordinatorWithRaft.NormalClose.class);
				procNormalClose.setAccessible(true);
				procNormalClose.invoke(leader, normalCloseRpc);
				Assertions.assertEquals(Zeze.Transaction.Procedure.RaftRetry, normalCloseRpc.getResultCode(),
						"R5 P0-2: Stale-term NormalClose must be rejected with RaftRetry");
				Assertions.assertSame(liveHolder, sessions.get(baseId),
						"R5 P0-2: Stale-term NormalClose must NOT remove current-term liveHolder");

				int revokedSid = baseId + 777;
				long revokedEp = coord.allocateEpochForRaft(savedTerm, revokedSid, 77701L);
				var persistMethod = GlobalCoordinatorWithRaft.class.getDeclaredMethod(
						"persistSessionLeaseState", int.class, long.class, long.class, int.class, long.class, long.class);
				persistMethod.setAccessible(true);
				Assertions.assertEquals(0L, persistMethod.invoke(leader, revokedSid, revokedEp, 77701L, 0, savedTerm, 0L));
				coord.markLocalRevoked(revokedEp);
				var reloginRpc = new Zeze.Builtin.GlobalCoordinatorWithRaft.ReLogin() {
					@Override
					public void SendResult(Zeze.Net.Binary result) {
						// no-op for unit test; resultCode is recorded on this RPC
					}
				};
				reloginRpc.Argument.setServerId(revokedSid);
				reloginRpc.Argument.setInstanceId(77701L);
				reloginRpc.Argument.setPermissionEpoch(revokedEp);
				reloginRpc.setSender(fakeSocket);
				var procReLogin = GlobalCoordinatorWithRaft.class.getDeclaredMethod(
						"ProcessReLoginRequest", Zeze.Builtin.GlobalCoordinatorWithRaft.ReLogin.class);
				procReLogin.setAccessible(true);
				procReLogin.invoke(leader, reloginRpc);
				Assertions.assertEquals(GlobalCoordinatorConst.SessionRevoked, reloginRpc.getResultCode(),
						"R5 P0-4: ReLogin on locally revoked storedEpoch must return SessionRevoked instead of resurrecting");
				Assertions.assertNull(sessions.get(revokedSid),
						"R5 P0-4: Locally revoked storedEpoch must NOT be inserted into sessions");

				// 12. R6 P1-4, P2-3 & P1-6 回归：
				//     (a) 退位窗口（activeLeaderTerm = -1L）下 liveHolder 已被置 FROZEN，ProcessAcquireRequest 必须返回 RaftRetry 而非 SessionRevoked
				//     (b) 分区旧主上幂等重发 Login 面对超期 holder 必须返回 RaftRetry 而非 SessionRevoked
				//     (c) RaftAgent 在 activeClose=true 时 keepAlive 直接返回
				var r6LeaseStateField = liveHolder.getClass().getDeclaredField("leaseState");
				r6LeaseStateField.setAccessible(true);
				Object savedLeaseState = r6LeaseStateField.get(liveHolder);
				@SuppressWarnings({"unchecked", "rawtypes"})
				Object revokingEnum = java.lang.Enum.valueOf(
						(Class)r6LeaseStateField.getType(), "REVOKING");
				var liveSocket = Objects.requireNonNull(leaderRaft.getServer().GetSocket(
						(long)readField(liveHolder, "sessionId")));
				var acqRpc = new Zeze.Builtin.GlobalCoordinatorWithRaft.Acquire() {
					@Override
					public void SendResult(Zeze.Net.Binary result) {
					}
				};
				acqRpc.Argument.setGlobalKey(new Zeze.Net.Binary(new byte[]{1, 2, 3}));
				acqRpc.Argument.setState(GlobalCoordinatorConst.StateShare);
				acqRpc.setSender(liveSocket);
				var procAcq = GlobalCoordinatorWithRaft.class.getDeclaredMethod(
						"ProcessAcquireRequest", Zeze.Builtin.GlobalCoordinatorWithRaft.Acquire.class);
				procAcq.setAccessible(true);
				activeTermField.set(leader, -1L);
				r6LeaseStateField.set(liveHolder, revokingEnum);
				try {
					procAcq.invoke(leader, acqRpc);
					Assertions.assertEquals(Zeze.Transaction.Procedure.RaftRetry, acqRpc.getResultCode(),
							"R6 P1-4: Step-down FROZEN holder in ProcessAcquireRequest must return RaftRetry, not SessionRevoked");
				} finally {
					r6LeaseStateField.set(liveHolder, savedLeaseState);
					activeTermField.set(leader, savedTerm);
				}

				// R6 P1-6: RaftAgent activeClose=true 时 keepAlive 提前返回
				var raftAgent = Objects.requireNonNull(gsNew.app.getGlobalAgent()).getAgent(0);
				writeField(raftAgent, "activeClose", true);
				try {
					raftAgent.keepAlive();
					Assertions.assertFalse(gsNew.app.isHalted());
				} finally {
					writeField(raftAgent, "activeClose", false);
				}

				// 13. R7 F1 & F3 回归：
				//     (a) Raft ProcessNormalCloseRequest 面对已超期会话严禁 0ms 干净关闭，必须转交吊销并返回 SessionRevoked
				//     (b) Raft ProcessReLoginRequest 遇到 controlPlane.isEpochRevoked 瞬态 DB 异常时必须返回 RaftRetry 而非抛未捕获异常
				int expSid = baseId + 888;
				long expEp = coord.allocateEpochForRaft(savedTerm, expSid, 88801L);
				var expHolder = holderCtor5.newInstance(leader, expSid, 88801L, expEp, savedTerm);
				var expSocket = new Zeze.Net.AsyncSocket(leaderRaft.getServer()) {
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
				expSocket.setUserState(expHolder);
				activeBootField.set(expHolder, Zeze.Util.BootClock.bootTimeNanos() - TimeUnit.MINUTES.toNanos(5));
				sessions.put(expSid, expHolder);
				try {
					var expCloseRpc = new Zeze.Builtin.GlobalCoordinatorWithRaft.NormalClose() {
						@Override
						public void SendResult(Zeze.Net.Binary result) {
						}
					};
					expCloseRpc.setSender(expSocket);
					procNormalClose.invoke(leader, expCloseRpc);
					Assertions.assertEquals(GlobalCoordinatorConst.SessionRevoked, expCloseRpc.getResultCode(),
							"R7 F1: Raft NormalClose on expired session must return SessionRevoked instead of clean close");
				} finally {
					sessions.remove(expSid, expHolder);
				}

				// R7 F3: ProcessReLoginRequest 捕获 isEpochRevoked 瞬态 DB 异常并返回 RaftRetry
				var cpField = GlobalLeaseCoordinator.class.getDeclaredField("controlPlane");
				cpField.setAccessible(true);
				var savedCp = (LeaseControlPlane)cpField.get(coord);
				var throwingCp = (LeaseControlPlane)java.lang.reflect.Proxy.newProxyInstance(
						LeaseControlPlane.class.getClassLoader(),
						new Class<?>[]{LeaseControlPlane.class},
						(proxy, method, args) -> {
							if (method.getName().equals("isEpochRevoked"))
								throw new RuntimeException("simulated transient DB error");
							return method.invoke(savedCp, args);
						});
				cpField.set(coord, throwingCp);
				try {
					var reloginErrRpc = new Zeze.Builtin.GlobalCoordinatorWithRaft.ReLogin() {
						@Override
						public void SendResult(Zeze.Net.Binary result) {
						}
					};
					reloginErrRpc.Argument.setServerId(baseId + 999);
					reloginErrRpc.Argument.setInstanceId(99901L);
					reloginErrRpc.Argument.setPermissionEpoch(liveEpoch + 9999L);
					reloginErrRpc.setSender(fakeSocket);
					procReLogin.invoke(leader, reloginErrRpc);
					Assertions.assertEquals(Zeze.Transaction.Procedure.RaftRetry, reloginErrRpc.getResultCode(),
							"R7 F3: ProcessReLoginRequest must catch transient DB exception and return RaftRetry");
				} finally {
					cpField.set(coord, savedCp);
				}

				// 14. R8 F2: Raft ProcessLoginRequest 抗 GC 停顿（t2 >= t1）：当旧会话看似超期但主节点已失权时，
				//     必须返回 RaftRetry 且绝不调用 revokeSync 误杀健康旧代次！
				var procLogin = GlobalCoordinatorWithRaft.class.getDeclaredMethod(
						"ProcessLoginRequest", Zeze.Builtin.GlobalCoordinatorWithRaft.Login.class);
				procLogin.setAccessible(true);
				int loginSid = baseId + 887;
				long loginOldEp = coord.allocateEpochForRaft(savedTerm, loginSid, 88701L);
				var loginOldHolder = holderCtor5.newInstance(leader, loginSid, 88701L, loginOldEp, savedTerm);
				writeField(loginOldHolder, "everGranted", true);
				writeField(loginOldHolder, "activeBootNanos", BootClock.bootTimeNanos() - TimeUnit.MINUTES.toNanos(5));
				sessions.put(loginSid, loginOldHolder);
				activeTermField.set(leader, -1L);
				try {
					var loginRpc = new Zeze.Builtin.GlobalCoordinatorWithRaft.Login() {
						@Override
						public void SendResult(Zeze.Net.Binary result) {
						}
					};
					loginRpc.Argument.setServerId(loginSid);
					loginRpc.Argument.setInstanceId(88702L);
					loginRpc.setSender(fakeSocket);
					procLogin.invoke(leader, loginRpc);
					Assertions.assertEquals(Zeze.Transaction.Procedure.RaftRetry, loginRpc.getResultCode(),
							"R8 F2: Deposed Raft leader must return RaftRetry on Login instead of revoking old epoch");
					Assertions.assertFalse(coord.isEpochRevoked(loginOldEp),
							"R8 F2: Deposed Raft leader must NOT D-Direct revoke old epoch");
				} finally {
					activeTermField.set(leader, savedTerm);
					sessions.remove(loginSid, loginOldHolder);
					coord.markClosedCleanlySyncForRaft(savedTerm, loginOldEp);
				}

				// 15. R9 F3 & F4:
				//     (a) F3: Raft ProcessLoginRequest 遇 revokeSync DB 瞬态失败时，必须保持 old 在 sessions 中完好无损（绝不提前冻结摘除）
				//     (b) F4: collectExpiredSessionsLocked 在重连窗口内仍必须立刻回收 alreadyFenced 会话
				int f3Sid = baseId + 886;
				long f3OldEp = coord.allocateEpochForRaft(savedTerm, f3Sid, 88601L);
				var f3OldHolder = holderCtor5.newInstance(leader, f3Sid, 88601L, f3OldEp, savedTerm);
				writeField(f3OldHolder, "everGranted", true);
				writeField(f3OldHolder, "activeBootNanos", BootClock.bootTimeNanos() - TimeUnit.MINUTES.toNanos(5));
				sessions.put(f3Sid, f3OldHolder);
				var failingRevokeCp = (LeaseControlPlane)java.lang.reflect.Proxy.newProxyInstance(
						LeaseControlPlane.class.getClassLoader(),
						new Class<?>[]{LeaseControlPlane.class},
						(proxy, method, args) -> {
							if (method.getName().equals("markLeaseRevokedAndFence"))
								throw new RuntimeException("simulated transient DB error on revoke");
							return method.invoke(savedCp, args);
						});
				cpField.set(coord, failingRevokeCp);
				try {
					var loginFailRpc = new Zeze.Builtin.GlobalCoordinatorWithRaft.Login() {
						@Override
						public void SendResult(Zeze.Net.Binary result) {
						}
					};
					loginFailRpc.Argument.setServerId(f3Sid);
					loginFailRpc.Argument.setInstanceId(88602L);
					loginFailRpc.setSender(fakeSocket);
					procLogin.invoke(leader, loginFailRpc);
					Assertions.assertEquals(GlobalCoordinatorConst.LoginBindSocketFail, loginFailRpc.getResultCode(),
							"R9 F3: ProcessLoginRequest must fail-closed with LoginBindSocketFail on revokeSync failure");
					Assertions.assertSame(f3OldHolder, sessions.get(f3Sid),
							"R9 F3: Failed revokeSync must keep old session in sessions (prevent ReLogin resurrection / clock reset)");
					Assertions.assertEquals("ACTIVE", r6LeaseStateField.get(f3OldHolder).toString(),
							"R9 F3: Failed revokeSync must not freeze old session prematurely");
				} finally {
					cpField.set(coord, savedCp);
					sessions.remove(f3Sid, f3OldHolder);
					coord.markClosedCleanlySyncForRaft(savedTerm, f3OldEp);
				}

				// R9 F4: 重连窗口尚未结束时，alreadyFenced 会话仍必须由 collectExpiredSessionsLocked 立刻检出
				int f4Sid = baseId + 885;
				long f4Ep = coord.allocateEpochForRaft(savedTerm, f4Sid, 88501L);
				var f4Holder = holderCtor5.newInstance(leader, f4Sid, 88501L, f4Ep, savedTerm);
				sessions.put(f4Sid, f4Holder);
				coord.markLocalRevoked(f4Ep);
				var savedLeadership = readField(leader, "leadership");
				writeField(leader, "leadership",
						new GlobalCoordinatorWithRaft.Leadership(savedTerm, BootClock.bootTimeNanos()));
				try {
					var collectMethodF4 = GlobalCoordinatorWithRaft.class.getDeclaredMethod(
							"collectExpiredSessionsLocked", Zeze.Raft.Raft.class, long.class);
					collectMethodF4.setAccessible(true);
					@SuppressWarnings("unchecked")
					var collected = (java.util.List<Object>)collectMethodF4.invoke(leader, leaderRaft, savedTerm);
					Assertions.assertNotNull(collected);
					Assertions.assertTrue(collected.contains(f4Holder),
							"R9 F4: alreadyFenced session must be collected even before reconnectWindowElapsed");
				} finally {
					writeField(leader, "leadership", savedLeadership);
					sessions.remove(f4Sid, f4Holder);
					coord.markClosedCleanlySyncForRaft(savedTerm, f4Ep);
				}

				// 验证：已认证范式 D ReLogin 允许替换同主半开旧连接并清零 lastErrorTime（消除 BindConflict 死循环与 4s Reduce 黑洞）
				int rebindSid = baseId + 884;
				long rebindEp = coord.allocateEpochForRaft(savedTerm, rebindSid, 88401L);
				var rebindHolder = holderCtor5.newInstance(leader, rebindSid, 88401L, rebindEp, savedTerm);
				var closedOld = new java.util.concurrent.atomic.AtomicBoolean();
				var oldSock = new Zeze.Net.AsyncSocket(leaderRaft.getServer()) {
					@Override
					public Type getType() {
						return Type.eServerSocket;
					}

					@Override
					protected void doClose(Throwable ex, boolean gracefully) {
						closedOld.set(true);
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
				var newSock = new Zeze.Net.AsyncSocket(leaderRaft.getServer()) {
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
				var rebindHolderClass = rebindHolder.getClass();
				var bindInit = rebindHolderClass.getDeclaredMethod("bindInitialSocket", Zeze.Net.AsyncSocket.class, int.class);
				bindInit.setAccessible(true);
				var tryRebind = rebindHolderClass.getDeclaredMethod("tryRebindSocketLocked", Zeze.Net.AsyncSocket.class, int.class);
				tryRebind.setAccessible(true);
				var setErrMethod = rebindHolderClass.getDeclaredMethod("setError");
				setErrMethod.setAccessible(true);
				var lastErrField = rebindHolderClass.getDeclaredField("lastErrorTime");
				lastErrField.setAccessible(true);
				var socketMapField = Zeze.Net.Service.class.getDeclaredField("socketMap");
				socketMapField.setAccessible(true);
				@SuppressWarnings("unchecked")
				var srvSockets = (Zeze.Util.LongConcurrentHashMap<Zeze.Net.AsyncSocket>)socketMapField.get(leaderRaft.getServer());
				srvSockets.put(oldSock.getSessionId(), oldSock);
				try {
					Assertions.assertTrue((Boolean)bindInit.invoke(rebindHolder, oldSock, 0));
					setErrMethod.invoke(rebindHolder);
					Assertions.assertTrue(lastErrField.getLong(rebindHolder) > 0L);
					((java.util.concurrent.locks.ReentrantLock)rebindHolder).lock();
					try {
						Assertions.assertTrue((Boolean)tryRebind.invoke(rebindHolder, newSock, 0),
								"Authenticated Paradigm-D ReLogin must replace half-open old socket on same Raft leader");
					} finally {
						((java.util.concurrent.locks.ReentrantLock)rebindHolder).unlock();
					}
					Assertions.assertTrue(closedOld.get(), "Half-open old socket must be closed upon rebind");
					Assertions.assertSame(rebindHolder, newSock.getUserState());
					Assertions.assertEquals(0L, lastErrField.getLong(rebindHolder),
							"Successful socket rebind must reset lastErrorTime to avoid 4s Reduce blackout");
				} finally {
					srvSockets.remove(oldSock.getSessionId(), oldSock);
					coord.markClosedCleanlySyncForRaft(savedTerm, rebindEp);
				}

				// 验证：NormalClose 中途遇 RaftRetry 滞留 CLOSING 的会话，在过期后仍必须被后台守护检出并吊销释放，
				// 且非 cleanClosing 路径进入 RELEASED 时 resolveInactiveErrorCode 必须返回 SessionRevoked 而非 NormalCloseUnbindFail
				int closingSid = baseId + 883;
				long closingEp = coord.allocateEpochForRaft(savedTerm, closingSid, 88301L);
				var closingHolder = holderCtor5.newInstance(leader, closingSid, 88301L, closingEp, savedTerm);
				var leaseStateEnum = Class.forName("Zeze.Services.GlobalCoordinatorWithRaft$LeaseState");
				@SuppressWarnings({"unchecked", "rawtypes"})
				Object stateClosing = Enum.valueOf((Class<Enum>)leaseStateEnum, "CLOSING");
				@SuppressWarnings({"unchecked", "rawtypes"})
				Object stateRevoked = Enum.valueOf((Class<Enum>)leaseStateEnum, "REVOKED");
				r6LeaseStateField.set(closingHolder, stateClosing);
				writeField(closingHolder, "activeBootNanos", BootClock.bootTimeNanos() - TimeUnit.MINUTES.toNanos(5));
				sessions.put(closingSid, closingHolder);
				var savedLeadershipClosing = readField(leader, "leadership");
				writeField(leader, "leadership",
						new GlobalCoordinatorWithRaft.Leadership(savedTerm,
								BootClock.bootTimeNanos() - TimeUnit.MINUTES.toNanos(5)));
				try {
					var collectClosing = GlobalCoordinatorWithRaft.class.getDeclaredMethod(
							"collectExpiredSessionsLocked", Zeze.Raft.Raft.class, long.class);
					collectClosing.setAccessible(true);
					@SuppressWarnings("unchecked")
					var expiredClosing = (java.util.List<Object>)collectClosing.invoke(leader, leaderRaft, savedTerm);
					Assertions.assertNotNull(expiredClosing);
					Assertions.assertTrue(expiredClosing.contains(closingHolder),
							"Expired session stuck in CLOSING after RaftRetry must be collected for revocation");
					var revokeClosing = GlobalCoordinatorWithRaft.class.getDeclaredMethod(
							"revokeAndReleaseExpiredSession", closingHolder.getClass(), long.class, boolean.class);
					revokeClosing.setAccessible(true);
					revokeClosing.invoke(leader, closingHolder, savedTerm, true);
					Assertions.assertNull(sessions.get(closingSid),
							"Revoked CLOSING session must be removed from sessions");
					Assertions.assertTrue(coord.isEpochRevokedLocal(closingEp),
							"Revoked CLOSING session must be marked revoked in coordinator");

					// REVOKED 终态必须返回 SessionRevoked，绝不误报 NormalCloseUnbindFail
					var revokedOnlyHolder = holderCtor5.newInstance(leader, closingSid + 1, 88302L, closingEp + 99999L, savedTerm);
					r6LeaseStateField.set(revokedOnlyHolder, stateRevoked);
					var resolveErr = revokedOnlyHolder.getClass().getDeclaredMethod("resolveInactiveErrorCode");
					resolveErr.setAccessible(true);
					Assertions.assertEquals(GlobalCoordinatorConst.SessionRevoked, (Long)resolveErr.invoke(revokedOnlyHolder),
							"REVOKED holder must return SessionRevoked rather than NormalCloseUnbindFail");

					// 验证：同任期 CLOSING 会话在 reconcileSessionsOnNewLeaderTerm 中必须被保留（不被误踢）
					int keepClosingSid = baseId + 882;
					long keepClosingEp = coord.allocateEpochForRaft(savedTerm, keepClosingSid, 88201L);
					Assertions.assertEquals(0L, persistMethod.invoke(leader, keepClosingSid, keepClosingEp, 88201L, 1, savedTerm, 0L));
					var keepClosingHolder = holderCtor5.newInstance(leader, keepClosingSid, 88201L, keepClosingEp, savedTerm);
					r6LeaseStateField.set(keepClosingHolder, stateClosing);
					sessions.put(keepClosingSid, keepClosingHolder);
					try {
						var reconcileTerm = GlobalCoordinatorWithRaft.class.getDeclaredMethod(
								"reconcileSessionsOnNewLeaderTerm", long.class);
						reconcileTerm.setAccessible(true);
						reconcileTerm.invoke(leader, savedTerm);
						Assertions.assertSame(keepClosingHolder, sessions.get(keepClosingSid),
								"Same-term CLOSING session must be preserved by reconcileSessionsOnNewLeaderTerm");
					} finally {
						sessions.remove(keepClosingSid, keepClosingHolder);
						coord.markClosedCleanlySyncForRaft(savedTerm, keepClosingEp);
					}

					// 验证：ProcessLoginRequest 遇 allocateEpochForRaft 瞬态 DB 异常必须返回 RaftRetry（而非抛异常导致 Procedure.Exception）
					var failingAllocCp = (LeaseControlPlane)java.lang.reflect.Proxy.newProxyInstance(
							LeaseControlPlane.class.getClassLoader(),
							new Class<?>[]{LeaseControlPlane.class},
							(proxy, method, args) -> {
								if (method.getName().equals("allocateEpochAndRegisterLease"))
									throw new RuntimeException("simulated transient DB outage on allocateEpoch");
								return method.invoke(savedCp, args);
							});
					cpField.set(coord, failingAllocCp);
					var savedFakeUserState = fakeSocket.getUserState();
					fakeSocket.setUserState(null);
					try {
						var loginAllocFail = new Zeze.Builtin.GlobalCoordinatorWithRaft.Login() {
							@Override
							public void SendResult(Zeze.Net.Binary result) {
							}
						};
						loginAllocFail.Argument.setServerId(baseId + 881);
						loginAllocFail.Argument.setInstanceId(88101L);
						loginAllocFail.setSender(fakeSocket);
						procLogin.invoke(leader, loginAllocFail);
						Assertions.assertEquals(Zeze.Transaction.Procedure.RaftRetry, loginAllocFail.getResultCode(),
								"Transient DB error in allocateEpochForRaft must return RaftRetry");
					} finally {
						fakeSocket.setUserState(savedFakeUserState);
						cpField.set(coord, savedCp);
					}

					// 验证：oldEpoch 已在 inFlightRevokes 时，ProcessLoginRequest 必须返回 BindConflict 避免与后台吊销重叠竞态
					int overlapSid = baseId + 880;
					long overlapEp = coord.allocateEpochForRaft(savedTerm, overlapSid, 88001L);
					var overlapHolder = holderCtor5.newInstance(leader, overlapSid, 88001L, overlapEp, savedTerm);
					writeField(overlapHolder, "activeBootNanos", BootClock.bootTimeNanos() - TimeUnit.MINUTES.toNanos(5));
					sessions.put(overlapSid, overlapHolder);
					@SuppressWarnings("unchecked")
					var inFlight = (java.util.Set<Long>)readField(leader, "inFlightRevokes");
					inFlight.add(overlapEp);
					fakeSocket.setUserState(null);
					try {
						var loginOverlap = new Zeze.Builtin.GlobalCoordinatorWithRaft.Login() {
							@Override
							public void SendResult(Zeze.Net.Binary result) {
							}
						};
						loginOverlap.Argument.setServerId(overlapSid);
						loginOverlap.Argument.setInstanceId(88002L);
						loginOverlap.setSender(fakeSocket);
						procLogin.invoke(leader, loginOverlap);
						Assertions.assertEquals(GlobalCoordinatorConst.BindConflict, loginOverlap.getResultCode(),
								"Login replacing an epoch already in inFlightRevokes must return BindConflict");
					} finally {
						fakeSocket.setUserState(savedFakeUserState);
						inFlight.remove(overlapEp);
						sessions.remove(overlapSid, overlapHolder);
						coord.markClosedCleanlySyncForRaft(savedTerm, overlapEp);
					}

					// 验证（P0-2/P0-3/P1-3）：ep 已在 inFlightRevokes 时，ProcessNormalCloseRequest 必须在 releaseKeys 前直接拒收，
					// 不得提前放锁、不得将 SessionLease 改写为 REVOKED、不得移除 sessions（完全交由后台 D-Direct 吊销收口）
					int ncOverlapSid = baseId + 879;
					long ncOverlapEp = coord.allocateEpochForRaft(savedTerm, ncOverlapSid, 87901L);
					Assertions.assertEquals(0L, persistMethod.invoke(leader, ncOverlapSid, ncOverlapEp, 87901L, 1, savedTerm, 0L));
					var ncOverlapHolder = holderCtor5.newInstance(leader, ncOverlapSid, 87901L, ncOverlapEp, savedTerm);
					var bindInitNc = ncOverlapHolder.getClass().getDeclaredMethod("bindInitialSocket", Zeze.Net.AsyncSocket.class, int.class);
					bindInitNc.setAccessible(true);
					fakeSocket.setUserState(null);
					Assertions.assertTrue((Boolean)bindInitNc.invoke(ncOverlapHolder, fakeSocket, 0));
					sessions.put(ncOverlapSid, ncOverlapHolder);
					@SuppressWarnings("unchecked")
					var sessionLeasesTbl = (Zeze.Raft.RocksRaft.Table<Integer, Zeze.Builtin.GlobalCoordinatorWithRaft.BSessionLease>)
							readField(leader, "sessionLeases");
					inFlight.add(ncOverlapEp);
					try {
						var ncRpc = new Zeze.Builtin.GlobalCoordinatorWithRaft.NormalClose() {
							@Override
							public void SendResult(Zeze.Net.Binary result) {
							}
						};
						ncRpc.setSender(fakeSocket);
						procNormalClose.invoke(leader, ncRpc);
						Assertions.assertEquals(GlobalCoordinatorConst.SessionRevoked, ncRpc.getResultCode(),
								"NormalClose encountering inFlightRevokes must immediately return SessionRevoked before releaseKeys");
						Assertions.assertSame(ncOverlapHolder, sessions.get(ncOverlapSid),
								"Rejected NormalClose must NOT remove session while background revoke is in flight");
						Assertions.assertEquals(GlobalCoordinatorWithRaft.LEASE_STATE_ACTIVE,
								sessionLeasesTbl.selectDirty(ncOverlapSid).getState(),
								"Rejected NormalClose must NOT prematurely persist LEASE_STATE_REVOKED before DB fence succeeds");

						// 后台吊销退出后，合法未过期 NormalClose 应抢占互斥权、正常收口为 CLOSED 并归还 inFlightRevokes
						inFlight.remove(ncOverlapEp);
						var ncOkRpc = new Zeze.Builtin.GlobalCoordinatorWithRaft.NormalClose() {
							@Override
							public void SendResult(Zeze.Net.Binary result) {
							}
						};
						ncOkRpc.setSender(fakeSocket);
						procNormalClose.invoke(leader, ncOkRpc);
						Assertions.assertEquals(0L, ncOkRpc.getResultCode(),
								"Unexpired NormalClose without concurrent revoke must succeed");
						Assertions.assertNull(sessions.get(ncOverlapSid),
								"Succeeded NormalClose must remove session");
						Assertions.assertEquals(GlobalCoordinatorWithRaft.LEASE_STATE_CLOSED,
								sessionLeasesTbl.selectDirty(ncOverlapSid).getState(),
								"Succeeded NormalClose must persist LEASE_STATE_CLOSED");
						Assertions.assertFalse(inFlight.contains(ncOverlapEp),
								"Succeeded NormalClose must release inFlightRevokes claim in finally");
					} finally {
						fakeSocket.setUserState(savedFakeUserState);
						inFlight.remove(ncOverlapEp);
						sessions.remove(ncOverlapSid, ncOverlapHolder);
					}

					// 验证（R17 P0-1）：ep 已在 inFlightRevokes 时，自愿 Acquire(StateInvalid) 释放必须拒收 SessionRevoked，
					// 严禁在 DB 墓碑落盘前释放 Raft 锁表中的 Modify 锁
					int vrSid = baseId + 878;
					long vrEp = coord.allocateEpochForRaft(savedTerm, vrSid, 87801L);
					Assertions.assertEquals(0L, persistMethod.invoke(leader, vrSid, vrEp, 87801L,
							GlobalCoordinatorWithRaft.LEASE_STATE_ACTIVE, savedTerm, 0L));
					var vrHolder = holderCtor5.newInstance(leader, vrSid, 87801L, vrEp, savedTerm);
					fakeSocket.setUserState(null);
					Assertions.assertTrue((Boolean)bindInitNc.invoke(vrHolder, fakeSocket, 0));
					sessionsByEpoch.put(vrEp, vrHolder);
					sessions.put(vrSid, vrHolder);
					var vrKey = new Zeze.Net.Binary(("vr-fence-key-" + vrSid).getBytes(java.nio.charset.StandardCharsets.UTF_8));
					var procAcquire = GlobalCoordinatorWithRaft.class.getDeclaredMethod(
							"ProcessAcquireRequest", Zeze.Builtin.GlobalCoordinatorWithRaft.Acquire.class);
					procAcquire.setAccessible(true);
					try {
						// 首次授权回滚时，内存与持久化记录都必须保持未获权。
						Assertions.assertEquals(-1L, leader.getRocks().newProcedure(() -> {
							Assertions.assertEquals(0L, checkAliveMethod.invoke(vrHolder, BootClock.bootTimeNanos()));
							Assertions.assertFalse(sessionLeasesTbl.get(vrSid).isGrantPending());
							return -1L;
						}).call());
						Assertions.assertFalse(everGrantedField.getBoolean(vrHolder));
						Assertions.assertTrue(sessionLeasesTbl.selectDirty(vrSid).isGrantPending());

						var acqMod = new Zeze.Builtin.GlobalCoordinatorWithRaft.Acquire() {
							@Override
							public void SendResult(Zeze.Net.Binary result) {
							}
						};
						acqMod.Argument.setGlobalKey(vrKey);
						acqMod.Argument.setState(GlobalCoordinatorConst.StateModify);
						acqMod.setSender(fakeSocket);
						procAcquire.invoke(leader, acqMod);
						Assertions.assertEquals(0L, acqMod.getResultCode(), "Initial Acquire(Modify) must succeed");
						Assertions.assertFalse(sessionLeasesTbl.selectDirty(vrSid).isGrantPending());

						inFlight.add(vrEp);
						var acqRel = new Zeze.Builtin.GlobalCoordinatorWithRaft.Acquire() {
							@Override
							public void SendResult(Zeze.Net.Binary result) {
							}
						};
						acqRel.Argument.setGlobalKey(vrKey);
						acqRel.Argument.setState(GlobalCoordinatorConst.StateInvalid);
						acqRel.setSender(fakeSocket);
						procAcquire.invoke(leader, acqRel);
						Assertions.assertEquals(GlobalCoordinatorConst.SessionRevoked, acqRel.getResultCode(),
								"Voluntary Acquire(StateInvalid) during inFlightRevokes must return SessionRevoked");
						@SuppressWarnings("unchecked")
						var gStates = (Zeze.Raft.RocksRaft.Table<Zeze.Net.Binary, Zeze.Builtin.GlobalCoordinatorWithRaft.BCacheState>)
								readField(leader, "globalStates");
						var csAfter = gStates.selectDirty(vrKey);
						Assertions.assertNotNull(csAfter);
						Assertions.assertEquals(vrEp, csAfter.getModify(),
								"Rejected voluntary release must NOT clear cs.modify before DB fence completes");
					} finally {
						inFlight.remove(vrEp);
						fakeSocket.setUserState(savedFakeUserState);
						sessions.remove(vrSid, vrHolder);
						sessionsByEpoch.remove(vrEp, vrHolder);
						coord.markClosedCleanlySyncForRaft(savedTerm, vrEp);
					}

					// 验证（R17 P1-1）：persistSessionLeaseState 遇失配 expectedTerm 必须返回 RaftRetry，
					// 遇 expectedExistingEpoch 已被新代次替换且写 LEASE_STATE_CLOSED 必须返回 SessionRevoked（不得以空 Changes 误回 0）
					Assertions.assertEquals(Zeze.Transaction.Procedure.RaftRetry,
							persistMethod.invoke(leader, vrSid, vrEp, 87801L, GlobalCoordinatorWithRaft.LEASE_STATE_CLOSED,
									savedTerm + 999L, vrEp),
							"persistSessionLeaseState with stale expectedTerm must return RaftRetry even on empty Changes");
					Assertions.assertEquals(0L,
							persistMethod.invoke(leader, vrSid, vrEp + 1L, 87802L, GlobalCoordinatorWithRaft.LEASE_STATE_ACTIVE,
									savedTerm, 0L));
					Assertions.assertEquals((long)GlobalCoordinatorConst.SessionRevoked,
							persistMethod.invoke(leader, vrSid, vrEp, 87801L, GlobalCoordinatorWithRaft.LEASE_STATE_CLOSED,
									savedTerm, vrEp),
							"persistSessionLeaseState(CLOSED) when epoch already replaced must return SessionRevoked");

					// 验证（R17 P1-2）：checkAliveAndMarkGranted 必须校验绑定 socket 的 sessionId，防旧连接僵尸 Acquire 获锁
					var checkAlive2 = vrHolder.getClass().getDeclaredMethod("checkAliveAndMarkGranted", long.class, long.class);
					checkAlive2.setAccessible(true);
					Assertions.assertEquals((long)GlobalCoordinatorConst.BindConflict,
							checkAlive2.invoke(vrHolder, BootClock.bootTimeNanos(), fakeSocket.getSessionId() + 12345L),
							"checkAliveAndMarkGranted with mismatched sessionId must return BindConflict");
				} finally {
					writeField(leader, "leadership", savedLeadershipClosing);
					sessions.remove(closingSid, closingHolder);
				}
			}
		} finally {
			for (int i = 0; i < nodes.size(); i++) {
				if (!closed[i]) {
					try {
						nodes.get(i).close();
					} catch (Throwable ignored) {
					}
				}
			}
		}
	}
}
