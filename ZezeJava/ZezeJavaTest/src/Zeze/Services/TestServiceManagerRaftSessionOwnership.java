package Zeze.Services;

import static java.util.Objects.requireNonNull;

import java.util.concurrent.TimeUnit;
import Zeze.Builtin.ServiceManagerWithRaft.BSession;
import Zeze.Builtin.ServiceManagerWithRaft.SetServerLoad;
import Zeze.Builtin.ServiceManagerWithRaft.Edit;
import Zeze.Net.Service;
import Zeze.Services.ServiceManager.BServerLoad;
import Zeze.Transaction.DispatchMode;
import Zeze.Transaction.TransactionLevel;
import Zeze.Builtin.ServiceManagerWithRaft.Login;
import Zeze.Builtin.ServiceManagerWithRaft.UnSubscribe;
import Zeze.Services.ServiceManager.BServiceInfo;
import harness.Fast;
import harness.Regression;
import harness.ForkedJvm;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Fast
@Regression
@ForkedJvm
public class TestServiceManagerRaftSessionOwnership {

	@Test
	@Timeout(240)
	void loginLoadAndSessionOwnership() throws Exception {
		// 在任何订阅产生前检查无观察者应答。各场景独立连接、会话和服务名。
		try (var cluster = new SmRaftTestCluster(RaftTestPorts.OWNERSHIP)) {
			Assertions.assertAll(
					() -> rejectBlankSession(cluster),
					() -> loadBeforeAnySubscriptionReceivesSuccess(cluster),
					() -> currentConnectionCanLoginAgainAndPublish(cluster),
					() -> oldConnectionCannotRemoveReplacementRegistration(cluster),
					() -> oldConnectionCannotUnsubscribeReplacement(cluster));
		}
	}

	private static void currentConnectionCanLoginAgainAndPublish(SmRaftTestCluster cluster) throws Exception {
		var current = cluster.login("SM.Ownership.Current");
		var retry = new Login();
		retry.Argument.setSessionName("SM.Ownership.Current");
		Assertions.assertEquals(0, current.call(retry), "same connection Login retry remains compatible");
		var info = new BServiceInfo("SM.Ownership.CurrentService", "23", 0, "127.0.0.1", 7723);
		var add = new Edit();
		add.Argument.getAdd().add(info);
		Assertions.assertEquals(0, current.call(add));
		var snapshot = current.subscribe(info.getServiceName()).Result.map.get(info.getServiceName());
		Assertions.assertNotNull(requireNonNull(snapshot.getInfos(0)).findServiceInfoByIdentity("23"));
		var unsubscribe = new UnSubscribe();
		unsubscribe.Argument.serviceNames.add(info.getServiceName());
		Assertions.assertEquals(0, current.call(unsubscribe));
	}

	private static void oldConnectionCannotRemoveReplacementRegistration(SmRaftTestCluster cluster) throws Exception {
		var old = cluster.login("SM.Ownership.Publisher");
		var replacement = cluster.login("SM.Ownership.Publisher");
		var observer = cluster.login("SM.Ownership.Observer");
		var info = new BServiceInfo("SM.Ownership.Service", "17", 0, "127.0.0.1", 7717);
		var add = new Edit();
		add.Argument.getAdd().add(info);
		Assertions.assertEquals(0, replacement.call(add));
		Assertions.assertNotNull(requireNonNull(observer.subscribe(info.getServiceName()).Result.map
				.get(info.getServiceName()).getInfos(0)).findServiceInfoByIdentity("17"));

		// 同名重连已经提交，旧 TCP 仍在或其旧队列请求随后执行时都必须拒绝。
		var remove = new Edit();
		remove.Argument.getRemove().add(info);
		long staleCode = old.call(remove);
		var snapshot = observer.subscribe(info.getServiceName()).Result.map.get(info.getServiceName());
		var bucket = snapshot.getInfos(0);
		Assertions.assertAll(
				() -> Assertions.assertEquals(ServiceManagerWithRaft.ErrorNotLogin, staleCode),
				() -> Assertions.assertTrue(bucket != null && bucket.findServiceInfoByIdentity("17") != null,
						"old connection must not delete the replacement's published route"));
	}

	private static void oldConnectionCannotUnsubscribeReplacement(SmRaftTestCluster cluster) throws Exception {
		var old = cluster.login("SM.Ownership.Subscriber");
		var replacement = cluster.login("SM.Ownership.Subscriber");
		replacement.subscribe("SM.Ownership.Feed");
		var unsubscribe = new UnSubscribe();
		unsubscribe.Argument.serviceNames.add("SM.Ownership.Feed");
		Assertions.assertEquals(ServiceManagerWithRaft.ErrorNotLogin, old.call(unsubscribe),
				"superseded connection must not remove the replacement's subscription");

		var publisher = cluster.login("SM.Ownership.FeedPublisher");
		var add = new Edit();
		add.Argument.getAdd().add(new BServiceInfo("SM.Ownership.Feed", "29", 0, "127.0.0.1", 7729));
		Assertions.assertEquals(0, publisher.call(add));
		var notification = replacement.additions.poll(5, TimeUnit.SECONDS);
		Assertions.assertNotNull(notification, "被拒绝的退订不得移除新连接的订阅");
		Assertions.assertEquals("SM.Ownership.Feed", notification.getServiceName());
		Assertions.assertEquals("29", notification.getServiceIdentity());
	}

	private static void rejectBlankSession(SmRaftTestCluster cluster) throws Exception {
		var peer = cluster.connect();
		var valid = "UnitTest.BlankSession.Agent";
		try {
			for (var name : new String[]{"", "   ", valid}) {
				var login = new Login();
				login.Argument.setSessionName(name);
				boolean accepted = name.equals(valid);
				Assertions.assertEquals(accepted ? 0 : ServiceManagerWithRaft.ErrorSessionName,
						peer.call(login, 30_000, 30_000), "同一连接登录 [" + name + "]");
				if (!accepted)
					Assertions.assertTrue(sessionRowsMatch(cluster, valid, false));
			}
			// 合法登录作为复制进度标记，各节点读到它后再查空白行。
			awaitSession(cluster, valid, true);
		} finally {
			peer.stop();
			awaitSession(cluster, valid, false);
		}
	}

	private static void awaitSession(SmRaftTestCluster cluster, String valid, boolean expected) throws Exception {
		var progress = new Zeze.Raft.CommitNotice();
		SmPendingLogScenario.await(() -> {
			cluster.nodes().forEach(progress::send);
			return sessionRowsMatch(cluster, valid, expected);
		}, 60_000, "各节点合法会话行未收敛，期望存在=" + expected);
	}

	private static boolean sessionRowsMatch(SmRaftTestCluster cluster, String valid, boolean expected) throws Exception {
		boolean matched = true;
		for (var rocks : cluster.nodes()) {
			var found = new boolean[1];
			requireNonNull(rocks.<String, BSession>getTableTemplate("tSession")).openTable().walkKey(name -> {
				Assertions.assertFalse(name.isBlank(), "拒绝后的空白会话行");
				if (valid.equals(name))
					found[0] = true;
				return true;
			});
			matched &= found[0] == expected;
		}
		return matched;
	}

	private static void loadBeforeAnySubscriptionReceivesSuccess(SmRaftTestCluster cluster) throws Exception {
		var peer = cluster.login("UnobservedLoadSession");
		peer.AddFactoryHandle(SetServerLoad.TypeId_, new Service.ProtocolFactoryHandle<>(
				SetServerLoad::new, null, TransactionLevel.None, DispatchMode.Direct));
		assertNoObservers(cluster.leaderServer());
		var load = new BServerLoad();
		load.ip = "127.0.0.1";
		load.port = 12345;
		var request = new SetServerLoad(load);
		Assertions.assertEquals(0, peer.call(request, 10_000, 15_000));
		assertNoObservers(cluster.leaderServer());
	}

	private static void assertNoObservers(ServiceManagerWithRaft server) throws Exception {
		var field = ServiceManagerWithRaft.class.getDeclaredField("tableLoadObservers");
		field.setAccessible(true);
		var table = (Zeze.Raft.RocksRaft.Table<?, ?>)field.get(server);
		table.walkKey(key -> Assertions.fail("未订阅时不应产生观察行 " + key));
	}
}
