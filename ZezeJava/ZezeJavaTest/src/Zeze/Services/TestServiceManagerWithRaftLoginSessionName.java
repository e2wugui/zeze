package Zeze.Services;

import static java.util.Objects.requireNonNull;

import java.lang.reflect.Field;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import Zeze.Builtin.ServiceManagerWithRaft.BSession;
import Zeze.Builtin.ServiceManagerWithRaft.Login;
import Zeze.Net.AsyncSocket;
import Zeze.Net.Connector;
import Zeze.Raft.LeaderIs;
import Zeze.Raft.RaftConfig;
import Zeze.Raft.RocksRaft.Rocks;
import Zeze.Raft.RocksRaft.Table;
import Zeze.Services.HandshakeClient;
import Zeze.Services.ServiceManagerWithRaft;
import Zeze.Transaction.DispatchMode;
import Zeze.Transaction.TransactionLevel;
import Zeze.Util.Task;
import harness.Fast;
import harness.ForkedJvm;

/**
 * FND5-35（A3）回归：sessionName为tSession主键兼会话归属凭证，空白名（&lt;ServiceManagerConf&gt;
 * 漏配sessionName属性时Config解析为空串）会使多个server共享同一会话行互相接管——推送错乱、
 * 断连连带注销对方注册订阅，表现为服务闪断。
 * <p>
 * 修复：(1) 服务端Login拒绝空白名（ErrorSessionName=-21，拒绝在getOrAdd之前，不产生会话行/
 * userState副作用）；(2) ServiceManagerAgentWithRaft构造器对空白名fail-fast（经Application+
 * ServiceManager=raft路径已有projectName#serverId默认，不受影响）。唯一性仍为部署契约（方案B）。
 * <p>
 * 3节点raft+裸协议客户端（对齐TestServiceManagerWithRaftCommitThenResponse基建，理由同：
 * Agent登录重试风暴与SMServer单线程化dispatch锁叠加会活锁）。
 */
@Fast
@ForkedJvm
public class TestServiceManagerWithRaftLoginSessionName {

	private static final String RAFT_NAME = "blank_session_sm_test";
	private static final String VALID_SESSION = "UnitTest.BlankSession.Agent";

	// SM raft 族固定段 31970-31999（迁出 freePort 动态口：2026-10-15 负载批实锤 TOCTOU
	// 并发双开——并行类先后分到同口，后开者 RocksDB LOCK 撞活集群；对齐 019872719
	// Onz 迁段先例）。本类基点 31985：31985-31987。
	private static final int[] ports = {31985, 31986, 31987};
	private static final ArrayList<ServiceManagerWithRaft> servers = new ArrayList<>();
	private static final ArrayList<Rocks> rocksList = new ArrayList<>();
	private static final AtomicLong requestIds = new AtomicLong();

	/** 裸协议raft客户端：仅需Login应答与LeaderIs解码。 */
	private static final class Peer extends HandshakeClient {
		Peer(String name) throws Exception {
			super(name, new Zeze.Config());
			// LeaderIs：raft服务端会向所有已握手的连接推送，必须注册才能解码。
			AddFactoryHandle(LeaderIs.TypeId_, new ProtocolFactoryHandle<>(
					LeaderIs::new, p -> 0, TransactionLevel.None, DispatchMode.Critical));
			// 应答工厂必须注册：不注册会被UnknownProtocol关闭连接，SendForWait永远等不到应答。
			AddFactoryHandle(Login.TypeId_, new ProtocolFactoryHandle<>(
					Login::new, null, TransactionLevel.None, DispatchMode.Direct));
		}

		AsyncSocket connect(int port) throws Exception {
			// WaitReady()固定5s超时：全量负载下握手可能超时，有界重试（对齐族内测试的负载加固）。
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
		int cpuCount = Runtime.getRuntime().availableProcessors();
		if (Zeze.Net.Selectors.getInstance().getCount() < cpuCount)
			Zeze.Net.Selectors.getInstance().add(cpuCount - Zeze.Net.Selectors.getInstance().getCount());
		var nodeNames = new ArrayList<String>();
		for (int i = 0; i < ports.length; i++) {
			var raftConf = RaftConfig.loadFromString(raftXmlString());
			for (var node : raftConf.getNodes().values())
				if (node.getPort() == ports[i])
					nodeNames.add(node.getName());
			raftConf.setDbHome(root.resolve("node-" + i).toString());
			servers.add(new ServiceManagerWithRaft(nodeNames.get(i), raftConf, new Zeze.Config()));
		}
		waitStableLeader();
	}

	@AfterAll
	@Timeout(90) // 生命周期方法默认不受类/方法级超时保护，显式兜底防拆集群挂起拖死suite
	public static void tearDown() throws Exception {
		Assertions.assertAll(servers.stream().map(server -> (org.junit.jupiter.api.function.Executable)server::close));
	}

	@Test
	@Timeout(200)
	public void testBlankSessionNameLoginRejected() throws Exception {
		var peer = new Peer("blank_session_peer");
		try {
			var sock = peer.connect(leaderPort());
			Assertions.assertEquals(ServiceManagerWithRaft.ErrorSessionName, sendLogin(sock, ""), "空串");
			Assertions.assertEquals(ServiceManagerWithRaft.ErrorSessionName, sendLogin(sock, "   "), "纯空白");
			Assertions.assertTrue(sessionRowsMatch(false), "合法登录前应无会话");

			// 同一连接上的合法登录也作为复制进度标记，各节点读到它以后再复查空白行。
			Assertions.assertEquals(0, sendLogin(sock, VALID_SESSION), "拒绝后同连接应能登录");
			waitForSession(true);
		} finally {
			// 先关客户端触发服务端closeSession，定界等待会话清理收敛后再由@AfterAll拆集群
			// （对齐TestServiceManagerWithRaftEditRollback：与closeSession退避重试竞争会挂起teardown）。
			peer.stop();
			waitForSession(false);
		}
	}

	private static long sendLogin(AsyncSocket sock, String sessionName) throws Exception {
		var login = new Login();
		login.Argument.setSessionName(sessionName);
		login.getUnique().setRequestId(requestIds.incrementAndGet());
		login.setCreateTime(System.currentTimeMillis());
		login.setTimeout(30_000);
		Assertions.assertTrue(login.SendForWait(sock, 30_000).await(30_000), "Login 未返回");
		Assertions.assertFalse(login.isTimeout(), "Login 超时");
		return login.getResultCode();
	}

	private static boolean sessionRowsMatch(boolean expected) throws Exception {
		boolean matched = true;
		for (var server : servers) {
			var found = new boolean[1];
			sessionTableOf(server).walkKey(name -> {
				Assertions.assertFalse(name.isBlank(), "拒绝后的空白会话行");
				if (VALID_SESSION.equals(name))
					found[0] = true;
				return true;
			});
			matched &= found[0] == expected;
		}
		return matched;
	}

	private static void waitForSession(boolean expected) throws Exception {
		long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60);
		while (!sessionRowsMatch(expected)) {
			Assertions.assertTrue(System.nanoTime() < deadline, "各节点合法会话行未收敛，期望存在=" + expected);
			Thread.sleep(100);
		}
	}

	@SuppressWarnings("unchecked")
	private static Table<String, BSession> sessionTableOf(ServiceManagerWithRaft server) throws Exception {
		Field f = ServiceManagerWithRaft.class.getDeclaredField("tableSession");
		f.setAccessible(true);
		return (Table<String, BSession>)f.get(server);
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

	private static int leaderPort() {
		for (int i = 0; i < rocksList.size(); i++)
			if (rocksList.get(i).isLeader())
				return ports[i];
		throw new IllegalStateException("no leader");
	}

	private static void waitStableLeader() throws Exception {
		var rocksField = ServiceManagerWithRaft.class.getDeclaredField("rocks");
		rocksField.setAccessible(true);
		for (var server : servers)
			rocksList.add((Rocks)rocksField.get(server));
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
}
