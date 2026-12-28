package Zeze.Dbh2;

import harness.Extra;
import harness.Fast;
import java.nio.file.Path;
import Zeze.Builtin.Dbh2.BBucketMeta;
import Zeze.Builtin.Dbh2.BPrepareBatch;
import Zeze.IModule;
import Zeze.Net.Binary;
import Zeze.Util.RocksDatabase;
import Zeze.Util.Task;
import Zeze.Util.TaskOneByOneByKey;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** 未初始化（UNINITIALIZED）桶的读写访问必须返回确定的 eBucketNotReady，而不是 NPE。 */
@Fast
@Extra
public class TestBucketNotReady {

	private static final TaskOneByOneByKey taskOneByOne = new TaskOneByOneByKey();

	private static final String RAFT = """
			<?xml version="1.0" encoding="utf-8"?>
			<raft Name="">
				<node Host="127.0.0.1" Port="19200"/>
				<node Host="127.0.0.1" Port="19201"/>
				<node Host="127.0.0.1" Port="19202"/>
			</raft>
			""";

	private static long expectedNotReady() {
		return IModule.errorCode(AbstractDbh2.ModuleId, AbstractDbh2.eBucketNotReady);
	}

	@Test
	public void testUninitializedAccessReturnsNotReady(@TempDir Path tempDir) throws Exception {
		Task.tryInitThreadPool();
		var logDb = new RocksDatabase(tempDir.resolve("gad05-log").toString());
		var nodes = RaftBucketTopologySupport.startBucket(logDb, RAFT, tempDir, taskOneByOne);
		var agent = new Dbh2Agent(RAFT);
		try {
			RaftBucketTopologySupport.waitLeader(nodes);

			var getEx = Assertions.assertThrows(RuntimeException.class,
					() -> agent.get("database", "table1", new Binary(new byte[]{2}), 1L, 1L),
					"UNINITIALIZED Get 不得以 NPE 面目出现");
			Assertions.assertTrue(getEx.getMessage().contains("code=" + AbstractDbh2.eBucketNotReady),
					"UNINITIALIZED Get 必须返回 eBucketNotReady（got: " + getEx.getMessage() + "）");

			Assertions.assertEquals(expectedNotReady(),
					agent.walk(Binary.Empty, 10, false, null, 1L, 1L).getResultCode(),
					"UNINITIALIZED Walk 必须返回 eBucketNotReady");
			Assertions.assertEquals(expectedNotReady(),
					agent.walkKey(Binary.Empty, 10, false, null, 1L, 1L).getResultCode(),
					"UNINITIALIZED WalkKey 必须返回 eBucketNotReady");

			var batch = new BPrepareBatch.Data("", "database", "table1", 1L, 1L, null);
			batch.getBatch().getPuts().put(new Binary(new byte[]{2}), new Binary(new byte[]{9}));
			batch.getBatch().setTid(1L);
			var f = agent.prepareBatch(batch);
			f.await();
			Assertions.assertEquals(expectedNotReady(), f.get().getResultCode(),
					"UNINITIALIZED PrepareBatch 必须返回 eBucketNotReady");

			// InitBucket(migrationId=0) 直接进入 SERVING 后恢复正常服务。
			var meta = new BBucketMeta.Data();
			meta.setBucketId(1L);
			meta.setEpoch(1L);
			meta.setDatabaseName("database");
			meta.setTableName("table1");
			meta.setRaftConfig("");
			meta.setKeyFirst(new Binary(new byte[]{1}));
			meta.setKeyLast(Binary.Empty);
			agent.initBucket(meta, 0L);

			var f2 = agent.prepareBatch(batch);
			f2.await();
			Assertions.assertEquals(0, f2.get().getResultCode(), "InitBucket 后必须恢复正常服务");
			Assertions.assertEquals(0, agent.commitBatch(1L).await().get().getResultCode(), "提交必须成功");
		} finally {
			agent.close();
			for (var n : nodes)
				n.close();
			logDb.close();
		}
	}
}
