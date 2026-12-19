package Zeze.Services;

import static java.util.Objects.requireNonNull;
import static Zeze.Services.SmPendingLogScenario.*;

import java.util.concurrent.TimeUnit;
import Zeze.Builtin.ServiceManagerWithRaft.BSession;
import Zeze.Raft.Raft;
import Zeze.Raft.RocksRaft.Rocks;
import Zeze.Transaction.Procedure;
import harness.Fast;
import harness.ForkedJvm;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/** A pending removal must not suppress keep-alive failures or timeouts. */
@Fast
@Order(1)
@ForkedJvm
@Timeout(150)
public class TestServiceManagerWithRaftPendingKeepAlive {
	@Test
	void keepAliveFailureClosesConnectionWhileRemovalIsPending() throws Exception {
		assertKeepAliveClosesConnection(false);
	}

	@Test
	void keepAliveTimeoutClosesConnectionWhileRemovalIsPending() throws Exception {
		assertKeepAliveClosesConnection(true);
	}

	private static void assertKeepAliveClosesConnection(boolean timeout) throws Exception {
		try (var cluster = new SmRaftTestCluster(SmRaftTestCluster.PortRange.PENDING_KEEP_ALIVE)) {
			var sessionName = "SM.PendingLog.KeepAlive";
			var server = cluster.leaderServer();
			var peer = cluster.login(sessionName);
			var info = info("1");
			add(peer, info);
			try (var pending = new PendingRemoval(cluster, peer, info)) {
				var socket = requireNonNull(peer.socket);
				// 在删除已经超时后才启动真实Session探活，排除appendLog持SM锁期间
				// 积累的旧探活超时，确保关闭确实来自本测试注入的失败/超时。
				startKeepAlive(server, pending.leader, sessionName);
				Assertions.assertTrue(peer.answered.await(5, TimeUnit.SECONDS), "必须先成功回复探活");
				Assertions.assertFalse(socket.isClosed(), "成功探活应保持连接");
				if (timeout)
					peer.answerKeepAlive = false;
				else
					peer.keepAliveResultCode = Procedure.LogicError;
				await(() -> (timeout ? peer.ignored : peer.failed).getCount() == 0 && socket.isClosed(), 12_000,
						timeout ? "未决日志期间KeepAlive超时仍应关闭连接" : "未决日志期间KeepAlive失败仍应关闭连接");
				pending.assertPending();
			}
			awaitReplicas(cluster, null);
		}
	}

	private static void startKeepAlive(ServiceManagerWithRaft server, Raft raft, String sessionName) throws Exception {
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
		server.lock();
		try {
			((ServiceManagerServer.Conf)field.get(server)).keepAlivePeriod = 100;
			var previous = (ServiceManagerWithRaft.Session)socket.getUserState();
			previous.cancelKeepAlive();
			socket.setUserState(server.new Session(sessionName, sessionId[0]));
		} finally {
			server.unlock();
		}
	}
}
