package Zeze.Services;

import static java.util.Objects.requireNonNull;
import static Zeze.Services.SmPendingLogScenario.await;

import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import Zeze.Builtin.ServiceManagerWithRaft.BServerState;
import Zeze.Builtin.ServiceManagerWithRaft.BSession;
import Zeze.Builtin.ServiceManagerWithRaft.Edit;
import Zeze.Config;
import Zeze.Net.AsyncSocket;
import Zeze.Raft.CommitNotice;
import Zeze.Raft.PausedFollowers;
import Zeze.Raft.RocksRaft.Rocks;
import Zeze.Services.ServiceManager.BServiceInfo;
import harness.Fast;
import harness.ForkedJvm;
import harness.Regression;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * 失去多数派后，Agent 的失败注销不得误删本地注册，失败注册不得进入重放集合。
 * 分别验证原任期内断连重试和换主后对账清除残留会话。
 */
@Fast
@Regression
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
			cluster.stopPeriodicReconciliation();
			var nodes = cluster.nodes();
			int leaderIndex = RaftClusterWait.awaitLeader(nodes);
			var leader = nodes.get(leaderIndex);
			var raft = requireNonNull(leader.getRaft());
			long term = raft.getLogSequence().getTerm();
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
				Assertions.assertEquals(cluster.leaderPort(), requireNonNull(socket.getRemoteInet()).getPort());

				try (var probe = new SmSessionCloseProbe(leader, DISCONNECTED);
						var ignored = new PausedFollowers(nodes, leader)) {
					assertEditRollback(agent, serviceA, leader, socket, probe);
				}
			} finally {
				agent.close();
			}
			waitSessionsCleaned(nodes, leaderIndex);
			Assertions.assertEquals(term, raft.getLogSequence().getTerm(), "快速重试必须在原任期内完成");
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

	@Test
	@Timeout(200)
	public void newLeaderReconcilesDisconnectedSessionAndRegistration() throws Exception {
		RaftClusterWait.prepareSmSelectors();
		try (var cluster = new SmRaftTestCluster(RaftTestPorts.EDIT_ROLLBACK)) {
			cluster.stopPeriodicReconciliation();
			var nodes = cluster.nodes();
			var old = nodes.get(RaftClusterWait.awaitLeader(nodes));
			var peer = cluster.login(AGENT);
			var add = new Edit();
			add.Argument.getAdd().add(new BServiceInfo("EditRollback.A", "31", 0, "127.0.0.1", 1231));
			Assertions.assertEquals(0, peer.call(add));

			// 阻止旧 Leader 在停网时抢先清理。普通 Peer 不会自动重登接管会话。
			var server = cluster.leaderServer();
			server.lock();
			try {
				requireNonNull(old.getRaft()).getServer().stop();
				try {
					RaftClusterWait.awaitLeader(nodes.stream().filter(n -> n != old).toList());
				} finally {
					restart(old);
				}
				int next = RaftClusterWait.awaitLeader(nodes);
				var leader = nodes.get(next);
				Assertions.assertNotSame(old, leader);
				var progress = new CommitNotice();
				await(() -> {
					nodes.forEach(progress::send);
					return RaftClusterWait.converged(nodes, next);
				}, 30_000, "对账前所有节点应在新 Leader 下追平日志");
				Assertions.assertTrue(hasSession(leader), "对账前新 Leader 应保留断连会话");
				Assertions.assertTrue(hasRegistration(leader), "对账前新 Leader 应保留注册");

				var reconcile = ServiceManagerWithRaft.class.getDeclaredMethod("reconcileSessions");
				reconcile.setAccessible(true);
				reconcile.invoke(cluster.leaderServer());
				Assertions.assertFalse(hasSession(leader), "对账应提交会话删除");
				Assertions.assertFalse(hasRegistration(leader), "对账应提交注册删除");
				waitSessionsCleaned(nodes, next);
			} finally {
				server.unlock();
			}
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

	private static void waitSessionsCleaned(List<Rocks> nodes, int leader) throws Exception {
		var progress = new CommitNotice();
		await(() -> {
			nodes.forEach(progress::send);
			if (!RaftClusterWait.converged(nodes, leader))
				return false;
			for (var node : nodes)
				if (hasSession(node) || hasRegistration(node))
					return false;
			return true;
		}, 30_000, "三个节点应追平日志并清理本测试会话及其注册");
	}

	private static boolean hasSession(Rocks node) throws Exception {
		var found = new boolean[1];
		requireNonNull(node.<String, BSession>getTableTemplate("tSession")).openTable().walk((name, v) -> {
			found[0] = AGENT.equals(name) || DISCONNECTED.equals(name);
			return !found[0];
		});
		return found[0];
	}

	private static boolean hasRegistration(Rocks node) throws Exception {
		var found = new boolean[1];
		requireNonNull(node.<String, BServerState>getTableTemplate("tServerState")).openTable().walk((name, state) -> {
			for (var version : state.getServiceInfosVersion().values())
				for (var info : version.getServiceInfos().values())
					if (AGENT.equals(info.getSessionName())) {
						found[0] = true;
						return false;
					}
			return true;
		});
		return found[0];
	}

	@SuppressWarnings("unchecked")
	private static ConcurrentHashMap<BServiceInfo, BServiceInfo> registersOf(ServiceManagerAgentWithRaft agent)
			throws Exception {
		var f = ServiceManagerAgentWithRaft.class.getDeclaredField("registers");
		f.setAccessible(true);
		return (ConcurrentHashMap<BServiceInfo, BServiceInfo>)f.get(agent);
	}
}
