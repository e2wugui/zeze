package Zeze.Services;

import static java.util.Objects.requireNonNull;
import static Zeze.Services.TestServiceManagerUnsubscribeOrdering.*;

import Zeze.Config;
import Zeze.Services.ServiceManager.AbstractAgent;
import Zeze.Services.ServiceManager.BSubscribeInfo;
import Zeze.Util.Action1;
import harness.Fast;
import harness.Regression;
import harness.ForkedJvm;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Fast
@Order(3)
@ForkedJvm
public class TestServiceManagerRaftUnsubscribeOrdering {
	@Regression
	@Test
	@Timeout(240)
	void raftUnsubscribePreservesRejectedAndNewerSubscriptions() throws Exception {
		// 两个独立 Agent、会话及订阅名。仅拒绝路径用同名连接接管会话。
		try (var cluster = new SmRaftTestCluster(RaftTestPorts.UNSUBSCRIBE)) {
			Assertions.assertAll(
					() -> withAgent(cluster, "SM.Unsubscribe.Ordering",
							TestServiceManagerUnsubscribeOrdering::assertResubscribeSurvives),
					() -> withAgent(cluster, "SM.Unsubscribe.RejectedAgent", agent -> {
						var state = agent.subscribeService(new BSubscribeInfo("SM.Unsubscribe.Rejected", 0));
						cluster.login("SM.Unsubscribe.RejectedAgent");
						assertRejectedSubscriptionSurvives(agent, state, ServiceManagerWithRaft.ErrorNotLogin);
					}));
		}
	}

	private static void withAgent(SmRaftTestCluster cluster, String session,
			Action1<AbstractAgent> check) throws Exception {
		var config = Config.load();
		var sm = requireNonNull(config.getServiceManagerConf());
		sm.setRaftXml(cluster.configFile.toString());
		sm.setSessionName(session);
		try (var agent = new ServiceManagerAgentWithRaft(config)) {
			agent.start();
			waitReadyWithRetry(agent);
			check.run(agent);
		}
	}
}
