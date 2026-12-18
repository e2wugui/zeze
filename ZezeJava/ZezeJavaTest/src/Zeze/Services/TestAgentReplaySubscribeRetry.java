package Zeze.Services;

import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.nio.file.Path;

import Zeze.Config;
import Zeze.Net.Connector;
import Zeze.Services.ServiceManager.Agent;
import Zeze.Services.ServiceManager.BSubscribeInfo;
import Zeze.Services.ServiceManager.BServiceInfo;
import Zeze.Util.Task;
import harness.Fast;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

/**
 * 真实断线时 replayRegisters 即使空表也会先调用 editService 并失败。
 * 本例验证注册阶段失败后的重试和重连后的订阅恢复。订阅阶段同步失败由
 * TestServiceReplay.synchronousAndAsynchronousSubscriptionFailuresBothRetry 独立注入。
 */
@Fast
public class TestAgentReplaySubscribeRetry {
	// a5专属固定端口（@Fast固定端口独占契约；SM同端口绑TCP+UDP，26/28xxx段在动态端口范围外）
	private static final int PORT = 28610;

	@Test
	public void testReplayFailureAlwaysRegistersRetry(@org.junit.jupiter.api.io.TempDir Path dir) throws Exception {
		Task.tryInitThreadPool();
		var sm = new ServiceManagerServer(null, PORT, SmTestConfig.withDbHome(dir));
		Agent agent = null;
		try {
			var conf = new Config();
			conf.setServerId(5969);
			agent = new Agent(conf);
			var connector = new Connector("127.0.0.1", PORT);
			agent.getClient().getConfig().addConnector(connector);
			agent.start();
			agent.waitReady();
			agent.subscribeService(new BSubscribeInfo("AgentReplay.Svc", 0)); // 订阅态进入重放源

			var replayField = Agent.class.getDeclaredField("replay");
			replayField.setAccessible(true);
			var replayState = replayField.get(agent);
			var retryTaskField = replayState.getClass().getDeclaredField("retryTask");
			retryTaskField.setAccessible(true);

			// 基线：健康连接重放（phase-1空edit + phase-2重订阅都成功），不得登记重试
			final var healthyAgent = agent;
			Assertions.assertDoesNotThrow(healthyAgent::onConnected, "健康重放必须无异常");
			synchronized (replayState) {
				Assertions.assertNull(retryTaskField.get(replayState), "健康重放不得登记重试任务");
			}

			// 断链：关SM后连接死、无自动重连（Connector默认autoReconnect=false），
			// 重放的同步异常（waitConnectorReady 5s超时抛出）必须被catch并转化为重试登记
			sm.close();
			sm = null;
			var client = agent.getClient();
			for (int i = 0; i < 300 && client.getSocket() != null; i++)
				Thread.sleep(10);
			Assertions.assertNull(client.getSocket(), "前置：连接应已断开");
			Assertions.assertDoesNotThrow(healthyAgent::onConnected,
					"重放内任何同步异常必须被内部catch转化为重试，不得原样穿透（链断=FND8-69）");
			Future<?> retry;
			synchronized (replayState) {
				retry = (Future<?>)retryTaskField.get(replayState);
			}
			Assertions.assertNotNull(retry);
			sm = new ServiceManagerServer(null, PORT, SmTestConfig.withDbHome(dir));
			connector.start();
			agent.waitReady();
			// 重连也会触发重放。独立等待原定时任务实际完成，再观察新注册的服务是否可见。
			retry.get(10, TimeUnit.SECONDS);
			var entry = new BServiceInfo("AgentReplay.Svc", "5969", 0, "127.0.0.1", 5969);
			agent.registerService(entry);
			var subscription = agent.getSubscribeStates().get(entry.getServiceName());
			for (int i = 0; i < 300 && subscription.findServiceInfoByIdentity("5969") == null; i++)
				Thread.sleep(10);
			var received = subscription.findServiceInfoByIdentity("5969");
			Assertions.assertNotNull(received);
			Assertions.assertTrue(entry.fullEquals(received));
			synchronized (replayState) {
				Assertions.assertNull(retryTaskField.get(replayState), "恢复后不能继续重试");
			}
		} finally {
			if (agent != null)
				agent.stop();
			if (sm != null)
				sm.close();
		}
	}
}
