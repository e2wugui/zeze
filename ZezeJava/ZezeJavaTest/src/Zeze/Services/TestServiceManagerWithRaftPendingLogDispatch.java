package Zeze.Services;

import static java.util.Objects.requireNonNull;
import static Zeze.Services.SmPendingLogScenario.*;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import Zeze.Builtin.ServiceManagerWithRaft.BSession;
import Zeze.Builtin.ServiceManagerWithRaft.Edit;
import Zeze.Net.AsyncSocket;
import Zeze.Net.RpcExpiry;
import Zeze.Net.Service;
import Zeze.Raft.GetLeader;
import Zeze.Raft.Raft;
import Zeze.Raft.RocksRaft.Rocks;
import Zeze.Raft.StartServerConnector;
import Zeze.Raft.StopServerConnector;
import Zeze.Transaction.DispatchMode;
import Zeze.Transaction.Procedure;
import Zeze.Transaction.TransactionLevel;
import harness.Fast;
import harness.Regression;
import harness.ForkedJvm;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/** Management requests must proceed, but edits must wait for the pending removal. */
@Fast
@Regression
@Order(1)
@ForkedJvm
@Timeout(150)
public class TestServiceManagerWithRaftPendingLogDispatch {
	@Test
	void pendingRemovalAllowsManagementAndFencesEditsAfterStepDown() throws Exception {
		try (var cluster = new SmRaftTestCluster(RaftTestPorts.PENDING_LOG)) {
			var peer = cluster.login("SM.PendingLog.Publisher");
			peer.AddFactoryHandle(GetLeader.TypeId_, new Service.ProtocolFactoryHandle<>(
					GetLeader::new, null, TransactionLevel.None, DispatchMode.Direct));
			peer.AddFactoryHandle(StopServerConnector.TypeId_, new Service.ProtocolFactoryHandle<>(
					StopServerConnector::new, null, TransactionLevel.None, DispatchMode.Direct));
			peer.AddFactoryHandle(StartServerConnector.TypeId_, new Service.ProtocolFactoryHandle<>(
					StartServerConnector::new, null, TransactionLevel.None, DispatchMode.Direct));
			var failureName = "SM.PendingLog.Failure";
			var timeoutName = "SM.PendingLog.Timeout";
			var failure = cluster.login(failureName);
			var timeout = cluster.login(timeoutName);
			var oldInfo = info("1");
			var newInfo = info("2");
			add(peer, oldInfo);
			awaitReplicas(cluster, oldInfo);
			var server = cluster.leaderServer();
			var pending = new PendingRemoval(cluster, peer, oldInfo);
			try (pending) {
				// 旧状态仍有v7桶；若放行，会产生修改已有v7 Bean的增量，而前序删除将移除此桶。
				Assertions.assertTrue(replicasContain(cluster, oldInfo), "超时删除尚未应用，基线仍包含旧版本桶");
				var retry = new Edit();
				retry.Argument.getAdd().add(newInfo);
				// 无主时普通请求不能在旧节点执行，裸 RPC 收不到业务应答。
				retry.getUnique().setRequestId(Long.MAX_VALUE);
				retry.setCreateTime(System.currentTimeMillis());
				retry.setIgnoreDebugTimeout(true);
				var done = new CountDownLatch(1);
				Assertions.assertTrue(retry.Send(requireNonNull(peer.socket), r -> {
					done.countDown();
					return 0;
				}, 500));
				Assertions.assertTrue(done.await(5, TimeUnit.SECONDS));
				Assertions.assertTrue(retry.isTimeout());
				var rocks = (Rocks)pending.leader.getStateMachine();
				Assertions.assertEquals(Procedure.RaftRetry,
						rocks.newProcedure(() -> Assertions.fail("未决期间不得生成业务增量")).call());
				pending.assertPending();

				// 删除超时后才启动探活，排除 appendLog 持锁时积累的超时。独立连接共享同一未决日志。
				failure.keepAliveSender = startKeepAlive(server, pending.leader, failureName);
				timeout.keepAliveSender = startKeepAlive(server, pending.leader, timeoutName);
				for (var probe : java.util.List.of(failure, timeout)) {
					Assertions.assertTrue(probe.answered.await(5, TimeUnit.SECONDS), "必须先成功回复探活");
					Assertions.assertFalse(requireNonNull(probe.socket).isClosed(), "成功探活应保持连接");
				}
				failure.keepAliveResultCode = Procedure.LogicError;
				await(() -> failure.failed.getCount() == 0 && requireNonNull(failure.socket).isClosed(),
						12_000, "未决日志期间KeepAlive失败仍应关闭连接");
				Assertions.assertFalse(requireNonNull(timeout.socket).isClosed());
				Assertions.assertFalse(requireNonNull(timeout.keepAliveSender).isClosed());
				timeout.answerKeepAlive = false;
				Assertions.assertTrue(timeout.ignored.await(5, TimeUnit.SECONDS), "对端必须收到并忽略真实探活");
				RpcExpiry.expireCallback(requireNonNull(timeout.keepAliveSender), requireNonNull(timeout.faultProbes.peek()));
				await(() -> requireNonNull(timeout.socket).isClosed(),
						12_000, "未决日志期间KeepAlive超时仍应关闭连接");
				// 若某个回调误关两条连接，另一条在途 RPC 会被 dispose 成 ErrorSendFail。
				assertProbeResult(failure, false, Procedure.LogicError);
				assertProbeResult(timeout, true, Procedure.Timeout);
				pending.assertPending();

				// 先验证业务门禁，再操作连接，避免用断网掩盖一次错误放行。
				var get = new GetLeader();
				Assertions.assertEquals(Procedure.Unknown, peer.call(get), "原节点必须应答查询并报告暂时无主");
				Assertions.assertEquals(0, peer.call(new StopServerConnector()), "未决日志不能阻止停止连接");
				pending.leader.getServer().getConfig().forEachConnector(c ->
						Assertions.assertNull(c.getSocket(), "停止请求必须实际停止Connector"));
				Assertions.assertEquals(0, peer.call(new StartServerConnector()), "未决日志不能阻止恢复连接");
				pending.leader.getServer().getConfig().forEachConnector(c ->
						Assertions.assertNotNull(c.getSocket(), "启动请求必须实际重建Connector"));
				pending.assertPending();
			}
			boolean removed = pending.awaitRemovalOutcome();
			awaitReplicas(cluster, removed ? null : oldInfo);
			var current = cluster.login("SM.PendingLog.Publisher");
			if (!removed) {
				var remove = new Edit();
				remove.Argument.getRemove().add(oldInfo);
				Assertions.assertEquals(0, current.call(remove));
				awaitReplicas(cluster, null);
			}
			add(current, newInfo);
			awaitReplicas(cluster, newInfo);
			var snapshot = current.subscribe(SERVICE).Result.map.get(SERVICE);
			var infos = requireNonNull(snapshot.getInfos(VERSION));
			Assertions.assertNull(infos.findServiceInfoByIdentity(oldInfo.getServiceIdentity()));
			Assertions.assertNotNull(infos.findServiceInfoByIdentity(newInfo.getServiceIdentity()));
		}
	}

	private static void assertProbeResult(SmRaftTestCluster.Peer peer, boolean timedOut, long code) {
		var sender = requireNonNull(peer.keepAliveSender);
		Assertions.assertTrue(sender.isClosed());
		Assertions.assertTrue(peer.faultProbes.stream().anyMatch(request -> request.getSender() == sender
				&& request.isTimeout() == timedOut && request.getResultCode() == code),
				() -> "未观察到对应探活回调，期望 timeout=" + timedOut + ", code=" + code);
	}

	private static AsyncSocket startKeepAlive(ServiceManagerWithRaft server, Raft raft, String sessionName) throws Exception {
		var rocks = (Rocks)raft.getStateMachine();
		var table = requireNonNull(rocks.<String, BSession>getTableTemplate("tSession")).openTable();
		var sessionId = new long[1];
		table.walk((name, row) -> {
			if (sessionName.equals(name))
				sessionId[0] = row.getSessionId();
			return true;
		});
		var socket = requireNonNull(raft.getServer().GetSocket(sessionId[0]));
		var field = ServiceManagerWithRaft.class.getDeclaredField("conf");
		field.setAccessible(true);
		var conf = (ServiceManagerServer.Conf)field.get(server);
		server.lock();
		int period = conf.keepAlivePeriod;
		try {
			conf.keepAlivePeriod = 100;
			var previous = (ServiceManagerWithRaft.Session)socket.getUserState();
			previous.cancelKeepAlive();
			socket.setUserState(server.new Session(sessionName, sessionId[0]));
			return socket;
		} finally {
			conf.keepAlivePeriod = period;
			server.unlock();
		}
	}
}
