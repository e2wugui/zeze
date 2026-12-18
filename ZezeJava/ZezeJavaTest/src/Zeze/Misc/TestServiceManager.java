package Zeze.Misc;

import static java.util.Objects.requireNonNull;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import Zeze.Net.Binary;
import Zeze.Services.ServiceManager.AbstractAgent;
import Zeze.Services.ServiceManager.BServerLoad;
import Zeze.Services.ServiceManager.BServiceInfo;
import Zeze.Services.ServiceManager.BServiceInfos;
import Zeze.Services.ServiceManager.BSubscribeInfo;
import Zeze.Util.Action1;
import demo.App;
import harness.Fast;
import org.junit.jupiter.api.Test;

public class TestServiceManager {
	@Fast
	@Test
	public void testServiceInfos() {
		var infos = new BServiceInfos();
		for (var id : List.of("1", "3", "10", "2"))
			infos.insert(new BServiceInfo("TestBase", id, 0));
		assertEquals(List.of("1", "2", "3", "10"),
				infos.getSortedIdentities().stream().map(BServiceInfo::getServiceIdentity).toList());
	}

	@Test
	@SuppressWarnings("unchecked")
	public void loadAndRegistrationNotificationsAreDistinct() throws Exception {
		App.Instance.Start();
		var agent = requireNonNull(requireNonNull(App.Instance.Zeze).getServiceManager());
		var name = "TestServiceManager_" + UUID.randomUUID();
		var first = new BServiceInfo(name, "1", 0, "127.0.0.1", 1234);
		var second = new BServiceInfo(name, "2");
		var third = new BServiceInfo(name, "3");
		var previous = agent.getOnChanged();
		// 共享 App 无负载回调 getter，必须恢复原处理器。
		var field = AbstractAgent.class.getDeclaredField("onSetServerLoad");
		field.setAccessible(true);
		var previousLoad = (Action1<BServerLoad>)field.get(agent);
		var loaded = new CompletableFuture<BServerLoad>();
		var addedSecond = new CompletableFuture<String>();
		var addedThird = new CompletableFuture<String>();
		var token = new Binary(name);
		agent.setOnChanged(edit -> {
			for (var info : edit.getAdd()) {
				if (name.equals(info.getServiceName())) {
					var id = info.getServiceIdentity();
					if ("2".equals(id))
						addedSecond.complete(id);
					if ("3".equals(id))
						addedThird.complete(id);
				}
			}
		});
		agent.setOnSetServerLoad(load -> {
			if (token.equals(load.param))
				loaded.complete(load);
		});
		try {
			agent.registerService(first);
			var state = agent.subscribeService(new BSubscribeInfo(name));
			var load = new BServerLoad();
			load.ip = "127.0.0.1";
			load.port = 1234;
			load.param = token;
			assertTrue(agent.setServerLoad(load));
			var received = loaded.get(10, TimeUnit.SECONDS);
			assertEquals("127.0.0.1", received.ip);
			assertEquals(1234, received.port);
			agent.registerService(second);
			assertEquals("2", addedSecond.get(10, TimeUnit.SECONDS));
			for (var id : List.of("1", "2", "3"))
				state.setIdentityLocalState(id, this);
			agent.registerService(third);
			assertEquals("3", addedThird.get(10, TimeUnit.SECONDS));
			for (var id : List.of("1", "2", "3"))
				assertSame(this, state.getLocalStates().get(id), id);
		} finally {
			agent.setOnChanged(previous);
			agent.setOnSetServerLoad(previousLoad);
			try {
				agent.unSubscribeService(name);
			} finally {
				agent.unRegisterService(third);
				agent.unRegisterService(second);
				agent.unRegisterService(first);
			}
		}
	}
}
