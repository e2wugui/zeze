package Zeze.Services;

import static java.util.Objects.requireNonNull;
import static Zeze.Services.SmPendingLogScenario.*;

import Zeze.Builtin.ServiceManagerWithRaft.Edit;
import Zeze.Net.Service;
import Zeze.Raft.GetLeader;
import Zeze.Raft.StartServerConnector;
import Zeze.Raft.StopServerConnector;
import Zeze.Transaction.DispatchMode;
import Zeze.Transaction.Procedure;
import Zeze.Transaction.TransactionLevel;
import harness.Fast;
import harness.ForkedJvm;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/** Management requests must proceed, but edits must wait for the pending removal. */
@Fast
@Order(1)
@ForkedJvm
@Timeout(150)
public class TestServiceManagerWithRaftPendingLogDispatch {
	@Test
	void managementRequestsRunWhileRemovalIsPending() throws Exception {
		try (var cluster = new SmRaftTestCluster(SmRaftTestCluster.PortRange.PENDING_LOG)) {
			var peer = cluster.login("SM.PendingLog.Management");
			peer.AddFactoryHandle(GetLeader.TypeId_, new Service.ProtocolFactoryHandle<>(
					GetLeader::new, null, TransactionLevel.None, DispatchMode.Direct));
			peer.AddFactoryHandle(StopServerConnector.TypeId_, new Service.ProtocolFactoryHandle<>(
					StopServerConnector::new, null, TransactionLevel.None, DispatchMode.Direct));
			peer.AddFactoryHandle(StartServerConnector.TypeId_, new Service.ProtocolFactoryHandle<>(
					StartServerConnector::new, null, TransactionLevel.None, DispatchMode.Direct));
			var info = info("1");
			add(peer, info);
			try (var pending = new PendingRemoval(cluster, peer, info)) {
				var get = new GetLeader();
				Assertions.assertEquals(0, peer.call(get), "未决日志不能阻止查询Leader");
				Assertions.assertEquals(0, peer.call(new StopServerConnector()), "未决日志不能阻止停止连接");
				pending.leader.getServer().getConfig().forEachConnector(c ->
						Assertions.assertNull(c.getSocket(), "停止请求必须实际停止Connector"));
				Assertions.assertEquals(0, peer.call(new StartServerConnector()), "未决日志不能阻止恢复连接");
				pending.leader.getServer().getConfig().forEachConnector(c ->
						Assertions.assertNotNull(c.getSocket(), "启动请求必须实际重建Connector"));
				pending.assertPending();
			}
			awaitReplicas(cluster, null);
		}
	}

	@Test
	void sameServiceAndVersionCanRegisterAgainAfterPendingLastRemoval() throws Exception {
		try (var cluster = new SmRaftTestCluster(SmRaftTestCluster.PortRange.PENDING_LOG)) {
			var peer = cluster.login("SM.PendingLog.Publisher");
			var oldInfo = info("1");
			var newInfo = info("2");
			add(peer, oldInfo);
			awaitReplicas(cluster, oldInfo);
			try (var pending = new PendingRemoval(cluster, peer, oldInfo)) {
				// 旧状态仍有v7桶；若放行，会产生修改已有v7 Bean的增量，而前序删除将移除此桶。
				Assertions.assertTrue(replicasContain(cluster, oldInfo), "超时删除尚未应用，基线仍包含旧版本桶");
				var retry = new Edit();
				retry.Argument.getAdd().add(newInfo);
				Assertions.assertEquals(Procedure.RaftRetry, peer.call(retry), "须拒绝基于旧版本桶生成增量");
				pending.assertPending();
			}
			// 恢复多数派后，迟到的删除必须真正落到全部节点，不能只验证返回了重试码。
			awaitReplicas(cluster, null);
			var current = cluster.login("SM.PendingLog.Publisher");
			add(current, newInfo);
			awaitReplicas(cluster, newInfo);
			var snapshot = current.subscribe(SERVICE).Result.map.get(SERVICE);
			var infos = requireNonNull(snapshot.getInfos(VERSION));
			Assertions.assertNull(infos.findServiceInfoByIdentity(oldInfo.getServiceIdentity()));
			Assertions.assertNotNull(infos.findServiceInfoByIdentity(newInfo.getServiceIdentity()));
		}
	}
}
