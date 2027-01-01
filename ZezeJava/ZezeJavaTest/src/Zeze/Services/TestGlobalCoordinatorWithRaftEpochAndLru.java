package Zeze.Services;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import Zeze.Builtin.GlobalCoordinatorWithRaft.Acquire;
import Zeze.Builtin.GlobalCoordinatorWithRaft.BSessionLease;
import Zeze.Builtin.GlobalCoordinatorWithRaft.Login;
import Zeze.Builtin.GlobalCoordinatorWithRaft.NormalClose;
import Zeze.Builtin.GlobalCoordinatorWithRaft.ReLogin;
import Zeze.Builtin.GlobalCoordinatorWithRaft.Reduce;
import Zeze.Config;
import Zeze.Net.AsyncSocket;
import Zeze.Net.Binary;
import Zeze.Net.Connector;
import Zeze.Net.Selectors;
import Zeze.Raft.LeaderIs;
import Zeze.Raft.RaftConfig;
import Zeze.Services.HandshakeClient;
import Zeze.Transaction.Database;
import Zeze.Transaction.DatabaseMemory;
import Zeze.Transaction.DispatchMode;
import Zeze.Transaction.LeaseFence;
import Zeze.Transaction.TransactionLevel;
import Zeze.Util.LongConcurrentHashMap;
import Zeze.Util.Task;
import harness.Fast;
import harness.Regression;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import static Zeze.Services.GlobalCoordinatorConst.*;

/**
 * Raft 版 GlobalCoordinator O(1) Epoch 逻辑释放、Table LRU 容量透传、无 Session# 倒排表与死记录后台清扫专项测试。
 */
@Fast
public class TestGlobalCoordinatorWithRaftEpochAndLru {

	@BeforeAll
	public static void initPool() {
		Task.tryInitThreadPool();
		int cpu = Runtime.getRuntime().availableProcessors();
		if (Selectors.getInstance().getCount() < cpu)
			Selectors.getInstance().add(cpu - Selectors.getInstance().getCount());
	}

	private static int[] freeLocalPorts(int count) throws Exception {
		var sockets = new java.net.ServerSocket[count];
		int[] ports = new int[count];
		try {
			for (int i = 0; i < count; i++) {
				sockets[i] = new java.net.ServerSocket(0, 1, java.net.InetAddress.getLoopbackAddress());
				ports[i] = sockets[i].getLocalPort();
			}
		} finally {
			for (var s : sockets)
				if (s != null)
					s.close();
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

	private static Config isolatedMemoryDbConfig(String dbUrl) {
		var cfg = new Config();
		cfg.getDatabaseConfMap().clear();
		var db = new Config.DatabaseConf();
		db.setName("");
		db.setDatabaseType(Config.DbType.Memory);
		db.setDatabaseUrl(dbUrl);
		cfg.getDatabaseConfMap().put("", db);
		return cfg;
	}

	private static final class Cluster implements AutoCloseable {
		final int[] ports;
		final String dbUrl;
		final ArrayList<GlobalCoordinatorWithRaft> nodes = new ArrayList<>(3);

		Cluster(String tag, Path root, @Nullable Integer cacheCapacityOverride) throws Exception {
			this(tag, root, cacheCapacityOverride, false);
		}

		Cluster(String tag, Path root, @Nullable Integer cacheCapacityOverride, boolean differentDeployments)
				throws Exception {
			this.ports = freeLocalPorts(3);
			dbUrl = "mem_raft_global_epoch_" + tag + "_" + UUID.randomUUID();
			String depId = "dep_raft_epoch_" + tag + "_" + ports[0];
			String raftXml = buildRaftXml("raft_global_epoch_" + tag + "_" + ports[0], ports);
			for (int i = 0; i < 3; i++) {
				var rc = RaftConfig.loadFromString(raftXml);
				rc.setDbHome(root.resolve("node-" + i).toString());
				String nodeName = "127.0.0.1:" + ports[i];
				nodes.add(GlobalCoordinatorWithRaft.createWithOverrides(
						nodeName, rc, isolatedMemoryDbConfig(dbUrl),
						differentDeployments ? depId + "-" + i : depId, 0, 1, cacheCapacityOverride));
			}
		}

		int waitLeaderIndex() throws Exception {
			return waitLeaderIndex(-1);
		}

		int failover(int oldLeaderIdx) throws Exception {
			var rocksList = nodes.stream().map(GlobalCoordinatorWithRaft::getRocks).toList();
			long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
			while (!RaftClusterWait.converged(rocksList, oldLeaderIdx)) {
				Assertions.assertTrue(System.nanoTime() < deadline, "followers must converge before failover");
				Thread.sleep(20);
			}
			nodes.get(oldLeaderIdx).close();
			return waitLeaderIndex(oldLeaderIdx);
		}

		private int waitLeaderIndex(int closedIndex) throws Exception {
			var rebuiltField = GlobalCoordinatorWithRaft.class.getDeclaredField("sessionsRebuiltTerm");
			rebuiltField.setAccessible(true);
			long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
			while (System.nanoTime() < deadline) {
				for (int i = 0; i < nodes.size(); i++) {
					if (i == closedIndex)
						continue;
					var global = nodes.get(i);
					var raft = global.getRocks().getRaft();
					if (raft != null && raft.isWorkingLeader() && rebuiltField.getLong(global) > 0L)
						return i;
				}
				Thread.sleep(20);
			}
			Assertions.fail("3-node Raft GlobalCoordinator cluster did not elect ready leader in time");
			return -1;
		}

		@Override
		public void close() {
			for (var n : nodes) {
				try {
					n.close();
				} catch (Throwable ignored) {
				}
			}
		}
	}

	private static final class RawRaftClient extends HandshakeClient implements AutoCloseable {
		private static final AtomicLong requestIds = new AtomicLong();
		private final int port;
		private volatile boolean refuseReduce;
		private final AtomicLong reductions = new AtomicLong();
		private @Nullable AsyncSocket socket;

		RawRaftClient(String name, int port) {
			super(name, new Config());
			this.port = port;
			AddFactoryHandle(LeaderIs.TypeId_, new ProtocolFactoryHandle<>(
					LeaderIs::new, p -> 0, TransactionLevel.None, DispatchMode.Critical));
			AddFactoryHandle(Login.TypeId_, new ProtocolFactoryHandle<>(
					Login::new, null, TransactionLevel.None, DispatchMode.Direct));
			AddFactoryHandle(ReLogin.TypeId_, new ProtocolFactoryHandle<>(
					ReLogin::new, null, TransactionLevel.None, DispatchMode.Direct));
			AddFactoryHandle(Acquire.TypeId_, new ProtocolFactoryHandle<>(
					Acquire::new, null, TransactionLevel.None, DispatchMode.Direct));
			AddFactoryHandle(NormalClose.TypeId_, new ProtocolFactoryHandle<>(
					NormalClose::new, null, TransactionLevel.None, DispatchMode.Direct));
			AddFactoryHandle(Reduce.TypeId_, new ProtocolFactoryHandle<>(
					Reduce::new, this::onReduce, TransactionLevel.None, DispatchMode.Direct));
		}

		private long onReduce(Reduce rpc) {
			rpc.Result.setGlobalKey(rpc.Argument.getGlobalKey());
			reductions.incrementAndGet();
			rpc.Result.setState(refuseReduce ? StateReduceErrorFreshAcquire : rpc.Argument.getState());
			rpc.SendResult();
			return 0;
		}

		long connectAndLogin(int serverId) throws Exception {
			return connectAndLogin(serverId, serverId * 1000L + 1L, 0L);
		}

		Login connectAndTryLogin(int serverId, long instanceId, long exitedInstanceId) throws Exception {
			var connector = new Connector("127.0.0.1", port, false);
			addConnector(connector);
			start();
			socket = connector.WaitReady();
			for (int attempt = 1; attempt <= 12; attempt++) {
				var login = new Login();
				login.Argument.setServerId(serverId);
				login.Argument.setInstanceId(instanceId);
				login.Argument.setExitedInstanceId(exitedInstanceId);
				login.Argument.setGlobalCoordinatorHashIndex(0);
				login.getUnique().setRequestId(requestIds.incrementAndGet());
				login.setCreateTime(System.currentTimeMillis());
				login.setTimeout(15_000);
				Assertions.assertTrue(login.SendForWait(socket, 15_000).await(15_000));
				Assertions.assertFalse(login.isTimeout());
				if (login.getResultCode() != Zeze.Transaction.Procedure.RaftRetry)
					return login;
				Thread.sleep(200);
			}
			Assertions.fail("raft login kept returning RaftRetry");
			return new Login();
		}

		long connectAndLogin(int serverId, long instanceId, long exitedInstanceId) throws Exception {
			var login = connectAndTryLogin(serverId, instanceId, exitedInstanceId);
			Assertions.assertEquals(0L, login.getResultCode(), "raft login must succeed");
			return login.Result.getPermissionEpoch();
		}

		Acquire acquireOnce(Binary key, int state) throws Exception {
			return acquireOnce(key, state, requestIds.incrementAndGet());
		}

		Acquire acquireOnce(Binary key, int state, long requestId) throws Exception {
			return acquireOnce(key, state, "", requestId, System.currentTimeMillis());
		}

		Acquire acquireOnce(Binary key, int state, String clientId, long requestId, long createTime) throws Exception {
			Assertions.assertNotNull(socket);
			var rpc = new Acquire();
			rpc.Argument.setGlobalKey(key);
			rpc.Argument.setState(state);
			rpc.getUnique().setClientId(clientId);
			rpc.getUnique().setRequestId(requestId);
			rpc.setCreateTime(createTime);
			rpc.setTimeout(15_000);
			Assertions.assertTrue(rpc.SendForWait(socket, 15_000).await(15_000));
			Assertions.assertFalse(rpc.isTimeout());
			return rpc;
		}

		long connectAndReLogin(int serverId, long instanceId, long permissionEpoch) throws Exception {
			var connector = new Connector("127.0.0.1", port, false);
			addConnector(connector);
			start();
			socket = connector.WaitReady();
			for (int attempt = 1; attempt <= 15; attempt++) {
				var relogin = new ReLogin();
				relogin.Argument.setServerId(serverId);
				relogin.Argument.setInstanceId(instanceId);
				relogin.Argument.setPermissionEpoch(permissionEpoch);
				relogin.Argument.setGlobalCoordinatorHashIndex(0);
				relogin.getUnique().setRequestId(requestIds.incrementAndGet());
				relogin.setCreateTime(System.currentTimeMillis());
				relogin.setTimeout(15_000);
				Assertions.assertTrue(relogin.SendForWait(socket, 15_000).await(15_000));
				Assertions.assertFalse(relogin.isTimeout());
				if (relogin.getResultCode() != Zeze.Transaction.Procedure.RaftRetry)
					return relogin.getResultCode();
				Thread.sleep(200);
			}
			Assertions.fail("raft relogin kept returning RaftRetry");
			return -1L;
		}

		Acquire acquire(Binary key, int state) throws Exception {
			for (int attempt = 1; attempt <= 12; attempt++) {
				var rpc = acquireOnce(key, state);
				if (rpc.getResultCode() != Zeze.Transaction.Procedure.RaftRetry)
					return rpc;
				Thread.sleep(200);
			}
			Assertions.fail("raft acquire kept returning RaftRetry");
			return new Acquire();
		}

		long normalClose() throws Exception {
			Assertions.assertNotNull(socket);
			for (int attempt = 1; attempt <= 12; attempt++) {
				var rpc = new NormalClose();
				rpc.getUnique().setRequestId(requestIds.incrementAndGet());
				rpc.setCreateTime(System.currentTimeMillis());
				rpc.setTimeout(15_000);
				Assertions.assertTrue(rpc.SendForWait(socket, 15_000).await(15_000));
				Assertions.assertFalse(rpc.isTimeout());
				if (rpc.getResultCode() != Zeze.Transaction.Procedure.RaftRetry)
					return rpc.getResultCode();
				Thread.sleep(200);
			}
			Assertions.fail("raft normalClose kept returning RaftRetry");
			return -1L;
		}

		@Override
		public void close() throws Exception {
			stop();
		}
	}

	@Test
	@Timeout(65)
	public void failoverCannotChangeDeploymentOrReuseItsEpochs(@TempDir Path root) throws Exception {
		try (var cluster = new Cluster("identity", root, 0, true)) {
			int first = cluster.waitLeaderIndex();
			try (var client = new RawRaftClient("Deployment.A", cluster.ports[first])) {
				Assertions.assertTrue(client.connectAndLogin(33120) > 0);
				var replicas = cluster.nodes.stream().map(GlobalCoordinatorWithRaft::getRocks).toList();
				long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
				while (!RaftClusterWait.converged(replicas, first)) {
					Assertions.assertTrue(System.nanoTime() < deadline);
					Thread.sleep(20);
				}
			}
			cluster.nodes.get(first).close();
			var rejected = GlobalCoordinatorWithRaft.class.getDeclaredField("rejectedDeploymentTerm");
			rejected.setAccessible(true);
			long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
			while (true) {
				for (int i = 0; i < 3; i++) {
					if (i == first)
						continue;
					var other = cluster.nodes.get(i);
					var coord = other.getLeaseCoordinator();
					Assertions.assertEquals(0L, coord.getControlPlane().getCurrentTerm(coord.getDeploymentId(), 0));
					if (rejected.getLong(other) > 0) {
						var rebuilt = GlobalCoordinatorWithRaft.class.getDeclaredField("sessionsRebuiltTerm");
						rebuilt.setAccessible(true);
						Assertions.assertEquals(0L, rebuilt.getLong(other));
						var config = RaftConfig.loadFromString(buildRaftXml(
								"raft_global_epoch_identity_" + cluster.ports[0], cluster.ports));
						config.setDbHome(root.resolve("node-" + first).toString());
						var ex = Assertions.assertThrows(IllegalStateException.class, () ->
								GlobalCoordinatorWithRaft.createWithOverrides("127.0.0.1:" + cluster.ports[first],
										config, isolatedMemoryDbConfig(cluster.dbUrl), coord.getDeploymentId(), 0, 1));
						Assertions.assertTrue(ex.getMessage().contains("deployment mismatch"));
						return;
					}
				}
				Assertions.assertTrue(System.nanoTime() < deadline, "new leader did not reject configuration drift");
				Thread.sleep(20);
			}
		}
	}

	@Test
	public void testRejectUnversionedStorageBeforeRaftRecovery(@TempDir Path root) throws Exception {
		var ports = freeLocalPorts(3);
		var config = RaftConfig.loadFromString(buildRaftXml("storage_format", ports));
		config.setDbHome(root.toString());
		var old = java.nio.file.Files.writeString(root.resolve("snapshot.zip"), "legacy");
		var error = Assertions.assertThrows(java.io.IOException.class, () ->
				GlobalCoordinatorWithRaft.createWithOverrides("127.0.0.1:" + ports[0], config,
						isolatedMemoryDbConfig("mem_format_" + UUID.randomUUID()), "format", 0, 1, null));
		Assertions.assertTrue(error.getMessage().contains("Unversioned"));
		Assertions.assertEquals("legacy", java.nio.file.Files.readString(old));
		Assertions.assertFalse(java.nio.file.Files.exists(root.resolve("global.format")));
		var fresh = root.resolve("fresh");
		GlobalCoordinatorWithRaft.checkStorageFormat(fresh);
		GlobalCoordinatorWithRaft.checkStorageFormat(fresh);
		java.nio.file.Files.writeString(fresh.resolve("global.format"), "unknown");
		Assertions.assertThrows(java.io.IOException.class, () -> GlobalCoordinatorWithRaft.checkStorageFormat(fresh));
	}

	@Test
	@Regression
	@Timeout(90)
	public void replacementFinishesPendingFencesBeforeGrant(@TempDir Path tempDir) throws Exception {
		try (var cluster = new Cluster("pending_fence", tempDir, null)) {
			int leader = cluster.waitLeaderIndex();
			int port = cluster.ports[leader];
			var coord = cluster.nodes.get(leader).getLeaseCoordinator();
			var dep = coord.getDeploymentId();
			var conf = isolatedMemoryDbConfig(cluster.dbUrl).getDatabaseConfMap().get("");
			var db = new DatabaseMemory(null, conf);
			var key = new Binary("pending-fence");
			long oldEpoch;
			try (var first = new RawRaftClient("Fence.First", port)) {
				oldEpoch = first.connectAndLogin(14100, 14100001L, 0L);
				Assertions.assertEquals(0L, first.acquire(key, StateModify).getResultCode());
			}
			db.activateFenceSlot(dep, oldEpoch, 0);
			try (var delayed = db.beginTransaction()) {
				db.checkAndAdvanceFence(delayed, dep, oldEpoch, 0, 1L);
				// 同一控制库上中断一次吊销，保留 pending，目标业务库的旧槽位仍为 ACTIVE。
				var unavailable = new Database(null, conf) {
					@Override
					public boolean supportsLeaseFence() {
						return true;
					}

					@Override
					public void revokeFenceEpoch(String id, long epoch, int slots) {
						throw new IllegalStateException("fence database offline");
					}

					@Override
					public Table openTable(String name, int id) {
						throw new UnsupportedOperationException();
					}

					@Override
					public Transaction beginTransaction() {
						throw new UnsupportedOperationException();
					}
				};
				var interrupted = new DatabaseLeaseControlPlane(db, List.of(unavailable, db));
				long term = interrupted.getCurrentTerm(dep, 0);
				var error = Assertions.assertThrows(IllegalStateException.class, () ->
						interrupted.markLeaseRevokedAndFence(dep, 0, term, oldEpoch, coord.getFenceSlotCount(), false));
				Assertions.assertEquals("fence database offline", error.getMessage());
				Assertions.assertTrue(coord.getControlPlane().isEpochRevoked(dep, oldEpoch));
				try (var next = new RawRaftClient("Fence.Next", port)) {
					long newEpoch = next.connectAndLogin(14100, 14100003L, 14100002L);
					Assertions.assertTrue(newEpoch > oldEpoch);
					Assertions.assertEquals(0L, next.acquire(key, StateModify).getResultCode());
					db.activateFenceSlot(dep, newEpoch, 0);
					try (var current = db.beginTransaction()) {
						db.checkAndAdvanceFence(current, dep, newEpoch, 0, 1L);
						current.commit();
					}
					Assertions.assertThrows(LeaseFence.FenceRejectedException.class, delayed::commit);
				}
			} finally {
				db.close();
			}
		}
	}

	@Test
	@Timeout(90)
	public void testDelayedReleaseCannotUndoLaterGrant(@TempDir Path tempDir) throws Exception {
		try (var cluster = new Cluster("late_release", tempDir, null)) {
			int port = cluster.ports[cluster.waitLeaderIndex()];
			try (var a = new RawRaftClient("LateRelease.A", port);
				 var b = new RawRaftClient("LateRelease.B", port)) {
				a.refuseReduce = true;
				a.connectAndLogin(31001);
				b.connectAndLogin(31002);
				for (int initial : new int[]{StateModify, StateShare}) {
					for (int next : new int[]{StateModify, StateShare}) {
						var key = new Binary(new byte[]{(byte)initial, (byte)next});
						Assertions.assertEquals(0L, a.acquire(key, initial).getResultCode());
						// 先分配释放请求号，模拟超时后重新申请先到，旧释放随后才到达。
						long delayed = RawRaftClient.requestIds.incrementAndGet();
						var granted = a.acquire(key, next);
						int expected = initial == StateModify ? StateModify : next;
						Assertions.assertEquals(expected, granted.Result.getState());
						var stale = a.acquireOnce(key, StateInvalid, delayed);
						Assertions.assertEquals(0L, stale.getResultCode());
						Assertions.assertEquals(expected, stale.Result.getState());
						Assertions.assertEquals(StateInvalid, b.acquire(key, StateModify).Result.getState());
						Assertions.assertEquals(StateInvalid, a.acquire(key, StateInvalid).Result.getState());
						Assertions.assertEquals(0L, b.acquire(key, StateModify).getResultCode());
					}
				}
				Assertions.assertEquals(4L, a.reductions.get());
			}
		}
	}

	@Test
	@Timeout(90)
	public void testDelayedEpochCleanupPreservesLiveHolders(@TempDir Path tempDir) throws Exception {
		try (var cluster = new Cluster("late_cleanup", tempDir, null)) {
			int leader = cluster.waitLeaderIndex();
			var global = cluster.nodes.get(leader);
			int port = cluster.ports[leader];
			try (var a = new RawRaftClient("LateCleanup.A", port);
				 var b = new RawRaftClient("LateCleanup.B", port)) {
				a.refuseReduce = true;
				a.connectAndLogin(31001);
				b.connectAndLogin(31002);
				var write = new Binary(new byte[]{1});
				var read = new Binary(new byte[]{2});
				Assertions.assertEquals(0L, a.acquire(write, StateModify).getResultCode());
				Assertions.assertEquals(0L, a.acquire(read, StateShare).getResultCode());

				// 模拟旧任务在 serverId 循环结束后暂停，到新任期已授权才恢复尾扫。
				long term = global.getRocks().getRaft().getLogSequence().getTerm();
				global.sessionScanLock.lock();
				try {
					global.removeOlderEpochs(term - 1);
					Assertions.assertEquals(0L, global.triggerDeadKeySweepNowForTest());
					for (var key : new Binary[]{write, read}) {
						var denied = b.acquire(key, StateModify);
						Assertions.assertNotEquals(0L, denied.getResultCode());
						Assertions.assertEquals(StateInvalid, denied.Result.getState());
					}
					Assertions.assertEquals(2L, a.reductions.get());
				} finally {
					global.sessionScanLock.unlock();
				}
			}
		}
	}

	@Test
	@Timeout(90)
	public void testLruCapacityNoSessionTableO1NormalCloseAndSweep(@TempDir Path tempDir) throws Exception {
		try (var cluster = new Cluster("lru_sweep", tempDir, null)) {
			int leaderIdx = cluster.waitLeaderIndex();
			var global = cluster.nodes.get(leaderIdx);
			int leaderPort = cluster.ports[leaderIdx];

			// 1. 验证 Global 表 LRU 容量默认从 GlobalConfig.cacheCapacity 读取，且 setCacheCapacity 实时同步并在 Raft 提交后不被覆写
			var globalTable = global.getGlobalStatesForTest();
			var lru = Objects.requireNonNull(globalTable.getLruCache());
			Assertions.assertEquals(new GlobalConfig().cacheCapacity, globalTable.getCacheCapacity());
			Assertions.assertEquals(new GlobalConfig().cacheCapacity, lru.getCapacity());
			global.setCacheCapacity(512);
			Assertions.assertEquals(512, globalTable.getCacheCapacity());
			Assertions.assertEquals(512, lru.getCapacity());

			// 2. A 获取 50 个 key 的 Modify；确认不创建任何 Session# 倒排表，且提交后容量仍保持 512（防 R-P1-2 覆写）
			try (var clientA = new RawRaftClient("RaftEpoch.A", leaderPort);
				 var clientB = new RawRaftClient("RaftEpoch.B", leaderPort)) {
				long epochA = clientA.connectAndLogin(31001);
				long epochB = clientB.connectAndLogin(31002);
				Assertions.assertTrue(epochA > 0L && epochB > epochA);

				int keyCount = 50;
				for (int i = 0; i < keyCount; i++) {
					var k = new Binary(("raft-k-" + i).getBytes(StandardCharsets.UTF_8));
					Assertions.assertEquals(0L, clientA.acquire(k, StateModify).getResultCode());
				}
				Assertions.assertEquals(512, globalTable.getCacheCapacity(),
						"Raft commit (Changes.encode/openTable) must NOT overwrite setCacheCapacity");
				Assertions.assertEquals(512, lru.getCapacity());
				var storage = Objects.requireNonNull(global.getRocks().getStorage());
				for (String tblName : storage.getTableMap().keySet()) {
					Assertions.assertFalse(tblName.startsWith("Session#"),
							"Raft GlobalCoordinator must no longer create per-server Session# table: " + tblName);
				}

				// 3. A NormalClose：O(1) 逻辑释放
				Assertions.assertEquals(0L, clientA.normalClose(), "NormalClose must succeed in O(1)");

				// B 立刻拿走 key-0 的 Modify（无需 Reduce）
				var keepKey = new Binary("raft-k-0".getBytes(StandardCharsets.UTF_8));
				var acqB = clientB.acquire(keepKey, StateModify);
				Assertions.assertEquals(0L, acqB.getResultCode());
				Assertions.assertEquals(StateModify, acqB.Result.getState());

				// 4. 触发死记录后台清扫：其余 49 条死记录被回收，B 持有的 keepKey 完好保留
				long swept = global.triggerDeadKeySweepNowForTest();
				Assertions.assertEquals(keyCount - 1, swept, "all 49 dead keys owned by closed A must be swept");
				var liveState = globalTable.selectDirty(keepKey);
				Assertions.assertNotNull(liveState, "active key owned by B must NOT be swept");
				Assertions.assertEquals(epochB, liveState.getModify());
				var deadState = globalTable.selectDirty(new Binary("raft-k-1".getBytes(StandardCharsets.UTF_8)));
				Assertions.assertNull(deadState, "swept dead key must be removed from RocksDB");
			}
		}
	}

	@Test
	@Timeout(90)
	public void testRevokingEpochBlocksAcquireUntilRevokedO1Release(@TempDir Path tempDir) throws Exception {
		try (var cluster = new Cluster("revoking", tempDir, 1024)) {
			int leaderIdx = cluster.waitLeaderIndex();
			var global = cluster.nodes.get(leaderIdx);
			int leaderPort = cluster.ports[leaderIdx];
			Assertions.assertEquals(1024, global.getGlobalStatesForTest().getCacheCapacity());

			try (var clientA = new RawRaftClient("RaftRevoke.A", leaderPort);
				 var clientB = new RawRaftClient("RaftRevoke.B", leaderPort)) {
				long epochA = clientA.connectAndLogin(32001);
				clientB.connectAndLogin(32002);

				var key = new Binary("raft-revoking-key".getBytes(StandardCharsets.UTF_8));
				Assertions.assertEquals(0L, clientA.acquire(key, StateModify).getResultCode());

				var sessionsByEpochField = GlobalCoordinatorWithRaft.class.getDeclaredField("sessionsByEpoch");
				sessionsByEpochField.setAccessible(true);
				@SuppressWarnings("unchecked")
				var sessionsByEpoch = (LongConcurrentHashMap<Object>)sessionsByEpochField.get(global);
				var holderA = Objects.requireNonNull(sessionsByEpoch.get(epochA));

				var leaseStateField = holderA.getClass().getDeclaredField("leaseState");
				leaseStateField.setAccessible(true);
				@SuppressWarnings({"unchecked", "rawtypes"})
				var revokingEnum = Enum.valueOf((Class<Enum>)leaseStateField.getType(), "REVOKING");
				@SuppressWarnings({"unchecked", "rawtypes"})
				var revokedEnum = Enum.valueOf((Class<Enum>)leaseStateField.getType(), "REVOKED");

				// 模拟 A 进入 REVOKING（墓碑尚未落库/未提交 SessionLease=REVOKED），仍保留在 sessionsByEpoch 中
				leaseStateField.set(holderA, revokingEnum);
				var blocked = clientB.acquire(key, StateModify);
				Assertions.assertEquals(AcquireModifyFailed, blocked.getResultCode(),
						"REVOKING epoch must stay fail-closed and block B");

				// 模拟墓碑落库且 SessionLease=REVOKED 提交完成：O(1) 置 REVOKED 并从 sessionsByEpoch 注销
				leaseStateField.set(holderA, revokedEnum);
				sessionsByEpoch.remove(epochA, holderA);

				var granted = clientB.acquire(key, StateModify);
				Assertions.assertEquals(0L, granted.getResultCode(),
						"Once REVOKED and unregistered from sessionsByEpoch, B must acquire in O(1)");
				Assertions.assertEquals(StateModify, granted.Result.getState());
			}
		}
	}

	@Test
	@Timeout(90)
	public void testAdversarialRebuildFailureZombieReplacementZeroCapSweepAndMissingRelease(@TempDir Path tempDir) throws Exception {
		try (var cluster = new Cluster("adversarial_raft", tempDir, 0)) {
			int leaderIdx = cluster.waitLeaderIndex();
			var global = cluster.nodes.get(leaderIdx);
			int leaderPort = cluster.ports[leaderIdx];
			var globalTable = global.getGlobalStatesForTest();
			Assertions.assertEquals(0, globalTable.getCacheCapacity());

			// 1. 防 R-P0-2：rebuildSessionsFromStorage 在 storage==null 失败时必须返回 false 且不得推进 sessionsRebuiltTerm
			var rebuiltTermField = GlobalCoordinatorWithRaft.class.getDeclaredField("sessionsRebuiltTerm");
			rebuiltTermField.setAccessible(true);
			var activeTermField = GlobalCoordinatorWithRaft.class.getDeclaredField("activeLeaderTerm");
			activeTermField.setAccessible(true);
			var rebuildMethod = GlobalCoordinatorWithRaft.class.getDeclaredMethod("rebuildSessionsFromStorage", long.class);
			rebuildMethod.setAccessible(true);
			var storageField = Zeze.Raft.RocksRaft.Rocks.class.getDeclaredField("storage");
			storageField.setAccessible(true);

			long liveTerm = activeTermField.getLong(global);
			long savedRebuilt = rebuiltTermField.getLong(global);
			Object savedStorage = storageField.get(global.getRocks());
			try {
				rebuiltTermField.setLong(global, 0L);
				storageField.set(global.getRocks(), null);
				Assertions.assertEquals(Boolean.FALSE, rebuildMethod.invoke(global, liveTerm),
						"rebuildSessionsFromStorage must return false when storage is null");
				Assertions.assertEquals(0L, rebuiltTermField.getLong(global),
						"failed rebuild must NOT advance sessionsRebuiltTerm");
			} finally {
				storageField.set(global.getRocks(), savedStorage);
				rebuiltTermField.setLong(global, savedRebuilt);
			}
			Assertions.assertEquals(Boolean.TRUE, rebuildMethod.invoke(global, liveTerm),
					"healthy rebuild must return true");

			// 2. 防 R-P0-3：僵尸 REVOKING 句柄（已从 sessions 移除、仍在 sessionsByEpoch、SessionLease 仍 ACTIVE）
			//    被新 Login 经 storedLease 分支顶替后，必须被彻底注销，绝不可永久死锁其锁键！
			try (var clientA = new RawRaftClient("AdvZombie.A1", leaderPort);
				 var clientA2 = new RawRaftClient("AdvZombie.A2", leaderPort);
				 var clientB = new RawRaftClient("AdvZombie.B", leaderPort)) {
				long inst1 = 33001001L;
				long inst2 = 33001002L;
				long epochA1 = clientA.connectAndLogin(33001, inst1, 0L);
				var zombieKey = new Binary("raft-zombie-revoking-key".getBytes(StandardCharsets.UTF_8));
				Assertions.assertEquals(0L, clientA.acquire(zombieKey, StateModify).getResultCode());

				var sessionsField = GlobalCoordinatorWithRaft.class.getDeclaredField("sessions");
				sessionsField.setAccessible(true);
				var sessionsByEpochField = GlobalCoordinatorWithRaft.class.getDeclaredField("sessionsByEpoch");
				sessionsByEpochField.setAccessible(true);
				@SuppressWarnings("unchecked")
				var sessions = (LongConcurrentHashMap<Object>)sessionsField.get(global);
				@SuppressWarnings("unchecked")
				var sessionsByEpoch = (LongConcurrentHashMap<Object>)sessionsByEpochField.get(global);
				var holderA1 = Objects.requireNonNull(sessions.get(33001));
				var leaseStateField = holderA1.getClass().getDeclaredField("leaseState");
				leaseStateField.setAccessible(true);
				@SuppressWarnings({"unchecked", "rawtypes"})
				var revokingEnum = Enum.valueOf((Class<Enum>)leaseStateField.getType(), "REVOKING");
				leaseStateField.set(holderA1, revokingEnum);
				sessions.remove(33001, holderA1);
				// 此时 sessions.get(33001)==null，但 sessionsByEpoch.get(epochA1)==holderA1(REVOKING)

				// 同服新实例带 exitedInstanceId 顶替登录，走 storedLease 分支
				long epochA2 = clientA2.connectAndLogin(33001, inst2, inst1);
				Assertions.assertTrue(epochA2 > epochA1);
				Assertions.assertNull(sessionsByEpoch.get(epochA1),
						"zombie REVOKING holder in sessionsByEpoch must be unregistered upon storedLease replacement");

				// 第三方 B 立刻可获取 zombieKey（绝不永久死锁）
				clientB.connectAndLogin(33002);
				var acqB = clientB.acquire(zombieKey, StateModify);
				Assertions.assertEquals(0L, acqB.getResultCode(),
						"replaced zombie epoch's key must be immediately acquirable by B");
				Assertions.assertEquals(StateModify, acqB.Result.getState());

				// 3. 防 R-P1-1 分页清扫 + 无上限模式空 Record 壳回收 + R-P2-2 不存在 key 自愿释放免 Raft 写
				int pagedKeys = 280; // 超过单页 256，验证分页游标续扫
				for (int i = 0; i < pagedKeys; i++) {
					var k = new Binary(("raft-paged-" + i).getBytes(StandardCharsets.UTF_8));
					Assertions.assertEquals(0L, clientA2.acquire(k, StateModify).getResultCode());
				}
				Assertions.assertEquals(0L, clientA2.normalClose());
				long swept = global.triggerDeadKeySweepNowForTest();
				Assertions.assertTrue(swept >= pagedKeys,
						"paged sweep must reclaim all " + pagedKeys + " dead keys across pages, got " + swept);
				var lru = Objects.requireNonNull(globalTable.getLruCache());
				Assertions.assertNull(lru.get(new Binary("raft-paged-0".getBytes(StandardCharsets.UTF_8)), false),
						"zero-capacity mode sweep must also evict empty Record shells from lruCache");

				// 对不存在 key 发起自愿释放（StateInvalid）必须直接成功且不写入空记录
				var missingKey = new Binary("raft-never-existed-key".getBytes(StandardCharsets.UTF_8));
				var relMissing = clientB.acquire(missingKey, StateInvalid);
				Assertions.assertEquals(0L, relMissing.getResultCode());
				Assertions.assertNull(globalTable.selectDirty(missingKey));
			}
		}
	}

	@Test
	@Timeout(90)
	public void testInFlightRevokeBlocksGrantAndReplacedGrantedEpochIsRevoked(@TempDir Path tempDir) throws Exception {
		try (var cluster = new Cluster("inflight_revoke", tempDir, 512)) {
			int leaderIdx = cluster.waitLeaderIndex();
			var global = cluster.nodes.get(leaderIdx);
			int leaderPort = cluster.ports[leaderIdx];

			try (var clientA = new RawRaftClient("InFlight.A1", leaderPort);
				 var clientA2 = new RawRaftClient("InFlight.A2", leaderPort)) {
				long inst1 = 34001001L;
				long inst2 = 34001002L;
				long epochA1 = clientA.connectAndLogin(34001, inst1, 0L);

				var sessionsByEpochField = GlobalCoordinatorWithRaft.class.getDeclaredField("sessionsByEpoch");
				sessionsByEpochField.setAccessible(true);
				var inFlightField = GlobalCoordinatorWithRaft.class.getDeclaredField("inFlightRevokes");
				inFlightField.setAccessible(true);
				@SuppressWarnings("unchecked")
				var sessionsByEpoch = (LongConcurrentHashMap<Object>)sessionsByEpochField.get(global);
				@SuppressWarnings("unchecked")
				var inFlightRevokes = (java.util.Set<Long>)inFlightField.get(global);
				var holderA1 = Objects.requireNonNull(sessionsByEpoch.get(epochA1));
				var everGrantedField = holderA1.getClass().getDeclaredField("everGranted");
				everGrantedField.setAccessible(true);
				Assertions.assertFalse(everGrantedField.getBoolean(holderA1), "fresh session must have everGranted=false");

				// 1. 模拟 Login 在 old.lock() 内原子登记 inFlightRevokes 后，并发 Acquire 必须被拒且不得置位 everGranted
				inFlightRevokes.add(epochA1);
				try {
					var blocked = clientA.acquire(new Binary("raft-inflight-blocked".getBytes(StandardCharsets.UTF_8)), StateModify);
					Assertions.assertEquals(SessionRevoked, blocked.getResultCode(),
							"inFlightRevokes must block concurrent Acquire with SessionRevoked");
					Assertions.assertFalse(everGrantedField.getBoolean(holderA1),
							"rejected Acquire while inFlightRevokes is set must NOT set everGranted");
				} finally {
					inFlightRevokes.remove(epochA1);
				}

				// 2. 正常获取 Modify 后，everGranted 置 true；先验证无死亡证明的并发 Login 拒绝对健康 GS 零误伤
				var grantedKey = new Binary("raft-inflight-granted".getBytes(StandardCharsets.UTF_8));
				Assertions.assertEquals(0L, clientA.acquire(grantedKey, StateModify).getResultCode());
				Assertions.assertTrue(everGrantedField.getBoolean(holderA1));

				try (var intruder = new RawRaftClient("InFlight.Intruder", leaderPort)) {
					// same instanceId 但 everGranted==true，无 deathProof
					var rejected = intruder.connectAndTryLogin(34001, inst1, 0L);
					Assertions.assertEquals(LoginBindSocketFail, rejected.getResultCode(),
							"same-instance Login after everGranted without exitedInstanceId must fail with LoginBindSocketFail");
					Assertions.assertFalse(inFlightRevokes.contains(epochA1),
							"rejected Login must NOT leave epochA1 in inFlightRevokes");
					// 健康 clientA 仍可正常继续 Acquire，不被误杀
					Assertions.assertEquals(0L, clientA.acquire(
							new Binary("raft-still-healthy".getBytes(StandardCharsets.UTF_8)), StateModify).getResultCode());
				}

				// 3. 带正确 exitedInstanceId 的同服新实例顶替登录必须向控制面落墓碑
				long epochA2 = clientA2.connectAndLogin(34001, inst2, inst1);
				Assertions.assertTrue(epochA2 > epochA1);
				Assertions.assertTrue(global.getLeaseCoordinator().isEpochRevoked(epochA1),
						"replaced granted epoch MUST be revoked in leaseCoordinator control plane");
			}
		}
	}

	@Test
	@Timeout(90)
	public void testRebuildDoesNotAdvanceWhileUnrepresentedInFlightRevokeAndZeroCapVoluntaryRelease(@TempDir Path tempDir) throws Exception {
		try (var cluster = new Cluster("rebuild_inflight_zerocap", tempDir, 0)) {
			int leaderIdx = cluster.waitLeaderIndex();
			var global = cluster.nodes.get(leaderIdx);
			int leaderPort = cluster.ports[leaderIdx];
			var globalTable = global.getGlobalStatesForTest();
			Assertions.assertEquals(0, globalTable.getCacheCapacity());

			try (var clientA = new RawRaftClient("RebuildInf.A", leaderPort);
				 var clientB = new RawRaftClient("RebuildInf.B", leaderPort)) {
				long epochA = clientA.connectAndLogin(35001);
				clientB.connectAndLogin(35002);

				var key = new Binary("raft-inflight-rebuild-key".getBytes(StandardCharsets.UTF_8));
				Assertions.assertEquals(0L, clientA.acquire(key, StateModify).getResultCode());

				// 1. 验证 cacheCapacity == 0 时自愿释放（StateInvalid）立即清理空 Record 壳
				var volKey = new Binary("raft-zerocap-voluntary-release".getBytes(StandardCharsets.UTF_8));
				Assertions.assertEquals(0L, clientA.acquire(volKey, StateModify).getResultCode());
				Assertions.assertEquals(0L, clientA.acquire(volKey, StateInvalid).getResultCode());
				var lru = Objects.requireNonNull(globalTable.getLruCache());
				Assertions.assertNull(lru.get(volKey, false),
						"voluntaryRelease in zero-capacity mode must evict empty Record shell immediately");

				var nodes = cluster.nodes.stream().map(GlobalCoordinatorWithRaft::getRocks).toList();
				long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
				while (!RaftClusterWait.converged(nodes, leaderIdx)) {
					Assertions.assertTrue(System.nanoTime() < deadline, "followers must apply the release");
					Thread.sleep(20);
				}
				for (var node : cluster.nodes)
					Assertions.assertNull(Objects.requireNonNull(node.getGlobalStatesForTest().getLruCache()).get(volKey, false));

				// 2. 模拟切主后旧任期 revoke 仍在 inFlightRevokes 且 sessions/sessionsByEpoch 已清空：
				//    rebuildSessionsFromStorage 绝不可返回 true 推进 sessionsRebuiltTerm！
				var sessionsField = GlobalCoordinatorWithRaft.class.getDeclaredField("sessions");
				sessionsField.setAccessible(true);
				var sessionsByEpochField = GlobalCoordinatorWithRaft.class.getDeclaredField("sessionsByEpoch");
				sessionsByEpochField.setAccessible(true);
				var inFlightField = GlobalCoordinatorWithRaft.class.getDeclaredField("inFlightRevokes");
				inFlightField.setAccessible(true);
				var activeTermField = GlobalCoordinatorWithRaft.class.getDeclaredField("activeLeaderTerm");
				activeTermField.setAccessible(true);
				var rebuiltTermField = GlobalCoordinatorWithRaft.class.getDeclaredField("sessionsRebuiltTerm");
				rebuiltTermField.setAccessible(true);
				var rebuildMethod = GlobalCoordinatorWithRaft.class.getDeclaredMethod("rebuildSessionsFromStorage", long.class, boolean.class);
				rebuildMethod.setAccessible(true);
				var slotLockMethod = GlobalCoordinatorWithRaft.class.getDeclaredMethod("serverSlotLock", int.class);
				slotLockMethod.setAccessible(true);

				@SuppressWarnings("unchecked")
				var sessions = (LongConcurrentHashMap<Object>)sessionsField.get(global);
				@SuppressWarnings("unchecked")
				var sessionsByEpoch = (LongConcurrentHashMap<Object>)sessionsByEpochField.get(global);
				@SuppressWarnings("unchecked")
				var inFlightRevokes = (java.util.Set<Long>)inFlightField.get(global);
				long liveTerm = activeTermField.getLong(global);
				var savedHolderA = Objects.requireNonNull(sessions.get(35001));

				// 2a. 验证非阻塞守护模式在 serverSlotLock 被占时不阻塞、且返回 false 不提前放行门禁
				var slotLock = (java.util.concurrent.locks.ReentrantLock)slotLockMethod.invoke(global, 35001);
				var lockHeld = new java.util.concurrent.CountDownLatch(1);
				var releaseLock = new java.util.concurrent.CountDownLatch(1);
				var locker = new Thread(() -> {
					slotLock.lock();
					try {
						lockHeld.countDown();
						releaseLock.await(5, TimeUnit.SECONDS);
					} catch (InterruptedException ignored) {
					} finally {
						slotLock.unlock();
					}
				}, "hold-server-slot-lock");
				locker.start();
				try {
					Assertions.assertTrue(lockHeld.await(5, TimeUnit.SECONDS));
					long t0 = System.nanoTime();
					Assertions.assertEquals(Boolean.FALSE, rebuildMethod.invoke(global, liveTerm, true),
							"non-blocking daemon rebuild must return false when a serverSlotLock is contended");
					Assertions.assertTrue(System.nanoTime() - t0 < TimeUnit.SECONDS.toNanos(1),
							"non-blocking daemon rebuild must NOT block on contended serverSlotLock");
				} finally {
					releaseLock.countDown();
					locker.join(5_000);
				}

				// 2b. 模拟旧任期 revoke 仍在 inFlightRevokes 而新任期 sessions/sessionsByEpoch 尚未恢复 epochA
				sessions.remove(35001, savedHolderA);
				sessionsByEpoch.remove(epochA, savedHolderA);
				rebuiltTermField.setLong(global, 0L);
				inFlightRevokes.add(epochA);
				try {
					Assertions.assertEquals(Boolean.FALSE, rebuildMethod.invoke(global, liveTerm, false),
							"rebuild MUST return false when an active SessionLease epoch is in inFlightRevokes and absent from sessionsByEpoch");
					Assertions.assertEquals(0L, rebuiltTermField.getLong(global));
					// 门禁未就绪期间 B 请求 Modify 必须返回 RaftRetry，绝不可误判 epochA 已释放而脑裂放权！
					var blockedB = clientB.acquireOnce(key, StateModify);
					Assertions.assertEquals(Zeze.Transaction.Procedure.RaftRetry, blockedB.getResultCode(),
							"B must receive RaftRetry while sessionsRebuiltTerm is gated by unrepresented inFlightRevoke");
				} finally {
					inFlightRevokes.remove(epochA);
				}

				// 2c. 旧任期 revoke 失败退出移除 inFlightRevokes 后，再次 rebuild 必须恢复 epochA 到 sessionsByEpoch
				Assertions.assertEquals(Boolean.TRUE, rebuildMethod.invoke(global, liveTerm, false));
				rebuiltTermField.setLong(global, liveTerm);
				Assertions.assertNotNull(sessionsByEpoch.get(epochA),
						"epochA must be restored into sessionsByEpoch once stale inFlightRevoke clears");
			}
		}
	}

	@Test
	@Timeout(90)
	public void testCloseOverlappingSweepPreservesRetireSignal(@TempDir Path tempDir) throws Exception {
		try (var cluster = new Cluster("close_sweep_overlap", tempDir, null)) {
			int leaderIdx = cluster.waitLeaderIndex();
			var global = cluster.nodes.get(leaderIdx);
			int port = cluster.ports[leaderIdx];

			var sessionsByEpochField = GlobalCoordinatorWithRaft.class.getDeclaredField("sessionsByEpoch");
			sessionsByEpochField.setAccessible(true);
			var inFlightField = GlobalCoordinatorWithRaft.class.getDeclaredField("inFlightCloses");
			inFlightField.setAccessible(true);
			var retiredField = GlobalCoordinatorWithRaft.class.getDeclaredField("retiredEpochCount");
			retiredField.setAccessible(true);
			var lastSweptField = GlobalCoordinatorWithRaft.class.getDeclaredField("lastSweptRetiredCount");
			lastSweptField.setAccessible(true);
			var dbOpLockField = GlobalLeaseCoordinator.class.getDeclaredField("dbOpLock");
			dbOpLockField.setAccessible(true);

			@SuppressWarnings("unchecked")
			var sessionsByEpoch = (LongConcurrentHashMap<Object>)sessionsByEpochField.get(global);
			@SuppressWarnings("unchecked")
			var inFlightRevokes = (java.util.Set<Long>)inFlightField.get(global);
			var retiredCount = (AtomicLong)retiredField.get(global);
			var lastSweptCount = (AtomicLong)lastSweptField.get(global);
			var dbOpLock = (java.util.concurrent.locks.ReentrantReadWriteLock)dbOpLockField.get(global.getLeaseCoordinator());

			try (var a = new RawRaftClient("CloseSweep.A", port)) {
				long epochA = a.connectAndLogin(36001);
				var key = new Binary("close-sweep-key".getBytes(StandardCharsets.UTF_8));
				Assertions.assertEquals(0L, a.acquire(key, StateModify).getResultCode());

				// 占住控制面 dbOpLock 写锁，使 NormalClose 在提交 LEASE_STATE_CLOSED 并移出 sessionsByEpoch 后
				// 仍停留在 inFlightRevokes 保护窗口内
				var lockHeld = new java.util.concurrent.CountDownLatch(1);
				var releaseDbLock = new java.util.concurrent.CountDownLatch(1);
				var blocker = new Thread(() -> {
					dbOpLock.writeLock().lock();
					try {
						lockHeld.countDown();
						releaseDbLock.await(15, TimeUnit.SECONDS);
					} catch (InterruptedException ignored) {
					} finally {
						dbOpLock.writeLock().unlock();
					}
				}, "hold-global-coord-dbOpLock");
				blocker.start();
				try {
					Assertions.assertTrue(lockHeld.await(5, TimeUnit.SECONDS));

					var closeRc = new AtomicLong(-999L);
					var closer = new Thread(() -> {
						try {
							closeRc.set(a.normalClose());
						} catch (Throwable ex) {
							closeRc.set(-1L);
						}
					}, "normal-close-runner");
					closer.start();

					// 等待 NormalClose 已把 epochA 移出 sessionsByEpoch 且仍保留在 inFlightRevokes
					long waitDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
					while ((sessionsByEpoch.get(epochA) != null || !inFlightRevokes.contains(epochA))
							&& System.nanoTime() < waitDeadline) {
						Thread.sleep(10);
					}
					Assertions.assertNull(sessionsByEpoch.get(epochA), "epochA should be removed from sessionsByEpoch");
					Assertions.assertTrue(inFlightRevokes.contains(epochA), "epochA should still be protected by inFlightRevokes");

					// 在关闭重叠窗口内触发清扫：应保守跳过仍在 inFlightRevokes 的死记录
					Assertions.assertEquals(0L, global.triggerDeadKeySweepNowForTest(),
							"sweep must preserve key while epochA is in inFlightRevokes");
					Assertions.assertNotNull(global.getGlobalStatesForTest().selectDirty(key));

					// 放行 dbOpLock，等待 NormalClose 完整结束并移除 inFlightRevokes
					releaseDbLock.countDown();
					closer.join(10_000);
					Assertions.assertEquals(0L, closeRc.get(), "normalClose must succeed");
					Assertions.assertFalse(inFlightRevokes.contains(epochA));

					// 关闭完成后，retiredEpochCount - lastSweptRetiredCount 必须仍 > 0，确保无新事件也能自行收敛
					long delta = retiredCount.get() - lastSweptCount.get();
					Assertions.assertTrue(delta > 0L,
							"retire signal must not be consumed before inFlightRevokes clears, delta=" + delta);
					Assertions.assertEquals(1L, global.triggerDeadKeySweepNowForTest(),
							"subsequent sweep must reclaim the closed session's dead key");
					Assertions.assertNull(global.getGlobalStatesForTest().selectDirty(key));
				} finally {
					releaseDbLock.countDown();
					blocker.join(5_000);
				}
			}
		}
	}

	@Test
	@Timeout(90)
	public void testResentAcquireAfterReleaseDoesNotReduceCurrentOwner(@TempDir Path tempDir) throws Exception {
		try (var cluster = new Cluster("resent_acquire", tempDir, null)) {
			int leaderIdx = cluster.waitLeaderIndex();
			var global = cluster.nodes.get(leaderIdx);
			int port = cluster.ports[leaderIdx];

			try (var a = new RawRaftClient("ResentAcq.A", port);
				 var b = new RawRaftClient("ResentAcq.B", port)) {
				long epochA = a.connectAndLogin(36101);
				long epochB = b.connectAndLogin(36102);

				// 1. Modify：A 获权并释放 -> B 获权 -> 重发原 A Modify 请求（同 clientId/requestId/createTime）
				var keyMod = new Binary("resent-modify-key".getBytes(StandardCharsets.UTF_8));
				long reqModId = RawRaftClient.requestIds.incrementAndGet();
				long reqModTime = System.currentTimeMillis();
				var firstMod = a.acquireOnce(keyMod, StateModify, "36101", reqModId, reqModTime);
				Assertions.assertEquals(0L, firstMod.getResultCode());
				Assertions.assertEquals(StateModify, firstMod.Result.getState());

				long relId = RawRaftClient.requestIds.incrementAndGet();
				long relTime = System.currentTimeMillis();
				var rel = a.acquireOnce(keyMod, StateInvalid, "36101", relId, relTime);
				Assertions.assertEquals(0L, rel.getResultCode());
				Assertions.assertEquals(StateInvalid, rel.Result.getState());

				var bMod = b.acquire(keyMod, StateModify);
				Assertions.assertEquals(0L, bMod.getResultCode());
				Assertions.assertEquals(StateModify, bMod.Result.getState());
				Assertions.assertEquals(epochB, Objects.requireNonNull(global.getGlobalStatesForTest().selectDirty(keyMod)).getModify());

				long reducesBefore = b.reductions.get();
				var resentMod = a.acquireOnce(keyMod, StateModify, "36101", reqModId, reqModTime);
				Assertions.assertEquals(AcquireModifyFailed, resentMod.getResultCode(),
						"resent already-applied Modify must be rejected with AcquireModifyFailed");
				Assertions.assertEquals(StateInvalid, resentMod.Result.getState());
				Assertions.assertEquals(reducesBefore, b.reductions.get(),
						"resent Modify must NOT trigger any Reduce on current owner B");
				Assertions.assertEquals(epochB, Objects.requireNonNull(global.getGlobalStatesForTest().selectDirty(keyMod)).getModify(),
						"current owner must remain B");

				// 2. Share：A 获 Share 并释放 -> B 获 Modify -> 重发原 A Share 请求，同样不得触发 B 的 Reduce
				var keyShare = new Binary("resent-share-key".getBytes(StandardCharsets.UTF_8));
				long reqShareId = RawRaftClient.requestIds.incrementAndGet();
				long reqShareTime = System.currentTimeMillis();
				Assertions.assertEquals(0L, a.acquireOnce(keyShare, StateShare, "36101", reqShareId, reqShareTime).getResultCode());
				Assertions.assertEquals(0L, a.acquire(keyShare, StateInvalid).getResultCode());
				Assertions.assertEquals(0L, b.acquire(keyShare, StateModify).getResultCode());

				long reducesBeforeShare = b.reductions.get();
				var resentShare = a.acquireOnce(keyShare, StateShare, "36101", reqShareId, reqShareTime);
				Assertions.assertEquals(AcquireShareFailed, resentShare.getResultCode(),
						"resent already-applied Share must be rejected with AcquireShareFailed");
				Assertions.assertEquals(StateInvalid, resentShare.Result.getState());
				Assertions.assertEquals(reducesBeforeShare, b.reductions.get(),
						"resent Share must NOT trigger Reduce on B");
				Assertions.assertEquals(epochB, Objects.requireNonNull(global.getGlobalStatesForTest().selectDirty(keyShare)).getModify());

				// 3. 自愿释放重发：A 重新以新号拿到 Modify 后，重发旧的 StateInvalid 幂等返回 StateModify 且不撤销新授权
				var aReMod = a.acquire(keyMod, StateModify);
				Assertions.assertEquals(0L, aReMod.getResultCode());
				Assertions.assertEquals(epochA, Objects.requireNonNull(global.getGlobalStatesForTest().selectDirty(keyMod)).getModify());
				var resentRel = a.acquireOnce(keyMod, StateInvalid, "36101", relId, relTime);
				Assertions.assertEquals(0L, resentRel.getResultCode());
				Assertions.assertEquals(StateModify, resentRel.Result.getState());
				Assertions.assertEquals(epochA, Objects.requireNonNull(global.getGlobalStatesForTest().selectDirty(keyMod)).getModify());
			}
		}
	}

	@Test
	@Regression
	@Timeout(90)
	public void lostLoginResponseCanRetryOnlyBeforeFirstGrantAfterFailover(@TempDir Path tempDir) throws Exception {
		try (var cluster = new Cluster("lost_login", tempDir, null)) {
			int leader = cluster.waitLeaderIndex();
			var key = new Binary("released-before-failover");
			long emptyEpoch;
			try (var empty = new RawRaftClient("LostLogin.Empty", cluster.ports[leader]);
				 var granted = new RawRaftClient("LostLogin.Granted", cluster.ports[leader])) {
				// 首次 Login 已提交，模拟响应丢失，重试时客户端不知道旧 epoch。
				emptyEpoch = empty.connectAndLogin(14102, 14102001L, 0L);
				granted.connectAndLogin(14103, 14103001L, 0L);
				Assertions.assertEquals(0L, granted.acquire(key, StateShare).getResultCode());
				Assertions.assertEquals(0L, granted.acquire(key, StateInvalid).getResultCode());
			}

			int port = cluster.ports[cluster.failover(leader)];
			try (var other = new RawRaftClient("LostLogin.Other", port);
				 var used = new RawRaftClient("LostLogin.Used", port);
				 var retry = new RawRaftClient("LostLogin.Retry", port)) {
				Assertions.assertEquals(LoginBindSocketFail,
						other.connectAndTryLogin(14102, 14102002L, 0L).getResultCode());
				Assertions.assertEquals(LoginBindSocketFail,
						used.connectAndTryLogin(14103, 14103001L, 0L).getResultCode(),
						"releasing the last key must not make a granted lease empty again");
				Assertions.assertTrue(retry.connectAndLogin(14102, 14102001L, 0L) > emptyEpoch);
				Assertions.assertEquals(0L, retry.acquire(key, StateModify).getResultCode());
			}
		}
	}

	@Test
	@Timeout(120)
	public void testResentAcquireAcrossFailoverAndRevokedSession(@TempDir Path tempDir) throws Exception {
		try (var cluster = new Cluster("resent_failover", tempDir, null)) {
			int oldLeaderIdx = cluster.waitLeaderIndex();
			int oldPort = cluster.ports[oldLeaderIdx];
			var key = new Binary("resent-failover-key".getBytes(StandardCharsets.UTF_8));
			long instanceId = 36201_0001L;
			long epochA;
			long reqId = RawRaftClient.requestIds.incrementAndGet();
			long reqTime = System.currentTimeMillis();

			try (var a1 = new RawRaftClient("ResentFailover.A1", oldPort)) {
				epochA = a1.connectAndLogin(36201, instanceId, 0L);
				var first = a1.acquireOnce(key, StateModify, "36201", reqId, reqTime);
				Assertions.assertEquals(0L, first.getResultCode());
				Assertions.assertEquals(StateModify, first.Result.getState());
			}

			int newLeaderIdx = cluster.failover(oldLeaderIdx);
			var newLeader = cluster.nodes.get(newLeaderIdx);
			int newPort = cluster.ports[newLeaderIdx];

			try (var a2 = new RawRaftClient("ResentFailover.A2", newPort)) {
				Assertions.assertEquals(0L, a2.connectAndReLogin(36201, instanceId, epochA));

				// 1. 切主后同号重发（模拟原响应丢失）：按方案 A 返回 AcquireModifyFailed（不返回 RaftApplied）
				var resent = a2.acquireOnce(key, StateModify, "36201", reqId, reqTime);
				Assertions.assertEquals(AcquireModifyFailed, resent.getResultCode(),
						"resent committed Acquire after failover must return AcquireModifyFailed instead of RaftApplied");
				Assertions.assertEquals(StateInvalid, resent.Result.getState());

				// 2. 客户端以新号重试：命中 AlreadyIsModify 立刻成功
				var retry = a2.acquire(key, StateModify);
				Assertions.assertEquals(AcquireModifyAlreadyIsModify, retry.getResultCode());
				Assertions.assertEquals(StateModify, retry.Result.getState());

				// 3. 若会话已被本地吊销，重发已应用旧号必须返回 SessionRevoked，严禁绕过会话校验重放 RaftApplied
				newLeader.getLeaseCoordinator().markLocalRevoked(epochA);
				var revokedResent = a2.acquireOnce(key, StateModify, "36201", reqId, reqTime);
				Assertions.assertEquals(SessionRevoked, revokedResent.getResultCode(),
						"revoked session resending already-applied Acquire must receive SessionRevoked");
				Assertions.assertEquals(StateInvalid, revokedResent.Result.getState());
			}
		}
	}

	@Test
	@Regression
	@Timeout(90)
	public void steadySessionChecksPageThroughHistoryAndReconcileTerminals(@TempDir Path tempDir) throws Exception {
		try (var cluster = new Cluster("session_pages", tempDir, null)) {
			var global = cluster.nodes.get(cluster.waitLeaderIndex());
			var rocks = global.getRocks();
			long term = rocks.requireRaft().getLogSequence().getTerm();
			var tableField = GlobalCoordinatorWithRaft.class.getDeclaredField("sessionLeases");
			tableField.setAccessible(true);
			@SuppressWarnings("unchecked")
			var table = (Zeze.Raft.RocksRaft.Table<Integer, BSessionLease>)tableField.get(global);
			var sessionsField = GlobalCoordinatorWithRaft.class.getDeclaredField("sessions");
			sessionsField.setAccessible(true);
			var sessions = (LongConcurrentHashMap<?>)sessionsField.get(global);
			int first = 36000, last = first + 256, pendingId = first + 1;
			long firstEpoch = global.getLeaseCoordinator().allocateEpochForRaft(term, first, 1);
			long lastEpoch = global.getLeaseCoordinator().allocateEpochForRaft(term, last, 2);
			long pendingEpoch = global.getLeaseCoordinator().allocateEpochForRaft(term, pendingId, 3);
			var pendingField = GlobalCoordinatorWithRaft.class.getDeclaredField("pendingLoginChecks");
			pendingField.setAccessible(true);
			@SuppressWarnings("unchecked")
			var pending = (java.util.Set<Integer>)pendingField.get(global);
			global.sessionScanLock.lock();
			try {
				// 两个活跃记录分居相邻两页，模拟持久化记录已就位但内存尚未观察到。
				Assertions.assertEquals(0, rocks.newProcedure(() -> {
					table.put(first, new BSessionLease(firstEpoch, 1, GlobalCoordinatorWithRaft.LEASE_STATE_ACTIVE, true));
					table.put(pendingId, new BSessionLease(pendingEpoch, 3, GlobalCoordinatorWithRaft.LEASE_STATE_ACTIVE, true));
					for (int id = first + 2; id < last; ++id)
						table.put(id, new BSessionLease(id, id, GlobalCoordinatorWithRaft.LEASE_STATE_CLOSED, false));
					table.put(last, new BSessionLease(lastEpoch, 2, GlobalCoordinatorWithRaft.LEASE_STATE_ACTIVE, true));
					return 0L;
				}).call());
				long now = Zeze.Util.BootClock.bootTimeNanos();
				global.reconcileSteadySessions(term, now);
				global.reconcileSteadySessions(term, now + TimeUnit.MILLISECONDS.toNanos(500));
				Assertions.assertEquals(0, sessions.size(), "正常巡检不应每轮遍历历史记录");
				pending.add(pendingId);
				global.reconcileSteadySessions(term, now + TimeUnit.SECONDS.toNanos(1));
				Assertions.assertFalse(pending.contains(pendingId));
				Assertions.assertNotNull(sessions.get(pendingId), "当前任期的未决登录应在日志落盘后立即恢复");
				Assertions.assertEquals(1, sessions.size());
				long due = now + TimeUnit.SECONDS.toNanos(61);
				global.reconcileSteadySessions(term, due);
				Assertions.assertEquals(2, sessions.size(), "每轮只处理一页");
				global.reconcileSteadySessions(term, due + 1);
				Assertions.assertEquals(3, sessions.size());
				var holder = Objects.requireNonNull(sessions.get(first));
				var state = holder.getClass().getDeclaredField("leaseState");
				state.setAccessible(true);
				state.set(holder, GlobalCoordinatorWithRaft.LeaseState.CLOSING);
				Assertions.assertEquals(0, rocks.newProcedure(() -> {
					table.put(first, new BSessionLease(firstEpoch, 1, GlobalCoordinatorWithRaft.LEASE_STATE_CLOSED, false));
					return 0L;
				}).call());
				global.reconcileSteadySessions(term, due + 2);
				Assertions.assertNull(sessions.get(first), "未决关闭无需等下一轮分页扫描");
				Assertions.assertEquals(GlobalCoordinatorWithRaft.LeaseState.CLOSED, state.get(holder));
				Assertions.assertNotNull(sessions.get(last));
			} finally {
				global.sessionScanLock.unlock();
			}
		}
	}

	@Test
	@Timeout(90)
	public void testStrandedRevokingSessionReconcilesAndUnblocksKeys(@TempDir Path tempDir) throws Exception {
		try (var cluster = new Cluster("stranded_revoking", tempDir, null)) {
			int leaderIdx = cluster.waitLeaderIndex();
			var global = cluster.nodes.get(leaderIdx);
			int port = cluster.ports[leaderIdx];

			var sessionsField = GlobalCoordinatorWithRaft.class.getDeclaredField("sessions");
			sessionsField.setAccessible(true);
			var sessionsByEpochField = GlobalCoordinatorWithRaft.class.getDeclaredField("sessionsByEpoch");
			sessionsByEpochField.setAccessible(true);
			var activeTermField = GlobalCoordinatorWithRaft.class.getDeclaredField("activeLeaderTerm");
			activeTermField.setAccessible(true);
			var retiredField = GlobalCoordinatorWithRaft.class.getDeclaredField("retiredEpochCount");
			retiredField.setAccessible(true);
			var persistMethod = GlobalCoordinatorWithRaft.class.getDeclaredMethod(
					"persistSessionLeaseState", int.class, long.class, long.class, int.class, long.class, long.class);
			persistMethod.setAccessible(true);
			var rebuildMethod = GlobalCoordinatorWithRaft.class.getDeclaredMethod(
					"rebuildSessionsFromStorage", long.class, boolean.class);
			rebuildMethod.setAccessible(true);
			var cacheHolderClass = Class.forName("Zeze.Services.GlobalCoordinatorWithRaft$CacheHolder");
			var leaseStateField = cacheHolderClass.getDeclaredField("leaseState");
			leaseStateField.setAccessible(true);
			@SuppressWarnings({"unchecked", "rawtypes"})
			var revokingEnum = Enum.valueOf((Class<Enum>)leaseStateField.getType(), "REVOKING");

			@SuppressWarnings("unchecked")
			var sessions = (LongConcurrentHashMap<Object>)sessionsField.get(global);
			@SuppressWarnings("unchecked")
			var sessionsByEpoch = (LongConcurrentHashMap<Object>)sessionsByEpochField.get(global);
			var retiredCount = (AtomicLong)retiredField.get(global);

			try (var a = new RawRaftClient("StrandedRev.A", port);
				 var b = new RawRaftClient("StrandedRev.B", port);
				 var c = new RawRaftClient("StrandedRev.C", port)) {
				long epochA = a.connectAndLogin(36301);
				b.connectAndLogin(36302);
				long epochC = c.connectAndLogin(36303);

				var keyA = new Binary("stranded-rev-key-a".getBytes(StandardCharsets.UTF_8));
				Assertions.assertEquals(0L, a.acquire(keyA, StateModify).getResultCode());

				long liveTerm = activeTermField.getLong(global);
				var holderA = Objects.requireNonNull(sessions.get(36301));

				// Case A：模拟 revokeAndReleaseExpiredSession 已将 holderA 置 REVOKING 并从 sessions 摘除，
				// persistSessionLeaseState 超时返 RaftRetry 但 Raft 日志稍后在同任期提交了 LEASE_STATE_REVOKED。
				leaseStateField.set(holderA, revokingEnum);
				sessions.remove(36301, holderA);
				Assertions.assertEquals(0L, persistMethod.invoke(global, 36301, epochA, 36301 * 1000L + 1L, 2, liveTerm, epochA));
				// 对账前：僵尸 REVOKING 仍留在 sessionsByEpoch，B 申请 keyA 会失败
				Assertions.assertEquals(AcquireModifyFailed, b.acquire(keyA, StateModify).getResultCode());

				long retiredBefore = retiredCount.get();
				Assertions.assertEquals(Boolean.TRUE, rebuildMethod.invoke(global, liveTerm, false));
				Assertions.assertNull(sessionsByEpoch.get(epochA),
						"reconcile must finalize and remove stranded REVOKING holder once SessionLease is terminal");
				Assertions.assertTrue(retiredCount.get() > retiredBefore,
						"reconcile must publish retirement signal for finalized zombie epoch");
				// 对账后：B 立刻可获授 keyA 的 Modify
				var bAfter = b.acquire(keyA, StateModify);
				Assertions.assertEquals(0L, bAfter.getResultCode(),
						"keyA must be unblocked immediately after stranded REVOKING reconciliation");
				Assertions.assertEquals(StateModify, bAfter.Result.getState());

				// Case B：模拟 holderC 置 REVOKING 并从 sessions 摘除，但 SessionLease 仍为 ACTIVE（日志未提交）。
				// 对账必须把 holderC 保持 REVOKING 补放回 sessions，交由守护线程继续落盘，绝不退回 ACTIVE；
				// 且 reconcileSessionsOnNewLeaderTerm 不得从 sessionsByEpoch 剥离同任期 REVOKING 句柄。
				var holderC = Objects.requireNonNull(sessions.get(36303));
				leaseStateField.set(holderC, revokingEnum);
				sessions.remove(36303, holderC);
				Assertions.assertEquals(Boolean.TRUE, rebuildMethod.invoke(global, liveTerm, false));
				Assertions.assertSame(holderC, sessions.get(36303),
						"stranded REVOKING holder with ACTIVE SessionLease must be restored into sessions");
				Assertions.assertEquals(revokingEnum, leaseStateField.get(holderC),
						"restored REVOKING holder must NOT regress back to ACTIVE");
				Assertions.assertSame(holderC, sessionsByEpoch.get(epochC));

				var reconcileTermMethod = GlobalCoordinatorWithRaft.class.getDeclaredMethod(
						"reconcileSessionsOnNewLeaderTerm", long.class);
				reconcileTermMethod.setAccessible(true);
				reconcileTermMethod.invoke(global, liveTerm);
				Assertions.assertSame(holderC, sessionsByEpoch.get(epochC),
						"reconcileSessionsOnNewLeaderTerm must preserve same-term REVOKING holder in sessionsByEpoch");

				// Case C：模拟空会话（everGranted=false）在 CLOSING 期间离开 sessions 后，即使跳过 pendingTerminals
				// （如刚退出 inFlightRevokes），leaseCandidates 也不得新建 ACTIVE(everGranted=true) 覆写 sessionsByEpoch。
				@SuppressWarnings({"unchecked", "rawtypes"})
				var closingEnum = Enum.valueOf((Class<Enum>)leaseStateField.getType(), "CLOSING");
				var everGrantedField = cacheHolderClass.getDeclaredField("everGranted");
				everGrantedField.setAccessible(true);
				leaseStateField.set(holderC, closingEnum);
				everGrantedField.setBoolean(holderC, false);
				sessions.remove(36303, holderC);
				// 先验证 ProcessReLoginRequest 按需重建路径不得复活同任期滞留的 CLOSING 句柄
				try (var cRelogin = new RawRaftClient("StrandedRev.CRelogin", port)) {
					long reloginRc = cRelogin.connectAndReLogin(36303, 36303 * 1000L + 1L, epochC);
					Assertions.assertEquals(SessionRevoked, reloginRc,
							"ProcessReLoginRequest must reject stranded same-term CLOSING holder with SessionRevoked");
				}
				Assertions.assertSame(holderC, sessionsByEpoch.get(epochC),
						"ProcessReLoginRequest must NOT overwrite stranded CLOSING holder in sessionsByEpoch");
				Assertions.assertEquals(closingEnum, leaseStateField.get(holderC),
						"ProcessReLoginRequest must NOT resurrect CLOSING holder back to ACTIVE");
				Assertions.assertFalse(everGrantedField.getBoolean(holderC));

				// 再验证 rebuildSessionsFromStorage 同样复用同任期 CLOSING 句柄
				sessions.remove(36303, holderC);
				Assertions.assertEquals(Boolean.TRUE, rebuildMethod.invoke(global, liveTerm, false));
				Assertions.assertSame(holderC, sessions.get(36303));
				Assertions.assertSame(holderC, sessionsByEpoch.get(epochC));
				Assertions.assertEquals(closingEnum, leaseStateField.get(holderC),
						"rebuild must preserve CLOSING state instead of resurrecting ACTIVE");
				Assertions.assertFalse(everGrantedField.getBoolean(holderC),
						"rebuild must preserve everGranted=false on existing same-term holder");
			}
		}
	}

	@Test
	@Timeout(90)
	public void testEpochScopedClientIdPreventsStubCollisionAcrossRestart(@TempDir Path tempDir) throws Exception {
		try (var cluster = new Cluster("epoch_client_id", tempDir, null)) {
			int leaderIdx = cluster.waitLeaderIndex();
			int port = cluster.ports[leaderIdx];
			var key = new Binary("epoch-cid-key".getBytes(StandardCharsets.UTF_8));

			// 第一代 GS（serverId=36401, epoch1）以 requestId=1 提交 Modify 写入 UniqueApplied("36401." + epoch1, 1)
			long inst1 = 36401_0001L;
			long epoch1;
			long reqTime = System.currentTimeMillis();
			try (var gs1 = new RawRaftClient("EpochCid.GS1", port)) {
				epoch1 = gs1.connectAndLogin(36401, inst1, 0L);
				var first = gs1.acquireOnce(key, StateModify, "36401." + epoch1, 1L, reqTime);
				Assertions.assertEquals(0L, first.getResultCode());
				Assertions.assertEquals(StateModify, first.Result.getState());
				Assertions.assertEquals(0L, gs1.normalClose());
			}

			// 第二代 GS（同 serverId=36401，无 .zeze.pal 重启从 requestId=1 发号，获得新 epoch2）：
			// clientId 携带新 epoch2，不得与 epoch1 的 ("36401." + epoch1, 1) 存根碰撞；
			// 同代重发 ("36401." + epoch2, 1) 仍被拦截。
			try (var gs2 = new RawRaftClient("EpochCid.GS2", port)) {
				long epoch2 = gs2.connectAndLogin(36401, 36401_0002L, inst1);
				Assertions.assertNotEquals(epoch1, epoch2);
				var second = gs2.acquireOnce(key, StateModify, "36401." + epoch2, 1L, reqTime);
				Assertions.assertEquals(0L, second.getResultCode(),
						"new epoch starting at requestId=1 must not collide with previous epoch's UniqueApplied stub");
				Assertions.assertEquals(StateModify, second.Result.getState());

				var sameEpochDup = gs2.acquireOnce(key, StateModify, "36401." + epoch2, 1L, reqTime);
				Assertions.assertEquals(AcquireModifyFailed, sameEpochDup.getResultCode(),
						"duplicate Acquire within same epoch must still be rejected");
			}
		}
	}
}
