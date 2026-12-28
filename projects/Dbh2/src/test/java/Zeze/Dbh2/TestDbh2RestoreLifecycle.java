package Zeze.Dbh2;

import static java.util.Objects.requireNonNull;
import static org.junit.jupiter.api.Assertions.*;

import harness.Extra;
import harness.Fast;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import Zeze.Builtin.Dbh2.BBatch;
import Zeze.Builtin.Dbh2.BBucketMeta;
import Zeze.Builtin.Dbh2.CommitBatch;
import Zeze.Builtin.Dbh2.InitBucket;
import Zeze.Builtin.Dbh2.Master.BMigrationPlan;
import Zeze.Builtin.Dbh2.PrepareBatch;
import Zeze.Config;
import Zeze.Net.Binary;
import Zeze.Raft.Log;
import Zeze.Raft.LogSequence;
import Zeze.Raft.Raft;
import Zeze.Raft.RaftConfig;
import Zeze.Raft.RaftLog;
import Zeze.Util.RocksDatabase;
import Zeze.Util.Task;
import Zeze.Util.TaskOneByOneByKey;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

@Fast
@Extra
public class TestDbh2RestoreLifecycle {
	private static RaftConfig config(Path home) {
		return RaftConfig.loadFromString("""
				<raft Name="127.0.0.1:19480" DbHome="%s">
				    <node Host="127.0.0.1" Port="19480"/>
				    <node Host="127.0.0.1" Port="19481"/>
				    <node Host="127.0.0.1" Port="19482"/>
				</raft>
				""".formatted(home));
	}

	private static Dbh2 start(Path home) {
		var conf = config(home);
		conf.setSyncWrite(true);
		return new Dbh2(null, requireNonNull(conf.getName()), null, conf, new Config(), new TaskOneByOneByKey());
	}

	private static void apply(Dbh2 dbh2, long index, Log log) throws Exception {
		var sequence = dbh2.getRaft().getLogSequence();
		var holder = new RaftLog(1, index, log);
		var save = LogSequence.class.getDeclaredMethod("saveLog", RaftLog.class);
		var apply = LogSequence.class.getDeclaredMethod("tryApply", RaftLog.class, long.class);
		save.setAccessible(true);
		apply.setAccessible(true);
		dbh2.getRaft().lock();
		try {
			save.invoke(sequence, holder);
			apply.invoke(sequence, holder, 1L);
		} finally {
			dbh2.getRaft().unlock();
		}
	}

	private static LogInitBucket initServing() {
		var req = new InitBucket();
		var meta = new BBucketMeta.Data();
		meta.setBucketId(1L);
		meta.setEpoch(1L);
		meta.setDatabaseName("db");
		meta.setTableName("t");
		meta.setKeyFirst(Binary.Empty);
		meta.setKeyLast(Binary.Empty);
		req.Argument.setMeta(meta);
		req.Argument.setMigrationId(0L);
		return new LogInitBucket(req);
	}

	private static BBatch.Data batch(long tid, Binary key) {
		var batch = new BBatch.Data();
		batch.setTid(tid);
		batch.getPuts().put(key, new Binary(new byte[]{42}));
		return batch;
	}

	private static LogPrepareBatch prepare(BBatch.Data batch) {
		var request = new PrepareBatch();
		request.Argument.setDatabase("db");
		request.Argument.setTable("t");
		request.Argument.setExpectedBucketId(1L);
		request.Argument.setExpectedEpoch(1L);
		request.Argument.setBatch(batch);
		return new LogPrepareBatch(request);
	}

	private static LogCommitBatch commit(long tid) {
		var request = new CommitBatch();
		request.Argument.setTid(tid);
		return new LogCommitBatch(request);
	}

	@Test
	public void directCommitPreservesUncommittedApplyBatch(@TempDir Path home) throws Exception {
		Task.tryInitThreadPool();
		var raftKey = new Binary(new byte[]{1});
		var directKey = new Binary(new byte[]{2});
		var value = new Binary(new byte[]{42});
		try (var dbh2 = start(home);
			 var applying = new Dbh2Transaction(dbh2, batch(100, raftKey));
			 var direct = new Dbh2Transaction(dbh2, batch(101, directKey));
			 var workers = Executors.newVirtualThreadPerTaskExecutor()) {
			var bucket = requireNonNull(dbh2.getStateMachine().getBucket());
			applying.prepareBatch(bucket);
			direct.prepareBatch(bucket);
			bucket.beginApply();
			try {
				applying.commitBatch(bucket);
				workers.submit(() -> {
					direct.commitBatch(bucket);
					return null;
				}).get(5, TimeUnit.SECONDS);
				assertEquals(value, bucket.get(directKey));
				assertNull(bucket.getTrans().get(Dbh2Transaction.transBlobKey(101)));
				assertNull(bucket.get(raftKey));
				assertNotNull(bucket.getTrans().get(Dbh2Transaction.transBlobKey(100)));
				bucket.getBatch().commit(bucket.getWriteOptions());
				assertEquals(value, bucket.get(raftKey));
				assertNull(bucket.getTrans().get(Dbh2Transaction.transBlobKey(100)));
			} finally {
				bucket.endApply();
			}
		}
	}

	@Test
	public void watermarkRestartReacquiresLiveKeyLocks(@TempDir Path home) throws Exception {
		Task.tryInitThreadPool();
		var key = new Binary(new byte[]{1});
		try (var dbh2 = start(home)) {
			apply(dbh2, 1, initServing());
			apply(dbh2, 2, prepare(batch(101, key)));
		}
		try (var dbh2 = start(home)) {
			var sm = dbh2.getStateMachine();
			assertEquals(2, dbh2.getRaft().getLogSequence().getLastApplied());
			assertTrue(sm.getTransactions().containsKey(101L));
			assertThrows(RuntimeException.class, () -> new Dbh2Transaction(dbh2, batch(202, key)),
					"restored live transaction must exclude another transaction on the same key");
			apply(dbh2, 3, new LogUndoBatch(101));
			try (var next = new Dbh2Transaction(dbh2, batch(202, key))) {
				assertEquals(202, next.getBatch().getTid(), "undo releases the recovered lock");
			}
			// Undo 后的终局阻断：迟到 commitBatch(101) 不得复活已撤回事务
			apply(dbh2, 4, commit(101));
			assertNull(requireNonNull(sm.getBucket()).get(key));
		}
	}

	@Test
	public void snapshotCleansStaleCheckpointsAndPreservesMigrationState(@TempDir Path home) throws Exception {
		Task.tryInitThreadPool();
		var key = new Binary(new byte[]{1});
		try (var dbh2 = start(home)) {
			var sm = dbh2.getStateMachine();
			apply(dbh2, 1, initServing());
			var plan = new BMigrationPlan.Data();
			plan.setMigrationId(77L);
			plan.setSourceBucketId(1L);
			plan.setSourceEpoch(1L);
			plan.setIsMove(false);
			plan.setSplitKey(key);
			plan.setNewSourceEpoch(2L);
			apply(dbh2, 2, new LogBeginMigration(plan));
			apply(dbh2, 3, prepare(batch(101, key)));
			apply(dbh2, 4, commit(101));

			dbh2.getRaft().getRaftConfig().setSnapshotCommitDelayed(false);
			var stale = Files.createDirectory(home.resolve("checkpoint_123.tmp"));
			Files.writeString(stale.resolve("000001.sst"), "stale");
			var other = Files.createDirectory(home.resolve("checkpoint_notes"));
			var result = sm.snapshot(home.resolve("queue.zip").toString());
			assertTrue(result.success);
			assertEquals(4, result.lastIncludedIndex);
			assertEquals(1, result.lastIncludedTerm);
			assertFalse(Files.exists(stale));
			assertTrue(Files.isDirectory(other));

			sm.loadSnapshot(dbh2.getRaft().getLogSequence().getCommittedSnapshotFile());
			assertEquals(Bucket.State.MIGRATING, requireNonNull(sm.getBucket()).getState());
			assertEquals(77L, requireNonNull(sm.getBucket().getDescriptor().activePlan).getMigrationId());
			assertNotNull(sm.getBucket().getMeta().get(Bucket.dirtyKeyBytes(key)));
		}
	}

	@Test
	public void restorePreservesSynchronousWrites(@TempDir Path home) throws Exception {
		Task.tryInitThreadPool();
		var sm = new Dbh2StateMachine(null);
		var raft = new Raft(sm, null, config(home), new Config());
		try {
			sm.openBucket();
			requireNonNull(sm.getBucket()).setWriteOptions(RocksDatabase.getSyncWriteOptions());
			assertTrue(sm.snapshot(home.resolve("base.zip").toString()).success);
			sm.loadSnapshot(raft.getLogSequence().getCommittedSnapshotFile());
			assertTrue(sm.getBucket().getWriteOptions().sync(), "snapshot restore must preserve sync writes");
		} finally {
			raft.shutdown();
			sm.close();
		}
	}

	@Test
	public void dbh2EnablesDelayedSnapshotsOnRuntimeConfig(@TempDir Path home) throws Exception {
		Task.tryInitThreadPool();
		var conf = config(home);
		conf.setSyncWrite(true);
		try (var dbh2 = new Dbh2(null, requireNonNull(conf.getName()), null, conf, new Config(),
				new TaskOneByOneByKey())) {
			assertTrue(dbh2.getRaft().getRaftConfig().isSnapshotCommitDelayed(),
					"Dbh2 must set the derived runtime configuration");
			assertFalse(conf.isSnapshotCommitDelayed(), "caller configuration stays unchanged");
		}
	}
}
