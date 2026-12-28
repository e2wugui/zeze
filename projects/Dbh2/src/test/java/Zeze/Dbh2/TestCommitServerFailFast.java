package Zeze.Dbh2;

import harness.Extra;
import harness.Fast;
import java.nio.file.Files;
import java.nio.file.Path;
import Zeze.Config;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * 独立多实例 CommitServerAddress 配置解析与 fail-fast 契约：
 * 未配置在 Dbh2AgentManager 构造期 fail-fast；单/多端点正确解析；非法格式解析期拒绝。
 */
@Fast
@Extra
public class TestCommitServerFailFast {

	private static Path writeConfig(Path tempDir, String address) throws Exception {
		var xml = tempDir.resolve("commitServerFailFast.xml");
		Files.writeString(xml, """
				<?xml version="1.0" encoding="utf-8"?>
				<zeze>
					<CustomizeConf Name="Dbh2Config" CommitServerAddress="%s"/>
				</zeze>
				""".formatted(address));
		return xml;
	}

	@Test
	public void testUnconfiguredAllowsMasterDiscoveryAndFailsCleanlyWhenNoneAvailable(@TempDir Path tempDir) throws Exception {
		for (var body : java.util.List.of(
				"",
				"<CustomizeConf Name=\"Dbh2Config\"/>",
				"<CustomizeConf Name=\"Dbh2Config\" CommitServerAddress=\"\"/>")) {
			var xml = Files.writeString(tempDir.resolve("missingAddress.xml"), "<zeze>" + body + "</zeze>");
			var config = Config.load(xml.toString());
			var manager = new Dbh2AgentManager(config);
			try {
				Assertions.assertTrue(manager.getCommitServers().isEmpty(),
						"未配 CommitServerAddress 时初始列表为空，待连 Master 自动发现");
				var batches = new Zeze.Builtin.Dbh2.Commit.BPrepareBatches.Data();
				batches.getDatas().put("stub-raft",
						new Zeze.Builtin.Dbh2.BPrepareBatch.Data("", "db", "t1", 1L, 1L, null));
				var ex = Assertions.assertThrows(CommitRocks.PreCommitConflictException.class,
						() -> manager.commit(batches));
				Assertions.assertTrue(ex.getMessage().contains("No active CommitServer available"),
						"无任何可用 CommitServer 时提交应明确报无活跃协调器: " + ex.getMessage());
			} finally {
				manager.stop();
			}
		}
	}

	@Test
	public void testSingleAndMultiInstanceAddressParsing(@TempDir Path tempDir) throws Exception {
		var config1 = Config.load(writeConfig(tempDir, "127.0.0.1:12345").toString());
		var manager1 = new Dbh2AgentManager(config1);
		try {
			Assertions.assertEquals(1, manager1.getDbh2Config().getCommitServers().size());
			var choice = manager1.chooseCommitServer();
			Assertions.assertEquals("127.0.0.1", choice.getKey());
			Assertions.assertEquals(12345, choice.getValue());
		} finally {
			manager1.stop();
		}

		var config2 = Config.load(writeConfig(tempDir, "127.0.0.1:12345, 127.0.0.1:12346 ; 127.0.0.1:12347").toString());
		var manager2 = new Dbh2AgentManager(config2);
		try {
			Assertions.assertEquals(3, manager2.getDbh2Config().getCommitServers().size());
			var p1 = manager2.chooseCommitServer().getValue();
			var p2 = manager2.chooseCommitServer().getValue();
			var p3 = manager2.chooseCommitServer().getValue();
			var p4 = manager2.chooseCommitServer().getValue();
			Assertions.assertEquals(java.util.Set.of(12345, 12346, 12347), java.util.Set.of(p1, p2, p3));
			Assertions.assertEquals(p1, p4);
		} finally {
			manager2.stop();
		}
	}

	@Test
	public void testBadAddressRejectedAtParse(@TempDir Path tempDir) throws Exception {
		var config = Config.load(writeConfig(tempDir, "noPortHere").toString());
		var ex = Assertions.assertThrows(RuntimeException.class,
				() -> new Dbh2AgentManager(config));
		Assertions.assertTrue(ex.getMessage().contains("host:port"),
				"报错必须指明 host:port 格式: " + ex.getMessage());
	}
}
