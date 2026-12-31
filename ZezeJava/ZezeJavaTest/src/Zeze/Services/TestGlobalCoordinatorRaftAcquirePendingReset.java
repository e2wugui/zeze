package Zeze.Services;

import static java.util.Objects.requireNonNull;

import org.jspecify.annotations.Nullable;

import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.FutureTask;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import Zeze.Builtin.GlobalCoordinatorWithRaft.Acquire;
import Zeze.Builtin.GlobalCoordinatorWithRaft.BCacheState;
import Zeze.Builtin.GlobalCoordinatorWithRaft.Login;
import Zeze.Builtin.GlobalCoordinatorWithRaft.Reduce;
import Zeze.Net.AsyncSocket;
import Zeze.Net.Binary;
import Zeze.Net.Connector;
import Zeze.Net.Selectors;
import Zeze.Raft.LeaderIs;
import Zeze.Raft.RaftRetryException;
import Zeze.Raft.RaftConfig;
import Zeze.Raft.RocksRaft.Table;
import Zeze.Services.GlobalCoordinatorConst;
import Zeze.Services.GlobalCoordinatorWithRaft;
import Zeze.Services.HandshakeClient;
import Zeze.Transaction.DispatchMode;
import Zeze.Transaction.TransactionLevel;
import Zeze.Util.LongConcurrentHashMap;
import Zeze.Util.Task;
import harness.Fast;
import harness.Regression;
import harness.ForkedJvm;

/**
 * FND-S1-3：raft GlobalCoordinator acquire把 transient 的 acquireStatePending 置位后，异常路径
 * （lockey.await上的中断、rocks IO异常等）无复位——Procedure回滚只撤销有日志的修改，
 * 共享bean的申请位永久停留Share/Modify：该key上后续acquire要么IllegalStateException
 * 要么永久park（procedure池线程泄漏），daemon的release也会永久await并停摆整个守护。
 * <p>
 * 构造性场景（3节点进程内raft GlobalCoordinator，时序全部由测试控制）：
 * 1. Peer A 登录leader并真实获取 KEY 的Modify（走raft提交）；
 * 2. Peer B 登录后，构造 B 的 Acquire(KEY, Share) 过程（直接驱动leader端私有acquireShare），
 *    B 占住申请位(StateShare)、向A发Reduce后park在 lockey.await()；
 * 3. 中断该过程线程（模拟任务超时看门狗/调度中断）——InterruptedException走Procedure回滚路径；
 * 4. 断言申请位复位为Invalid（修复前永久停留StateShare），且 release(A, KEY) 能正常完成
 * 而不是永久park（修复前daemon路径即在此冻结、守护停摆）。
 */
@Fast
@Regression
@ForkedJvm(timeoutSeconds = 390)
public class TestGlobalCoordinatorRaftAcquirePendingReset {

	private static final Binary KEY = new Binary("UnitTest.FND_S1_3.Key".getBytes(StandardCharsets.UTF_8));
	private static final Binary WARMUP_KEY = new Binary("UnitTest.FND_S1_3.WarmUp".getBytes(StandardCharsets.UTF_8));
	private static final int SERVER_ID_A = 9201;
	private static final int SERVER_ID_B = 9202;
	private static final String RAFT_NAME = "s13_global_test";

	// 3节点raft（Raft构造强制>=3），随机端口避免并行测试冲突；DbHome由Raft按节点名派生，收尾按实际值清理。
	private static int[] ports = new int[0];
	private static final ArrayList<GlobalCoordinatorWithRaft> nodes = new ArrayList<>();
	private static @Nullable GlobalCoordinatorWithRaft global; // leader
	private static int leaderPort;
	private static @Nullable Peer clientA;
	private static @Nullable Peer clientB;
	private static @Nullable Table<Binary, BCacheState> globalStates;
	private static final AtomicLong requestIds = new AtomicLong();

	/** 裸协议raft客户端：Login/Acquire正常收发；Reduce到达后park住由测试控制应答时机。 */
	private static final class Peer extends HandshakeClient {
		private final BlockingQueue<Reduce> reduces = new LinkedBlockingQueue<>();

		Peer(String name) {
			super(name, new Zeze.Config());
			// LeaderIs：raft服务端会向所有已握手的连接推送（重定向/通告），必须注册才能解码，
			// 否则连接被UnknownProtocol关闭（对齐Raft.Agent.NetClient的注册）。
			AddFactoryHandle(LeaderIs.TypeId_, new ProtocolFactoryHandle<>(
					LeaderIs::new, p -> 0, TransactionLevel.None, DispatchMode.Critical));
			AddFactoryHandle(Login.TypeId_, new ProtocolFactoryHandle<>(
					Login::new, null, TransactionLevel.None, DispatchMode.Direct));
			AddFactoryHandle(Acquire.TypeId_, new ProtocolFactoryHandle<>(
					Acquire::new, null, TransactionLevel.None, DispatchMode.Direct));
			AddFactoryHandle(Reduce.TypeId_, new ProtocolFactoryHandle<>(
					Reduce::new, this::processReduce, TransactionLevel.None, DispatchMode.Direct));
		}

		private long processReduce(Reduce rpc) {
			reduces.add(rpc); // 不自动应答
			return 0;
		}

		AsyncSocket connect(int port) throws Exception {
			// WaitReady()固定5s超时：全量负载下TCP连接+握手可能超时（TimeoutException，
			// 实测偶发），有界重试：失败连接remove+stop后重建（连接建立幂等）。
			for (int attempt = 1; ; ++attempt) {
				var connector = new Connector("127.0.0.1", port, false);
				getConfig().addConnector(connector);
				start();
				try {
					return connector.WaitReady();
				} catch (Exception e) { // 超时经Task.forceThrow sneaky-throw受检TimeoutException，编译期不可见
					if (!(e instanceof java.util.concurrent.TimeoutException) || attempt >= 6)
						throw e;
					getConfig().removeConnector(connector);
					connector.stop();
					//noinspection BusyWait
					Thread.sleep(200);
				}
			}
		}
	}

	@BeforeAll
	public static void setUp(@TempDir Path root) throws Exception {
		Task.tryInitThreadPool();
		// 进程内3节点raft+客户端共享Selectors，默认1个selector线程不够用（参见
		// GlobalCoordinatorServer.main的相同处理）
		int cpuCount = Runtime.getRuntime().availableProcessors();
		if (Selectors.getInstance().getCount() < cpuCount)
			Selectors.getInstance().add(cpuCount - Selectors.getInstance().getCount());
		ports = RaftTestPorts.GLOBAL_ACQUIRE.freePorts();
		var nodeNames = new ArrayList<String>();
		for (int i = 0; i < ports.length; i++) {
			// 每个节点独立的RaftConfig（FND8-42起构造器经derive副本联动，不再改写传入
			// 配置；保持每节点独立装载属防御性写法）
			var raftConf = RaftConfig.loadFromString(raftXmlString());
			for (var node : raftConf.getNodes().values())
				if (node.getPort() == ports[i])
					nodeNames.add(node.getName());
			raftConf.setDbHome(root.resolve("node-" + i).toString());
			nodes.add(new GlobalCoordinatorWithRaft(nodeNames.get(i), raftConf, new Zeze.Config()));
		}
		waitLeader();
		Assertions.assertNotNull(global, "3节点集群必须选出leader");

		var globalStatesField = GlobalCoordinatorWithRaft.class.getDeclaredField("globalStates");
		globalStatesField.setAccessible(true);
		@SuppressWarnings("unchecked")
		var table = (Table<Binary, BCacheState>)globalStatesField.get(global);
		globalStates = table;
		ensureLeaderReady();
	}

	@AfterAll
	public static void tearDown() throws Exception {
		if (clientA != null)
			clientA.stop();
		if (clientB != null)
			clientB.stop();
		for (var node : nodes)
			node.close();
		nodes.clear();
	}

	private static String raftXmlString() {
		var sb = new StringBuilder("""
				<?xml version="1.0" encoding="utf-8"?>
				<raft Name="%s">
				""".formatted(RAFT_NAME));
		for (int port : ports)
			sb.append("\t<node Host=\"127.0.0.1\" Port=\"").append(port).append("\"/>\n");
		return sb.append("</raft>\n").toString();
	}

	private static void waitLeader() throws InterruptedException {
		int leader = RaftClusterWait.awaitLeader(nodes.stream().map(GlobalCoordinatorWithRaft::getRocks).toList());
		global = nodes.get(leader);
		leaderPort = ports[leader];
	}

	/**
	 * 静默集群上，选举时写入的SetLeaderReadyEvent可能因初始发送被跳过（socket未ready/stale pending）
	 * 而搁置：leader保持当选但never-ready，waitLeaderReady()永久阻塞所有wire请求（Login/Acquire）。
	 * 用一个raft写强制触发trySendAppendEntries全量重发，解开搁置并等待ready。
	 */
	private static void ensureLeaderReady() throws Exception {
		var leader = requireNonNull(global);
		var raft = requireNonNull(leader.getRocks().getRaft());
		long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
		long rc = 0;
		while (!raft.isReadyLeader()) {
			Assertions.assertTrue(System.nanoTime() < deadline, "leader 未就绪，最后探针返回码=" + rc);
			rc = leader.getRocks().newProcedure(() -> {
				requireNonNull(globalStates).put(WARMUP_KEY, new BCacheState());
				return 0L;
			}).call();
			if (rc != Zeze.Transaction.Procedure.RaftRetry)
				Assertions.assertEquals(0, rc, "leader 写探针失败");
			if (!raft.isReadyLeader())
				Thread.sleep(200);
		}
	}

	private static void sendLogin(AsyncSocket socket, int serverId) throws Exception {
		// RaftRetry(-15)：静默集群leader漂移/选举窗口的瞬态应答，有界重试（对齐SM-raft族
		// sendLogin），每次重试用新Login（requestId唯一）。
		long lastCode = Long.MIN_VALUE;
		for (int attempt = 1; attempt <= 12; ++attempt) {
			var login = new Login();
			login.Argument.setServerId(serverId);
			login.Argument.setGlobalCoordinatorHashIndex(0);
			login.getUnique().setRequestId(requestIds.incrementAndGet());
			login.setCreateTime(System.currentTimeMillis()); // 不设置会被服务端判为RaftExpired(-17)
			login.setTimeout(15_000);
			Assertions.assertTrue(login.SendForWait(socket, 15_000).await(15_000), "login await");
			Assertions.assertFalse(login.isTimeout(), "login timeout");
			lastCode = login.getResultCode();
			if (lastCode != -15) {
				Assertions.assertEquals(0, lastCode, "login resultCode");
				return;
			}
			//noinspection BusyWait
			Thread.sleep(500);
		}
		Assertions.fail("login持续RaftRetry(-15)，lastCode=" + lastCode);
	}

	/**
	 * A的Modify-Acquire发送并断言成功。RaftRetry(-15)有界重试（对齐本类sendLogin；60轮压测
	 * round 12/15/30 偶中-15直断言rc==0误红）。-15=请求未raft应用，重试等价首次请求，
	 * Acquire协商幂等安全。每次重试用新Acquire（requestId唯一）。
	 */
	private static Acquire sendAcquireModify(AsyncSocket socket) throws Exception {
		return sendAcquire(socket, KEY, GlobalCoordinatorConst.StateModify);
	}

	private static Acquire sendAcquire(AsyncSocket socket, Binary key, int state) throws Exception {
		long lastCode = Long.MIN_VALUE;
		for (int attempt = 1; attempt <= 12; ++attempt) {
			var rpc = new Acquire();
			rpc.Argument.setGlobalKey(key);
			rpc.Argument.setState(state);
			rpc.getUnique().setRequestId(requestIds.incrementAndGet());
			rpc.setCreateTime(System.currentTimeMillis());
			rpc.setTimeout(15_000);
			Assertions.assertTrue(rpc.SendForWait(socket, 15_000).await(15_000), "A acquire await");
			Assertions.assertFalse(rpc.isTimeout(), "A acquire timeout");
			lastCode = rpc.getResultCode();
			if (lastCode != -15)
				return rpc;
			//noinspection BusyWait
			Thread.sleep(500);
		}
		Assertions.fail("A acquire持续RaftRetry(-15)，lastCode=" + lastCode);
		return null; // unreachable
	}

	/** 表读取必须在事务内进行（Table.get需要Transaction.getCurrent()），用只读procedure包一层。 */
	private static int pendingOf(Binary key) throws Exception {
		var pending = new int[1];
		Assertions.assertEquals(0, requireNonNull(global).getRocks().newProcedure(() -> {
			var cs = requireNonNull(globalStates).get(key);
			pending[0] = requireNonNull(cs, "持有中的记录不可消失").getAcquireStatePending();
			return 0L;
		}).call(), "读取 pending 事务失败");
		return pending[0];
	}

	private static Object sessionOf(int serverId) throws Exception {
		var sessionsField = GlobalCoordinatorWithRaft.class.getDeclaredField("sessions");
		sessionsField.setAccessible(true);
		var sessions = (LongConcurrentHashMap<?>)sessionsField.get(global);
		var holder = sessions.get(serverId);
		Assertions.assertNotNull(holder, "session must exist, serverId=" + serverId);
		return holder;
	}

	/** 取某会话在leader端的socket（Login后绑定），用于构造直接驱动服务端过程的rpc。 */
	private static AsyncSocket serverSocketOf(int serverId) throws Exception {
		var holder = sessionOf(serverId);
		var sessionIdField = holder.getClass().getDeclaredField("sessionId");
		sessionIdField.setAccessible(true);
		long sessionId = sessionIdField.getLong(holder);
		var socket = requireNonNull(requireNonNull(global).getRocks().getRaft()).getServer().GetSocket(sessionId);
		Assertions.assertNotNull(socket, "server socket of session " + serverId);
		return socket;
	}

	private static void waitPending(int expected, long timeoutMs, String message) throws Exception {
		long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs);
		while (System.nanoTime() < deadline) {
			if (pendingOf(KEY) == expected)
				return;
			//noinspection BusyWait
			Thread.sleep(20);
		}
		Assertions.assertEquals(expected, pendingOf(KEY), message);
	}

	/** 找三参release(CacheHolder,Binary,boolean)：测试自带newProcedure包装（保留call()返回码）。 */
	private static @Nullable Method findReleaseMethod() {
		for (var m : GlobalCoordinatorWithRaft.class.getDeclaredMethods()) {
			if (m.getName().equals("release") && m.getParameterCount() == 3
					&& m.getParameterTypes()[1] == Binary.class)
				return m;
		}
		return null;
	}

	private static GlobalCoordinatorWithRaft currentLeaderOr(GlobalCoordinatorWithRaft fallback) {
		for (var node : nodes)
			if (node.getRocks().isLeader())
				return node;
		return fallback; // 选举窗口中：先以fallback尝试，提交失败会以RaftRetry进入有界重试
	}

	/** release只用serverId；领导漂移到新节点后在其上重建A的持有者（sessions不跨节点复制）。 */
	private static Object newCacheHolderOn(GlobalCoordinatorWithRaft target, int serverId,
			Object holderTemplate) throws Exception {
		var ctor = holderTemplate.getClass().getDeclaredConstructor(
				GlobalCoordinatorWithRaft.class, int.class);
		ctor.setAccessible(true);
		return ctor.newInstance(target, serverId);
	}

	private static long epochOf(Object holder) throws Exception {
		var f = holder.getClass().getDeclaredField("permissionEpoch");
		f.setAccessible(true);
		return f.getLong(holder);
	}

	private static void checkRecreatedRecord(AsyncSocket client, AsyncSocket onServer) throws Exception {
		var leader = requireNonNull(global);
		var rocks = leader.getRocks();
		var table = requireNonNull(globalStates);
		var key = new Binary("Acquire.RecreatedRecord");
		var holder = requireNonNull(onServer.getUserState());
		long epoch = epochOf(holder);
		Assertions.assertEquals(0, sendAcquire(client, key, GlobalCoordinatorConst.StateModify).getResultCode());
		var locksField = GlobalCoordinatorWithRaft.class.getDeclaredField("locks");
		locksField.setAccessible(true);
		var lockey = ((GlobalLocks)locksField.get(leader)).get(key);
		var lockField = GlobalLockey.class.getDeclaredField("lock");
		var condField = GlobalLockey.class.getDeclaredField("cond");
		lockField.setAccessible(true);
		condField.setAccessible(true);
		var lock = (java.util.concurrent.locks.ReentrantLock)lockField.get(lockey);
		var cond = (java.util.concurrent.locks.Condition)condField.get(lockey);
		var original = new AtomicReference<BCacheState>();
		Assertions.assertEquals(0, rocks.newProcedure(() -> {
			var cs = requireNonNull(table.get(key));
			original.set(cs);
			cs.setAcquireStatePending(GlobalCoordinatorConst.StateRemoving);
			return 0L;
		}).call());
		var waiters = new ArrayList<FutureTask<Long>>();
		try {
			for (int state : new int[]{GlobalCoordinatorConst.StateShare, GlobalCoordinatorConst.StateModify}) {
				var rpc = new Acquire();
				rpc.Argument.setGlobalKey(key);
				rpc.Argument.setState(state);
				rpc.setSender(onServer);
				var method = GlobalCoordinatorWithRaft.class.getDeclaredMethod(
						state == GlobalCoordinatorConst.StateShare ? "acquireShare" : "acquireModify",
						Acquire.class, holder.getClass());
				method.setAccessible(true);
				var task = new FutureTask<Long>(() -> rocks.newProcedure(() -> {
					long rc = (long)method.invoke(leader, rpc, holder);
					// 即使实现回退也不提交对已被替换的记录的编辑。
					return rc == 0 ? Zeze.Transaction.Procedure.LogicError : rc;
				}).call());
				waiters.add(task);
				Thread.ofPlatform().daemon().start(task);
			}
			long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
			for (;;) {
				lockey.lock();
				try {
					if (lock.getWaitQueueLength(cond) == waiters.size())
						break;
				} finally {
					lockey.unlock();
				}
				Assertions.assertTrue(System.nanoTime() < deadline, "两个申请都应在旧记录上等待");
				Thread.sleep(10);
			}
			lockey.lock();
			try {
				original.get().setAcquireStatePending(GlobalCoordinatorConst.StateRemoved);
				Assertions.assertEquals(0, rocks.newProcedure(() -> {
					table.remove(key);
					return 0L;
				}).call());
				Assertions.assertEquals(0, rocks.newProcedure(() -> {
					var replacement = table.getOrAdd(key);
					Assertions.assertNotSame(original.get(), replacement);
					replacement.setModify(epoch);
					return 0L;
				}).call());
			} finally {
				lockey.unlock();
			}
		} finally {
			lockey.lock();
			try {
				original.get().setAcquireStatePending(GlobalCoordinatorConst.StateRemoved);
				lockey.pulseAll();
			} finally {
				lockey.unlock();
			}
		}
		for (var waiter : waiters)
			Assertions.assertEquals(Zeze.Transaction.Procedure.RaftRetry, waiter.get(10, TimeUnit.SECONDS));
		Assertions.assertEquals(GlobalCoordinatorConst.AcquireModifyAlreadyIsModify,
				sendAcquire(client, key, GlobalCoordinatorConst.StateModify).getResultCode());
	}

	private static void checkErrorReply(Peer owner, AsyncSocket ownerSocket, AsyncSocket requester,
			int ownerState, int requestedState) throws Exception {
		// 每个子用例独立测试一次完整 Reduce 往返：清除上一用例因 setError() 置位的防抖熔断时间
		var ownerOnServer = serverSocketOf(9203);
		var ownerHolder = requireNonNull(ownerOnServer.getUserState());
		long ownerEpoch = epochOf(ownerHolder);
		var lastErrField = ownerHolder.getClass().getDeclaredField("lastErrorTime");
		lastErrField.setAccessible(true);
		lastErrField.setLong(ownerHolder, 0L);
		var key = new Binary("ReduceReply." + ownerState + '.' + requestedState);
		Assertions.assertEquals(0, sendAcquire(ownerSocket, key, ownerState).getResultCode());
		var request = new Acquire();
		request.Argument.setGlobalKey(key);
		request.Argument.setState(requestedState);
		request.setSender(requester);
		var requesterHolder = requireNonNull(requester.getUserState());
		long requesterEpoch = epochOf(requesterHolder);
		var method = GlobalCoordinatorWithRaft.class.getDeclaredMethod(
				requestedState == GlobalCoordinatorConst.StateShare ? "acquireShare" : "acquireModify",
				Acquire.class, requesterHolder.getClass());
		method.setAccessible(true);
		var result = new FutureTask<Long>(() -> requireNonNull(global).getRocks().newProcedure(
				() -> (long)method.invoke(global, request, requesterHolder)).call());
		var worker = new Thread(result, "test-raft-reduce-response");
		worker.setDaemon(true);
		worker.start();
		try {
			var reply = owner.reduces.poll(10, TimeUnit.SECONDS);
			Assertions.assertNotNull(reply);
			reply.Result.setGlobalKey(reply.Argument.getGlobalKey());
			reply.Result.setState(GlobalCoordinatorConst.StateInvalid);
			reply.SendResultCode(Zeze.Transaction.Procedure.Exception);
			long rc = result.get(10, TimeUnit.SECONDS);
			Assertions.assertEquals(requestedState == GlobalCoordinatorConst.StateShare
					? GlobalCoordinatorConst.AcquireShareFailed : GlobalCoordinatorConst.AcquireModifyFailed,
					request.getResultCode() != 0 ? request.getResultCode() : rc);
			Assertions.assertEquals(0, global.getRocks().newProcedure(() -> {
				var state = requireNonNull(globalStates).get(key);
				Assertions.assertNotNull(state);
				Assertions.assertFalse(state.getShare().containsKey(requesterEpoch));
				Assertions.assertNotEquals(requesterEpoch, state.getModify());
				Assertions.assertEquals(GlobalCoordinatorConst.StateInvalid, state.getAcquireStatePending());
				if (ownerState == GlobalCoordinatorConst.StateModify)
					Assertions.assertEquals(ownerEpoch, state.getModify());
				else
					Assertions.assertTrue(state.getShare().containsKey(ownerEpoch));
				return 0;
			}).call());
		} finally {
			if (worker.isAlive())
				worker.interrupt();
			worker.join(5_000);
			Assertions.assertFalse(worker.isAlive());
		}
	}

	@Test
	@Timeout(330)
	void acquireRespectsReduceResultsAndReleasesPendingState() {
		// 各路径使用独立 key、连接和 serverId（9203/4、9211/12、9201/2）。
		Assertions.assertAll(this::testErrorReplyCannotTransferOwnership,
				this::testAcquireUsesCapturedSenderWhenSocketUserStateCleared,
				this::testAcquireExceptionMustResetPending);
	}

	private void testErrorReplyCannotTransferOwnership() throws Exception {
		var owner = new Peer("ReduceReply.Owner");
		var requester = new Peer("ReduceReply.Requester");
		try {
			var ownerSocket = owner.connect(leaderPort);
			var requesterSocket = requester.connect(leaderPort);
			sendLogin(ownerSocket, 9203);
			sendLogin(requesterSocket, 9204);
			var onServer = serverSocketOf(9204);
			checkRecreatedRecord(requesterSocket, onServer);
			Assertions.assertAll("raft Reduce reply admission",
					() -> checkErrorReply(owner, ownerSocket, onServer, 2, 1),
					() -> checkErrorReply(owner, ownerSocket, onServer, 2, 2),
					() -> checkErrorReply(owner, ownerSocket, onServer, 1, 2));
		} finally {
			owner.stop();
			requester.stop();
		}
	}

	private void testAcquireExceptionMustResetPending() throws Throwable {

		// 1. A登录leader并真实获取KEY的Modify（走raft提交）
		clientA = new Peer("UnitTest.FND_S1_3.A");
		var socketA = clientA.connect(leaderPort);
		sendLogin(socketA, SERVER_ID_A);
		var acquireA = sendAcquireModify(socketA); // RaftRetry(-15)有界重试，见方法注释
		Assertions.assertEquals(0, acquireA.getResultCode(), "A acquire resultCode");
		Assertions.assertEquals(GlobalCoordinatorConst.StateInvalid, pendingOf(KEY), "A完成后申请位为Invalid");

		// 2. B登录（仅建立会话，Acquire由测试直接驱动leader端过程）
		clientB = new Peer("UnitTest.FND_S1_3.B");
		var socketB = clientB.connect(leaderPort);
		sendLogin(socketB, SERVER_ID_B);
		var socketBOnServer = serverSocketOf(SERVER_ID_B);

		var rpcB = new Acquire();
		rpcB.Argument.setGlobalKey(KEY);
		rpcB.Argument.setState(GlobalCoordinatorConst.StateShare);
		rpcB.setSender(socketBOnServer); // sender.userState == B的CacheHolder

		var holderB = requireNonNull(socketBOnServer.getUserState());
		var acquireShare = GlobalCoordinatorWithRaft.class.getDeclaredMethod(
				"acquireShare", Acquire.class, holderB.getClass());
		acquireShare.setAccessible(true);
		var proc = requireNonNull(global).getRocks().newProcedure(() -> {
			acquireShare.invoke(global, rpcB, holderB);
			return 0L;
		});

		// 3. 过程线程：占住申请位后向A发Reduce，然后park在lockey.await()
		var finished = new FutureTask<Long>(proc::call);
		var worker = new Thread(finished, "UnitTest.FND_S1_3.AcquireWorker");
		worker.setDaemon(true);
		worker.start();

		Reduce reduce;
		try {
			waitPending(GlobalCoordinatorConst.StateShare, 10_000, "B必须占住申请位");
			// 预算30s（第五轮round 25：Reduce已发出（perf在途）、选择器/JVM全程健康，但10s内未达
			// ——满负载在途延迟，对齐首轮压测AcquireKick的预算教训：等待预算必须大于负载下最坏延迟）。
			// 失败时带判别诊断：pending仍为Share+worker存活=Reduce在途丢失/迟到；pending复位+worker
			// 已结束=走了modify==-1的跳过分支（cs状态与驱动时序不一致），下次复发即可定案。
			reduce = clientA.reduces.poll(30, TimeUnit.SECONDS);
			if (reduce == null)
				Assertions.fail("A必须收到Reduce（诊断: pending=" + pendingOf(KEY)
						+ ", workerAlive=" + worker.isAlive() + "）");

			// 4. 中断过程线程（模拟任务超时看门狗/调度中断）——InterruptedException走Procedure回滚路径
			worker.interrupt();
			Assertions.assertEquals(Zeze.Transaction.Procedure.Exception, finished.get(10, TimeUnit.SECONDS),
					"被中断的 acquire 应通过异常路径回滚");
		} finally {
			if (worker.isAlive())
				worker.interrupt();
			worker.join(10_000);
			Assertions.assertFalse(worker.isAlive(), "acquire worker must stop");
		}

		// 5. 核心断言：transient申请位必须复位（修复前：回滚不撤销transient，永久停留StateShare）
		Assertions.assertEquals(GlobalCoordinatorConst.StateInvalid, pendingOf(KEY),
				"acquire异常后申请位必须复位为Invalid");

		// 6. A应答挂起的Reduce（清理，避免遗留回调；BReduceParam编码要求globalKey非null）
		reduce.Result.setGlobalKey(reduce.Argument.getGlobalKey());
		reduce.Result.setState(GlobalCoordinatorConst.StateInvalid);
		reduce.SendResult();

		// 7. 功能断言：release(A, KEY)必须能完成而不是永久park（修复前daemon路径即在此冻结）
		// RaftRetry（not leader/提交超时——test类并行负载下的选举/复制抖动窗口）会让release的
		// raft提交静默失败：RocksRaft.Procedure.call对RaftRetryException回滚重抛，旧版releaser
		// 直接吞掉，"不能永久park"照样通过（不是park是没提交），记录未删，第8步误红（60轮压测
		// round 11/59）。对齐本类sendLogin/sendAcquireModify的-15处理：有界重试；领导漂移时重选
		// leader并在其上重建A的持有者。自带newProcedure包装（等价产品码release(CacheHolder,Binary)），
		// 但保留call()返回码，失败不再静默。
		var holderA = sessionOf(SERVER_ID_A);
		final Method release = findReleaseMethod();
		Assertions.assertNotNull(release, "release(CacheHolder,Binary,boolean)方法必须存在");
		release.setAccessible(true);
		var releaseDone = new CountDownLatch(1);
		var releaseError = new AtomicReference<@Nullable Throwable>();
		var releaser = new Thread(() -> {
			try {
				for (int attempt = 1; ; ++attempt) {
					var target = currentLeaderOr(requireNonNull(global));
					var holder = target == global ? holderA : newCacheHolderOn(target, SERVER_ID_A, holderA);
					try {
						var rc = target.getRocks().newProcedure(() -> {
							//noinspection DataFlowIssue
							release.invoke(target, holder, KEY, false);
							return 0L;
						}).call();
						if (rc == 0)
							return;
						// RaftRetry有两种到达形态，都要按可重试处理：直接抛RaftRetryException；
						// 无环境事务时经Transaction.perform翻成返回码-15（第六轮round 26：
						// rc=-15, attempt=1 被当不可重试直暴露误红）。
						if (rc != Zeze.Transaction.Procedure.RaftRetry) {
							releaseError.compareAndSet(null,
									new RuntimeException("release procedure rc=" + rc + ", attempt=" + attempt));
							return;
						}
						if (attempt >= 12) {
							releaseError.compareAndSet(null,
									new RuntimeException("release持续RaftRetry(-15)，attempt=" + attempt));
							return;
						}
						//noinspection BusyWait
						Thread.sleep(500);
					} catch (RaftRetryException e) {
						if (attempt >= 12) {
							releaseError.compareAndSet(null, e);
							return;
						}
						//noinspection BusyWait
						Thread.sleep(500);
					}
				}
			} catch (Throwable ex) {
				releaseError.compareAndSet(null, ex);
			} finally {
				releaseDone.countDown();
			}
		}, "UnitTest.FND_S1_3.Releaser");
		releaser.setDaemon(true);
		releaser.start();
		// 12次重试最坏~6s+每次提交等待（-15时appendLog等待可达~5s）：park检测阈值90s
		//（永久park依然会超时失败；外层超时兜底极端病态场景）
		Assertions.assertTrue(releaseDone.await(90, TimeUnit.SECONDS), "release不能永久park（key冻结/守护停摆）");
		releaser.join(90_000);
		Assertions.assertNull(releaseError.get(), "release提交失败");

		// 8. 无持有者后记录应被清除。重试路径可能在新leader上删除，global（可能已退位）上的本地读
		// 要等复制追上：有界轮询而不是单次读。
		var exists = new boolean[1];
		long deadline = System.currentTimeMillis() + 10_000;
		while (true) {
			Assertions.assertEquals(0, global.getRocks().newProcedure(() -> {
				exists[0] = requireNonNull(globalStates).get(KEY) != null;
				return 0L;
			}).call(), "确认记录已删除的事务失败");
			if (!exists[0] || System.currentTimeMillis() >= deadline)
				break;
			//noinspection BusyWait
			Thread.sleep(20);
		}
		Assertions.assertFalse(exists[0], "release后记录应被移除");
	}

	private void testAcquireUsesCapturedSenderWhenSocketUserStateCleared() throws Exception {
		var key = new Binary("UnitTest.RaftAcquireCapturedSender.Key".getBytes(StandardCharsets.UTF_8));
		var owner = new Peer("CapturedSender.Owner");
		var requester = new Peer("CapturedSender.Requester");
		try {
			var ownerSocket = owner.connect(leaderPort);
			var requesterSocket = requester.connect(leaderPort);
			sendLogin(ownerSocket, 9211);
			sendLogin(requesterSocket, 9212);
			Assertions.assertEquals(0, sendAcquire(ownerSocket, key, GlobalCoordinatorConst.StateModify).getResultCode());

			var requesterOnServer = serverSocketOf(9212);
			var holder = requireNonNull(requesterOnServer.getUserState());
			// 模拟 ProcessAcquireRequest 捕获 sender 之后、进入 acquireShare 之前连接被 kick/解绑清空 userState
			requesterOnServer.setUserState(null);

			var rpc = new Acquire();
			rpc.Argument.setGlobalKey(key);
			rpc.Argument.setState(GlobalCoordinatorConst.StateShare);
			rpc.setSender(requesterOnServer);

			var acquireShare = GlobalCoordinatorWithRaft.class.getDeclaredMethod(
					"acquireShare", Acquire.class, holder.getClass());
			acquireShare.setAccessible(true);
			var result = new FutureTask<Long>(() -> requireNonNull(global).getRocks().newProcedure(
					() -> (long)acquireShare.invoke(global, rpc, holder)).call());
			var worker = new Thread(result, "test-raft-captured-sender");
			worker.setDaemon(true);
			worker.start();
			try {
				var reduce = owner.reduces.poll(15, TimeUnit.SECONDS);
				Assertions.assertNotNull(reduce, "owner must receive Reduce");
				reduce.Result.setGlobalKey(reduce.Argument.getGlobalKey());
				reduce.Result.setState(GlobalCoordinatorConst.StateShare);
				reduce.SendResult();

				long ownerEpoch = epochOf(sessionOf(9211));
				long requesterEpoch = epochOf(holder);
				long rc = result.get(15, TimeUnit.SECONDS);
				Assertions.assertEquals(0L, rc, "acquireShare must complete with captured sender without NPE");
				Assertions.assertEquals(0, global.getRocks().newProcedure(() -> {
					var cs = requireNonNull(globalStates).get(key);
					Assertions.assertNotNull(cs);
					Assertions.assertEquals(0L, cs.getModify());
					Assertions.assertTrue(cs.getShare().containsKey(ownerEpoch));
					Assertions.assertTrue(cs.getShare().containsKey(requesterEpoch));
					Assertions.assertEquals(GlobalCoordinatorConst.StateInvalid, cs.getAcquireStatePending());
					return 0;
				}).call());
			} finally {
				if (worker.isAlive())
					worker.interrupt();
				worker.join(5_000);
				Assertions.assertFalse(worker.isAlive());
			}
		} finally {
			owner.stop();
			requester.stop();
		}
	}
}
