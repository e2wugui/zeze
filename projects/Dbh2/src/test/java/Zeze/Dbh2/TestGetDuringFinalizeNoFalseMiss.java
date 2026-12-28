package Zeze.Dbh2;

import static java.util.Objects.requireNonNull;

import harness.Extra;
import harness.Fast;
import java.io.File;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import Zeze.Builtin.Dbh2.BPrepareBatch;
import Zeze.Builtin.Dbh2.Master.BMigrationPlan;
import Zeze.Net.Binary;
import Zeze.Raft.LogSequence;
import Zeze.Raft.RaftConfig;
import Zeze.Util.RocksDatabase;
import Zeze.Util.Task;
import Zeze.Util.TaskOneByOneByKey;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * 收尾写序回归（LogFinalizeMigration）：锁外并发 Get 跨骑收尾窗口时，
 * 要么命中值、要么收到 EPOCH_MISMATCH / MIGRATING 触发重路由，绝不得以 OK+null 应答权威假缺失。
 */
@Fast
@Extra
public class TestGetDuringFinalizeNoFalseMiss {
	private static final TaskOneByOneByKey taskOneByOne = new TaskOneByOneByKey();

	private static final String RAFT = """
			<?xml version="1.0" encoding="utf-8"?>
			<raft Name="">
				<node Host="127.0.0.1" Port="19330"/>
				<node Host="127.0.0.1" Port="19331"/>
				<node Host="127.0.0.1" Port="19332"/>
			</raft>
			""";

	private static List<Zeze.Dbh2.Dbh2> startBucket(RocksDatabase database, Path tempDir) {
		var nodes = new ArrayList<Zeze.Dbh2.Dbh2>();
		for (var config : RaftConfig.loadFromString(RAFT).getNodes().values()) {
			var nodeConfig = RAFT.replaceFirst("<raft ",
					"<raft DbHome=\"" + java.util.regex.Matcher.quoteReplacement(String.valueOf(tempDir.resolve(config.getName().replace(':', '_')))) + "\" ");
			nodes.add(new Zeze.Dbh2.Dbh2(null, config.getName(), database,
					RaftConfig.loadFromString(nodeConfig), null, taskOneByOne));
		}
		return nodes;
	}

	private static Dbh2StateMachine waitLeader(List<Zeze.Dbh2.Dbh2> nodes) throws InterruptedException {
		for (var i = 0; i < 300; ++i) {
			for (var n : nodes)
				if (n.getRaft().isLeader())
					return n.getStateMachine();
			Thread.sleep(50);
		}
		throw new AssertionError("raft leader not elected");
	}

	private static final AtomicInteger tid = new AtomicInteger();

	private static void put(Dbh2Agent agent, String db, String table, long bucketId, long epoch, Binary key) throws Exception {
		var batch = new BPrepareBatch.Data("", db, table, bucketId, epoch, null);
		batch.getBatch().getPuts().put(key, new Binary(new byte[]{(byte)9}));
		batch.getBatch().setTid(tid.incrementAndGet());
		var f = agent.prepareBatch(batch);
		f.await();
		Assertions.assertEquals(0, f.get().getResultCode());
		agent.commitBatch(batch.getBatch().getTid()).await();
	}

	private static final class GetStorm extends Thread {
		private final Dbh2Agent agent;
		private final String db;
		private final String table;
		private final long bucketId;
		private final long epoch;
		private final Binary key;
		private final AtomicBoolean stop = new AtomicBoolean();
		volatile Throwable failure;
		final AtomicLong total = new AtomicLong();

		GetStorm(Dbh2Agent agent, String db, String table, long bucketId, long epoch, Binary key) {
			this.agent = agent;
			this.db = db;
			this.table = table;
			this.bucketId = bucketId;
			this.epoch = epoch;
			this.key = key;
		}

		@Override
		public void run() {
			try {
				while (!stop.get()) {
					var res = agent.get(db, table, key, bucketId, epoch);
					if (res.status() == Dbh2Agent.GetStatus.OK)
						Assertions.assertArrayEquals(new byte[]{9}, requireNonNull(res.value()).Copy());
					total.incrementAndGet();
				}
			} catch (Throwable t) {
				failure = t;
			}
		}

		void across(Runnable finalizeBucket) throws InterruptedException {
			start();
			try {
				awaitStormCount(this, 10, 10_000);
				finalizeBucket.run();
				awaitStormCount(this, total.get() + 50, 10_000);
			} finally {
				stop.set(true);
				join(10_000);
				Assertions.assertFalse(isAlive(), "Get storm did not stop");
				if (failure != null)
					throw new AssertionError("expected value 9 or epoch/migrating redirect", failure);
			}
		}
	}

	private static void awaitStormCount(GetStorm storm, long target, long timeoutMs) throws InterruptedException {
		var deadline = System.nanoTime() + java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(timeoutMs);
		while (storm.total.get() < target) {
			if (!storm.isAlive() || System.nanoTime() >= deadline)
				throw new IllegalStateException("storm made no progress: total=" + storm.total.get() + " target=" + target);
			Thread.sleep(10);
		}
	}

	@Test
	public void testGetStormDuringSplitFinalizeSeesValueOrRedirect(@TempDir Path tempDir) throws Exception {
		Task.tryInitThreadPool();
		var db = "database";
		var table = "table1";
		var rocks = new RocksDatabase(tempDir.resolve("dbh2FinalizeSplit").toString());
		var nodes = startBucket(rocks, tempDir);
		var agent = new Dbh2Agent(RAFT);
		try {
			RaftBucketTopologySupport.initServingBucket(agent, db, table, 1L, 1L);
			var leader = waitLeader(nodes);

			var survivor = new Binary(new byte[]{0x01});
			put(agent, db, table, 1L, 1L, survivor);

			var boundaries = new Binary[]{new Binary(new byte[]{0x28}), new Binary(new byte[]{0x18}), new Binary(new byte[]{0x08})};
			var movedKeys = new Binary[]{new Binary(new byte[]{0x30}), new Binary(new byte[]{0x20}), new Binary(new byte[]{0x10})};
			long epoch = 1L;
			long migId = 10L;
			for (var round = 0; round < boundaries.length; ++round) {
				var key = movedKeys[round];
				var boundary = boundaries[round];
				put(agent, db, table, 1L, epoch, key);
				var before = agent.get(db, table, key, 1L, epoch);
				Assertions.assertEquals(Dbh2Agent.GetStatus.OK, before.status());
				Assertions.assertEquals(9, requireNonNull(before.value()).Bytes[before.value().ReadIndex]);

				var plan = new BMigrationPlan.Data();
				plan.setMigrationId(migId);
				plan.setSourceBucketId(1L);
				plan.setSourceEpoch(epoch);
				plan.setIsMove(false);
				plan.setSplitKey(boundary);
				plan.setNewSourceEpoch(epoch + 1);

				var storm = new GetStorm(agent, db, table, 1L, epoch, key);
				long curMig = migId;
				storm.across(() -> {
					Assertions.assertTrue(leader.beginMigration(plan));
					Assertions.assertTrue(leader.freezeMigration(curMig));
					Assertions.assertTrue(leader.finalizeMigration(plan));
				});
				epoch++;
				migId++;
				Assertions.assertEquals(0, boundary.compareTo(requireNonNull(leader.getBucket()).getBucketMeta().getKeyLast()));
				Assertions.assertEquals(epoch, leader.getBucket().getBucketMeta().getEpoch());
				Assertions.assertNull(leader.getBucket().getData().get(key.bytesUnsafe(), key.getOffset(), key.size()));
			}
			var survivorRes = agent.get(db, table, survivor, 1L, epoch);
			Assertions.assertEquals(Dbh2Agent.GetStatus.OK, survivorRes.status());
			Assertions.assertEquals(9, requireNonNull(survivorRes.value()).Bytes[survivorRes.value().ReadIndex]);
		} finally {
			for (var n : nodes) {
				n.close();
				LogSequence.deleteDirectory(new File(requireNonNull(n.getRaft().getRaftConfig().getDbHome())));
			}
			agent.close();
			rocks.close();
		}
	}

	@Test
	public void testGetStormDuringMoveFinalizeSeesValueOrRedirect(@TempDir Path tempDir) throws Exception {
		Task.tryInitThreadPool();
		var db = "database";
		var table = "table1";
		var rocks = new RocksDatabase(tempDir.resolve("dbh2FinalizeMove").toString());
		var nodes = startBucket(rocks, tempDir);
		var agent = new Dbh2Agent(RAFT);
		try {
			RaftBucketTopologySupport.initServingBucket(agent, db, table, 1L, 1L);
			var leader = waitLeader(nodes);

			var key = new Binary(new byte[]{0x55});
			put(agent, db, table, 1L, 1L, key);

			var plan = new BMigrationPlan.Data();
			plan.setMigrationId(99L);
			plan.setSourceBucketId(1L);
			plan.setSourceEpoch(1L);
			plan.setIsMove(true);
			plan.setNewSourceEpoch(2L);

			var storm = new GetStorm(agent, db, table, 1L, 1L, key);
			storm.across(() -> {
				Assertions.assertTrue(leader.beginMigration(plan));
				Assertions.assertTrue(leader.freezeMigration(99L));
				Assertions.assertTrue(leader.finalizeMigration(plan));
			});
			Assertions.assertEquals(Bucket.State.DEAD, requireNonNull(leader.getBucket()).getState());
			Assertions.assertNull(leader.getBucket().getData().get(key.bytesUnsafe(), key.getOffset(), key.size()));
			Assertions.assertEquals(Dbh2Agent.GetStatus.EPOCH_MISMATCH,
					agent.get(db, table, key, 1L, 1L).status(), "DEAD 桶 Get 必须返回 EPOCH_MISMATCH 触发重路由");
		} finally {
			for (var n : nodes) {
				n.close();
				LogSequence.deleteDirectory(new File(requireNonNull(n.getRaft().getRaftConfig().getDbHome())));
			}
			agent.close();
			rocks.close();
		}
	}
}
