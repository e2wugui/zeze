package Zeze.Services;

import Zeze.Net.Connector;

import static java.util.Objects.requireNonNull;

import org.jspecify.annotations.Nullable;

import java.io.File;
import java.lang.reflect.Field;
import java.net.ServerSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import Zeze.Builtin.ServiceManagerWithRaft.Login;
import Zeze.Net.AsyncSocket;
import Zeze.Raft.LeaderIs;
import Zeze.Raft.LogSequence;
import Zeze.Raft.RaftConfig;
import Zeze.Raft.RocksRaft.Rocks;
import Zeze.Raft.RocksRaft.Table;
import Zeze.Services.HandshakeClient;
import Zeze.Services.ServiceManagerWithRaft;
import Zeze.Transaction.DispatchMode;
import Zeze.Transaction.Procedure;
import Zeze.Transaction.TransactionLevel;
import Zeze.Util.Task;
import harness.Fast;
import harness.ForkedJvm;

/**
 * FND4-57 红绿回归：断连清理事务的 RaftRetry 返回码必须闭环（重试+对账）。
 * 曾经 procedure.call() 返回码被忽略：失去多数派时 OnSocketClose 的清理回滚后
 * 不重试不告警，死会话行永久残留 raft 表。
 * 场景：Login 建行 → 停掉两个 follower（失去多数派）→ 断开客户端 socket 触发
 * OnSocketClose → 清理 appendLog 必然 RaftRetry → 重启 follower 恢复多数派 →
 * 断言 tSession 行最终被清理（退避重试或 60s 对账收敛，两者都是本次修复的产物；
 * 修复前两者皆无，行永久残留——红）。
 * 基建对齐 TestServiceManagerWithRaftAllocateId（3节点进程内raft+裸协议Peer）。
 */
@Fast
@ForkedJvm
public class TestServiceManagerWithRaftSessionCloseRetry {

	private static final String RAFT_NAME = "session_close_retry_sm_test";
	private static final String SESSION_NAME = "UnitTest.SessionCloseRetry.Agent";

	// SM raft 族固定段 31970-31999（迁出 freePort 动态口：2026-10-15 负载批实锤 TOCTOU
	// 并发双开——并行类先后分到同口，后开者 RocksDB LOCK 撞活集群；对齐 019872719
	// Onz 迁段先例）。本类基点 31991：31991-31993。
	private static final int[] ports = {31991, 31992, 31993};
	private static final ArrayList<ServiceManagerWithRaft> servers = new ArrayList<>();
	private static final ArrayList<Rocks> rocksList = new ArrayList<>();
	private static final ArrayList<String> dbHomes = new ArrayList<>();
	private static @Nullable Path raftXmlFile;
	private static @Nullable Peer client;

	private static final class Peer extends HandshakeClient {
		Peer(String name) {
			super(name, new Zeze.Config());
			AddFactoryHandle(LeaderIs.TypeId_, new ProtocolFactoryHandle<>(
					LeaderIs::new, p -> 0, TransactionLevel.None, DispatchMode.Critical));
			AddFactoryHandle(Login.TypeId_, new ProtocolFactoryHandle<>(
					Login::new, null, TransactionLevel.None, DispatchMode.Direct));
		}

		private @Nullable Connector connector;

		AsyncSocket connect(int port) throws Exception {
			// 类并行高负载下WaitReady的5s预算偶发不够（目标是本地监听端口、必然可达，纯墙钟问题，
			// 50轮压测~13%假红）：整体重建connector重试，共3次、预算15s。
			// 入口先清上一个：loginWithRetry换leader会再次connect，上次成功注册的同名connector
			// 仍在配置里，ServiceConf.addConnector对重名抛Duplicate（30轮压测2026-09-20实证）。
			Exception last = null;
			for (int attempt = 0; attempt < 3; attempt++) {
				if (connector != null) {
					getConfig().removeConnector(connector);
					connector.stop();
					connector = null;
				}
				connector = new Zeze.Net.Connector("127.0.0.1", port, false);
				getConfig().addConnector(connector);
				if (attempt == 0)
					start(); // 首个connector由服务start驱动；服务已启动后加入的connector需自行start
				else
					connector.start();
				try {
					return connector.WaitReady();
				} catch (Exception e) {
					last = e;
					getConfig().removeConnector(connector);
					connector.stop();
					connector = null;
				}
			}
			throw last;
		}
	}

	@BeforeAll
	public static void setUp() throws Exception {
		Task.tryInitThreadPool();
		int cpuCount = Runtime.getRuntime().availableProcessors();
		if (Zeze.Net.Selectors.getInstance().getCount() < cpuCount)
			Zeze.Net.Selectors.getInstance().add(cpuCount - Zeze.Net.Selectors.getInstance().getCount());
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
		fillRocksList();
		waitStableLeader();
	}

	@AfterAll
	public static void tearDown() throws Exception {
		if (client != null)
			client.stop();
		for (var rocks : rocksList) {
			try {
				requireNonNull(rocks.getRaft()).getServer().stop();
			} catch (Throwable ignored) {
			}
		}
		for (var server : servers)
			server.close();
		servers.clear();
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

	private static void fillRocksList() throws Exception {
		var rocksField = ServiceManagerWithRaft.class.getDeclaredField("rocks");
		rocksField.setAccessible(true);
		for (var server : servers)
			rocksList.add((Rocks)rocksField.get(server));
	}

	@SuppressWarnings("unchecked")
	private static Table<String, Zeze.Builtin.ServiceManagerWithRaft.BSession> sessionTable(Rocks rocks)
			throws Exception {
		var field = ServiceManagerWithRaft.class.getDeclaredField("tableSession");
		field.setAccessible(true);
		var server = servers.get(rocksList.indexOf(rocks));
		return (Table<String, Zeze.Builtin.ServiceManagerWithRaft.BSession>)field.get(server);
	}

	private static @Nullable Rocks leaderRocks() {
		for (var rocks : rocksList)
			if (rocks.isLeader())
				return rocks;
		return null;
	}

	private static void waitStableLeader() throws Exception {
		long deadline = System.currentTimeMillis() + 90_000;
		long stableSince = 0;
		int stableIdx = -1;
		while (System.currentTimeMillis() < deadline) {
			int leaderIdx = -1;
			for (int i = 0; i < rocksList.size(); i++)
				if (rocksList.get(i).isLeader())
					leaderIdx = i;
			long now = System.currentTimeMillis();
			if (leaderIdx < 0)
				stableIdx = -1;
			else if (leaderIdx != stableIdx) {
				stableIdx = leaderIdx;
				stableSince = now;
			} else if (now - stableSince >= 5_000)
				return;
			//noinspection BusyWait
			Thread.sleep(100);
		}
		Assertions.fail("90s内未出现稳定leader");
	}

	private static int leaderPort() {
		for (int i = 0; i < rocksList.size(); i++)
			if (rocksList.get(i).isLeader())
				return ports[i];
		throw new IllegalStateException("no leader");
	}

	/** login前置（原单发断言在30轮压测轮9假红）：RaftRetry(-15)与"无应答"都是瞬态——
	 * 多数派健全时亦可能撞上选主动摇/心跳抖动窗口：-15经处理器透传；无应答是leaderPort()
	 * 取样与connect/send间领导权漂移、请求落在follower被静默丢（只推LeaderIs，60轮结案配方
	 * "无应答⇒重连当前leader"），形态有await-false与异常完成两种：rpc定时器先到时
	 * toResult统一包装为CompletionException(RpcTimeoutException)（soak-20261022-0813
	 * round1实锤，此前只接了裸RpcTimeoutException形态）。换当前leader重连重试（60s上限，
	 * 耗尽仍红不掩盖真缺陷）；其他结果码非瞬态，立即失败。同名session重复login幂等upsert。 */
	private static AsyncSocket loginWithRetry(String sessionName) throws Exception {
		long deadline = System.currentTimeMillis() + 60_000;
		while (true) {
			var sock = requireNonNull(client).connect(leaderPort());
			var login = new Login();
			login.Argument.setSessionName(sessionName);
			login.getUnique().setRequestId(System.nanoTime());
			login.setCreateTime(System.currentTimeMillis());
			login.setTimeout(30_000);
			boolean responded;
			try {
				responded = login.SendForWait(sock, 30_000).await(30_000) && !login.isTimeout();
			} catch (java.util.concurrent.CompletionException e) {
				if (!(e.getCause() instanceof Zeze.Net.RpcTimeoutException))
					throw e;
				responded = false; // await对TCS异常完成抛包装形态——同无应答处理
			}
			if (responded) {
				if (login.getResultCode() == 0)
					return sock;
				sock.close(new java.io.IOException("login RaftRetry, reconnect"));
				Assertions.assertEquals(Procedure.RaftRetry, login.getResultCode(), "login resultCode");
			} else
				sock.close(new java.io.IOException("login no response, reconnect"));
			Assertions.assertTrue(System.currentTimeMillis() < deadline, "login重试耗尽");
			//noinspection BusyWait
			Thread.sleep(500);
		}
	}

	private static @Nullable Long sessionId(Rocks rocks) throws Exception {
		var found = new Long[1];
		sessionTable(rocks).walk((name, value) -> {
			if (SESSION_NAME.equals(name))
				found[0] = value.getSessionId();
			return true;
		});
		return found[0];
	}

	private static boolean converged() throws Exception {
		long last = -1;
		for (var rocks : rocksList) {
			var raft = requireNonNull(rocks.getRaft());
			raft.lock();
			try {
				var log = raft.getLogSequence();
				if (raft.isShutdown || log.getLastApplied() != log.getLastIndex()
						|| last >= 0 && last != log.getLastIndex())
					return false;
				last = log.getLastIndex();
			} finally {
				raft.unlock();
			}
			if (sessionId(rocks) != null)
				return false;
		}
		return leaderRocks() != null;
	}

	private static void restart(int index) throws Exception {
		for (int attempt = 1; ; attempt++) {
			try {
				requireNonNull(rocksList.get(index).getRaft()).getServer().start();
				return;
			} catch (IllegalStateException e) {
				if (!(e.getCause() instanceof java.net.BindException) || attempt >= 20)
					throw e;
				Thread.sleep(500);
			}
		}
	}

	@Test
	@Timeout(200)
	public void testSessionCloseRetryOrReconcile() throws Exception {
		client = new Peer("UnitTest.SessionCloseRetry.Client");
		var socket = loginWithRetry(SESSION_NAME);
		var leader = requireNonNull(leaderRocks());
		var leaderIdx = rocksList.indexOf(leader);
		Assertions.assertEquals(ports[leaderIdx], requireNonNull(socket.getRemoteInet()).getPort());
		var id = requireNonNull(sessionId(leader));
		var server = requireNonNull(leader.getRaft()).getServer();
		Assertions.assertNotNull(server.GetSocket(id));

		// 首次失败返回码只在 closeSession 的日志中可观测。仅收本会话的失败，不把异常当作重试。
		var failed = new java.util.concurrent.CompletableFuture<String>();
		var logger = (org.apache.logging.log4j.core.Logger)org.apache.logging.log4j.LogManager
				.getLogger(ServiceManagerWithRaft.class);
		var capture = new org.apache.logging.log4j.core.appender.AbstractAppender(
				"session-retry", null, null, true, org.apache.logging.log4j.core.config.Property.EMPTY_ARRAY) {
			@Override
			public void append(org.apache.logging.log4j.core.LogEvent event) {
				var message = event.getMessage().getFormattedMessage();
				if (message.startsWith("OnSocketClose session close rc=") && message.endsWith("session=" + SESSION_NAME))
					failed.complete(message);
			}
		};
		var stopped = new ArrayList<Integer>();
		capture.start();
		logger.addAppender(capture);
		try {
			for (int i = 0; i < servers.size(); i++) {
				if (i != leaderIdx) {
					requireNonNull(rocksList.get(i).getRaft()).getServer().stop();
					stopped.add(i);
				}
			}
			socket.close(new java.io.IOException("test disconnect"));
			var message = failed.get(30, java.util.concurrent.TimeUnit.SECONDS);
			Assertions.assertTrue(message.contains("rc=" + Procedure.RaftRetry + ","), message);
			Assertions.assertNull(server.GetSocket(id));
			Assertions.assertEquals(id, sessionId(leader), "失败后原会话仍应存在");
		} finally {
			logger.removeAppender(capture);
			capture.stop();
			Assertions.assertAll(stopped.stream().map(index -> (org.junit.jupiter.api.function.Executable)() -> restart(index)));
		}

		// 等待收敛：退避重试最长约13s，对账周期60s——上限给120s。
		long deadline = System.currentTimeMillis() + 120_000;
		while (System.currentTimeMillis() < deadline) {
			if (converged())
				return; // 清理落地（重试或对账）
			//noinspection BusyWait
			Thread.sleep(500);
		}
		Assertions.fail("会话行在恢复多数派后120s内未被清理（清理返回码未闭环或对账未生效）");
	}
}
