package Zeze.Dbh2;

import static java.util.Objects.requireNonNull;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import Zeze.Builtin.Dbh2.BBatch;
import Zeze.Builtin.Dbh2.BBucketMeta;
import Zeze.Builtin.Dbh2.CommitBatch;
import Zeze.Builtin.Dbh2.PrepareBatch;
import Zeze.Config;
import Zeze.Net.Binary;
import Zeze.Raft.Log;
import Zeze.Raft.LogSequence;
import Zeze.Raft.Raft;
import Zeze.Raft.RaftConfig;
import Zeze.Raft.RaftLog;
import Zeze.Serialize.ByteBuffer;
import Zeze.Util.RocksDatabase;
import Zeze.Util.Task;
import Zeze.Util.TaskOneByOneByKey;
import harness.Extra;
import harness.Fast;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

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

	private static void tombstone(Dbh2StateMachine sm, long tid) {
		var batch = new BBatch.Data();
		batch.setTid(tid); // empty batch: no application or key lock is needed
		sm.prepareBatch(batch);
		sm.undoBatch(tid, false);
	}

	private static Dbh2 start(Path home) {
		var conf = config(home);
		conf.setSyncWrite(true); // 取代已删除的writeOptionSync构造参数，sync语义经RaftConfig生效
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

	private static BBatch.Data batch(long tid, Binary key) {
		var batch = new BBatch.Data();
		batch.setTid(tid);
		batch.getPuts().put(key, new Binary(new byte[]{42}));
		return batch;
	}

	private static LogPrepareBatch prepare(BBatch.Data batch) {
		var request = new PrepareBatch();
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
			direct.markTombstoned(bucket);
			bucket.beginApply();
			try {
				// apply 已组好批次，尚未提交。另一线程直提时不能清空或提前提交此批次。
				applying.commitBatch(bucket);
				workers.submit(() -> {
					direct.commitBatch(bucket);
					return null;
				}).get(5, TimeUnit.SECONDS);
				assertEquals(value, bucket.get(directKey));
				assertNull(bucket.getTrans().get(Dbh2Transaction.transBlobKey(101)));
				assertNull(bucket.getTrans().get(Dbh2Transaction.transTombstoneMarkerKey(101)));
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
	public void repeatedAutonomousUndoStillAllowsLateCommit(@TempDir Path home) throws Exception {
		Task.tryInitThreadPool();
		var key = new Binary(new byte[]{1});
		try (var dbh2 = start(home)) {
			apply(dbh2, 1, prepare(batch(101, key)));
			apply(dbh2, 2, new LogUndoBatch(101, false));
			apply(dbh2, 3, new LogUndoBatch(101, false));
			apply(dbh2, 4, commit(101));
			assertEquals(new Binary(new byte[]{42}), requireNonNull(dbh2.getStateMachine().getBucket()).get(key),
					"重复自主撤销不代表协调者确认，迟到提交仍须复活墓碑");
		}
	}

	@Test
	public void repeatedAutonomousUndoRemainsRecoverableAfterRestart(@TempDir Path home) throws Exception {
		Task.tryInitThreadPool();
		var key = new Binary(new byte[]{1});
		try (var dbh2 = start(home)) {
			apply(dbh2, 1, prepare(batch(101, key)));
			apply(dbh2, 2, new LogUndoBatch(101, false));
			apply(dbh2, 3, new LogUndoBatch(101, false));
		}
		try (var dbh2 = start(home)) {
			var sm = dbh2.getStateMachine();
			assertTrue(sm.isTombstonedPending(101), "重复自主撤销不能物理删除尚未确认的持久墓碑");
			assertFalse(sm.getTransactions().containsKey(101L), "墓碑恢复不重新获取已释放的事务锁");
			apply(dbh2, 4, commit(101));
			assertEquals(new Binary(new byte[]{42}), requireNonNull(sm.getBucket()).get(key));
		}
	}

	@Test
	public void watermarkRestartReacquiresLiveKeyLocks(@TempDir Path home) throws Exception {
		Task.tryInitThreadPool();
		var key = new Binary(new byte[]{1});
		try (var dbh2 = start(home)) {
			apply(dbh2, 1, prepare(batch(101, key)));
		}
		try (var dbh2 = start(home)) {
			var sm = dbh2.getStateMachine();
			assertEquals(1, dbh2.getRaft().getLogSequence().getLastApplied());
			assertTrue(sm.getTransactions().containsKey(101L));
			assertThrows(RuntimeException.class, () -> new Dbh2Transaction(dbh2, batch(202, key)),
					"restored live transaction must exclude another transaction on the same key");
			apply(dbh2, 2, new LogUndoBatch(101, false));
			try (var next = new Dbh2Transaction(dbh2, batch(202, key))) {
				assertEquals(202, next.getBatch().getTid(), "tombstoning releases the recovered lock");
			}
			apply(dbh2, 3, commit(101));
			assertEquals(new Binary(new byte[]{42}), requireNonNull(sm.getBucket()).get(key));
			assertFalse(sm.isTombstonedPending(101));
		}
	}

	@Test
	public void snapshotReplacementRejectsOldQueueAck(@TempDir Path home) throws Exception {
		Task.tryInitThreadPool();
		var key = new Binary(new byte[]{1});
		try (var dbh2 = start(home)) {
			var sm = dbh2.getStateMachine();
			var splitting = new BBucketMeta.Data();
			splitting.setKeyFirst(key);
			apply(dbh2, 1, new LogSetSplittingMeta(splitting));
			apply(dbh2, 2, prepare(batch(101, key)));
			apply(dbh2, 3, commit(101));
			var oldBatch = sm.pollSplitSync(10);
			assertNotNull(oldBatch);
			assertEquals(new Binary(new byte[]{42}), oldBatch.data.getPuts().get(key));
			dbh2.getRaft().getRaftConfig().setSnapshotCommitDelayed(false);
			var stale = Files.createDirectory(home.resolve("checkpoint_123.tmp"));
			Files.writeString(stale.resolve("000001.sst"), "stale");
			var other = Files.createDirectory(home.resolve("checkpoint_notes"));
			var result = sm.snapshot(home.resolve("queue.zip").toString());
			assertTrue(result.success);
			assertEquals(3, result.lastIncludedIndex);
			assertEquals(1, result.lastIncludedTerm);
			assertFalse(Files.exists(stale));
			assertTrue(Files.isDirectory(other));
			sm.loadSnapshot(dbh2.getRaft().getLogSequence().getCommittedSnapshotFile());
			sm.advanceSplitSyncWatermark(oldBatch);
			assertTrue(sm.hasPendingSplitSync(), "ACK from the replaced database must not drain restored obligations");
			var currentBatch = sm.pollSplitSync(10);
			assertNotNull(currentBatch);
			assertNotEquals(oldBatch.generation, currentBatch.generation);
			sm.advanceSplitSyncWatermark(currentBatch);
			assertFalse(sm.hasPendingSplitSync());
		}
	}

	@Test
	public void restoreRebuildsOnlySnapshotTombstones(@TempDir Path home) throws Exception {
		Task.tryInitThreadPool();
		var sm = new Dbh2StateMachine(null);
		var raft = new Raft(sm, null, config(home), new Config());
		try {
			sm.openBucket();
			tombstone(sm, 1);
			var snapshot = home.resolve("base.zip").toString();
			assertTrue(sm.snapshot(snapshot).success);
			tombstone(sm, 2);
			assertTrue(sm.isTombstonedPending(2));
			sm.loadSnapshot(raft.getLogSequence().getCommittedSnapshotFile());
			assertTrue(sm.isTombstonedPending(1));
			assertFalse(sm.isTombstonedPending(2), "old memory tombstone must not survive snapshot replacement");
			sm.commitBatch(2);
			var tidKey = ByteBuffer.Allocate();
			tidKey.WriteLong(2);
			assertNull(requireNonNull(sm.getBucket()).getTrans().get(tidKey.Copy()));
		} finally {
			raft.shutdown();
			sm.close();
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
		conf.setSyncWrite(true); // 对齐旧构造参数writeOptionSync=true的语义
		try (var dbh2 = new Dbh2(null, requireNonNull(conf.getName()), null, conf, new Config(),
				new TaskOneByOneByKey())) {
			assertTrue(dbh2.getRaft().getRaftConfig().isSnapshotCommitDelayed(),
					"Dbh2 must set the derived runtime configuration");
			assertFalse(conf.isSnapshotCommitDelayed(), "caller configuration stays unchanged");
		}
	}
}
