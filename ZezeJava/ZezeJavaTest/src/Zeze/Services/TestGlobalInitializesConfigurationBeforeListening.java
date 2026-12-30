package Zeze.Services;

import Zeze.Config;
import Zeze.Util.Task;
import harness.Fast;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

@Fast
public class TestGlobalInitializesConfigurationBeforeListening {
	@Test
	void raftConfigurationFailurePrecedesOpeningStorage() throws Exception {
		var config = new Config();
		var element = javax.xml.parsers.DocumentBuilderFactory.newInstance()
				.newDocumentBuilder().newDocument().createElement("GlobalCoordinator");
		element.setAttribute("ServerReleaseTimeout", String.valueOf(Integer.MAX_VALUE));
		config.getCustomizes().put("GlobalCoordinator", element);
		// 不提供 Raft 配置：若先构造 Rocks，将尝试加载磁盘配置并以另一原因失败。
		assertThrows(ArithmeticException.class,
				() -> new GlobalCoordinatorWithRaft("unconfigured", null, config));
	}

	@Test
	void asynchronousConfigurationFailurePrecedesListening() throws Exception {
		Task.tryInitThreadPool();
		var server = new GlobalCoordinatorServer();
		server.getGlobalConfig().initialCapacity = 31;
		server.getGlobalConfig().serverReleaseTimeout = Integer.MAX_VALUE;
		assertThrows(ArithmeticException.class, () -> server.start(null, 70000, new Config()));
		assertClosed(server);
		server.stop();
	}

	private static void assertClosed(Object server) throws Exception {
		var open = server.getClass().getDeclaredField("open");
		open.setAccessible(true);
		assertFalse(open.getBoolean(server));
	}
}
