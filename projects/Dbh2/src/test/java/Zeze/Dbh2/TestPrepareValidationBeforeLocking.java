package Zeze.Dbh2;

import java.net.ServerSocket;
import java.nio.file.Path;
import java.util.ArrayList;
import Zeze.Builtin.Dbh2.BPrepareBatch;
import Zeze.Builtin.Dbh2.Master.BMigrationPlan;
import Zeze.IModule;
import Zeze.Net.Binary;
import Zeze.Transaction.Procedure;
import Zeze.Util.RocksDatabase;
import Zeze.Util.Task;
import Zeze.Util.TaskOneByOneByKey;
import harness.Fast;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * PrepareBatch 必须在获取键锁之前完成 tid 去重、epoch 与键域校验：
 * 1) 同 tid + 同 key 重试必须返回 eDuplicateTid（而非先撞键锁抛 lock timeout）；
 * 2) 陈旧 epoch 或越界键必须在加锁前直接返回 eEpochMismatch / eKeyOutOfRange，不锁定键。
 */
@Fast
public class TestPrepareValidationBeforeLocking {

	private static int[] allocatePorts(int count) throws Exception {
		var sockets = new ArrayList<ServerSocket>(count);
		try {
			var ports = new int[count];
			for (int i = 0; i < count; ++i) {
				var ss = new ServerSocket(0);
				sockets.add(ss);
				ports[i] = ss.getLocalPort();
			}
			return ports;
		} finally {
			for (var ss : sockets)
				ss.close();
		}
	}

	private static String buildRaftConfig(int[] ports) {
		return """
				<?xml version="1.0" encoding="utf-8"?>
				<raft Name="">
					<node Host="127.0.0.1" Port="%d"/>
					<node Host="127.0.0.1" Port="%d"/>
					<node Host="127.0.0.1" Port="%d"/>
				</raft>
				""".formatted(ports[0], ports[1], ports[2]);
	}

	private static Binary key(int i) {
		return new Binary(new byte[]{(byte)i});
	}

	private static Binary val(int i) {
		return new Binary(new byte[]{(byte)(0x20 + i)});
	}

	@Test
	void testSameTidSameKeyRetryReturnsDuplicateTidAndKeepsLiveTransaction(@TempDir Path tempDir) throws Exception {
		Task.tryInitThreadPool();
		var raftConfig = buildRaftConfig(allocatePorts(3));
		var database = new RocksDatabase(tempDir.resolve("dup_tid_same_key").toString());
		var taskOneByOne = new TaskOneByOneByKey();
		var nodes = RaftBucketTopologySupport.startBucket(database, raftConfig, tempDir, taskOneByOne);
		var agent = new Dbh2Agent(raftConfig);
		try {
			RaftBucketTopologySupport.awaitFreshLeader(nodes);
			RaftBucketTopologySupport.initServingBucket(agent, "database", "table1", 1L, 1L);

			var k1 = key(1);
			var v1 = val(1);

			var first = new BPrepareBatch.Data("", "database", "table1", 1L, 1L, null);
			first.getBatch().setTid(1L);
			first.getBatch().getPuts().put(k1, v1);
			var f1 = agent.prepareBatch(first);
			f1.await();
			Assertions.assertEquals(0, f1.get().getResultCode());

			var leader = RaftBucketTopologySupport.waitLeader(nodes);
			Assertions.assertTrue(leader.getStateMachine().getTransactions().containsKey(1L));

			// 同 tid + 同 key 重试必须直达 eDuplicateTid
			var retry = new BPrepareBatch.Data("", "database", "table1", 1L, 1L, null);
			retry.getBatch().setTid(1L);
			retry.getBatch().getPuts().put(k1, v1);
			var fRetry = agent.prepareBatch(retry);
			fRetry.await();
			var rcRetry = fRetry.get().getResultCode();
			Assertions.assertTrue(rcRetry != 0 && rcRetry != Procedure.RaftApplied);
			Assertions.assertEquals(AbstractDbh2.eDuplicateTid, IModule.getErrorCode(rcRetry));

			// 存活事务与键锁保持完好
			Assertions.assertTrue(leader.getStateMachine().getTransactions().containsKey(1L));
			var other = new BPrepareBatch.Data("", "database", "table1", 1L, 1L, null);
			other.getBatch().setTid(2L);
			other.getBatch().getPuts().put(k1, val(2));
			var fOther = agent.prepareBatch(other);
			fOther.await();
			Assertions.assertEquals(Procedure.Exception, fOther.get().getResultCode());

			Assertions.assertEquals(0, agent.commitBatch(1L).await().get().getResultCode());
			Assertions.assertEquals(v1, RaftBucketTopologySupport.get(agent, 1L, 1L, k1));

			other.getBatch().setTid(3L);
			Assertions.assertEquals(0, agent.prepareBatch(other).await().get().getResultCode());
			Assertions.assertEquals(0, agent.commitBatch(3L).await().get().getResultCode());
			Assertions.assertEquals(val(2), RaftBucketTopologySupport.get(agent, 1L, 1L, k1));
		} finally {
			RaftBucketTopologySupport.stopBucket(nodes, agent, database);
		}
	}

	@Test
	void testStaleEpochAndOutOfRangeRejectedBeforeLocking(@TempDir Path tempDir) throws Exception {
		Task.tryInitThreadPool();
		var raftConfig = buildRaftConfig(allocatePorts(3));
		var database = new RocksDatabase(tempDir.resolve("stale_epoch_before_lock").toString());
		var taskOneByOne = new TaskOneByOneByKey();
		var nodes = RaftBucketTopologySupport.startBucket(database, raftConfig, tempDir, taskOneByOne);
		var agent = new Dbh2Agent(raftConfig);
		try {
			RaftBucketTopologySupport.awaitFreshLeader(nodes);
			RaftBucketTopologySupport.initServingBucket(agent, "database", "table1", 1L, 1L);

			// 分裂收窄源桶为 [Empty, k5) 且 epoch 升为 2
			var leader = RaftBucketTopologySupport.waitLeader(nodes);
			var plan = new BMigrationPlan.Data();
			plan.setMigrationId(10L);
			plan.setSourceBucketId(1L);
			plan.setSourceEpoch(1L);
			plan.setIsMove(false);
			plan.setSplitKey(key(5));
			plan.setNewSourceEpoch(2L);
			leader.getRaft().appendLog(new LogBeginMigration(plan));
			leader.getRaft().appendLog(new LogFreezeMigration(10L));
			leader.getRaft().appendLog(new LogFinalizeMigration(plan));

			var localKey = key(1);
			var movedKey = key(7);

			// T1 以新 epoch=2 锁定 localKey
			var b1 = new BPrepareBatch.Data("", "database", "table1", 1L, 2L, null);
			b1.getBatch().setTid(10L);
			b1.getBatch().getPuts().put(localKey, val(1));
			Assertions.assertEquals(0, agent.prepareBatch(b1).await().get().getResultCode());

			// 陈旧 epoch=1 请求即使包含已被 T1 锁定的 localKey，也必须先返回 eEpochMismatch 而非 lock timeout
			var staleEpoch = new BPrepareBatch.Data("", "database", "table1", 1L, 1L, null);
			staleEpoch.getBatch().setTid(11L);
			staleEpoch.getBatch().getPuts().put(localKey, val(2));
			staleEpoch.getBatch().getPuts().put(movedKey, val(7));
			var fStale = agent.prepareBatch(staleEpoch);
			fStale.await();
			Assertions.assertEquals(AbstractDbh2.eEpochMismatch, IModule.getErrorCode(fStale.get().getResultCode()));

			// 正确 epoch=2 但携带越界键 movedKey，必须返回 eKeyOutOfRange 且不破坏 T1 锁
			var outOfRange = new BPrepareBatch.Data("", "database", "table1", 1L, 2L, null);
			outOfRange.getBatch().setTid(12L);
			outOfRange.getBatch().getPuts().put(localKey, val(3));
			outOfRange.getBatch().getPuts().put(movedKey, val(8));
			var fOor = agent.prepareBatch(outOfRange);
			fOor.await();
			Assertions.assertEquals(AbstractDbh2.eKeyOutOfRange, IModule.getErrorCode(fOor.get().getResultCode()));

			Assertions.assertEquals(0, agent.commitBatch(10L).await().get().getResultCode());
			Assertions.assertEquals(val(1), RaftBucketTopologySupport.get(agent, 1L, 2L, localKey));
		} finally {
			RaftBucketTopologySupport.stopBucket(nodes, agent, database);
		}
	}
}
