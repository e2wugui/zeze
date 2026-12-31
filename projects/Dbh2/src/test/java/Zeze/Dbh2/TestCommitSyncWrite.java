package Zeze.Dbh2;

import java.nio.file.Path;
import javax.xml.parsers.DocumentBuilderFactory;
import Zeze.Util.Task;
import harness.Fast;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.rocksdb.RocksDB;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@Fast
public class TestCommitSyncWrite {
	@ParameterizedTest
	@CsvSource({", false", "true, true", "false, false", "' TrUe ', true", "' FALSE ', false"})
	void commitPointUsesConfiguredSyncWrite(String value, boolean expected, @TempDir Path home) throws Exception {
		Task.tryInitThreadPool();
		RocksDB.loadLibrary();
		var xml = DocumentBuilderFactory.newInstance().newDocumentBuilder().newDocument().createElement("CustomizeConf");
		if (value != null)
			xml.setAttribute("CommitSyncWrite", value);
		var config = new Dbh2Config();
		config.parse(xml);
		config.setCommitRocksHome(home.resolve("commit").toString());
		var host = mock(CommitRocks.CoordinatorHost.class);
		when(host.getDbh2Config()).thenReturn(config);
		var rocks = new CommitRocks(host, 0);
		try {
			assertEquals(expected, rocks.getWriteOptions().sync());
		} finally {
			rocks.close();
		}
	}

	@Test
	void rejectsMisspelledSyncOption() throws Exception {
		var xml = DocumentBuilderFactory.newInstance().newDocumentBuilder().newDocument().createElement("CustomizeConf");
		xml.setAttribute("CommitSyncWrite", "ture");
		assertThrows(IllegalArgumentException.class, () -> new Dbh2Config().parse(xml));
	}
}
