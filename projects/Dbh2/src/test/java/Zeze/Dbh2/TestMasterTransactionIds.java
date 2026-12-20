package Zeze.Dbh2;

import java.nio.file.Path;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.function.LongSupplier;
import Zeze.Application;
import Zeze.Builtin.Dbh2.Commit.BPrepareBatches;
import Zeze.Config;
import Zeze.Util.Task;
import harness.Fast;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

@Fast
public class TestMasterTransactionIds {
	private static void collect(Set<Long> ids, LongSupplier next) {
		for (int i = 0; i < 256; i++) {
			var id = next.getAsLong();
			assertTrue(id > 0);
			assertTrue(ids.add(id), () -> "duplicate tid=" + id);
		}
	}

	@Test
	@Timeout(60)
	public void applicationsAndCoordinatorsShareRangesAcrossRestart(@TempDir Path dir) throws Exception {
		Task.tryInitThreadPool();
		var xml = Dbh2AgentStubSupport.writeRemoteCommitConfig(dir).toString();
		var ids = ConcurrentHashMap.<Long>newKeySet();
		for (int cycle = 0; cycle < 2; cycle++) {
			try (var master = new Dbh2AgentStubSupport.LocalMaster(dir.resolve("master"))) {
				var config = Config.load(xml);
				config.setNoDatabase(true);
				config.setServiceManager("disable");
				var db = config.getDatabaseConfMap().get("");
				db.setDatabaseType(Config.DbType.Dbh2);
				db.setDatabaseUrl("dbh2://" + master.name.replace('_', ':') + "/test");
				var other = new Config.DatabaseConf();
				other.setName("other");
				other.setDatabaseType(Config.DbType.Dbh2);
				other.setDatabaseUrl("dbh2://" + master.name.replace('_', ':') + "/other");
				config.getDatabaseConfMap().put(other.getName(), other);
				var app = new Application("MasterTransactionIds", config);
				Dbh2AgentManager local;
				try {
					app.start();
					assertNull(app.getServiceManager());
					local = assertInstanceOf(Database.class, app.getDatabase("")).getAgentManager();
					assertSame(local, assertInstanceOf(Database.class, app.getDatabase("other")).getAgentManager());
					var coordinator = new Dbh2AgentManager(Config.load(xml));
					try {
						coordinator.commit(new BPrepareBatches.Data());
						assertThrows(IllegalStateException.class, coordinator::nextTransactionId);
						var first = local.nextTransactionId();
						if (cycle == 0)
							assertEquals(1, first);
						else
							assertTrue(first > ids.stream().mapToLong(Long::longValue).max().orElseThrow());
						assertTrue(ids.add(first));
						try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
							var a = executor.submit(() -> collect(ids, local::nextTransactionId));
							var b = executor.submit(() -> collect(ids, () -> coordinator.nextTransactionId(master.name)));
							a.get();
							b.get();
						}
						assertThrows(IllegalStateException.class, () -> coordinator.nextTransactionId("127.0.0.1_1"));
					} finally {
						coordinator.stop();
					}
				} finally {
					app.stop();
				}
				assertThrows(IllegalStateException.class, local::nextTransactionId);
			}
		}
	}
}
