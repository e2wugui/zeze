package Zeze.Dbh2;

import java.net.ServerSocket;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import Zeze.Builtin.Dbh2.BBatch;
import Zeze.Builtin.Dbh2.BBatchTid;
import Zeze.Builtin.Dbh2.BBucketMeta;
import Zeze.Builtin.Dbh2.BPrepareBatch;
import Zeze.Builtin.Dbh2.Commit.BPrepareBatches;
import Zeze.Builtin.Dbh2.Commit.Resolve;
import Zeze.Builtin.Dbh2.CommitBatch;
import Zeze.Builtin.Dbh2.ImportBatch;
import Zeze.Builtin.Dbh2.Master.BMigrationPlan;
import Zeze.Builtin.Dbh2.PrepareBatch;
import Zeze.Builtin.Dbh2.UndoBatch;
import Zeze.Config;
import Zeze.Net.Binary;
import Zeze.Raft.RaftRpc;
import Zeze.Transaction.EmptyBean;
import Zeze.Transaction.LeaseFence;
import Zeze.Transaction.Procedure;
import Zeze.Util.RocksDatabase;
import Zeze.Util.Task;
import Zeze.Util.TaskCompletionSource;
import Zeze.Util.TaskCompletionSourceX;
import Zeze.Util.TaskOneByOneByKey;
import harness.Fast;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/**
 * Dbh2 桶级范式 D 租约栅栏、CommitRocks 有序提交/排空/停机无死锁及导入栅栏测试。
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

	private static long prepareAndCommit(Dbh2Agent agent, long bucketId, long epoch, long tid, Binary key, Binary val, int guardMode) {
		var req = new BPrepareBatch.Data("", "db", LeaseFence.TABLE_NAME, bucketId, epoch, null);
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

	private static CommitRocks newCommitRocks(Path home, CommitRocks.CoordinatorHost host, int serverId) throws Exception {
		var priorHome = System.getProperty("Dbh2CommitRocksHome");
		System.setProperty("Dbh2CommitRocksHome", home.toString());
		try {
			return new CommitRocks(host, serverId);
		} finally {
			if (priorHome != null)
				System.setProperty("Dbh2CommitRocksHome", priorHome);
			else
				System.clearProperty("Dbh2CommitRocksHome");
		}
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
			RaftBucketTopologySupport.initServingBucket(agent, "db", LeaseFence.TABLE_NAME, 1L, 1L);

			long rejectedCode = agent.errorCode(AbstractDbh2.eFenceRejected);
			long tid = 1;

			// 1. 未激活槽位执行 advance 必须被 eFenceRejected 拒绝
			var k0 = fenceKey("dep-a", 10L, 0);
			Assertions.assertEquals(rejectedCode,
					prepareAndCommit(agent, 1L, 1L, tid++, k0, fenceVal(LeaseFence.STATE_ACTIVE, 1L), AbstractDbh2.eFenceAdvanceActive));

			// 2. 激活槽位 -> 严格单调推进 seq=1, seq=2 -> 拒绝倒退/重复 seq=2, seq=1
			Assertions.assertEquals(0,
					prepareAndCommit(agent, 1L, 1L, tid++, k0, fenceVal(LeaseFence.STATE_ACTIVE, 0L), AbstractDbh2.eFenceActivateIfAbsent));
			Assertions.assertEquals(0,
					prepareAndCommit(agent, 1L, 1L, tid++, k0, fenceVal(LeaseFence.STATE_ACTIVE, 1L), AbstractDbh2.eFenceAdvanceActive));
			Assertions.assertEquals(0,
					prepareAndCommit(agent, 1L, 1L, tid++, k0, fenceVal(LeaseFence.STATE_ACTIVE, 2L), AbstractDbh2.eFenceAdvanceActive));
			Assertions.assertEquals(rejectedCode,
					prepareAndCommit(agent, 1L, 1L, tid++, k0, fenceVal(LeaseFence.STATE_ACTIVE, 2L), AbstractDbh2.eFenceAdvanceActive));
			Assertions.assertEquals(rejectedCode,
					prepareAndCommit(agent, 1L, 1L, tid++, k0, fenceVal(LeaseFence.STATE_ACTIVE, 1L), AbstractDbh2.eFenceAdvanceActive));

			// 3. 重复 activate 不得重置 seq=2 回 0
			Assertions.assertEquals(0,
					prepareAndCommit(agent, 1L, 1L, tid++, k0, fenceVal(LeaseFence.STATE_ACTIVE, 0L), AbstractDbh2.eFenceActivateIfAbsent));
			var stored0 = agent.get("db", LeaseFence.TABLE_NAME, k0, 1L, 1L);
			Assertions.assertEquals(Dbh2Agent.GetStatus.OK, stored0.status());
			Assertions.assertNotNull(stored0.value());
			Assertions.assertEquals(LeaseFence.STATE_ACTIVE, LeaseFence.decodeKvFenceState(stored0.value()));
			Assertions.assertEquals(2L, LeaseFence.decodeKvFenceSeq(stored0.value()));

			// 4. 在途 PrepareBatch 持有 Lockey：并发吊销冲突，提交后吊销成功并永久阻断后续 advance
			long inFlightTid = tid++;
			var inFlightReq = new BPrepareBatch.Data("", "db", LeaseFence.TABLE_NAME, 1L, 1L, null);
			inFlightReq.getBatch().setTid(inFlightTid);
			inFlightReq.getBatch().getPuts().put(k0, fenceVal(LeaseFence.STATE_ACTIVE, 3L));
			inFlightReq.getBatch().getFenceGuards().put(k0, AbstractDbh2.eFenceAdvanceActive);
			var inFlightFuture = agent.prepareBatch(inFlightReq);
			inFlightFuture.await();
			Assertions.assertEquals(0, inFlightFuture.get().getResultCode());

			var revokeWhileInFlight = new BPrepareBatch.Data("", "db", LeaseFence.TABLE_NAME, 1L, 1L, null);
			revokeWhileInFlight.getBatch().setTid(tid++);
			revokeWhileInFlight.getBatch().getPuts().put(k0, fenceVal(LeaseFence.STATE_REVOKED, Long.MAX_VALUE));
			var rf1 = agent.prepareBatch(revokeWhileInFlight);
			rf1.await();
			Assertions.assertNotEquals(0, rf1.get().getResultCode());

			var cf = agent.commitBatch(inFlightTid);
			cf.await();
			Assertions.assertEquals(0, cf.get().getResultCode());

			Assertions.assertEquals(0,
					prepareAndCommit(agent, 1L, 1L, tid++, k0, fenceVal(LeaseFence.STATE_REVOKED, Long.MAX_VALUE), 0));
			Assertions.assertEquals(rejectedCode,
					prepareAndCommit(agent, 1L, 1L, tid++, k0, fenceVal(LeaseFence.STATE_ACTIVE, 4L), AbstractDbh2.eFenceAdvanceActive));

			// 5. 先吊销后激活（墓碑保护）
			var k1 = fenceKey("dep-a", 10L, 1);
			Assertions.assertEquals(0,
					prepareAndCommit(agent, 1L, 1L, tid++, k1, fenceVal(LeaseFence.STATE_REVOKED, Long.MAX_VALUE), 0));
			Assertions.assertEquals(0,
					prepareAndCommit(agent, 1L, 1L, tid++, k1, fenceVal(LeaseFence.STATE_ACTIVE, 0L), AbstractDbh2.eFenceActivateIfAbsent));
			var stored1 = agent.get("db", LeaseFence.TABLE_NAME, k1, 1L, 1L);
			Assertions.assertEquals(Dbh2Agent.GetStatus.OK, stored1.status());
			Assertions.assertNotNull(stored1.value());
			Assertions.assertEquals(LeaseFence.STATE_REVOKED, LeaseFence.decodeKvFenceState(stored1.value()));
			Assertions.assertEquals(rejectedCode,
					prepareAndCommit(agent, 1L, 1L, tid++, k1, fenceVal(LeaseFence.STATE_ACTIVE, 1L), AbstractDbh2.eFenceAdvanceActive));
		} finally {
			RaftBucketTopologySupport.stopBucket(nodes, agent, database);
		}
	}

	@Test
	void testSharedFloorLockAllowsConcurrentActivate(@TempDir Path tempDir) throws Exception {
		Task.tryInitThreadPool();
		var raftConfigFence = buildRaftConfig(allocatePorts(3));
		var dbFence = new RocksDatabase(tempDir.resolve("fence_shared_lock").toString());
		var taskOneByOne = new TaskOneByOneByKey();
		var fenceNodes = RaftBucketTopologySupport.startBucket(dbFence, raftConfigFence, tempDir, taskOneByOne);
		var fenceAgent = new Dbh2Agent(raftConfigFence);
		try {
			RaftBucketTopologySupport.awaitFreshLeader(fenceNodes);
			RaftBucketTopologySupport.initServingBucket(fenceAgent, "db", LeaseFence.TABLE_NAME, 1L, 1L);

			var floorKey = new Binary(LeaseFence.encodeKvFloorKey("dep-shared"));
			var floorCheck = new Binary(LeaseFence.encodeKvFenceValue(LeaseFence.STATE_FLOOR, 10L));
			var slot0 = fenceKey("dep-shared", 10L, 0);
			var slot1 = fenceKey("dep-shared", 10L, 1);

			var act0 = new BPrepareBatch.Data("", "db", LeaseFence.TABLE_NAME, 1L, 1L, null);
			act0.getBatch().setTid(10L);
			act0.getBatch().getPuts().put(floorKey, floorCheck);
			act0.getBatch().getFenceGuards().put(floorKey, AbstractDbh2.eFenceCheckFloor);
			act0.getBatch().getPuts().put(slot0, fenceVal(LeaseFence.STATE_ACTIVE, 0L));
			act0.getBatch().getFenceGuards().put(slot0, AbstractDbh2.eFenceActivateIfAbsent);
			var f0 = fenceAgent.prepareBatch(act0);
			f0.await();
			Assertions.assertEquals(0, f0.get().getResultCode());

			// 第二笔并发 activateFenceSlot 同样检查 floorKey：共享读锁放行
			var act1 = new BPrepareBatch.Data("", "db", LeaseFence.TABLE_NAME, 1L, 1L, null);
			act1.getBatch().setTid(11L);
			act1.getBatch().getPuts().put(floorKey, floorCheck);
			act1.getBatch().getFenceGuards().put(floorKey, AbstractDbh2.eFenceCheckFloor);
			act1.getBatch().getPuts().put(slot1, fenceVal(LeaseFence.STATE_ACTIVE, 0L));
			act1.getBatch().getFenceGuards().put(slot1, AbstractDbh2.eFenceActivateIfAbsent);
			var f1 = fenceAgent.prepareBatch(act1);
			f1.await();
			Assertions.assertEquals(0, f1.get().getResultCode(),
					"Concurrent eFenceCheckFloor activations must share floorKey read lock");

			// 并发 eFenceAdvanceFloor 必须被在途共享读锁排斥
			var adv = new BPrepareBatch.Data("", "db", LeaseFence.TABLE_NAME, 1L, 1L, null);
			adv.getBatch().setTid(12L);
			adv.getBatch().getPuts().put(floorKey, new Binary(LeaseFence.encodeKvFenceValue(LeaseFence.STATE_FLOOR, 20L)));
			adv.getBatch().getFenceGuards().put(floorKey, AbstractDbh2.eFenceAdvanceFloor);
			var fAdv = fenceAgent.prepareBatch(adv);
			fAdv.await();
			Assertions.assertNotEquals(0, fAdv.get().getResultCode(),
					"eFenceAdvanceFloor must be mutually excluded while eFenceCheckFloor holds shared lock");

			fenceAgent.commitBatch(10L).await();
			fenceAgent.commitBatch(11L).await();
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
		var bizCommitSent = new CountDownLatch(1);
		var bizCommitGate = new TaskCompletionSourceX<RaftRpc<BBatchTid.Data, EmptyBean.Data>>();
		var fenceCommitSent = new AtomicInteger();

		var bizAgent = new Dbh2Agent(raftBiz) {
			@Override
			public TaskCompletionSourceX<RaftRpc<BPrepareBatch.Data, EmptyBean.Data>> prepareBatch(BPrepareBatch.Data batch) {
				var tcs = new TaskCompletionSourceX<RaftRpc<BPrepareBatch.Data, EmptyBean.Data>>();
				tcs.setResult(new PrepareBatch(batch));
				return tcs;
			}

			@Override
			public TaskCompletionSource<RaftRpc<BBatchTid.Data, EmptyBean.Data>> commitBatch(long tid) {
				bizCommitSent.countDown();
				return bizCommitGate;
			}
		};
		var fenceAgent = new Dbh2Agent(raftFence) {
			@Override
			public TaskCompletionSourceX<RaftRpc<BPrepareBatch.Data, EmptyBean.Data>> prepareBatch(BPrepareBatch.Data batch) {
				var tcs = new TaskCompletionSourceX<RaftRpc<BPrepareBatch.Data, EmptyBean.Data>>();
				tcs.setResult(new PrepareBatch(batch));
				return tcs;
			}

			@Override
			public TaskCompletionSource<RaftRpc<BBatchTid.Data, EmptyBean.Data>> commitBatch(long tid) {
				fenceCommitSent.incrementAndGet();
				var tcs = new TaskCompletionSourceX<RaftRpc<BBatchTid.Data, EmptyBean.Data>>();
				tcs.setResult(new CommitBatch());
				return tcs;
			}
		};

		var agents = Map.of(raftBiz, bizAgent, raftFence, fenceAgent);
		try (var host = new Dbh2AgentStubSupport.SequencedCoordinatorHost() {
			@Override
			public Dbh2Agent openBucket(String raftConfig) {
				return agents.get(raftConfig);
			}
		}) {
			var rocks = newCommitRocks(tempDir.resolve("CommitRocksOrdered"), host, 891);
			try {
				var batches = new BPrepareBatches.Data();
				var bizBatch = new BPrepareBatch.Data("", "db", "tRole", 1L, 1L, null);
				bizBatch.getBatch().setFenced(true);
				bizBatch.getBatch().getPuts().put(new Binary(new byte[]{1}), new Binary(new byte[]{2}));
				var fenceBatch = new BPrepareBatch.Data("", "db", LeaseFence.TABLE_NAME, 2L, 1L, null);
				fenceBatch.getBatch().setFenced(true);
				var fk = fenceKey("dep-ord", 1L, 0);
				fenceBatch.getBatch().getPuts().put(fk, fenceVal(LeaseFence.STATE_ACTIVE, 1L));
				fenceBatch.getBatch().getFenceGuards().put(fk, AbstractDbh2.eFenceAdvanceActive);
				batches.getDatas().put(raftBiz, bizBatch);
				batches.getDatas().put(raftFence, fenceBatch);

				var commitErr = new AtomicReference<Throwable>();
				var commitDone = new CountDownLatch(1);
				new Thread(() -> {
					try {
						rocks.commitDeliver(rocks.commitDecide("127.0.0.1", 1, batches));
					} catch (Throwable ex) {
						commitErr.set(ex);
					} finally {
						commitDone.countDown();
					}
				}, "dbh2-ordered-commit").start();

				Assertions.assertTrue(bizCommitSent.await(5, TimeUnit.SECONDS),
						"Business bucket commitBatch must be dispatched first");
				Thread.sleep(150);
				Assertions.assertEquals(0, fenceCommitSent.get(),
						"Fence bucket commitBatch MUST NOT be sent before business bucket commit finishes");

				bizCommitGate.setResult(new CommitBatch());
				Assertions.assertTrue(commitDone.await(5, TimeUnit.SECONDS));
				Assertions.assertNull(commitErr.get(), () -> "Ordered commit failed: " + commitErr.get());
				Assertions.assertEquals(1, fenceCommitSent.get(),
						"Fence bucket commitBatch must be sent after business bucket commit completes");
			} finally {
				rocks.close();
				bizAgent.close();
				fenceAgent.close();
			}
		}
	}

	@Test
	void testCommitDeliverFailureAndDuplicateTidRollback(@TempDir Path tempDir) throws Exception {
		Task.tryInitThreadPool();
		var raftFail = """
				<?xml version="1.0" encoding="utf-8"?>
				<raft Name="">
					<node Host="127.0.0.1" Port="19430"/>
					<node Host="127.0.0.1" Port="19431"/>
					<node Host="127.0.0.1" Port="19432"/>
				</raft>
				""";
		var failMode = new AtomicInteger(0); // 0=commit fail, 1=prepare duplicateTid
		var undoCalled = new AtomicInteger();
		var failAgent = new Dbh2Agent(raftFail) {
			@Override
			public TaskCompletionSourceX<RaftRpc<BPrepareBatch.Data, EmptyBean.Data>> prepareBatch(BPrepareBatch.Data batch) {
				var tcs = new TaskCompletionSourceX<RaftRpc<BPrepareBatch.Data, EmptyBean.Data>>();
				var rpc = new PrepareBatch(batch);
				if (failMode.get() == 1)
					rpc.setResultCode(errorCode(AbstractDbh2.eDuplicateTid));
				tcs.setResult(rpc);
				return tcs;
			}

			@Override
			public TaskCompletionSource<RaftRpc<BBatchTid.Data, EmptyBean.Data>> commitBatch(long tid) {
				var tcs = new TaskCompletionSourceX<RaftRpc<BBatchTid.Data, EmptyBean.Data>>();
				var rpc = new CommitBatch();
				rpc.setResultCode(Procedure.CancelException);
				tcs.setResult(rpc);
				return tcs;
			}

			@Override
			public TaskCompletionSource<RaftRpc<BBatchTid.Data, EmptyBean.Data>> undoBatch(long tid) {
				undoCalled.incrementAndGet();
				var tcs = new TaskCompletionSourceX<RaftRpc<BBatchTid.Data, EmptyBean.Data>>();
				tcs.setResult(new UndoBatch());
				return tcs;
			}
		};

		try (var host = new Dbh2AgentStubSupport.SequencedCoordinatorHost() {
			@Override
			public Dbh2Agent openBucket(String raftConfig) {
				return failAgent;
			}
		}) {
			var rocks = newCommitRocks(tempDir.resolve("CommitRocksFail"), host, 893);
			try {
				var batches = new BPrepareBatches.Data();
				var b = new BPrepareBatch.Data("", "db", "tRole", 1L, 1L, null);
				b.getBatch().getPuts().put(new Binary(new byte[]{1}), new Binary(new byte[]{2}));
				batches.getDatas().put(raftFail, b);

				// 1. commitDeliver 失败必须抛错并保留 eCommitting 供 redo
				var decision = rocks.commitDecide("127.0.0.1", 1, batches);
				Assertions.assertThrows(RuntimeException.class, () -> rocks.commitDeliver(decision));
				Assertions.assertNotNull(rocks.queryForTest(decision.tid));

				// 2. Prepare 遇 eDuplicateTid 必须失败并触发 undoBatch
				failMode.set(1);
				Assertions.assertThrows(RuntimeException.class, () -> rocks.commitDecide("127.0.0.1", 1, batches));
				Assertions.assertTrue(undoCalled.get() >= 1);
			} finally {
				rocks.close();
				failAgent.close();
			}
		}
	}

	@Test
	void testPrepareDeadlineDrainAndMidDispatchRollbackAndCloseNoAbba(@TempDir Path tempDir) throws Exception {
		Task.tryInitThreadPool();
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

		// 1. 多桶派发中途第 2 桶 openBucket 抛错时，必须先排空已发出的第 1 桶 PrepareBatch 再执行 undoBatch
		var b1Prepared = new AtomicBoolean(false);
		var undoSawB1Prepared = new AtomicBoolean(false);
		var inCommitBatch = new CountDownLatch(1);
		var releaseCommitBatch = new CountDownLatch(1);
		var blockCommit = new AtomicBoolean(false);

		var b1Agent = new Dbh2Agent(raft1) {
			@Override
			public TaskCompletionSourceX<RaftRpc<BPrepareBatch.Data, EmptyBean.Data>> prepareBatch(BPrepareBatch.Data batch) {
				var tcs = new TaskCompletionSourceX<RaftRpc<BPrepareBatch.Data, EmptyBean.Data>>();
				var rpc = new PrepareBatch(batch);
				new Thread(() -> {
					try {
						Thread.sleep(100);
					} catch (InterruptedException ignored) {
						Thread.currentThread().interrupt();
					}
					b1Prepared.set(true);
					tcs.setResult(rpc);
				}, "b1-prepare").start();
				return tcs;
			}

			@Override
			public TaskCompletionSource<RaftRpc<BBatchTid.Data, EmptyBean.Data>> commitBatch(long tid) {
				var tcs = new TaskCompletionSourceX<RaftRpc<BBatchTid.Data, EmptyBean.Data>>();
				if (blockCommit.get()) {
					inCommitBatch.countDown();
					try {
						releaseCommitBatch.await(5, TimeUnit.SECONDS);
					} catch (InterruptedException ignored) {
						Thread.currentThread().interrupt();
					}
				}
				var rpc = new CommitBatch();
				rpc.setResultCode(Procedure.CancelException);
				tcs.setResult(rpc);
				return tcs;
			}

			@Override
			public TaskCompletionSource<RaftRpc<BBatchTid.Data, EmptyBean.Data>> undoBatch(long tid) {
				undoSawB1Prepared.set(b1Prepared.get());
				var tcs = new TaskCompletionSourceX<RaftRpc<BBatchTid.Data, EmptyBean.Data>>();
				tcs.setResult(new UndoBatch());
				return tcs;
			}
		};

		try (var host = new Dbh2AgentStubSupport.SequencedCoordinatorHost() {
			@Override
			public Dbh2Agent openBucket(String raftConfig) {
				if (raft2.equals(raftConfig))
					throw new IllegalStateException("simulated mid-dispatch openBucket failure");
				return b1Agent;
			}
		}) {
			var rocks = newCommitRocks(tempDir.resolve("CommitRocksDrain"), host, 898);
			try {
				var batches = new BPrepareBatches.Data();
				var d1 = new BPrepareBatch.Data("", "db", "tRole", 1L, 1L, null);
				d1.getBatch().getPuts().put(new Binary(new byte[]{1}), new Binary(new byte[]{1}));
				var d2 = new BPrepareBatch.Data("", "db", "tRole", 2L, 1L, null);
				d2.getBatch().getPuts().put(new Binary(new byte[]{2}), new Binary(new byte[]{2}));
				batches.getDatas().put(raft1, d1);
				batches.getDatas().put(raft2, d2);

				Assertions.assertThrows(RuntimeException.class,
						() -> rocks.commitDecide("127.0.0.1", 1, batches));
				Assertions.assertTrue(b1Prepared.get());
				Assertions.assertTrue(undoSawB1Prepared.get());

				// 2. redoTimer 在途 RPC 阻塞期间，rocks.close() 必须无 ABBA 死锁
				var single = new BPrepareBatches.Data();
				single.getDatas().put(raft1, d1);
				var pendingDecision = rocks.commitDecide("127.0.0.1", 1, single);
				// 前台 commitDeliver 失败退出并释放 inFlightTids 后，由 redoTimer 接管重做
				Assertions.assertThrows(RuntimeException.class, () -> rocks.commitDeliver(pendingDecision));
				blockCommit.set(true);
				var redoMethod = CommitRocks.class.getDeclaredMethod("redoTimer");
				redoMethod.setAccessible(true);
				var redoThread = new Thread(() -> {
					try {
						redoMethod.invoke(rocks);
					} catch (Throwable ignored) {
					}
				}, "redo-vs-close");
				redoThread.start();
				Assertions.assertTrue(inCommitBatch.await(5, TimeUnit.SECONDS));

				var closeDone = new CountDownLatch(1);
				var closeThread = new Thread(() -> {
					rocks.close();
					closeDone.countDown();
				}, "rocks-close");
				closeThread.start();
				try {
					Assertions.assertTrue(closeDone.await(3, TimeUnit.SECONDS),
							"CommitRocks.close() must NOT deadlock on in-flight redo RPC");
				} finally {
					releaseCommitBatch.countDown();
					redoThread.join(5000);
					closeThread.join(5000);
				}
			} finally {
				rocks.close();
				b1Agent.close();
			}
		}

		// 3. Dbh2Transaction 同事务重复/倒退 checkAndAdvanceFence 必须拒绝
		var dbConf = new Config.DatabaseConf();
		dbConf.setDatabaseType(Config.DbType.Dbh2);
		dbConf.setDatabaseUrl("dbh2://127.0.0.1:1/test");
		var fakeMgr = new Dbh2AgentManager(Config.load(Dbh2AgentStubSupport.writeRemoteCommitConfig(tempDir).toString())) {
			@Override
			public Zeze.Dbh2.Master.MasterAgent openDatabase(String masterName, String databaseName) {
				return null;
			}

			@Override
			public BBucketMeta.Data locateBucketMeta(Zeze.Dbh2.Master.MasterAgent masterAgent, String masterName,
													 String databaseName, String tableName, Binary key) {
				var meta = new BBucketMeta.Data();
				meta.setBucketId(1L);
				meta.setEpoch(1L);
				meta.setRaftConfig("bucket-1");
				return meta;
			}
		};
		var dbh2Db = new Database(null, fakeMgr, dbConf);
		try (var tx = (Database.Dbh2Transaction)dbh2Db.beginTransaction()) {
			var k = LeaseFence.encodeKvFenceKey("dep-r6-seq", 10L, 0);
			tx.replaceGuarded(LeaseFence.TABLE_NAME, k,
					LeaseFence.encodeKvFenceValue(LeaseFence.STATE_ACTIVE, 2L), AbstractDbh2.eFenceAdvanceActive);
			Assertions.assertThrows(LeaseFence.FenceRejectedException.class,
					() -> tx.replaceGuarded(LeaseFence.TABLE_NAME, k,
							LeaseFence.encodeKvFenceValue(LeaseFence.STATE_ACTIVE, 2L), AbstractDbh2.eFenceAdvanceActive));
			Assertions.assertThrows(LeaseFence.FenceRejectedException.class,
					() -> tx.replaceGuarded(LeaseFence.TABLE_NAME, k,
							LeaseFence.encodeKvFenceValue(LeaseFence.STATE_ACTIVE, 1L), AbstractDbh2.eFenceAdvanceActive));
			Assertions.assertThrows(LeaseFence.FenceRejectedException.class,
					() -> tx.replaceGuarded(LeaseFence.TABLE_NAME, k,
							LeaseFence.encodeKvFenceValue(LeaseFence.STATE_ACTIVE, 3L), AbstractDbh2.eFenceAdvanceActive));
		} finally {
			fakeMgr.stop();
		}

		// 4. Commit.stop() 后并发 ProcessResolveRequest 抛 IllegalStateException 而非 NPE
		try (var host = new Dbh2AgentStubSupport.SequencedCoordinatorHost()) {
			var prior = System.getProperty("Dbh2CommitRocksHome");
			System.setProperty("Dbh2CommitRocksHome", tempDir.resolve("CommitRocksResolveStop").toString());
			Commit commit;
			try {
				var cfg = new Config();
				cfg.setServerId(900);
				commit = new Commit(host, cfg);
			} finally {
				if (prior != null)
					System.setProperty("Dbh2CommitRocksHome", prior);
				else
					System.clearProperty("Dbh2CommitRocksHome");
			}
			commit.stop();
			var resolveRpc = new Resolve();
			resolveRpc.Argument.setTid(12345L);
			Assertions.assertThrows(IllegalStateException.class, () -> commit.ProcessResolveRequest(resolveRpc));
		}
	}

	@Test
	void testImportFencingActivationSealsBucketAndFinalizeRejectsActiveTxns(@TempDir Path tempDir) throws Exception {
		Task.tryInitThreadPool();
		var taskOneByOne = new TaskOneByOneByKey();
		var raftConfig = buildRaftConfig(allocatePorts(3));
		var db = new RocksDatabase(tempDir.resolve("import_fence_seal").toString());
		var nodes = RaftBucketTopologySupport.startBucket(db, raftConfig, tempDir, taskOneByOne);
		var agent = new Dbh2Agent(raftConfig);
		try {
			RaftBucketTopologySupport.awaitFreshLeader(nodes);
			var leader = nodes.stream().filter(n -> n.getRaft().isLeader()).findFirst().orElseThrow();
			long importFencedCode = leader.errorCode(AbstractDbh2.eImportFenced);
			var slotKey = fenceKey("dep-import-seal", 7L, 0);

			// 1. InitBucket(migrationId=50) 进入 IMPORTING
			var meta = new BBucketMeta.Data();
			meta.setBucketId(10L);
			meta.setEpoch(1L);
			meta.setDatabaseName("db");
			meta.setTableName(LeaseFence.TABLE_NAME);
			meta.setRaftConfig(raftConfig);
			meta.setKeyFirst(Binary.Empty);
			meta.setKeyLast(Binary.Empty);
			agent.initBucket(meta, 50L);

			// 2. sourceTerm=2 导入推进 maxSourceTerm=2；陈旧 sourceTerm=1 被 eImportFenced 拒绝
			var importArg = new Zeze.Builtin.Dbh2.BImportBatch.Data();
			importArg.setMigrationId(50L);
			importArg.setSourceTerm(2L);
			importArg.getPuts().put(slotKey, fenceVal(LeaseFence.STATE_ACTIVE, 1L));
			agent.importBatch(importArg);

			var staleImport = new ImportBatch();
			staleImport.Argument.setMigrationId(50L);
			staleImport.Argument.setSourceTerm(1L);
			staleImport.Argument.getPuts().put(slotKey, fenceVal(LeaseFence.STATE_ACTIVE, 99L));
			agent.getRaftAgent().sendForWait(staleImport).await();
			Assertions.assertEquals(importFencedCode, staleImport.getResultCode(),
					"Stale sourceTerm=1 ImportBatch must be fenced after sourceTerm=2");

			// 3. ActivateBucket 转 SERVING 并永久阻断一切后续 ImportBatch（无论 sourceTerm 高低）
			agent.activateBucket(50L, 2L, meta);

			// 上线写入 REVOKED
			Assertions.assertEquals(0L,
					prepareAndCommit(agent, 10L, 1L, 501L, slotKey, fenceVal(LeaseFence.STATE_REVOKED, Long.MAX_VALUE), 0));

			var lateImport = new ImportBatch();
			lateImport.Argument.setMigrationId(50L);
			lateImport.Argument.setSourceTerm(3L);
			lateImport.Argument.getPuts().put(slotKey, fenceVal(LeaseFence.STATE_ACTIVE, 1L));
			agent.getRaftAgent().sendForWait(lateImport).await();
			Assertions.assertEquals(importFencedCode, lateImport.getResultCode(),
					"SERVING bucket must reject any late ImportBatch regardless of sourceTerm");

			var readBack = agent.get("db", LeaseFence.TABLE_NAME, slotKey, 10L, 1L);
			Assertions.assertEquals(Dbh2Agent.GetStatus.OK, readBack.status());
			Assertions.assertEquals(LeaseFence.STATE_REVOKED,
					LeaseFence.decodeKvFenceState(java.util.Objects.requireNonNull(readBack.value())),
					"STATE_REVOKED tombstone must never be resurrected by late ImportBatch");

			// 4. apply 阶段确定性处理 Lockey 冲突：返回 Procedure.Exception 而不 fatalKill
			var sm = leader.getStateMachine();
			var conflictKey = fenceKey("dep-apply-lock-conflict", 8L, 0);
			var firstBatch = new BBatch.Data();
			firstBatch.setTid(9101L);
			firstBatch.setFenced(true);
			firstBatch.getPuts().put(conflictKey, fenceVal(LeaseFence.STATE_ACTIVE, 1L));
			var firstReq = new BPrepareBatch.Data("", "db", LeaseFence.TABLE_NAME, 10L, 1L, firstBatch);
			Assertions.assertEquals(0L, sm.prepareBatch(firstReq));

			var secondBatch = new BBatch.Data();
			secondBatch.setTid(9102L);
			secondBatch.setFenced(true);
			secondBatch.getPuts().put(conflictKey, fenceVal(LeaseFence.STATE_REVOKED, Long.MAX_VALUE));
			var secondReq = new BPrepareBatch.Data("", "db", LeaseFence.TABLE_NAME, 10L, 1L, secondBatch);
			Assertions.assertEquals(Procedure.Exception, sm.prepareBatch(secondReq));
			Assertions.assertNull(sm.getTransactions().get(9102L));

			// 5. finalizeMigration 在活跃事务未清空时必须确定性拒绝（返回 false）
			var plan = new BMigrationPlan.Data();
			plan.setMigrationId(60L);
			plan.setSourceBucketId(10L);
			plan.setSourceEpoch(1L);
			plan.setIsMove(true);
			plan.setNewSourceEpoch(2L);
			Assertions.assertTrue(sm.beginMigration(plan));
			Assertions.assertTrue(sm.freezeMigration(60L));
			Assertions.assertFalse(sm.finalizeMigration(plan),
					"finalizeMigration must deterministically reject while active transactions exist");
			Assertions.assertEquals(Bucket.State.FROZEN, sm.getBucket().getState());

			// 提交首笔事务后，finalizeMigration 在无活跃事务时成功置 DEAD
			sm.commitBatch(9101L);
			Assertions.assertTrue(sm.finalizeMigration(plan));
			Assertions.assertEquals(Bucket.State.DEAD, sm.getBucket().getState());
		} finally {
			RaftBucketTopologySupport.stopBucket(nodes, agent, db);
		}
	}
}
