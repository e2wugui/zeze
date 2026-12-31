package Zeze.Dbh2;

import java.util.concurrent.atomic.AtomicInteger;
import Zeze.Config;
import Zeze.Net.Binary;
import Zeze.Serialize.ByteBuffer;
import org.junit.jupiter.api.Assertions;
import Zeze.Dbh2.Master.MasterAgent;
import Zeze.Transaction.Procedure;
import Zeze.Util.Action2;
import harness.Fast;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@Fast
public class TestDbh2PrefixTableReadiness {
	@Test
	@Timeout(10)
	void dispatchFailureWakesExistingHandleAndAllowsFreshOpen() throws Exception {
		var manager = mock(Dbh2AgentManager.class);
		var master = mock(MasterAgent.class);
		when(manager.openDatabase(anyString(), anyString())).thenReturn(master);
		var conf = new Config.DatabaseConf();
		conf.setDatabaseUrl("dbh2://127.0.0.1:1/prefixDispatch");
		var database = new Database(null, manager, conf);
		database.start();
		var shared = new java.util.concurrent.atomic.AtomicReference<Zeze.Transaction.Database.Table>();
		try {
			doAnswer(invocation -> {
				// 模拟首次派发尚未返回时另一个调用者已拿到同一物理表。
				shared.set(database.openTable("second___shared", 2));
				throw new IllegalStateException("dispatch failed");
			}).doAnswer(invocation -> {
				Action2<Integer, Boolean> callback = invocation.getArgument(4);
				callback.run(0, true);
				return null;
			}).when(manager).createTableAsync(eq(master), anyString(), anyString(), eq("shared"), any());
			assertThrows(IllegalStateException.class, () -> database.openTable("first___shared", 1));
			var stale = shared.get();
			assertTrue(assertThrows(RuntimeException.class, stale::waitReady).getMessage().contains("dispatch failed"));
			var reopened = database.openTable("third___shared", 3);
			try {
				stale.close();
				reopened.waitReady();
				verify(manager, times(2)).createTableAsync(eq(master), anyString(), anyString(), eq("shared"), any());
			} finally {
				reopened.close();
			}
		} finally {
			if (shared.get() != null)
				shared.get().close();
			database.close();
		}
	}

	@Test
	@Timeout(10)
	void sharedCreationFailureReachesBothPrefixesAndAllowsReopening() throws Exception {
		var manager = mock(Dbh2AgentManager.class);
		var master = mock(MasterAgent.class);
		when(manager.openDatabase(anyString(), anyString())).thenReturn(master);
		var resultCode = new AtomicInteger((int)Procedure.Closed);
		doAnswer(invocation -> {
			Action2<Integer, Boolean> callback = invocation.getArgument(4);
			var code = resultCode.get();
			callback.run(code, code == 0);
			return null;
		}).when(manager).createTableAsync(eq(master), anyString(), anyString(), eq("shared"), any());
		var agent = mock(Dbh2Agent.class);
		var physical = new Binary(new byte[]{1, 0, 0, 0, 7});
		var meta = new Zeze.Builtin.Dbh2.BBucketMeta.Data();
		meta.setBucketId(1L);
		meta.setEpoch(1L);
		meta.setRaftConfig("route");
		when(manager.locateBucketMeta(eq(master), anyString(), eq("prefixReadiness"), eq("shared"), eq(physical)))
				.thenReturn(meta);
		when(manager.openBucket("route")).thenReturn(agent);
		when(agent.get("prefixReadiness", "shared", physical, 1L, 1L))
				.thenReturn(new Dbh2Agent.GetResult(Dbh2Agent.GetStatus.OK, ByteBuffer.Wrap(new byte[]{73})));
		var conf = new Config.DatabaseConf();
		conf.setDatabaseUrl("dbh2://127.0.0.1:1/prefixReadiness");
		var database = new Database(null, manager, conf);
		database.start();
		try {
			var first = database.openTable("first___shared", 1);
			var second = database.openTable("second___shared", 2);
			try {
				var failure = assertThrows(RuntimeException.class, first::waitReady);
				assertTrue(failure.getMessage().contains("rc=" + Procedure.Closed));
				assertThrows(RuntimeException.class, second::waitReady);
				verify(manager).createTableAsync(eq(master), anyString(), anyString(), eq("shared"), any());
			} finally {
				second.close();
				first.close();
			}

			resultCode.set(0);
			var reopened = database.openTable("first___shared", 1);
			try {
				assertDoesNotThrow(reopened::waitReady);
				var value = ((Database.Dbh2PrefixTable)reopened).find(ByteBuffer.Wrap(new byte[]{7}));
				Assertions.assertArrayEquals(new byte[]{73}, java.util.Objects.requireNonNull(value).Copy());
				verify(manager, times(2))
						.createTableAsync(eq(master), anyString(), anyString(), eq("shared"), any());
			} finally {
				reopened.close();
			}
		} finally {
			database.close();
		}
	}
}
