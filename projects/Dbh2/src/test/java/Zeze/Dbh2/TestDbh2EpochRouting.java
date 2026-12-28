package Zeze.Dbh2;

import static org.junit.jupiter.api.Assertions.*;

import harness.Fast;
import java.net.ServerSocket;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import Zeze.Builtin.Dbh2.BBucketMeta;
import Zeze.Builtin.Dbh2.BPrepareBatch;
import Zeze.Builtin.Dbh2.Commit.BPrepareBatches;
import Zeze.Config;
import Zeze.Dbh2.Master.MasterAgent;
import Zeze.Dbh2.Master.MasterTable;
import Zeze.IModule;
import Zeze.Net.Binary;
import Zeze.Util.RocksDatabase;
import Zeze.Util.Task;
import Zeze.Util.TaskOneByOneByKey;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/**
 * 统一 (bucketId, epoch) 校验与客户端自动路由刷新测试：
 * 1) Get / Walk / WalkKey / PrepareBatch 对错误的 bucketId 或 epoch 统一返回 eEpochMismatch；
 * 2) Dbh2AgentManager.commit() 收到 EpochMismatchException / BucketMigratingException 自动刷新表路由缓存。
 */
@Fast
@Timeout(60)
public class TestDbh2EpochRouting {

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

	@Test
	void testUnifiedBucketIdAndEpochEnforcementAcrossAllOperations(@TempDir Path tempDir) throws Exception {
		Task.tryInitThreadPool();
		var raftConfig = buildRaftConfig(allocatePorts(3));
		var db = new RocksDatabase(tempDir.resolve("epoch_enforce").toString());
		var taskOneByOne = new TaskOneByOneByKey();
		var nodes = RaftBucketTopologySupport.startBucket(db, raftConfig, tempDir, taskOneByOne);
		var agent = new Dbh2Agent(raftConfig);
		try {
			RaftBucketTopologySupport.awaitFreshLeader(nodes);
			RaftBucketTopologySupport.initServingBucket(agent, "db", "t1", 7L, 3L);

			var k = new Binary(new byte[]{1});
			var v = new Binary(new byte[]{42});

			// 正常 (bucketId=7, epoch=3) 读写成功
			var goodBatch = new BPrepareBatch.Data("", "db", "t1", 7L, 3L, null);
			goodBatch.getBatch().setTid(1L);
			goodBatch.getBatch().getPuts().put(k, v);
			assertEquals(0L, agent.prepareBatch(goodBatch).await().get().getResultCode());
			assertEquals(0L, agent.commitBatch(1L).await().get().getResultCode());
			assertEquals(Dbh2Agent.GetStatus.OK, agent.get("db", "t1", k, 7L, 3L).status());
			assertEquals(0L, agent.walk(Binary.Empty, 10, false, null, 7L, 3L).getResultCode());
			assertEquals(0L, agent.walkKey(Binary.Empty, 10, false, null, 7L, 3L).getResultCode());

			// 错误 epoch=2 -> 全部返回 EPOCH_MISMATCH
			assertEquals(Dbh2Agent.GetStatus.EPOCH_MISMATCH, agent.get("db", "t1", k, 7L, 2L).status());
			assertEquals(AbstractDbh2.eEpochMismatch,
					IModule.getErrorCode(agent.walk(Binary.Empty, 10, false, null, 7L, 2L).getResultCode()));
			assertEquals(AbstractDbh2.eEpochMismatch,
					IModule.getErrorCode(agent.walkKey(Binary.Empty, 10, false, null, 7L, 2L).getResultCode()));
			var wrongEpoch = new BPrepareBatch.Data("", "db", "t1", 7L, 2L, null);
			wrongEpoch.getBatch().setTid(2L);
			wrongEpoch.getBatch().getPuts().put(k, v);
			assertEquals(AbstractDbh2.eEpochMismatch,
					IModule.getErrorCode(agent.prepareBatch(wrongEpoch).await().get().getResultCode()));

			// 错误 bucketId=8 -> 全部返回 EPOCH_MISMATCH
			assertEquals(Dbh2Agent.GetStatus.EPOCH_MISMATCH, agent.get("db", "t1", k, 8L, 3L).status());
			assertEquals(AbstractDbh2.eEpochMismatch,
					IModule.getErrorCode(agent.walk(Binary.Empty, 10, false, null, 8L, 3L).getResultCode()));
			var wrongBucket = new BPrepareBatch.Data("", "db", "t1", 8L, 3L, null);
			wrongBucket.getBatch().setTid(3L);
			wrongBucket.getBatch().getPuts().put(k, v);
			assertEquals(AbstractDbh2.eEpochMismatch,
					IModule.getErrorCode(agent.prepareBatch(wrongBucket).await().get().getResultCode()));
		} finally {
			RaftBucketTopologySupport.stopBucket(nodes, agent, db);
		}
	}

	@Test
	void testClientCommitReloadsTableRouteOnEpochMismatchAndMigrating(@TempDir Path tempDir) throws Exception {
		Task.tryInitThreadPool();
		var getBucketsCalls = new AtomicInteger();
		var updatedMeta = new BBucketMeta.Data();
		updatedMeta.setBucketId(1L);
		updatedMeta.setEpoch(2L);
		updatedMeta.setDatabaseName("db");
		updatedMeta.setTableName("t1");
		updatedMeta.setRaftConfig("new-raft");
		updatedMeta.setKeyFirst(Binary.Empty);
		updatedMeta.setKeyLast(Binary.Empty);
		var updatedTable = new MasterTable.Data();
		updatedTable.getBuckets().put(Binary.Empty, updatedMeta);

		var stubMaster = new MasterAgent(new Config()) {
			@Override
			public MasterTable.Data getBuckets(String databaseName, String tableName) {
				getBucketsCalls.incrementAndGet();
				return updatedTable;
			}
		};

		var cfgXml = Dbh2AgentStubSupport.writeRemoteCommitConfig(tempDir);
		var manager = new Dbh2AgentManager(Config.load(cfgXml.toString())) {
			@Override
			public MasterAgent openMasterAgent(String masterName) {
				return stubMaster;
			}
		};
		try {
			// 注入已绑定 master 连接，确保 reloadTablesForBatches 同步执行 reload
			var masterConnClass = Class.forName("Zeze.Dbh2.Dbh2AgentManager$MasterConnection");
			var ctor = masterConnClass.getDeclaredConstructor(String.class, MasterAgent.class);
			ctor.setAccessible(true);
			var masterField = Dbh2AgentManager.class.getDeclaredField("master");
			masterField.setAccessible(true);
			masterField.set(manager, ctor.newInstance("127.0.0.1_11000", stubMaster));

			var mode = new AtomicInteger(0);
			var caField = Dbh2AgentManager.class.getDeclaredField("commitAgent");
			caField.setAccessible(true);
			var oldCa = (CommitAgent)caField.get(manager);
			oldCa.stop();
			caField.set(manager, new CommitAgent(true) {
				@Override
				public void commit(String host, int port, BPrepareBatches.Data batches, int rpcTimeout) {
					if (mode.get() == 0)
						throw new CommitRocks.EpochMismatchException(new RuntimeException("epoch mismatch"));
					throw new CommitRocks.BucketMigratingException(new RuntimeException("bucket migrating"));
				}
			});

			var batches = new BPrepareBatches.Data();
			var pb = new BPrepareBatch.Data("127.0.0.1_11000", "db", "t1", 1L, 1L, null);
			pb.getBatch().getPuts().put(new Binary(new byte[]{1}), new Binary(new byte[]{2}));
			batches.getDatas().put("old-raft", pb);

			assertThrows(CommitRocks.EpochMismatchException.class, () -> manager.commit(batches));
			assertEquals(1, getBucketsCalls.get());
			assertEquals(2L, manager.locateBucketMeta(stubMaster, "127.0.0.1_11000", "db", "t1", Binary.Empty).getEpoch());

			mode.set(1);
			assertThrows(CommitRocks.BucketMigratingException.class, () -> manager.commit(batches));
			assertEquals(2, getBucketsCalls.get());
		} finally {
			manager.stop();
		}
	}
}
