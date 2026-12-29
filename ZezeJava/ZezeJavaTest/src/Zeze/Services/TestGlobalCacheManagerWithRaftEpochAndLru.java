package Zeze.Services;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import Zeze.Builtin.GlobalCacheManagerWithRaft.Acquire;
import Zeze.Builtin.GlobalCacheManagerWithRaft.Login;
import Zeze.Builtin.GlobalCacheManagerWithRaft.NormalClose;
import Zeze.Builtin.GlobalCacheManagerWithRaft.Reduce;
import Zeze.Config;
import Zeze.Net.AsyncSocket;
import Zeze.Net.Binary;
import Zeze.Net.Connector;
import Zeze.Net.Selectors;
import Zeze.Raft.LeaderIs;
import Zeze.Raft.RaftConfig;
import Zeze.Services.HandshakeClient;
import Zeze.Transaction.DispatchMode;
import Zeze.Transaction.TransactionLevel;
import Zeze.Util.LongConcurrentHashMap;
import Zeze.Util.Task;
import harness.Fast;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import static Zeze.Services.GlobalCacheManagerConst.*;

/**
 * Raft 版 GCM O(1) Epoch 逻辑释放、Table LRU 容量透传、无 Session# 倒排表与死记录后台清扫专项测试。
 */
@Fast
public class TestGlobalCacheManagerWithRaftEpochAndLru {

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
		final ArrayList<GlobalCacheManagerWithRaft> nodes = new ArrayList<>(3);

		Cluster(String tag, Path root, @Nullable Integer cacheCapacityOverride) throws Exception {
			this.ports = freeLocalPorts(3);
			String dbUrl = "mem_raft_gcm_epoch_" + tag + "_" + UUID.randomUUID();
			String depId = "dep_raft_epoch_" + tag + "_" + ports[0];
			String raftXml = buildRaftXml("raft_gcm_epoch_" + tag + "_" + ports[0], ports);
			for (int i = 0; i < 3; i++) {
				var rc = RaftConfig.loadFromString(raftXml);
				rc.setDbHome(root.resolve("node-" + i).toString());
				String nodeName = "127.0.0.1:" + ports[i];
				nodes.add(GlobalCacheManagerWithRaft.createWithOverrides(
						nodeName, rc, isolatedMemoryDbConfig(dbUrl), depId, 0, 1, cacheCapacityOverride));
			}
		}

		int waitLeaderIndex() throws Exception {
			var rebuiltField = GlobalCacheManagerWithRaft.class.getDeclaredField("sessionsRebuiltTerm");
			rebuiltField.setAccessible(true);
			long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
			while (System.nanoTime() < deadline) {
				for (int i = 0; i < nodes.size(); i++) {
					var gcm = nodes.get(i);
					var raft = gcm.getRocks().getRaft();
					if (raft != null && raft.isWorkingLeader() && rebuiltField.getLong(gcm) > 0L)
						return i;
				}
				Thread.sleep(20);
			}
			Assertions.fail("3-node Raft GCM cluster did not elect ready leader in time");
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
		private @Nullable AsyncSocket socket;

		RawRaftClient(String name, int port) {
			super(name, new Config());
			this.port = port;
			AddFactoryHandle(LeaderIs.TypeId_, new ProtocolFactoryHandle<>(
					LeaderIs::new, p -> 0, TransactionLevel.None, DispatchMode.Critical));
			AddFactoryHandle(Login.TypeId_, new ProtocolFactoryHandle<>(
					Login::new, null, TransactionLevel.None, DispatchMode.Direct));
			AddFactoryHandle(Acquire.TypeId_, new ProtocolFactoryHandle<>(
					Acquire::new, null, TransactionLevel.None, DispatchMode.Direct));
			AddFactoryHandle(NormalClose.TypeId_, new ProtocolFactoryHandle<>(
					NormalClose::new, null, TransactionLevel.None, DispatchMode.Direct));
			AddFactoryHandle(Reduce.TypeId_, new ProtocolFactoryHandle<>(
					Reduce::new, this::onReduce, TransactionLevel.None, DispatchMode.Direct));
		}

		private long onReduce(Reduce rpc) {
			rpc.Result.setGlobalKey(rpc.Argument.getGlobalKey());
			rpc.Result.setState(rpc.Argument.getState());
			rpc.SendResult();
			return 0;
		}

		long connectAndLogin(int serverId) throws Exception {
			var connector = new Connector("127.0.0.1", port, false);
			getConfig().addConnector(connector);
			start();
			socket = connector.WaitReady();
			for (int attempt = 1; attempt <= 12; attempt++) {
				var login = new Login();
				login.Argument.setServerId(serverId);
				login.Argument.setInstanceId(serverId * 1000L + 1L);
				login.Argument.setGlobalCacheManagerHashIndex(0);
				login.getUnique().setRequestId(requestIds.incrementAndGet());
				login.setCreateTime(System.currentTimeMillis());
				login.setTimeout(15_000);
				Assertions.assertTrue(login.SendForWait(socket, 15_000).await(15_000));
				Assertions.assertFalse(login.isTimeout());
				if (login.getResultCode() != Zeze.Transaction.Procedure.RaftRetry) {
					Assertions.assertEquals(0L, login.getResultCode(), "raft login must succeed");
					return login.Result.getPermissionEpoch();
				}
				Thread.sleep(200);
			}
			Assertions.fail("raft login kept returning RaftRetry");
			return 0L;
		}

		Acquire acquire(Binary key, int state) throws Exception {
			Assertions.assertNotNull(socket);
			for (int attempt = 1; attempt <= 12; attempt++) {
				var rpc = new Acquire();
				rpc.Argument.setGlobalKey(key);
				rpc.Argument.setState(state);
				rpc.getUnique().setRequestId(requestIds.incrementAndGet());
				rpc.setCreateTime(System.currentTimeMillis());
				rpc.setTimeout(15_000);
				Assertions.assertTrue(rpc.SendForWait(socket, 15_000).await(15_000));
				Assertions.assertFalse(rpc.isTimeout());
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
	@Timeout(90)
	public void testLruCapacityNoSessionTableO1NormalCloseAndSweep(@TempDir Path tempDir) throws Exception {
		try (var cluster = new Cluster("lru_sweep", tempDir, null)) {
			int leaderIdx = cluster.waitLeaderIndex();
			var gcm = cluster.nodes.get(leaderIdx);
			int leaderPort = cluster.ports[leaderIdx];

			// 1. 验证 Global 表 LRU 容量默认从 GCMConfig.cacheCapacity 读取，且 setCacheCapacity 实时同步到底层 lruCache
			var globalTable = gcm.getGlobalStatesForTest();
			var lru = Objects.requireNonNull(globalTable.getLruCache());
			Assertions.assertEquals(new GCMConfig().cacheCapacity, globalTable.getCacheCapacity());
			Assertions.assertEquals(new GCMConfig().cacheCapacity, lru.getCapacity());
			gcm.setCacheCapacity(512);
			Assertions.assertEquals(512, globalTable.getCacheCapacity());
			Assertions.assertEquals(512, lru.getCapacity());

			// 2. A 获取 50 个 key 的 Modify；确认不创建任何 Session# 倒排表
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
				var storage = Objects.requireNonNull(gcm.getRocks().getStorage());
				for (String tblName : storage.getTableMap().keySet()) {
					Assertions.assertFalse(tblName.startsWith("Session#"),
							"Raft GCM must no longer create per-server Session# table: " + tblName);
				}

				// 3. A NormalClose：O(1) 逻辑释放
				Assertions.assertEquals(0L, clientA.normalClose(), "NormalClose must succeed in O(1)");

				// B 立刻拿走 key-0 的 Modify（无需 Reduce）
				var keepKey = new Binary("raft-k-0".getBytes(StandardCharsets.UTF_8));
				var acqB = clientB.acquire(keepKey, StateModify);
				Assertions.assertEquals(0L, acqB.getResultCode());
				Assertions.assertEquals(StateModify, acqB.Result.getState());

				// 4. 触发死记录后台清扫：其余 49 条死记录被回收，B 持有的 keepKey 完好保留
				long swept = gcm.triggerDeadKeySweepNowForTest();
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
			var gcm = cluster.nodes.get(leaderIdx);
			int leaderPort = cluster.ports[leaderIdx];
			Assertions.assertEquals(1024, gcm.getGlobalStatesForTest().getCacheCapacity());

			try (var clientA = new RawRaftClient("RaftRevoke.A", leaderPort);
				 var clientB = new RawRaftClient("RaftRevoke.B", leaderPort)) {
				long epochA = clientA.connectAndLogin(32001);
				clientB.connectAndLogin(32002);

				var key = new Binary("raft-revoking-key".getBytes(StandardCharsets.UTF_8));
				Assertions.assertEquals(0L, clientA.acquire(key, StateModify).getResultCode());

				var sessionsByEpochField = GlobalCacheManagerWithRaft.class.getDeclaredField("sessionsByEpoch");
				sessionsByEpochField.setAccessible(true);
				@SuppressWarnings("unchecked")
				var sessionsByEpoch = (LongConcurrentHashMap<Object>)sessionsByEpochField.get(gcm);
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
}
