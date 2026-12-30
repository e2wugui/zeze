package Zeze.Dbh2;

import static java.util.Objects.requireNonNull;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import harness.Fast;
import java.net.ServerSocket;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import Zeze.Builtin.Dbh2.BBucketMeta;
import Zeze.Builtin.Dbh2.BImportBatch;
import Zeze.Builtin.Dbh2.BPrepareBatch;
import Zeze.Builtin.Dbh2.Master.AbortMigration;
import Zeze.Builtin.Dbh2.Master.BeginMigration;
import Zeze.Builtin.Dbh2.Master.BMigrationPlan;
import Zeze.Builtin.Dbh2.Master.CommitMigration;
import Zeze.Builtin.Dbh2.Master.QueryMigration;
import Zeze.Config;
import Zeze.Dbh2.Master.Master;
import Zeze.Dbh2.Master.MasterAgent;
import Zeze.Dbh2.Master.MasterDatabase;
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
 * 新版 Dbh2 4 步线性在线迁移状态机测试：
 * 1) Split 与 Move 完整四步（Begin -> Snapshot -> Freeze -> DirtyKey Delta [含真实删除，零空值墓碑] -> Activate -> Finalize）；
 * 2) FROZEN 短冻结态拒绝读写（eBucketMigrating）；
 * 3) 目标桶 IMPORTING 阶段 sourceTerm 递增清空重导与旧任期围栏；
 * 4) Master 单表权威迁移提交/中止/查询/重启恢复与互斥约束。
 */
@Fast
@Timeout(90)
public class TestDbh2MigrationStateMachine {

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
		return new Binary(new byte[]{(byte)(0x40 + i)});
	}

	private static void put(Dbh2Agent agent, long bucketId, long epoch, long tid, Binary k, Binary v) throws Exception {
		var batch = new BPrepareBatch.Data("", "db", "t1", bucketId, epoch, null);
		batch.getBatch().setTid(tid);
		batch.getBatch().getPuts().put(k, v);
		var pf = agent.prepareBatch(batch);
		pf.await();
		assertEquals(0L, pf.get().getResultCode());
		assertEquals(0L, agent.commitBatch(tid).await().get().getResultCode());
	}

	private static void delete(Dbh2Agent agent, long bucketId, long epoch, long tid, Binary k) throws Exception {
		var batch = new BPrepareBatch.Data("", "db", "t1", bucketId, epoch, null);
		batch.getBatch().setTid(tid);
		batch.getBatch().getDeletes().add(k);
		var pf = agent.prepareBatch(batch);
		pf.await();
		assertEquals(0L, pf.get().getResultCode());
		assertEquals(0L, agent.commitBatch(tid).await().get().getResultCode());
	}

	@Test
	void testFourStepOnlineSplitWithDirtyDeletesAndFrozenRejection(@TempDir Path tempDir) throws Exception {
		Task.tryInitThreadPool();
		var raftSrc = buildRaftConfig(allocatePorts(3));
		var raftDst = buildRaftConfig(allocatePorts(3));
		var rocksSrc = new RocksDatabase(tempDir.resolve("src").toString());
		var rocksDst = new RocksDatabase(tempDir.resolve("dst").toString());
		var taskOneByOne = new TaskOneByOneByKey();
		var srcNodes = RaftBucketTopologySupport.startBucket(rocksSrc, raftSrc, tempDir.resolve("s"), taskOneByOne);
		var dstNodes = RaftBucketTopologySupport.startBucket(rocksDst, raftDst, tempDir.resolve("d"), taskOneByOne);
		var srcAgent = new Dbh2Agent(raftSrc);
		var dstAgent = new Dbh2Agent(raftDst);
		try {
			RaftBucketTopologySupport.awaitFreshLeader(srcNodes);
			RaftBucketTopologySupport.awaitFreshLeader(dstNodes);

			// 初始源桶 [Empty, Empty)，bucketId=1, epoch=1，写入 1..9
			RaftBucketTopologySupport.initServingBucket(srcAgent, "db", "t1", 1L, 1L);
			long tid = 1;
			for (int i = 1; i <= 9; ++i)
				put(srcAgent, 1L, 1L, tid++, key(i), val(i));

			var srcLeader = RaftBucketTopologySupport.waitLeader(srcNodes);
			var splitKey = key(5);
			var targetMeta = new BBucketMeta.Data();
			targetMeta.setBucketId(2L);
			targetMeta.setEpoch(1L);
			targetMeta.setDatabaseName("db");
			targetMeta.setTableName("t1");
			targetMeta.setRaftConfig(raftDst);
			targetMeta.setKeyFirst(splitKey);
			targetMeta.setKeyLast(Binary.Empty);

			var plan = new BMigrationPlan.Data();
			plan.setMigrationId(100L);
			plan.setSourceBucketId(1L);
			plan.setSourceEpoch(1L);
			plan.setIsMove(false);
			plan.setSplitKey(splitKey);
			plan.setTargetBucket(targetMeta);
			plan.setNewSourceEpoch(2L);

			// Step 1: 目标桶进入 IMPORTING(100)，源桶进入 MIGRATING(100)
			dstAgent.initBucket(targetMeta, 100L);
			srcLeader.getRaft().appendLog(new LogBeginMigration(plan));
			assertEquals(Bucket.State.MIGRATING, requireNonNull(srcLeader.getStateMachine().getBucket()).getState());

			// Step 2: 基线快照导入 [5..9]（使用 sourceTerm=1）
			var snapImport = new BImportBatch.Data();
			snapImport.setMigrationId(100L);
			snapImport.setSourceTerm(1L);
			for (int i = 5; i <= 9; ++i)
				snapImport.getPuts().put(key(i), val(i));
			dstAgent.importBatch(snapImport);

			// 模拟迁移窗口并发变更：更新 key(6) -> val(66)，物理删除 key(7)，新增 key(10)，写入左半区 key(2)
			put(srcAgent, 1L, 1L, tid++, key(6), val(66));
			delete(srcAgent, 1L, 1L, tid++, key(7));
			put(srcAgent, 1L, 1L, tid++, key(10), val(10));
			put(srcAgent, 1L, 1L, tid++, key(2), val(22));

			// 模拟源桶换主（sourceTerm 升至 2）：目标桶遇到更高 sourceTerm 必须清空重导！
			var retryImport = new BImportBatch.Data();
			retryImport.setMigrationId(100L);
			retryImport.setSourceTerm(2L);
			retryImport.getPuts().put(key(5), val(5));
			retryImport.getPuts().put(key(6), val(6)); // 旧值，稍后被增量覆盖
			retryImport.getPuts().put(key(7), val(7)); // 待被增量删除
			retryImport.getPuts().put(key(8), val(8));
			retryImport.getPuts().put(key(9), val(9));
			dstAgent.importBatch(retryImport);

			// Step 3: 源桶短冻结 FROZEN — 拒绝一切读写返回 eBucketMigrating
			srcLeader.getRaft().appendLog(new LogFreezeMigration(100L));
			assertEquals(Bucket.State.FROZEN, srcLeader.getStateMachine().getBucket().getState());
			assertEquals(Dbh2Agent.GetStatus.MIGRATING, srcAgent.get("db", "t1", key(1), 1L, 1L).status());
			assertEquals(AbstractDbh2.eBucketMigrating,
					IModule.getErrorCode(srcAgent.walk(Binary.Empty, 10, false, null, 1L, 1L).getResultCode()));
			var frozenWrite = new BPrepareBatch.Data("", "db", "t1", 1L, 1L, null);
			frozenWrite.getBatch().setTid(tid++);
			frozenWrite.getBatch().getPuts().put(key(1), val(99));
			var fwf = srcAgent.prepareBatch(frozenWrite);
			fwf.await();
			assertEquals(AbstractDbh2.eBucketMigrating, IModule.getErrorCode(fwf.get().getResultCode()));

			// 收集脏键集合并向目标桶回放最新状态（存在 -> Put，不存在 -> Delete；无任何空值墓碑！）
			var dirtyKeys = new HashSet<Binary>();
			var srcBucket = srcLeader.getStateMachine().getBucket();
			try (var it = srcBucket.getMeta().iterator()) {
				it.seek(new byte[]{Bucket.DIRTY_KEY_PREFIX});
				for (; it.isValid(); it.next()) {
					var dk = Bucket.decodeDirtyKey(it.key());
					if (dk == null)
						break;
					dirtyKeys.add(dk);
				}
			}
			assertTrue(dirtyKeys.contains(key(6)));
			assertTrue(dirtyKeys.contains(key(7)));
			assertTrue(dirtyKeys.contains(key(10)));
			assertFalse(dirtyKeys.contains(key(2)), "左半区键不得进入分裂脏键集");

			var delta = new BImportBatch.Data();
			delta.setMigrationId(100L);
			delta.setSourceTerm(2L);
			for (var dk : dirtyKeys) {
				var latest = srcBucket.get(dk);
				if (latest != null)
					delta.getPuts().put(dk, latest);
				else
					delta.getDeletes().add(dk);
			}
			dstAgent.importBatch(delta);

			// Step 4: 激活目标桶 + 源桶收尾
			dstAgent.activateBucket(100L, 2L, targetMeta);
			srcLeader.getRaft().appendLog(new LogFinalizeMigration(plan));

			// 断言最终一致性：
			// 源桶 epoch=2，[Empty, key(5))，[5..10] 已删除，左半区保留（含并发写入的 key(2)=val(22)）
			assertEquals(Bucket.State.SERVING, srcBucket.getState());
			assertEquals(2L, requireNonNull(srcBucket.getBucketMeta()).getEpoch());
			assertEquals(splitKey, srcBucket.getBucketMeta().getKeyLast());
			assertEquals(Dbh2Agent.GetStatus.EPOCH_MISMATCH, srcAgent.get("db", "t1", key(1), 1L, 1L).status());
			var srcKey2 = srcAgent.get("db", "t1", key(2), 1L, 2L);
			assertEquals(Dbh2Agent.GetStatus.OK, srcKey2.status());
			assertEquals(val(22), new Binary(requireNonNull(srcKey2.value())));
			assertNull(srcBucket.get(key(5)));
			assertNull(srcBucket.get(key(10)));

			// 目标桶 SERVING，[key(5), Empty)，key(6)=val(66)，key(7) 真实不存在（null，不是空值墓碑！），key(10)=val(10)
			assertEquals(val(5), new Binary(requireNonNull(dstAgent.get("db", "t1", key(5), 2L, 1L).value())));
			assertEquals(val(66), new Binary(requireNonNull(dstAgent.get("db", "t1", key(6), 2L, 1L).value())));
			var dstKey7 = dstAgent.get("db", "t1", key(7), 2L, 1L);
			assertEquals(Dbh2Agent.GetStatus.OK, dstKey7.status());
			assertNull(dstKey7.value(), "被删除的键必须物理删除为 null");
			assertEquals(val(8), new Binary(requireNonNull(dstAgent.get("db", "t1", key(8), 2L, 1L).value())));
			assertEquals(val(10), new Binary(requireNonNull(dstAgent.get("db", "t1", key(10), 2L, 1L).value())));
		} finally {
			RaftBucketTopologySupport.stopBucket(srcNodes, srcAgent, rocksSrc);
			RaftBucketTopologySupport.stopBucket(dstNodes, dstAgent, rocksDst);
		}
	}

	@Test
	void testMasterMigrationCommitAbortQueryAndRestartRecovery(@TempDir Path tempDir) throws Exception {
		var home = tempDir.resolve("master-mig").toString();
		// 构造一个已落盘的单桶表，验证 Master 迁移状态机（Commit / Abort / Query / 重启持久化）
		var initialPlan = new BMigrationPlan.Data();
		initialPlan.setMigrationId(500L);
		initialPlan.setSourceBucketId(1L);
		initialPlan.setSourceEpoch(1L);
		initialPlan.setIsMove(false);
		initialPlan.setSplitKey(key(5));
		initialPlan.setNewSourceEpoch(2L);
		var target = new BBucketMeta.Data();
		target.setBucketId(2L);
		target.setEpoch(1L);
		target.setDatabaseName("db1");
		target.setTableName("t1");
		target.setKeyFirst(key(5));
		target.setKeyLast(Binary.Empty);
		target.setRaftConfig("<raft/>");
		initialPlan.setTargetBucket(target);

		var src = new BBucketMeta.Data();
		src.setBucketId(1L);
		src.setEpoch(1L);
		src.setDatabaseName("db1");
		src.setTableName("t1");
		src.setKeyFirst(Binary.Empty);
		src.setKeyLast(Binary.Empty);
		src.setRaftConfig("<raft-src/>");

		var master = new Master(home, new Config());
		try {
			var db = new MasterDatabase(master, "db1");
			try {
				var table = new MasterTable.Data();
				table.getBuckets().put(Binary.Empty, src);
				// 通过反射写入初始表并持久化到 RocksDB，再登记一个活跃迁移
				var saveMethod = MasterDatabase.class.getDeclaredMethod("saveTableRocks", String.class, MasterTable.Data.class);
				saveMethod.setAccessible(true);
				var activeField = MasterTable.Data.class.getDeclaredField("activeMigrations");
				activeField.setAccessible(true);
				@SuppressWarnings("unchecked")
				var activeMap = (HashMap<Long, MasterTable.ActiveMigration>)activeField.get(table);
				activeMap.put(1L, new MasterTable.ActiveMigration(initialPlan, System.currentTimeMillis()));
				db.getTables().put("t1", table);
				saveMethod.invoke(db, "t1", table);

				// 1. QueryMigration -> eMigrationInProgress
				var q1 = new QueryMigration();
				q1.Argument.setDatabaseName("db1");
				q1.Argument.setTableName("t1");
				q1.Argument.setSourceBucketId(1L);
				q1.Argument.setSourceEpoch(1L);
				q1.Argument.setMigrationId(500L);
				assertEquals(0L, db.queryMigration(q1));
				assertEquals(Master.eMigrationInProgress, q1.Result.getStatus());

				// 2. 同源桶同 epoch 重发 BeginMigration -> 幂等返回现有活跃计划 500（不新建孤儿目标桶）；错误 epoch -> eEpochMismatch
				var dupBegin = new BeginMigration();
				dupBegin.Argument.setDatabaseName("db1");
				dupBegin.Argument.setTableName("t1");
				dupBegin.Argument.setSourceBucketId(1L);
				dupBegin.Argument.setSourceEpoch(1L);
				dupBegin.Argument.setSplitKey(key(3));
				assertEquals(0L, db.beginMigration(dupBegin));
				assertEquals(500L, dupBegin.Result.getMigrationId());

				var badEpochBegin = new BeginMigration();
				badEpochBegin.Argument.setDatabaseName("db1");
				badEpochBegin.Argument.setTableName("t1");
				badEpochBegin.Argument.setSourceBucketId(1L);
				badEpochBegin.Argument.setSourceEpoch(99L);
				badEpochBegin.Argument.setSplitKey(key(3));
				assertEquals(master.errorCode(Master.eEpochMismatch), db.beginMigration(badEpochBegin));

				// 3. CommitMigration -> 原子切路由：源桶收窄 epoch=2 + 新桶 [key(5), Empty) 入主表
				var commitReq = new CommitMigration();
				commitReq.Argument.setDatabaseName("db1");
				commitReq.Argument.setTableName("t1");
				commitReq.Argument.setSourceBucketId(1L);
				commitReq.Argument.setSourceEpoch(1L);
				commitReq.Argument.setMigrationId(500L);
				assertEquals(0L, db.commitMigration(commitReq));
				assertEquals(Master.eMigrationCommitted, commitReq.Result.getStatus());
				assertEquals(2, table.getBuckets().size());
				assertEquals(2L, requireNonNull(table.getBuckets().get(Binary.Empty)).getEpoch());
				assertEquals(key(5), requireNonNull(table.getBuckets().get(Binary.Empty)).getKeyLast());
				assertEquals(2L, requireNonNull(table.getBuckets().get(key(5))).getBucketId());

				// 4. 幂等重放 CommitMigration 与 QueryMigration -> eMigrationCommitted（基于权威主表 epoch 前进判定，无有界淘汰）
				var commitReplay = new CommitMigration();
				commitReplay.Argument = commitReq.Argument;
				assertEquals(0L, db.commitMigration(commitReplay));
				assertEquals(Master.eMigrationCommitted, commitReplay.Result.getStatus());

				var q2 = new QueryMigration();
				q2.Argument = q1.Argument;
				assertEquals(0L, db.queryMigration(q2));
				assertEquals(Master.eMigrationCommitted, q2.Result.getStatus());

				// 5. 当前 epoch(2) 下未知 migrationId 查询 -> eMigrationAborted（供崩溃源桶安全中止）
				var qUnknown = new QueryMigration();
				qUnknown.Argument.setDatabaseName("db1");
				qUnknown.Argument.setTableName("t1");
				qUnknown.Argument.setSourceBucketId(1L);
				qUnknown.Argument.setSourceEpoch(2L);
				qUnknown.Argument.setMigrationId(999L);
				assertEquals(0L, db.queryMigration(qUnknown));
				assertEquals(Master.eMigrationAborted, qUnknown.Result.getStatus());

				// 5b. 同 (sourceBucketId=1, sourceEpoch=1) 下未被提交的另一 migrationId=499 及未知 sourceBucketId=9999 均返回 eMigrationAborted
				var qAbortedSameEpoch = new QueryMigration();
				qAbortedSameEpoch.Argument.setDatabaseName("db1");
				qAbortedSameEpoch.Argument.setTableName("t1");
				qAbortedSameEpoch.Argument.setSourceBucketId(1L);
				qAbortedSameEpoch.Argument.setSourceEpoch(1L);
				qAbortedSameEpoch.Argument.setMigrationId(499L);
				assertEquals(0L, db.queryMigration(qAbortedSameEpoch));
				assertEquals(Master.eMigrationAborted, qAbortedSameEpoch.Result.getStatus(),
						"同 (sourceBucketId, sourceEpoch) 中止后由其他 migrationId 提交时，旧 migrationId 必须返回 eMigrationAborted");

				var qUnknownBucket = new QueryMigration();
				qUnknownBucket.Argument.setDatabaseName("db1");
				qUnknownBucket.Argument.setTableName("t1");
				qUnknownBucket.Argument.setSourceBucketId(9999L);
				qUnknownBucket.Argument.setSourceEpoch(1L);
				qUnknownBucket.Argument.setMigrationId(500L);
				assertEquals(0L, db.queryMigration(qUnknownBucket));
				assertEquals(Master.eMigrationAborted, qUnknownBucket.Result.getStatus(),
						"未知 sourceBucketId 不得误判为 eMigrationCommitted");

				// 6. AbortMigration 测试（登记新迁移 501 后中止）
				var plan501 = initialPlan.copy();
				plan501.setMigrationId(501L);
				plan501.setSourceEpoch(2L);
				plan501.setNewSourceEpoch(3L);
				activeMap.put(1L, new MasterTable.ActiveMigration(plan501, System.currentTimeMillis()));
				saveMethod.invoke(db, "t1", table);

				var abortReq = new AbortMigration();
				abortReq.Argument.setDatabaseName("db1");
				abortReq.Argument.setTableName("t1");
				abortReq.Argument.setSourceBucketId(1L);
				abortReq.Argument.setSourceEpoch(2L);
				abortReq.Argument.setMigrationId(501L);
				assertEquals(0L, db.abortMigration(abortReq));
				assertTrue(activeMap.isEmpty());

				// 7. 模拟超过 300 次后续迁移（验证彻底移除 256 上限后仍准确返回 eMigrationCommitted）以及 Move 源桶移出主表
				for (int round = 0; round < 300; ++round) {
					long curEpoch = requireNonNull(table.getBuckets().get(Binary.Empty)).getEpoch();
					var nextSplit = new BMigrationPlan.Data();
					nextSplit.setMigrationId(600L + round);
					nextSplit.setSourceBucketId(1L);
					nextSplit.setSourceEpoch(curEpoch);
					nextSplit.setIsMove(false);
					nextSplit.setSplitKey(key(5));
					nextSplit.setNewSourceEpoch(curEpoch + 1);
					var t = target.copy();
					t.setBucketId(1000L + round);
					nextSplit.setTargetBucket(t);
					activeMap.put(1L, new MasterTable.ActiveMigration(nextSplit, System.currentTimeMillis()));
					var cr = new CommitMigration();
					cr.Argument.setDatabaseName("db1");
					cr.Argument.setTableName("t1");
					cr.Argument.setSourceBucketId(1L);
					cr.Argument.setSourceEpoch(curEpoch);
					cr.Argument.setMigrationId(600L + round);
					assertEquals(0L, db.commitMigration(cr));
					assertEquals(Master.eMigrationCommitted, cr.Result.getStatus());
				}
				// 300 次提交后，最早的 migrationId=500 (sourceEpoch=1) 依然准确返回 eMigrationCommitted
				var qOldAfter300 = new QueryMigration();
				qOldAfter300.Argument.setDatabaseName("db1");
				qOldAfter300.Argument.setTableName("t1");
				qOldAfter300.Argument.setSourceBucketId(1L);
				qOldAfter300.Argument.setSourceEpoch(1L);
				qOldAfter300.Argument.setMigrationId(500L);
				assertEquals(0L, db.queryMigration(qOldAfter300));
				assertEquals(Master.eMigrationCommitted, qOldAfter300.Result.getStatus());

				// 8. Move 迁移提交后源桶移出主表，重放 QueryMigration 返回 eMigrationCommitted
				var moveTarget = new BBucketMeta.Data();
				moveTarget.setBucketId(2000L);
				moveTarget.setEpoch(1L);
				moveTarget.setDatabaseName("db1");
				moveTarget.setTableName("t1");
				moveTarget.setKeyFirst(key(5));
				moveTarget.setKeyLast(Binary.Empty);
				moveTarget.setRaftConfig("<raft-moved/>");
				var movePlan = new BMigrationPlan.Data();
				movePlan.setMigrationId(2000L);
				movePlan.setSourceBucketId(1299L);
				movePlan.setSourceEpoch(1L);
				movePlan.setIsMove(true);
				movePlan.setTargetBucket(moveTarget);
				activeMap.put(1299L, new MasterTable.ActiveMigration(movePlan, System.currentTimeMillis()));
				var moveCommit = new CommitMigration();
				moveCommit.Argument.setDatabaseName("db1");
				moveCommit.Argument.setTableName("t1");
				moveCommit.Argument.setSourceBucketId(1299L);
				moveCommit.Argument.setSourceEpoch(1L);
				moveCommit.Argument.setMigrationId(2000L);
				assertEquals(0L, db.commitMigration(moveCommit));
				assertEquals(Master.eMigrationCommitted, moveCommit.Result.getStatus());
				var qMove = new QueryMigration();
				qMove.Argument.setDatabaseName("db1");
				qMove.Argument.setTableName("t1");
				qMove.Argument.setSourceBucketId(1299L);
				qMove.Argument.setSourceEpoch(1L);
				qMove.Argument.setMigrationId(2000L);
				assertEquals(0L, db.queryMigration(qMove));
				assertEquals(Master.eMigrationCommitted, qMove.Result.getStatus());

				// 9. 登记一个“历史 createTimeMs 极老”的在途迁移，模拟 Master 长时间停机后重启：重启必须赋予宽限期，不立即超时误杀
				var restartPlan = initialPlan.copy();
				restartPlan.setMigrationId(3000L);
				restartPlan.setSourceBucketId(1L);
				restartPlan.setSourceEpoch(requireNonNull(table.getBuckets().get(Binary.Empty)).getEpoch());
				restartPlan.setNewSourceEpoch(restartPlan.getSourceEpoch() + 1);
				activeMap.put(1L, new MasterTable.ActiveMigration(restartPlan, 1L)); // 1970 年时间戳
				saveMethod.invoke(db, "t1", table);
			} finally {
				db.close();
			}
		} finally {
			master.close();
		}

		// 10. 重启 Master 后验证自动加载 db1，权威主表拓扑与重启宽限期完整生效
		var restarted = new Master(home, new Config());
		try {
			var dbsField = Master.class.getDeclaredField("databases");
			dbsField.setAccessible(true);
			@SuppressWarnings("unchecked")
			var dbs = (java.util.concurrent.ConcurrentHashMap<String, MasterDatabase>)dbsField.get(restarted);
			var db = requireNonNull(dbs.get("db1"), "Master 重启必须自动扫描恢复 db1");
			var table = requireNonNull(db.getTable("t1"));
			assertEquals(2, table.getBuckets().size());
			assertEquals(302L, requireNonNull(table.getBuckets().get(Binary.Empty)).getEpoch());
			assertEquals(0, db.abortStaleMigrations(), "Master 重启后应对恢复的在途迁移赋予完整宽限期，不得立即误杀");
			var qAfterRestart = new QueryMigration();
			qAfterRestart.Argument.setDatabaseName("db1");
			qAfterRestart.Argument.setTableName("t1");
			qAfterRestart.Argument.setSourceBucketId(1L);
			qAfterRestart.Argument.setSourceEpoch(1L);
			qAfterRestart.Argument.setMigrationId(500L);
			assertEquals(0L, db.queryMigration(qAfterRestart));
			assertEquals(Master.eMigrationCommitted, qAfterRestart.Result.getStatus());
		} finally {
			restarted.close();
		}
	}

	@Test
	void testFrozenResumeFullSnapshotAttemptFencingChunkingAndMiddleKey(@TempDir Path tempDir) throws Exception {
		Task.tryInitThreadPool();
		var raftSrc = buildRaftConfig(allocatePorts(3));
		var raftDst = buildRaftConfig(allocatePorts(3));
		var rocksSrc = new RocksDatabase(tempDir.resolve("src2").toString());
		var rocksDst = new RocksDatabase(tempDir.resolve("dst2").toString());
		var taskOneByOne = new TaskOneByOneByKey();
		var srcNodes = RaftBucketTopologySupport.startBucket(rocksSrc, raftSrc, tempDir.resolve("s2"), taskOneByOne);
		var dstNodes = RaftBucketTopologySupport.startBucket(rocksDst, raftDst, tempDir.resolve("d2"), taskOneByOne);
		var srcAgent = new Dbh2Agent(raftSrc);
		var dstAgent = new Dbh2Agent(raftDst);
		try {
			RaftBucketTopologySupport.awaitFreshLeader(srcNodes);
			RaftBucketTopologySupport.awaitFreshLeader(dstNodes);

			// 1. 源桶写入 6 条含大 value（单条 1.6MB，总计 > 4MB 触发按字节自动分片）
			RaftBucketTopologySupport.initServingBucket(srcAgent, "db", "t1", 11L, 1L);
			var bigPayload = new byte[1_600_000];
			java.util.Arrays.fill(bigPayload, (byte)0x33);
			var bigVal = new Binary(bigPayload);
			long tid = 1;
			for (int i = 1; i <= 6; ++i)
				put(srcAgent, 11L, 1L, tid++, key(i), bigVal);

			var srcLeader = RaftBucketTopologySupport.waitLeader(srcNodes);
			var srcBucket = requireNonNull(srcLeader.getStateMachine().getBucket());
			var srcMeta = requireNonNull(srcBucket.getBucketMeta());

			// 2. findMiddleKey 即使在 estimate-num-keys 尚未精确更新的小桶上也能返回严格 > keyFirst 的合法中位键
			var mid = Dbh2.findMiddleKey(srcBucket, srcMeta);
			assertNotNull(mid, "findMiddleKey 必须退化精确扫描找到合法分裂键");
			assertTrue(mid.compareTo(srcMeta.getKeyFirst()) > 0);

			// 3. 编码围栏令牌：同任期重试严格递增，更高任期严格压制旧任期
			long term = srcLeader.getRaft().getLogSequence().getTerm();
			long tokenAttempt1 = Dbh2.encodeImportFenceToken(term, 1L);
			long tokenAttempt2 = Dbh2.encodeImportFenceToken(term, 2L);
			long tokenNextTerm = Dbh2.encodeImportFenceToken(term + 1, 1L);
			assertTrue(tokenAttempt2 > tokenAttempt1);
			assertTrue(tokenNextTerm > tokenAttempt2);

			var targetMeta = new BBucketMeta.Data();
			targetMeta.setBucketId(12L);
			targetMeta.setEpoch(1L);
			targetMeta.setDatabaseName("db");
			targetMeta.setTableName("t1");
			targetMeta.setRaftConfig(raftDst);
			targetMeta.setKeyFirst(mid);
			targetMeta.setKeyLast(Binary.Empty);

			var plan = new BMigrationPlan.Data();
			plan.setMigrationId(700L);
			plan.setSourceBucketId(11L);
			plan.setSourceEpoch(1L);
			plan.setIsMove(false);
			plan.setSplitKey(mid);
			plan.setTargetBucket(targetMeta);
			plan.setNewSourceEpoch(2L);

			dstAgent.initBucket(targetMeta, 700L);
			srcLeader.getRaft().appendLog(new LogBeginMigration(plan));

			// 4. 先用 attempt1 往目标桶写入半截错误残留键 key(99)，模拟中断
			var partial = new BImportBatch.Data();
			partial.setMigrationId(700L);
			partial.setSourceTerm(tokenAttempt1);
			partial.getPuts().put(key(99), val(99));
			dstAgent.importBatch(partial);

			// 5. 源桶进入 FROZEN 后使用更高 attempt2 令牌执行全量快照重导（模拟 FROZEN 换主/重试恢复）：
			//    目标桶清空半截残留 key(99)，并按 4MB 字节上限分片完整导入源桶 [mid, +inf)
			srcLeader.getRaft().appendLog(new LogFreezeMigration(700L));
			srcLeader.streamSnapshotToTarget(srcBucket, dstAgent,
					srcLeader.new MigrationProgress(plan, term, tokenAttempt2, null));

			// 同任期迟到的 attempt1 批次必须被 ImportFencedException 拦截
			var delayedAttempt1 = new BImportBatch.Data();
			delayedAttempt1.setMigrationId(700L);
			delayedAttempt1.setSourceTerm(tokenAttempt1);
			delayedAttempt1.getPuts().put(key(99), val(99));
			assertThrows(Dbh2Agent.ImportFencedException.class, () -> dstAgent.importBatch(delayedAttempt1));

			// 激活上线并校验：残留 key(99) 已清除，大 value 键全部完整可读
			dstAgent.activateBucket(700L, tokenAttempt2, targetMeta);
			assertNull(dstAgent.get("db", "t1", key(99), 12L, 1L).value(), "高令牌重导必须清空半截残留");
			var gotMid = dstAgent.get("db", "t1", mid, 12L, 1L);
			assertEquals(Dbh2Agent.GetStatus.OK, gotMid.status());
			assertEquals(bigVal, new Binary(requireNonNull(gotMid.value())));

			// 目标桶已 SERVING 后再次 importBatch 抛出 ImportFencedException，而幂等 activateBucket 返回成功（供崩溃直通 Master 提交）
			assertThrows(Dbh2Agent.ImportFencedException.class,
					() -> srcLeader.streamSnapshotToTarget(srcBucket, dstAgent,
							srcLeader.new MigrationProgress(plan, term, tokenNextTerm, null)));
			assertDoesNotThrow(() -> dstAgent.activateBucket(700L, tokenNextTerm, targetMeta));

			// 6. 验证 encodeImportFenceToken 严格防进位碰撞与溢出，及 nextImportFenceToken 按 term 归零递增
			assertThrows(IllegalStateException.class,
					() -> Dbh2.encodeImportFenceToken(1L, Dbh2.MAX_IMPORT_ATTEMPT_IN_TERM + 1));
			assertThrows(IllegalStateException.class,
					() -> Dbh2.encodeImportFenceToken(Dbh2.MAX_IMPORT_FENCE_TERM + 1, 1L));
			assertThrows(IllegalStateException.class, () -> Dbh2.encodeImportFenceToken(0L, 1L));
			long t1a1 = srcLeader.nextImportFenceToken(10L);
			long t1a2 = srcLeader.nextImportFenceToken(10L);
			long t2a1 = srcLeader.nextImportFenceToken(11L);
			assertEquals(Dbh2.encodeImportFenceToken(10L, 1L), t1a1);
			assertEquals(Dbh2.encodeImportFenceToken(10L, 2L), t1a2);
			assertEquals(Dbh2.encodeImportFenceToken(11L, 1L), t2a1);

			// 7. 验证 isLeaderReady() 在就绪 Leader 上为 true，在非 Leader 节点上为 false
			assertTrue(srcLeader.getRaft().isLeaderReady());
			for (var node : srcNodes) {
				if (node != srcLeader)
					assertFalse(node.getRaft().isLeaderReady());
			}
			// 8. 验证空区间在错误 term 上调用 streamSnapshotToTarget 必须前置拦截，不得发送空批
			var emptyPlan = plan.copy();
			emptyPlan.setSplitKey(key(120));
			emptyPlan.getTargetBucket().setKeyFirst(key(120));
			assertThrows(IllegalStateException.class,
					() -> srcLeader.streamSnapshotToTarget(srcBucket, dstAgent,
							srcLeader.new MigrationProgress(emptyPlan, term + 99, tokenNextTerm, null)),
					"空迁移区间在非当前任期必须前置拒绝，不得跳过校验发空批");
		} finally {
			RaftBucketTopologySupport.stopBucket(srcNodes, srcAgent, rocksSrc);
			RaftBucketTopologySupport.stopBucket(dstNodes, dstAgent, rocksDst);
		}
	}

	@Test
	void testMigrationStreamsCloseIteratorsBeforeRpcAndReadHandlersRetryWhenClosing(@TempDir Path tempDir) throws Exception {
		Task.tryInitThreadPool();
		var raftSrc = buildRaftConfig(allocatePorts(3));
		var rocksSrc = new RocksDatabase(tempDir.resolve("src-iter").toString());
		var taskOneByOne = new TaskOneByOneByKey();
		var srcNodes = RaftBucketTopologySupport.startBucket(rocksSrc, raftSrc, tempDir.resolve("si"), taskOneByOne);
		var srcAgent = new Dbh2Agent(raftSrc);
		try {
			RaftBucketTopologySupport.awaitFreshLeader(srcNodes);
			RaftBucketTopologySupport.initServingBucket(srcAgent, "db", "t1", 21L, 1L);

			// 写入空键与 5 个普通键，调小 splitPutCount=2 强制触发多批游标分页
			long tid = 1;
			put(srcAgent, 21L, 1L, tid++, Binary.Empty, val(0));
			for (int i = 1; i <= 5; ++i)
				put(srcAgent, 21L, 1L, tid++, key(i), val(i));

			var srcLeader = RaftBucketTopologySupport.waitLeader(srcNodes);
			var splitPutCountField = Dbh2Config.class.getDeclaredField("splitPutCount");
			splitPutCountField.setAccessible(true);
			splitPutCountField.setInt(srcLeader.getDbh2Config(), 2);
			var srcBucket = requireNonNull(srcLeader.getStateMachine().getBucket());

			var openIteratorsField = RocksDatabase.class.getDeclaredField("openIterators");
			openIteratorsField.setAccessible(true);
			var openIterators = (java.util.Set<?>)openIteratorsField.get(srcBucket.getDb());

			var receivedPuts = new HashMap<Binary, Binary>();
			var receivedDeletes = new HashSet<Binary>();
			var chunkCount = new int[1];
			var recordingAgent = new Dbh2Agent(raftSrc) {
				@Override
				public void importBatch(BImportBatch.Data arg) {
					assertTrue(openIterators.isEmpty(),
							"调用 importBatch 网络 RPC 期间绝不得持有任何未关闭的 RocksIterator");
					chunkCount[0]++;
					receivedPuts.putAll(arg.getPuts());
					receivedDeletes.addAll(arg.getDeletes());
				}
			};
			try {
				var targetMeta = new BBucketMeta.Data();
				targetMeta.setBucketId(22L);
				targetMeta.setEpoch(1L);
				targetMeta.setDatabaseName("db");
				targetMeta.setTableName("t1");
				targetMeta.setKeyFirst(Binary.Empty);
				targetMeta.setKeyLast(Binary.Empty);
				var plan = new BMigrationPlan.Data();
				plan.setMigrationId(800L);
				plan.setSourceBucketId(21L);
				plan.setSourceEpoch(1L);
				plan.setIsMove(true);
				plan.setTargetBucket(targetMeta);
				plan.setNewSourceEpoch(2L);

				long term = srcLeader.getRaft().getLogSequence().getTerm();
				long token = Dbh2.encodeImportFenceToken(term, 1L);
				var master = mock(MasterAgent.class);
				when(master.reportMigrationProgress(plan, token, 3)).thenThrow(new IllegalStateException("offline"));
				var progress = srcLeader.new MigrationProgress(plan, term, token, master);
				srcLeader.streamSnapshotToTarget(srcBucket, recordingAgent, progress);
				verify(master).reportMigrationProgress(plan, token, 3);
				verifyNoMoreInteractions(master);
				assertEquals(3, chunkCount[0], "6 条记录按 batchSize=2 应恰好分页为 3 批");
				assertEquals(6, receivedPuts.size());
				assertEquals(val(0), receivedPuts.get(Binary.Empty));
				for (int i = 1; i <= 5; ++i)
					assertEquals(val(i), receivedPuts.get(key(i)));

				// 进入 MIGRATING，制造多批脏键变更（含空键更新与普通键删除）再验证 streamDirtyDeltaToTarget 分页与 0 活跃迭代器
				srcLeader.getRaft().appendLog(new LogBeginMigration(plan));
				put(srcAgent, 21L, 1L, tid++, Binary.Empty, val(99));
				delete(srcAgent, 21L, 1L, tid++, key(2));
				put(srcAgent, 21L, 1L, tid++, key(4), val(44));
				delete(srcAgent, 21L, 1L, tid++, key(5));

				receivedPuts.clear();
				receivedDeletes.clear();
				chunkCount[0] = 0;
				srcLeader.streamDirtyDeltaToTarget(srcBucket, recordingAgent, progress);
				// 即使首次上报失败，后续批次仍然限频；强制刷新时应包含全部已确认的增量。
				verifyNoMoreInteractions(master);
				var result = new Zeze.Builtin.Dbh2.Master.BMigrationStatus.Data();
				result.setStatus(Master.eMigrationInProgress);
				when(master.reportMigrationProgress(plan, token, 5)).thenReturn(result);
				progress.report(true);
				progress.report(true);
				verify(master).reportMigrationProgress(plan, token, 5);
				verifyNoMoreInteractions(master);
				assertEquals(2, chunkCount[0], "4 个脏键按 batchSize=2 应恰好分页为 2 批");
				assertEquals(val(99), receivedPuts.get(Binary.Empty));
				assertEquals(val(44), receivedPuts.get(key(4)));
				assertTrue(receivedDeletes.contains(key(2)));
				assertTrue(receivedDeletes.contains(key(5)));
			} finally {
				recordingAgent.close();
			}

			// 模拟并发关库（仅关闭底层 RocksDatabase 置 closing=true，而 stateMachine.bucket 引用尚未清空的竞态窗口）
			srcBucket.getDb().close();
			var getReq = new Zeze.Builtin.Dbh2.Get();
			getReq.Argument.setDatabase("db");
			getReq.Argument.setTable("t1");
			getReq.Argument.setKey(key(1));
			getReq.Argument.setExpectedBucketId(21L);
			getReq.Argument.setExpectedEpoch(1L);
			assertEquals(Zeze.Transaction.Procedure.RaftRetry, srcLeader.ProcessGetRequest(getReq),
					"关库窗口下 ProcessGetRequest 必须返回 RaftRetry 而非抛出 IllegalStateException");

			var walkReq = new Zeze.Builtin.Dbh2.Walk();
			walkReq.Argument.setExpectedBucketId(21L);
			walkReq.Argument.setExpectedEpoch(1L);
			walkReq.Argument.setProposeLimit(10);
			assertEquals(Zeze.Transaction.Procedure.RaftRetry, srcLeader.ProcessWalkRequest(walkReq),
					"关库窗口下 ProcessWalkRequest 必须返回 RaftRetry");

			var walkKeyReq = new Zeze.Builtin.Dbh2.WalkKey();
			walkKeyReq.Argument.setExpectedBucketId(21L);
			walkKeyReq.Argument.setExpectedEpoch(1L);
			walkKeyReq.Argument.setProposeLimit(10);
			assertEquals(Zeze.Transaction.Procedure.RaftRetry, srcLeader.ProcessWalkKeyRequest(walkKeyReq),
					"关库窗口下 ProcessWalkKeyRequest 必须返回 RaftRetry");

			// 验证迁移后置描述符硬断言不依赖 transient Log.applyResultCode
			var planCheck = new BMigrationPlan.Data();
			planCheck.setMigrationId(901L);
			planCheck.setSourceBucketId(21L);
			planCheck.setSourceEpoch(1L);
			planCheck.setNewSourceEpoch(2L);
			planCheck.setIsMove(false);
			var metaV1 = new BBucketMeta.Data();
			metaV1.setBucketId(21L);
			metaV1.setEpoch(1L);
			var metaV2 = metaV1.copy();
			metaV2.setEpoch(2L);
			assertTrue(Dbh2.isMigratingPlan(new Bucket.Descriptor(Bucket.State.MIGRATING, metaV1, 0L, 0L, planCheck), 901L));
			assertFalse(Dbh2.isMigratingPlan(new Bucket.Descriptor(Bucket.State.SERVING, metaV1, 0L, 0L, null), 901L));
			assertFalse(Dbh2.isMigratingPlan(new Bucket.Descriptor(Bucket.State.MIGRATING, metaV1, 0L, 0L, planCheck), 999L));
			assertTrue(Dbh2.isFrozenPlan(new Bucket.Descriptor(Bucket.State.FROZEN, metaV1, 0L, 0L, planCheck), 901L));
			assertFalse(Dbh2.isFrozenPlan(new Bucket.Descriptor(Bucket.State.MIGRATING, metaV1, 0L, 0L, planCheck), 901L));
			assertTrue(Dbh2.isFinalizedPlan(new Bucket.Descriptor(Bucket.State.SERVING, metaV2, 0L, 0L, null), planCheck));
			assertFalse(Dbh2.isFinalizedPlan(new Bucket.Descriptor(Bucket.State.SERVING, metaV1, 0L, 0L, null), planCheck));
			planCheck.setIsMove(true);
			assertTrue(Dbh2.isFinalizedPlan(new Bucket.Descriptor(Bucket.State.DEAD, metaV1, 0L, 0L, null), planCheck));
			assertFalse(Dbh2.isFinalizedPlan(new Bucket.Descriptor(Bucket.State.FROZEN, metaV1, 0L, 0L, planCheck), planCheck));
		} finally {
			RaftBucketTopologySupport.stopBucket(srcNodes, srcAgent, rocksSrc);
		}
	}
}
