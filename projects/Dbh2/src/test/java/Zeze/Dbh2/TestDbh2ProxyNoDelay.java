package Zeze.Dbh2;

import java.nio.file.Files;
import java.nio.file.Path;
import Zeze.Config;
import Zeze.Raft.ProxyAgent;
import harness.Fast;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

@Fast
public class TestDbh2ProxyNoDelay {
	@ParameterizedTest
	@CsvSource({"true, false, true", "false, true, false", "unset, false, false", "unset, , true"})
	void honorsNoDelayConfig(String value, Boolean fallback, boolean expected, @TempDir Path dir) throws Exception {
		var xml = dir.resolve("service.xml");
		var attr = value.equals("unset") ? "" : " NoDelay=\"" + value + "\"";
		for (var name : new String[]{"Zeze.Raft.ProxyServer", "Zeze.Dbh2.Server", "Zeze.Dbh2.Commit",
				CommitAgent.eServiceName, ProxyAgent.eProxyAgentName}) {
			Files.writeString(xml, "<zeze><ServiceConf Name=\"" + name + "\"" + attr + "/></zeze>");
			var cfg = Config.load(xml.toString());
			cfg.getDefaultServiceConf().getSocketOptions().setNoDelay(fallback);
			var server = switch (name) {
				case "Zeze.Raft.ProxyServer" -> Dbh2Manager.createProxyServer(cfg, 1000);
				case "Zeze.Dbh2.Server" -> new Zeze.Raft.Server(null, name, cfg);
				case ProxyAgent.eProxyAgentName -> new ProxyAgent(1000, cfg);
				case CommitAgent.eServiceName -> {
					assertEquals(expected, !Boolean.FALSE.equals(CommitAgent.configuredNoDelay(cfg)));
					yield new CommitAgent.Service(cfg);
				}
				default -> new CommitService(cfg);
			};
			try {
				assertEquals(expected, server.getSocketOptions().getNoDelay(), name);
				assertEquals(fallback, cfg.getDefaultServiceConf().getSocketOptions().getNoDelay(), name);
			} finally {
				server.stop();
			}
		}
	}

	@Test
	void proxyAgentDefaultsToNoDelay() throws Exception {
		var agent = new ProxyAgent(1000);
		try {
			assertEquals(Boolean.TRUE, agent.getSocketOptions().getNoDelay());
		} finally {
			agent.stop();
		}
	}

	@Test
	void keepsSharedDefaultsIsolated() throws Exception {
		var cfg = new Config();
		var server = new Zeze.Raft.Server(null, "Zeze.Raft.Server", cfg);
		try {
			assertEquals(Boolean.TRUE, server.getConfig().getSocketOptions().getNoDelay());
			assertNull(cfg.getDefaultServiceConf().getSocketOptions().getNoDelay());
		} finally {
			server.stop();
		}
		var defaults = cfg.getDefaultServiceConf().getSocketOptions();
		defaults.setSendBuffer(65536);
		var proxy = Dbh2Manager.createProxyServer(cfg, 1000);
		try {
			assertEquals(Boolean.TRUE, proxy.getSocketOptions().getNoDelay());
			assertEquals(65536, proxy.getSocketOptions().getSendBuffer());
			assertNull(defaults.getNoDelay());
		} finally {
			proxy.stop();
		}
	}
}
