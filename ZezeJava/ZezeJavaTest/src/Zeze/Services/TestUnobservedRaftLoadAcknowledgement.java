package Zeze.Services;

import Zeze.Builtin.ServiceManagerWithRaft.SetServerLoad;
import Zeze.Net.Service;
import Zeze.Transaction.DispatchMode;
import Zeze.Transaction.TransactionLevel;
import Zeze.Services.ServiceManager.BServerLoad;
import harness.Fast;
import harness.ForkedJvm;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import static org.junit.jupiter.api.Assertions.*;

@Fast
@ForkedJvm
@org.junit.jupiter.api.parallel.ResourceLock("sm-session-cluster")
public class TestUnobservedRaftLoadAcknowledgement {
	@Test
	@Timeout(240)
	void loadBeforeAnySubscriptionReceivesSuccess() throws Exception {
		try (var cluster = new SmRaftTestCluster()) {
			var peer = cluster.login("UnobservedLoadSession");
			peer.AddFactoryHandle(SetServerLoad.TypeId_, new Service.ProtocolFactoryHandle<>(
					SetServerLoad::new, null, TransactionLevel.None, DispatchMode.Direct));
			assertNoObservers(cluster.leaderServer());
			var load = new BServerLoad();
			load.ip = "127.0.0.1";
			load.port = 12345;
			var request = new SetServerLoad(load);
			request.getUnique().setRequestId(1_000_000);
			request.setCreateTime(System.currentTimeMillis());
			assertTrue(request.SendForWait(java.util.Objects.requireNonNull(peer.socket), 10_000).await(15_000));
			assertFalse(request.isTimeout());
			assertEquals(0, request.getResultCode());
			assertNoObservers(cluster.leaderServer());
		}
	}

	private static void assertNoObservers(ServiceManagerWithRaft server) throws Exception {
		var field = ServiceManagerWithRaft.class.getDeclaredField("tableLoadObservers");
		field.setAccessible(true);
		var table = (Zeze.Raft.RocksRaft.Table<?, ?>)field.get(server);
		table.walkKey(key -> fail("未订阅时不应产生观察行 " + key));
	}
}
