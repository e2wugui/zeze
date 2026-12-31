package Zeze.Services;

import java.lang.reflect.Field;
import java.net.InetAddress;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import Zeze.Application;
import Zeze.Config;
import Zeze.Net.AsyncSocket;
import Zeze.Net.Binary;
import Zeze.Net.Connector;
import Zeze.Net.Service;
import Zeze.Net.TcpSocket;
import Zeze.Services.GlobalCoordinator.Acquire;
import Zeze.Services.GlobalCoordinator.KeepAlive;
import Zeze.Services.GlobalCoordinator.Login;
import Zeze.Services.GlobalCoordinator.ReLogin;
import Zeze.Services.GlobalCoordinator.Reduce;
import Zeze.Transaction.DispatchMode;
import Zeze.Transaction.GlobalAgent;
import Zeze.Transaction.Procedure;
import Zeze.Transaction.TransactionLevel;
import Zeze.Util.LongConcurrentHashMap;
import Zeze.Util.Task;
import demo.Module1.tflush;
import harness.Fast;
import harness.Regression;
import harness.FastServerIds;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import static Zeze.Services.GlobalCoordinatorConst.*;

/** Real transport/transaction counterparts of formal/cache-coherence; no external services. */
@Fast
@Timeout(60)
public class TestFormalCacheCoherence {

	private static final AtomicInteger nextId = new AtomicInteger(FastServerIds.TEST_FORMAL_CACHE_COHERENCE);

	private static Object field(Object obj, String name) throws Exception {
		Field f = obj.getClass().getDeclaredField(name);
		f.setAccessible(true);
		return f.get(obj);
	}

	private static void set(Object obj, String name, Object value) throws Exception {
		Field f = obj.getClass().getDeclaredField(name);
		f.setAccessible(true);
		f.set(obj, value);
	}

	private static final class Cluster implements AutoCloseable {
		final GlobalCoordinatorServer global = new GlobalCoordinatorServer();
		final int id = nextId.getAndIncrement();
		final int port;
		final List<Application> apps = new ArrayList<>();
		final List<RawClient> clients = new ArrayList<>();

		Cluster() throws Exception {
			this(400);
		}

		Cluster(int reduceBudget) throws Exception {
			Task.tryInitThreadPool();
			set(global.getGlobalConfig(), "maxNetPing", 100);
			set(global.getGlobalConfig(), "serverProcessTime", reduceBudget - 100);
			var globalConf = new Config();
			var globalDb = new Config.DatabaseConf();
			globalDb.setDatabaseType(Config.DbType.Memory);
			globalDb.setDatabaseUrl("formal_cache_coherence_" + id);
			globalConf.getDatabaseConfMap().put("", globalDb);
			global.start(InetAddress.getLoopbackAddress(), 0, globalConf);
			port = ((TcpSocket)field(global, "serverSocket")).getLocalInet().getPort();
		}

		App app() throws Exception {
			var conf = new Config();
			conf.setServerId(nextId.getAndIncrement());
			conf.setServiceManager("disable");
			conf.setDefaultTableConf(new Config.TableConf());
			conf.setCheckpointPeriod(1_000_000);
			conf.setGlobalCoordinatorHostNameOrAddress("127.0.0.1");
			conf.setGlobalCoordinatorPort(port);
			var db = new Config.DatabaseConf();
			db.setDatabaseUrl("formal_cache_coherence_" + id); // ALL apps in this deployment share this backend.
			conf.getDatabaseConfMap().put("", db);
			var app = new Application("FormalCacheCoherence" + conf.getServerId(), conf);
			var table = new tflush();
			app.addTable("", table);
			apps.add(app);
			app.start();
			return new App(app, table);
		}

		RawClient raw(int serverId) throws Exception {
			var client = new RawClient(port, serverId);
			clients.add(client);
			return client;
		}

		Object holder(int id) throws Exception {
			return ((LongConcurrentHashMap<?>)field(global, "sessions")).get(id);
		}

		@Override
		public void close() throws Exception {
			for (var app : apps)
				app.stop();
			for (var client : clients)
				client.stop();
			global.stop();
		}
	}

	private record App(Application app, tflush table) {
		void write(int value) {
			Assertions.assertEquals(Procedure.Success, app.newProcedure(() -> {
				table.getOrAdd(1L).setInt_1(value);
				return Procedure.Success;
			}, "FormalCacheCoherence.Write").call());
		}

		int read() {
			var result = new AtomicInteger(-1);
			Assertions.assertEquals(Procedure.Success, app.newProcedure(() -> {
				var bean = table.get(1L);
				result.set(bean == null ? -1 : bean.getInt_1());
				return Procedure.Success;
			}, "FormalCacheCoherence.Read").call());
			return result.get();
		}
	}

	private static final class RawClient extends Service {
		final BlockingQueue<Reduce> reduces = new LinkedBlockingQueue<>();
		final AsyncSocket socket;
		final long permissionEpoch;

		RawClient(int port, int id) throws Exception {
			this(port, id, false, 0L);
		}

		RawClient(int port, int id, boolean relogin, long permissionEpoch) throws Exception {
			super("FormalCacheRaw" + id, new Config());
			AddFactoryHandle(Login.TypeId_, new ProtocolFactoryHandle<>(Login::new, null, TransactionLevel.None, DispatchMode.Direct));
			AddFactoryHandle(ReLogin.TypeId_, new ProtocolFactoryHandle<>(ReLogin::new, null, TransactionLevel.None, DispatchMode.Direct));
			AddFactoryHandle(Acquire.TypeId_, new ProtocolFactoryHandle<>(Acquire::new, null, TransactionLevel.None, DispatchMode.Direct));
			AddFactoryHandle(KeepAlive.TypeId_, new ProtocolFactoryHandle<>(KeepAlive::new, null, TransactionLevel.None, DispatchMode.Direct));
			AddFactoryHandle(Reduce.TypeId_, new ProtocolFactoryHandle<>(Reduce::new, rpc -> {
				reduces.add(rpc);
				return 0;
			}, TransactionLevel.None, DispatchMode.Direct));
			var connector = new Connector("127.0.0.1", port, false);
			addConnector(connector);
			start();
			socket = connector.WaitReady();
			if (relogin) {
				var login = new ReLogin();
				login.Argument.serverId = id;
				login.Argument.permissionEpoch = permissionEpoch;
				login.SendForWait(socket, 5000).get();
				Assertions.assertEquals(0, login.getResultCode());
				this.permissionEpoch = login.Result.permissionEpoch;
			} else {
				var login = new Login();
				login.Argument.serverId = id;
				login.SendForWait(socket, 5000).get();
				Assertions.assertEquals(0, login.getResultCode());
				this.permissionEpoch = login.Result.permissionEpoch;
			}
		}

		Acquire acquire(Binary key, int state) throws Exception {
			var rpc = new Acquire(key, state);
			rpc.SendForWait(socket, 5000).get();
			return rpc;
		}

		Reduce reduce() throws Exception {
			return java.util.Objects.requireNonNull(reduces.poll(5, TimeUnit.SECONDS), "Reduce not delivered");
		}
	}

	private static boolean answer(Reduce reduce, int state, long code) {
		reduce.Result.globalKey = reduce.Argument.globalKey;
		reduce.Result.state = state;
		return reduce.trySendResultCode(code);
	}

	@Test
	public void testModifyHandoffFlushesBeforeOtherApplicationLoads() throws Exception {
		try (var cluster = new Cluster()) {
			var a = cluster.app();
			var b = cluster.app();
			a.write(11);
			Assertions.assertEquals(11, b.read());
			b.write(22);
			Assertions.assertEquals(22, a.read());
			a.write(33);
			Assertions.assertEquals(33, b.read());
		}
	}

	@Test
	public void testErrorReduceCannotAuthorizeConflictingWriter() throws Exception {
		try (var cluster = new Cluster()) {
			var a = cluster.raw(cluster.id);
			var b = cluster.raw(cluster.id + 100_000); // session-only id; no Application/cache directory.
			var key = new Binary(new byte[]{11});
			Assertions.assertEquals(0, a.acquire(key, StateModify).getResultCode());
			var request = new Acquire(key, StateModify);
			var future = request.SendForWait(b.socket, 5000);
			answer(a.reduce(), StateInvalid, ReduceErrorState);
			future.get();
			Assertions.assertEquals(AcquireModifyFailed, request.getResultCode());
			Assertions.assertEquals(StateInvalid, request.Result.state);
		}
	}

	@Test
	public void testReduceTimeoutAndLateDuplicateResponseDoNotGrant() throws Exception {
		try (var cluster = new Cluster()) {
			var a = cluster.raw(cluster.id);
			var b = cluster.raw(cluster.id + 100_000);
			var key = new Binary(new byte[]{12});
			Assertions.assertEquals(0, a.acquire(key, StateModify).getResultCode());
			var request = new Acquire(key, StateShare);
			var future = request.SendForWait(b.socket, 5000);
			var reduce = a.reduce();
			future.get(); // true server Reduce timeout; A has not relinquished anything.
			Assertions.assertEquals(AcquireShareFailed, request.getResultCode());
			Assertions.assertTrue(answer(reduce, StateInvalid, 0));
			Assertions.assertFalse(answer(reduce, StateInvalid, 0), "RPC CAS prevents sending the same result twice");
			new KeepAlive().SendForWait(a.socket, 5000).get(); // TCP round trip drains the stale reply.
			Assertions.assertEquals(AcquireModifyFailed, b.acquire(key, StateModify).getResultCode());
		}
	}

	@Test
	public void testAcquireTimeoutDiscardsLateSuccess() throws Exception {
		// Timer wheel granularity can coalesce 40ms and 400ms timeouts; keep the
		// server Reduce deadline well beyond the client timeout, so this is a late SUCCESS.
		try (var cluster = new Cluster(10_000)) {
			var a = cluster.raw(cluster.id);
			var b = cluster.raw(cluster.id + 100_000);
			var key = new Binary(new byte[]{13});
			a.acquire(key, StateModify);
			var rpc = new Acquire(key, StateModify);
			var callbacks = new AtomicInteger();
			var done = new java.util.concurrent.CountDownLatch(1);
			rpc.Send(b.socket, response -> {
				callbacks.incrementAndGet();
				done.countDown();
				return 0;
			}, 40);
			var reduce = a.reduce();
			Assertions.assertTrue(done.await(5, TimeUnit.SECONDS));
			Assertions.assertTrue(rpc.isTimeout());
			answer(reduce, StateInvalid, 0);
			// A new Acquire is serialized behind the old request; its response is a transport barrier.
			Assertions.assertEquals(AcquireModifyAlreadyIsModify, b.acquire(key, StateModify).getResultCode(),
					"the timed-out request must really have succeeded in the GlobalCoordinator ledger");
			Assertions.assertTrue(rpc.isTimeout(), "late success must not revive removed RPC context");
			Assertions.assertEquals(1, callbacks.get());
		}
	}

	@Test
	public void testDelayedOldCleanupDoesNotRevokeReLoginPermission() throws Exception {
		try (var cluster = new Cluster()) {
			var a = cluster.raw(cluster.id);
			var key = new Binary(new byte[]{14});
			a.acquire(key, StateModify);
			var holder = cluster.holder(cluster.id);
			long generation = (long)field(holder, "generation");
			a.socket.close();
			long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
			while ((long)field(holder, "sessionId") != 0 && System.nanoTime() < deadline)
				Thread.sleep(5);
			Assertions.assertEquals(0L, field(holder, "sessionId"));
			var a2 = new RawClient(cluster.port, cluster.id, true, a.permissionEpoch);
			cluster.clients.add(a2);
			var completed = new java.util.concurrent.CountDownLatch(1);
			var future = new GlobalCoordinatorServer.CountDownFuture();
			future.createOne();
			future.then(ignored -> completed.countDown());
			var release = GlobalCoordinatorServer.class.getDeclaredMethod("releaseAsync",
					holder.getClass(), Binary.class, GlobalCoordinatorServer.CountDownFuture.class, long.class);
			release.setAccessible(true);
			// Delay the real cleanup entry with its original captured token until after real ReLogin.
			release.invoke(cluster.global, holder, key, future, generation);
			Assertions.assertTrue(completed.await(5, TimeUnit.SECONDS));
			Assertions.assertEquals(StateModify, cluster.global.getKeyStateForTest(holder, key));
			Assertions.assertEquals(AcquireModifyAlreadyIsModify, a2.acquire(key, StateModify).getResultCode());
			var b = cluster.raw(cluster.id + 100_000);
			var acquire = new Acquire(key, StateModify);
			var result = acquire.SendForWait(b.socket, 5000);
			answer(a2.reduce(), StateInvalid, ReduceErrorState);
			result.get();
			Assertions.assertEquals(AcquireModifyFailed, acquire.getResultCode());
		}
	}

	@Test
	public void testReLoginPreservesLiveCachedPermission() throws Exception {
		try (var cluster = new Cluster()) {
			var a = cluster.app();
			a.write(41);
			var agent = ((GlobalAgent)a.app.getGlobalAgent()).getAgents()[0];
			long logins = agent.getLoginTimes().get();
			agent.connect().close();
			long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
			while (agent.getLoginTimes().get() == logins && System.nanoTime() < deadline)
				Thread.sleep(10);
			Assertions.assertTrue(agent.getLoginTimes().get() > logins);
			Assertions.assertEquals(41, a.read());
			Assertions.assertEquals(41, cluster.app().read());
		}
	}

	@Regression
	@Test
	@org.junit.jupiter.api.DisplayName("限制见证：模拟卡住的 checkpoint 可能超过 GlobalCoordinator 回收余量")
	public void testCheckpointBeforeHaltExceedsGlobalReclaimMargin() throws Exception {
		var config = new AchillesHeelConfig(100, 300, 60_000);
		long margin = config.globalDaemonTimeout - config.serverDaemonTimeout - config.serverReleaseTimeout;
		var deadlineField = Application.class.getDeclaredField("HALT_DEADLINE_MS");
		deadlineField.setAccessible(true);
		long deadline = deadlineField.getLong(null);
		Assertions.assertTrue(deadline > margin, "witness: current halt grace exceeds GlobalCoordinator safety margin");
		var entered = new java.util.concurrent.CountDownLatch(1);
		var release = new java.util.concurrent.CountDownLatch(1);
		var halted = new java.util.concurrent.CountDownLatch(1);
		var helper = Application.class.getDeclaredMethod("haltWithDeadline", long.class,
				Zeze.Util.Action0.class, Runnable.class);
		helper.setAccessible(true);
		try (var worker = java.util.concurrent.Executors.newSingleThreadExecutor()) {
			var future = worker.submit(() -> {
				try {
					helper.invoke(null, deadline, (Zeze.Util.Action0)() -> {
						entered.countDown();
						release.await(); // real helper, simulated stuck checkpoint, mock halt only.
					}, (Runnable)halted::countDown);
				} catch (Exception e) {
					throw new RuntimeException(e);
				}
			});
			try {
				Assertions.assertTrue(entered.await(5, TimeUnit.SECONDS));
				Assertions.assertFalse(halted.await(margin + 200, TimeUnit.MILLISECONDS),
						"GlobalCoordinator's entire safety margin has elapsed while helper still permits old process to live");
			} finally {
				release.countDown();
			}
			future.get(5, TimeUnit.SECONDS);
		}
		Assertions.assertEquals(0, halted.getCount());
		System.out.println("S6_HALT_BUDGET_WITNESS margin=" + margin + " haltGrace=" + deadline);
	}

	@Regression
	@Test
	@org.junit.jupiter.api.DisplayName("范式 D：停用 watchdog 超时回收后 ReLogin 永久拒绝并由数据库栅栏阻断旧写")
	public void testExpiredWatchdogRecoveryHasNoAutomaticPermissionFence() throws Exception {
		// Paradigm D (global-direct): even if A's watchdog is stopped to simulate a long
		// process suspension beyond GlobalCoordinator's reclaim deadline, GlobalCoordinator D-Direct revokes A's
		// permissionEpoch in _ZezeLeaseFence_ before releasing keys to B. When A resumes,
		// ReLogin is rejected with SessionRevoked (triggering immediate halt), and any
		// zombie Checkpoint flush is rejected by the database fence preserving B's write.
		try (var cluster = new Cluster()) {
			var a = cluster.app();
			var b = cluster.app();
			var aHaltedCode = new AtomicInteger();
			a.app.setHaltHandlerForTest(aHaltedCode::set);
			a.write(51);
			a.app.getAchillesHeelDaemon().stopAndJoin();
			var holder = cluster.holder(a.app.getConfig().getServerId());
			set(holder, "activeBootNanos", Zeze.Util.BootClock.bootTimeNanos() - TimeUnit.SECONDS.toNanos(1_000));
			var daemon = GlobalCoordinatorServer.class.getDeclaredMethod("achillesHeelDaemon");
			daemon.setAccessible(true);
			daemon.invoke(cluster.global);
			// Wait for D-Direct revoke and O(1) logical release to finish, then obtain B's real Modify.
			long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
			while (!"REVOKED".equals(field(holder, "leaseState").toString()) && System.nanoTime() < deadline)
				Thread.sleep(5);
			Assertions.assertEquals("REVOKED", field(holder, "leaseState").toString());
			b.write(52);
			b.app.checkpointRun();
			// Wait until A's ReLogin is rejected with SessionRevoked and triggers halt.
			deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
			while (!a.app.isHalted() && System.nanoTime() < deadline)
				Thread.sleep(10);
			Assertions.assertTrue(a.app.isHalted(), "Revoked GS A must halt upon ReLogin rejection");
			// Even if A attempts a zombie write or checkpoint, it is blocked and B's value stays 52.
			Assertions.assertThrows(Application.LeaseHaltedError.class, () -> a.app.checkpointRun());
			Assertions.assertEquals(52, b.read());
			Assertions.assertEquals(52, java.util.Objects.requireNonNull(b.table.selectFromDatabase(1L)).getInt_1());
			Assertions.assertThrows(Application.LeaseHaltedError.class, a.app::stop);
			Assertions.assertEquals(Application.StartState.eStopped, a.app.getStartState());
		}
	}
}
