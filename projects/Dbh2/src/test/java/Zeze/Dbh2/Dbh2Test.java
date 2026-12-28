package Zeze.Dbh2;

import static java.util.Objects.requireNonNull;

import java.io.File;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.concurrent.atomic.AtomicLong;
import Zeze.Builtin.Dbh2.BBucketMeta;
import Zeze.Builtin.Dbh2.BPrepareBatch;
import Zeze.Net.Binary;
import Zeze.Raft.LogSequence;
import Zeze.Raft.RaftConfig;
import Zeze.Util.RocksDatabase;
import Zeze.Util.Task;
import Zeze.Util.TaskOneByOneByKey;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

// 测试桶(raft)，在同一个进程内构建 2 个桶，通过 Dbh2Agent 直接操作 2PC 与读写。
public class Dbh2Test {
	private static void await(String stage,
							  Zeze.Util.TaskCompletionSource<? extends Zeze.Raft.RaftRpc<?, ?>> pending) {
		var response = Assertions.assertDoesNotThrow(() -> pending.get(30, java.util.concurrent.TimeUnit.SECONDS), stage);
		var rc = response.getResultCode();
		Assertions.assertTrue(!response.isTimeout() && (rc == 0 || rc == Zeze.Transaction.Procedure.RaftApplied),
				stage + " rc=" + rc + " timeout=" + response.isTimeout());
	}

	private final static TaskOneByOneByKey taskOneByOne = new TaskOneByOneByKey();

	public static class Bucket implements AutoCloseable {
		private final ArrayList<Zeze.Dbh2.Dbh2> raftNodes = new ArrayList<>();
		private final Dbh2Agent agent;

		public Bucket(String raftConfigString, RocksDatabase database, Path tempDir) throws Exception {
			var raftConfig = RaftConfig.loadFromString(raftConfigString);
			try {
				for (var config : raftConfig.getNodes().values())
					raftNodes.add(start(raftConfigString, config.getName(), database, tempDir));
				agent = new Dbh2Agent(raftConfigString);
			} catch (Exception failure) {
				for (var node : raftNodes)
					node.close();
				throw failure;
			}
		}

		public Dbh2Agent agent() {
			return agent;
		}

		@Override
		public void close() {
			for (var dbh2 : raftNodes) {
				dbh2.close();
				LogSequence.deleteDirectory(new File(requireNonNull(dbh2.getRaft().getRaftConfig().getDbHome())));
			}
			try {
				agent.close();
			} catch (Exception e) {
				throw new RuntimeException(e);
			}
		}
	}

	@Test
	public void testDbh2(@TempDir Path tempDir) throws Exception {
		Task.tryInitThreadPool();
		var tidGen = new AtomicLong(1);
		try (var database = new RocksDatabase(tempDir.resolve("dbh2TestSimple").toString());
			 var bucket1 = new Bucket("""
					 <?xml version="1.0" encoding="utf-8"?>
					 <raft Name="">
					 	<node Host="127.0.0.1" Port="19000"/>
					 	<node Host="127.0.0.1" Port="19001"/>
					 	<node Host="127.0.0.1" Port="19002"/>
					 </raft>
					 """, database, tempDir);
			 var bucket2 = new Bucket("""
					 <?xml version="1.0" encoding="utf-8"?>
					 <raft Name="">
					 	<node Host="127.0.0.1" Port="19003"/>
					 	<node Host="127.0.0.1" Port="19004"/>
					 	<node Host="127.0.0.1" Port="19005"/>
					 </raft>
					 """, database, tempDir)) {
			final var db = "database";
			final var tb1 = "table1";
			final var tb2 = "table2";

			var meta1 = new BBucketMeta.Data();
			meta1.setBucketId(1L);
			meta1.setEpoch(1L);
			meta1.setDatabaseName(db);
			meta1.setTableName(tb1);
			meta1.setRaftConfig("");
			meta1.setKeyFirst(Binary.Empty);
			meta1.setKeyLast(Binary.Empty);
			bucket1.agent().initBucket(meta1, 0L);

			var meta2 = new BBucketMeta.Data();
			meta2.setBucketId(2L);
			meta2.setEpoch(1L);
			meta2.setDatabaseName(db);
			meta2.setTableName(tb2);
			meta2.setRaftConfig("");
			meta2.setKeyFirst(Binary.Empty);
			meta2.setKeyLast(Binary.Empty);
			bucket2.agent().initBucket(meta2, 0L);

			var key = new Binary(new byte[]{1});
			var value = new Binary(new byte[]{1});

			// put + commit
			{
				var batch = new BPrepareBatch.Data("", db, tb1, 1L, 1L, null);
				batch.getBatch().getPuts().put(key, value);
				batch.getBatch().setTid(tidGen.getAndIncrement());
				await("bucket1 prepareBatch", bucket1.agent().prepareBatch(batch));
				await("bucket1 commitBatch", bucket1.agent().commitBatch(batch.getBatch().getTid()));
			}
			{
				var res = bucket1.agent().get(db, tb1, key, 1L, 1L);
				Assertions.assertEquals(Dbh2Agent.GetStatus.OK, res.status());
				Assertions.assertNotNull(res.value());
				Assertions.assertEquals(value, new Binary(res.value().Bytes, res.value().ReadIndex, res.value().size()));
			}
			// prepare + undo
			{
				var batch = new BPrepareBatch.Data("", db, tb1, 1L, 1L, null);
				batch.getBatch().getPuts().put(key, Binary.Empty);
				batch.getBatch().setTid(tidGen.getAndIncrement());
				await("bucket1 prepareBatch", bucket1.agent().prepareBatch(batch));
				await("bucket1 undoBatch", bucket1.agent().undoBatch(batch.getBatch().getTid()));
			}
			{
				var res = bucket1.agent().get(db, tb1, key, 1L, 1L);
				Assertions.assertEquals(Dbh2Agent.GetStatus.OK, res.status());
				Assertions.assertNotNull(res.value());
				Assertions.assertEquals(value, new Binary(res.value().Bytes, res.value().ReadIndex, res.value().size()));
			}
			// delete + commit
			{
				var batch = new BPrepareBatch.Data("", db, tb1, 1L, 1L, null);
				batch.getBatch().getDeletes().add(key);
				batch.getBatch().setTid(tidGen.getAndIncrement());
				await("bucket1 prepareBatch", bucket1.agent().prepareBatch(batch));
				await("bucket1 commitBatch", bucket1.agent().commitBatch(batch.getBatch().getTid()));
			}
			{
				var res = bucket1.agent().get(db, tb1, key, 1L, 1L);
				Assertions.assertEquals(Dbh2Agent.GetStatus.OK, res.status());
				Assertions.assertNull(res.value());
			}
			// multi-bucket transaction
			{
				long tid = tidGen.getAndIncrement();
				var batch1 = new BPrepareBatch.Data("", db, tb1, 1L, 1L, null);
				var batch2 = new BPrepareBatch.Data("", db, tb2, 2L, 1L, null);
				batch1.getBatch().setTid(tid);
				batch2.getBatch().setTid(tid);
				batch1.getBatch().getPuts().put(key, value);
				batch2.getBatch().getPuts().put(key, value);

				await("bucket1 prepareBatch", bucket1.agent().prepareBatch(batch1));
				await("bucket2 prepareBatch", bucket2.agent().prepareBatch(batch2));

				await("bucket1 commitBatch", bucket1.agent().commitBatch(tid));
				await("bucket2 commitBatch", bucket2.agent().commitBatch(tid));
			}
			{
				var res = bucket1.agent().get(db, tb1, key, 1L, 1L);
				Assertions.assertEquals(Dbh2Agent.GetStatus.OK, res.status());
				Assertions.assertNotNull(res.value());
				Assertions.assertEquals(value, new Binary(res.value().Bytes, res.value().ReadIndex, res.value().size()));
			}
			{
				var res = bucket2.agent().get(db, tb2, key, 2L, 1L);
				Assertions.assertEquals(Dbh2Agent.GetStatus.OK, res.status());
				Assertions.assertNotNull(res.value());
				Assertions.assertEquals(value, new Binary(res.value().Bytes, res.value().ReadIndex, res.value().size()));
			}
		}
	}

	private static Zeze.Dbh2.Dbh2 start(String config, String raftName, RocksDatabase database, Path tempDir) {
		var nodeConfig = config.replaceFirst("<raft ",
				"<raft DbHome=\"" + java.util.regex.Matcher.quoteReplacement(String.valueOf(tempDir.resolve(raftName.replace(':', '_')))) + "\" ");
		var raftConfig = RaftConfig.loadFromString(nodeConfig);
		return new Zeze.Dbh2.Dbh2(null, raftName, database, raftConfig, null, taskOneByOne);
	}
}
