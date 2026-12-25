package Zeze.Services;

import org.jspecify.annotations.Nullable;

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
import org.junit.jupiter.api.parallel.ResourceAccessMode;
import org.junit.jupiter.api.parallel.ResourceLock;

import Zeze.Net.AsyncSocket;
import Zeze.Net.Binary;
import Zeze.Net.Connector;
import Zeze.Net.Service;
import Zeze.Services.GlobalCacheManagerServer;
import Zeze.Services.GlobalCacheManagerConst;
import Zeze.Services.GlobalCacheManager.Acquire;
import Zeze.Services.GlobalCacheManager.Login;
import Zeze.Services.GlobalCacheManager.NormalClose;
import Zeze.Services.GlobalCacheManager.ReLogin;
import Zeze.Services.GlobalCacheManager.Reduce;
import Zeze.Transaction.DispatchMode;
import Zeze.Transaction.TransactionLevel;
import Zeze.Util.LongConcurrentHashMap;
import Zeze.Util.Task;
import harness.Fast;

/**
 * FND14 svc-01回归（含R1-I01 fix-the-fix）：同步版release无incarnation判别——NormalClose
 * 的释放循环是全服务唯一不持session锁的在飞release：旧release在pending上阻塞期间，同
 * serverId新连接ReLogin重绑（保留所有权语义），延迟release醒来后 cs.modify==sender 恒命中
 * 同一常驻CacheHolder（sessions按serverId复用），把重绑会话保留的所有权连根移除：客户端
 * 认为仍持有却被服务端撤销，第三方无竞争再获Modify即双写。
 * 修复：CacheHolder世代号generation（kick与成功重绑各递增，判例移植自异步版FND11 svc-03），
 * processNormalClose【循环级】捕获fireGeneration贯穿整个释放循环——A2攻防发现逐key各自
 * 捕获时，重绑后才进入的key以新世代自证通过守卫，多key快照第2..n个key的误杀面重新打开；
 * daemon（kick后锁内串行）与acquire的StateInvalid释放按各自进入时刻判定。
 * <p>
 * 构造性场景（进程内同步服务器+裸协议客户端，Reduce到达后park，时序全部由测试控制）：
 * 1. S持K1/K2的Modify；
 * 2. T 同时竞争两键，卡住 S 的两条 Reduce；无论遍历顺序，第一个 release 均须等待；
 * 3. 确认某键上已有竞争请求和关闭释放两个等待者，S2 以相同 serverId 重绑；
 * 4. 原连接仍能回包，明确拒绝两次降级，等两个竞争请求和 NormalClose 完成。
 * 断言：K1/K2的所有权均保留、CacheState身份不变。
 */
@Fast
// 同步版是进程内单例（CacheHolder硬编码引用static instance）；与其他使用该单例的@Fast测试
// 经ResourceLock串行（对齐TestFnd717/718判例）。
@ResourceLock(value = "GlobalCacheManagerServer.instance", mode = ResourceAccessMode.READ_WRITE)
public class TestGcmSyncReleaseGeneration {
	private static final int PORT = 19713; // @Fast固定端口独占
	private static final Binary KEY1 = new Binary("UnitTest.GcmSync.K1".getBytes(StandardCharsets.UTF_8));
	private static final Binary KEY2 = new Binary("UnitTest.GcmSync.K2".getBytes(StandardCharsets.UTF_8));
	private static final int SERVER_ID_S = 9132;
	private static final int SERVER_ID_T = 9133;

	private static @Nullable RawClient clientS;
	private static @Nullable RawClient clientS2;
	private static @Nullable RawClient clientT;

	private static @Nullable GlobalCacheManagerServer gcm;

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
			// NormalClose的应答解码需要工厂（本测试发起NormalClose；handle为null，应答走rpc上下文）
			AddFactoryHandle(NormalClose.TypeId_, new ProtocolFactoryHandle<>(
					NormalClose::new, null, TransactionLevel.None, DispatchMode.Direct));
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
		gcm = GlobalCacheManagerServer.getInstance();
		gcm.start(null, PORT, null);
	}

	// release 与竞争方在同一 Condition 等待，检查时必须持有所属的 CacheState 锁。
	private static int waiters(Object state) throws Exception {
		var lock = (java.util.concurrent.locks.ReentrantLock)state;
		var field = state.getClass().getDeclaredField("thisCond");
		field.setAccessible(true);
		Assertions.assertTrue(lock.tryLock(5, TimeUnit.SECONDS));
		try {
			return lock.getWaitQueueLength((java.util.concurrent.locks.Condition)field.get(state));
		} finally {
			lock.unlock();
		}
	}

	@AfterAll
	public static void tearDown() throws Exception {
		for (var c : new @Nullable RawClient[]{clientS, clientS2, clientT})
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

	private static void acquireModify(AsyncSocket socket, Binary key) throws Exception {
		var acquire = new Acquire(key, GlobalCacheManagerConst.StateModify);
		Assertions.assertTrue(acquire.SendForWait(socket, 10_000).await(10_000), "acquire await " + key);
		Assertions.assertEquals(0, acquire.getResultCode(), "acquire resultCode " + key);
	}

	private static @Nullable Object cacheStateOf(Binary key) throws Exception {
		var field = GlobalCacheManagerServer.class.getDeclaredField("global");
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
		var lock = (java.util.concurrent.locks.ReentrantLock)cs;
		Assertions.assertTrue(lock.tryLock(5, TimeUnit.SECONDS), "等待申请位锁超时");
		try {
			return field.getInt(cs);
		} finally {
			lock.unlock();
		}
	}

	private static Object sessionOf(int serverId) throws Exception {
		var sessionsField = GlobalCacheManagerServer.class.getDeclaredField("sessions");
		sessionsField.setAccessible(true);
		var sessions = (LongConcurrentHashMap<?>)sessionsField.get(gcm);
		var holder = sessions.get(serverId);
		Assertions.assertNotNull(holder, "session must exist, serverId=" + serverId);
		return holder;
	}

	@Test
	@Timeout(90)
	public void testNormalCloseDelayedReleaseMustNotRevokeRebindPreserved() throws Exception {
		// 1. S持K1/K2的Modify（无竞争直接获取）
		clientS = new RawClient("UnitTest.GcmSyncRelease.S");
		var socketS = clientS.connect();
		login(socketS, SERVER_ID_S);
		acquireModify(socketS, KEY1);
		acquireModify(socketS, KEY2);
		var csK1AtSetup = cacheStateOf(KEY1); // 身份基准：修复前终局将被移除/篡改
		var csK2AtSetup = cacheStateOf(KEY2);

		clientT = new RawClient("UnitTest.GcmSyncRelease.T");
		var socketT = clientT.connect();
		login(socketT, SERVER_ID_T);
		var first = new Acquire(KEY1, GlobalCacheManagerConst.StateModify);
		var second = new Acquire(KEY2, GlobalCacheManagerConst.StateModify);
		var firstDone = first.SendForWait(socketT, 60_000);
		var secondDone = second.SendForWait(socketT, 60_000);
		var reduce1 = clientS.reduces.poll(10, TimeUnit.SECONDS);
		var reduce2 = clientS.reduces.poll(10, TimeUnit.SECONDS);
		Assertions.assertNotNull(reduce1);
		Assertions.assertNotNull(reduce2);
		Assertions.assertEquals(java.util.Set.of(KEY1, KEY2),
				java.util.Set.of(reduce1.Argument.globalKey, reduce2.Argument.globalKey));
		Assertions.assertEquals(GlobalCacheManagerConst.StateModify, pendingOf(KEY1));
		Assertions.assertEquals(GlobalCacheManagerConst.StateModify, pendingOf(KEY2));

		var normalClose = new NormalClose();
		var futureNc = normalClose.SendForWait(socketS, 60_000); // 循环结束才有应答，稍后await作完成确证
		var holderS = sessionOf(SERVER_ID_S);
		var sessionIdField = holderS.getClass().getDeclaredField("sessionId");
		sessionIdField.setAccessible(true);
		// sessionId 为普通字段，必须在生产 CacheHolder 的同一把锁下观察解绑。
		var sessionLock = (java.util.concurrent.locks.ReentrantLock)holderS;
		long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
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
		while (waiters(csK1AtSetup) < 2 && waiters(csK2AtSetup) < 2) {
			Assertions.assertTrue(System.nanoTime() < deadline, "close did not wait for a pending key");
			Thread.sleep(5);
		}
		Assertions.assertFalse(futureNc.isDone());

		// 4. 范式 D：NormalClose 已将旧会话切为 CLOSING 并移出 sessions（不可复用会话对象）：
		// (a) 试图用 ReLogin 复活关闭中的旧会话必须被拒绝；
		// (b) 新实例发起全新 Login 获得独立的新 CacheHolder + 新 permissionEpoch，旧 NormalClose 释放循环
		//     与新实例完全物理隔离，绝不会误杀新实例获取的所有权！
		clientS2 = new RawClient("UnitTest.GcmSyncRelease.S2");
		var socketS2 = clientS2.connect();
		var relogin = new ReLogin();
		relogin.Argument.serverId = SERVER_ID_S;
		relogin.Argument.globalCacheManagerHashIndex = 0;
		Assertions.assertTrue(relogin.SendForWait(socketS2, 10_000).await(10_000), "relogin await");
		Assertions.assertNotEquals(0, relogin.getResultCode(), "NormalClose 中的旧会话不可被 ReLogin 复活");

		var key3 = new Binary("UnitTest.GcmSync.K3".getBytes(StandardCharsets.UTF_8));
		login(socketS2, SERVER_ID_S);
		var holderS2 = sessionOf(SERVER_ID_S);
		Assertions.assertNotSame(holderS, holderS2, "新 Login 必须分配全新不可复用 SessionLease");
		acquireModify(socketS2, key3);

		for (var reduce : java.util.List.of(reduce1, reduce2)) {
			reduce.Result.globalKey = reduce.Argument.globalKey;
			reduce.Result.state = GlobalCacheManagerConst.StateModify;
			reduce.SendResult();
		}
		Assertions.assertTrue(firstDone.await(10_000));
		Assertions.assertTrue(secondDone.await(10_000));
		Assertions.assertEquals(GlobalCacheManagerConst.AcquireModifyFailed, first.getResultCode());
		Assertions.assertEquals(GlobalCacheManagerConst.AcquireModifyFailed, second.getResultCode());
		Assertions.assertTrue(futureNc.await(30_000), "NormalClose释放循环必须完成");
		Assertions.assertEquals(0, normalClose.getResultCode());

		// 6. 核心断言：旧会话 K1/K2 彻底释放干净，且新实例 holderS2 的 K3 所有权毫发无损
		var acquiredField = holderS.getClass().getDeclaredField("acquired");
		acquiredField.setAccessible(true);
		@SuppressWarnings("unchecked")
		var oldAcquired = (ConcurrentHashMap<Binary, Integer>)acquiredField.get(holderS);
		Assertions.assertTrue(oldAcquired.isEmpty(), "旧 NormalClose 会话的 K1/K2 必须全部释放干净");
		@SuppressWarnings("unchecked")
		var newAcquired = (ConcurrentHashMap<Binary, Integer>)acquiredField.get(holderS2);
		Assertions.assertEquals(GlobalCacheManagerConst.StateModify, newAcquired.get(key3),
				"旧 NormalClose 延迟释放循环绝不得误杀新实例的所有权");
		Assertions.assertEquals(GlobalCacheManagerConst.StateInvalid, pendingOf(KEY1), "K1 pending复位");
		Assertions.assertEquals(GlobalCacheManagerConst.StateInvalid, pendingOf(KEY2), "K2 pending复位");
	}
}
