package Zeze.Dbh2;

import static org.junit.jupiter.api.Assertions.*;

import harness.Fast;
import java.nio.file.Path;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.function.LongSupplier;
import Zeze.Config;
import Zeze.Net.AcceptorConf;
import Zeze.Net.ServiceConf;
import Zeze.Util.Task;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** 多实例 CommitServer 共享 Master AutoKey("Dbh2.TransactionId") 跨重启全局唯一发号测试。 */
@Fast
public class TestMasterTransactionIds {
	private static final String COMMIT_ROCKS_HOME_PROPERTY = "Dbh2CommitRocksHome";

	private static void collect(Set<Long> ids, LongSupplier next) {
		for (int i = 0; i < 256; i++) {
			var id = next.getAsLong();
			assertTrue(id > 0);
			assertTrue(ids.add(id), () -> "duplicate tid=" + id);
		}
	}

	private static CommitServer newServer(Path home, int serverId) throws Exception {
		var cfg = new Config();
		cfg.setServiceManager("disable");
		var sc = new ServiceConf();
		sc.addAcceptor(new AcceptorConf(0, "127.0.0.1"));
		cfg.getServiceConfMap().put("Zeze.Dbh2.Commit", sc);
		var prior = System.getProperty(COMMIT_ROCKS_HOME_PROPERTY);
		System.setProperty(COMMIT_ROCKS_HOME_PROPERTY, home.toString());
		try {
			return new CommitServer(cfg, serverId);
		} finally {
			if (prior != null)
				System.setProperty(COMMIT_ROCKS_HOME_PROPERTY, prior);
			else
				System.clearProperty(COMMIT_ROCKS_HOME_PROPERTY);
		}
	}

	@Test
	@Timeout(60)
	public void multiCommitServersShareRangesAcrossRestart(@TempDir Path dir) throws Exception {
		Task.tryInitThreadPool();
		var ids = ConcurrentHashMap.<Long>newKeySet();
		for (int cycle = 0; cycle < 2; cycle++) {
			try (var master = new Dbh2AgentStubSupport.LocalMaster(dir.resolve("master"));
				 var server1 = newServer(dir.resolve("commit1_" + cycle), 910 + cycle * 2);
				 var server2 = newServer(dir.resolve("commit2_" + cycle), 911 + cycle * 2)) {
				var first = server1.nextTransactionId(master.name);
				if (cycle == 0)
					assertEquals(1, first);
				else
					assertTrue(first > ids.stream().mapToLong(Long::longValue).max().orElseThrow());
				assertTrue(ids.add(first));
				try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
					var a = executor.submit(() -> collect(ids, () -> server1.nextTransactionId(master.name)));
					var b = executor.submit(() -> collect(ids, () -> server2.nextTransactionId(master.name)));
					a.get();
					b.get();
				}
				assertThrows(IllegalStateException.class, () -> server1.nextTransactionId("127.0.0.1_1"));
				server2.close();
				assertThrows(IllegalStateException.class, () -> server2.nextTransactionId(master.name));
			}
		}
	}
}
