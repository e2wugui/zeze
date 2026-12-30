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

/** 真实 Master、源/目标三副本 Raft，逐批减速并在最后一批确认前执行 Master 超时扫描。 */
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
		var env = new Dbh2TestEnv();
		env.prepareNewEnvironment();
		try {
			var table = env.tables.getFirst();
			try (var tx = requireNonNull(env.database).beginTransaction()) {
				for (int i = 0; i < 9; i++)
					table.replace(tx, ByteBuffer.Wrap(new byte[]{(byte)i}), env.value);
				tx.commit();
			}
			var master = requireNonNull(env.master).getMaster();
			var db = database(master);
			var agent = env.managers.getFirst().getMasterAgent();
			var meta = agent.getBuckets(DB, TABLE).getBuckets().firstEntry().getValue();
			var source = leader(env, meta.getRaftConfig());
			var bucket = requireNonNull(source.getStateMachine().getBucket());
			var batchSize = Dbh2Config.class.getDeclaredField("splitPutCount");
			batchSize.setAccessible(true);
			batchSize.setInt(source.getDbh2Config(), 1);
			long idleMs = 2_400;
			master.getDbh2Config().setMigrationTimeoutMs(idleMs);
			source.getDbh2Config().setMigrationTimeoutMs(idleMs);
			var plan = agent.beginMigration(DB, TABLE, meta.getBucketId(), meta.getEpoch(), true, Binary.Empty);
			var target = plan.getTargetBucket();
			var term = source.getRaft().getLogSequence().getTerm();
			source.getRaft().appendLog(new LogBeginMigration(plan), null, term);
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
				source.getRaft().appendLog(new LogFreezeMigration(plan.getMigrationId()), null, term);
				assertTrue(source.getStateMachine().getTransactions().isEmpty());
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
}
