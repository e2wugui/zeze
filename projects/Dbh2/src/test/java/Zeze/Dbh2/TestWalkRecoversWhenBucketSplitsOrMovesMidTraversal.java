package Zeze.Dbh2;

import static java.util.Objects.requireNonNull;

import harness.Extra;
import java.io.File;
import java.lang.reflect.Field;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import Zeze.Builtin.Dbh2.BBucketMeta;
import Zeze.Builtin.Dbh2.BPrepareBatch;
import Zeze.Builtin.Dbh2.Master.BMigrationPlan;
import Zeze.Config;
import Zeze.Dbh2.Master.MasterAgent;
import Zeze.Dbh2.Master.MasterTable;
import Zeze.Net.Binary;
import Zeze.Raft.LogSequence;
import Zeze.Raft.RaftConfig;
import Zeze.Serialize.ByteBuffer;
import Zeze.Util.RocksDatabase;
import Zeze.Util.Task;
import Zeze.Util.TaskOneByOneByKey;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/**
 * walk/walkKey 遍历中途撞上桶拓扑变更（分裂收窄源桶/迁移置死源桶）时，
 * 服务端通过 (bucketId, epoch) 校验返回 eEpochMismatch，客户端刷新路由并按当前游标重定位，收齐全部键域。
 */
@Extra
public class TestWalkRecoversWhenBucketSplitsOrMovesMidTraversal {
	private static final TaskOneByOneByKey taskOneByOne = new TaskOneByOneByKey();

	private static final String RAFT_A = """
			<?xml version="1.0" encoding="utf-8"?>
			<raft Name="">
				<node Host="127.0.0.1" Port="19340"/>
				<node Host="127.0.0.1" Port="19341"/>
				<node Host="127.0.0.1" Port="19342"/>
			</raft>
			""";

	private static final String RAFT_T = """
			<?xml version="1.0" encoding="utf-8"?>
			<raft Name="">
				<node Host="127.0.0.1" Port="19350"/>
				<node Host="127.0.0.1" Port="19351"/>
				<node Host="127.0.0.1" Port="19352"/>
			</raft>
			""";

	private static final String RAFT_C = """
			<?xml version="1.0" encoding="utf-8"?>
			<raft Name="">
				<node Host="127.0.0.1" Port="19360"/>
				<node Host="127.0.0.1" Port="19361"/>
				<node Host="127.0.0.1" Port="19362"/>
			</raft>
			""";

	private static void appendFinalize(List<Zeze.Dbh2.Dbh2> nodes, BMigrationPlan.Data plan) throws Exception {
		var leader = requireLeader(nodes);
		leader.getRaft().appendLog(new LogBeginMigration(plan));
		leader.getRaft().appendLog(new LogFreezeMigration(plan.getMigrationId()));
		leader.getRaft().appendLog(new LogFinalizeMigration(plan));
	}

	private static Zeze.Dbh2.Dbh2 requireLeader(List<Zeze.Dbh2.Dbh2> nodes) throws InterruptedException {
		for (int i = 0; i < 200; i++) {
			for (var n : nodes) {
				if (n.getRaft().isWorkingLeader())
					return n;
			}
			//noinspection BusyWait
			Thread.sleep(50);
		}
		throw new AssertionError("No working Raft leader elected");
	}

	private static Binary key(int i) {
		return new Binary(new byte[]{(byte)i});
	}

	private static List<Zeze.Dbh2.Dbh2> startBucket(RocksDatabase database, String raftConfigString, Path tempDir) {
		var nodes = new ArrayList<Zeze.Dbh2.Dbh2>();
		for (var config : RaftConfig.loadFromString(raftConfigString).getNodes().values()) {
			var nodeConfig = raftConfigString.replaceFirst("<raft ",
					"<raft DbHome=\"" + java.util.regex.Matcher.quoteReplacement(String.valueOf(tempDir.resolve(config.getName().replace(':', '_')))) + "\" ");
			nodes.add(new Zeze.Dbh2.Dbh2(null, config.getName(), database,
					RaftConfig.loadFromString(nodeConfig), null, taskOneByOne));
		}
		return nodes;
	}

	private static void stopBucket(List<Zeze.Dbh2.Dbh2> nodes) throws Exception {
		for (var dbh2 : nodes) {
			dbh2.close();
			LogSequence.deleteDirectory(new File(requireNonNull(dbh2.getRaft().getRaftConfig().getDbHome())));
		}
	}

	private static void initBucket(Dbh2Agent agent, String db, String table, long bucketId, long epoch,
								   Binary keyFirst, Binary keyLast) {
		var meta = new BBucketMeta.Data();
		meta.setBucketId(bucketId);
		meta.setEpoch(epoch);
		meta.setDatabaseName(db);
		meta.setTableName(table);
		meta.setRaftConfig("");
		meta.setKeyFirst(keyFirst);
		meta.setKeyLast(keyLast);
		agent.initBucket(meta, 0L);
	}

	private static void put(Dbh2Agent agent, String db, String table, long bucketId, long epoch,
							long tid, List<Binary> keys) throws Exception {
		var batch = new BPrepareBatch.Data("", db, table, bucketId, epoch, null);
		for (var k : keys)
			batch.getBatch().getPuts().put(k, new Binary(new byte[]{(byte)1}));
		batch.getBatch().setTid(tid);
		var f = agent.prepareBatch(batch);
		f.await();
		Assertions.assertEquals(0, f.get().getResultCode());
		agent.commitBatch(tid).await();
	}

	private static final class StagedMasterAgent extends MasterAgent {
		private volatile MasterTable.Data staged;

		StagedMasterAgent(MasterTable.Data initial) {
			super(new Config());
			staged = initial;
		}

		void stage(MasterTable.Data table) {
			staged = table;
		}

		@Override
		public MasterTable.Data getBuckets(String database, String table) {
			return staged;
		}
	}

	private static MasterTable.Data masterTable(BBucketMeta.Data... buckets) {
		var table = new MasterTable.Data();
		for (var meta : buckets)
			table.getBuckets().put(meta.getKeyFirst(), meta);
		return table;
	}

	private static BBucketMeta.Data bucketMeta(String db, String table, long bucketId, long epoch,
											   String raft, Binary keyFirst, Binary keyLast) {
		var meta = new BBucketMeta.Data();
		meta.setBucketId(bucketId);
		meta.setEpoch(epoch);
		meta.setDatabaseName(db);
		meta.setTableName(table);
		meta.setRaftConfig(raft);
		meta.setKeyFirst(keyFirst);
		meta.setKeyLast(keyLast);
		return meta;
	}

	@SuppressWarnings("unchecked")
	private static void registerDirectAgents(Dbh2AgentManager manager, Dbh2Agent... agents) throws Exception {
		Field poolField = Dbh2AgentManager.class.getDeclaredField("bucketPool");
		poolField.setAccessible(true);
		Field field = BucketClientPool.class.getDeclaredField("agents");
		field.setAccessible(true);
		var map = (ConcurrentHashMap<String, Dbh2Agent>)field.get(poolField.get(manager));
		for (var agent : agents)
			map.put(agent.getRaftConfigString(), agent);
	}

	@Timeout(120)
	@Test
	public void testWalkAndWalkKeyCollectAllKeysAcrossSplitAndMoveDuringTraversal(@TempDir Path tempDir) throws Exception {
		Task.tryInitThreadPool();
		var database = new RocksDatabase(tempDir.resolve("dbh2WalkTopology").toString());
		var nodesA = startBucket(database, RAFT_A, tempDir);
		var nodesT = startBucket(database, RAFT_T, tempDir);
		var nodesC = startBucket(database, RAFT_C, tempDir);
		var agentA = new Dbh2Agent(RAFT_A);
		var agentT = new Dbh2Agent(RAFT_T);
		var agentC = new Dbh2Agent(RAFT_C);
		var manager = new Dbh2AgentManager(Config.load(Dbh2AgentStubSupport.writeRemoteCommitConfig(tempDir).toString()));
		try {
			var db = "database";
			var table = "table1";
			var tid = new long[1];

			initBucket(agentA, db, table, 1L, 1L, Binary.Empty, Binary.Empty);
			put(agentA, db, table, 1L, 1L, ++tid[0], expectedKeys(1, 9));
			var master = new StagedMasterAgent(masterTable(
					bucketMeta(db, table, 1L, 1L, RAFT_A, Binary.Empty, Binary.Empty)));
			registerDirectAgents(manager, agentA, agentT, agentC);

			// 阶段一：分页 walk 中途完成分裂（A 收窄为 [Empty,5) epoch=2，新桶 T=[5,Empty) bucketId=2 epoch=1）
			var keys = new ArrayList<Binary>();
			ByteBuffer cursor = manager.walk(master, "testMaster", db, table, null, 3,
					(k, v) -> keys.add(new Binary(k)), false, null);
			Assertions.assertEquals(expectedKeys(1, 3), keys);

			var splitPlan = new BMigrationPlan.Data();
			splitPlan.setMigrationId(100L);
			splitPlan.setSourceBucketId(1L);
			splitPlan.setSourceEpoch(1L);
			splitPlan.setIsMove(false);
			splitPlan.setSplitKey(key(5));
			splitPlan.setNewSourceEpoch(2L);
			appendFinalize(nodesA, splitPlan);
			initBucket(agentT, db, table, 2L, 1L, key(5), Binary.Empty);
			put(agentT, db, table, 2L, 1L, ++tid[0], expectedKeys(5, 9));
			master.stage(masterTable(
					bucketMeta(db, table, 1L, 2L, RAFT_A, Binary.Empty, key(5)),
					bucketMeta(db, table, 2L, 1L, RAFT_T, key(5), Binary.Empty)));
			int rounds = 0;
			while (cursor != null && ++rounds < 100)
				cursor = manager.walk(master, "testMaster", db, table, cursor, 3,
						(k, v) -> keys.add(new Binary(k)), false, null);
			Assertions.assertEquals(expectedKeys(1, 9), keys);

			// 阶段二：分页 walkKey 中途完成迁移（T 置 DEAD，新桶 C=[5,Empty) bucketId=3 epoch=1）
			var keys2 = new ArrayList<Binary>();
			ByteBuffer cursor2 = manager.walkKey(master, "testMaster", db, table, null, 3,
					k -> keys2.add(new Binary(k)), false, null);
			Assertions.assertEquals(expectedKeys(1, 3), keys2);

			var movePlan = new BMigrationPlan.Data();
			movePlan.setMigrationId(101L);
			movePlan.setSourceBucketId(2L);
			movePlan.setSourceEpoch(1L);
			movePlan.setIsMove(true);
			movePlan.setNewSourceEpoch(2L);
			appendFinalize(nodesT, movePlan);
			initBucket(agentC, db, table, 3L, 1L, key(5), Binary.Empty);
			put(agentC, db, table, 3L, 1L, ++tid[0], expectedKeys(5, 9));
			master.stage(masterTable(
					bucketMeta(db, table, 1L, 2L, RAFT_A, Binary.Empty, key(5)),
					bucketMeta(db, table, 3L, 1L, RAFT_C, key(5), Binary.Empty)));
			int rounds2 = 0;
			while (cursor2 != null && ++rounds2 < 100)
				cursor2 = manager.walkKey(master, "testMaster", db, table, cursor2, 3,
						k -> keys2.add(new Binary(k)), false, null);
			Assertions.assertEquals(expectedKeys(1, 9), keys2);
		} finally {
			manager.stop();
			stopBucket(nodesA);
			stopBucket(nodesT);
			stopBucket(nodesC);
			database.close();
		}
	}

	private static List<Binary> expectedKeys(int from, int to) {
		var keys = new ArrayList<Binary>();
		if (from <= to)
			for (var i = from; i <= to; ++i)
				keys.add(key(i));
		else
			for (var i = from; i >= to; --i)
				keys.add(key(i));
		return keys;
	}
}
