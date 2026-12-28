package Zeze.Dbh2;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import Zeze.Builtin.Dbh2.BBucketMeta;
import Zeze.Config;
import Zeze.Dbh2.Master.MasterTable;
import Zeze.Net.Binary;
import Zeze.Serialize.ByteBuffer;
import Zeze.Util.Task;
import harness.Fast;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 回归测试：2PC 协调器、CommitAgent/CommitService、Dbh2AgentManager 与 Database 适配层加固。
 */
@Fast
public class TestDbh2CoordinatorClientHardening {

	@BeforeAll
	public static void initPool() {
		Task.tryInitThreadPool();
	}

	private static Binary bin(String s) {
		return new Binary(s.getBytes(StandardCharsets.UTF_8));
	}

	private static BBucketMeta.Data bucketMeta(String first, String last, String raft) {
		var m = new BBucketMeta.Data();
		m.setDatabaseName("db");
		m.setTableName("tbl");
		m.setKeyFirst(bin(first));
		m.setKeyLast(bin(last));
		m.setRaftConfig(raft);
		return m;
	}

	@Test
	public void testCommitAgentAndCommitServiceBufferSizesAndStopGuard() throws Exception {
		var service = new CommitService(new Config());
		try {
			var opts = service.getConfig().getSocketOptions();
			assertTrue(opts.getInputBufferMaxProtocolSize() >= 100 * 1024 * 1024,
					"CommitService inputBufferMaxProtocolSize must be >= 100MB");
			assertTrue(opts.getOutputBufferMaxSize() >= 100 * 1024 * 1024,
					"CommitService outputBufferMaxSize must be >= 100MB");
		} finally {
			service.stop();
		}

		var agent = new CommitAgent(false);
		try {
			var serviceField = CommitAgent.class.getDeclaredField("service");
			serviceField.setAccessible(true);
			var agentService = (CommitAgent.Service)serviceField.get(agent);
			var opts = agentService.getConfig().getSocketOptions();
			assertTrue(opts.getInputBufferMaxProtocolSize() >= 100 * 1024 * 1024,
					"CommitAgent inputBufferMaxProtocolSize must be >= 100MB");
			assertTrue(opts.getOutputBufferMaxSize() >= 100 * 1024 * 1024,
					"CommitAgent outputBufferMaxSize must be >= 100MB");
		} finally {
			agent.stop();
		}
		// stop 后再发起 query 必须立即抛 IllegalStateException 防止泄漏连接器
		assertThrows(IllegalStateException.class, () -> agent.query("127.0.0.1", 19999, 1L, 1_000));
	}

	@Test
	public void testPreCommitConflictCarriesStaleTables() {
		var key = CommitRocks.encodeStaleTableKey("127.0.0.1_5000", "db1", "t1");
		var ex = new CommitRocks.PreCommitConflictException(new RuntimeException("mismatch"), List.of(key));
		assertEquals(1, ex.getStaleTables().size());
		assertTrue(ex.getStaleTables().contains(key));
	}

	@Test
	public void testPutBucketsIgnoresEmptySnapshotAndOrdersReloadSeq(@TempDir Path tempDir) throws Exception {
		var xml = tempDir.resolve("client.xml");
		Files.writeString(xml, """
				<?xml version="1.0" encoding="utf-8"?>
				<zeze>
					<CustomizeConf Name="Dbh2Config" LocalCommit="false" CommitServerAddress="127.0.0.1:19998"/>
				</zeze>
				""");
		var manager = new Dbh2AgentManager(Config.load(xml.toString()));
		try {
			var valid = new MasterTable.Data();
			valid.getBuckets().put(Binary.Empty, bucketMeta("", "", "raft-v1"));
			manager.putBuckets(valid, "m1", "db", "tbl");

			// 空快照不得覆写已有路由表
			var empty = new MasterTable.Data();
			manager.putBuckets(empty, "m1", "db", "tbl");
			assertEquals("raft-v1", manager.locateBucket(null, "m1", "db", "tbl", bin("k1")));

			// 通过 putBucketsInternal 模拟乱序迟到的旧 seq=1 快照不得覆盖 seq=2 新路由
			var m = Dbh2AgentManager.class.getDeclaredMethod("putBucketsInternal",
					MasterTable.Data.class, String.class, String.class, String.class, long.class);
			m.setAccessible(true);
			var newer = new MasterTable.Data();
			newer.getBuckets().put(Binary.Empty, bucketMeta("", "", "raft-v2"));
			m.invoke(manager, newer, "m1", "db", "tbl", 10L);
			assertEquals("raft-v2", manager.locateBucket(null, "m1", "db", "tbl", bin("k1")));

			var stale = new MasterTable.Data();
			stale.getBuckets().put(Binary.Empty, bucketMeta("", "", "raft-old"));
			m.invoke(manager, stale, "m1", "db", "tbl", 5L);
			assertEquals("raft-v2", manager.locateBucket(null, "m1", "db", "tbl", bin("k1")),
					"stale reload seq must not regress newer route snapshot");
		} finally {
			manager.stop();
		}
	}

	@Test
	public void testWalkPrefixBoundsSkipOutOfPrefixBuckets() throws Exception {
		var upperMethod = Dbh2AgentManager.class.getDeclaredMethod("prefixUpperBound", byte[].class);
		upperMethod.setAccessible(true);
		var pastMethod = Dbh2AgentManager.class.getDeclaredMethod("isBucketPastPrefixRange",
				BBucketMeta.Data.class, boolean.class, Binary.class, Binary.class);
		pastMethod.setAccessible(true);

		var prefix = new byte[]{0x01, 0x02};
		var prefixBin = new Binary(prefix);
		var prefixUpper = (Binary)upperMethod.invoke(null, (Object)prefix);
		assertEquals(new Binary(new byte[]{0x01, 0x03}), prefixUpper);

		var bBefore = new BBucketMeta.Data();
		bBefore.setKeyFirst(new Binary(new byte[]{0x00}));
		bBefore.setKeyLast(new Binary(new byte[]{0x01, 0x02}));
		var bMid = new BBucketMeta.Data();
		bMid.setKeyFirst(new Binary(new byte[]{0x01, 0x02}));
		bMid.setKeyLast(new Binary(new byte[]{0x01, 0x03}));
		var bAfter = new BBucketMeta.Data();
		bAfter.setKeyFirst(new Binary(new byte[]{0x01, 0x03}));
		bAfter.setKeyLast(Binary.Empty);

		assertFalse((Boolean)pastMethod.invoke(null, bMid, false, prefixBin, prefixUpper));
		assertTrue((Boolean)pastMethod.invoke(null, bAfter, false, prefixBin, prefixUpper),
				"asc walk must terminate when bucket.keyFirst >= prefixUpper");
		assertFalse((Boolean)pastMethod.invoke(null, bMid, true, prefixBin, prefixUpper));
		assertTrue((Boolean)pastMethod.invoke(null, bBefore, true, prefixBin, prefixUpper),
				"desc walk must terminate when bucket.keyLast <= prefix");
	}

	@Test
	public void testEmptyKeyRejectedInTransaction() throws Exception {
		var db = org.mockito.Mockito.mock(Database.class, org.mockito.Answers.CALLS_REAL_METHODS);
		var tx = db.beginTransaction();
		var dbTx = (Database.Dbh2Transaction)tx;
		assertThrows(IllegalArgumentException.class,
				() -> dbTx.replace("tbl", ByteBuffer.Allocate(0), ByteBuffer.Wrap(new byte[]{1})));
		assertThrows(IllegalArgumentException.class,
				() -> dbTx.remove("tbl", ByteBuffer.Allocate(0)));
	}
}
