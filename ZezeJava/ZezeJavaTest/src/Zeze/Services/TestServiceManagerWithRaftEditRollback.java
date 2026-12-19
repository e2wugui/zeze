package Zeze.Services;

import static java.util.Objects.requireNonNull;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import Zeze.Builtin.ServiceManagerWithRaft.BServerState;
import Zeze.Builtin.ServiceManagerWithRaft.BSession;
import Zeze.Builtin.ServiceManagerWithRaft.Edit;
import Zeze.Config;
import Zeze.Net.AsyncSocket;
import Zeze.Raft.RocksRaft.Rocks;
import Zeze.Services.ServiceManager.BServiceInfo;
import harness.Fast;
import harness.ForkedJvm;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * 失去多数派后，Agent 的失败注销不得误删本地注册，失败注册不得进入重放集合。
 * 在同一故障窗口断开另一条无注册的会话，验证清理失败后会重试，恢复复制后两条会话均清除。
 */
@Fast
@Order(3)
@ForkedJvm
public class TestServiceManagerWithRaftEditRollback {
	private static final String AGENT = "UnitTest.EditRollback.Agent";
	private static final String DISCONNECTED = "UnitTest.SessionCloseRetry.Agent";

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
	public void failedEditsRollBackAndDisconnectedSessionRetries() throws Exception {
		Zeze.Util.Task.tryInitThreadPool();
		RaftClusterWait.prepareSmSelectors();
		try (var cluster = new SmRaftTestCluster(RaftTestPorts.EDIT_ROLLBACK)) {
			var nodes = cluster.nodes();
			RaftClusterWait.awaitLeader(nodes);
			var config = Config.load();
			var sm = requireNonNull(config.getServiceManagerConf());
			sm.setRaftXml(cluster.configFile.toString());
			sm.setSessionName(AGENT);
			var agent = new ServiceManagerAgentWithRaft(config);
			try {
				agent.start();
				agent.waitReady();
				var serviceA = new BServiceInfo("EditRollback.A", "31", 0, "127.0.0.1", 1231);
				agent.registerService(serviceA);
				Assertions.assertTrue(registersOf(agent).containsKey(serviceA), "前置：注册成功");
				var socket = requireNonNull(cluster.login(DISCONNECTED).socket);
				var leader = nodes.stream().filter(Rocks::isLeader).findFirst().orElseThrow();
				Assertions.assertEquals(cluster.leaderPort(), requireNonNull(socket.getRemoteInet()).getPort());
				var stopped = new ArrayList<Rocks>();
				try (var probe = new SmSessionCloseProbe(leader, DISCONNECTED)) {
					for (var node : nodes) {
						if (node != leader) {
							requireNonNull(node.getRaft()).getServer().stop();
							stopped.add(node);
						}
					}
					assertEditRollback(agent, serviceA, leader, socket, probe);
				} finally {
					Assertions.assertAll(stopped.stream().map(node ->
							(org.junit.jupiter.api.function.Executable)() -> restart(node)));
				}
			} finally {
				agent.close();
			}
			waitSessionsCleaned(nodes);
		}
	}

	private static void assertEditRollback(ServiceManagerAgentWithRaft agent, BServiceInfo serviceA,
			Rocks leader, AsyncSocket socket, SmSessionCloseProbe probe) throws Exception {
		// 失败注销：抛错且本地回滚——条目必须仍在（修复前本地已删，僵尸注册）。
		var serviceB = new BServiceInfo("EditRollback.B", "32", 0, "127.0.0.1", 1232);
		var removal = assertEditTimedOut(leader, serviceA, false,
				() -> agent.unRegisterService(serviceA));
		Assertions.assertTrue(registersOf(agent).containsKey(serviceA),
				"注销失败必须回滚本地registers（FND5-31）");
		var raft = requireNonNull(leader.getRaft());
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
		var addition = assertEditTimedOut(leader, serviceB, true,
				() -> agent.registerService(serviceB));
		Assertions.assertNotEquals(removal, addition, "pendingIndex=" + pendingIndex);
		Assertions.assertFalse(registersOf(agent).containsKey(serviceB),
				"注册失败不得残留本地registers（FND5-31）");
		// 前序 Edit 阻止断连清理追加删除日志，迟到提交不能替代本会话的退避重试。
		socket.close(new java.io.IOException("test disconnect"));
		probe.assertRetry(0);
		probe.assertRetry(1);
		raft.lock();
		try {
			Assertions.assertEquals(pendingIndex, raft.getLogSequence().getLastIndex(),
					"前序日志未应用时，不得继续按旧状态追加业务增量");
		} finally {
			raft.unlock();
		}
	}

	private static void restart(Rocks node) throws Exception {
		for (int attempt = 1; ; attempt++) {
			try {
				requireNonNull(node.getRaft()).getServer().start();
				return;
			} catch (IllegalStateException e) {
				if (!(e.getCause() instanceof java.net.BindException) || attempt >= 20)
					throw e;
				Thread.sleep(500);
			}
		}
	}

	/** 恢复后所有节点均追平日志，持久会话和注册均清理；超时或读失败必须使回归失败。 */
	private static void waitSessionsCleaned(List<Rocks> nodes) throws Exception {
		var progress = new Zeze.Raft.CommitNotice();
		long deadline = System.currentTimeMillis() + 120_000;
		while (System.currentTimeMillis() < deadline) {
			nodes.forEach(progress::send);
			var found = new boolean[]{false};
			boolean caughtUp = true;
			long expectedIndex = -1;
			for (var node : nodes) {
				var raft = requireNonNull(node.getRaft());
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
				requireNonNull(node.<String, BSession>getTableTemplate("tSession")).openTable().walk((name, v) -> {
					if (AGENT.equals(name) || DISCONNECTED.equals(name))
						found[0] = true;
					return true;
				});
				requireNonNull(node.<String, BServerState>getTableTemplate("tServerState")).openTable().walk((name, state) -> {
					for (var version : state.getServiceInfosVersion().values())
						for (var info : version.getServiceInfos().values())
							if (AGENT.equals(info.getSessionName()))
								found[0] = true;
					return true;
				});
			}
			if (caughtUp && !found[0] && nodes.stream().anyMatch(Rocks::isLeader))
				return;
			//noinspection BusyWait
			Thread.sleep(50);
		}
		Assertions.fail("恢复多数派后，三个节点应追平日志并清理本测试会话及其注册");
	}

	@SuppressWarnings("unchecked")
	private static ConcurrentHashMap<BServiceInfo, BServiceInfo> registersOf(ServiceManagerAgentWithRaft agent)
			throws Exception {
		var f = ServiceManagerAgentWithRaft.class.getDeclaredField("registers");
		f.setAccessible(true);
		return (ConcurrentHashMap<BServiceInfo, BServiceInfo>)f.get(agent);
	}
}
