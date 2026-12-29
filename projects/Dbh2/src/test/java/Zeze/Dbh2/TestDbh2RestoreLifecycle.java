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
import Zeze.Raft.RaftRetryException;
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
	public void abortedTidCapacityAndLatePrepareAcrossRestart(@TempDir Path home) throws Exception {
		Task.tryInitThreadPool();
		var key = new Binary(new byte[]{7});
		var late = batch(1, key);
		var committed = batch(100_000, key);
		committed.getPuts().put(key, new Binary(new byte[]{77}));
		try (var dbh2 = start(home)) {
			apply(dbh2, 1, initServing());
			apply(dbh2, 2, new LogUndoBatch(1));
			// 批量填满持久化队列，避免为构造边界单独同步落盘 65535 次。
			var bucket = requireNonNull(dbh2.getStateMachine().getBucket());
			bucket.beginApply();
			try {
				for (int i = 2; i <= 65_536; i++)
					bucket.putAbortedTidOrder(i, i);
				bucket.getBatch().commit(bucket.getWriteOptions());
			} finally {
				bucket.endApply();
			}
		}
		try (var dbh2 = start(home)) {
			var sm = dbh2.getStateMachine();
			apply(dbh2, 3, new LogUndoBatch(2)); // 重复 Undo 不消耗容量
			assertTrue(sm.isAbortedTid(1));
			apply(dbh2, 4, prepare(late));
			assertTrue(sm.getTransactions().isEmpty());
			var req = new Zeze.Builtin.Dbh2.BPrepareBatch.Data("", "db", "t", 1L, 1L, late);
			assertEquals(AbstractDbh2.eDuplicateTid, Zeze.IModule.getErrorCode(sm.prepareBatch(req)));
			apply(dbh2, 5, new LogUndoBatch(65_537));
			assertFalse(sm.isAbortedTid(1));
			assertTrue(sm.isAbortedTid(2));
			apply(dbh2, 6, prepare(committed));
			apply(dbh2, 7, commit(100_000));
		}
		try (var dbh2 = start(home)) {
			var sm = dbh2.getStateMachine();
			assertFalse(sm.isAbortedTid(1));
			assertTrue(sm.isAbortedTid(2));
			assertTrue(sm.isAbortedTid(65_537));
			// 模拟未被 Raft 去重的迟到请求。即使重建 Prepared，也不能发布旧值。
			apply(dbh2, 8, prepare(late));
			assertTrue(sm.getTransactions().containsKey(1L));
			var bucket = requireNonNull(sm.getBucket());
			assertEquals(committed.getPuts().get(key), bucket.get(key));
			apply(dbh2, 9, new LogUndoBatch(1));
			assertTrue(sm.getTransactions().isEmpty());
			assertTrue(sm.isAbortedTid(1));
			assertFalse(sm.isAbortedTid(2));
			assertEquals(committed.getPuts().get(key), bucket.get(key));
		}
	}

	@Test
	public void abortedTidsPersistAcrossRestartAndSnapshotAndDeferVisibility(@TempDir Path home) throws Exception {
		Task.tryInitThreadPool();
		var key = new Binary(new byte[]{7});
		// 1. 持久化 abortedTids 跨重启阻断迟到 PrepareBatch（杜绝重启节点与存活节点状态分歧）
		try (var dbh2 = start(home)) {
			apply(dbh2, 1, initServing());
			apply(dbh2, 2, new LogUndoBatch(555L));
			assertTrue(dbh2.getStateMachine().isAbortedTid(555L));
		}
		try (var dbh2 = start(home)) {
			var sm = dbh2.getStateMachine();
			assertTrue(sm.isAbortedTid(555L), "重启后必须从 meta CF 恢复 abortedTids");
			var latePrepare = prepare(batch(555L, key));
			apply(dbh2, 3, latePrepare);
			assertFalse(sm.getTransactions().containsKey(555L),
					"重启后迟到的 PrepareBatch(555) 必须被拒绝，不得进入活跃事务表");
			var lateReq = new Zeze.Builtin.Dbh2.BPrepareBatch.Data("", "db", "t", 1L, 1L, batch(555L, key));
			assertEquals(Zeze.IModule.errorCode(AbstractDbh2.ModuleId, AbstractDbh2.eDuplicateTid),
					sm.prepareBatch(lateReq), "重启后迟到的 PrepareBatch(555) 必须继续返回 eDuplicateTid");

			// 2. 快照同样携带持久化 abortedTids
			dbh2.getRaft().getRaftConfig().setSnapshotCommitDelayed(false);
			assertTrue(sm.snapshot(home.resolve("aborted-snap.zip").toString()).success);
			sm.loadSnapshot(dbh2.getRaft().getLogSequence().getCommittedSnapshotFile());
			assertTrue(sm.isAbortedTid(555L), "loadSnapshot 必须完整恢复 abortedTids");

			// 3. apply 期间 pendingDescriptor 与 transactions.remove 必须延迟至 batch.commit() 后对其他线程可见
			var bucket = requireNonNull(sm.getBucket());
			var livePrep = prepare(batch(777L, key));
			apply(dbh2, 4, livePrep);
			assertTrue(sm.getTransactions().containsKey(777L));

			bucket.beginApply();
			try {
				sm.commitBatch(777L);
				assertTrue(sm.getTransactions().containsKey(777L),
						"WriteBatch 提交前 transactions 不得提前移除 777（防 waitNoActiveTransactions 误判归零）");
				var nextDesc = new Bucket.Descriptor(Bucket.State.FROZEN, bucket.getBucketMeta(), 0L, 0L, null);
				bucket.saveDescriptor(nextDesc);
				try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
					var observedByReader = workers.submit(bucket::getState).get(5, TimeUnit.SECONDS);
					assertEquals(Bucket.State.SERVING, observedByReader,
							"WriteBatch 提交前并发读线程不得提前看到 pendingDescriptor");
				}
				bucket.getBatch().commit(bucket.getWriteOptions());
				bucket.publishPendingDescriptor();
				assertEquals(Bucket.State.FROZEN, bucket.getState());
			} finally {
				bucket.endApply();
			}
		}
	}

	@Test
	public void stateMachineRejectsInvalidInitActivateAndFinalizeTransitions(@TempDir Path home) throws Exception {
		Task.tryInitThreadPool();
		try (var dbh2 = start(home)) {
			var sm = dbh2.getStateMachine();
			var fenced = Zeze.IModule.errorCode(AbstractDbh2.ModuleId, AbstractDbh2.eImportFenced);
			var meta = new BBucketMeta.Data();
			meta.setBucketId(10L);
			meta.setEpoch(1L);
			meta.setDatabaseName("db");
			meta.setTableName("t");

			// 1. 负 migrationId 必须被 initBucket 拒绝
			var negInit = new Zeze.Builtin.Dbh2.BInitBucket.Data();
			negInit.setMeta(meta);
			negInit.setMigrationId(-1L);
			assertEquals(fenced, sm.initBucket(negInit));

			// 2. IMPORTING 在未导入任何批（maxSourceTerm=0）时 activateBucket 必须被拒绝
			var okInit = new Zeze.Builtin.Dbh2.BInitBucket.Data();
			okInit.setMeta(meta);
			okInit.setMigrationId(100L);
			assertEquals(0L, sm.initBucket(okInit));

			var zeroImportActivate = new Zeze.Builtin.Dbh2.BActivateBucket.Data();
			zeroImportActivate.setMigrationId(100L);
			zeroImportActivate.setSourceTerm(1L);
			zeroImportActivate.setMeta(meta);
			assertEquals(fenced, sm.activateBucket(zeroImportActivate),
					"maxSourceTerm==0 未导入任何批次时不得激活上线");

			// 导入 sourceTerm=2 后，sourceTerm=3 或错 bucketId 均必须拒绝，精确匹配 sourceTerm=2 且同 bucketId 才放行
			var imp = new Zeze.Builtin.Dbh2.BImportBatch.Data();
			imp.setMigrationId(100L);
			imp.setSourceTerm(2L);
			assertEquals(0L, sm.importBatch(imp));

			var higherTermActivate = new Zeze.Builtin.Dbh2.BActivateBucket.Data();
			higherTermActivate.setMigrationId(100L);
			higherTermActivate.setSourceTerm(3L);
			higherTermActivate.setMeta(meta);
			assertEquals(fenced, sm.activateBucket(higherTermActivate),
					"未匹配当前 maxSourceTerm 的 activateBucket 必须拒绝");

			var wrongIdMeta = meta.copy();
			wrongIdMeta.setBucketId(99L);
			var wrongIdActivate = new Zeze.Builtin.Dbh2.BActivateBucket.Data();
			wrongIdActivate.setMigrationId(100L);
			wrongIdActivate.setSourceTerm(2L);
			wrongIdActivate.setMeta(wrongIdMeta);
			assertEquals(fenced, sm.activateBucket(wrongIdActivate),
					"bucketId 不匹配的 activateBucket 必须拒绝");

			var exactActivate = new Zeze.Builtin.Dbh2.BActivateBucket.Data();
			exactActivate.setMigrationId(100L);
			exactActivate.setSourceTerm(2L);
			exactActivate.setMeta(meta);
			assertEquals(0L, sm.activateBucket(exactActivate));

			// 3. finalizeMigration 严格要求 FROZEN 态，不得从 MIGRATING 跳过冻结直接收尾
			var plan = new BMigrationPlan.Data();
			plan.setMigrationId(200L);
			plan.setSourceBucketId(10L);
			plan.setSourceEpoch(1L);
			plan.setIsMove(true);
			plan.setNewSourceEpoch(2L);
			assertTrue(sm.beginMigration(plan));
			assertFalse(sm.finalizeMigration(plan), "MIGRATING 未经 FROZEN 不得直接 finalizeMigration");
			assertTrue(sm.freezeMigration(200L));
			assertTrue(sm.finalizeMigration(plan));
		}
	}

	@Test
	public void prepareBatchDoesNotMutateFenceArgumentAndPublicRestoreLoadsTransactions(@TempDir Path home) throws Exception {
		Task.tryInitThreadPool();
		try (var dbh2 = start(home)) {
			var sm = dbh2.getStateMachine();
			apply(dbh2, 1, initServing());

			// 1. 含 eFenceCheckFloor 的 prepareBatch 不得原地篡改调用方 BPrepareBatch.Data.puts
			var floorKey = new Binary(Zeze.Transaction.LeaseFence.encodeKvFloorKey("dep-immut"));
			var floorVal = new Binary(Zeze.Transaction.LeaseFence.encodeKvFenceValue(
					Zeze.Transaction.LeaseFence.STATE_FLOOR, 5L));
			var req = new Zeze.Builtin.Dbh2.BPrepareBatch.Data("", "db", "t", 1L, 1L, null);
			req.getBatch().setTid(801L);
			req.getBatch().getPuts().put(floorKey, floorVal);
			req.getBatch().getFenceGuards().put(floorKey, AbstractDbh2.eFenceCheckFloor);
			assertEquals(0L, sm.prepareBatch(req));
			assertTrue(req.getBatch().getPuts().containsKey(floorKey),
					"prepareBatch 不得原地移除调用方 argument 中的 floorKey");
			sm.commitBatch(801L);

			// 2. public restore(backupDir) 必须自动配对加载在途事务与 Lockey 锁
			var liveKey = new Binary(new byte[]{9});
			apply(dbh2, 2, prepare(batch(802L, liveKey)));
			dbh2.getRaft().getRaftConfig().setSnapshotCommitDelayed(false);
			var snapZip = home.resolve("restore-txn.zip").toString();
			assertTrue(sm.snapshot(snapZip).success);
			var backupDir = home.resolve("extracted-backup").toString();
			Zeze.Raft.RocksRaft.Rocks.extractZipToDirectory(
					dbh2.getRaft().getLogSequence().getCommittedSnapshotFile(), backupDir);
			sm.restore(backupDir);
			assertTrue(sm.getTransactions().containsKey(802L),
					"public restore() 必须同步加载在途事务与锁，不能依赖外部补调 loadTransactions()");
			assertThrows(RuntimeException.class, () -> new Dbh2Transaction(dbh2, batch(803L, liveKey)),
					"restore() 恢复的在途事务必须持有排他锁");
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

	@Test
	public void appliedStateThrowsRetryWhenDatabaseClosingAndOpenBucketLoadsAtomically(@TempDir Path home) throws Exception {
		Task.tryInitThreadPool();
		// 1. Dbh2AppliedState 在 RocksDatabase 关闭态下必须抛出 RaftRetryException，而非返回 null 伪装“未应用”
		var dbDir = home.resolve("applied-state-db").toAbsolutePath().toString();
		var db = new RocksDatabase(dbDir, RocksDatabase.DbType.eRocksDb);
		var appliedState = new Dbh2AppliedState(db);
		var rpc = new CommitBatch();
		rpc.setCreateTime(System.currentTimeMillis());
		rpc.getUnique().setClientId("c1");
		rpc.getUnique().setRequestId(42L);
		assertNull(appliedState.getUniqueAppliedStub(rpc), "未关闭库且无记录时返回 null");
		db.close();
		assertThrows(RaftRetryException.class, () -> appliedState.getUniqueAppliedStub(rpc),
				"数据库处于关闭态时不得返回 null，必须抛出 RaftRetryException 触发重试");

		// 2. openBucket() 原子化装载事务与锁；close() 先清空 bucket 引用且 setWriteOptions 在空 bucket 下无 NPE
		var key = new Binary(new byte[]{11});
		try (var dbh2 = start(home.resolve("sm-atomic"))) {
			var sm = dbh2.getStateMachine();
			apply(dbh2, 1, initServing());
			apply(dbh2, 2, prepare(batch(901L, key)));
			sm.close();
			assertNull(sm.getBucket());
			assertTrue(sm.getTransactions().isEmpty());
			assertDoesNotThrow(() -> sm.setWriteOptions(RocksDatabase.getSyncWriteOptions()));
			sm.openBucket();
			assertNotNull(sm.getBucket());
			assertTrue(sm.getBucket().getWriteOptions().sync());
			assertTrue(sm.getTransactions().containsKey(901L),
					"openBucket() 必须原子装载在途事务与排他锁");
			assertThrows(RuntimeException.class, () -> new Dbh2Transaction(dbh2, batch(902L, key)),
					"openBucket() 装载的在途事务必须持有排他锁");
		}
	}

	@Test
	public void taskCallFuncMatchesWrappedRaftRetryExceptionInCauseChain() {
		// Raft.appendLog 携带 cause 包装的 RaftRetryException 必须翻为 Procedure.RaftRetry，不得被 getRootCause 穿透成 Procedure.Exception
		long wrappedCode = Zeze.Util.TaskSpec.ofFunc(() -> {
			throw new RaftRetryException("Inner Exception", new IllegalStateException("transient"));
		}).name("test-wrapped-raft-retry").call();
		assertEquals(Zeze.Transaction.Procedure.RaftRetry, wrappedCode);

		long nestedCode = Zeze.Util.TaskSpec.ofFunc(() -> {
			throw new RuntimeException("outer", new RaftRetryException("Interrupted", new InterruptedException()));
		}).name("test-nested-raft-retry").call();
		assertEquals(Zeze.Transaction.Procedure.RaftRetry, nestedCode);

		long canceledCode = Zeze.Util.TaskSpec.ofFunc(() -> {
			throw new RaftRetryException("canceled", new Zeze.Util.TaskCanceledException());
		}).name("test-canceled-precedence").call();
		assertEquals(Zeze.Transaction.Procedure.CancelException, canceledCode);

		long plainCode = Zeze.Util.TaskSpec.ofFunc(() -> {
			throw new IllegalStateException("plain");
		}).name("test-plain-exception").call();
		assertEquals(Zeze.Transaction.Procedure.Exception, plainCode);
	}
}
