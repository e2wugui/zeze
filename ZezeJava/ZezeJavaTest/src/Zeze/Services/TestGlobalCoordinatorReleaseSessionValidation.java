package Zeze.Services;

import static Zeze.Services.GlobalCoordinatorConst.*;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Field;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicLongFieldUpdater;
import org.jspecify.annotations.Nullable;

import Zeze.Config;
import Zeze.Net.AsyncSocket;
import Zeze.Net.Binary;
import Zeze.Net.Connector;
import Zeze.Net.Service;
import Zeze.Services.GlobalCoordinator.Acquire;
import Zeze.Services.GlobalCoordinator.Login;
import Zeze.Services.GlobalCoordinator.ReLogin;
import Zeze.Services.GlobalCoordinator.Reduce;
import Zeze.Transaction.DispatchMode;
import Zeze.Transaction.TransactionLevel;
import Zeze.Util.AbstractAsyncLock;
import Zeze.Util.BootClock;
import Zeze.Util.LongConcurrentHashMap;
import Zeze.Util.Task;
import harness.Fast;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * 验证普通版 GlobalCoordinatorServer.releaseAsync 在并发转换（StateShare/StateModify）与空闲路径下
 * 统一执行 sender.lock() 内的全量会话复核：
 * 1. 健康同连接在并发转换期间发起主动释放，仍安全返回 rc=0 与当前持有态且不破坏所有权；
 * 2. 租约过期会话在并发转换期间到达 releaseAsync，必须触发 freezeAndRevokeLease 并返回 SessionRevoked；
 * 3. 会话处于 reclaimPending（无论并发转换或空闲路径）时拒绝释放并返回 GlobalReclaiming，不提前移除所有权；
 * 4. 世代/连接绑定失配返回 BindConflict；
 * 5. 主权威失效时返回 GlobalNotLeader。
 */
@Fast
@Timeout(60)
public class TestGlobalCoordinatorReleaseSessionValidation {
	@BeforeAll
	public static void initPool() {
		Task.tryInitThreadPool();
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

	private static final class RawClient extends Service implements AutoCloseable {
		private final Connector connector;
		final BlockingQueue<Reduce> parkedReduces = new LinkedBlockingQueue<>();
		private final boolean parkReduce;

		RawClient(String name, int port, boolean parkReduce) {
			super(name, (Config)null);
			this.parkReduce = parkReduce;
			AddFactoryHandle(Login.TypeId_, new ProtocolFactoryHandle<>(
					Login::new, null, TransactionLevel.None, DispatchMode.Direct));
			AddFactoryHandle(ReLogin.TypeId_, new ProtocolFactoryHandle<>(
					ReLogin::new, null, TransactionLevel.None, DispatchMode.Direct));
			AddFactoryHandle(Acquire.TypeId_, new ProtocolFactoryHandle<>(
					Acquire::new, null, TransactionLevel.None, DispatchMode.Direct));
			AddFactoryHandle(Reduce.TypeId_, new ProtocolFactoryHandle<>(
					Reduce::new, this::onReduce, TransactionLevel.None, DispatchMode.Direct));
			connector = new Connector("127.0.0.1", port, false);
			getConfig().addConnector(connector);
		}

		private long onReduce(Reduce rpc) {
			if (parkReduce) {
				parkedReduces.add(rpc);
				return 0;
			}
			rpc.Result.globalKey = rpc.Argument.globalKey;
			rpc.Result.state = StateInvalid;
			rpc.SendResultCode(0);
			return 0;
		}

		AsyncSocket connectAndLogin(int serverId) throws Exception {
			start();
			var so = connector.WaitReady();
			var login = new Login();
			login.Argument.serverId = serverId;
			login.Argument.globalCoordinatorHashIndex = 0;
			login.Argument.shardCount = 1;
			assertTrue(login.SendForWait(so, 10_000).await(10_000), "login await");
			assertFalse(login.isTimeout(), "login timeout");
			assertEquals(0, login.getResultCode(), "login rc");
			return so;
		}

		@Override
		public void close() throws Exception {
			stop();
		}
	}

	private static Object sessionOf(GlobalCoordinatorServer server, int serverId) throws Exception {
		Field f = GlobalCoordinatorServer.class.getDeclaredField("sessions");
		f.setAccessible(true);
		var sessions = (LongConcurrentHashMap<?>)f.get(server);
		var holder = sessions.get(serverId);
		assertNotNull(holder, "session must exist for serverId=" + serverId);
		return holder;
	}

	private static GlobalCoordinatorServer.CacheState cacheStateOf(GlobalCoordinatorServer server, Binary key)
			throws Exception {
		var m = GlobalCoordinatorServer.class.getDeclaredMethod("getGlobal");
		m.setAccessible(true);
		var store = (GlobalStateStore)m.invoke(server);
		var cs = store.getIfPresent(key);
		assertNotNull(cs, "CacheState must exist for key=" + key);
		return cs;
	}

	private static GlobalLeaseCoordinator leaseCoordinatorOf(GlobalCoordinatorServer server) throws Exception {
		var m = GlobalCoordinatorServer.class.getDeclaredMethod("getLeaseCoordinator");
		m.setAccessible(true);
		return (GlobalLeaseCoordinator)m.invoke(server);
	}

	/** 占住 cs.lock，等待目标 RPC 的 releaseAsync 回调排进 readyQueue，再执行竞态注入并放锁。 */
	private static final class LockGate implements AutoCloseable {
		private final AbstractAsyncLock lock;
		private final ConcurrentLinkedQueue<?> readyQueue;
		private final CountDownLatch entered = new CountDownLatch(1);
		private final CountDownLatch release = new CountDownLatch(1);
		private final Thread holderThread;

		LockGate(GlobalCoordinatorServer.CacheState cs) throws Exception {
			this.lock = cs.lock;
			Field qf = AbstractAsyncLock.class.getDeclaredField("readyQueue");
			qf.setAccessible(true);
			this.readyQueue = (ConcurrentLinkedQueue<?>)qf.get(lock);
			this.holderThread = new Thread(() -> lock.enter(() -> {
				entered.countDown();
				try {
					release.await(15, TimeUnit.SECONDS);
				} catch (InterruptedException ignored) {
					Thread.currentThread().interrupt();
				}
			}), "release-validation-lock-gate");
			this.holderThread.setDaemon(true);
			this.holderThread.start();
			assertTrue(entered.await(5, TimeUnit.SECONDS), "LockGate failed to enter cs.lock");
		}

		void waitQueued() throws InterruptedException {
			long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
			while (readyQueue.isEmpty() && System.nanoTime() < deadline)
				Thread.sleep(5);
			assertFalse(readyQueue.isEmpty(), "expected releaseAsync callback queued on cs.lock.readyQueue");
		}

		void open() {
			release.countDown();
		}

		@Override
		public void close() throws InterruptedException {
			release.countDown();
			holderThread.join(5_000);
		}
	}

	private static void setIntField(Object target, String name, int value) throws Exception {
		var f = target.getClass().getDeclaredField(name);
		f.setAccessible(true);
		f.setInt(target, value);
	}

	@Test
	public void testPendingTransitionHealthyReleaseAndInvalidSessionRejections() throws Exception {
		var dbUrl = "mem_release_val_" + UUID.randomUUID();
		var server = new GlobalCoordinatorServer();
		setIntField(server.getGlobalConfig(), "maxNetPing", 2000);
		setIntField(server.getGlobalConfig(), "serverProcessTime", 15000);
		server.start(InetAddress.getLoopbackAddress(), 0, memoryDbConfig(dbUrl));
		int port = portOf(server);

		var key = new Binary("release.val.pending.key".getBytes(StandardCharsets.UTF_8));
		try (var clientA = new RawClient("RelValA", port, true);
		     var clientB = new RawClient("RelValB", port, false);
		     var clientC = new RawClient("RelValC", port, false);
		     var clientD = new RawClient("RelValD", port, false)) {

			var soA = clientA.connectAndLogin(101);
			var soB = clientB.connectAndLogin(102);
			var soC = clientC.connectAndLogin(103);
			var soD = clientD.connectAndLogin(104);

			// A 获取 Modify
			var acqA = new Acquire(key, StateModify);
			assertTrue(acqA.SendForWait(soA, 10_000).await(10_000));
			assertEquals(0, acqA.getResultCode());
			assertEquals(StateModify, acqA.Result.state);

			// B 发起 Acquire(StateShare)，A 的 Reduce 被 park，使 cs.acquireStatePending == StateShare
			var acqB = new Acquire(key, StateShare);
			var futureB = acqB.SendForWait(soB, 30_000);
			var reduceA = clientA.parkedReduces.poll(10, TimeUnit.SECONDS);
			assertNotNull(reduceA, "A must receive parked Reduce");
			assertEquals(StateShare, server.getPendingStateForTest(key));

			// 1. 健康会话在并发转换期间主动释放：不死锁、返回 rc=0 与当前真实状态、不改动所有权
			var healthyRelA = new Acquire(key, StateInvalid);
			assertTrue(healthyRelA.SendForWait(soA, 5_000).await(5_000));
			assertEquals(0, healthyRelA.getResultCode());
			assertEquals(StateModify, healthyRelA.Result.state);

			var healthyRelC = new Acquire(key, StateInvalid);
			assertTrue(healthyRelC.SendForWait(soC, 5_000).await(5_000));
			assertEquals(0, healthyRelC.getResultCode());
			assertEquals(StateInvalid, healthyRelC.Result.state);

			var cs = cacheStateOf(server, key);
			var holderC = sessionOf(server, 103);
			var holderD = sessionOf(server, 104);

			// 2. 并发转换期间 reclaimPending=true：必须返回 GlobalReclaiming 而非快捷 0
			var reclaimPendingField = holderC.getClass().getDeclaredField("reclaimPending");
			reclaimPendingField.setAccessible(true);
			try (var gate = new LockGate(cs)) {
				var relC = new Acquire(key, StateInvalid);
				var fRelC = relC.SendForWait(soC, 10_000);
				gate.waitQueued();
				reclaimPendingField.setBoolean(holderC, true);
				gate.open();
				assertTrue(fRelC.await(10_000));
				assertEquals(GlobalReclaiming, relC.getResultCode(),
						"reclaimPending session during pending transition must get GlobalReclaiming");
				assertEquals(StateInvalid, relC.Result.state);
			} finally {
				reclaimPendingField.setBoolean(holderC, false);
			}

			// 3. 并发转换期间连接世代变化（旧连接滞后请求）：必须返回 BindConflict 而非快捷 0
			var genUpdaterField = holderC.getClass().getDeclaredField("generationUpdater");
			genUpdaterField.setAccessible(true);
			@SuppressWarnings("unchecked")
			var genUpdater = (AtomicLongFieldUpdater<Object>)genUpdaterField.get(null);
			try (var gate = new LockGate(cs)) {
				var relC = new Acquire(key, StateInvalid);
				var fRelC = relC.SendForWait(soC, 10_000);
				gate.waitQueued();
				genUpdater.incrementAndGet(holderC);
				gate.open();
				assertTrue(fRelC.await(10_000));
				assertEquals(BindConflict, relC.getResultCode(),
						"stale generation release during pending transition must get BindConflict");
				assertEquals(StateInvalid, relC.Result.state);
			}

			// 4. 并发转换期间会话租约过期：必须触发 freezeAndRevokeLease 并返回 SessionRevoked（且不再快捷放行 0）
			var activeBootField = holderD.getClass().getDeclaredField("activeBootNanos");
			activeBootField.setAccessible(true);
			var leaseStateField = holderD.getClass().getDeclaredField("leaseState");
			leaseStateField.setAccessible(true);
			var holderDCast = (GlobalCoordinatorServer.CacheHolder)holderD;
			var getServerMethod = GlobalCoordinatorServer.class.getDeclaredMethod("getServer");
			getServerMethod.setAccessible(true);
			var serverService = (Service)getServerMethod.invoke(server);
			var serverSocketD = serverService.GetSocket(holderDCast.sessionId());
			assertNotNull(serverSocketD);
			var releaseAsyncMethod = GlobalCoordinatorServer.class.getDeclaredMethod(
					"releaseAsync", Acquire.class, GlobalCoordinatorServer.CacheHolder.class,
					long.class, long.class, GlobalStateStore.class);
			releaseAsyncMethod.setAccessible(true);
			var store = server.getGlobalStoreForTest();
			var relDoneD = new CountDownLatch(1);
			var captureRelD = new Acquire(key, StateInvalid) {
				@Override
				protected boolean sendResultCode(long code, @Nullable Binary result) {
					setResultCode(code);
					relDoneD.countDown();
					return true;
				}
			};
			captureRelD.setSender(serverSocketD);
			activeBootField.setLong(holderD, BootClock.bootTimeNanos() - TimeUnit.SECONDS.toNanos(1_000));
			releaseAsyncMethod.invoke(server, captureRelD, holderDCast, holderDCast.generation(), 1L, store);
			assertTrue(relDoneD.await(10, TimeUnit.SECONDS));
			assertEquals(SessionRevoked, captureRelD.getResultCode(),
					"expired session during pending transition must get SessionRevoked");
			assertEquals(StateInvalid, captureRelD.Result.state);
			assertEquals("REVOKED", leaseStateField.get(holderD).toString(),
					"expired release during pending transition must freeze and revoke the session");

			// 放行 A 的 Reduce，验证 B 正常拿到 StateShare
			reduceA.Result.globalKey = reduceA.Argument.globalKey;
			reduceA.Result.state = StateShare;
			reduceA.SendResultCode(0);
			assertTrue(futureB.await(10_000));
			assertEquals(0, acqB.getResultCode());
			assertEquals(StateShare, acqB.Result.state);
		} finally {
			server.stop();
		}
	}

	@Test
	public void testIdleReleaseRejectsReclaimPendingAndPreservesOwnership() throws Exception {
		var dbUrl = "mem_release_idle_reclaim_" + UUID.randomUUID();
		var server = new GlobalCoordinatorServer();
		server.start(InetAddress.getLoopbackAddress(), 0, memoryDbConfig(dbUrl));
		int port = portOf(server);

		var key = new Binary("release.val.idle.key".getBytes(StandardCharsets.UTF_8));
		try (var clientA = new RawClient("RelIdleA", port, false)) {
			var soA = clientA.connectAndLogin(201);
			var acqA = new Acquire(key, StateModify);
			assertTrue(acqA.SendForWait(soA, 10_000).await(10_000));
			assertEquals(0, acqA.getResultCode());

			var cs = cacheStateOf(server, key);
			var holderA = sessionOf(server, 201);
			var reclaimPendingField = holderA.getClass().getDeclaredField("reclaimPending");
			reclaimPendingField.setAccessible(true);

			// 空闲路径（acquireStatePending == StateInvalid）进入 cs.lock 前若会话已切入 reclaimPending，
			// 绝不可提前移除 Modify 所有权，必须返回 GlobalReclaiming。
			try (var gate = new LockGate(cs)) {
				var relA = new Acquire(key, StateInvalid);
				var fRelA = relA.SendForWait(soA, 10_000);
				gate.waitQueued();
				reclaimPendingField.setBoolean(holderA, true);
				gate.open();
				assertTrue(fRelA.await(10_000));
				assertEquals(GlobalReclaiming, relA.getResultCode());
				assertEquals(StateInvalid, relA.Result.state);
			} finally {
				reclaimPendingField.setBoolean(holderA, false);
			}

			// 所有权必须仍完整保留给 A
			assertEquals(holderA, cs.modify, "Modify ownership must be preserved when release rejected by reclaimPending");
		} finally {
			server.stop();
		}
	}

	@Test
	public void testPendingTransitionReleaseRejectsDeposedLeader() throws Exception {
		var dbUrl = "mem_release_depose_" + UUID.randomUUID();
		var server = new GlobalCoordinatorServer();
		setIntField(server.getGlobalConfig(), "maxNetPing", 2000);
		setIntField(server.getGlobalConfig(), "serverProcessTime", 15000);
		server.start(InetAddress.getLoopbackAddress(), 0, memoryDbConfig(dbUrl));
		int port = portOf(server);

		var key = new Binary("release.val.depose.key".getBytes(StandardCharsets.UTF_8));
		try (var clientA = new RawClient("RelDeposeA", port, true);
		     var clientB = new RawClient("RelDeposeB", port, false);
		     var clientC = new RawClient("RelDeposeC", port, false)) {

			var soA = clientA.connectAndLogin(301);
			var soB = clientB.connectAndLogin(302);
			var soC = clientC.connectAndLogin(303);

			var acqA = new Acquire(key, StateModify);
			assertTrue(acqA.SendForWait(soA, 10_000).await(10_000));
			assertEquals(0, acqA.getResultCode());

			var acqB = new Acquire(key, StateShare);
			acqB.SendForWait(soB, 30_000);
			var reduceA = clientA.parkedReduces.poll(10, TimeUnit.SECONDS);
			assertNotNull(reduceA);
			assertEquals(StateShare, server.getPendingStateForTest(key));

			var cs = cacheStateOf(server, key);
			var coord = leaseCoordinatorOf(server);
			var deadlineField = GlobalLeaseCoordinator.class.getDeclaredField("leaderLeaseDeadlineBootNanos");
			deadlineField.setAccessible(true);
			var leaderDeadline = (AtomicLong)deadlineField.get(coord);
			try (var gate = new LockGate(cs)) {
				var relC = new Acquire(key, StateInvalid);
				var fRelC = relC.SendForWait(soC, 10_000);
				gate.waitQueued();
				leaderDeadline.set(Long.MIN_VALUE);
				gate.open();
				assertTrue(fRelC.await(10_000));
				assertEquals(GlobalNotLeader, relC.getResultCode(),
						"deposed leader during pending transition must reject release with GlobalNotLeader");
				assertEquals(StateInvalid, relC.Result.state);
			}
		} finally {
			server.stop();
		}
	}
}
