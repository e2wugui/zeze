package Zeze.Services;

import static java.util.Objects.requireNonNull;

import org.jspecify.annotations.Nullable;

import java.lang.reflect.Field;
import java.net.ServerSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.concurrent.ConcurrentHashMap;

import Zeze.Services.ServiceManager.BServiceInfo;
import Zeze.Config;
import Zeze.Builtin.ServiceManagerWithRaft.Edit;
import Zeze.Raft.RaftConfig;
import Zeze.Raft.RocksRaft.Rocks;
import Zeze.Raft.LogSequence;
import Zeze.Services.ServiceManagerAgentWithRaft;
import Zeze.Services.ServiceManagerWithRaft;
import Zeze.Util.Task;
import harness.Fast;
import harness.ForkedJvm;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * FND5-31 回归：raft版editService本地先改、远端失败不回滚——remove失败的条目本地已删、
 * 服务端永续残留（重放只有add语义），僵尸注册持续分发流量直到断连。
 * 场景：agent向3节点集群注册成功 → 停两个follower失去多数派（leader保持、Edit无法提交）
 * → 注销/注册均失败抛错 → 断言本地registers已回滚（注销的条目仍在、失败的注册未落）。
 * 基建对齐 TestServiceManagerWithRaftSessionCloseRetry（3节点进程内raft）。
 */
@Fast
@ForkedJvm
public class TestServiceManagerWithRaftEditRollback {

	private static final String RAFT_NAME = "edit_rollback_sm_test";

	// SM raft 族固定段 31970-31999（迁出 freePort 动态口：2026-10-15 负载批实锤 TOCTOU
	// 并发双开——并行类先后分到同口，后开者 RocksDB LOCK 撞活集群；对齐 019872719
	// Onz 迁段先例）。本类基点 31979：31979-31981。
	private static final int[] ports = {31979, 31980, 31981};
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
		for (var server : servers)
			rocksList.add((Rocks)rocksField.get(server));
		waitStableLeader();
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

	// 只替换本次 fixture 的解码工厂。服务端收到目标批次，才允许把客户端超时归因于失去多数派。
	@SuppressWarnings("unchecked")
	private static long assertEditTimedOut(Rocks leader, BServiceInfo service, boolean adding,
			org.junit.jupiter.api.function.Executable action) {
		var server = requireNonNull(leader.getRaft()).getServer();
		var handle = (Zeze.Net.Service.ProtocolFactoryHandle<Edit>)requireNonNull(
				server.findProtocolFactoryHandle(Edit.TypeId_));
		var original = handle.Factory;
		var observed = new java.util.concurrent.atomic.AtomicLong();
		handle.Factory = () -> new Edit() {
			@Override
			public void decode(Zeze.Serialize.IByteBuffer bb) {
				super.decode(bb);
				var changes = adding ? Argument.getAdd() : Argument.getRemove();
				if (changes.contains(service))
					observed.compareAndSet(0, getUnique().getRequestId());
			}
		};
		try {
			var failure = Assertions.assertThrows(java.util.concurrent.CompletionException.class, action);
			var timeout = Assertions.assertInstanceOf(Zeze.Net.RpcTimeoutException.class, failure.getCause());
			Assertions.assertEquals("Timeout", timeout.getMessage(), "requestId=" + observed);
			Assertions.assertNotEquals(0, observed.get(), "服务端未收到 " + service);
			return observed.get();
		} finally {
			handle.Factory = original;
		}
	}

	@Test
	@Timeout(200)
	public void testFailedEditRollsBackLocalRegisters() throws Exception {
		var config = Config.load();
		requireNonNull(config.getServiceManagerConf()).setRaftXml(requireNonNull(raftXmlFile).toString());
		config.getServiceManagerConf().setSessionName("UnitTest.EditRollback.Agent");
		var agent = new ServiceManagerAgentWithRaft(config);
		try {
			agent.start();
			agent.waitReady();

			var serviceA = new BServiceInfo("EditRollback.A", "31", 0, "127.0.0.1", 1231);
			agent.registerService(serviceA);
			Assertions.assertTrue(registersOf(agent).containsKey(serviceA), "前置：注册成功");

			// 停掉两个follower：leader失去多数派，Edit必然无法提交（超时/错误码）。
			var leaderIdx = -1;
			for (int i = 0; i < rocksList.size(); i++)
				if (rocksList.get(i).isLeader())
					leaderIdx = i;
			Assertions.assertTrue(leaderIdx >= 0, "应有leader");
			var stopped = new ArrayList<Integer>();
			for (int i = 0; i < servers.size(); i++)
				if (i != leaderIdx) {
					requireNonNull(rocksList.get(i).getRaft()).getServer().stop();
					stopped.add(i);
				}
			try {
				// 失败注销：抛错且本地回滚——条目必须仍在（修复前本地已删，僵尸注册）。
				var serviceB = new BServiceInfo("EditRollback.B", "32", 0, "127.0.0.1", 1232);
				var removal = assertEditTimedOut(rocksList.get(leaderIdx), serviceA, false,
						() -> agent.unRegisterService(serviceA));
				Assertions.assertTrue(registersOf(agent).containsKey(serviceA),
						"注销失败必须回滚本地registers（FND5-31）");
				var raft = requireNonNull(rocksList.get(leaderIdx).getRaft());
				final long pendingIndex;
				raft.lock();
				try {
					pendingIndex = raft.getLogSequence().getLastIndex();
					Assertions.assertTrue(raft.getLogSequence().getLastApplied() < pendingIndex,
							"多数派中断后存在尚未应用的日志");
				} finally {
					raft.unlock();
				}

				// 失败注册：抛错且本地不落——修复前本地残留，重放会向服务端永远重放该僵尸注册。
				var addition = assertEditTimedOut(rocksList.get(leaderIdx), serviceB, true,
						() -> agent.registerService(serviceB));
				Assertions.assertNotEquals(removal, addition, "pendingIndex=" + pendingIndex);
				Assertions.assertFalse(registersOf(agent).containsKey(serviceB),
						"注册失败不得残留本地registers（FND5-31）");
				raft.lock();
				try {
					Assertions.assertEquals(pendingIndex, raft.getLogSequence().getLastIndex(),
							"前序日志未应用时，不得继续按旧状态追加业务增量");
				} finally {
					raft.unlock();
				}
			} finally {
				// 恢复多数派：closeSession清理与后续重试才能收敛。
				for (var i : stopped)
					requireNonNull(rocksList.get(i).getRaft()).getServer().start();
			}
		} finally {
			// 先关agent触发服务端closeSession（多数派已恢复），定界等待会话清理收敛后再由
			// @AfterAll拆集群——曾在此直接teardown，与closeSession退避重试竞争Service锁，
			// 全量并行时序下@AfterAll（无超时保护）永久挂起拖死整个suite。
			agent.close();
			waitSessionCleaned();
		}
	}

	/** 恢复后所有节点均追平日志，持久会话和注册均清理；超时或读失败必须使回归失败。 */
	private static void waitSessionCleaned() throws Exception {
		var sessionName = "UnitTest.EditRollback.Agent";
		long deadline = System.currentTimeMillis() + 60_000;
		while (System.currentTimeMillis() < deadline) {
			var found = new boolean[]{false};
			boolean caughtUp = true;
			long expectedIndex = -1;
			for (int i = 0; i < servers.size(); ++i) {
				var raft = requireNonNull(rocksList.get(i).getRaft());
				raft.lock();
				try {
					Assertions.assertFalse(raft.isShutdown, "恢复后节点必须保持运行");
					var sequence = raft.getLogSequence();
					var lastIndex = sequence.getLastIndex();
					caughtUp &= sequence.getLastApplied() == lastIndex;
					if (expectedIndex < 0)
						expectedIndex = lastIndex;
					else
						caughtUp &= expectedIndex == lastIndex;
				} finally {
					raft.unlock();
				}
				sessionTableOf(servers.get(i)).walk((name, v) -> {
					if (sessionName.equals(name))
						found[0] = true;
					return true;
				});
				serverStateTableOf(servers.get(i)).walk((name, state) -> {
					for (var version : state.getServiceInfosVersion().values())
						for (var info : version.getServiceInfos().values())
							if (sessionName.equals(info.getSessionName()))
								found[0] = true;
					return true;
				});
			}
			if (caughtUp && !found[0])
				return;
			//noinspection BusyWait
			Thread.sleep(500);
		}
		Assertions.fail("恢复多数派后，三个节点应追平日志并清理本测试会话及其注册");
	}

	@SuppressWarnings("unchecked")
	private static Zeze.Raft.RocksRaft.Table<String, Zeze.Builtin.ServiceManagerWithRaft.BServerState> serverStateTableOf(
			ServiceManagerWithRaft server) throws Exception {
		Field field = ServiceManagerWithRaft.class.getDeclaredField("tableServerState");
		field.setAccessible(true);
		return (Zeze.Raft.RocksRaft.Table<String, Zeze.Builtin.ServiceManagerWithRaft.BServerState>)field.get(server);
	}

	@SuppressWarnings("unchecked")
	private static Zeze.Raft.RocksRaft.Table<String, Zeze.Builtin.ServiceManagerWithRaft.BSession> sessionTableOf(
			ServiceManagerWithRaft server) throws Exception {
		Field f = ServiceManagerWithRaft.class.getDeclaredField("tableSession");
		f.setAccessible(true);
		return (Zeze.Raft.RocksRaft.Table<String, Zeze.Builtin.ServiceManagerWithRaft.BSession>)f.get(server);
	}

	@SuppressWarnings("unchecked")
	private static ConcurrentHashMap<BServiceInfo, BServiceInfo> registersOf(ServiceManagerAgentWithRaft agent)
			throws Exception {
		Field f = ServiceManagerAgentWithRaft.class.getDeclaredField("registers");
		f.setAccessible(true);
		return (ConcurrentHashMap<BServiceInfo, BServiceInfo>)f.get(agent);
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
}
