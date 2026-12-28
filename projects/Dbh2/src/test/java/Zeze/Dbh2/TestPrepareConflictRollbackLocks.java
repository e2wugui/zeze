package Zeze.Dbh2;

import harness.Extra;
import java.nio.file.Path;
import Zeze.Builtin.Dbh2.BBucketMeta;
import Zeze.Builtin.Dbh2.BPrepareBatch;
import Zeze.Dbh2.Dbh2Agent;
import Zeze.Net.Binary;
import Zeze.Transaction.Procedure;
import Zeze.Util.RocksDatabase;
import Zeze.Util.Task;
import Zeze.Util.TaskOneByOneByKey;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * FND19 GA-C02回归：serialize模式（默认）下Dbh2Transaction构造器逐key加锁，
 * 中途键冲突抛出时必须释放已获取的锁（close回滚后rethrow）。
 * bug链：未回滚时第一个key的semaphore永久扣减，触及该键的后续事务在prepare阶段
 * 持续"lock timeout"直到GC清理WeakHashSet，窗口不可预测。
 * 测试：T1持{k1,k2}；T2={j1,k2}在k2上冲突失败；T3={j1}必须还能prepare成功
 * （bug时j1已随T2泄漏，T3的构造器在j1上冲突）。
 */
@Extra
public class TestPrepareConflictRollbackLocks {
	private static final TaskOneByOneByKey taskOneByOne = new TaskOneByOneByKey();

	@Test
	public void testConflictPrepareReleasesAcquiredLocks(@TempDir Path tempDir) throws Exception {
		Task.tryInitThreadPool();
		var database = new RocksDatabase(tempDir.resolve("prepare_conflict").toString());
		var raftConfig = """
				<?xml version="1.0" encoding="utf-8"?>
				<raft Name="">
					<node Host="127.0.0.1" Port="19140"/>
					<node Host="127.0.0.1" Port="19141"/>
					<node Host="127.0.0.1" Port="19142"/>
				</raft>
				""";
		var nodes = RaftBucketTopologySupport.startBucket(database, raftConfig, tempDir, taskOneByOne);
		var agent = new Dbh2Agent(raftConfig);
		try {
			RaftBucketTopologySupport.initServingBucket(agent, "database", "table1", 1L, 1L);

			var k1 = new Binary(new byte[]{1});
			var k2 = new Binary(new byte[]{2});
			var j1 = new Binary(new byte[]{0x10});
			var value = new Binary(new byte[]{7});

			{
				var batch = new BPrepareBatch.Data("", "database", "table1", 1L, 1L, null);
				batch.getBatch().getPuts().put(k1, value);
				batch.getBatch().getPuts().put(k2, value);
				batch.getBatch().setTid(1);
				var f = agent.prepareBatch(batch);
				f.await();
				Assertions.assertEquals(0, f.get().getResultCode());
			}

			{
				var batch = new BPrepareBatch.Data("", "database", "table1", 1L, 1L, null);
				batch.getBatch().getPuts().put(j1, value);
				batch.getBatch().getPuts().put(k2, value);
				batch.getBatch().setTid(2);
				var f = agent.prepareBatch(batch);
				f.await();
				var rc = f.get().getResultCode();
				Assertions.assertTrue(rc != 0 && rc != Procedure.RaftApplied,
						"conflict prepare must fail (lock timeout)");
			}

			{
				var batch = new BPrepareBatch.Data("", "database", "table1", 1L, 1L, null);
				batch.getBatch().getPuts().put(j1, value);
				batch.getBatch().setTid(3);
				var f = agent.prepareBatch(batch);
				f.await();
				Assertions.assertEquals(0, f.get().getResultCode(),
						"key locked by failed prepare must be reusable immediately");
			}
			agent.commitBatch(3).await();
			Assertions.assertEquals(value, RaftBucketTopologySupport.get(agent, 1L, 1L, j1));

			agent.commitBatch(1).await();
			Assertions.assertEquals(value, RaftBucketTopologySupport.get(agent, 1L, 1L, k1));
		} finally {
			RaftBucketTopologySupport.stopBucket(nodes, agent, database);
		}
	}
}
