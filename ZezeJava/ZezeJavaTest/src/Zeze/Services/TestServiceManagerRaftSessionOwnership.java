package Zeze.Services;

import static java.util.Objects.requireNonNull;

import java.util.concurrent.TimeUnit;
import Zeze.Builtin.ServiceManagerWithRaft.Edit;
import Zeze.Builtin.ServiceManagerWithRaft.Login;
import Zeze.Builtin.ServiceManagerWithRaft.UnSubscribe;
import Zeze.Services.ServiceManager.BServiceInfo;
import harness.Fast;
import harness.ForkedJvm;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Fast
@ForkedJvm
public class TestServiceManagerRaftSessionOwnership {

	@Test
	@Timeout(240)
	void onlyCurrentConnectionsCanMutateRegistrationsAndSubscriptions() throws Exception {
		// Disjoint session and service names. No scenario changes the cluster or closes another peer.
		try (var cluster = new SmRaftTestCluster(SmRaftTestCluster.PortRange.OWNERSHIP)) {
			Assertions.assertAll(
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
}
