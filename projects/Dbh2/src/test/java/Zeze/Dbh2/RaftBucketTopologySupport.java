package Zeze.Dbh2;

import static java.util.Objects.requireNonNull;

import java.io.File;
import java.nio.file.Path;
import java.util.ArrayList;
import Zeze.Builtin.Dbh2.BBucketMeta;
import Zeze.Net.Binary;
import Zeze.Raft.LogSequence;
import Zeze.Raft.RaftConfig;
import Zeze.Util.RocksDatabase;
import Zeze.Util.TaskOneByOneByKey;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Assertions;

/** 进程内 3 节点 raft 桶测试支撑。 */
final class RaftBucketTopologySupport {
	private RaftBucketTopologySupport() {
	}

	static ArrayList<Zeze.Dbh2.Dbh2> startBucket(RocksDatabase database, String raftConfigString, Path tempDir,
												 TaskOneByOneByKey taskOneByOne) {
		var nodes = new ArrayList<Zeze.Dbh2.Dbh2>();
		for (var config : RaftConfig.loadFromString(raftConfigString).getNodes().values()) {
			var nodeConfig = raftConfigString.replaceFirst("<raft ",
					"<raft DbHome=\"" + java.util.regex.Matcher.quoteReplacement(String.valueOf(tempDir.resolve(config.getName().replace(':', '_')))) + "\" ");
			nodes.add(new Zeze.Dbh2.Dbh2(null, config.getName(), database,
					RaftConfig.loadFromString(nodeConfig), null, taskOneByOne));
		}
		return nodes;
	}

	static void stopBucket(ArrayList<Zeze.Dbh2.Dbh2> nodes, Dbh2Agent agent, RocksDatabase database)
			throws Exception {
		for (var dbh2 : nodes) {
			dbh2.close();
			LogSequence.deleteDirectory(new File(requireNonNull(dbh2.getRaft().getRaftConfig().getDbHome())));
		}
		agent.close();
		database.close();
	}

	static void awaitFreshLeader(java.util.List<Dbh2> nodes) throws InterruptedException {
		var group = nodes.stream().map(Dbh2::getRaft).toList();
		Zeze.Raft.InitialElection.afterRaftHandshake(group);
		long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(15);
		while (group.stream().noneMatch(Zeze.Raft.Raft::isReadyLeader)) {
			Assertions.assertTrue(System.nanoTime() < deadline, "no ready leader in new bucket");
			Thread.sleep(20);
		}
	}

	static Zeze.Dbh2.Dbh2 waitLeader(ArrayList<Zeze.Dbh2.Dbh2> nodes) throws InterruptedException {
		for (int i = 0; i < 300; ++i) {
			for (var node : nodes)
				if (node.getRaft().isLeader())
					return node;
			//noinspection BusyWait
			Thread.sleep(50);
		}
		throw new IllegalStateException("no leader elected");
	}

	static BBucketMeta.Data initServingBucket(Dbh2Agent agent, String db, String table, long bucketId, long epoch) {
		var meta = new BBucketMeta.Data();
		meta.setBucketId(bucketId);
		meta.setEpoch(epoch);
		meta.setDatabaseName(db);
		meta.setTableName(table);
		meta.setRaftConfig("");
		meta.setKeyFirst(Binary.Empty);
		meta.setKeyLast(Binary.Empty);
		agent.initBucket(meta, 0L);
		return meta;
	}

	static @Nullable Binary get(Dbh2Agent agent, Binary key) {
		return get(agent, 0L, 0L, key);
	}

	static @Nullable Binary get(Dbh2Agent agent, long bucketId, long epoch, Binary key) {
		var res = agent.get("database", "table1", key, bucketId, epoch);
		Assertions.assertEquals(Dbh2Agent.GetStatus.OK, res.status());
		return res.value() == null ? null : new Binary(res.value().Bytes, res.value().ReadIndex, res.value().size());
	}
}
