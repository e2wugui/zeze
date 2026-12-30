package Zeze.Dbh2.Master;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import harness.Fast;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import Zeze.Builtin.Dbh2.BBucketMeta;
import Zeze.Builtin.Dbh2.Master.BMigrationPlan;
import Zeze.Builtin.Dbh2.Master.Register;
import Zeze.Config;
import Zeze.Net.AsyncSocket;
import Zeze.Net.Binary;
import Zeze.Util.Task;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

@Fast
public class TestManagerRegistration {
	private static final String MANAGER = "127.0.0.1_7000";
	private static final String OTHER = "127.0.0.1_7001";

	private static BBucketMeta.Data bucket(String manager, String name) {
		var bucket = new BBucketMeta.Data();
		bucket.setRaftConfig("<raft Name=\"RaftName\"/>");
		bucket.getHost2Raft().put(manager, name);
		return bucket;
	}

	private static void migrate(MasterTable.Data table, long source, BBucketMeta.Data target) {
		var plan = new BMigrationPlan.Data();
		plan.setSourceBucketId(source);
		plan.setTargetBucket(target);
		table.activeMigrations.put(source, new MasterTable.ActiveMigration(plan, System.currentTimeMillis()));
	}

	@Test
	void filtersBeforeCopyAndKeepsSnapshotIndependent() {
		var table = new MasterTable.Data();
		var source = bucket(MANAGER, "a");
		var target = bucket(MANAGER, "b");
		table.buckets.put(Binary.Empty, source);
		table.buckets.put(new Binary("x"), bucket(OTHER, "c"));
		migrate(table, 1, target);
		migrate(table, 2, bucket(OTHER, "d"));
		var snapshot = table.snapshotManagerRafts(MANAGER);
		source.getHost2Raft().clear();
		target.setRaftConfig("changed");
		table.activeMigrations.clear();
		assertEquals(List.of(new MasterTable.Data.ManagerRaft("<raft Name=\"RaftName\"/>", "a"),
				new MasterTable.Data.ManagerRaft("<raft Name=\"RaftName\"/>", "b")), snapshot);
		assertTrue(table.snapshotManagerRafts(MANAGER).isEmpty());
	}

	@Test
	@SuppressWarnings("unchecked")
	void reconnectReturnsDistinctLocalConfigsIncludingMigratingTargets(@TempDir Path home) throws Exception {
		Task.tryInitThreadPool();
		var master = new Master(home.toString(), new Config());
		try {
			var field = Master.class.getDeclaredField("databases");
			field.setAccessible(true);
			var databases = (Map<String, MasterDatabase>)field.get(master);
			var db = new MasterDatabase(master, "db");
			databases.put("db", db);
			var table = new MasterTable.Data() {
				@Override
				public java.util.ArrayList<BBucketMeta.Data> snapshotAllBucketsIncludingMigrating() {
					throw new AssertionError("registration must not copy all buckets");
				}
			};
			db.getTables().put("t", table);
			table.buckets.put(Binary.Empty, bucket(MANAGER, "a"));
			table.buckets.put(new Binary("x"), bucket(OTHER, "other"));
			migrate(table, 1, bucket(MANAGER, "b"));
			migrate(table, 2, bucket(MANAGER, "a"));
			for (long sid = 1; sid <= 2; sid++) {
				var socket = mock(AsyncSocket.class);
				when(socket.getSessionId()).thenReturn(sid);
				var request = new Register();
				request.setSender(socket);
				request.Argument.setDbh2RaftAcceptorName("127.0.0.1");
				request.Argument.setPort(7000);
				assertEquals(0, master.ProcessRegisterRequest(request));
				var configs = request.Result.getDbh2Configs();
				assertEquals(List.of("<raft Name=\"a\"/>", "<raft Name=\"b\"/>"),
						configs.stream().map(c -> c.getRaftConfig()).toList());
				for (var c : configs) {
					assertEquals("db", c.getDatabase());
					assertEquals("t", c.getTable());
				}
			}
		} finally {
			master.close();
		}
	}
}
