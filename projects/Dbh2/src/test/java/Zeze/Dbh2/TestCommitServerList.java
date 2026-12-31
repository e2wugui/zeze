package Zeze.Dbh2;

import java.util.List;
import harness.Fast;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

@Fast
public class TestCommitServerList {
	@Test
	void acceptsOwnViewAndSubList() {
		var config = new Dbh2Config();
		var servers = Dbh2Config.parseCommitServerAddresses("localhost:9000,localhost:9001");
		config.setCommitServers(servers);
		config.setCommitServers(config.getCommitServers());
		assertEquals(servers, config.getCommitServers());
		config.setCommitServers(config.getCommitServers().subList(1, 2));
		assertEquals(List.of(servers.get(1)), config.getCommitServers());
	}
}
