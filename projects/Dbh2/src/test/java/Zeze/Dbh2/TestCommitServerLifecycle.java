package Zeze.Dbh2;

import java.nio.file.Files;
import java.nio.file.Path;
import harness.TestEnv;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

/** 使用与通用集成测试相同的提交端口，串行执行。 */
public class TestCommitServerLifecycle {
	@Test
	void onlyClosesTheServerItStarted(@TempDir Path directory) throws Exception {
		// 固定测试本机服务的所有权，不受开发者在 dbh2.xml 中选择其他提交方式的影响。
		var file = Files.writeString(directory.resolve("client.xml"), """
				<zeze>
					<DatabaseConf DatabaseType="Dbh2" DatabaseUrl="dbh2://127.0.0.1:10999/test"/>
					<CustomizeConf Name="Dbh2Config" LocalCommit="false" CommitServerAddress="127.0.0.1:7788"/>
				</zeze>
				""");
		var provider = new Dbh2TestProvider(file.toUri().toURL());
		var existing = TestEnv.portReachable("127.0.0.1", 7788);
		var previous = System.setProperty("Dbh2CommitRocksHome", directory.resolve("CommitRocks").toString());
		try {
			try (var owned = provider.startEnvironment()) {
				assertEquals(!existing, owned != null);
				assertTrue(TestEnv.portReachable("127.0.0.1", 7788));
				try (var reused = provider.startEnvironment()) {
					assertNull(reused);
				}
				assertTrue(TestEnv.portReachable("127.0.0.1", 7788));
			}
			assertEquals(existing, TestEnv.portReachable("127.0.0.1", 7788));
		} finally {
			if (previous == null)
				System.clearProperty("Dbh2CommitRocksHome");
			else
				System.setProperty("Dbh2CommitRocksHome", previous);
		}
	}
}
