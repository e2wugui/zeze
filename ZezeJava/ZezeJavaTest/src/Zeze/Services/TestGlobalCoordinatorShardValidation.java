package Zeze.Services;

import static Zeze.Services.GlobalCoordinatorConst.*;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import Zeze.Application;
import Zeze.Config;
import Zeze.Net.AsyncSocket;
import Zeze.Net.Binary;
import Zeze.Net.Connector;
import Zeze.Net.Selectors;
import Zeze.Net.Service;
import Zeze.Raft.RaftConfig;
import Zeze.Services.GlobalCoordinator.Acquire;
import Zeze.Services.GlobalCoordinator.Login;
import Zeze.Services.GlobalCoordinator.NormalClose;
import Zeze.Services.GlobalCoordinator.ReLogin;
import Zeze.Services.GlobalCoordinator.Reclaim;
import Zeze.Services.GlobalCoordinator.Reduce;
import Zeze.Transaction.CheckpointMode;
import Zeze.Transaction.DatabaseMemory;
import Zeze.Transaction.DispatchMode;
import Zeze.Transaction.TransactionLevel;
import Zeze.Util.Task;
import demo.Module1.BValue;
import demo.Module1.tflush;
import harness.Fast;
import harness.FastServerIds;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/**
 * 普通版与 Raft 版 GlobalCoordinator 分片路由一致性校验测试：
 * 1. Login/ReLogin 校验客户端分片索引与分片总数；
 * 2. 客户端多片启动校验所有分片归属同一 deploymentId 且快速拒绝错配配置；
 * 3. 服务端 Acquire 与 Reclaim 最终校验 hash(globalKey) % shardCount == shardIndex；
 * 4. Raft 控制面 electRaftLeader 强绑定部署级 shardCount 与分片越界校验。
 */
@Fast
@Timeout(180)
public class TestGlobalCoordinatorShardValidation {
	private static final AtomicInteger nextServerId =
			new AtomicInteger(FastServerIds.TEST_GLOBAL_COORDINATOR_SHARD_VALIDATION);

	@BeforeAll
	public static void initPool() {
		Task.tryInitThreadPool();
		int cpu = Runtime.getRuntime().availableProcessors();
		if (Selectors.getInstance().getCount() < cpu)
			Selectors.getInstance().add(cpu - Selectors.getInstance().getCount());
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

	private static int portOf(GlobalCoordinatorServer server) throws Exception {
		var f = GlobalCoordinatorServer.class.getDeclaredField("serverSocket");
		f.setAccessible(true);
		var so = (Zeze.Net.TcpSocket)f.get(server);
		assertNotNull(so);
		var inet = so.getLocalInet();
		assertNotNull(inet);
		return inet.getPort();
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

	private static Binary keyForShard(int targetShard, int shardCount) {
		for (int i = 0; i < 10_000; i++) {
			var k = new Binary(("shard-key-" + i).getBytes(StandardCharsets.UTF_8));
			if (GlobalCoordinatorConst.computeShardIndex(k, shardCount) == targetShard)
				return k;
		}
		throw new AssertionError("Cannot find key for shard=" + targetShard + "/" + shardCount);
	}

	private static Application createApp(int serverId, String globalHosts, String dbUrl) throws Exception {
		var conf = new Config();
		conf.setServerId(serverId);
		conf.setServiceManager("disable");
		conf.setDefaultTableConf(new Config.TableConf());
		conf.setCheckpointMode(CheckpointMode.Table);
		conf.setCheckpointPeriod(3_600_000);
		conf.setGlobalCoordinatorHostNameOrAddress(globalHosts);
		conf.setGlobalCoordinatorLoginTimeout(5_000);
		conf.getDatabaseConfMap().clear();
		var db = new Config.DatabaseConf();
		db.setName("");
		db.setDatabaseType(Config.DbType.Memory);
		db.setDatabaseUrl(dbUrl);
		conf.getDatabaseConfMap().put("", db);
		var app = new Application("ShardValApp-" + serverId, conf);
		app.addTable("", new tflush());
		return app;
	}

	private static final class RawAsyncClient extends Service implements AutoCloseable {
		private final Connector connector;
		private @Nullable AsyncSocket socket;

		RawAsyncClient(int port) {
			super("RawAsyncShardClient", (Config)null);
			AddFactoryHandle(Login.TypeId_, new ProtocolFactoryHandle<>(
					Login::new, null, TransactionLevel.None, DispatchMode.Direct));
			AddFactoryHandle(ReLogin.TypeId_, new ProtocolFactoryHandle<>(
					ReLogin::new, null, TransactionLevel.None, DispatchMode.Direct));
			AddFactoryHandle(Reclaim.TypeId_, new ProtocolFactoryHandle<>(
					Reclaim::new, null, TransactionLevel.None, DispatchMode.Direct));
			AddFactoryHandle(Acquire.TypeId_, new ProtocolFactoryHandle<>(
					Acquire::new, null, TransactionLevel.None, DispatchMode.Direct));
			AddFactoryHandle(NormalClose.TypeId_, new ProtocolFactoryHandle<>(
					NormalClose::new, null, TransactionLevel.None, DispatchMode.Direct));
			AddFactoryHandle(Reduce.TypeId_, new ProtocolFactoryHandle<>(
					Reduce::new, rpc -> {
						rpc.Result.globalKey = rpc.Argument.globalKey;
						rpc.Result.state = StateInvalid;
						rpc.SendResultCode(0);
						return 0;
					}, TransactionLevel.None, DispatchMode.Direct));
			connector = new Connector("127.0.0.1", port, false);
			getConfig().addConnector(connector);
		}

		AsyncSocket connect() throws Exception {
			start();
			socket = connector.GetReadySocket(5_000);
			assertNotNull(socket);
			return socket;
		}

		@Override
		public void close() throws Exception {
			stop();
		}
	}

	@Test
	public void testAsyncMultiShardValidationAndMismatchRejection() throws Exception {
		String tag = UUID.randomUUID().toString();
		String dbUrl = "mem_shard_async_" + tag;
		String depA = "dep-async-a-" + tag;
		String depB = "dep-async-b-" + tag;
		String topo = "shard0,shard1";

		var s0 = new GlobalCoordinatorServer();
		var s1 = new GlobalCoordinatorServer();
		var s1OtherDep = new GlobalCoordinatorServer();
		s0.setShardMeta(depA, 0, 2, topo);
		s0.setLeaseTimeouts(15_000, 20_000);
		s0.setFenceSlotCount(16);
		s1.setShardMeta(depA, 1, 2, topo);
		s1.setLeaseTimeouts(15_000, 20_000);
		s1.setFenceSlotCount(16);
		s1OtherDep.setShardMeta(depB, 1, 2, topo);
		s1OtherDep.setLeaseTimeouts(15_000, 20_000);
		s1OtherDep.setFenceSlotCount(16);
		s0.start(InetAddress.getLoopbackAddress(), 0, memoryDbConfig(dbUrl));
		s1.start(InetAddress.getLoopbackAddress(), 0, memoryDbConfig(dbUrl));
		s1OtherDep.start(InetAddress.getLoopbackAddress(), 0, memoryDbConfig("mem_shard_async_b_" + tag));
		try {
			int p0 = portOf(s0);
			int p1 = portOf(s1);
			int p1Other = portOf(s1OtherDep);
			String validHosts = "127.0.0.1_" + p0 + ";127.0.0.1_" + p1;
			String swappedHosts = "127.0.0.1_" + p1 + ";127.0.0.1_" + p0;
			String singleHost = "127.0.0.1_" + p0;
			String mixedDepHosts = "127.0.0.1_" + p0 + ";127.0.0.1_" + p1Other;

			// 1. 正确多片配置可正常启动与跨服读写
			var app1 = createApp(nextServerId.getAndIncrement(), validHosts, dbUrl);
			var app2 = createApp(nextServerId.getAndIncrement(), validHosts, dbUrl);
			app1.start();
			app2.start();
			try {
				var t1 = (tflush)app1.getTable("demo_Module1_tflush");
				var t2 = (tflush)app2.getTable("demo_Module1_tflush");
				assertNotNull(t1);
				assertNotNull(t2);
				for (long k = 1; k <= 8; k++) {
					final long key = k;
					assertEquals(0L, app1.newProcedure(() -> {
						t1.getOrAdd(key).setInt_1((int)key * 10);
						return 0L;
					}, "write-" + key).call());
					assertEquals(0L, app2.newProcedure(() -> {
						BValue v = t2.get(key);
						assertNotNull(v);
						assertEquals((int)key * 10, v.getInt_1());
						return 0L;
					}, "read-" + key).call());
				}
			} finally {
				app2.stop();
				app1.stop();
			}

			// 2. 分片顺序配反：服务端 Login 返回 ShardMismatch，客户端启动阶段快速失败
			var swappedApp = createApp(nextServerId.getAndIncrement(), swappedHosts, dbUrl);
			long t0 = System.nanoTime();
			assertThrows(IllegalStateException.class, swappedApp::start,
					"Swapped shard order must fail fast during Login");
			long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t0);
			assertTrue(elapsedMs < 3_500, "ShardMismatch should fail fast without waiting loginTimeout, elapsed=" + elapsedMs);

			// 3. 漏配分片数（服务端 2 片，客户端只配 1 片）：Login 携带 shardCount=1 != 2，快速拒绝启动
			var underShardedApp = createApp(nextServerId.getAndIncrement(), singleHost, dbUrl);
			assertThrows(IllegalStateException.class, underShardedApp::start,
					"Client with fewer shards than server shardCount must fail during Login");

			// 4. 跨部署混连（shard0=depA, shard1=depB）：客户端启动校验 deploymentId 不一致立即失败
			var mixedDepApp = createApp(nextServerId.getAndIncrement(), mixedDepHosts, dbUrl);
			assertThrows(IllegalStateException.class, mixedDepApp::start,
					"Shards from different deploymentIds must fail startup validation");
		} finally {
			s1OtherDep.stop();
			s1.stop();
			s0.stop();
		}
	}

	@Test
	public void testAsyncServerRejectsWrongShardLoginAcquireAndReclaim() throws Exception {
		String tag = UUID.randomUUID().toString();
		String dbUrl = "mem_shard_raw_" + tag;
		String dep = "dep-raw-" + tag;

		var s0 = new GlobalCoordinatorServer();
		s0.setShardMeta(dep, 0, 2, "s0,s1");
		s0.setLeaseTimeouts(15_000, 20_000);
		s0.setFenceSlotCount(16);
		s0.start(InetAddress.getLoopbackAddress(), 0, memoryDbConfig(dbUrl));
		long epoch;
		long term1;
		int serverId = 9001;
		long instanceId = 9001001L;
		try {
			int port = portOf(s0);
			try (var c = new RawAsyncClient(port)) {
				var so = c.connect();

				// 错误 hashIndex -> ShardMismatch
				var badIndex = new Login();
				badIndex.Argument.serverId = serverId;
				badIndex.Argument.globalCoordinatorHashIndex = 1;
				badIndex.Argument.shardCount = 2;
				badIndex.Argument.instanceId = instanceId;
				badIndex.SendForWait(so, 5_000).await();
				assertEquals(ShardMismatch, badIndex.getResultCode());

				// 错误 shardCount -> ShardMismatch
				var badCount = new Login();
				badCount.Argument.serverId = serverId;
				badCount.Argument.globalCoordinatorHashIndex = 0;
				badCount.Argument.shardCount = 1;
				badCount.Argument.instanceId = instanceId;
				badCount.SendForWait(so, 5_000).await();
				assertEquals(ShardMismatch, badCount.getResultCode());

				// 多分片部署下未填 shardCount(0) -> ShardMismatch
				var zeroCount = new Login();
				zeroCount.Argument.serverId = serverId;
				zeroCount.Argument.globalCoordinatorHashIndex = 0;
				zeroCount.Argument.shardCount = 0;
				zeroCount.Argument.instanceId = instanceId;
				zeroCount.SendForWait(so, 5_000).await();
				assertEquals(ShardMismatch, zeroCount.getResultCode());

				// 正确 Login -> 成功并返回 shardIndex/shardCount
				var okLogin = new Login();
				okLogin.Argument.serverId = serverId;
				okLogin.Argument.globalCoordinatorHashIndex = 0;
				okLogin.Argument.shardCount = 2;
				okLogin.Argument.instanceId = instanceId;
				okLogin.SendForWait(so, 5_000).await();
				assertEquals(0L, okLogin.getResultCode());
				assertEquals(0, okLogin.Result.shardIndex);
				assertEquals(2, okLogin.Result.shardCount);
				epoch = okLogin.Result.permissionEpoch;
				term1 = okLogin.Result.globalTerm;

				// 发送归属 shard1 的键 -> AcquireWrongShard
				var wrongKey = keyForShard(1, 2);
				var badAcq = new Acquire(wrongKey, StateModify);
				badAcq.SendForWait(so, 5_000).await();
				assertEquals(AcquireWrongShard, badAcq.getResultCode());
				assertEquals(StateInvalid, badAcq.Result.state);

				// 发送归属 shard0 的键 -> 正常授予 Modify
				var ownKey = keyForShard(0, 2);
				var okAcq = new Acquire(ownKey, StateModify);
				okAcq.SendForWait(so, 5_000).await();
				assertEquals(0L, okAcq.getResultCode());
				assertEquals(StateModify, okAcq.Result.state);
			}
		} finally {
			s0.stop();
		}

		// 切主重启进入 RECLAIM：验证 ReLogin 分片校验与 Reclaim 拒绝非本分片键
		var s0New = new GlobalCoordinatorServer();
		s0New.setShardMeta(dep, 0, 2, "s0,s1");
		s0New.setLeaseTimeouts(15_000, 20_000);
		s0New.setFenceSlotCount(16);
		s0New.start(InetAddress.getLoopbackAddress(), 0, memoryDbConfig(dbUrl));
		try {
			int port = portOf(s0New);
			try (var c = new RawAsyncClient(port)) {
				var so = c.connect();

				var badReLogin = new ReLogin();
				badReLogin.Argument.serverId = serverId;
				badReLogin.Argument.globalCoordinatorHashIndex = 1;
				badReLogin.Argument.shardCount = 2;
				badReLogin.Argument.instanceId = instanceId;
				badReLogin.Argument.permissionEpoch = epoch;
				badReLogin.Argument.globalTerm = term1;
				badReLogin.SendForWait(so, 5_000).await();
				assertEquals(ShardMismatch, badReLogin.getResultCode());

				var okReLogin = new ReLogin();
				okReLogin.Argument.serverId = serverId;
				okReLogin.Argument.globalCoordinatorHashIndex = 0;
				okReLogin.Argument.shardCount = 2;
				okReLogin.Argument.instanceId = instanceId;
				okReLogin.Argument.permissionEpoch = epoch;
				okReLogin.Argument.globalTerm = term1;
				okReLogin.SendForWait(so, 5_000).await();
				assertEquals(0L, okReLogin.getResultCode());
				assertTrue(okReLogin.Result.needReclaim);

				var badReclaim = new Reclaim();
				badReclaim.Argument.serverId = serverId;
				badReclaim.Argument.instanceId = instanceId;
				badReclaim.Argument.permissionEpoch = epoch;
				badReclaim.Argument.globalTerm = okReLogin.Result.globalTerm;
				badReclaim.Argument.globalCoordinatorHashIndex = 0;
				badReclaim.Argument.fillBatch(List.of(keyForShard(1, 2)), 0, 4096);
				badReclaim.SendForWait(so, 5_000).await();
				assertEquals(AcquireWrongShard, badReclaim.getResultCode());
			}
		} finally {
			s0New.stop();
		}
	}

	@Test
	public void testRaftControlPlaneShardCountBindingAndMismatchRejection() {
		String tag = UUID.randomUUID().toString();
		var dbConf = new Config.DatabaseConf();
		dbConf.setDatabaseType(Config.DbType.Memory);
		dbConf.setDatabaseUrl("mem_raft_cp_shard_" + tag);
		var db = new DatabaseMemory(null, dbConf);
		try {
			var cp = new DatabaseLeaseControlPlane(db, List.of(db));
			String dep = "dep-raft-cp-" + tag;

			assertThrows(IllegalArgumentException.class,
					() -> cp.electRaftLeader(dep, 2, 2, 1L, 16),
					"Out-of-range shardIndex >= shardCount must be rejected");
			assertThrows(IllegalArgumentException.class,
					() -> cp.electRaftLeader(dep, 0, 0, 1L, 16),
					"Non-positive shardCount must be rejected");

			var s0 = cp.electRaftLeader(dep, 0, 2, 1L, 16);
			assertTrue(s0.globalTerm() > 0);
			var s1 = cp.electRaftLeader(dep, 1, 2, 1L, 16);
			assertTrue(s1.globalTerm() > 0);

			assertThrows(IllegalStateException.class,
					() -> cp.electRaftLeader(dep, 0, 3, 2L, 16),
					"Mismatched shardCount on same Raft deploymentId must be rejected fail-closed");
		} finally {
			db.close();
		}
	}

	private static final class RaftShardCluster implements AutoCloseable {
		final Path xmlPath;
		final ArrayList<GlobalCoordinatorWithRaft> nodes = new ArrayList<>(3);

		RaftShardCluster(Path root, String depId, String dbUrl, int shardIndex, int shardCount) throws Exception {
			int[] ports = freeLocalPorts(3);
			String raftName = "raft_shard_" + shardIndex + "_" + ports[0];
			String xml = buildRaftXml(raftName, ports);
			Files.createDirectories(root);
			xmlPath = root.resolve("shard-" + shardIndex + ".xml");
			Files.writeString(xmlPath, xml, StandardCharsets.UTF_8);
			for (int i = 0; i < 3; i++) {
				var rc = RaftConfig.loadFromString(xml);
				rc.setDbHome(root.resolve("shard-" + shardIndex + "-n" + i).toString());
				String nodeName = "127.0.0.1:" + ports[i];
				var node = new GlobalCoordinatorWithRaft(
						nodeName, rc, memoryDbConfig(dbUrl), null, null,
						depId, shardIndex, shardCount, 15_000, 20_000, 16);
				nodes.add(node);
			}
			waitReadyLeader();
		}

		GlobalCoordinatorWithRaft waitReadyLeader() throws Exception {
			long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
			while (System.nanoTime() < deadline) {
				for (var node : nodes) {
					var raft = node.getRocks().getRaft();
					if (raft != null && raft.isLeaderReady()) {
						var f = GlobalCoordinatorWithRaft.class.getDeclaredField("sessionsRebuiltTerm");
						f.setAccessible(true);
						if ((long)f.get(node) == raft.getLogSequence().getTerm())
							return node;
					}
				}
				Thread.sleep(50);
			}
			throw new AssertionError("Raft shard cluster did not become ready in time");
		}

		@Override
		public void close() {
			for (var node : nodes) {
				try {
					node.close();
				} catch (Throwable ignored) {
				}
			}
		}
	}

	@Test
	public void testRaftMultiShardValidationAndWrongShardRejection(@TempDir Path tempDir) throws Exception {
		String tag = UUID.randomUUID().toString();
		String dbUrl = "mem_raft_shard_val_" + tag;
		String dep = "dep-raft-val-" + tag;

		try (var shard0 = new RaftShardCluster(tempDir.resolve("s0"), dep, dbUrl, 0, 2);
			 var shard1 = new RaftShardCluster(tempDir.resolve("s1"), dep, dbUrl, 1, 2)) {
			String validHosts = shard0.xmlPath.toAbsolutePath() + ";" + shard1.xmlPath.toAbsolutePath();
			String swappedHosts = shard1.xmlPath.toAbsolutePath() + ";" + shard0.xmlPath.toAbsolutePath();
			String singleHost = shard0.xmlPath.toAbsolutePath().toString();

			// 1. 正确多片配置可正常启动与读写
			var app = createApp(nextServerId.getAndIncrement(), validHosts, dbUrl);
			app.start();
			try {
				var table = (tflush)app.getTable("demo_Module1_tflush");
				assertNotNull(table);
				for (long k = 1; k <= 6; k++) {
					final long key = k;
					assertEquals(0L, app.newProcedure(() -> {
						table.getOrAdd(key).setInt_1((int)key * 7);
						return 0L;
					}, "raft-write-" + key).call());
				}

				// 2. 通过分片 0 的 RaftAgent 故意发送归属分片 1 的键 -> 服务端直接返回 AcquireWrongShard
				var globalAgent = (GlobalCoordinatorWithRaftAgent)app.getGlobalAgent();
				assertNotNull(globalAgent);
				var shard0Agent = globalAgent.getAgents()[0];
				var wrongKey = keyForShard(1, 2);
				var badAcq = new Zeze.Builtin.GlobalCoordinatorWithRaft.Acquire();
				badAcq.Argument.setGlobalKey(wrongKey);
				badAcq.Argument.setState(StateModify);
				badAcq.getUnique().setClientId(app.getConfig().getServerId() + "." + shard0Agent.getPermissionEpoch());
				badAcq.setTimeout(5_000);
				shard0Agent.getRaftClient().sendForWait(badAcq).await();
				assertEquals(AcquireWrongShard, badAcq.getResultCode());
				assertEquals(StateInvalid, badAcq.Result.getState());
			} finally {
				app.stop();
			}

			// 3. 分片顺序配反 -> 服务端 Login 返回 ShardMismatch，客户端快速失败
			var swappedApp = createApp(nextServerId.getAndIncrement(), swappedHosts, dbUrl);
			assertThrows(IllegalStateException.class, swappedApp::start,
					"Swapped Raft shard order must fail during Login");

			// 4. 漏配分片数（只配 shard0）-> 服务端 Login 返回 ShardMismatch，客户端快速失败
			var singleApp = createApp(nextServerId.getAndIncrement(), singleHost, dbUrl);
			assertThrows(IllegalStateException.class, singleApp::start,
					"Raft client with fewer shards than server shardCount must fail during Login");
		}
	}
}
