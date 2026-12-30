package Zeze.Services;

import static java.util.Objects.requireNonNull;

import org.jspecify.annotations.Nullable;

import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import Zeze.Builtin.GlobalCoordinatorWithRaft.Acquire;
import Zeze.Builtin.GlobalCoordinatorWithRaft.BCacheState;
import Zeze.Builtin.GlobalCoordinatorWithRaft.Login;
import Zeze.Net.AsyncSocket;
import Zeze.Net.Binary;
import Zeze.Net.Connector;
import Zeze.Net.Selectors;
import Zeze.Raft.LeaderIs;
import Zeze.Raft.Raft;
import Zeze.Raft.RaftConfig;
import Zeze.Raft.RocksRaft.Table;
import Zeze.Services.GlobalCoordinatorConst;
import Zeze.Services.GlobalCoordinatorWithRaft;
import Zeze.Services.HandshakeClient;
import Zeze.Util.LongConcurrentHashMap;
import Zeze.Util.Task;
import harness.Fast;
import harness.Regression;
import harness.ForkedJvm;

/**
 * FND3-35：raft GlobalCoordinator release把最后一个持有者清掉后置 transient 的 acquireStatePending
 * =StateRemoved 并remove记录，随后过程返回、提交走raft共识。_final_commit_失败
 * （appendLog超时/重试）回滚时：持有者被事务日志复原（modify/share字段只在apply时改，
 * 回滚即弃日志），但StateRemoved无日志、不会自动复位——回滚后缓存里同一个bean的占位
 * 永久停留StateRemoved，该key上所有后续acquire/release进入无await的continue忙自旋
 * （100% CPU、pLock永久持有），globalLruTryRemove只放行Invalid，毒化bean永不逐出，
 * daemon的walkKey碰到冻结key会停摆整个守护。仅重启可恢复。
 * <p>
 * 修复：事务层_final_rollback_在"过程成功返回但_final_commit_失败"路径同样执行已注册
 * 的回滚动作（此前lastRollbackActions只由rollback()赋值，该路径恒为null）；GlobalCoordinator四处
 * transient占位统一用runWhileRollback注册复位。
 * <p>
 * 构造性场景（3节点进程内raft GlobalCoordinator，时序全部由测试控制）：
 * 1. Peer A 登录leader并真实获取 KEY 的Modify（走raft提交）；
 * 2. 关闭两个follower（集群失去quorum，本实现无quorum主动退位，leader保持isLeader
 *    但appendLog永远等不到多数确认）；
 * 3. release(A, KEY)：过程成功返回，_final_commit_的appendLog按
 *    2*AppendEntriesTimeout+1000 等待回调，再等一次日志命运，超时抛RaftRetryException走回滚；
 * 4. 断言占位复位为Invalid（修复前永久停留StateRemoved）、记录与持有者被复原
 *    （回滚正确性的直接证据）；
 * 5. 再次release必须能完成而不是忙自旋。由外层事务的过期任期触发第二次提交失败。
 */
@Fast
@Regression
@Order(4)
@ForkedJvm
public class TestGlobalCoordinatorRaftReleaseRemovedReset {

	private static final Binary KEY = new Binary("UnitTest.GlobalRaftReset.Key".getBytes(StandardCharsets.UTF_8));
	private static final Binary WARMUP_KEY = new Binary("UnitTest.GlobalRaftReset.WarmUp".getBytes(StandardCharsets.UTF_8));
	private static final int SERVER_ID_A = 9301;
	private static final String RAFT_NAME = "global_raft_reset_test";
	private static int[] ports = new int[0];
	private static final ArrayList<GlobalCoordinatorWithRaft> nodes = new ArrayList<>();
	private static @Nullable GlobalCoordinatorWithRaft global; // leader
	private static int leaderIndex;
	private static @Nullable Peer clientA;
	private static @Nullable Table<Binary, BCacheState> globalStates; // 反射取得，只读
	private static final AtomicLong requestIds = new AtomicLong();
	private static final boolean[] closed = new boolean[3];

	/** 裸协议raft客户端：Login/Acquire正常收发。 */
	private static final class Peer extends HandshakeClient {
		Peer(String name) {
			super(name, new Zeze.Config());
			// LeaderIs：raft服务端会向所有已握手的连接推送（重定向/通告），必须注册才能解码，
			// 否则连接被UnknownProtocol关闭（对齐Raft.Agent.NetClient的注册）。
			AddFactoryHandle(LeaderIs.TypeId_, new ProtocolFactoryHandle<>(
					LeaderIs::new, p -> 0, Zeze.Transaction.TransactionLevel.None, Zeze.Transaction.DispatchMode.Critical));
			AddFactoryHandle(Login.TypeId_, new ProtocolFactoryHandle<>(
					Login::new, null, Zeze.Transaction.TransactionLevel.None, Zeze.Transaction.DispatchMode.Direct));
			AddFactoryHandle(Acquire.TypeId_, new ProtocolFactoryHandle<>(
					Acquire::new, null, Zeze.Transaction.TransactionLevel.None, Zeze.Transaction.DispatchMode.Direct));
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
		ports = RaftTestPorts.GLOBAL_RELEASE.freePorts();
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
		for (int i = 0; i < nodes.size(); i++) {
			// 测试中途已关闭的follower（失quorum构造）不重复close
			if (!closed[i])
				nodes.get(i).close();
		}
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
		leaderIndex = leader;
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

	/** A的Modify-Acquire发送并断言成功（RaftRetry(-15)有界重试，理由同sendLogin）。 */
	private static void sendAcquireModify(AsyncSocket socket) throws Exception {
		long lastCode = Long.MIN_VALUE;
		for (int attempt = 1; attempt <= 12; ++attempt) {
			var rpc = new Acquire();
			rpc.Argument.setGlobalKey(KEY);
			rpc.Argument.setState(GlobalCoordinatorConst.StateModify);
			rpc.getUnique().setRequestId(requestIds.incrementAndGet());
			rpc.setCreateTime(System.currentTimeMillis());
			rpc.setTimeout(15_000);
			Assertions.assertTrue(rpc.SendForWait(socket, 15_000).await(15_000), "A acquire await");
			Assertions.assertFalse(rpc.isTimeout(), "A acquire timeout");
			lastCode = rpc.getResultCode();
			if (lastCode != -15) {
				Assertions.assertEquals(0, lastCode, "A acquire resultCode");
				return;
			}
			//noinspection BusyWait
			Thread.sleep(500);
		}
		Assertions.fail("A acquire持续RaftRetry(-15)，lastCode=" + lastCode);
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

	/** 记录持有者 permissionEpoch（0表示无记录/无持有者），读取理由同pendingOf。 */
	private static long modifyOf(Binary key) throws Exception {
		var modify = new long[1];
		Assertions.assertEquals(0, requireNonNull(global).getRocks().newProcedure(() -> {
			var cs = requireNonNull(globalStates).get(key);
			modify[0] = cs != null ? cs.getModify() : 0L;
			return 0L;
		}).call(), "读取 modify 事务失败");
		return modify[0];
	}

	private static Object sessionOf(int serverId) throws Exception {
		var sessionsField = GlobalCoordinatorWithRaft.class.getDeclaredField("sessions");
		sessionsField.setAccessible(true);
		var sessions = (LongConcurrentHashMap<?>)sessionsField.get(global);
		var holder = sessions.get(serverId);
		Assertions.assertNotNull(holder, "session must exist, serverId=" + serverId);
		return holder;
	}

	private static @Nullable Method findReleaseMethod() {
		for (var m : GlobalCoordinatorWithRaft.class.getDeclaredMethods()) {
			if (m.getName().equals("release") && m.getParameterCount() == 2
					&& m.getParameterTypes()[1] == Binary.class)
				return m;
		}
		return null;
	}

	private static long leaderLastIndex(Raft raft) {
		raft.lock();
		try {
			Assertions.assertTrue(raft.isWorkingLeader());
			return raft.getLogSequence().getLastIndex();
		} finally {
			raft.unlock();
		}
	}

	@Test
	@Timeout(180)
	public void testCommitFailMustResetRemovedPending() throws Throwable {

		// 1. A登录leader并真实获取KEY的Modify（走raft提交）
		clientA = new Peer("UnitTest.GlobalRaftReset.A");
		var socketA = clientA.connect(ports[leaderIndex]);
		sendLogin(socketA, SERVER_ID_A);
		sendAcquireModify(socketA);
		var holderA = sessionOf(SERVER_ID_A);
		var epochField = holderA.getClass().getDeclaredField("permissionEpoch");
		epochField.setAccessible(true);
		long epochA = epochField.getLong(holderA);
		Assertions.assertTrue(epochA > 0L, "A必须分配正数 permissionEpoch");
		Assertions.assertEquals(GlobalCoordinatorConst.StateInvalid, pendingOf(KEY), "A完成后申请位为Invalid");
		Assertions.assertEquals(epochA, modifyOf(KEY), "A是Modify持有者");

		// 2. 关闭两个follower：集群失去quorum。本实现无quorum主动退位，leader保持isLeader，
		//    但appendLog永远等不到多数派确认，按 2*AppendEntriesTimeout+1000 超时抛RaftRetry。
		for (int i = 0; i < nodes.size(); i++) {
			if (i != leaderIndex) {
				nodes.get(i).close();
				closed[i] = true;
			}
		}

		// 3. release(A, KEY)：过程成功返回，_final_commit_的appendLog超时失败走_final_rollback_。
		//    修复前：lastRollbackActions恒null（该路径不经rollback()），StateRemoved滞留。
		final Method release = findReleaseMethod();
		Assertions.assertNotNull(release, "release(CacheHolder,Binary)方法必须存在");
		release.setAccessible(true);
		var rocks = requireNonNull(global).getRocks();
		var raft = requireNonNull(rocks.getRaft());
		var log = raft.getLogSequence();
		long startIndex = leaderLastIndex(raft);
		// 第二次仍执行同一 release，但由顶层事务控制最终提交。保留第一次真实的无多数派
		// 超时，第二次用冻结的旧任期在 append 锁内拒绝写入，验证回滚动作跨 savepoint 传递。
		for (int attempt = 1; attempt <= 2; attempt++) {
			boolean retry = attempt == 2;
			var result = new FutureTask<Long>(() -> {
				if (!retry)
					return (long)release.invoke(global, holderA, KEY);
				var outer = rocks.newProcedure(() -> {
					Assertions.assertEquals(0L, (long)release.invoke(global, holderA, KEY));
					Assertions.assertNull(requireNonNull(globalStates).get(KEY), "嵌套释放应已暂删记录");
					return 0L;
				});
				Assertions.assertTrue(log.getTerm() > 0);
				outer.setExpectedTerm(log.getTerm() - 1);
				return outer.call();
			});
			var worker = new Thread(result, "GlobalRelease-" + attempt);
			worker.setDaemon(true);
			worker.start();
			try {
				Assertions.assertEquals(Zeze.Transaction.Procedure.RaftRetry, result.get(30, TimeUnit.SECONDS),
						"无多数派时释放必须返回 RaftRetry，轮次=" + attempt);
			} finally {
				result.cancel(true);
				worker.join(5_000);
				Assertions.assertFalse(worker.isAlive(), "release worker must stop");
			}
			Assertions.assertEquals(startIndex + 1, leaderLastIndex(raft), "只有首次超时释放实际追加日志");
			Assertions.assertEquals(GlobalCoordinatorConst.StateInvalid, pendingOf(KEY),
					"回滚后占位必须复位，轮次=" + attempt);
			Assertions.assertEquals(epochA, modifyOf(KEY), "回滚后持有者必须复原，轮次=" + attempt);
		}
	}
}
