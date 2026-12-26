package Zeze.Arch;

import java.util.ArrayList;
import java.util.List;
import Zeze.Application;
import Zeze.Config;
import Zeze.Net.AsyncSocket;
import Zeze.Net.Service;
import Zeze.Services.ServiceManager.Agent;
import Zeze.Services.ServiceManager.BServiceInfo;
import Zeze.Services.ServiceManager.BServiceInfos;
import Zeze.Services.ServiceManager.BSubscribeInfo;
import Zeze.Util.FewModifyList;
import Zeze.Util.OutLong;
import harness.Fast;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@Fast
public class TestProviderLoadCapacity {

	@Test
	void removingLastIdentityDuringSelectionKeepsOneSnapshot() throws Exception {
		var config = new Config();
		config.setNoDatabase(true);
		config.setServiceManager("disable");
		var app = new Application("ProviderSelectionSnapshot", config);
		try {
			var providers = new Agent.SubscribeState(new BSubscribeInfo("snapshot", 0));
			var info = new BServiceInfo("snapshot", "1", 0);
			providers.onRegister(info);
			var bucket = providers.getServiceInfos(0);
			var field = BServiceInfos.class.getDeclaredField("sortedIdentities");
			field.setAccessible(true);
			var list = new FewModifyList<BServiceInfo>() {
				@Override
				public BServiceInfo get(int index) {
					clear(); // 已读取长度，按下标读取前最后一项被移除。
					return super.get(index);
				}

				@Override
				public List<BServiceInfo> snapshot() {
					var snapshot = super.snapshot();
					clear();
					return snapshot;
				}
			};
			field.set(bucket, list);
			var distribute = new ProviderDistribute(app, new LoadConfig(), mock(Service.class), 0);
			var selected = new OutLong();
			list.add(info);
			assertFalse(distribute.choiceLoad(providers, selected));
			list.add(info);
			assertFalse(distribute.choiceRequest(providers, selected));
			list.add(info);
			assertFalse(distribute.choiceFeedFullOneByOne(providers, selected));
			list.add(info);
			assertSame(info, bucket.findServiceInfoByServerId(1));
			assertTrue(list.isEmpty());
		} finally {
			app.stop();
		}
	}

	@Test
	public void aggregateCapacityAboveIntRangeKeepsFullProvidersOutOfSelection() throws Exception {
		var config = new Config();
		config.setNoDatabase(true);
		config.setServiceManager("disable");
		var app = new Application("ProviderLoadCapacity", config);
		var sessions = new ArrayList<ProviderSession>();
		try {
			var service = mock(Service.class);
			var providers = new Agent.SubscribeState(new BSubscribeInfo("capacity", 1));
			var distribute = new ProviderDistribute(app, new LoadConfig(), service, 0);
			for (int id = 1; id <= 10; id++) {
				var session = new ProviderSession();
				sessions.add(session);
				session.sessionId = id;
				session.load.setProposeMaxOnline(Integer.MAX_VALUE);
				session.load.setOnline(id <= 2 ? 0 : Integer.MAX_VALUE);
				var socket = mock(AsyncSocket.class);
				when(socket.getUserState()).thenReturn(session);
				when(service.GetSocket(id)).thenReturn(socket);
				providers.onRegister(new BServiceInfo("capacity", Integer.toString(id), 0));
				providers.setIdentityLocalState(Integer.toString(id), new ProviderModuleState(id, 1, 0, false));
			}
			var selected = new OutLong();
			for (int i = 0; i < 64; i++) {
				assertTrue(distribute.choiceLoad(providers, selected));
				assertTrue(selected.value == 1 || selected.value == 2,
						"positive capacity remains; full provider selected: " + selected.value);
			}
			for (int only = 1; only <= 2; only++) {
				sessions.get(0).load.setOnline(only == 1 ? 0 : Integer.MAX_VALUE);
				sessions.get(1).load.setOnline(only == 2 ? 0 : Integer.MAX_VALUE);
				selected.value = 0;
				assertTrue(distribute.choiceLoad(providers, selected));
				org.junit.jupiter.api.Assertions.assertEquals(only, selected.value);
			}
		} finally {
			for (var session : sessions)
				session.timeCounter.close();
			app.stop();
		}
	}
}
