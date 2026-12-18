package Zeze.Services;

import java.nio.file.Files;
import java.nio.file.Path;
import Zeze.Config;
import harness.Fast;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static java.util.Objects.requireNonNull;

@Fast
public class TestServiceManagerRaftAgentSessionName {
	@Test
	public void testAgentConstructorBlankNameFailsFast(@TempDir Path dir) throws Exception {
		var xml = dir.resolve("zeze.xml");
		Files.writeString(xml, "<zeze><ServiceManagerConf/></zeze>");
		var config = Config.load(xml.toString());
		var sm = requireNonNull(config.getServiceManagerConf());
		Assertions.assertEquals("", sm.getSessionName(), "缺省属性应解析为空串");
		assertRejected(config);
		sm.setSessionName("   ");
		assertRejected(config);
	}

	private static void assertRejected(Config config) {
		var ex = Assertions.assertThrows(IllegalStateException.class, () -> new ServiceManagerAgentWithRaft(config));
		Assertions.assertTrue(ex.getMessage().contains("sessionName"), ex::getMessage);
	}
}
