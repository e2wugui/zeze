package Zeze.Raft;

import harness.Fast;
import Zeze.Raft.Agent;
import Zeze.Raft.ProxyAgent;
import Zeze.Raft.RaftConfig;
import Zeze.Util.Task;
import org.junit.jupiter.api.Test;

/**
 * ProxyAgent 的 agent 生命周期：Agent.stop 必须从进程级单例注销节点注册，
 * 否则同一 JVM 内重建同配置的 agent（环境重建/IDE重跑）命中
 * "duplicate agent node"（2026-08-30 Dbh2FullTest 故障根因）。
 */
@Fast
public class TestProxyAgentRemoveAgent {
	@Test
	public void testStopThenRecreate() throws Exception {
		Task.tryInitThreadPool();
		var raftConfigString = """
				<?xml version="1.0" encoding="utf-8"?>
				<raft Name="">
					<node Host="127.0.0.1" Port="19550" ProxyHost="127.0.0.1" ProxyPort="19560"/>
					<node Host="127.0.0.1" Port="19551" ProxyHost="127.0.0.1" ProxyPort="19560"/>
				</raft>
				""";
		var proxyAgent = new ProxyAgent(1000);
		try {
			// ProxyAgent 没有路由查询接口，直接检查分派时使用的映射及身份。
			var field = ProxyAgent.class.getDeclaredField("agents");
			field.setAccessible(true);
			var routes = (java.util.Map<?, ?>)field.get(proxyAgent);
			var names = RaftConfig.loadFromString(raftConfigString).getNodes().keySet();
			org.junit.jupiter.api.Assertions.assertEquals(2, names.size());
			var agent1 = new Agent("testProxyAgentRemove.1",
					RaftConfig.loadFromString(raftConfigString), null, proxyAgent);
			try {
				agent1.getClient().start();
				for (var name : names)
					org.junit.jupiter.api.Assertions.assertSame(agent1, routes.get(name));
			} finally {
				agent1.stop();
			}
			org.junit.jupiter.api.Assertions.assertTrue(routes.isEmpty());
			var agent2 = new Agent("testProxyAgentRemove.2",
					RaftConfig.loadFromString(raftConfigString), null, proxyAgent);
			try {
				agent2.getClient().start();
				for (var name : names)
					org.junit.jupiter.api.Assertions.assertSame(agent2, routes.get(name));
			} finally {
				agent2.stop();
			}
			org.junit.jupiter.api.Assertions.assertTrue(routes.isEmpty());
		} finally {
			proxyAgent.stop();
		}
	}
}
