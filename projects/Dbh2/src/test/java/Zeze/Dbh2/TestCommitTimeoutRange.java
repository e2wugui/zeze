package Zeze.Dbh2;

import javax.xml.parsers.DocumentBuilderFactory;
import harness.Fast;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

@Fast
public class TestCommitTimeoutRange {
	private static Dbh2Config parse(int rpc, long prepare) throws Exception {
		var xml = DocumentBuilderFactory.newInstance().newDocumentBuilder().newDocument().createElement("Dbh2Config");
		xml.setAttribute("RpcTimeout", Integer.toString(rpc));
		xml.setAttribute("PrepareMaxTime", Long.toString(prepare));
		xml.setAttribute("BucketMaxTime", "3000000000");
		var config = new Dbh2Config();
		config.parse(xml);
		return config;
	}

	@Test
	void derivedTimeoutFitsRpcParameter() throws Exception {
		long maxPrepare = Integer.MAX_VALUE - 2_000L - Dbh2Agent.SendForWaitGraceMs - 5_000L;
		assertEquals(Integer.MAX_VALUE, parse(1_000, maxPrepare).getCommitRpcTimeout());
		assertThrows(IllegalArgumentException.class, () -> parse(1_000, maxPrepare + 1));
		assertThrows(IllegalArgumentException.class, () -> parse(720_000_000, 720_001_000));
		assertThrows(IllegalArgumentException.class, () -> parse(1_000, Long.MAX_VALUE));
		assertThrows(IllegalArgumentException.class, () -> parse(0, 80_000));
		var config = new Dbh2Config();
		assertThrows(IllegalArgumentException.class, () -> config.setRpcTimeout(Integer.MAX_VALUE));
		assertEquals(60_000, config.getRpcTimeout());
	}
}
