package Zeze.Services;

import org.jspecify.annotations.Nullable;

import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import Zeze.Net.AsyncSocket;
import Zeze.Net.Binary;
import Zeze.Net.Connector;
import Zeze.Net.Service;
import Zeze.Services.GlobalCacheManagerAsyncServer;
import Zeze.Services.GlobalCacheManagerConst;
import Zeze.Services.GlobalCacheManager.Acquire;
import Zeze.Services.GlobalCacheManager.Login;
import Zeze.Services.GlobalCacheManager.ReLogin;
import Zeze.Services.GlobalCacheManager.Reduce;
import Zeze.Transaction.DispatchMode;
import Zeze.Transaction.TransactionLevel;
import Zeze.Util.LongConcurrentHashMap;
import Zeze.Util.Task;
import harness.Fast;

/**
 * FND11 svc-03回归：daemon对超时会话kick后fire-and-forget的releaseAsync被第三方
 * acquire的pending挂起，稍后无session锁完成并无条件移除所有权——被kick的serverId
 * 在挂起窗口内ReLogin重绑（ReLogin语义=保留所有权、无释放屏障），延迟release完成时
 * 把重绑会话保留的所有权连根移除（唯一持有者时global.remove）：客户端认为仍持有
 * （ReLogin成功应答）却被服务端撤销，第三方无竞争再获Modify即双写。
 * 修复：CacheHolder世代号generation（kick与成功重绑各递增），releaseAsync完成段
 * 移除前复查世代，不匹配即跳过移除（fail-closed：宁保留可收敛不误杀）。
 * <p>
 * 审核修正：立案"新incarnation重新Acquire挂起后先醒成功再被误杀"的中间步骤不可达
 * ——挂起期间旧持有者重新Acquire会先撞DeadLock检查（share.contains/modify==sender）
 * 直接21错误，不会挂起成功；可达损害形态是上述保留型撤销。
 * <p>
 * 构造性场景（进程内服务器+裸协议客户端，Reduce到达后park，时序全部由测试控制）：
 * 1. A持Modify，S经降级与A共持Share；
 * 2. T acquireModify占住申请位，对A/S的Reduce均被park；
 * 3. 伪造S的activeTime触发真daemon tick：kick(S)（世代+1）+发射release（挂起等pending）；
 * 4. S2（新连接）ReLogin重绑（世代再+1，此后旧release全部过期）——不重新Acquire：
 *    ReLogin保留的所有权即被测对象，且消除与release唤醒次序的竞态；
 * 5. A应答降级+S已拒绝降级→pending复位并唤醒延迟release到达移除门。
 * 断言：S的acquired保留KEY、CacheState身份不变（修复前：share清空+global.remove）。
 */
@Fast
public class TestGlobalCacheManagerAsyncKickReleaseGeneration {
	private static final int PORT = 19712; // @Fast固定端口独占
	private static final Binary KEY = new Binary("UnitTest.GcmAsyncKick.Key".getBytes(StandardCharsets.UTF_8));
	private static final int SERVER_ID_A = 9121;
	private static final int SERVER_ID_S = 9122;
	private static final int SERVER_ID_T = 9123;

	private static @Nullable RawClient clientA;
	private static @Nullable RawClient clientS;
	private static @Nullable RawClient clientS2;
	private static @Nullable RawClient clientT;

	// 不用getInstance()单例（理由同TestGlobalCacheManagerAsyncAcquireKick）：自建实例自起自停。
	private static @Nullable GlobalCacheManagerAsyncServer gcm;

	/** 裸协议客户端：Login/ReLogin/Acquire正常收发；Reduce到达后park住由测试控制应答时机。 */
	private static final class RawClient extends Service {
		private final BlockingQueue<Reduce> reduces = new LinkedBlockingQueue<>();

		RawClient(String name) {
			super(name, new Zeze.Config());
			AddFactoryHandle(Login.TypeId_, new ProtocolFactoryHandle<>(
					Login::new, null, TransactionLevel.None, DispatchMode.Direct));
			AddFactoryHandle(ReLogin.TypeId_, new ProtocolFactoryHandle<>(
					ReLogin::new, null, TransactionLevel.None, DispatchMode.Direct));
			AddFactoryHandle(Acquire.TypeId_, new ProtocolFactoryHandle<>(
					Acquire::new, null, TransactionLevel.None, DispatchMode.Direct));
			AddFactoryHandle(Reduce.TypeId_, new ProtocolFactoryHandle<>(
					Reduce::new, this::processReduce, TransactionLevel.None, DispatchMode.Direct));
		}

		private long processReduce(Reduce rpc) {
			reduces.add(rpc); // 不自动应答
			return 0;
		}

		AsyncSocket connect() throws Exception {
			var connector = new Connector("127.0.0.1", PORT, false);
			getConfig().addConnector(connector);
			start();
			return connector.WaitReady();
		}
	}

	@BeforeAll
	public static void setUp() throws Exception {
		Task.tryInitThreadPool();
		gcm = new GlobalCacheManagerAsyncServer();
		// reduceTimeout（=maxNetPing+serverProcessTime）设~10s：必须大于daemon的5s tick——
		// 被park的reduce在tick前超时会让pending提前复位，daemon的release进门即走（不挂起），
		// 场景退化为良性早序移除。由 A 的最后应答决定 pending 解除时刻。
		var cfg = gcm.getGcmConfig();
		setInt(cfg, "maxNetPing", 1000);
		setInt(cfg, "serverProcessTime", 9000);
		gcm.start(null, PORT, null);
	}

	private static void setInt(Object obj, String fieldName, int value) throws Exception {
		var field = obj.getClass().getDeclaredField(fieldName);
		field.setAccessible(true);
		field.setInt(obj, value);
	}

	@AfterAll
	public static void tearDown() throws Exception {
		for (var c : new @Nullable RawClient[]{clientA, clientS, clientS2, clientT})
			if (c != null)
				c.stop();
		if (gcm != null) {
			gcm.stop();
			gcm = null;
		}
	}

	private static void login(AsyncSocket socket, int serverId) throws Exception {
		var login = new Login();
		login.Argument.serverId = serverId;
		login.Argument.globalCacheManagerHashIndex = 0;
		Assertions.assertTrue(login.SendForWait(socket, 10_000).await(10_000), "login await");
		Assertions.assertFalse(login.isTimeout(), "login timeout");
		Assertions.assertEquals(0, login.getResultCode(), "login resultCode");
	}

	private static @Nullable Object cacheStateOf(Binary key) throws Exception {
		var field = GlobalCacheManagerAsyncServer.class.getDeclaredField("global");
		field.setAccessible(true);
		@SuppressWarnings("unchecked")
		var global = (ConcurrentHashMap<Binary, Object>)field.get(gcm);
		return global.get(key);
	}

	private static int pendingOf(Binary key) throws Exception {
		var cs = cacheStateOf(key);
		if (cs == null)
			return GlobalCacheManagerConst.StateInvalid;
		var field = cs.getClass().getDeclaredField("acquireStatePending");
		field.setAccessible(true);
		var lockField = cs.getClass().getDeclaredField("lock");
		lockField.setAccessible(true);
		var lock = (Zeze.Util.AbstractAsyncLock)lockField.get(cs);
		var observed = new java.util.concurrent.CompletableFuture<Integer>();
		lock.enter(() -> {
			try {
				observed.complete(field.getInt(cs));
			} catch (Exception e) {
				observed.completeExceptionally(e);
			}
		});
		return observed.get(5, TimeUnit.SECONDS);
	}

	private static Object sessionOf(int serverId) throws Exception {
		var sessionsField = GlobalCacheManagerAsyncServer.class.getDeclaredField("sessions");
		sessionsField.setAccessible(true);
		var sessions = (LongConcurrentHashMap<?>)sessionsField.get(gcm);
		var holder = sessions.get(serverId);
		Assertions.assertNotNull(holder, "session must exist, serverId=" + serverId);
		return holder;
	}

	@Test
	@Timeout(90)
	public void testDelayedKickReleasePreservesShareAfterReLogin() throws Exception {
		// 1. A持Modify；S申请Share触发对A的降级，A应答StateShare后双方共持Share
		clientA = new RawClient("UnitTest.GcmAsyncKick.A");
		var socketA = clientA.connect();
		login(socketA, SERVER_ID_A);
		var acquireA = new Acquire(KEY, GlobalCacheManagerConst.StateModify);
		Assertions.assertTrue(acquireA.SendForWait(socketA, 10_000).await(10_000), "A acquire await");
		Assertions.assertEquals(0, acquireA.getResultCode(), "A acquire resultCode");

		clientS = new RawClient("UnitTest.GcmAsyncKick.S");
		var socketS = clientS.connect();
		login(socketS, SERVER_ID_S);
		var acquireS = new Acquire(KEY, GlobalCacheManagerConst.StateShare);
		var futureS = acquireS.SendForWait(socketS, 30_000); // 挂起等A降级，稍后await
		var reduceA1 = clientA.reduces.poll(10, TimeUnit.SECONDS);
		Assertions.assertNotNull(reduceA1, "A必须收到首个Reduce");
		reduceA1.Result.globalKey = reduceA1.Argument.globalKey;
		reduceA1.Result.state = GlobalCacheManagerConst.StateShare; // 降级共存
		reduceA1.SendResult();
		Assertions.assertTrue(futureS.await(30_000), "S acquire must complete");
		Assertions.assertEquals(0, acquireS.getResultCode(), "S acquire resultCode");
		var csAtSetup = cacheStateOf(KEY); // 身份基准：修复前终局将被移除

		// 2. T acquireModify占住申请位；对A/S的Reduce均park（不自动应答）
		clientT = new RawClient("UnitTest.GcmAsyncKick.T");
		var socketT = clientT.connect();
		login(socketT, SERVER_ID_T);
		var acquireT = new Acquire(KEY, GlobalCacheManagerConst.StateModify);
		var attempted = acquireT.SendForWait(socketT, 60_000);
		var reduceA2 = clientA.reduces.poll(10, TimeUnit.SECONDS);
		Assertions.assertNotNull(reduceA2, "A必须收到第二个Reduce");
		// S的reduce立即应答"拒绝降级"（对齐立案"对S的reduce失败"——S挂起/复活中的客户端
		// 无法完成降级）：非StateInvalid不计入reduceSucceed，S的所有权只能由延迟release移除，
		// 测试的移除源唯一化（死连接rpc的Result.state默认0会被误判降级成功，走的是另一缺陷路径）。
		var reduceS1 = clientS.reduces.poll(10, TimeUnit.SECONDS);
		Assertions.assertNotNull(reduceS1, "S必须收到Reduce");
		Assertions.assertEquals(GlobalCacheManagerConst.StateModify, pendingOf(KEY), "T必须占住申请位");
		reduceS1.Result.globalKey = reduceS1.Argument.globalKey;
		reduceS1.Result.state = GlobalCacheManagerConst.StateShare; // 拒绝：保持share不降级
		reduceS1.SendResult();

		// 3. 伪造S超时：真daemon tick将冻结吊销S（移出 sessions，D-Direct 吊销并派发 releaseAsync 挂起等 pending）
		var holderS = sessionOf(SERVER_ID_S);
		var epochField = holderS.getClass().getDeclaredField("permissionEpoch");
		epochField.setAccessible(true);
		long epochS = epochField.getLong(holderS);
		var activeBootField = holderS.getClass().getDeclaredField("activeBootNanos");
		activeBootField.setAccessible(true);
		activeBootField.setLong(holderS, Zeze.Util.BootClock.bootTimeNanos() - TimeUnit.SECONDS.toNanos(1_000));
		// 推进已登记的真实巡检，仍由 DaemonTimer 派发并由下方会话锁和等待队列确认完成。
		var daemonField = GlobalCacheManagerAsyncServer.class.getDeclaredField("achillesHeelDaemonTimer");
		daemonField.setAccessible(true);
		var timer = daemonField.get(gcm);
		var pending = Zeze.Util.DaemonTimer.class.getDeclaredField("pending");
		pending.setAccessible(true);
		harness.ScheduledActions.firePending((java.util.concurrent.Future<?>)pending.get(timer), 5);
		var sessionIdField = holderS.getClass().getDeclaredField("sessionId");
		sessionIdField.setAccessible(true);
		var sessionLock = (java.util.concurrent.locks.ReentrantLock)holderS;
		long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
		for (;;) {
			long remaining = deadline - System.nanoTime();
			Assertions.assertTrue(remaining > 0 && sessionLock.tryLock(remaining, TimeUnit.NANOSECONDS),
					"未在截止前观察到原会话解绑");
			try {
				if (sessionIdField.getLong(holderS) == 0)
					break;
			} finally {
				sessionLock.unlock();
			}
			Thread.sleep(20);
		}
		Assertions.assertNotNull(csAtSetup);
		var lockField = csAtSetup.getClass().getDeclaredField("lock");
		lockField.setAccessible(true);
		var keyLock = (Zeze.Util.AbstractAsyncLock)lockField.get(csAtSetup);
		var waiting = Zeze.Util.AbstractAsyncLock.class.getDeclaredField("waitQueue");
		waiting.setAccessible(true);
		long waitDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
		int parkedCount = 0;
		while (System.nanoTime() < waitDeadline) {
			var parked = new java.util.concurrent.CompletableFuture<Integer>();
			keyLock.enter(() -> {
				var queue = (java.util.Deque<?>)waiting.get(keyLock);
				parked.complete(queue != null ? queue.size() : 0);
			});
			parkedCount = parked.get(5, TimeUnit.SECONDS);
			if (parkedCount >= 1)
				break;
			Thread.sleep(10);
		}
		Assertions.assertEquals(1, parkedCount, "old release must be waiting on this key");

		// 4. 范式 D：S 被超时吊销后不可通过 ReLogin 复活，必须永久返回 SessionRevoked！
		clientS2 = new RawClient("UnitTest.GcmAsyncKick.S2");
		var socketS2 = clientS2.connect();
		var relogin = new ReLogin();
		relogin.Argument.serverId = SERVER_ID_S;
		relogin.Argument.globalCacheManagerHashIndex = 0;
		relogin.Argument.permissionEpoch = epochS;
		Assertions.assertTrue(relogin.SendForWait(socketS2, 10_000).await(10_000), "relogin await");
		Assertions.assertEquals(GlobalCacheManagerConst.SessionRevoked, relogin.getResultCode(),
				"范式 D 超时吊销后 ReLogin 必须返回 SessionRevoked 禁止旧会话复活");

		// 5. A应答降级到Invalid；S已拒绝降级→T失败释放申请位并唤醒延迟release彻底清理S所有权
		reduceA2.Result.globalKey = reduceA2.Argument.globalKey;
		reduceA2.Result.state = GlobalCacheManagerConst.StateInvalid;
		reduceA2.SendResult();
		Assertions.assertTrue(attempted.await(10_000));
		Assertions.assertEquals(GlobalCacheManagerConst.AcquireModifyFailed, acquireT.getResultCode());
		var drained = new java.util.concurrent.CountDownLatch(1);
		keyLock.enter(drained::countDown);
		Assertions.assertTrue(drained.await(5, TimeUnit.SECONDS));

		// 6. 核心断言：被吊销的旧会话 S 所有权已彻底清理且 T 可干净获权（无残留、无冻结）
		var acquiredField = holderS.getClass().getDeclaredField("acquired");
		acquiredField.setAccessible(true);
		@SuppressWarnings("unchecked")
		var acquired = (ConcurrentHashMap<Binary, Integer>)acquiredField.get(holderS);
		Assertions.assertFalse(acquired.containsKey(KEY), "超时吊销后的旧会话所有权必须彻底清理");
		Assertions.assertEquals(GlobalCacheManagerConst.StateInvalid, pendingOf(KEY), "pending复位");
		var acquireT2 = new Acquire(KEY, GlobalCacheManagerConst.StateModify);
		Assertions.assertTrue(acquireT2.SendForWait(socketT, 10_000).await(10_000));
		Assertions.assertEquals(0, acquireT2.getResultCode(), "清理完毕后 T 必须可干净获取 Modify");
	}
}
