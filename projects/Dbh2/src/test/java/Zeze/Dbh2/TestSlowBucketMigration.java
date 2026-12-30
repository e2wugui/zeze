package Zeze.Dbh2;

import static java.util.Objects.requireNonNull;
import static org.junit.jupiter.api.Assertions.*;

import java.util.Map;
import java.util.concurrent.TimeUnit;
import Zeze.Builtin.Dbh2.BImportBatch;
import Zeze.Dbh2.Master.Master;
import Zeze.Dbh2.Master.MasterDatabase;
import Zeze.Net.Binary;
import Zeze.Raft.RaftConfig;
import Zeze.Serialize.ByteBuffer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/** 真实 Master、源/目标三副本 Raft，验证慢速迁移和冻结重导的超时判定。 */
@Timeout(90)
public class TestSlowBucketMigration {
	private static final String DB = "dbh2TestDb";
	private static final String TABLE = "table0";

	private static Dbh2 leader(Dbh2TestEnv env, String raft) throws Exception {
		var names = RaftConfig.loadFromString(raft).getSortedNames();
		var field = Dbh2Manager.class.getDeclaredField("dbh2s");
		field.setAccessible(true);
		for (var manager : env.managers) {
			@SuppressWarnings("unchecked")
			var buckets = (Map<String, Dbh2>)field.get(manager);
			var source = requireNonNull(buckets.get(names));
			if (source.getRaft().isLeaderReady())
				return source;
		}
		throw new AssertionError("source leader unavailable");
	}

	private static MasterDatabase database(Master master) throws Exception {
		var field = Master.class.getDeclaredField("databases");
		field.setAccessible(true);
		@SuppressWarnings("unchecked")
		var databases = (Map<String, MasterDatabase>)field.get(master);
		return requireNonNull(databases.get(DB));
	}

	@Test
	void moveSurvivesTimeoutWhileImporting() throws Exception {
		checkSlowMove(false);
	}

	@Test
	void frozenReplayCanTakeLongerThanIdleTimeout() throws Exception {
		checkSlowMove(true);
	}

	private static void seed(Dbh2TestEnv env) throws Exception {
		try (var tx = requireNonNull(env.database).beginTransaction()) {
			for (int i = 0; i < 9; i++)
				env.tables.getFirst().replace(tx, ByteBuffer.Wrap(new byte[]{(byte)i}), env.value);
			tx.commit();
		}
	}

	private static void oneKeyPerBatch(Dbh2 source) throws Exception {
		var batchSize = Dbh2Config.class.getDeclaredField("splitPutCount");
		batchSize.setAccessible(true);
		batchSize.setInt(source.getDbh2Config(), 1);
	}

	private static void checkSlowMove(boolean frozenReplay) throws Exception {
		var env = new Dbh2TestEnv();
		env.prepareNewEnvironment();
		try {
			seed(env);
			var table = env.tables.getFirst();
			var master = requireNonNull(env.master).getMaster();
			var db = database(master);
			var agent = env.managers.getFirst().getMasterAgent();
			var meta = agent.getBuckets(DB, TABLE).getBuckets().firstEntry().getValue();
			var source = leader(env, meta.getRaftConfig());
			var bucket = requireNonNull(source.getStateMachine().getBucket());
			oneKeyPerBatch(source);
			long idleMs = 2_400;
			master.getDbh2Config().setMigrationTimeoutMs(idleMs);
			source.getDbh2Config().setMigrationTimeoutMs(idleMs);
			var plan = agent.beginMigration(DB, TABLE, meta.getBucketId(), meta.getEpoch(), true, Binary.Empty);
			var target = plan.getTargetBucket();
			var term = source.getRaft().getLogSequence().getTerm();
			source.getRaft().appendLog(new LogBeginMigration(plan), null, term);
			if (frozenReplay) {
				var initial = new Dbh2Agent(target.getRaftConfig());
				try {
					var progress = source.new MigrationProgress(plan, term, source.nextImportFenceToken(term), agent);
					source.streamSnapshotToTarget(bucket, initial, progress);
				} finally {
					initial.close();
				}
				source.getRaft().appendLog(new LogFreezeMigration(plan.getMigrationId()), null, term);
				assertEquals(Bucket.State.FROZEN, bucket.getState());
			}
			long token = source.nextImportFenceToken(term);
			long start = System.nanoTime();
			var slow = new Dbh2Agent(target.getRaftConfig()) {
				int chunks;

				@Override
				public void importBatch(BImportBatch.Data arg) {
					try {
						Thread.sleep(400);
					} catch (InterruptedException ex) {
						Thread.currentThread().interrupt();
						throw new IllegalStateException(ex);
					}
					// 不等 60 秒定时器。若仅快照完成时上报，第 7 批之前计划就会被中止。
					assertEquals(0, db.abortStaleMigrations());
					super.importBatch(arg);
					chunks++;
				}
			};
			try {
				var progress = source.new MigrationProgress(plan, term, token, requireNonNull(source.getManager()).getMasterAgent());
				source.streamSnapshotToTarget(bucket, slow, progress);
				assertEquals(9, slow.chunks);
				assertTrue(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start) > idleMs);
				assertEquals(0, db.abortStaleMigrations());
				if (!frozenReplay)
					source.getRaft().appendLog(new LogFreezeMigration(plan.getMigrationId()), null, term);
				assertTrue(source.getStateMachine().getTransactions().isEmpty());
				if (!frozenReplay)
					source.streamDirtyDeltaToTarget(bucket, slow, progress);
				slow.activateBucket(plan.getMigrationId(), token, target);
			} finally {
				slow.close();
			}
			assertEquals(Master.eMigrationCommitted, agent.commitMigration(DB, TABLE, meta.getBucketId(),
					meta.getEpoch(), plan.getMigrationId()).getStatus());
			source.getRaft().appendLog(new LogFinalizeMigration(plan), null, term);
			assertEquals(Bucket.State.DEAD, bucket.getState());
			assertEquals(Master.eMigrationCommitted, agent.reportMigrationProgress(plan, token, 10).getStatus());
			assertEquals(target.getBucketId(), agent.getBuckets(DB, TABLE).getBuckets().firstEntry().getValue().getBucketId());
			for (int i = 0; i < 9; i++)
				assertEquals(env.value, table.find(ByteBuffer.Wrap(new byte[]{(byte)i})));
		} finally {
			env.stopAll();
		}
	}

	@Test
	void repeatedFrozenImportsWithoutActivationTimeOutAndRestoreSource() throws Exception {
		var env = new Dbh2TestEnv();
		env.prepareNewEnvironment();
		try {
			seed(env);
			var master = requireNonNull(env.master).getMaster();
			var db = database(master);
			var agent = env.managers.getFirst().getMasterAgent();
			var meta = agent.getBuckets(DB, TABLE).getBuckets().firstEntry().getValue();
			var source = leader(env, meta.getRaftConfig());
			var bucket = requireNonNull(source.getStateMachine().getBucket());
			oneKeyPerBatch(source);
			var plan = agent.beginMigration(DB, TABLE, meta.getBucketId(), meta.getEpoch(), true, Binary.Empty);
			var term = source.getRaft().getLogSequence().getTerm();
			source.getRaft().appendLog(new LogBeginMigration(plan), null, term);
			source.getRaft().appendLog(new LogFreezeMigration(plan.getMigrationId()), null, term);
			assertEquals(Bucket.State.FROZEN, bucket.getState());
			// 模拟每次全量重导后、目标激活前中断。最后一次上报发生在超时扫描前。
			long idleMs = 1_000;
			var target = new Dbh2Agent(plan.getTargetBucket().getRaftConfig());
			try {
				for (int i = 0; i < 4; i++) {
					if (i == 3)
						Thread.sleep(idleMs + 100);
					var progress = source.new MigrationProgress(plan, term, source.nextImportFenceToken(term), agent);
					source.streamSnapshotToTarget(bucket, target, progress);
				}
				master.getDbh2Config().setMigrationTimeoutMs(idleMs);
				assertEquals(1, db.abortStaleMigrations());
			} finally {
				target.close();
			}
			assertEquals(Master.eMigrationAborted, agent.queryMigration(DB, TABLE, meta.getBucketId(),
					meta.getEpoch(), plan.getMigrationId()).getStatus());
			assertTrue(source.resumeMigrationIfNeeded());
			long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
			while (bucket.getState() != Bucket.State.SERVING && System.nanoTime() < deadline)
				Thread.sleep(50);
			assertEquals(Bucket.State.SERVING, bucket.getState());
			assertEquals(meta.getBucketId(), agent.getBuckets(DB, TABLE).getBuckets().firstEntry().getValue().getBucketId());
			var table = env.tables.getFirst();
			for (int i = 0; i < 9; i++)
				assertEquals(env.value, table.find(ByteBuffer.Wrap(new byte[]{(byte)i})));
			var key = ByteBuffer.Wrap(new byte[]{0});
			var value = ByteBuffer.Wrap(new byte[]{42});
			try (var tx = requireNonNull(env.database).beginTransaction()) {
				table.replace(tx, key, value);
				tx.commit();
			}
			assertEquals(value, table.find(key));
		} finally {
			env.stopAll();
		}
	}
}
