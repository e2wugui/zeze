package Zeze.Dbh2;

import Zeze.Config;
import Zeze.Net.Binary;
import Zeze.Serialize.ByteBuffer;
import org.junit.jupiter.api.Assertions;
import Zeze.Dbh2.Master.MasterAgent;
import harness.Fast;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@Fast
public class TestPrefixTableSharedHandleLifetime {
	@Test
	@Timeout(10)
	void repeatedCloseKeepsSharedTableWhileAnotherPrefixIsOpen() throws Exception {
		var manager = mock(Dbh2AgentManager.class);
		var master = mock(MasterAgent.class);
		when(manager.openDatabase(anyString(), anyString())).thenReturn(master);
		doAnswer(invocation -> {
			Zeze.Util.Action2<Integer, Boolean> callback = invocation.getArgument(4);
			callback.run(0, true);
			return null;
		}).when(manager).createTableAsync(eq(master), anyString(), anyString(), eq("shared"), any());
		var agent = mock(Dbh2Agent.class);
		var physical = new Binary(new byte[]{2, 0, 0, 0, 7});
		var meta = new Zeze.Builtin.Dbh2.BBucketMeta.Data();
		meta.setBucketId(1L);
		meta.setEpoch(1L);
		meta.setRaftConfig("route");
		when(manager.locateBucketMeta(eq(master), anyString(), eq("prefixLifetime"), eq("shared"), eq(physical)))
				.thenReturn(meta);
		when(manager.openBucket("route")).thenReturn(agent);
		when(agent.get("prefixLifetime", "shared", physical, 1L, 1L))
				.thenReturn(new Dbh2Agent.GetResult(Dbh2Agent.GetStatus.OK, ByteBuffer.Wrap(new byte[]{73})));
		var conf = new Config.DatabaseConf();
		conf.setDatabaseUrl("dbh2://127.0.0.1:1/prefixLifetime");
		var database = new Database(null, manager, conf);
		database.start();
		try {
			var first = database.openTable("first___shared", 1);
			var second = database.openTable("second___shared", 2);
			try {
				first.close();
				first.close();
				second.waitReady();
				var value = ((Database.Dbh2PrefixTable)second).find(ByteBuffer.Wrap(new byte[]{7}));
				Assertions.assertArrayEquals(new byte[]{73}, java.util.Objects.requireNonNull(value).Copy());
				var third = database.openTable("third___shared", 3);
				try {
					verify(manager).createTableAsync(eq(master), anyString(), anyString(), eq("shared"), any());
				} finally {
					third.close();
				}
			} finally {
				second.close();
			}
			var reopened = database.openTable("first___shared", 1);
			try {
				verify(manager, times(2)).createTableAsync(eq(master), anyString(), anyString(), eq("shared"), any());
			} finally {
				reopened.close();
			}
		} finally {
			database.close();
		}
	}
}
