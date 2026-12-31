package Zeze.Services;

import static Zeze.Services.GlobalCoordinatorConst.*;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.InetAddress;
import java.util.List;
import java.util.UUID;

import Zeze.Config;
import Zeze.Net.AsyncSocket;
import Zeze.Net.Binary;
import Zeze.Net.Connector;
import Zeze.Net.Service;
import Zeze.Services.GlobalCoordinator.Acquire;
import Zeze.Services.GlobalCoordinator.BReclaimParam;
import Zeze.Services.GlobalCoordinator.Login;
import Zeze.Services.GlobalCoordinator.ReLogin;
import Zeze.Services.GlobalCoordinator.Reclaim;
import Zeze.Services.GlobalCoordinator.Reduce;
import Zeze.Transaction.DispatchMode;
import Zeze.Transaction.TransactionLevel;
import Zeze.Util.Task;
import harness.Fast;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * 验证普通版 GlobalCoordinator Acquire 与 Reclaim 单键编码预算的统一约束：
 * 1. BReclaimParam.maxKeyBytesForLimit 与 fillBatch 精确对齐（跨 varint 阶跃边界零误差）；
 * 2. 服务端启动拒绝连 1 字节键都无法 Reclaim 的过小 InputBufferMaxProtocolSize；
 * 3. Acquire(Modify/Share) 精确放行上限内最大键并完成切主 Reclaim，超限 1 字节直接返回 AcquireKeyTooLarge；
 * 4. Acquire(StateInvalid) 释放不受上限阻挡。
 */
@Fast
@Timeout(60)
public class TestGlobalCoordinatorReclaimKeyCapacity {
	@BeforeAll
	public static void initPool() {
		Task.tryInitThreadPool();
	}

	private static Config memoryDbConfig(String dbUrl, int maxProtocolSize) {
		var cfg = new Config();
		cfg.getDatabaseConfMap().clear();
		var db = new Config.DatabaseConf();
		db.setName("");
		db.setDatabaseType(Config.DbType.Memory);
		db.setDatabaseUrl(dbUrl);
		cfg.getDatabaseConfMap().put("", db);
		cfg.getDefaultServiceConf().getSocketOptions().setInputBufferMaxProtocolSize(maxProtocolSize);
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

	private static final class RawClient extends Service implements AutoCloseable {
		private final Connector connector;

		RawClient(int port) {
			super("RawReclaimCapClient", (Config)null);
			AddFactoryHandle(Login.TypeId_, new ProtocolFactoryHandle<>(
					Login::new, null, TransactionLevel.None, DispatchMode.Direct));
			AddFactoryHandle(ReLogin.TypeId_, new ProtocolFactoryHandle<>(
					ReLogin::new, null, TransactionLevel.None, DispatchMode.Direct));
			AddFactoryHandle(Reclaim.TypeId_, new ProtocolFactoryHandle<>(
					Reclaim::new, null, TransactionLevel.None, DispatchMode.Direct));
			AddFactoryHandle(Acquire.TypeId_, new ProtocolFactoryHandle<>(
					Acquire::new, null, TransactionLevel.None, DispatchMode.Direct));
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
			var so = connector.GetReadySocket(5_000);
			assertNotNull(so);
			return so;
		}

		@Override
		public void close() throws Exception {
			stop();
		}
	}

	@Test
	public void testMaxKeyBytesMatchesFillBatchAcrossVarintBoundaries() {
		assertEquals(0, BReclaimParam.maxKeyBytesForLimit(96));
		assertEquals(0, BReclaimParam.maxKeyBytesForLimit(97));
		assertEquals(1, BReclaimParam.maxKeyBytesForLimit(98));
		assertEquals(31, BReclaimParam.maxKeyBytesForLimit(128));
		assertEquals(127, BReclaimParam.maxKeyBytesForLimit(96 + 128));
		assertEquals(127, BReclaimParam.maxKeyBytesForLimit(96 + 129));
		assertEquals(128, BReclaimParam.maxKeyBytesForLimit(96 + 130));

		// 验证每个代表性协议上限：maxKey 恰好可 fillBatch 成功，maxKey+1 必抛 IllegalArgumentException
		for (int limit : new int[]{98, 128, 224, 225, 226, 512, 1024, 16500}) {
			int maxKey = BReclaimParam.maxKeyBytesForLimit(limit);
			assertTrue(maxKey > 0);
			assertEquals(1, new BReclaimParam().fillBatch(List.of(new Binary(new byte[maxKey])), 0, limit));
			assertThrows(IllegalArgumentException.class,
					() -> new BReclaimParam().fillBatch(List.of(new Binary(new byte[maxKey + 1])), 0, limit));
			assertTrue(BReclaimParam.minPacketSizeForKey(maxKey) <= limit);
		}
	}

	@Test
	public void testFailedStartupPreservesLiveTerm() throws Exception {
		String tag = UUID.randomUUID().toString();
		String dep = "dep-start-" + tag;
		String url = "mem_start_" + tag;
		var cp = new InMemoryLeaseControlPlane();
		var active = new GlobalCoordinatorServer();
		var candidate = new GlobalCoordinatorServer();
		for (var server : List.of(active, candidate)) {
			server.setShardMeta(dep, 0, 1, "local");
			server.setLeaseControlPlane(cp);
		}
		var ip = InetAddress.getLoopbackAddress();
		try {
			active.start(ip, 0, memoryDbConfig(url, 4096));
			long term = cp.getCurrentTerm(dep, 0);
			assertTrue(term > 0);
			assertThrows(IllegalArgumentException.class, () -> candidate.start(ip, 0,
					memoryDbConfig(url, BReclaimParam.RESERVED_BYTES + 1)));
			assertEquals(term, cp.getCurrentTerm(dep, 0));
			try (var occupied = new java.net.ServerSocket(0, 1, ip)) {
				var ex = assertThrows(IllegalStateException.class,
						() -> candidate.start(ip, occupied.getLocalPort(), memoryDbConfig(url, 4096)));
				assertTrue(ex.getCause() instanceof java.net.BindException);
			}
			assertEquals(term, cp.getCurrentTerm(dep, 0));
			candidate.start(ip, 0, memoryDbConfig(url, 4096));
			assertEquals(term + 1, cp.getCurrentTerm(dep, 0));
		} finally {
			candidate.stop();
			active.stop();
		}
	}

	@Test
	public void testInMemoryDeploymentKeepsFirstKeyBudget() {
		var cp = new InMemoryLeaseControlPlane();
		assertEquals(128, cp.bindDeployment("keys", 15_000, 20_000, 128));
		assertThrows(IllegalStateException.class, () -> cp.bindDeployment("keys", 15_000, 20_000, 127));
		assertEquals(128, cp.bindDeployment("keys", 15_000, 20_000, 256));
		assertEquals(64, cp.bindDeployment("other", 15_000, 20_000, 64));
	}

	@Test
	public void testServerStartRejectsTooSmallProtocolLimit() {
		String tag = UUID.randomUUID().toString();
		var server = new GlobalCoordinatorServer();
		server.setShardMeta("dep-tiny-" + tag, 0, 1, "local");
		server.setLeaseTimeouts(15_000, 20_000);
		assertThrows(IllegalArgumentException.class,
				() -> server.start(InetAddress.getLoopbackAddress(), 0,
						memoryDbConfig("mem_tiny_limit_" + tag, BReclaimParam.RESERVED_BYTES + 1)),
				"InputBufferMaxProtocolSize too small for even 1-byte key Reclaim must fail startup");
	}

	@Test
	public void testAcquireRejectsKeyExceedingReclaimBudgetAndAllowsMaxKeyReclaim() throws Exception {
		String tag = UUID.randomUUID().toString();
		String dbUrl = "mem_reclaim_cap_" + tag;
		String dep = "dep-reclaim-cap-" + tag;
		int limit = 256;
		int maxKeyBytes = BReclaimParam.maxKeyBytesForLimit(limit);
		assertEquals(158, maxKeyBytes);

		var maxKey = new Binary(new byte[maxKeyBytes]);
		var overKey = new Binary(new byte[maxKeyBytes + 1]);
		int serverId = 9401;
		long instanceId = 9401001L;
		long epoch;
		long term1;

		var s1 = new GlobalCoordinatorServer();
		s1.setShardMeta(dep, 0, 1, "local");
		s1.setLeaseTimeouts(15_000, 20_000);
		s1.setFenceSlotCount(16);
		s1.start(InetAddress.getLoopbackAddress(), 0, memoryDbConfig(dbUrl, limit));
		try (var c = new RawClient(portOf(s1))) {
			var so = c.connect();
			var login = new Login();
			login.Argument.serverId = serverId;
			login.Argument.globalCoordinatorHashIndex = 0;
			login.Argument.shardCount = 1;
			login.Argument.instanceId = instanceId;
			login.SendForWait(so, 5_000).await();
			assertEquals(0L, login.getResultCode());
			epoch = login.Result.permissionEpoch;
			term1 = login.Result.globalTerm;

			// 超出单键 Reclaim 上限 1 字节的键：Acquire(Modify) 与 Acquire(Share) 均立即拒绝 AcquireKeyTooLarge
			var overMod = new Acquire(overKey, StateModify);
			overMod.SendForWait(so, 5_000).await();
			assertEquals(AcquireKeyTooLarge, overMod.getResultCode());
			assertEquals(StateInvalid, overMod.Result.state);

			var overShare = new Acquire(overKey, StateShare);
			overShare.SendForWait(so, 5_000).await();
			assertEquals(AcquireKeyTooLarge, overShare.getResultCode());
			assertEquals(StateInvalid, overShare.Result.state);

			// StateInvalid 释放请求不被容量上限拒绝
			var overRel = new Acquire(overKey, StateInvalid);
			overRel.SendForWait(so, 5_000).await();
			assertEquals(0L, overRel.getResultCode());

			// 恰好等于单键 Reclaim 上限的键：正常授予 Modify
			var okMod = new Acquire(maxKey, StateModify);
			okMod.SendForWait(so, 5_000).await();
			assertEquals(0L, okMod.getResultCode());
			assertEquals(StateModify, okMod.Result.state);
		} finally {
			s1.stop();
		}

		// 切主重启进入 RECLAIM：获授 Modify 的边界最大键必然能够完成 Reclaim 重报
		var s2 = new GlobalCoordinatorServer();
		s2.setShardMeta(dep, 0, 1, "local");
		s2.setLeaseTimeouts(15_000, 20_000);
		s2.setFenceSlotCount(16);
		var error = assertThrows(IllegalStateException.class, () -> s2.start(
				InetAddress.getLoopbackAddress(), 0, memoryDbConfig(dbUrl, limit - 1)));
		assertTrue(error.getMessage().contains("Reclaim key capacity"));
		s2.start(InetAddress.getLoopbackAddress(), 0, memoryDbConfig(dbUrl, limit * 2));
		try (var c = new RawClient(portOf(s2))) {
			var so = c.connect();
			var rl = new ReLogin();
			rl.Argument.serverId = serverId;
			rl.Argument.globalCoordinatorHashIndex = 0;
			rl.Argument.shardCount = 1;
			rl.Argument.instanceId = instanceId;
			rl.Argument.permissionEpoch = epoch;
			rl.Argument.globalTerm = term1;
			rl.SendForWait(so, 5_000).await();
			assertEquals(0L, rl.getResultCode());
			assertTrue(rl.Result.needReclaim);
			assertEquals(term1 + 1, rl.Result.globalTerm);
			assertEquals(limit * 2, rl.Result.reclaimMaxBytes);

			var rc = new Reclaim();
			rc.Argument.serverId = serverId;
			rc.Argument.instanceId = instanceId;
			rc.Argument.permissionEpoch = epoch;
			rc.Argument.globalTerm = rl.Result.globalTerm;
			rc.Argument.globalCoordinatorHashIndex = 0;
			assertEquals(1, rc.Argument.fillBatch(List.of(maxKey), 0, rl.Result.reclaimMaxBytes));
			rc.SendForWait(so, 5_000).await();
			assertEquals(0L, rc.getResultCode());
			var larger = new Acquire(overKey, StateModify);
			larger.SendForWait(so, 5_000).await();
			assertEquals(AcquireKeyTooLarge, larger.getResultCode());
		} finally {
			s2.stop();
		}
	}
}
