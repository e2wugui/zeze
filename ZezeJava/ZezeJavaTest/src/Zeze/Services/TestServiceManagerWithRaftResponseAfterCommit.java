package Zeze.Services;

import static java.util.Objects.requireNonNull;

import org.jspecify.annotations.Nullable;

import java.io.File;
import java.lang.reflect.Field;
import Zeze.Net.Binary;
import Zeze.Net.Service;
import java.util.concurrent.atomic.AtomicReference;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.concurrent.CompletionException;
import Zeze.Net.RpcSocketDisposedException;
import Zeze.Net.RpcTimeoutException;
import Zeze.Raft.RaftLog;
import java.util.HashMap;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicLong;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import Zeze.Builtin.ServiceManagerWithRaft.KeepAlive;
import Zeze.Builtin.ServiceManagerWithRaft.Login;
import Zeze.Net.AsyncSocket;
import Zeze.Net.Connector;
import Zeze.Raft.LeaderIs;
import Zeze.Raft.LogSequence;
import Zeze.Raft.Raft;
import Zeze.Raft.RaftConfig;
import Zeze.Raft.RocksRaft.Changes;
import Zeze.Raft.RocksRaft.Rocks;
import Zeze.Services.HandshakeClient;
import Zeze.Services.ServiceManagerServer;
import Zeze.Services.ServiceManagerWithRaft;
import Zeze.Transaction.DispatchMode;
import Zeze.Transaction.TransactionLevel;
import Zeze.Util.Task;
import harness.Fast;
import harness.Regression;
import harness.ForkedJvm;

/**
 * FND2-S1-1：SM-raft 七处 handler 曾用 Zeze.Transaction.Transaction.getCurrent() 注册提交前应答
 * ——该类在本派发链（dispatchRaftRequest→Procedure.call）下恒为null，runWhileCommit永不注册，
 * 应答退化为handler内立即发送（appendLog之前）：复制失败回滚后客户端已拿到rc=0假成功
 * （AllocateId号段重复发放级）。修复改用 Zeze.Raft.RocksRaft.Transaction.getCurrent()。
 * <p>
 * 锁住两个 follower，定位独有会话的真实未决日志。服务端在调用 SendResult 时记录提交水位，
 * 避免用客户端尚未收到包推断发送顺序。再以过期任期拒绝另一次 Login 的提交，检查回滚不应答、
 * 不交接会话。真实多数派超时、回滚与迟到复制由 EditRollback 和 PendingLogDispatch 验证。
 * <p>
 * FND2-S1-3：重复Login覆盖socket的userState前必须取消旧Session的keepAliveTimerTask
 * （OnSocketClose只回调最后userState的onClose）。会话在提交后才安装，因此集群恢复后
 * 在同一连接上连续成功登录两次，验证第一次登录的 keepAliveTimerTask 已取消。
 * <p>
 * 3节点raft + 裸协议客户端（对齐 TestServiceManagerWithRaftCommitThenResponse 基建）。
 * 服务端conf.keepAlivePeriod默认-1（不建定时器），setUp经反射置1000以激活Session定时器。
 */
@Fast
@org.junit.jupiter.api.Order(5)
@ForkedJvm
public class TestServiceManagerWithRaftResponseAfterCommit {

	private static final String RAFT_NAME = "rac_sm_test";

	// SM raft 族固定段 31970-31999（迁出 freePort 动态口：2026-10-15 负载批实锤 TOCTOU
	// 并发双开——并行类先后分到同口，后开者 RocksDB LOCK 撞活集群；对齐 019872719
	// Onz 迁段先例）。本类基点 31988：31988-31990。
	private static final int[] ports = {31988, 31989, 31990};
	private static final ArrayList<ServiceManagerWithRaft> servers = new ArrayList<>();
	private static final ArrayList<Rocks> rocksList = new ArrayList<>();
	private static final ArrayList<String> dbHomes = new ArrayList<>();
	private static @Nullable Path raftXmlFile;
	private static final AtomicLong requestIds = new AtomicLong();
	private static final HashMap<String, Field> fieldCache = new HashMap<>();

	/** 裸协议raft客户端：Login/KeepAlive应答与LeaderIs广播可解码。 */
	private static final class Peer extends HandshakeClient {
		Peer(String name) throws Exception {
			super(name, new Zeze.Config());
			AddFactoryHandle(LeaderIs.TypeId_, new ProtocolFactoryHandle<>(
					LeaderIs::new, p -> 0, TransactionLevel.None, DispatchMode.Critical));
			AddFactoryHandle(Login.TypeId_, new ProtocolFactoryHandle<>(
					Login::new, null, TransactionLevel.None, DispatchMode.Direct));
			// keepAlivePeriod>0时服务端周期发KeepAlive探测（rpc），必须应答否则连接被关闭
			// （对齐非raft版Agent.processKeepAlive：显式SendResultCode）。
			AddFactoryHandle(KeepAlive.TypeId_, new ProtocolFactoryHandle<>(
					KeepAlive::new, p -> {
						p.SendResultCode(0);
						return 0;
					}, TransactionLevel.None, DispatchMode.Direct));
		}

		private @Nullable Connector connector;

		/** 当前存活连接：sendLogin无应答重连时更新，调用方后续请求须经peer.sock取最新 */
		private @Nullable AsyncSocket sock;

		AsyncSocket connect(int port) throws Exception {
			// WaitReady()固定5s超时：全量负载下握手可能超时（TimeoutException，实测偶发），
			// 有界重试：失败连接remove+stop后重建；换端口重连前同样先摘除旧Connector
			//（同host:port重复注册会抛Duplicate Connector）。
			for (int attempt = 1; ; ++attempt) {
				if (connector != null) {
					getConfig().removeConnector(connector);
					connector.stop();
					connector = null;
				}
				connector = new Connector("127.0.0.1", port, false);
				getConfig().addConnector(connector);
				start();
				try {
					return connector.WaitReady();
				} catch (Exception e) { // 超时经Task.forceThrow sneaky-throw受检TimeoutException，编译期不可见
					if (!(e instanceof java.util.concurrent.TimeoutException) || attempt >= 6)
						throw e;
					//noinspection BusyWait
					Thread.sleep(200);
				}
			}
		}
	}

	@BeforeAll
	public static void setUp() throws Exception {
		Task.tryInitThreadPool();
		RaftClusterWait.prepareSmSelectors();
		raftXmlFile = Files.createTempFile(RAFT_NAME, ".xml");
		Files.writeString(raftXmlFile, raftXmlString());
		var nodeNames = new ArrayList<String>();
		// Windows下启动前清理，保证全新状态；收尾best-effort。dbHome由节点名(Host_Port)派生，
		// freePort跨测试/跨轮复用端口号时，Raft会打开含异构raft日志的残留目录（收尾deleteDirectory
		// 对RocksDB延迟释放的句柄会静默失败而累积），leader重发/apply时decode撞unknown table
		// template，集群永久卡死（90s leader未ready / setUp 300s超时）。同族先例：
		// TestServiceManagerWithRaftSuspect.cleanDirs。
		for (int port : ports) {
			LogSequence.deleteDirectory(new File("127.0.0.1_" + port));
			LogSequence.deleteDirectory(new File(RAFT_NAME + "_127.0.0.1_" + port));
		}
		for (int i = 0; i < ports.length; i++) {
			var raftConf = RaftConfig.loadFromString(raftXmlString());
			for (var node : raftConf.getNodes().values())
				if (node.getPort() == ports[i])
					nodeNames.add(node.getName());
			servers.add(new ServiceManagerWithRaft(nodeNames.get(i), raftConf, new Zeze.Config()));
			// FND8-42起Raft构造器经derive私有副本联动DbHome，不再改写传入的raftConf——
			// raftConf.getDbHome()仍是xml Name而非数据目录，收尾删它是空操作，节点目录
			// 127.0.0.1_<port>因此残留。实际目录由节点名派生（derive口径，同上方预清理）。
			dbHomes.add(nodeNames.get(i).replace(':', '_'));
		}
		// 激活Session的keepAlive定时器（FND2-S1-3断言需要）：conf为私有final但Conf的字段
		// 是public，直接改对象字段即可。
		var confField = field("conf");
		for (var server : servers)
			((ServiceManagerServer.Conf)confField.get(server)).keepAlivePeriod = 1000;
		waitStableLeader();
		ensureLeaderReady();
	}

	@AfterAll
	public static void tearDown() throws Exception {
		// 用例1曾长时间阻塞follower的Raft锁：重复close容错。
		for (var server : servers) {
			try {
				server.close();
			} catch (Throwable ignored) {
			}
		}
		servers.clear();
		rocksList.clear();
		Files.deleteIfExists(requireNonNull(raftXmlFile));
		for (var dbHome : dbHomes)
			LogSequence.deleteDirectory(new File(dbHome));
		dbHomes.clear();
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

	private static @Nullable Rocks leaderRocks() {
		for (var rocks : rocksList)
			if (rocks.isLeader())
				return rocks;
		return null;
	}

	private static void waitStableLeader() throws Exception {
		var rocksField = field("rocks");
		for (var server : servers)
			rocksList.add((Rocks)rocksField.get(server));
		RaftClusterWait.awaitLeader(rocksList);
	}

	private static void ensureLeaderReady() throws Exception {
		var stateField = field("tableServerState");
		long deadline = System.currentTimeMillis() + 90_000;
		while (System.currentTimeMillis() < deadline) {
			var rocks = leaderRocks();
			if (rocks == null)
				continue;
			if (requireNonNull(rocks.getRaft()).isReadyLeader())
				return;
			@SuppressWarnings("unchecked")
			var table = (Zeze.Raft.RocksRaft.Table<String, Zeze.Builtin.ServiceManagerWithRaft.BServerState>)stateField
					.get(servers.get(rocksList.indexOf(rocks)));
			try {
				rocks.newProcedure(() -> {
					table.getOrAdd("UnitTest.RAC.WarmUp");
					return 0L;
				}).call();
			} catch (Throwable ex) {
				// 抖动期的RaftRetry/异常，重试
			}
			//noinspection BusyWait
			Thread.sleep(200);
		}
		Assertions.fail("90s内leader未ready");
	}

	private static int leaderPort() {
		for (int i = 0; i < rocksList.size(); i++)
			if (rocksList.get(i).isLeader())
				return ports[i];
		throw new IllegalStateException("no leader");
	}

	private static int leaderIndex() {
		for (int i = 0; i < rocksList.size(); i++)
			if (rocksList.get(i).isLeader())
				return i;
		throw new IllegalStateException("no leader");
	}

	private static Login sendLogin(Peer peer, String sessionName, int timeoutMs) throws Exception {
		// RaftRetry(-15)：静默集群leader漂移/选举窗口的瞬态应答（appendLog同步检查isLeader，
		// 同TestRaftUniqueNamesLimit.allocate的有界重试），重试耗尽才失败。
		// 每次重试必须用新Login（requestId唯一）。用例1的阻塞Login不走这里。
		// 无应答/超时形态（test30-3 round16实证）：请求落到退位follower时Raft.Server对非leader的
		// User Request只推LeaderIs然后静默丢弃（无应答无错误码），裸Peer收到LeaderIs只解码不动作，
		// 旧socket上必然等满超时——必须重连当前leader再试（同CommitThenResponseFullChain.sendLogin修法）。
		long lastCode = Long.MIN_VALUE;
		for (int attempt = 1; attempt <= 12; ++attempt) {
			var login = new Login();
			login.Argument.setSessionName(sessionName);
			login.getUnique().setRequestId(requestIds.incrementAndGet());
			login.setCreateTime(System.currentTimeMillis());
			login.setTimeout(timeoutMs);
			boolean responded;
			try {
				responded = login.SendForWait(peer.sock, timeoutMs).await(timeoutMs);
			} catch (CompletionException ex) {
				if (!(ex.getCause() instanceof RpcTimeoutException || ex.getCause() instanceof RpcSocketDisposedException))
					throw ex;
				responded = false;
			}
			if (responded && !login.isTimeout()) {
				lastCode = login.getResultCode();
				if (lastCode != -15)
					return login;
			} else {
				// 无应答/超时：当前连接大概率已指向follower（静默丢User Request），重连当前leader
				peer.sock = peer.connect(leaderPort());
			}
			//noinspection BusyWait
			Thread.sleep(500);
		}
		Assertions.fail("login重试耗尽（-15/无应答），session=" + sessionName + "，lastCode=" + lastCode);
		return null; // unreachable
	}

	private static Field field(String name) throws NoSuchFieldException {
		var f = fieldCache.get(name);
		if (f == null) {
			f = ServiceManagerWithRaft.class.getDeclaredField(name);
			f.setAccessible(true);
			fieldCache.put(name, f);
		}
		return f;
	}

	/** 在指定服务器的连接上按会话名找Session（内部类，无法静态引用类型），返回其keepAlive定时器。 */
	private static Future<?> serverSessionKeepAliveTask(Zeze.Raft.Server server, String sessionName) throws Exception {
		final Future<?>[] out = new Future<?>[1];
		server.foreach(so -> {
			var us = so.getUserState();
			if (us == null || !us.getClass().getSimpleName().equals("Session"))
				return;
			var nameField = us.getClass().getDeclaredField("name");
			nameField.setAccessible(true);
			if (!sessionName.equals(nameField.get(us)))
				return;
			var taskField = us.getClass().getDeclaredField("keepAliveTimerTask");
			taskField.setAccessible(true);
			out[0] = (Future<?>)taskField.get(us);
		});
		return out[0];
	}

	// 仅替换本节点的解码工厂，沿用原 handler、派发模式、编码和发送路径。
	private static final class ObservedLogin extends Login {
		private final Raft leader;
		volatile long commitAtSend = -1;

		ObservedLogin(Raft leader) {
			this.leader = leader;
		}

		@Override
		public void SendResult(@Nullable Binary result) {
			leader.lock();
			try {
				if (commitAtSend < 0)
					commitAtSend = leader.getLogSequence().getCommitIndex();
			} finally {
				leader.unlock();
			}
			super.SendResult(result);
		}
	}

	private static long awaitPendingLogin(Raft leader, long initial, String name) throws Exception {
		var log = leader.getLogSequence();
		var read = LogSequence.class.getDeclaredMethod("readLog", long.class);
		read.setAccessible(true);
		long deadline = System.nanoTime() + 15_000_000_000L;
		do {
			leader.lock();
			try {
				for (long i = Math.max(initial, log.getCommitIndex()) + 1; i <= log.getLastIndex(); i++) {
					var entry = (RaftLog)read.invoke(log, i);
					if (entry != null && entry.getLog() instanceof Changes changes
							&& changes.getRecords().entrySet().stream().anyMatch(row ->
									name.equals(row.getKey().key)
											&& "tSession".equals(row.getValue().getTableTemplateName())
											&& row.getValue().getState() == Changes.Record.Put))
						return i;
				}
			} finally {
				leader.unlock();
			}
			Thread.sleep(10);
		} while (System.nanoTime() < deadline);
		throw new AssertionError("未找到目标 Login 的未提交日志: " + name);
	}

	private static void assertLoginRollback(int leaderIdx, AsyncSocket sender) throws Exception {
		var sm = servers.get(leaderIdx);
		var rocks = rocksList.get(leaderIdx);
		var log = requireNonNull(rocks.getRaft()).getLogSequence();
		var rejected = new Login();
		rejected.Argument.setSessionName("UnitTest.RAC.Rejected");
		rejected.setSender(sender);
		sm.lock();
		try {
			var session = requireNonNull(sender.getUserState());
			var procedure = rocks.newProcedure(() -> sm.ProcessLoginRequest(rejected));
			Assertions.assertTrue(log.getTerm() > 0);
			procedure.setExpectedTerm(log.getTerm() - 1);
			Assertions.assertEquals(Zeze.Transaction.Procedure.RaftRetry, procedure.call());
			Assertions.assertFalse(rejected.isSendResultDone(), "回滚不得触发成功应答");
			Assertions.assertSame(session, sender.getUserState(), "回滚不得接管会话");
		} finally {
			sm.unlock();
		}
	}

	@Regression
	@Test
	@Timeout(180)
	public void testResponseAfterCommit() throws Exception {
		var peer = new Peer("UnitTest.RAC.Reg");
		try {
			peer.sock = peer.connect(leaderPort());
			var sock = peer.sock; // warmup重连可能已换连接，用例1前须重新同步

			// warmup：集群健康时正常Login必成功（rc=0）。
			Assertions.assertEquals(0, sendLogin(peer, "UnitTest.RAC.Warm", 30_000).getResultCode(),
					"warmup login resultCode");
			sock = peer.sock;

			// ---------------- 用例1：quorum不可达时不得假成功（确定性红绿，FND2-S1-1） ----------------
			var leaderIdx = leaderIndex();
			// 阻塞期间老leader心跳应答全部失败，解锁前/后可能退位重选：Session与后续断言必须钉在
			// 处理Login的这台服务器上，不能再用leaderRocks()（那会拿到新leader）。
			var leader = requireNonNull(rocksList.get(leaderIdx).getRaft());
			var followerRafts = new ArrayList<Raft>();
			for (int i = 0; i < servers.size(); i++) {
				if (i != leaderIdx)
					followerRafts.add(requireNonNull(((Rocks)field("rocks").get(servers.get(i))).getRaft()));
			}
			Assertions.assertEquals(2, followerRafts.size());
			// 持有两个follower的Raft锁：processAppendEntries需持锁处理（Raft.processAppendEntries），
			// follower无法确认日志；3节点majority=2（含leader），缺两个follower的确认必不达quorum。
			// 期间follower的选举定时器（onTimer持锁）同样被阻塞，选举不可能发起。
			String blockedName = "UnitTest.RAC.Blocked." + System.nanoTime();
			var factories = leader.getServer().getFactorys();
			@SuppressWarnings("unchecked")
			var originalFactory = (Service.ProtocolFactoryHandle<Login>)requireNonNull(factories.get(Login.TypeId_));
			var decoded = new AtomicReference<ObservedLogin>();
			var observer = new Service.ProtocolFactoryHandle<Login>(() -> {
				var request = new ObservedLogin(leader);
				decoded.set(request);
				return request;
			}, originalFactory.Handle, originalFactory.Level, originalFactory.Mode);
			observer.CriticalLevel = originalFactory.CriticalLevel;
			decoded.set(null); // ProtocolFactoryHandle 构造时也会创建协议以读取类型。
			Assertions.assertTrue(factories.replace(Login.TypeId_, originalFactory, observer));
			var login = new Login();
			login.Argument.setSessionName(blockedName);
			login.getUnique().setRequestId(requestIds.incrementAndGet());
			login.setCreateTime(System.currentTimeMillis());
			long index;
			ObservedLogin request;
			Zeze.Util.TaskCompletionSource<Zeze.Transaction.EmptyBean> response;
			for (var raft : followerRafts)
				raft.lock();
			try {
				long initial;
				leader.lock();
				try {
					initial = leader.getLogSequence().getLastIndex();
				} finally {
					leader.unlock();
				}
				response = login.SendForWait(sock, 15_000);
				index = awaitPendingLogin(leader, initial, blockedName);
				request = requireNonNull(decoded.get());
				Assertions.assertEquals(blockedName, request.Argument.getSessionName());
				Assertions.assertFalse(request.isSendResultDone(), "日志尚未提交时禁止发送应答");
			} finally {
				for (var raft : followerRafts)
					raft.unlock();
				Assertions.assertTrue(factories.replace(Login.TypeId_, observer, originalFactory));
			}
			Assertions.assertTrue(response.await(20_000));
			Assertions.assertEquals(0, login.getResultCode());
			Assertions.assertTrue(request.commitAtSend >= index, "发送时必须已提交目标 Login 日志");
			assertLoginRollback(leaderIdx, requireNonNull(request.getSender()));

			// ---------------- 用例2：应答到达时commitIndex必须已推进 ----------------
			RaftClusterWait.awaitLeader(rocksList); // 等待所有副本追平
			ensureLeaderReady();
			peer.sock = peer.connect(leaderPort()); // 连到当前leader（旧连接可能已指向follower）
			var leaderLog = requireNonNull(((Rocks)field("rocks").get(servers.get(leaderIndex()))).getRaft()).getLogSequence();
			var before = leaderLog.getCommitIndex();
			String afterName = "UnitTest.RAC.After." + System.nanoTime();
			Assertions.assertEquals(0, sendLogin(peer, afterName, 30_000)
					.getResultCode(), "恢复后login resultCode");
			Assertions.assertTrue(leaderLog.getCommitIndex() > before,
					"应答到达时raft必须已提交（应答由_final_commit_在appendLog成功后发出，FND2-S1-1）");

			// S1-3断言（确定性红绿）：rc=0证明handler必然执行（成功提交才应答），其Session带keepAlive
			// 定时器；同一socket再次成功Login覆盖userState后，旧定时器必已取消。
			// （不依赖blocked会话做此断言：leader抖动时blocked请求可能在派发层被拒，handler未执行。）
			var afterServer = requireNonNull(((Rocks)field("rocks").get(servers.get(leaderIndex()))).getRaft()).getServer();
			var afterTask = serverSessionKeepAliveTask(afterServer, afterName);
			Assertions.assertNotNull(afterTask, "成功login的Session必须持有keepAlive定时器");
			var original = peer.sock;
			Assertions.assertEquals(0, sendLogin(peer, "UnitTest.RAC.Cover2." + System.nanoTime(), 30_000)
					.getResultCode(), "覆盖login resultCode");
			Assertions.assertSame(original, peer.sock, "替换登录必须在同一连接完成");
			Assertions.assertTrue(afterTask.isCancelled(),
					"重复Login覆盖userState前必须取消旧Session的keepAliveTimerTask（FND2-S1-3）");
		} finally {
			peer.stop();
		}
	}
}
