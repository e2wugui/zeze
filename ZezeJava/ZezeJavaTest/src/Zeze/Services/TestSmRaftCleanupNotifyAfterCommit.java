package Zeze.Services;

import static java.util.Objects.requireNonNull;

import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.lang.reflect.Field;
import java.net.ServerSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import Zeze.Config;
import Zeze.Raft.LogSequence;
import Zeze.Raft.RaftConfig;
import Zeze.Raft.RaftLog;
import Zeze.Raft.RocksRaft.Changes;
import Zeze.Raft.RocksRaft.Rocks;
import Zeze.Services.ServiceManager.BServiceInfo;
import Zeze.Services.ServiceManager.BSubscribeInfo;
import Zeze.Services.ServiceManagerAgentWithRaft;
import Zeze.Services.ServiceManagerWithRaft;
import Zeze.Util.Task;
import harness.ForkedJvm;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * FND8-64 回归：cleanupSessionRow 的 sendNotifies 在事务体内 appendLog 之前执行——
 * 断连清理事务 RaftRetry 时每试一次就向订阅者重发一批 Edit(remove)（提交前推送），
 * 终败则订阅者已删而 tServerState 残留（视图分叉）。
 * 修复后经 RocksRaft Transaction.runWhileCommit 提交后发送。
 * 阻断两个 follower 的网络后触发会话清理。未提交时不得通知，恢复后检查重新订阅快照，
 * 并以独立的正常提交验证 remove 确实可送达。
 */
@ForkedJvm
public class TestSmRaftCleanupNotifyAfterCommit {
	private static final String RAFT_NAME = "cleanup_notify_sm";
	private static final String SERVICE = "CleanupNotify.Svc";
	private static final String SESSION_A = "UnitTest.CleanupNotify.Reg";
	private static final String SESSION_B = "UnitTest.CleanupNotify.Sub";

	// SM raft 族固定段 31970-31999（迁出 freePort 动态口：2026-10-15 负载批实锤 TOCTOU
	// 并发双开——并行类先后分到同口，后开者 RocksDB LOCK 撞活集群；对齐 019872719
	// Onz 迁段先例）。本类基点 31994：31994-31996。
	private static final int[] ports = {31994, 31995, 31996};
	private static final ArrayList<ServiceManagerWithRaft> servers = new ArrayList<>();
	private static final ArrayList<Rocks> rocksList = new ArrayList<>();
	private static final ArrayList<String> dbHomes = new ArrayList<>();
	private static @Nullable Path raftXmlFile;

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
			LogSequence.deleteDirectory(new java.io.File("127.0.0.1_" + port));
			LogSequence.deleteDirectory(new java.io.File(RAFT_NAME + "_127.0.0.1_" + port));
		}
		for (int i = 0; i < ports.length; i++) {
			var raftConf = RaftConfig.loadFromString(raftXmlString());
			for (var node : raftConf.getNodes().values())
				if (node.getPort() == ports[i])
					nodeNames.add(node.getName());
			servers.add(new ServiceManagerWithRaft(nodeNames.get(i), raftConf, new Config()));
			// FND8-42起Raft构造器经derive私有副本联动DbHome，不再改写传入的raftConf——
			// raftConf.getDbHome()仍是xml Name而非数据目录，收尾删它是空操作，节点目录
			// 127.0.0.1_<port>因此残留。实际目录由节点名派生（derive口径，同上方预清理）。
			dbHomes.add(nodeNames.get(i).replace(':', '_'));
		}
		var rocksField = ServiceManagerWithRaft.class.getDeclaredField("rocks");
		rocksField.setAccessible(true);
		for (var server : servers) {
			rocksList.add((Rocks)rocksField.get(server));
		}
		RaftClusterWait.awaitLeader(rocksList);
	}

	@AfterAll
	@Timeout(90) // 生命周期方法默认不受类/方法级超时保护，显式兜底防拆集群挂起拖死suite
	public static void tearDown() throws Exception {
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
			LogSequence.deleteDirectory(new java.io.File(dbHome));
		dbHomes.clear();
	}

	@Test
	@Timeout(300)
	public void testCleanupNotifySentOnlyAfterCommit() throws Exception {
		var removes = new LinkedBlockingQueue<String>();
		var added = new CountDownLatch(1);
		var removalObserved = new CountDownLatch(1);

		try (var agentA = newAgent(SESSION_A); var agentB = newAgent(SESSION_B)) {
			// A注册、B订阅并收到初始快照（add）
			agentA.start();
			agentA.waitReady();
			agentA.registerService(new BServiceInfo(SERVICE, "64", 0, "127.0.0.1", 1264));

			agentB.setOnChanged(edit -> {
				for (var e : edit.getRemove()) {
					if (!SERVICE.equals(e.getServiceName()))
						continue;
					if ("64".equals(e.getServiceIdentity())) {
						removes.add(e.getServiceIdentity());
						removalObserved.countDown();
					} else if ("65".equals(e.getServiceIdentity()))
						removalObserved.countDown();
				}
				for (var e : edit.getAdd())
					if ("64".equals(e.getServiceIdentity()) && SERVICE.equals(e.getServiceName()))
						added.countDown();
			});
			agentB.start();
			agentB.waitReady();
			agentB.subscribeService(new BSubscribeInfo(SERVICE, 0));
			Assertions.assertTrue(added.await(30, TimeUnit.SECONDS), "前置：订阅者收到初始快照add");

			// quorum不可达：停掉两个follower（FND5-31判例手法，比锁控温和——锁控会令
			// follower积压Apply触发divergence fatalKill）。leader保持（无更高term），
			// 首次清理等待追加及日志命运超时，后续重试由未决日志门禁返回 RaftRetry。
			int leaderIdx = -1;
			for (int i = 0; i < rocksList.size(); i++)
				if (rocksList.get(i).isLeader())
					leaderIdx = i;
			Assertions.assertTrue(leaderIdx >= 0, "应有leader");
			var leader = requireNonNull(rocksList.get(leaderIdx).getRaft());
			var stopped = new ArrayList<Integer>();
			for (int i = 0; i < servers.size(); i++)
				if (i != leaderIdx) {
					requireNonNull(rocksList.get(i).getRaft()).getServer().stop();
					stopped.add(i);
				}
			try (var probe = new SmSessionCloseProbe(rocksList.get(leaderIdx), SESSION_A)) {
				// 突然杀掉A到leader的连接（raft客户端与各节点均有连接，须按远端端口定位）：
				// 服务端OnSocketClose→closeSession→清理事务必然RaftRetry。
				// 修复前：sendNotifies在事务体内appendLog之前即时发出（首次尝试即达订阅者）。
				var raftClientField = ServiceManagerAgentWithRaft.class.getDeclaredField("raftClient");
				raftClientField.setAccessible(true);
				var netClient = ((Zeze.Raft.Agent)raftClientField.get(agentA)).getClient();
				var socketMapField = Zeze.Net.Service.class.getDeclaredField("socketMap");
				socketMapField.setAccessible(true);
				@SuppressWarnings("unchecked")
				var socketMap = (Zeze.Util.LongConcurrentHashMap<Zeze.Net.AsyncSocket>)socketMapField.get(netClient);
				var leaderPort = ports[leaderIdx];
				long before;
				leader.lock();
				try {
					before = leader.getLogSequence().getLastIndex();
				} finally {
					leader.unlock();
				}
				var killed = new int[]{0};
				for (var it = socketMap.entryIterator(); it.moveToNext(); ) {
					var so = it.value();
					if (requireNonNull(so).getRemoteAddress() instanceof java.net.InetSocketAddress rsa && rsa.getPort() == leaderPort) {
						so.close(new Exception("cleanup-notify test kill"));
						killed[0]++;
					}
				}
				Assertions.assertEquals(1, killed[0], "应恰好杀掉A到leader的一条连接");
				// 立即关闭A的整个客户端（阻止自动重连+重Login重建会话行——否则重登录的
				// Login与清理重试在恢复后竞争提交，清理可能命中\"已被新连接接管\"守卫而跳过）
				agentA.close();

				// 阻塞窗口（15s；修复前的首次事务体内即时发送
				// 在1s内即达订阅者）内不得收到remove：修复后经runWhileCommit注册，回滚不触发。
				Assertions.assertNull(removes.poll(15, TimeUnit.SECONDS),
						"uncommitted cleanup must not send a removal while quorum is unavailable");
				probe.assertRetry(0);
				probe.assertRetry(1);
				leader.lock();
				try {
					var seq = leader.getLogSequence();
					Assertions.assertTrue(seq.getLastIndex() > before && seq.getCommitIndex() <= before,
							"隔离期间必须实际出现未提交的清理日志");
					Assertions.assertTrue(hasPendingRemoval(seq, before), "未决日志必须删除失联会话自身");
					Assertions.assertTrue(removes.isEmpty(), "恢复多数派前不得收到 remove");
				} finally {
					leader.unlock();
				}
			} finally {
				// 恢复多数派：清理重试才能收敛。
				for (var i : stopped)
					requireNonNull(rocksList.get(i).getRaft()).getServer().start();
			}

			// 恢复多数派：清理事务重试提交成功后，remove经commit actions送达订阅者。
			// 注：raft存在既有"假失败"窗口（appendLog等待恰在quorum恢复边界超时，而日志
			// 条目随后仍被提交——LogSequence判例自认）——该次尝试的commit actions被丢弃、
			// 后续重试因行已清而空转，通知丢失属框架既有语义（对齐ProcessEditRequest应答
			// 的同窗口），订阅者由重连全量快照收敛。送达与未送达两种终态都接受，但都不得
			// 出现"提交前送达"（上方窗口断言已覆盖）或重复送达。
			awaitCleaned(90_000, List.of(SESSION_A));
			assertFreshSnapshotAndCommittedRemoval();
			// B serializes onChanged callbacks. Once it sees the later control removal (65),
			// a missing 64 is allowed. Keep the full observation budget if B lost its stream.
			removalObserved.await(60, TimeUnit.SECONDS);
			if (removes.poll(5, TimeUnit.SECONDS) != null)
				Assertions.assertNull(removes.poll(5, TimeUnit.SECONDS), "duplicate removal of 64");
		} finally {
			awaitCleaned(60_000, List.of(SESSION_A, SESSION_B, "Control.Reg", "Control.Sub"));
		}
	}

	private static boolean hasPendingRemoval(LogSequence seq, long before) throws Exception {
		var read = LogSequence.class.getDeclaredMethod("readLog", long.class);
		read.setAccessible(true);
		for (long i = before + 1; i <= seq.getLastIndex(); i++) {
			var entry = (RaftLog)read.invoke(seq, i);
			if (entry != null && entry.getLog() instanceof Changes changes
					&& changes.getRecords().entrySet().stream().anyMatch(row ->
							SESSION_A.equals(row.getKey().key) && "tSession".equals(row.getValue().getTableTemplateName())
									&& row.getValue().getState() == Changes.Record.Remove))
				return true;
		}
		return false;
	}

	private static ServiceManagerAgentWithRaft newAgent(String name) throws Exception {
		var config = Config.load();
		var sm = requireNonNull(config.getServiceManagerConf());
		sm.setRaftXml(requireNonNull(raftXmlFile).toString());
		sm.setSessionName(name);
		return new ServiceManagerAgentWithRaft(config);
	}

	private static void assertFreshSnapshotAndCommittedRemoval() throws Exception {
		var removed = new CountDownLatch(1);
		try (var subscriber = newAgent("Control.Sub")) {
			subscriber.setOnChanged(edit -> {
				for (var info : edit.getRemove())
					if (SERVICE.equals(info.getServiceName()) && "65".equals(info.getServiceIdentity()))
						removed.countDown();
			});
			subscriber.start();
			subscriber.waitReady();
			try (var publisher = newAgent("Control.Reg")) {
				publisher.start();
				publisher.waitReady();
				publisher.registerService(new BServiceInfo(SERVICE, "65", 0, "127.0.0.1", 1265));
				var snapshot = subscriber.subscribeService(new BSubscribeInfo(SERVICE, 0));
				Assertions.assertNotNull(snapshot.findServiceInfoByIdentity("65"), "新连接须读到活跃注册");
				Assertions.assertNull(snapshot.findServiceInfoByIdentity("64"), "快照中不得再有失联注册");
				Assertions.assertEquals(1, removed.getCount(), "关闭前不得移除");
			}
			Assertions.assertTrue(removed.await(30, TimeUnit.SECONDS), "正常清理提交必须通知订阅者");
		}
	}

	private static void awaitCleaned(long timeoutMs, List<String> sessions) throws Exception {
		var f = ServiceManagerWithRaft.class.getDeclaredField("tableSession");
		f.setAccessible(true);
		long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs);
		while (true) {
			var remaining = new ArrayList<String>();
			for (var server : servers) {
				@SuppressWarnings("unchecked")
				var table = (Zeze.Raft.RocksRaft.Table<String, Zeze.Builtin.ServiceManagerWithRaft.BSession>)f.get(server);
				table.walkKey(name -> {
					if (sessions.contains(name))
						remaining.add(name);
					return true;
				});
			}
			if (remaining.isEmpty()) {
				for (int i = 0; i < rocksList.size(); i++)
					if (rocksList.get(i).isLeader() && RaftClusterWait.converged(rocksList, i))
						return;
			}
			Assertions.assertTrue(System.nanoTime() < deadline, "副本未追平或仍有未清理会话: " + remaining);
			Thread.sleep(500);
		}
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
}
