package Zeze.Dbh2;

import java.net.ServerSocket;
import java.nio.file.Path;
import java.util.ArrayList;
import Zeze.Builtin.Dbh2.BBucketMeta;
import Zeze.Builtin.Dbh2.BPrepareBatch;
import Zeze.Net.Binary;
import Zeze.Serialize.ByteBuffer;
import Zeze.Transaction.LeaseFence;
import Zeze.Util.RocksDatabase;
import Zeze.Util.Task;
import Zeze.Util.TaskOneByOneByKey;
import harness.Fast;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/**
 * Dbh2 桶级范式 D 租约栅栏（_ZezeLeaseFence_）原子前提校验测试：
 * <ul>
 *     <li>{@code eFenceActivateIfAbsent} 缺失时写入 ACTIVE(0)，已存在 ACTIVE(seq>0) 或 REVOKED 墓碑时不覆写；</li>
 *     <li>{@code eFenceAdvanceActive} 校验 ACTIVE 且 curSeq &lt; nextSeq，违规返回 {@code eFenceRejected} 并释放键锁；</li>
 *     <li>在途 PrepareBatch 持有 Lockey 直至 CommitBatch 落盘完成，期间并发吊销冲突，提交后立即阻断后续旧写。</li>
 * </ul>
 */
@Fast
@Timeout(60)
public class TestDbh2LeaseFenceBucketGuard {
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

	private static Binary fenceKey(String dep, long epoch, int slot) {
		var bb = LeaseFence.encodeKvFenceKey(dep, epoch, slot);
		return new Binary(bb.Bytes, bb.ReadIndex, bb.size());
	}

	private static Binary fenceVal(int state, long seq) {
		var bb = LeaseFence.encodeKvFenceValue(state, seq);
		return new Binary(bb.Bytes, bb.ReadIndex, bb.size());
	}

	private static long prepareAndCommit(Dbh2Agent agent, long tid, Binary key, Binary val, int guardMode) {
		var req = new BPrepareBatch.Data("", "db", LeaseFence.TABLE_NAME, null);
		req.getBatch().setTid(tid);
		req.getBatch().getPuts().put(key, val);
		if (guardMode != 0)
			req.getBatch().getFenceGuards().put(key, guardMode);
		var pf = agent.prepareBatch(req);
		pf.await();
		long rc = pf.get().getResultCode();
		if (rc != 0)
			return rc;
		var cf = agent.commitBatch(tid);
		cf.await();
		Assertions.assertEquals(0, cf.get().getResultCode());
		return 0;
	}

	@Test
	void testFenceActivateAdvanceRevokeAndTombstonePreservation(@TempDir Path tempDir) throws Exception {
		Task.tryInitThreadPool();
		var raftConfig = buildRaftConfig(allocatePorts(3));
		var database = new RocksDatabase(tempDir.resolve("fence_bucket").toString());
		var taskOneByOne = new TaskOneByOneByKey();
		var nodes = RaftBucketTopologySupport.startBucket(database, raftConfig, tempDir, taskOneByOne);
		var agent = new Dbh2Agent(raftConfig);
		try {
			RaftBucketTopologySupport.awaitFreshLeader(nodes);
			var meta = new BBucketMeta.Data();
			meta.setDatabaseName("db");
			meta.setTableName(LeaseFence.TABLE_NAME);
			meta.setRaftConfig("");
			meta.setKeyFirst(Binary.Empty);
			meta.setKeyLast(Binary.Empty);
			agent.setBucketMeta(meta);

			long rejectedCode = agent.errorCode(AbstractDbh2.eFenceRejected);
			long tid = 1;

			// 1. 未激活槽位执行 advance 必须被 eFenceRejected 拒绝
			var k0 = fenceKey("dep-a", 10L, 0);
			Assertions.assertEquals(rejectedCode,
					prepareAndCommit(agent, tid++, k0, fenceVal(LeaseFence.STATE_ACTIVE, 1L), AbstractDbh2.eFenceAdvanceActive));

			// 2. 激活槽位 -> 严格单调推进 seq=1, seq=2 -> 拒绝倒退/重复 seq=2, seq=1
			Assertions.assertEquals(0,
					prepareAndCommit(agent, tid++, k0, fenceVal(LeaseFence.STATE_ACTIVE, 0L), AbstractDbh2.eFenceActivateIfAbsent));
			Assertions.assertEquals(0,
					prepareAndCommit(agent, tid++, k0, fenceVal(LeaseFence.STATE_ACTIVE, 1L), AbstractDbh2.eFenceAdvanceActive));
			Assertions.assertEquals(0,
					prepareAndCommit(agent, tid++, k0, fenceVal(LeaseFence.STATE_ACTIVE, 2L), AbstractDbh2.eFenceAdvanceActive));
			Assertions.assertEquals(rejectedCode,
					prepareAndCommit(agent, tid++, k0, fenceVal(LeaseFence.STATE_ACTIVE, 2L), AbstractDbh2.eFenceAdvanceActive));
			Assertions.assertEquals(rejectedCode,
					prepareAndCommit(agent, tid++, k0, fenceVal(LeaseFence.STATE_ACTIVE, 1L), AbstractDbh2.eFenceAdvanceActive));

			// 3. 重复 activate 不得重置 seq=2 回 0
			Assertions.assertEquals(0,
					prepareAndCommit(agent, tid++, k0, fenceVal(LeaseFence.STATE_ACTIVE, 0L), AbstractDbh2.eFenceActivateIfAbsent));
			var stored0 = agent.get("db", LeaseFence.TABLE_NAME, k0);
			Assertions.assertTrue(stored0.getKey());
			Assertions.assertNotNull(stored0.getValue());
			Assertions.assertEquals(LeaseFence.STATE_ACTIVE, LeaseFence.decodeKvFenceState(stored0.getValue()));
			Assertions.assertEquals(2L, LeaseFence.decodeKvFenceSeq(stored0.getValue()));

			// 4. 在途 PrepareBatch 持有 Lockey：并发吊销必须冲突，提交后吊销成功并永久阻断后续 advance
			var inFlightReq = new BPrepareBatch.Data("", "db", LeaseFence.TABLE_NAME, null);
			long inFlightTid = tid++;
			inFlightReq.getBatch().setTid(inFlightTid);
			inFlightReq.getBatch().getPuts().put(k0, fenceVal(LeaseFence.STATE_ACTIVE, 3L));
			inFlightReq.getBatch().getFenceGuards().put(k0, AbstractDbh2.eFenceAdvanceActive);
			var inFlightFuture = agent.prepareBatch(inFlightReq);
			inFlightFuture.await();
			Assertions.assertEquals(0, inFlightFuture.get().getResultCode());

			// 吊销尝试在 Lockey 被占期间必然失败（lock timeout -> 非 0）
			var revokeWhileInFlight = new BPrepareBatch.Data("", "db", LeaseFence.TABLE_NAME, null);
			revokeWhileInFlight.getBatch().setTid(tid++);
			revokeWhileInFlight.getBatch().getPuts().put(k0, fenceVal(LeaseFence.STATE_REVOKED, Long.MAX_VALUE));
			var rf1 = agent.prepareBatch(revokeWhileInFlight);
			rf1.await();
			Assertions.assertNotEquals(0, rf1.get().getResultCode());

			// 结束在途事务，随后吊销成功
			var cf = agent.commitBatch(inFlightTid);
			cf.await();
			Assertions.assertEquals(0, cf.get().getResultCode());

			Assertions.assertEquals(0,
					prepareAndCommit(agent, tid++, k0, fenceVal(LeaseFence.STATE_REVOKED, Long.MAX_VALUE), 0));
			Assertions.assertEquals(rejectedCode,
					prepareAndCommit(agent, tid++, k0, fenceVal(LeaseFence.STATE_ACTIVE, 4L), AbstractDbh2.eFenceAdvanceActive));

			// 5. 先吊销后激活（墓碑保护）：未激活槽位 k1 先写 REVOKED，后续 activate 不得复活
			var k1 = fenceKey("dep-a", 10L, 1);
			Assertions.assertEquals(0,
					prepareAndCommit(agent, tid++, k1, fenceVal(LeaseFence.STATE_REVOKED, Long.MAX_VALUE), 0));
			Assertions.assertEquals(0,
					prepareAndCommit(agent, tid++, k1, fenceVal(LeaseFence.STATE_ACTIVE, 0L), AbstractDbh2.eFenceActivateIfAbsent));
			var stored1 = agent.get("db", LeaseFence.TABLE_NAME, k1);
			Assertions.assertTrue(stored1.getKey());
			Assertions.assertNotNull(stored1.getValue());
			Assertions.assertEquals(LeaseFence.STATE_REVOKED, LeaseFence.decodeKvFenceState(stored1.getValue()));
			Assertions.assertEquals(rejectedCode,
					prepareAndCommit(agent, tid++, k1, fenceVal(LeaseFence.STATE_ACTIVE, 1L), AbstractDbh2.eFenceAdvanceActive));

			// 6. 非协调者自主 undo(fromCoordinator=false) 对栅栏事务不得释放锁，严防墓碑复活覆盖 REVOKED
			var k2 = fenceKey("dep-a", 10L, 2);
			Assertions.assertEquals(0,
					prepareAndCommit(agent, tid++, k2, fenceVal(LeaseFence.STATE_ACTIVE, 0L), AbstractDbh2.eFenceActivateIfAbsent));
			long guardedTid = tid++;
			var guardReq = new BPrepareBatch.Data("", "db", LeaseFence.TABLE_NAME, null);
			guardReq.getBatch().setTid(guardedTid);
			guardReq.getBatch().getPuts().put(k2, fenceVal(LeaseFence.STATE_ACTIVE, 1L));
			guardReq.getBatch().getFenceGuards().put(k2, AbstractDbh2.eFenceAdvanceActive);
			var gf = agent.prepareBatch(guardReq);
			gf.await();
			Assertions.assertEquals(0, gf.get().getResultCode());

			Dbh2StateMachine leaderSm = null;
			for (var n : nodes) {
				if (n.getRaft().isLeader())
					leaderSm = n.getStateMachine();
			}
			Assertions.assertNotNull(leaderSm);
			// 自主 undo 必须被忽略：事务仍在 transactions 中持锁，并发吊销仍被 Lockey 互斥阻断
			leaderSm.undoBatch(guardedTid, false);
			Assertions.assertTrue(leaderSm.getTransactions().containsKey(guardedTid),
					"Fence transaction must ignore non-coordinator autonomous undo");
			var revokeBlocked = new BPrepareBatch.Data("", "db", LeaseFence.TABLE_NAME, null);
			revokeBlocked.getBatch().setTid(tid++);
			revokeBlocked.getBatch().getPuts().put(k2, fenceVal(LeaseFence.STATE_REVOKED, Long.MAX_VALUE));
			var rbf = agent.prepareBatch(revokeBlocked);
			rbf.await();
			Assertions.assertNotEquals(0, rbf.get().getResultCode(),
					"Lockey must remain held after ignored non-coordinator undo");

			// 协调者确认终局 undo(fromCoordinator=true) 后释放锁，后续吊销成功
			var uf = agent.undoBatch(guardedTid);
			uf.await();
			Assertions.assertEquals(0, uf.get().getResultCode());
			Assertions.assertEquals(0,
					prepareAndCommit(agent, tid++, k2, fenceVal(LeaseFence.STATE_REVOKED, Long.MAX_VALUE), 0));
		} finally {
			RaftBucketTopologySupport.stopBucket(nodes, agent, database);
		}
	}

	@Test
	void testFenceGuardForcesLockEvenWhenSerializeDisabled(@TempDir Path tempDir) throws Exception {
		Task.tryInitThreadPool();
		var raftConfig = buildRaftConfig(allocatePorts(3));
		var database = new RocksDatabase(tempDir.resolve("fence_bucket_noser").toString());
		var taskOneByOne = new TaskOneByOneByKey();
		var nodes = new ArrayList<Dbh2>();
		for (var nodeCfg : Zeze.Raft.RaftConfig.loadFromString(raftConfig).getNodes().values()) {
			var nodeXml = raftConfig.replaceFirst("<raft ",
					"<raft DbHome=\"" + java.util.regex.Matcher.quoteReplacement(
							tempDir.resolve(nodeCfg.getName().replace(':', '_')).toString()) + "\" ");
			var node = new Dbh2(null, nodeCfg.getName(), database,
					Zeze.Raft.RaftConfig.loadFromString(nodeXml), null, taskOneByOne);
			node.getDbh2Config().setSerialize(false);
			nodes.add(node);
		}
		var agent = new Dbh2Agent(raftConfig);
		try {
			RaftBucketTopologySupport.awaitFreshLeader(nodes);
			var meta = new BBucketMeta.Data();
			meta.setDatabaseName("db");
			meta.setTableName(LeaseFence.TABLE_NAME);
			meta.setRaftConfig("");
			meta.setKeyFirst(Binary.Empty);
			meta.setKeyLast(Binary.Empty);
			agent.setBucketMeta(meta);

			var k0 = fenceKey("dep-noser", 20L, 0);
			long tid = 1;
			Assertions.assertEquals(0,
					prepareAndCommit(agent, tid++, k0, fenceVal(LeaseFence.STATE_ACTIVE, 0L), AbstractDbh2.eFenceActivateIfAbsent));

			// serialize=false 下，栅栏事务仍必须强制持 Lockey，使并发吊销互斥失败
			long inFlightTid = tid++;
			var req = new BPrepareBatch.Data("", "db", LeaseFence.TABLE_NAME, null);
			req.getBatch().setTid(inFlightTid);
			req.getBatch().getPuts().put(k0, fenceVal(LeaseFence.STATE_ACTIVE, 1L));
			req.getBatch().getFenceGuards().put(k0, AbstractDbh2.eFenceAdvanceActive);
			var pf = agent.prepareBatch(req);
			pf.await();
			Assertions.assertEquals(0, pf.get().getResultCode());

			var revoke = new BPrepareBatch.Data("", "db", LeaseFence.TABLE_NAME, null);
			revoke.getBatch().setTid(tid++);
			revoke.getBatch().getPuts().put(k0, fenceVal(LeaseFence.STATE_REVOKED, Long.MAX_VALUE));
			var rf = agent.prepareBatch(revoke);
			rf.await();
			Assertions.assertNotEquals(0, rf.get().getResultCode(),
					"Fence bucket must still force Lockey mutex even when serialize=false");

			var cf = agent.commitBatch(inFlightTid);
			cf.await();
			Assertions.assertEquals(0, cf.get().getResultCode());
		} finally {
			RaftBucketTopologySupport.stopBucket(nodes, agent, database);
		}
	}

	@Test
	void testFencedFlagOnBusinessBucketBlocksAutonomousUndoAndForcesLock(@TempDir Path tempDir) throws Exception {
		Task.tryInitThreadPool();
		var raftConfig = buildRaftConfig(allocatePorts(3));
		var database = new RocksDatabase(tempDir.resolve("biz_bucket_fenced").toString());
		var taskOneByOne = new TaskOneByOneByKey();
		var nodes = new ArrayList<Dbh2>();
		for (var nodeCfg : Zeze.Raft.RaftConfig.loadFromString(raftConfig).getNodes().values()) {
			var nodeXml = raftConfig.replaceFirst("<raft ",
					"<raft DbHome=\"" + java.util.regex.Matcher.quoteReplacement(
							tempDir.resolve(nodeCfg.getName().replace(':', '_')).toString()) + "\" ");
			var node = new Dbh2(null, nodeCfg.getName(), database,
					Zeze.Raft.RaftConfig.loadFromString(nodeXml), null, taskOneByOne);
			node.getDbh2Config().setSerialize(false);
			nodes.add(node);
		}
		var agent = new Dbh2Agent(raftConfig);
		try {
			RaftBucketTopologySupport.awaitFreshLeader(nodes);
			var meta = new BBucketMeta.Data();
			meta.setDatabaseName("db");
			meta.setTableName("tRole");
			meta.setRaftConfig("");
			meta.setKeyFirst(Binary.Empty);
			meta.setKeyLast(Binary.Empty);
			agent.setBucketMeta(meta);

			var bizKey = new Binary("role-1".getBytes(java.nio.charset.StandardCharsets.UTF_8));
			var bizVal1 = new Binary("v1".getBytes(java.nio.charset.StandardCharsets.UTF_8));
			var bizVal2 = new Binary("v2".getBytes(java.nio.charset.StandardCharsets.UTF_8));

			// 业务桶在 BBatch.Fenced=true 下，即使 fenceGuards 为空且 serialize=false，也必须强制持 Lockey 且拒绝自主 undo
			long fencedTid = 100L;
			var req = new BPrepareBatch.Data("", "db", "tRole", null);
			req.getBatch().setTid(fencedTid);
			req.getBatch().setFenced(true);
			req.getBatch().getPuts().put(bizKey, bizVal1);
			var pf = agent.prepareBatch(req);
			pf.await();
			Assertions.assertEquals(0, pf.get().getResultCode());

			Dbh2StateMachine leaderSm = null;
			for (var n : nodes) {
				if (n.getRaft().isLeader())
					leaderSm = n.getStateMachine();
			}
			Assertions.assertNotNull(leaderSm);
			leaderSm.undoBatch(fencedTid, false);
			Assertions.assertTrue(leaderSm.getTransactions().containsKey(fencedTid),
					"Business bucket participating in fenced 2PC must ignore autonomous non-coordinator undo");

			var racing = new BPrepareBatch.Data("", "db", "tRole", null);
			racing.getBatch().setTid(101L);
			racing.getBatch().setFenced(true);
			racing.getBatch().getPuts().put(bizKey, bizVal2);
			var rf = agent.prepareBatch(racing);
			rf.await();
			Assertions.assertNotEquals(0, rf.get().getResultCode(),
					"Business bucket must keep Lockey held until coordinator commits/undoes");

			var cf = agent.commitBatch(fencedTid);
			cf.await();
			Assertions.assertEquals(0, cf.get().getResultCode());
		} finally {
			RaftBucketTopologySupport.stopBucket(nodes, agent, database);
		}
	}

	@Test
	void testCommitRocksDeliversBusinessBucketsBeforeFenceBuckets(@TempDir Path tempDir) throws Exception {
		Task.tryInitThreadPool();
		var raftBiz = """
				<?xml version="1.0" encoding="utf-8"?>
				<raft Name="">
					<node Host="127.0.0.1" Port="19410"/>
					<node Host="127.0.0.1" Port="19411"/>
					<node Host="127.0.0.1" Port="19412"/>
				</raft>
				""";
		var raftFence = """
				<?xml version="1.0" encoding="utf-8"?>
				<raft Name="">
					<node Host="127.0.0.1" Port="19413"/>
					<node Host="127.0.0.1" Port="19414"/>
					<node Host="127.0.0.1" Port="19415"/>
				</raft>
				""";
		var bizCommitSent = new java.util.concurrent.CountDownLatch(1);
		var bizCommitGate = new Zeze.Util.TaskCompletionSourceX<Zeze.Raft.RaftRpc<Zeze.Builtin.Dbh2.BBatchTid.Data, Zeze.Transaction.EmptyBean.Data>>();
		var fenceCommitSent = new java.util.concurrent.atomic.AtomicInteger();

		var bizAgent = new Dbh2Agent(raftBiz) {
			@Override
			public Zeze.Util.TaskCompletionSourceX<Zeze.Raft.RaftRpc<BPrepareBatch.Data, Zeze.Builtin.Dbh2.BRefused.Data>> prepareBatch(
					BPrepareBatch.Data batch) {
				var tcs = new Zeze.Util.TaskCompletionSourceX<Zeze.Raft.RaftRpc<BPrepareBatch.Data, Zeze.Builtin.Dbh2.BRefused.Data>>();
				tcs.setResult(new Zeze.Builtin.Dbh2.PrepareBatch(batch));
				return tcs;
			}

			@Override
			public Zeze.Util.TaskCompletionSource<Zeze.Raft.RaftRpc<Zeze.Builtin.Dbh2.BBatchTid.Data, Zeze.Transaction.EmptyBean.Data>> commitBatch(
					long tid) {
				bizCommitSent.countDown();
				return bizCommitGate;
			}
		};
		var fenceAgent = new Dbh2Agent(raftFence) {
			@Override
			public Zeze.Util.TaskCompletionSourceX<Zeze.Raft.RaftRpc<BPrepareBatch.Data, Zeze.Builtin.Dbh2.BRefused.Data>> prepareBatch(
					BPrepareBatch.Data batch) {
				var tcs = new Zeze.Util.TaskCompletionSourceX<Zeze.Raft.RaftRpc<BPrepareBatch.Data, Zeze.Builtin.Dbh2.BRefused.Data>>();
				tcs.setResult(new Zeze.Builtin.Dbh2.PrepareBatch(batch));
				return tcs;
			}

			@Override
			public Zeze.Util.TaskCompletionSource<Zeze.Raft.RaftRpc<Zeze.Builtin.Dbh2.BBatchTid.Data, Zeze.Transaction.EmptyBean.Data>> commitBatch(
					long tid) {
				fenceCommitSent.incrementAndGet();
				var tcs = new Zeze.Util.TaskCompletionSourceX<Zeze.Raft.RaftRpc<Zeze.Builtin.Dbh2.BBatchTid.Data, Zeze.Transaction.EmptyBean.Data>>();
				tcs.setResult(new Zeze.Builtin.Dbh2.CommitBatch());
				return tcs;
			}
		};

		var priorHome = System.getProperty("Dbh2CommitRocksHome");
		System.setProperty("Dbh2CommitRocksHome", tempDir.resolve("CommitRocksOrdered").toString());
		Dbh2AgentManager manager;
		try {
			manager = new Dbh2AgentStubSupport.SequencedManager(new Zeze.Config(), 891);
		} finally {
			if (priorHome != null)
				System.setProperty("Dbh2CommitRocksHome", priorHome);
			else
				System.clearProperty("Dbh2CommitRocksHome");
		}
		try {
			@SuppressWarnings("unchecked")
			var agents = (java.util.concurrent.ConcurrentHashMap<String, Dbh2Agent>)readPrivateField(manager, "agents");
			agents.put(raftBiz, bizAgent);
			agents.put(raftFence, fenceAgent);

			var commit = (Commit)readPrivateField(manager, "commit");
			var rocks = java.util.Objects.requireNonNull(commit.getRocks());

			var batches = new Zeze.Builtin.Dbh2.Commit.BPrepareBatches.Data();
			var bizBatch = new BPrepareBatch.Data("", "db", "tRole", null);
			bizBatch.getBatch().setFenced(true);
			bizBatch.getBatch().getPuts().put(new Binary(new byte[]{1}), new Binary(new byte[]{2}));
			var fenceBatch = new BPrepareBatch.Data("", "db", LeaseFence.TABLE_NAME, null);
			fenceBatch.getBatch().setFenced(true);
			var fk = fenceKey("dep-ord", 1L, 0);
			fenceBatch.getBatch().getPuts().put(fk, fenceVal(LeaseFence.STATE_ACTIVE, 1L));
			fenceBatch.getBatch().getFenceGuards().put(fk, AbstractDbh2.eFenceAdvanceActive);
			batches.getDatas().put(raftBiz, bizBatch);
			batches.getDatas().put(raftFence, fenceBatch);

			var commitErr = new java.util.concurrent.atomic.AtomicReference<Throwable>();
			var commitDone = new java.util.concurrent.CountDownLatch(1);
			new Thread(() -> {
				try {
					rocks.commit("127.0.0.1", 1, batches);
				} catch (Throwable ex) {
					commitErr.set(ex);
				} finally {
					commitDone.countDown();
				}
			}, "dbh2-ordered-commit").start();

			Assertions.assertTrue(bizCommitSent.await(5, java.util.concurrent.TimeUnit.SECONDS),
					"Business bucket commitBatch must be dispatched first");
			Thread.sleep(150);
			Assertions.assertEquals(0, fenceCommitSent.get(),
					"Fence bucket commitBatch MUST NOT be sent before business bucket commit finishes");

			bizCommitGate.setResult(new Zeze.Builtin.Dbh2.CommitBatch());
			Assertions.assertTrue(commitDone.await(5, java.util.concurrent.TimeUnit.SECONDS));
			Assertions.assertNull(commitErr.get(), () -> "Ordered commit failed: " + commitErr.get());
			Assertions.assertEquals(1, fenceCommitSent.get(),
					"Fence bucket commitBatch must be sent after business bucket commit completes");
		} finally {
			manager.stop();
		}
	}

	@Test
	void testSplitRedirectDuplicateTidAndParticipatingTargetRejected(@TempDir Path tempDir) throws Exception {
		Task.tryInitThreadPool();
		var raftA = """
				<?xml version="1.0" encoding="utf-8"?>
				<raft Name="">
					<node Host="127.0.0.1" Port="19420"/>
					<node Host="127.0.0.1" Port="19421"/>
					<node Host="127.0.0.1" Port="19422"/>
				</raft>
				""";
		var raftB = """
				<?xml version="1.0" encoding="utf-8"?>
				<raft Name="">
					<node Host="127.0.0.1" Port="19423"/>
					<node Host="127.0.0.1" Port="19424"/>
					<node Host="127.0.0.1" Port="19425"/>
				</raft>
				""";
		var undoA = new java.util.concurrent.atomic.AtomicInteger();
		var undoB = new java.util.concurrent.atomic.AtomicInteger();
		var dupTidOnB = new java.util.concurrent.atomic.AtomicBoolean(true);

		var agentA = new Dbh2Agent(raftA) {
			@Override
			public Zeze.Util.TaskCompletionSourceX<Zeze.Raft.RaftRpc<BPrepareBatch.Data, Zeze.Builtin.Dbh2.BRefused.Data>> prepareBatch(
					BPrepareBatch.Data batch) {
				var rpc = new Zeze.Builtin.Dbh2.PrepareBatch(batch);
				var redirected = new Zeze.Builtin.Dbh2.BBatch.Data();
				redirected.getPuts().putAll(batch.getBatch().getPuts());
				redirected.getFenceGuards().putAll(batch.getBatch().getFenceGuards());
				rpc.Result.getRefused().put(raftB, redirected);
				var tcs = new Zeze.Util.TaskCompletionSourceX<Zeze.Raft.RaftRpc<BPrepareBatch.Data, Zeze.Builtin.Dbh2.BRefused.Data>>();
				tcs.setResult(rpc);
				return tcs;
			}

			@Override
			public Zeze.Util.TaskCompletionSource<Zeze.Raft.RaftRpc<Zeze.Builtin.Dbh2.BBatchTid.Data, Zeze.Transaction.EmptyBean.Data>> undoBatch(
					long tid) {
				undoA.incrementAndGet();
				var tcs = new Zeze.Util.TaskCompletionSourceX<Zeze.Raft.RaftRpc<Zeze.Builtin.Dbh2.BBatchTid.Data, Zeze.Transaction.EmptyBean.Data>>();
				tcs.setResult(new Zeze.Builtin.Dbh2.UndoBatch());
				return tcs;
			}
		};
		var agentB = new Dbh2Agent(raftB) {
			@Override
			public Zeze.Util.TaskCompletionSourceX<Zeze.Raft.RaftRpc<BPrepareBatch.Data, Zeze.Builtin.Dbh2.BRefused.Data>> prepareBatch(
					BPrepareBatch.Data batch) {
				var rpc = new Zeze.Builtin.Dbh2.PrepareBatch(batch);
				if (dupTidOnB.get())
					rpc.setResultCode(errorCode(AbstractDbh2.eDuplicateTid));
				var tcs = new Zeze.Util.TaskCompletionSourceX<Zeze.Raft.RaftRpc<BPrepareBatch.Data, Zeze.Builtin.Dbh2.BRefused.Data>>();
				tcs.setResult(rpc);
				return tcs;
			}

			@Override
			public Zeze.Util.TaskCompletionSource<Zeze.Raft.RaftRpc<Zeze.Builtin.Dbh2.BBatchTid.Data, Zeze.Transaction.EmptyBean.Data>> undoBatch(
					long tid) {
				undoB.incrementAndGet();
				var tcs = new Zeze.Util.TaskCompletionSourceX<Zeze.Raft.RaftRpc<Zeze.Builtin.Dbh2.BBatchTid.Data, Zeze.Transaction.EmptyBean.Data>>();
				tcs.setResult(new Zeze.Builtin.Dbh2.UndoBatch());
				return tcs;
			}
		};

		var priorHome = System.getProperty("Dbh2CommitRocksHome");
		System.setProperty("Dbh2CommitRocksHome", tempDir.resolve("CommitRocksRedirect").toString());
		Dbh2AgentManager manager;
		try {
			manager = new Dbh2AgentStubSupport.SequencedManager(new Zeze.Config(), 892) {
				@Override
				public void startRefreshMasterTable(String masterName, String databaseName, String tableName) {
					// stub: no master
				}
			};
		} finally {
			if (priorHome != null)
				System.setProperty("Dbh2CommitRocksHome", priorHome);
			else
				System.clearProperty("Dbh2CommitRocksHome");
		}
		try {
			@SuppressWarnings("unchecked")
			var agents = (java.util.concurrent.ConcurrentHashMap<String, Dbh2Agent>)readPrivateField(manager, "agents");
			agents.put(raftA, agentA);
			agents.put(raftB, agentB);

			var commit = (Commit)readPrivateField(manager, "commit");
			var rocks = java.util.Objects.requireNonNull(commit.getRocks());

			// 场景 A：重定向批在目标桶收到 eDuplicateTid，必须失败回滚（PreCommitConflictException），绝不可静默吞掉
			var batches1 = new Zeze.Builtin.Dbh2.Commit.BPrepareBatches.Data();
			var b1 = new BPrepareBatch.Data("", "db", LeaseFence.TABLE_NAME, null);
			var fk = fenceKey("dep-dup", 5L, 0);
			b1.getBatch().getPuts().put(fk, fenceVal(LeaseFence.STATE_ACTIVE, 1L));
			b1.getBatch().getFenceGuards().put(fk, AbstractDbh2.eFenceAdvanceActive);
			batches1.getDatas().put(raftA, b1);
			Assertions.assertThrows(CommitRocks.PreCommitConflictException.class,
					() -> rocks.prepare("127.0.0.1", 1, CommitRocks.buildTransactionState(batches1), batches1, null));
			Assertions.assertTrue(undoA.get() >= 1 && undoB.get() >= 1,
					"Redirect eDuplicateTid must roll back all participating buckets");

			// 场景 B：重定向目标桶已在本事务 state.getBuckets() 中，直接拒绝并回滚换新 tid
			dupTidOnB.set(false);
			undoA.set(0);
			undoB.set(0);
			var batches2 = new Zeze.Builtin.Dbh2.Commit.BPrepareBatches.Data();
			var b2a = new BPrepareBatch.Data("", "db", LeaseFence.TABLE_NAME, null);
			b2a.getBatch().getPuts().put(fk, fenceVal(LeaseFence.STATE_ACTIVE, 1L));
			var b2b = new BPrepareBatch.Data("", "db", LeaseFence.TABLE_NAME, null);
			b2b.getBatch().getPuts().put(fenceKey("dep-dup", 5L, 1), fenceVal(LeaseFence.STATE_ACTIVE, 1L));
			batches2.getDatas().put(raftA, b2a);
			batches2.getDatas().put(raftB, b2b);
			Assertions.assertThrows(CommitRocks.PreCommitConflictException.class,
					() -> rocks.prepare("127.0.0.1", 1, CommitRocks.buildTransactionState(batches2), batches2, null));
			Assertions.assertTrue(undoA.get() >= 1 && undoB.get() >= 1,
					"Redirect into already-participating bucket must fail and roll back");
		} finally {
			manager.stop();
		}
	}

	@Test
	void testBusinessBucketResurrectionNotFilteredAndSharedFloorLockAllowsConcurrentActivate(@TempDir Path tempDir)
			throws Exception {
		Task.tryInitThreadPool();
		// 1. P0-16 回归：业务桶复活提交（Fenced=true，值首字节恰为 0x02/0x01 且 >=9B）绝不可被 filterStaleFenceResurrection 误丢弃
		var raftConfigBiz = buildRaftConfig(allocatePorts(3));
		var dbBiz = new RocksDatabase(tempDir.resolve("biz_resurrect").toString());
		var taskOneByOne = new TaskOneByOneByKey();
		var bizNodes = new ArrayList<Dbh2>();
		for (var nodeCfg : Zeze.Raft.RaftConfig.loadFromString(raftConfigBiz).getNodes().values()) {
			var nodeXml = raftConfigBiz.replaceFirst("<raft ",
					"<raft DbHome=\"" + java.util.regex.Matcher.quoteReplacement(
							tempDir.resolve("biz_" + nodeCfg.getName().replace(':', '_')).toString()) + "\" ");
			bizNodes.add(new Dbh2(null, nodeCfg.getName(), dbBiz,
					Zeze.Raft.RaftConfig.loadFromString(nodeXml), null, taskOneByOne));
		}
		var bizAgent = new Dbh2Agent(raftConfigBiz);
		try {
			RaftBucketTopologySupport.awaitFreshLeader(bizNodes);
			var meta = new BBucketMeta.Data();
			meta.setDatabaseName("db");
			meta.setTableName("tRole");
			meta.setRaftConfig("");
			meta.setKeyFirst(Binary.Empty);
			meta.setKeyLast(Binary.Empty);
			bizAgent.setBucketMeta(meta);

			var k = new Binary("biz-key".getBytes(java.nio.charset.StandardCharsets.UTF_8));
			// 原值恰好首字节 0x02（STATE_REVOKED）、长度 12 字节
			var oldVal = new Binary(new byte[]{2, 10, 0, 0, 0, 0, 0, 0, 0, 1, 2, 3});
			// 新值恰好首字节 0x01（STATE_ACTIVE）、长度 12 字节
			var newVal = new Binary(new byte[]{1, 1, 0, 0, 0, 0, 0, 0, 0, 9, 8, 7});

			var p1 = new BPrepareBatch.Data("", "db", "tRole", null);
			p1.getBatch().setTid(1L);
			p1.getBatch().getPuts().put(k, oldVal);
			bizAgent.prepareBatch(p1).await();
			bizAgent.commitBatch(1L).await();

			// 直接在 leader 状态机模拟：Fenced=true 的业务批次落入 undonePending 后被迟到 commitBatch 复活
			Dbh2StateMachine leaderSm = null;
			for (var n : bizNodes) {
				if (n.getRaft().isLeader())
					leaderSm = n.getStateMachine();
			}
			Assertions.assertNotNull(leaderSm);
			var resBatch = new Zeze.Builtin.Dbh2.BBatch.Data();
			resBatch.setTid(2L);
			resBatch.setFenced(true);
			resBatch.getPuts().put(k, newVal);
			var undoneField = Dbh2StateMachine.class.getDeclaredField("undonePending");
			undoneField.setAccessible(true);
			@SuppressWarnings("unchecked")
			var undoneMap = (java.util.Map<Long, Object>)undoneField.get(leaderSm);
			var undoneEntryClass = Class.forName("Zeze.Dbh2.Dbh2StateMachine$UndonePending");
			var ctor = undoneEntryClass.getDeclaredConstructor(Dbh2Transaction.class);
			ctor.setAccessible(true);
			undoneMap.put(2L, ctor.newInstance(new Dbh2Transaction(resBatch)));

			leaderSm.commitBatch(2L);
			var got = bizAgent.get("db", "tRole", k);
			Assertions.assertTrue(got.getKey());
			Assertions.assertNotNull(got.getValue());
			Assertions.assertEquals(newVal, new Binary(got.getValue()),
					"Business bucket resurrection must NOT be dropped by filterStaleFenceResurrection");
		} finally {
			RaftBucketTopologySupport.stopBucket(bizNodes, bizAgent, dbBiz);
		}

		// 2. P1-15 回归：Lockey 共享读锁允许两笔并发 eFenceCheckFloor 同时 prepare，但与 eFenceAdvanceFloor 排他互斥
		var raftConfigFence = buildRaftConfig(allocatePorts(3));
		var dbFence = new RocksDatabase(tempDir.resolve("fence_shared_lock").toString());
		var fenceNodes = new ArrayList<Dbh2>();
		for (var nodeCfg : Zeze.Raft.RaftConfig.loadFromString(raftConfigFence).getNodes().values()) {
			var nodeXml = raftConfigFence.replaceFirst("<raft ",
					"<raft DbHome=\"" + java.util.regex.Matcher.quoteReplacement(
							tempDir.resolve("fence_" + nodeCfg.getName().replace(':', '_')).toString()) + "\" ");
			fenceNodes.add(new Dbh2(null, nodeCfg.getName(), dbFence,
					Zeze.Raft.RaftConfig.loadFromString(nodeXml), null, taskOneByOne));
		}
		var fenceAgent = new Dbh2Agent(raftConfigFence);
		try {
			RaftBucketTopologySupport.awaitFreshLeader(fenceNodes);
			var meta = new BBucketMeta.Data();
			meta.setDatabaseName("db");
			meta.setTableName(LeaseFence.TABLE_NAME);
			meta.setRaftConfig("");
			meta.setKeyFirst(Binary.Empty);
			meta.setKeyLast(Binary.Empty);
			fenceAgent.setBucketMeta(meta);

			var floorKey = new Binary(LeaseFence.encodeKvFloorKey("dep-shared"));
			var floorCheck = new Binary(LeaseFence.encodeKvFenceValue(LeaseFence.STATE_FLOOR, 10L));
			var slot0 = fenceKey("dep-shared", 10L, 0);
			var slot1 = fenceKey("dep-shared", 10L, 1);

			var act0 = new BPrepareBatch.Data("", "db", LeaseFence.TABLE_NAME, null);
			act0.getBatch().setTid(10L);
			act0.getBatch().getPuts().put(floorKey, floorCheck);
			act0.getBatch().getFenceGuards().put(floorKey, AbstractDbh2.eFenceCheckFloor);
			act0.getBatch().getPuts().put(slot0, fenceVal(LeaseFence.STATE_ACTIVE, 0L));
			act0.getBatch().getFenceGuards().put(slot0, AbstractDbh2.eFenceActivateIfAbsent);
			var f0 = fenceAgent.prepareBatch(act0);
			f0.await();
			Assertions.assertEquals(0, f0.get().getResultCode());

			// 第二笔并发 activateFenceSlot 在第一笔未 commit 前同样检查 floorKey：共享读锁必须放行！
			var act1 = new BPrepareBatch.Data("", "db", LeaseFence.TABLE_NAME, null);
			act1.getBatch().setTid(11L);
			act1.getBatch().getPuts().put(floorKey, floorCheck);
			act1.getBatch().getFenceGuards().put(floorKey, AbstractDbh2.eFenceCheckFloor);
			act1.getBatch().getPuts().put(slot1, fenceVal(LeaseFence.STATE_ACTIVE, 0L));
			act1.getBatch().getFenceGuards().put(slot1, AbstractDbh2.eFenceActivateIfAbsent);
			var f1 = fenceAgent.prepareBatch(act1);
			f1.await();
			Assertions.assertEquals(0, f1.get().getResultCode(),
					"Concurrent eFenceCheckFloor activations must share floorKey read lock");

			// 并发 eFenceAdvanceFloor 必须被在途共享读锁排斥（与激活严格互斥）
			var adv = new BPrepareBatch.Data("", "db", LeaseFence.TABLE_NAME, null);
			adv.getBatch().setTid(12L);
			adv.getBatch().getPuts().put(floorKey, new Binary(LeaseFence.encodeKvFenceValue(LeaseFence.STATE_FLOOR, 20L)));
			adv.getBatch().getFenceGuards().put(floorKey, AbstractDbh2.eFenceAdvanceFloor);
			var fAdv = fenceAgent.prepareBatch(adv);
			fAdv.await();
			Assertions.assertNotEquals(0, fAdv.get().getResultCode(),
					"eFenceAdvanceFloor must be mutually excluded while eFenceCheckFloor holds shared lock");

			fenceAgent.commitBatch(10L).await();
			fenceAgent.commitBatch(11L).await();
			// 两笔共享读锁释放后，eFenceAdvanceFloor 成功推进
			adv.getBatch().setTid(13L);
			var fAdv2 = fenceAgent.prepareBatch(adv);
			fAdv2.await();
			Assertions.assertEquals(0, fAdv2.get().getResultCode());
			fenceAgent.commitBatch(13L).await();
		} finally {
			RaftBucketTopologySupport.stopBucket(fenceNodes, fenceAgent, dbFence);
		}
	}

	@Test
	void testCommitDeliverPropagatesFailureInsteadOfReturningSuccess(@TempDir Path tempDir) throws Exception {
		Task.tryInitThreadPool();
		var raftFail = """
				<?xml version="1.0" encoding="utf-8"?>
				<raft Name="">
					<node Host="127.0.0.1" Port="19430"/>
					<node Host="127.0.0.1" Port="19431"/>
					<node Host="127.0.0.1" Port="19432"/>
				</raft>
				""";
		var failAgent = new Dbh2Agent(raftFail) {
			@Override
			public Zeze.Util.TaskCompletionSourceX<Zeze.Raft.RaftRpc<BPrepareBatch.Data, Zeze.Builtin.Dbh2.BRefused.Data>> prepareBatch(
					BPrepareBatch.Data batch) {
				var tcs = new Zeze.Util.TaskCompletionSourceX<Zeze.Raft.RaftRpc<BPrepareBatch.Data, Zeze.Builtin.Dbh2.BRefused.Data>>();
				tcs.setResult(new Zeze.Builtin.Dbh2.PrepareBatch(batch));
				return tcs;
			}

			@Override
			public Zeze.Util.TaskCompletionSource<Zeze.Raft.RaftRpc<Zeze.Builtin.Dbh2.BBatchTid.Data, Zeze.Transaction.EmptyBean.Data>> commitBatch(
					long tid) {
				var tcs = new Zeze.Util.TaskCompletionSourceX<Zeze.Raft.RaftRpc<Zeze.Builtin.Dbh2.BBatchTid.Data, Zeze.Transaction.EmptyBean.Data>>();
				var rpc = new Zeze.Builtin.Dbh2.CommitBatch();
				rpc.setResultCode(Zeze.Transaction.Procedure.CancelException);
				tcs.setResult(rpc);
				return tcs;
			}
		};
		var priorHome = System.getProperty("Dbh2CommitRocksHome");
		System.setProperty("Dbh2CommitRocksHome", tempDir.resolve("CommitRocksDeliverFail").toString());
		Dbh2AgentManager manager;
		try {
			manager = new Dbh2AgentStubSupport.SequencedManager(new Zeze.Config(), 893);
		} finally {
			if (priorHome != null)
				System.setProperty("Dbh2CommitRocksHome", priorHome);
			else
				System.clearProperty("Dbh2CommitRocksHome");
		}
		try {
			@SuppressWarnings("unchecked")
			var agents = (java.util.concurrent.ConcurrentHashMap<String, Dbh2Agent>)readPrivateField(manager, "agents");
			agents.put(raftFail, failAgent);
			var commit = (Commit)readPrivateField(manager, "commit");
			var rocks = java.util.Objects.requireNonNull(commit.getRocks());

			var batches = new Zeze.Builtin.Dbh2.Commit.BPrepareBatches.Data();
			var b = new BPrepareBatch.Data("", "db", "tRole", null);
			b.getBatch().getPuts().put(new Binary(new byte[]{1}), new Binary(new byte[]{2}));
			batches.getDatas().put(raftFail, b);

			var decision = rocks.commitDecide("127.0.0.1", 1, batches);
			Assertions.assertThrows(RuntimeException.class, () -> rocks.commitDeliver(decision),
					"P0-17: commitDeliver MUST propagate delivery failure instead of silently returning 0");
			Assertions.assertNotNull(rocks.query(decision.tid),
					"Failed commitDeliver must retain eCommitting record for redo");
		} finally {
			manager.stop();
		}
	}

	@Test
	void testRound3DuplicateTidNonRedirectedFailsPrepare(@TempDir Path tempDir) throws Exception {
		Task.tryInitThreadPool();
		var raftDup = """
				<?xml version="1.0" encoding="utf-8"?>
				<raft Name="">
					<node Host="127.0.0.1" Port="19440"/>
					<node Host="127.0.0.1" Port="19441"/>
					<node Host="127.0.0.1" Port="19442"/>
				</raft>
				""";
		var undoCalled = new java.util.concurrent.atomic.AtomicInteger();
		var dupAgent = new Dbh2Agent(raftDup) {
			@Override
			public Zeze.Util.TaskCompletionSourceX<Zeze.Raft.RaftRpc<BPrepareBatch.Data, Zeze.Builtin.Dbh2.BRefused.Data>> prepareBatch(
					BPrepareBatch.Data batch) {
				var tcs = new Zeze.Util.TaskCompletionSourceX<Zeze.Raft.RaftRpc<BPrepareBatch.Data, Zeze.Builtin.Dbh2.BRefused.Data>>();
				var rpc = new Zeze.Builtin.Dbh2.PrepareBatch(batch);
				rpc.setResultCode(errorCode(AbstractDbh2.eDuplicateTid));
				tcs.setResult(rpc);
				return tcs;
			}

			@Override
			public Zeze.Util.TaskCompletionSource<Zeze.Raft.RaftRpc<Zeze.Builtin.Dbh2.BBatchTid.Data, Zeze.Transaction.EmptyBean.Data>> undoBatch(
					long tid) {
				undoCalled.incrementAndGet();
				var tcs = new Zeze.Util.TaskCompletionSourceX<Zeze.Raft.RaftRpc<Zeze.Builtin.Dbh2.BBatchTid.Data, Zeze.Transaction.EmptyBean.Data>>();
				tcs.setResult(new Zeze.Builtin.Dbh2.UndoBatch());
				return tcs;
			}
		};
		var priorHome = System.getProperty("Dbh2CommitRocksHome");
		System.setProperty("Dbh2CommitRocksHome", tempDir.resolve("CommitRocksDupTid").toString());
		Dbh2AgentManager manager;
		try {
			manager = new Dbh2AgentStubSupport.SequencedManager(new Zeze.Config(), 894);
		} finally {
			if (priorHome != null)
				System.setProperty("Dbh2CommitRocksHome", priorHome);
			else
				System.clearProperty("Dbh2CommitRocksHome");
		}
		try {
			@SuppressWarnings("unchecked")
			var agents = (java.util.concurrent.ConcurrentHashMap<String, Dbh2Agent>)readPrivateField(manager, "agents");
			agents.put(raftDup, dupAgent);
			var commit = (Commit)readPrivateField(manager, "commit");
			var rocks = java.util.Objects.requireNonNull(commit.getRocks());

			var batches = new Zeze.Builtin.Dbh2.Commit.BPrepareBatches.Data();
			var b = new BPrepareBatch.Data("", "db", "tRole", null);
			b.getBatch().getPuts().put(new Binary(new byte[]{1}), new Binary(new byte[]{2}));
			batches.getDatas().put(raftDup, b);

			// R3 P0-9: 非重定向的 eDuplicateTid 绝不可静默当作 Prepare 成功，必须回滚并抛错
			Assertions.assertThrows(RuntimeException.class, () -> rocks.commitDecide("127.0.0.1", 1, batches),
					"R3 P0-9: Non-redirected eDuplicateTid must fail prepare and trigger rollback");
			Assertions.assertTrue(undoCalled.get() >= 1,
					"R3 P0-9: Prepare failure on eDuplicateTid must invoke undoBatch");
		} finally {
			manager.stop();
		}
	}

	@Test
	void testRound4CommitRocksRedoTimerNoShutdownAbbaAndPrepareDeadlineStopsRetry(@TempDir Path tempDir) throws Exception {
		Task.tryInitThreadPool();
		var raftBlock = """
				<?xml version="1.0" encoding="utf-8"?>
				<raft Name="">
					<node Host="127.0.0.1" Port="19450"/>
					<node Host="127.0.0.1" Port="19451"/>
					<node Host="127.0.0.1" Port="19452"/>
				</raft>
				""";
		var inCommitBatch = new java.util.concurrent.CountDownLatch(1);
		var releaseCommitBatch = new java.util.concurrent.CountDownLatch(1);
		var blockFirstCommit = new java.util.concurrent.atomic.AtomicBoolean(false);
		var prepareCount = new java.util.concurrent.atomic.AtomicInteger();
		var slowRetryMode = new java.util.concurrent.atomic.AtomicBoolean(false);
		var stubAgent = new Dbh2Agent(raftBlock) {
			@Override
			public Zeze.Util.TaskCompletionSourceX<Zeze.Raft.RaftRpc<BPrepareBatch.Data, Zeze.Builtin.Dbh2.BRefused.Data>> prepareBatch(
					BPrepareBatch.Data batch) {
				prepareCount.incrementAndGet();
				var tcs = new Zeze.Util.TaskCompletionSourceX<Zeze.Raft.RaftRpc<BPrepareBatch.Data, Zeze.Builtin.Dbh2.BRefused.Data>>();
				var rpc = new Zeze.Builtin.Dbh2.PrepareBatch(batch);
				if (slowRetryMode.get()) {
					// 模拟首轮返回 eBucketNotReady 且耗时超过 prepareMaxTime，验证不会再发出第 2 轮 PrepareBatch
					try {
						Thread.sleep(80);
					} catch (InterruptedException ignored) {
						Thread.currentThread().interrupt();
					}
					rpc.setResultCode(errorCode(AbstractDbh2.eBucketNotReady));
				}
				tcs.setResult(rpc);
				return tcs;
			}

			@Override
			public Zeze.Util.TaskCompletionSource<Zeze.Raft.RaftRpc<Zeze.Builtin.Dbh2.BBatchTid.Data, Zeze.Transaction.EmptyBean.Data>> commitBatch(
					long tid) {
				var tcs = new Zeze.Util.TaskCompletionSourceX<Zeze.Raft.RaftRpc<Zeze.Builtin.Dbh2.BBatchTid.Data, Zeze.Transaction.EmptyBean.Data>>();
				if (blockFirstCommit.get()) {
					inCommitBatch.countDown();
					try {
						releaseCommitBatch.await(5, java.util.concurrent.TimeUnit.SECONDS);
					} catch (InterruptedException ignored) {
						Thread.currentThread().interrupt();
					}
				}
				var rpc = new Zeze.Builtin.Dbh2.CommitBatch();
				rpc.setResultCode(Zeze.Transaction.Procedure.CancelException);
				tcs.setResult(rpc);
				return tcs;
			}

			@Override
			public Zeze.Util.TaskCompletionSource<Zeze.Raft.RaftRpc<Zeze.Builtin.Dbh2.BBatchTid.Data, Zeze.Transaction.EmptyBean.Data>> undoBatch(
					long tid) {
				var tcs = new Zeze.Util.TaskCompletionSourceX<Zeze.Raft.RaftRpc<Zeze.Builtin.Dbh2.BBatchTid.Data, Zeze.Transaction.EmptyBean.Data>>();
				tcs.setResult(new Zeze.Builtin.Dbh2.UndoBatch());
				return tcs;
			}
		};
		var priorHome = System.getProperty("Dbh2CommitRocksHome");
		System.setProperty("Dbh2CommitRocksHome", tempDir.resolve("CommitRocksR4").toString());
		Dbh2AgentManager manager;
		try {
			manager = new Dbh2AgentStubSupport.SequencedManager(new Zeze.Config(), 895);
		} finally {
			if (priorHome != null)
				System.setProperty("Dbh2CommitRocksHome", priorHome);
			else
				System.clearProperty("Dbh2CommitRocksHome");
		}
		try {
			@SuppressWarnings("unchecked")
			var agents = (java.util.concurrent.ConcurrentHashMap<String, Dbh2Agent>)readPrivateField(manager, "agents");
			agents.put(raftBlock, stubAgent);
			var commit = (Commit)readPrivateField(manager, "commit");
			var rocks = java.util.Objects.requireNonNull(commit.getRocks());

			var batches = new Zeze.Builtin.Dbh2.Commit.BPrepareBatches.Data();
			var b = new BPrepareBatch.Data("", "db", "tRole", null);
			b.getBatch().getPuts().put(new Binary(new byte[]{1}), new Binary(new byte[]{2}));
			batches.getDatas().put(raftBlock, b);

			// 1. R4 P1-10: 首轮排空后已超 prepareMaxTime，不得发出第 2 轮重试 PrepareBatch
			var pmField = Dbh2Config.class.getDeclaredField("prepareMaxTime");
			pmField.setAccessible(true);
			long savedPm = pmField.getLong(manager.getDbh2Config());
			pmField.setLong(manager.getDbh2Config(), 30L);
			slowRetryMode.set(true);
			try {
				Assertions.assertThrows(RuntimeException.class, () -> rocks.commitDecide("127.0.0.1", 1, batches));
				Assertions.assertEquals(1, prepareCount.get(),
						"R4 P1-10: Expired prepare must NOT dispatch Round 2 PrepareBatch before undo");
			} finally {
				slowRetryMode.set(false);
				pmField.setLong(manager.getDbh2Config(), savedPm);
			}

			// 2. R4 P0-3: redoTimer 在途 RPC 阻塞期间，manager.stop() -> rocks.close() 必须无 ABBA 死锁且秒级返回
			rocks.commitDecide("127.0.0.1", 1, batches);
			blockFirstCommit.set(true);
			var redoMethod = CommitRocks.class.getDeclaredMethod("redoTimer");
			redoMethod.setAccessible(true);
			var redoThread = new Thread(() -> {
				try {
					redoMethod.invoke(rocks);
				} catch (Throwable ignored) {
				}
			}, "r4-redo-vs-stop");
			redoThread.start();
			Assertions.assertTrue(inCommitBatch.await(5, java.util.concurrent.TimeUnit.SECONDS));

			var stopDone = new java.util.concurrent.CountDownLatch(1);
			var stopThread = new Thread(() -> {
				try {
					manager.stop();
				} catch (Throwable ignored) {
				} finally {
					stopDone.countDown();
				}
			}, "r4-manager-stop");
			stopThread.start();
			try {
				Assertions.assertTrue(stopDone.await(3, java.util.concurrent.TimeUnit.SECONDS),
						"R4 P0-3: Dbh2AgentManager.stop() -> CommitRocks.close() must NOT deadlock or block on in-flight redo RPC");
			} finally {
				releaseCommitBatch.countDown();
				redoThread.join(5000);
				stopThread.join(5000);
			}
		} finally {
			try {
				manager.stop();
			} catch (Throwable ignored) {
			}
		}
	}

	@Test
	void testRound5StopNoOpenBucketAbbaAndPrepareDrainsDispatchedRound(@TempDir Path tempDir) throws Exception {
		Task.tryInitThreadPool();

		// 1. R5 P1-3: Round 2 PrepareBatch 派发后即使时钟立刻超过 prepareMaxTime，prepare() 仍必须排空已派发 Round 2 后再回滚
		var raftDrain = """
				<?xml version="1.0" encoding="utf-8"?>
				<raft Name="">
					<node Host="127.0.0.1" Port="19460"/>
					<node Host="127.0.0.1" Port="19461"/>
					<node Host="127.0.0.1" Port="19462"/>
				</raft>
				""";
		var round = new java.util.concurrent.atomic.AtomicInteger();
		var round2Finished = new java.util.concurrent.atomic.AtomicBoolean(false);
		var undoSawRound2Done = new java.util.concurrent.atomic.AtomicBoolean(false);
		var drainAgent = new Dbh2Agent(raftDrain) {
			@Override
			public Zeze.Util.TaskCompletionSourceX<Zeze.Raft.RaftRpc<BPrepareBatch.Data, Zeze.Builtin.Dbh2.BRefused.Data>> prepareBatch(
					BPrepareBatch.Data batch) {
				int r = round.incrementAndGet();
				var tcs = new Zeze.Util.TaskCompletionSourceX<Zeze.Raft.RaftRpc<BPrepareBatch.Data, Zeze.Builtin.Dbh2.BRefused.Data>>();
				var rpc = new Zeze.Builtin.Dbh2.PrepareBatch(batch);
				if (r == 1) {
					rpc.setResultCode(errorCode(AbstractDbh2.eBucketNotReady));
					tcs.setResult(rpc);
				} else {
					// 模拟 Round 2 RPC 在途耗时超过 prepareMaxTime，验证必须等 Round 2 完成后才允许 undoBatch
					new Thread(() -> {
						try {
							Thread.sleep(150);
						} catch (InterruptedException ignored) {
							Thread.currentThread().interrupt();
						}
						round2Finished.set(true);
						tcs.setResult(rpc);
					}, "r5-round2-prepare").start();
				}
				return tcs;
			}

			@Override
			public Zeze.Util.TaskCompletionSource<Zeze.Raft.RaftRpc<Zeze.Builtin.Dbh2.BBatchTid.Data, Zeze.Transaction.EmptyBean.Data>> undoBatch(
					long tid) {
				undoSawRound2Done.set(round2Finished.get());
				var tcs = new Zeze.Util.TaskCompletionSourceX<Zeze.Raft.RaftRpc<Zeze.Builtin.Dbh2.BBatchTid.Data, Zeze.Transaction.EmptyBean.Data>>();
				tcs.setResult(new Zeze.Builtin.Dbh2.UndoBatch());
				return tcs;
			}
		};

		var priorHome = System.getProperty("Dbh2CommitRocksHome");
		System.setProperty("Dbh2CommitRocksHome", tempDir.resolve("CommitRocksR5Drain").toString());
		Dbh2AgentManager drainMgr;
		try {
			drainMgr = new Dbh2AgentStubSupport.SequencedManager(new Zeze.Config(), 896);
		} finally {
			if (priorHome != null)
				System.setProperty("Dbh2CommitRocksHome", priorHome);
			else
				System.clearProperty("Dbh2CommitRocksHome");
		}
		try {
			@SuppressWarnings("unchecked")
			var agents = (java.util.concurrent.ConcurrentHashMap<String, Dbh2Agent>)readPrivateField(drainMgr, "agents");
			agents.put(raftDrain, drainAgent);
			var commit = (Commit)readPrivateField(drainMgr, "commit");
			var rocks = java.util.Objects.requireNonNull(commit.getRocks());
			var pmField = Dbh2Config.class.getDeclaredField("prepareMaxTime");
			pmField.setAccessible(true);
			long savedPm = pmField.getLong(drainMgr.getDbh2Config());
			// Round 1 立即返回 eBucketNotReady -> 休眠 200ms -> 200ms < 300ms 派发 Round 2 -> Round 2 耗时 150ms 总计 350ms > 300ms
			pmField.setLong(drainMgr.getDbh2Config(), 300L);
			try {
				var batches = new Zeze.Builtin.Dbh2.Commit.BPrepareBatches.Data();
				var b = new BPrepareBatch.Data("", "db", "tRole", null);
				b.getBatch().getPuts().put(new Binary(new byte[]{1}), new Binary(new byte[]{2}));
				batches.getDatas().put(raftDrain, b);
				Assertions.assertThrows(RuntimeException.class, () -> rocks.commitDecide("127.0.0.1", 1, batches));
				Assertions.assertEquals(2, round.get(), "Round 2 should have been dispatched");
				Assertions.assertTrue(round2Finished.get(), "R5 P1-3: Dispatched Round 2 future must be awaited");
				Assertions.assertTrue(undoSawRound2Done.get(),
						"R5 P1-3: UndoBatch must NOT race ahead of already-dispatched Round 2 PrepareBatch");
			} finally {
				pmField.setLong(drainMgr.getDbh2Config(), savedPm);
			}
		} finally {
			drainMgr.stop();
		}

		// 2. R5 P1-2: redoDaemon 线程在途调用 manager.openBucket()（需获取 manager.lock()）与 manager.stop() 并发，
		//    绝不可触发 ABBA 死锁（125s 阻塞），必须秒级完成
		var raftAbba = """
				<?xml version="1.0" encoding="utf-8"?>
				<raft Name="">
					<node Host="127.0.0.1" Port="19465"/>
					<node Host="127.0.0.1" Port="19466"/>
					<node Host="127.0.0.1" Port="19467"/>
				</raft>
				""";
		var inOpenBucket = new java.util.concurrent.CountDownLatch(1);
		var proceedOpenBucket = new java.util.concurrent.CountDownLatch(1);
		var firstOpen = new java.util.concurrent.atomic.AtomicBoolean(true);
		var priorHome2 = System.getProperty("Dbh2CommitRocksHome");
		System.setProperty("Dbh2CommitRocksHome", tempDir.resolve("CommitRocksR5Abba").toString());
		Dbh2AgentManager abbaMgr;
		try {
			abbaMgr = new Dbh2AgentStubSupport.SequencedManager(new Zeze.Config(), 897) {
				@Override
				public Dbh2Agent openBucket(String raftConfig) {
					if (raftAbba.equals(raftConfig) && firstOpen.compareAndSet(false, true)) {
						inOpenBucket.countDown();
						try {
							proceedOpenBucket.await(5, java.util.concurrent.TimeUnit.SECONDS);
						} catch (InterruptedException ignored) {
							Thread.currentThread().interrupt();
						}
						// 模拟 redoDaemon 在未命中 agents 缓存后尝试获取 manager.lock()
						return super.openBucket(raftConfig);
					}
					return super.openBucket(raftConfig);
				}
			};
		} finally {
			if (priorHome2 != null)
				System.setProperty("Dbh2CommitRocksHome", priorHome2);
			else
				System.clearProperty("Dbh2CommitRocksHome");
		}
		try {
			var okAgent = new Dbh2Agent(raftAbba) {
				@Override
				public Zeze.Util.TaskCompletionSourceX<Zeze.Raft.RaftRpc<BPrepareBatch.Data, Zeze.Builtin.Dbh2.BRefused.Data>> prepareBatch(
						BPrepareBatch.Data batch) {
					var tcs = new Zeze.Util.TaskCompletionSourceX<Zeze.Raft.RaftRpc<BPrepareBatch.Data, Zeze.Builtin.Dbh2.BRefused.Data>>();
					tcs.setResult(new Zeze.Builtin.Dbh2.PrepareBatch(batch));
					return tcs;
				}
			};
			@SuppressWarnings("unchecked")
			var agents = (java.util.concurrent.ConcurrentHashMap<String, Dbh2Agent>)readPrivateField(abbaMgr, "agents");
			agents.put(raftAbba, okAgent);
			var commit = (Commit)readPrivateField(abbaMgr, "commit");
			var rocks = java.util.Objects.requireNonNull(commit.getRocks());

			var batches = new Zeze.Builtin.Dbh2.Commit.BPrepareBatches.Data();
			var b = new BPrepareBatch.Data("", "db", "tRole", null);
			b.getBatch().getPuts().put(new Binary(new byte[]{9}), new Binary(new byte[]{9}));
			batches.getDatas().put(raftAbba, b);
			rocks.commitDecide("127.0.0.1", 1, batches);
			// 移除缓存并开启拦截，迫使 redoDaemon 走 openBucket -> manager.lock()
			agents.remove(raftAbba);
			firstOpen.set(false);

			// 通过真正的 redoDaemon 调度一次 redo，确保 redoDaemon 进入 busy 状态后再并发调用 manager.stop()
			var fastRedo = CommitRocks.class.getDeclaredMethod("scheduleFastRedo");
			fastRedo.setAccessible(true);
			fastRedo.invoke(rocks);
			Assertions.assertTrue(inOpenBucket.await(5, java.util.concurrent.TimeUnit.SECONDS),
					"redoDaemon must enter openBucket");

			var stopDone = new java.util.concurrent.CountDownLatch(1);
			var stopThread = new Thread(() -> {
				try {
					abbaMgr.stop();
				} catch (Throwable ignored) {
				} finally {
					stopDone.countDown();
				}
			}, "r5-abba-stop");
			stopThread.start();
			// 给 stopThread 一点时间进入 commit.stop() -> redoDaemon.stop()
			Thread.sleep(100);
			proceedOpenBucket.countDown();
			Assertions.assertTrue(stopDone.await(3, java.util.concurrent.TimeUnit.SECONDS),
					"R5 P1-2: Dbh2AgentManager.stop() must NOT hold manager lock across commit.stop() -> redoDaemon.stop()");
			stopThread.join(5000);
		} finally {
			proceedOpenBucket.countDown();
			try {
				abbaMgr.stop();
			} catch (Throwable ignored) {
			}
		}
	}

	@Test
	void testRound6MidDispatchDrainCommitAcceptorNoNpeReloadUnlockAndSameTxFenceSeq(@TempDir Path tempDir) throws Exception {
		Task.tryInitThreadPool();

		// 1. R6 P1-10: 多桶派发中途第 2 桶 openBucket 抛错时，必须先排空已发出的第 1 桶 PrepareBatch 再执行 undoBatch
		var raft1 = """
				<?xml version="1.0" encoding="utf-8"?>
				<raft Name="">
					<node Host="127.0.0.1" Port="19470"/>
					<node Host="127.0.0.1" Port="19471"/>
					<node Host="127.0.0.1" Port="19472"/>
				</raft>
				""";
		var raft2 = """
				<?xml version="1.0" encoding="utf-8"?>
				<raft Name="">
					<node Host="127.0.0.1" Port="19473"/>
					<node Host="127.0.0.1" Port="19474"/>
					<node Host="127.0.0.1" Port="19475"/>
				</raft>
				""";
		var b1Prepared = new java.util.concurrent.atomic.AtomicBoolean(false);
		var undoSawB1Prepared = new java.util.concurrent.atomic.AtomicBoolean(false);
		var b1Agent = new Dbh2Agent(raft1) {
			@Override
			public Zeze.Util.TaskCompletionSourceX<Zeze.Raft.RaftRpc<BPrepareBatch.Data, Zeze.Builtin.Dbh2.BRefused.Data>> prepareBatch(
					BPrepareBatch.Data batch) {
				var tcs = new Zeze.Util.TaskCompletionSourceX<Zeze.Raft.RaftRpc<BPrepareBatch.Data, Zeze.Builtin.Dbh2.BRefused.Data>>();
				var rpc = new Zeze.Builtin.Dbh2.PrepareBatch(batch);
				new Thread(() -> {
					try {
						Thread.sleep(120);
					} catch (InterruptedException ignored) {
						Thread.currentThread().interrupt();
					}
					b1Prepared.set(true);
					tcs.setResult(rpc);
				}, "r6-b1-prepare").start();
				return tcs;
			}

			@Override
			public Zeze.Util.TaskCompletionSource<Zeze.Raft.RaftRpc<Zeze.Builtin.Dbh2.BBatchTid.Data, Zeze.Transaction.EmptyBean.Data>> undoBatch(
					long tid) {
				undoSawB1Prepared.set(b1Prepared.get());
				var tcs = new Zeze.Util.TaskCompletionSourceX<Zeze.Raft.RaftRpc<Zeze.Builtin.Dbh2.BBatchTid.Data, Zeze.Transaction.EmptyBean.Data>>();
				tcs.setResult(new Zeze.Builtin.Dbh2.UndoBatch());
				return tcs;
			}
		};

		var priorHome = System.getProperty("Dbh2CommitRocksHome");
		System.setProperty("Dbh2CommitRocksHome", tempDir.resolve("CommitRocksR6Drain").toString());
		Dbh2AgentManager mgr;
		try {
			mgr = new Dbh2AgentStubSupport.SequencedManager(new Zeze.Config(), 898) {
				@Override
				public Dbh2Agent openBucket(String raftConfig) {
					if (raft2.equals(raftConfig))
						throw new IllegalStateException("simulated mid-dispatch openBucket failure");
					return super.openBucket(raftConfig);
				}
			};
		} finally {
			if (priorHome != null)
				System.setProperty("Dbh2CommitRocksHome", priorHome);
			else
				System.clearProperty("Dbh2CommitRocksHome");
		}
		try {
			@SuppressWarnings("unchecked")
			var agents = (java.util.concurrent.ConcurrentHashMap<String, Dbh2Agent>)readPrivateField(mgr, "agents");
			agents.put(raft1, b1Agent);
			var commit = (Commit)readPrivateField(mgr, "commit");
			var rocks = java.util.Objects.requireNonNull(commit.getRocks());

			var batches = new Zeze.Builtin.Dbh2.Commit.BPrepareBatches.Data();
			var d1 = new BPrepareBatch.Data("", "db", "tRole", null);
			d1.getBatch().getPuts().put(new Binary(new byte[]{1}), new Binary(new byte[]{1}));
			var d2 = new BPrepareBatch.Data("", "db", "tRole", null);
			d2.getBatch().getPuts().put(new Binary(new byte[]{2}), new Binary(new byte[]{2}));
			batches.getDatas().put(raft1, d1);
			batches.getDatas().put(raft2, d2);

			Assertions.assertThrows(RuntimeException.class,
					() -> rocks.prepare("127.0.0.1", 1, CommitRocks.buildTransactionState(batches), batches, null));
			Assertions.assertTrue(b1Prepared.get(),
					"R6 P1-10: Already-dispatched bucket 1 PrepareBatch must be awaited before rollback");
			Assertions.assertTrue(undoSawB1Prepared.get(),
					"R6 P1-10: UndoBatch must NOT race ahead of already-dispatched bucket 1 PrepareBatch");

			// 2. R6 P1-11: reload() 锁外执行 Master RPC，停机期间 stop() 绝不可被阻塞在管理器锁上
			var inGetBuckets = new java.util.concurrent.CountDownLatch(1);
			var releaseGetBuckets = new java.util.concurrent.CountDownLatch(1);
			var blockingMaster = new Zeze.Dbh2.Master.MasterAgent(new Zeze.Config()) {
				@Override
				public Zeze.Dbh2.Master.MasterTable.Data getBuckets(String databaseName, String tableName) {
					inGetBuckets.countDown();
					try {
						releaseGetBuckets.await(5, java.util.concurrent.TimeUnit.SECONDS);
					} catch (InterruptedException ignored) {
						Thread.currentThread().interrupt();
					}
					return new Zeze.Dbh2.Master.MasterTable.Data();
				}
			};
			var reloadThread = new Thread(() -> {
				try {
					mgr.reload(blockingMaster, "127.0.0.1_1", "db", "tRole");
				} catch (Throwable ignored) {
				}
			}, "r6-reload-unlock");
			reloadThread.start();
			Assertions.assertTrue(inGetBuckets.await(5, java.util.concurrent.TimeUnit.SECONDS));

			// 3. R6 P1-9: stop() 后清空 manager.commit 字段，但 Commit.commitServiceAcceptor() 自身不因 manager.commit==null 抛 NPE，
			//    且 mgr.commit(...) 抛明确的 IllegalStateException 而非 NullPointerException
			var stopDone = new java.util.concurrent.CountDownLatch(1);
			var stopThread = new Thread(() -> {
				try {
					mgr.stop();
				} catch (Throwable ignored) {
				} finally {
					stopDone.countDown();
				}
			}, "r6-stop-vs-reload");
			stopThread.start();
			try {
				Assertions.assertTrue(stopDone.await(3, java.util.concurrent.TimeUnit.SECONDS),
						"R6 P1-11: Dbh2AgentManager.stop() must NOT stall on reload() Master RPC");
				Assertions.assertThrows(IllegalStateException.class, () -> mgr.commit(batches),
						"R6 P1-9: Stopped manager.commit() must throw IllegalStateException, not NPE");
			} finally {
				releaseGetBuckets.countDown();
				reloadThread.join(5000);
				stopThread.join(5000);
			}
		} finally {
			try {
				mgr.stop();
			} catch (Throwable ignored) {
			}
		}

		// 4. R6 P2-5: Dbh2Transaction 同事务重复 checkAndAdvanceFence 不得接受回退或重复 nextSeq
		var dbConf = new Zeze.Config.DatabaseConf();
		dbConf.setDatabaseType(Zeze.Config.DbType.Dbh2);
		dbConf.setDatabaseUrl("dbh2://127.0.0.1:1/test");
		var priorHome2 = System.getProperty("Dbh2CommitRocksHome");
		System.setProperty("Dbh2CommitRocksHome", tempDir.resolve("CommitRocksR6Seq").toString());
		Dbh2AgentManager fakeMgr;
		try {
			fakeMgr = new Dbh2AgentStubSupport.SequencedManager(new Zeze.Config(), 899) {
				@Override
				public Zeze.Dbh2.Master.MasterAgent openDatabase(String masterName, String databaseName) {
					return null;
				}

				@Override
				public String locateBucket(Zeze.Dbh2.Master.MasterAgent masterAgent, String masterName,
										   String databaseName, String tableName, Binary key) {
					return "bucket-1";
				}
			};
		} finally {
			if (priorHome2 != null)
				System.setProperty("Dbh2CommitRocksHome", priorHome2);
			else
				System.clearProperty("Dbh2CommitRocksHome");
		}
		var dbh2Db = new Zeze.Dbh2.Database(null, fakeMgr, dbConf);
		try (var tx = (Zeze.Dbh2.Database.Dbh2Transaction)dbh2Db.beginTransaction()) {
			var k = LeaseFence.encodeKvFenceKey("dep-r6-seq", 10L, 0);
			tx.replaceGuarded(LeaseFence.TABLE_NAME, k,
					LeaseFence.encodeKvFenceValue(LeaseFence.STATE_ACTIVE, 2L), AbstractDbh2.eFenceAdvanceActive);
			Assertions.assertThrows(LeaseFence.FenceRejectedException.class,
					() -> tx.replaceGuarded(LeaseFence.TABLE_NAME, k,
							LeaseFence.encodeKvFenceValue(LeaseFence.STATE_ACTIVE, 2L), AbstractDbh2.eFenceAdvanceActive),
					"R6 P2-5: Same-tx duplicate nextSeq must throw FenceRejectedException");
			Assertions.assertThrows(LeaseFence.FenceRejectedException.class,
					() -> tx.replaceGuarded(LeaseFence.TABLE_NAME, k,
							LeaseFence.encodeKvFenceValue(LeaseFence.STATE_ACTIVE, 1L), AbstractDbh2.eFenceAdvanceActive),
					"R6 P2-5: Same-tx regressive nextSeq must throw FenceRejectedException");
			Assertions.assertThrows(LeaseFence.FenceRejectedException.class,
					() -> tx.replaceGuarded(LeaseFence.TABLE_NAME, k,
							LeaseFence.encodeKvFenceValue(LeaseFence.STATE_ACTIVE, 3L), AbstractDbh2.eFenceAdvanceActive),
					"Same-tx second checkAndAdvanceFence on identical slot must throw FenceRejectedException to prevent skipping first nextSeq");
		} finally {
			fakeMgr.stop();
		}

		// 5. R7 P2-5: Commit.stop() 清空 volatile rocks 后，并发 ProcessQueryRequest 必须抛 IllegalStateException 而非 NPE
		var priorHome3 = System.getProperty("Dbh2CommitRocksHome");
		System.setProperty("Dbh2CommitRocksHome", tempDir.resolve("CommitRocksR7Query").toString());
		Dbh2AgentManager qMgr;
		try {
			qMgr = new Dbh2AgentStubSupport.SequencedManager(new Zeze.Config(), 900);
		} finally {
			if (priorHome3 != null)
				System.setProperty("Dbh2CommitRocksHome", priorHome3);
			else
				System.clearProperty("Dbh2CommitRocksHome");
		}
		var qCommit = (Commit)readPrivateField(qMgr, "commit");
		qMgr.stop();
		var queryRpc = new Zeze.Builtin.Dbh2.Commit.Query();
		queryRpc.Argument.setTid(12345L);
		Assertions.assertThrows(IllegalStateException.class, () -> qCommit.ProcessQueryRequest(queryRpc),
				"R7 P2-5: Commit.ProcessQueryRequest after stop() must throw IllegalStateException, not NPE");
	}

	@Test
	void testSplitFenceSealsLiveBucketAndBlocksStaleSourceTermAndUndonePendingFinalize(@TempDir Path tempDir) throws Exception {
		Task.tryInitThreadPool();
		var taskOneByOne = new Zeze.Util.TaskOneByOneByKey();
		var raftConfig = buildRaftConfig(allocatePorts(3));
		var db = new RocksDatabase(tempDir.resolve("split_fence_seal").toString());
		var nodes = new ArrayList<Dbh2>();
		for (var nodeCfg : Zeze.Raft.RaftConfig.loadFromString(raftConfig).getNodes().values()) {
			var nodeXml = raftConfig.replaceFirst("<raft ",
					"<raft DbHome=\"" + java.util.regex.Matcher.quoteReplacement(
							tempDir.resolve("sf_" + nodeCfg.getName().replace(':', '_')).toString()) + "\" ");
			nodes.add(new Dbh2(null, nodeCfg.getName(), db,
					Zeze.Raft.RaftConfig.loadFromString(nodeXml), null, taskOneByOne));
		}
		var agent = new Dbh2Agent(raftConfig);
		try {
			RaftBucketTopologySupport.awaitFreshLeader(nodes);
			var leader = nodes.stream().filter(n -> n.getRaft().isLeader()).findFirst().orElseThrow();
			long splitFencedCode = leader.errorCode(AbstractDbh2.eSplitFenced);
			var slotKey = fenceKey("dep-split-seal", 7L, 0);

			// 1. 源桶 Term 2 写入 SplitPut 后推进 maxSplitSourceTerm=2；陈旧源桶 Term 1 的 SplitPut 与 SetBucketMeta 必须返回 eSplitFenced
			var spTerm2 = new Zeze.Builtin.Dbh2.SplitPut();
			spTerm2.Argument.setFromTransaction(true);
			spTerm2.Argument.setSourceTerm(2L);
			spTerm2.Argument.getPuts().put(slotKey, fenceVal(LeaseFence.STATE_ACTIVE, 1L));
			agent.getRaftAgent().sendForWait(spTerm2).await();
			Assertions.assertEquals(0L, spTerm2.getResultCode());

			var spTerm1 = new Zeze.Builtin.Dbh2.SplitPut();
			spTerm1.Argument.setFromTransaction(true);
			spTerm1.Argument.setSourceTerm(1L);
			spTerm1.Argument.getPuts().put(slotKey, fenceVal(LeaseFence.STATE_ACTIVE, 99L));
			agent.getRaftAgent().sendForWait(spTerm1).await();
			Assertions.assertEquals(splitFencedCode, spTerm1.getResultCode(),
					"Stale sourceTerm=1 SplitPut must be fenced after sourceTerm=2");

			var metaTerm2 = new BBucketMeta.Data();
			metaTerm2.setDatabaseName("db");
			metaTerm2.setTableName(LeaseFence.TABLE_NAME);
			metaTerm2.setRaftConfig(raftConfig);
			metaTerm2.setKeyFirst(Binary.Empty);
			metaTerm2.setKeyLast(Binary.Empty);
			metaTerm2.setSourceTerm(2L);
			agent.setBucketMeta(metaTerm2);

			// 非幂等 SetBucketMeta（不同边界）即使携带更高 sourceTerm=3 也必须拒绝
			var badMeta = metaTerm2.copy();
			badMeta.setKeyLast(new Binary(new byte[]{1}));
			badMeta.setSourceTerm(3L);
			var badMetaRpc = new Zeze.Builtin.Dbh2.SetBucketMeta();
			badMetaRpc.Argument = badMeta;
			agent.getRaftAgent().sendForWait(badMetaRpc).await();
			Assertions.assertEquals(splitFencedCode, badMetaRpc.getResultCode(),
					"Non-idempotent SetBucketMeta on already-initialized bucket must be rejected");

			// 2. 桶上线接收首笔客户端 PrepareBatch（写入 STATE_REVOKED）后永久封桶：任何 sourceTerm 的 SplitPut 严禁复活 REVOKED 墓碑
			var revokeBatch = new BPrepareBatch.Data("", "db", LeaseFence.TABLE_NAME, null);
			revokeBatch.getBatch().setTid(501L);
			revokeBatch.getBatch().setFenced(true);
			revokeBatch.getBatch().getPuts().put(slotKey, fenceVal(LeaseFence.STATE_REVOKED, Long.MAX_VALUE));
			var prepF = agent.prepareBatch(revokeBatch);
			prepF.await();
			Assertions.assertEquals(0L, prepF.get().getResultCode());
			agent.commitBatch(501L).await();

			var spAfterLive = new Zeze.Builtin.Dbh2.SplitPut();
			spAfterLive.Argument.setFromTransaction(true);
			spAfterLive.Argument.setSourceTerm(3L);
			spAfterLive.Argument.getPuts().put(slotKey, fenceVal(LeaseFence.STATE_ACTIVE, 1L));
			agent.getRaftAgent().sendForWait(spAfterLive).await();
			Assertions.assertEquals(splitFencedCode, spAfterLive.getResultCode(),
					"Sealed live bucket must reject any SplitPut regardless of sourceTerm");

			var readBack = agent.get("db", LeaseFence.TABLE_NAME, slotKey);
			Assertions.assertTrue(readBack.getKey());
			Assertions.assertEquals(LeaseFence.STATE_REVOKED,
					LeaseFence.decodeKvFenceState(java.util.Objects.requireNonNull(readBack.getValue())),
					"STATE_REVOKED tombstone must never be resurrected by late SplitPut");

			// 3. setupOneShotIfNoTransaction 在 undonePending 非空时不得提前放行收尾，待其清空后触发
			var sm = leader.getStateMachine();
			@SuppressWarnings("unchecked")
			var undoneMap = (java.util.concurrent.ConcurrentHashMap<Long, Object>)readPrivateField(sm, "undonePending");
			var undoneClass = Class.forName("Zeze.Dbh2.Dbh2StateMachine$UndonePending");
			var undoneCtor = undoneClass.getDeclaredConstructor(Dbh2Transaction.class);
			undoneCtor.setAccessible(true);
			var dummyBatch = new Zeze.Builtin.Dbh2.BBatch.Data();
			dummyBatch.setTid(9001L);
			undoneMap.put(9001L, undoneCtor.newInstance(new Dbh2Transaction(dummyBatch)));
			var fired = new java.util.concurrent.atomic.AtomicBoolean();
			try {
				sm.setupOneShotIfNoTransaction(() -> fired.set(true));
				Assertions.assertFalse(fired.get(),
						"Split finalization gate must not fire while undonePending still holds tombstoned txns");
			} finally {
				undoneMap.remove(9001L);
				sm.clearNoTransactionHandle();
			}
			sm.setupOneShotIfNoTransaction(() -> fired.set(true));
			Assertions.assertTrue(fired.get(),
					"Split finalization gate must fire once both transactions and undonePending are empty");

			// 4. sourceTerm<=0 不得绕过 splitSealed：已封桶状态下的 sourceTerm=0/-1 SplitPut 与非幂等 SetBucketMeta 均必须拒绝
			var spZero = new Zeze.Builtin.Dbh2.SplitPut();
			spZero.Argument.setFromTransaction(true);
			spZero.Argument.setSourceTerm(0L);
			spZero.Argument.getPuts().put(slotKey, fenceVal(LeaseFence.STATE_ACTIVE, 1L));
			agent.getRaftAgent().sendForWait(spZero).await();
			Assertions.assertEquals(splitFencedCode, spZero.getResultCode(),
					"Sealed bucket must reject SplitPut with sourceTerm=0");

			var spNeg = new Zeze.Builtin.Dbh2.SplitPut();
			spNeg.Argument.setFromTransaction(true);
			spNeg.Argument.setSourceTerm(-1L);
			spNeg.Argument.getPuts().put(slotKey, fenceVal(LeaseFence.STATE_ACTIVE, 1L));
			agent.getRaftAgent().sendForWait(spNeg).await();
			Assertions.assertEquals(splitFencedCode, spNeg.getResultCode(),
					"Bucket must reject SplitPut with negative sourceTerm");

			var badMetaZero = metaTerm2.copy();
			badMetaZero.setKeyLast(new Binary(new byte[]{2}));
			badMetaZero.setSourceTerm(0L);
			var badMetaZeroRpc = new Zeze.Builtin.Dbh2.SetBucketMeta();
			badMetaZeroRpc.Argument = badMetaZero;
			agent.getRaftAgent().sendForWait(badMetaZeroRpc).await();
			Assertions.assertEquals(splitFencedCode, badMetaZeroRpc.getResultCode(),
					"Sealed/initialized bucket must reject non-idempotent SetBucketMeta with sourceTerm=0");

			// 5. apply 阶段确定性处理 Lockey 冲突：绝不触发 fatalKill，返回确定性错误码，首笔提交后次笔正常成功
			var conflictKey = fenceKey("dep-apply-lock-conflict", 8L, 0);
			var firstBatch = new Zeze.Builtin.Dbh2.BBatch.Data();
			firstBatch.setTid(9101L);
			firstBatch.setFenced(true);
			firstBatch.getPuts().put(conflictKey, fenceVal(LeaseFence.STATE_ACTIVE, 1L));
			Assertions.assertEquals(0L, sm.prepareBatch(firstBatch));
			var secondBatch = new Zeze.Builtin.Dbh2.BBatch.Data();
			secondBatch.setTid(9102L);
			secondBatch.setFenced(true);
			secondBatch.getPuts().put(conflictKey, fenceVal(LeaseFence.STATE_REVOKED, Long.MAX_VALUE));
			Assertions.assertEquals(Zeze.Transaction.Procedure.Exception, sm.prepareBatch(secondBatch),
					"Apply-time Lockey conflict must deterministically return Procedure.Exception instead of fatalKill");
			Assertions.assertNull(sm.getTransactions().get(9102L));
			sm.commitBatch(9101L);
			Assertions.assertEquals(0L, sm.prepareBatch(secondBatch),
					"After first txn commits and releases Lockey, second txn must succeed");
			sm.commitBatch(9102L);

			// 6. takeNoTransactionHandle 按波次精确引用原子摘除，防并发双发与旧定时器误抢新波次回调
			var dummyUndone = new Zeze.Builtin.Dbh2.BBatch.Data();
			dummyUndone.setTid(9103L);
			undoneMap.put(9103L, undoneCtor.newInstance(new Dbh2Transaction(dummyUndone)));
			try {
				Runnable wave1 = () -> {};
				Runnable staleWave = () -> {};
				Assertions.assertTrue(sm.setupOneShotIfNoTransaction(wave1),
						"setupOneShotIfNoTransaction must return true when queued behind active/undone txn");
				Assertions.assertFalse(sm.takeNoTransactionHandle(staleWave),
						"Stale timer referencing another wave handle must NOT steal active handle");
				Assertions.assertTrue(sm.takeNoTransactionHandle(wave1),
						"Matching wave handle must atomically claim pending callback");
				Assertions.assertFalse(sm.takeNoTransactionHandle(wave1),
						"Second takeNoTransactionHandle must return false to prevent duplicate endSplit0");
			} finally {
				undoneMap.remove(9103L);
				sm.clearNoTransactionHandle();
			}
			var immediateRan = new java.util.concurrent.atomic.AtomicBoolean(false);
			Assertions.assertFalse(sm.setupOneShotIfNoTransaction(() -> immediateRan.set(true)),
					"setupOneShotIfNoTransaction must return false when executed immediately");
			Assertions.assertTrue(immediateRan.get(), "Immediate callback must run when no txn pending");
			// 7. endSplit / endMove 在 apply 阶段遇活跃 transactions 时必须确定性拒绝（返回 false / RaftRetry）且保留数据与 splitSyncQueue
			var guardBatch = new Zeze.Builtin.Dbh2.BBatch.Data();
			guardBatch.setTid(9104L);
			guardBatch.getPuts().put(conflictKey, fenceVal(LeaseFence.STATE_ACTIVE, 1L));
			Assertions.assertEquals(0L, sm.prepareBatch(guardBatch));
			try {
				var curMeta = java.util.Objects.requireNonNull(sm.getBucket().getBucketMeta());
				var splitFrom = curMeta.copy();
				var splitTo = curMeta.copy();
				var endSplitLog = new LogEndSplit(splitFrom, splitTo, sm.getSplitSyncSeq());
				endSplitLog.apply(null, sm);
				Assertions.assertEquals(Zeze.Transaction.Procedure.RaftRetry, endSplitLog.getApplyResultCode(),
						"LogEndSplit must deterministically reject with RaftRetry while active transactions exist");
				var endMoveLog = new LogEndMove(splitTo, sm.getSplitSyncSeq());
				endMoveLog.apply(null, sm);
				Assertions.assertEquals(Zeze.Transaction.Procedure.RaftRetry, endMoveLog.getApplyResultCode(),
						"LogEndMove must deterministically reject with RaftRetry while active transactions exist");
				Assertions.assertNotEquals(Bucket.DeadBucketMetaBound, sm.getBucket().getBucketMeta().getKeyFirst(),
						"Rejected LogEndMove must NOT mark bucket dead");
			} finally {
				sm.undoBatch(9104L, false);
			}
		} finally {
			RaftBucketTopologySupport.stopBucket(nodes, agent, db);
		}
	}

	private static Object readPrivateField(Object obj, String name) throws Exception {
		Class<?> c = obj.getClass();
		while (c != null) {
			try {
				var f = c.getDeclaredField(name);
				f.setAccessible(true);
				return f.get(obj);
			} catch (NoSuchFieldException ignored) {
				c = c.getSuperclass();
			}
		}
		throw new NoSuchFieldException(name);
	}
}
