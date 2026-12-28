package Zeze.Dbh2;

import static java.util.Objects.requireNonNull;
import static org.junit.jupiter.api.Assertions.*;

import harness.Fast;
import java.nio.file.Path;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import Zeze.Builtin.Dbh2.BBatchTid;
import Zeze.Builtin.Dbh2.BPrepareBatch;
import Zeze.Builtin.Dbh2.Commit.BPrepareBatches;
import Zeze.Builtin.Dbh2.CommitBatch;
import Zeze.Builtin.Dbh2.PrepareBatch;
import Zeze.Builtin.Dbh2.UndoBatch;
import Zeze.Config;
import Zeze.Net.Acceptor;
import Zeze.Net.Binary;
import Zeze.Net.ServiceConf;
import Zeze.Raft.RaftRpc;
import Zeze.Transaction.EmptyBean;
import Zeze.Util.Task;
import Zeze.Util.TaskCompletionSource;
import Zeze.Util.TaskCompletionSourceX;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/**
 * 多实例 CommitServer 负载均衡与故障切换 + CommitRocks.resolve(tid) 原子裁决互斥测试。
 */
@Fast
@Timeout(60)
public class TestMultiCommitServerAndResolve {
	private static final String COMMIT_ROCKS_HOME_PROPERTY = "Dbh2CommitRocksHome";

	private static final String RAFT_STUB = """
			<?xml version="1.0" encoding="utf-8"?>
			<raft Name="">
				<node Host="127.0.0.1" Port="19510"/>
				<node Host="127.0.0.1" Port="19511"/>
				<node Host="127.0.0.1" Port="19512"/>
			</raft>
			""";

	private static CommitRocks newRocks(Path home, CommitRocks.CoordinatorHost host, int serverId) throws Exception {
		var prior = System.getProperty(COMMIT_ROCKS_HOME_PROPERTY);
		System.setProperty(COMMIT_ROCKS_HOME_PROPERTY, home.toString());
		try {
			return new CommitRocks(host, serverId);
		} finally {
			if (prior != null)
				System.setProperty(COMMIT_ROCKS_HOME_PROPERTY, prior);
			else
				System.clearProperty(COMMIT_ROCKS_HOME_PROPERTY);
		}
	}

	private static CommitServer newCommitServer(Path home, int serverId) throws Exception {
		var cfg = new Config();
		cfg.setServiceManager("disable");
		var sc = new ServiceConf();
		sc.addAcceptor(new Acceptor(0, "127.0.0.1"));
		cfg.getServiceConfMap().put("Zeze.Dbh2.Commit", sc);
		var prior = System.getProperty(COMMIT_ROCKS_HOME_PROPERTY);
		System.setProperty(COMMIT_ROCKS_HOME_PROPERTY, home.toString());
		try {
			return new CommitServer(cfg, serverId);
		} finally {
			if (prior != null)
				System.setProperty(COMMIT_ROCKS_HOME_PROPERTY, prior);
			else
				System.clearProperty(COMMIT_ROCKS_HOME_PROPERTY);
		}
	}

	@Test
	void testResolveAtomicallyFencesConcurrentCommitDecideAndHealsCommitted(@TempDir Path tempDir) throws Exception {
		Task.tryInitThreadPool();
		var prepareEntered = new CountDownLatch(1);
		var releasePrepare = new CountDownLatch(1);
		var undoCount = new AtomicInteger();

		var stubAgent = new Dbh2Agent(RAFT_STUB) {
			@Override
			public TaskCompletionSourceX<RaftRpc<BPrepareBatch.Data, EmptyBean.Data>> prepareBatch(BPrepareBatch.Data batch) {
				var tcs = new TaskCompletionSourceX<RaftRpc<BPrepareBatch.Data, EmptyBean.Data>>();
				new Thread(() -> {
					prepareEntered.countDown();
					try {
						releasePrepare.await(10, TimeUnit.SECONDS);
					} catch (InterruptedException ignored) {
						Thread.currentThread().interrupt();
					}
					tcs.setResult(new PrepareBatch(batch));
				}, "resolve-race-prepare").start();
				return tcs;
			}

			@Override
			public TaskCompletionSource<RaftRpc<BBatchTid.Data, EmptyBean.Data>> commitBatch(long tid) {
				var tcs = new TaskCompletionSourceX<RaftRpc<BBatchTid.Data, EmptyBean.Data>>();
				tcs.setResult(new CommitBatch());
				return tcs;
			}

			@Override
			public TaskCompletionSource<RaftRpc<BBatchTid.Data, EmptyBean.Data>> undoBatch(long tid) {
				undoCount.incrementAndGet();
				var tcs = new TaskCompletionSourceX<RaftRpc<BBatchTid.Data, EmptyBean.Data>>();
				tcs.setResult(new UndoBatch());
				return tcs;
			}
		};

		try (var host = new Dbh2AgentStubSupport.SequencedCoordinatorHost() {
			@Override
			public Dbh2Agent openBucket(String raftConfig) {
				return stubAgent;
			}
		}) {
			var rocks = newRocks(tempDir.resolve("rocksResolve"), host, 920);
			try {
				var batches = new BPrepareBatches.Data();
				var pb = new BPrepareBatch.Data("", "db", "t1", 1L, 1L, null);
				pb.getBatch().getPuts().put(new Binary(new byte[]{1}), new Binary(new byte[]{2}));
				batches.getDatas().put(RAFT_STUB, pb);

				// 1. 未知 tid -> eResolveAbort
				assertEquals(Commit.eResolveAbort, rocks.resolve(999L));

				// 2. 并发竞态：tid=1 正在 ePreparing 中，桶侧提前发起 resolve(1) -> 原子翻转为 eAborted 并返回 eResolveAbort
				var decideError = new AtomicReference<Throwable>();
				var decideDone = new CountDownLatch(1);
				new Thread(() -> {
					try {
						rocks.commitDecide("127.0.0.1", 1, batches);
					} catch (Throwable ex) {
						decideError.set(ex);
					} finally {
						decideDone.countDown();
					}
				}, "commit-decide-race").start();

				assertTrue(prepareEntered.await(5, TimeUnit.SECONDS));
				assertEquals(Commit.eResolveAbort, rocks.resolve(1L),
						"resolve(tid) during ePreparing must atomically flip to eAborted and return eResolveAbort");
				assertEquals(Commit.eAborted, requireNonNull(rocks.queryForTest(1L)).getState());

				releasePrepare.countDown();
				assertTrue(decideDone.await(5, TimeUnit.SECONDS));
				assertNotNull(decideError.get(), "commitDecide MUST fail once Resolve flipped state to eAborted");
				assertTrue(undoCount.get() >= 1, "Aborted commitDecide must send undoBatch");

				// 3. 已进入 eCommitting 的普通事务 tid=2 -> resolve(2) 必须返回 eResolveCommit（供桶自愈提交）
				var decision = rocks.commitDecide("127.0.0.1", 1, batches);
				assertEquals(2L, decision.tid);
				assertEquals(Commit.eCommitting, requireNonNull(rocks.queryForTest(2L)).getState());
				assertEquals(Commit.eResolveCommit, rocks.resolve(2L),
						"resolve(tid) after eCommitting on unfenced txn must return eResolveCommit");
				rocks.commitDeliver(decision);
				assertNull(rocks.queryForTest(2L));

				// 4. 含业务桶 + 租约栅栏桶的 eCommitting 事务 tid=3：
				//    4a. 业务桶尚未确认前，resolve(3) 必须返回 eResolvePending（严禁栅栏桶越序提前提交）
				var bizRaftStub = RAFT_STUB.replace("19510", "19520").replace("19511", "19521").replace("19512", "19522");
				var fencedBatches = new BPrepareBatches.Data();
				var bizPb = new BPrepareBatch.Data("", "db", "t1", 1L, 1L, null);
				bizPb.getBatch().getPuts().put(new Binary(new byte[]{1}), new Binary(new byte[]{2}));
				var fencePb = new BPrepareBatch.Data("", "db", Zeze.Transaction.LeaseFence.TABLE_NAME, 2L, 1L, null);
				fencePb.getBatch().getPuts().put(new Binary(new byte[]{1}), new Binary(new byte[]{2}));
				fencedBatches.getDatas().put(bizRaftStub, bizPb);
				fencedBatches.getDatas().put(RAFT_STUB, fencePb);
				var fencedDecision = rocks.commitDecide("127.0.0.1", 1, fencedBatches);
				assertEquals(3L, fencedDecision.tid);
				assertEquals(Commit.eResolvePending, rocks.resolve(3L),
						"存在未确认业务桶的含栅栏已提交事务必须返回 eResolvePending，由协调器有序交付");
				// inFlight 期间调用 redoTimer 不得并发重复交付该 tid
				var redoTimer = CommitRocks.class.getDeclaredMethod("redoTimer");
				redoTimer.setAccessible(true);
				redoTimer.invoke(rocks);
				assertNotNull(rocks.queryForTest(3L), "inFlightTids 中的 eCommitting 事务不得被 redoTimer 抢先移除");
				rocks.commitDeliver(fencedDecision);
				assertNull(rocks.queryForTest(3L));
			} finally {
				rocks.close();
				stubAgent.close();
			}
		}
	}

	@Test
	void testOrderedDeliverPrunesConfirmedBizBucketSoFenceBucketNeverDeadlocks(@TempDir Path tempDir) throws Exception {
		Task.tryInitThreadPool();
		var bizRaft = RAFT_STUB.replace("19510", "19530").replace("19511", "19531").replace("19512", "19532");
		var fenceRaft = RAFT_STUB;
		var bizCommitCalls = new AtomicInteger();
		var fenceFailCommit = new java.util.concurrent.atomic.AtomicBoolean(true);

		var bizAgent = new Dbh2Agent(bizRaft) {
			@Override
			public TaskCompletionSourceX<RaftRpc<BPrepareBatch.Data, EmptyBean.Data>> prepareBatch(BPrepareBatch.Data batch) {
				var tcs = new TaskCompletionSourceX<RaftRpc<BPrepareBatch.Data, EmptyBean.Data>>();
				tcs.setResult(new PrepareBatch(batch));
				return tcs;
			}

			@Override
			public TaskCompletionSource<RaftRpc<BBatchTid.Data, EmptyBean.Data>> commitBatch(long tid) {
				int n = bizCommitCalls.incrementAndGet();
				var tcs = new TaskCompletionSourceX<RaftRpc<BBatchTid.Data, EmptyBean.Data>>();
				if (n > 1) {
					// 模拟业务桶已完成 Move 并在宽限后永久销毁，若重做再次访问必须立刻失败暴露死锁
					tcs.setException(new RuntimeException("dead reclaimed biz bucket must not be contacted again"));
				} else {
					tcs.setResult(new CommitBatch());
				}
				return tcs;
			}
		};
		var fenceAgent = new Dbh2Agent(fenceRaft) {
			@Override
			public TaskCompletionSourceX<RaftRpc<BPrepareBatch.Data, EmptyBean.Data>> prepareBatch(BPrepareBatch.Data batch) {
				var tcs = new TaskCompletionSourceX<RaftRpc<BPrepareBatch.Data, EmptyBean.Data>>();
				tcs.setResult(new PrepareBatch(batch));
				return tcs;
			}

			@Override
			public TaskCompletionSource<RaftRpc<BBatchTid.Data, EmptyBean.Data>> commitBatch(long tid) {
				var tcs = new TaskCompletionSourceX<RaftRpc<BBatchTid.Data, EmptyBean.Data>>();
				if (fenceFailCommit.get())
					tcs.setException(new RuntimeException("fence bucket temporarily unavailable"));
				else
					tcs.setResult(new CommitBatch());
				return tcs;
			}
		};

		try (var host = new Dbh2AgentStubSupport.SequencedCoordinatorHost() {
			@Override
			public Dbh2Agent openBucket(String raftConfig) {
				return raftConfig.equals(bizRaft) ? bizAgent : fenceAgent;
			}
		}) {
			var rocks = newRocks(tempDir.resolve("rocksPrune"), host, 929);
			try {
				var batches = new BPrepareBatches.Data();
				var bizPb = new BPrepareBatch.Data("", "db", "t1", 1L, 1L, null);
				bizPb.getBatch().getPuts().put(new Binary(new byte[]{1}), new Binary(new byte[]{2}));
				var fencePb = new BPrepareBatch.Data("", "db", Zeze.Transaction.LeaseFence.TABLE_NAME, 2L, 1L, null);
				fencePb.getBatch().getPuts().put(new Binary(new byte[]{1}), new Binary(new byte[]{2}));
				batches.getDatas().put(bizRaft, bizPb);
				batches.getDatas().put(fenceRaft, fencePb);

				var decision = rocks.commitDecide("127.0.0.1", 1, batches);
				assertEquals(Commit.eResolvePending, rocks.resolve(decision.tid),
						"业务桶未确认前 resolve 必须返回 eResolvePending");

				// 首次 commitDeliver：业务桶成功确认并被裁剪落盘，栅栏桶暂不可达导致异常进入 redo
				assertThrows(RuntimeException.class, () -> rocks.commitDeliver(decision));
				assertEquals(1, bizCommitCalls.get(), "业务桶应仅被提交一次，裁剪后不再重复访问");
				var persisted = requireNonNull(rocks.queryForTest(decision.tid));
				assertFalse(persisted.getBuckets().contains(bizRaft),
						"已确认的业务桶必须从持久化 CommitPoint 裁剪");
				assertTrue(persisted.getBuckets().contains(fenceRaft));

				// 此时仅剩单个栅栏桶，无前置顺序约束：resolve 必须放行 eResolveCommit 允许栅栏桶自主自愈！
				assertEquals(Commit.eResolveCommit, rocks.resolve(decision.tid),
						"业务桶已确认裁剪后仅剩单跳栅栏桶，resolve 必须返回 eResolveCommit 防永久死锁");

				// 栅栏桶恢复后通过 redo 收尾：不得再访问已销毁的业务桶，且最终彻底清除提交点
				fenceFailCommit.set(false);
				var redo = CommitRocks.class.getDeclaredMethod("redo", byte[].class, long.class);
				redo.setAccessible(true);
				assertTrue((Boolean)redo.invoke(rocks, decision.tidBytes, decision.tid));
				assertEquals(1, bizCommitCalls.get(), "redo 绝不得再次向已裁剪/销毁的业务桶发送 commitBatch");
				assertNull(rocks.queryForTest(decision.tid), "栅栏桶确认后提交点应彻底清除");
			} finally {
				rocks.close();
				bizAgent.close();
				fenceAgent.close();
			}
		}
	}

	@Test
	void testMultiBizBucketPartialConfirmPrunesImmediatelyAndUnblocksRedo(@TempDir Path tempDir) throws Exception {
		Task.tryInitThreadPool();
		var biz1Raft = RAFT_STUB.replace("19510", "19540").replace("19511", "19541").replace("19512", "19542");
		var biz2Raft = RAFT_STUB.replace("19510", "19550").replace("19511", "19551").replace("19512", "19552");
		var fenceRaft = RAFT_STUB;
		var biz1Calls = new AtomicInteger();
		var failBiz2 = new java.util.concurrent.atomic.AtomicBoolean(true);
		var failFence = new java.util.concurrent.atomic.AtomicBoolean(true);

		var biz1Agent = new Dbh2Agent(biz1Raft) {
			@Override
			public TaskCompletionSourceX<RaftRpc<BPrepareBatch.Data, EmptyBean.Data>> prepareBatch(BPrepareBatch.Data batch) {
				var tcs = new TaskCompletionSourceX<RaftRpc<BPrepareBatch.Data, EmptyBean.Data>>();
				tcs.setResult(new PrepareBatch(batch));
				return tcs;
			}

			@Override
			public TaskCompletionSource<RaftRpc<BBatchTid.Data, EmptyBean.Data>> commitBatch(long tid) {
				var tcs = new TaskCompletionSourceX<RaftRpc<BBatchTid.Data, EmptyBean.Data>>();
				if (biz1Calls.incrementAndGet() > 1)
					tcs.setException(new RuntimeException("reclaimed biz1 must never be contacted again"));
				else
					tcs.setResult(new CommitBatch());
				return tcs;
			}
		};
		var biz2Agent = new Dbh2Agent(biz2Raft) {
			@Override
			public TaskCompletionSourceX<RaftRpc<BPrepareBatch.Data, EmptyBean.Data>> prepareBatch(BPrepareBatch.Data batch) {
				var tcs = new TaskCompletionSourceX<RaftRpc<BPrepareBatch.Data, EmptyBean.Data>>();
				tcs.setResult(new PrepareBatch(batch));
				return tcs;
			}

			@Override
			public TaskCompletionSource<RaftRpc<BBatchTid.Data, EmptyBean.Data>> commitBatch(long tid) {
				var tcs = new TaskCompletionSourceX<RaftRpc<BBatchTid.Data, EmptyBean.Data>>();
				if (failBiz2.get())
					tcs.setException(new RuntimeException("biz2 temporarily unavailable"));
				else
					tcs.setResult(new CommitBatch());
				return tcs;
			}
		};
		var fenceAgent = new Dbh2Agent(fenceRaft) {
			@Override
			public TaskCompletionSourceX<RaftRpc<BPrepareBatch.Data, EmptyBean.Data>> prepareBatch(BPrepareBatch.Data batch) {
				var tcs = new TaskCompletionSourceX<RaftRpc<BPrepareBatch.Data, EmptyBean.Data>>();
				tcs.setResult(new PrepareBatch(batch));
				return tcs;
			}

			@Override
			public TaskCompletionSource<RaftRpc<BBatchTid.Data, EmptyBean.Data>> commitBatch(long tid) {
				var tcs = new TaskCompletionSourceX<RaftRpc<BBatchTid.Data, EmptyBean.Data>>();
				if (failFence.get())
					tcs.setException(new RuntimeException("fence temporarily unavailable"));
				else
					tcs.setResult(new CommitBatch());
				return tcs;
			}
		};

		try (var host = new Dbh2AgentStubSupport.SequencedCoordinatorHost() {
			@Override
			public Dbh2Agent openBucket(String raftConfig) {
				if (raftConfig.equals(biz1Raft))
					return biz1Agent;
				if (raftConfig.equals(biz2Raft))
					return biz2Agent;
				return fenceAgent;
			}
		}) {
			var rocks = newRocks(tempDir.resolve("rocksPartialPrune"), host, 930);
			try {
				var batches = new BPrepareBatches.Data();
				var pb1 = new BPrepareBatch.Data("", "db", "t1", 1L, 1L, null);
				pb1.getBatch().getPuts().put(new Binary(new byte[]{1}), new Binary(new byte[]{1}));
				var pb2 = new BPrepareBatch.Data("", "db", "t2", 2L, 1L, null);
				pb2.getBatch().getPuts().put(new Binary(new byte[]{2}), new Binary(new byte[]{2}));
				var pf = new BPrepareBatch.Data("", "db", Zeze.Transaction.LeaseFence.TABLE_NAME, 3L, 1L, null);
				pf.getBatch().getPuts().put(new Binary(new byte[]{3}), new Binary(new byte[]{3}));
				batches.getDatas().put(biz1Raft, pb1);
				batches.getDatas().put(biz2Raft, pb2);
				batches.getDatas().put(fenceRaft, pf);

				var decision = rocks.commitDecide("127.0.0.1", 1, batches);
				// biz1 成功、biz2 暂失败：biz1 必须立即被持久化裁剪，绝不再被重试访问
				assertThrows(RuntimeException.class, () -> rocks.commitDeliver(decision));
				assertEquals(1, biz1Calls.get(), "biz1 部分成功后必须立即裁剪，后续尝试不得重复访问");
				var persisted1 = requireNonNull(rocks.queryForTest(decision.tid));
				assertFalse(persisted1.getBuckets().contains(biz1Raft));
				assertTrue(persisted1.getBuckets().contains(biz2Raft));
				assertTrue(persisted1.getBuckets().contains(fenceRaft));
				assertEquals(Commit.eResolvePending, rocks.resolve(decision.tid),
						"biz2 尚未确认前仍必须返回 eResolvePending");

				// biz2 恢复、fence 暂失败：redo 推进 biz2 并裁剪之（不碰已死 biz1），此后仅剩单跳 fence -> resolve 返回 eResolveCommit
				failBiz2.set(false);
				var redo = CommitRocks.class.getDeclaredMethod("redo", byte[].class, long.class);
				redo.setAccessible(true);
				assertFalse((Boolean)redo.invoke(rocks, decision.tidBytes, decision.tid));
				assertEquals(1, biz1Calls.get());
				var persisted2 = requireNonNull(rocks.queryForTest(decision.tid));
				assertFalse(persisted2.getBuckets().contains(biz2Raft));
				assertEquals(Commit.eResolveCommit, rocks.resolve(decision.tid));

				// fence 恢复：redo 最终收尾清除提交点
				failFence.set(false);
				assertTrue((Boolean)redo.invoke(rocks, decision.tidBytes, decision.tid));
				assertEquals(1, biz1Calls.get());
				assertNull(rocks.queryForTest(decision.tid));

				// 2. 派发循环单桶同步异常隔离：biz2 同步抛异常不得跳过已发出 biz1 的 await 与持久化裁剪
				var syncThrowBiz2 = new java.util.concurrent.atomic.AtomicBoolean(true);
				var biz1Calls2 = new AtomicInteger();
				var biz1Agent2 = new Dbh2Agent(biz1Raft) {
					@Override
					public TaskCompletionSourceX<RaftRpc<BPrepareBatch.Data, EmptyBean.Data>> prepareBatch(BPrepareBatch.Data batch) {
						var tcs = new TaskCompletionSourceX<RaftRpc<BPrepareBatch.Data, EmptyBean.Data>>();
						tcs.setResult(new PrepareBatch(batch));
						return tcs;
					}

					@Override
					public TaskCompletionSource<RaftRpc<BBatchTid.Data, EmptyBean.Data>> commitBatch(long tid) {
						var tcs = new TaskCompletionSourceX<RaftRpc<BBatchTid.Data, EmptyBean.Data>>();
						if (biz1Calls2.incrementAndGet() > 1)
							tcs.setException(new RuntimeException("biz1 already reclaimed"));
						else
							tcs.setResult(new CommitBatch());
						return tcs;
					}

					@Override
					public TaskCompletionSource<RaftRpc<BBatchTid.Data, EmptyBean.Data>> undoBatch(long tid) {
						var tcs = new TaskCompletionSourceX<RaftRpc<BBatchTid.Data, EmptyBean.Data>>();
						if (biz1Calls2.incrementAndGet() > 2)
							tcs.setException(new RuntimeException("biz1 already reclaimed on undo"));
						else
							tcs.setResult(new UndoBatch());
						return tcs;
					}
				};
				var biz2FailUndo = new java.util.concurrent.atomic.AtomicBoolean(true);
				var biz2Agent2 = new Dbh2Agent(biz2Raft) {
					@Override
					public TaskCompletionSourceX<RaftRpc<BPrepareBatch.Data, EmptyBean.Data>> prepareBatch(BPrepareBatch.Data batch) {
						var tcs = new TaskCompletionSourceX<RaftRpc<BPrepareBatch.Data, EmptyBean.Data>>();
						if (syncThrowBiz2.get())
							tcs.setResult(new PrepareBatch(batch));
						else
							tcs.setException(new RuntimeException("prepare fail to trigger rollback"));
						return tcs;
					}

					@Override
					public TaskCompletionSource<RaftRpc<BBatchTid.Data, EmptyBean.Data>> commitBatch(long tid) {
						if (syncThrowBiz2.get())
							throw new RuntimeException("sync dispatch failure on biz2");
						var tcs = new TaskCompletionSourceX<RaftRpc<BBatchTid.Data, EmptyBean.Data>>();
						tcs.setResult(new CommitBatch());
						return tcs;
					}

					@Override
					public TaskCompletionSource<RaftRpc<BBatchTid.Data, EmptyBean.Data>> undoBatch(long tid) {
						var tcs = new TaskCompletionSourceX<RaftRpc<BBatchTid.Data, EmptyBean.Data>>();
						if (biz2FailUndo.get())
							tcs.setException(new RuntimeException("biz2 undo temporarily unavailable"));
						else
							tcs.setResult(new UndoBatch());
						return tcs;
					}
				};
				try (var host2 = new Dbh2AgentStubSupport.SequencedCoordinatorHost() {
					@Override
					public Dbh2Agent openBucket(String raftConfig) {
						if (raftConfig.equals(biz1Raft))
							return biz1Agent2;
						if (raftConfig.equals(biz2Raft))
							return biz2Agent2;
						return fenceAgent;
					}
				}) {
					var rocks2 = newRocks(tempDir.resolve("rocksSyncAndUndoPrune"), host2, 931);
					try {
						var d2 = rocks2.commitDecide("127.0.0.1", 1, batches);
						assertThrows(RuntimeException.class, () -> rocks2.commitDeliver(d2));
						assertEquals(1, biz1Calls2.get(), "biz2 同步派发抛异常时已派发的 biz1 仍须被 await 并持久化裁剪");
						assertFalse(requireNonNull(rocks2.queryForTest(d2.tid)).getBuckets().contains(biz1Raft));

						// 恢复 biz2 同步派发，redo 顺利完成且不碰 biz1
						syncThrowBiz2.set(false);
						assertTrue((Boolean)redo.invoke(rocks2, d2.tidBytes, d2.tid));
						assertEquals(1, biz1Calls2.get());
						assertNull(rocks2.queryForTest(d2.tid));

						// 3. undoAll 部分确认持久化裁剪：prepare 失败进入 eAborted，biz1 undo 成功而 biz2 暂失败 -> biz1 立即裁剪
						var undoBatches = new BPrepareBatches.Data();
						undoBatches.getDatas().put(biz1Raft, pb1);
						undoBatches.getDatas().put(biz2Raft, pb2);
						assertThrows(RuntimeException.class, () -> rocks2.commitDecide("127.0.0.1", 1, undoBatches));
						var abortedState = requireNonNull(rocks2.queryForTest(2L));
						assertEquals(Commit.eAborted, abortedState.getState());
						assertFalse(abortedState.getBuckets().contains(biz1Raft),
								"undoAll 部分确认后必须立即从 eAborted CommitPoint 裁剪已确认桶");
						assertTrue(abortedState.getBuckets().contains(biz2Raft));

						// biz2 恢复后 redo 仅回滚 biz2 并彻底清理，不再触碰已销毁 biz1
						biz2FailUndo.set(false);
						var encodeTid = CommitRocks.class.getDeclaredMethod("encodeTid", long.class);
						encodeTid.setAccessible(true);
						assertTrue((Boolean)redo.invoke(rocks2, encodeTid.invoke(null, 2L), 2L));
						assertNull(rocks2.queryForTest(2L));
					} finally {
						rocks2.close();
					}
				} finally {
					biz1Agent2.close();
					biz2Agent2.close();
				}
			} finally {
				rocks.close();
				biz1Agent.close();
				biz2Agent.close();
				fenceAgent.close();
			}
		}
	}

	@Test
	void testUnreachableAbortedRecordExpiresWhileCommittingNeverExpires(@TempDir Path tempDir) throws Exception {
		Task.tryInitThreadPool();
		var deadRaft = RAFT_STUB.replace("19510", "19560").replace("19511", "19561").replace("19512", "19562");
		var allowPrepare = new java.util.concurrent.atomic.AtomicBoolean(false);

		var deadAgent = new Dbh2Agent(deadRaft) {
			@Override
			public TaskCompletionSourceX<RaftRpc<BPrepareBatch.Data, EmptyBean.Data>> prepareBatch(BPrepareBatch.Data batch) {
				var tcs = new TaskCompletionSourceX<RaftRpc<BPrepareBatch.Data, EmptyBean.Data>>();
				if (allowPrepare.get())
					tcs.setResult(new PrepareBatch(batch));
				else
					tcs.setException(new RuntimeException("dead reclaimed bucket prepare timeout"));
				return tcs;
			}

			@Override
			public TaskCompletionSource<RaftRpc<BBatchTid.Data, EmptyBean.Data>> commitBatch(long tid) {
				var tcs = new TaskCompletionSourceX<RaftRpc<BBatchTid.Data, EmptyBean.Data>>();
				tcs.setException(new RuntimeException("unreachable bucket commit timeout"));
				return tcs;
			}

			@Override
			public TaskCompletionSource<RaftRpc<BBatchTid.Data, EmptyBean.Data>> undoBatch(long tid) {
				var tcs = new TaskCompletionSourceX<RaftRpc<BBatchTid.Data, EmptyBean.Data>>();
				tcs.setException(new RuntimeException("dead reclaimed bucket undo timeout"));
				return tcs;
			}
		};

		try (var host = new Dbh2AgentStubSupport.SequencedCoordinatorHost() {
			@Override
			public Dbh2Agent openBucket(String raftConfig) {
				return deadAgent;
			}
		}) {
			var bucketMaxTimeField = Dbh2Config.class.getDeclaredField("bucketMaxTime");
			bucketMaxTimeField.setAccessible(true);
			bucketMaxTimeField.setLong(host.getDbh2Config(), 15L);

			var rocks = newRocks(tempDir.resolve("rocksAbortedExpire"), host, 932);
			try {
				var redoTimer = CommitRocks.class.getDeclaredMethod("redoTimer");
				redoTimer.setAccessible(true);

				var batches = new BPrepareBatches.Data();
				var pb = new BPrepareBatch.Data("", "db", "t1", 1L, 1L, null);
				pb.getBatch().getPuts().put(new Binary(new byte[]{1}), new Binary(new byte[]{1}));
				batches.getDatas().put(deadRaft, pb);

				// 1. 死桶导致 eAborted 滞留：前 5 次重试仍保留，满 6 次且超 bucketMaxTime 后安全清理，resolve 仍返 eResolveAbort
				assertThrows(RuntimeException.class, () -> rocks.commitDecide("127.0.0.1", 1, batches));
				assertEquals(Commit.eAborted, requireNonNull(rocks.queryForTest(1L)).getState());
				assertEquals(1, rocks.countPendingCommits());
				for (int i = 0; i < 5; ++i) {
					rocks.triggerFastRedoNow();
					redoTimer.invoke(rocks);
				}
				assertEquals(1, rocks.countPendingCommits(), "未满最小重做次数时不得提前清理 eAborted");
				Thread.sleep(25L);
				rocks.triggerFastRedoNow();
				redoTimer.invoke(rocks);
				assertEquals(0, rocks.countPendingCommits(),
						"不可达死桶的 eAborted 满重做次数且超 bucketMaxTime 后必须安全清理，避免永久卡死 drain()");
				assertNull(rocks.queryForTest(1L));
				assertEquals(Commit.eResolveAbort, rocks.resolve(1L),
						"清理后 resolve(tid) 依然确定性返回 eResolveAbort，保持 2PC 语义等价");

				// 2. eCommitting 绝对不可放弃：即使连续重试 10 次且远超 bucketMaxTime 也必须持久保留
				allowPrepare.set(true);
				var d2 = rocks.commitDecide("127.0.0.1", 1, batches);
				assertThrows(RuntimeException.class, () -> rocks.commitDeliver(d2));
				assertEquals(Commit.eCommitting, requireNonNull(rocks.queryForTest(d2.tid)).getState());
				for (int i = 0; i < 10; ++i) {
					Thread.sleep(5L);
					rocks.triggerFastRedoNow();
					redoTimer.invoke(rocks);
				}
				assertEquals(1, rocks.countPendingCommits(), "eCommitting 绝不得被超时清理，严守 2PC 原子性");
				assertEquals(Commit.eCommitting, requireNonNull(rocks.queryForTest(d2.tid)).getState());
			} finally {
				rocks.close();
				deadAgent.close();
			}
		}
	}

	@Test
	void testMultiInstanceCommitServerLoadBalancingAndFailover(@TempDir Path tempDir) throws Exception {
		Task.tryInitThreadPool();
		try (var server1 = newCommitServer(tempDir.resolve("cs1"), 921);
			 var server2 = newCommitServer(tempDir.resolve("cs2"), 922)) {
			var ep1 = server1.getAcceptorAddress();
			var ep2 = server2.getAcceptorAddress();
			var addrList = ep1.getKey() + ":" + ep1.getValue() + "," + ep2.getKey() + ":" + ep2.getValue();
			var cfgXml = Dbh2AgentStubSupport.writeRemoteCommitConfig(tempDir, addrList);

			var manager = new Dbh2AgentManager(Config.load(cfgXml.toString()));
			try {
				manager.start();
				// 等待双连接握手完成
				long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
				var commitAgentField = Dbh2AgentManager.class.getDeclaredField("commitAgent");
				commitAgentField.setAccessible(true);
				var commitAgent = (CommitAgent)commitAgentField.get(manager);
				while ((!commitAgent.isConnected(ep1.getKey(), ep1.getValue())
						|| !commitAgent.isConnected(ep2.getKey(), ep2.getValue()))
						&& System.nanoTime() < deadline) {
					Thread.sleep(20);
				}
				assertTrue(commitAgent.isConnected(ep1.getKey(), ep1.getValue()));
				assertTrue(commitAgent.isConnected(ep2.getKey(), ep2.getValue()));

				// 健康双实例轮询分布
				int hit1 = 0, hit2 = 0;
				for (int i = 0; i < 10; ++i) {
					var chosen = manager.chooseCommitServer();
					if (chosen.getValue().equals(ep1.getValue()))
						hit1++;
					else if (chosen.getValue().equals(ep2.getValue()))
						hit2++;
				}
				assertEquals(5, hit1, "Round-robin must distribute evenly to instance 1");
				assertEquals(5, hit2, "Round-robin must distribute evenly to instance 2");

				// 停止实例 1：健康优先轮询自动跳过失联实例 1，全部切至存活实例 2
				server1.close();
				long downDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
				while (commitAgent.isConnected(ep1.getKey(), ep1.getValue()) && System.nanoTime() < downDeadline)
					Thread.sleep(20);
				assertFalse(commitAgent.isConnected(ep1.getKey(), ep1.getValue()));
				for (int i = 0; i < 6; ++i) {
					var chosen = manager.chooseCommitServer();
					assertEquals(ep2.getValue(), chosen.getValue(),
							"Health-aware selection must route around stopped CommitServer instance");
				}
			} finally {
				manager.stop();
			}
		}
	}

	@Test
	void testPreSendFailoverDrainAndExplicitCommitRocksHome(@TempDir Path tempDir) throws Exception {
		Task.tryInitThreadPool();

		// 1. 显式 CommitRocksHome 配置不拼 serverId 后缀，独立解耦业务 ServerId
		var explicitHome = tempDir.resolve("explicit-commit-rocks");
		var explicitXml = tempDir.resolve("explicit-cs.xml");
		java.nio.file.Files.writeString(explicitXml, """
				<?xml version="1.0" encoding="utf-8"?>
				<zeze ServiceManager="disable">
					<CustomizeConf Name="Dbh2Config" CommitRocksHome="%s" CommitConnectTimeoutMs="700"/>
					<ServiceConf Name="Zeze.Dbh2.Commit">
						<Acceptor Ip="127.0.0.1" Port="0"/>
					</ServiceConf>
				</zeze>
				""".formatted(explicitHome.toString().replace("\\", "/")));
		try (var explicitServer = new CommitServer(Config.load(explicitXml.toString()), 999)) {
			assertTrue(java.nio.file.Files.isDirectory(explicitHome),
					"显式 CommitRocksHome 必须直接使用配置目录，不得拼接 serverId 后缀");
			assertFalse(java.nio.file.Files.exists(tempDir.resolve("explicit-commit-rocks999")));
			assertEquals(0, explicitServer.getInFlightCount());
			assertEquals(0, explicitServer.countPendingCommits());

			// 2. 优雅排空（drain）：排空态拒绝新 Commit（返回 eServerDraining），同时保持 Resolve(tid) 正常服务
			assertTrue(explicitServer.drain(5_000L));
			assertTrue(explicitServer.isDraining());
			var ep = explicitServer.getAcceptorAddress();
			var agent = new CommitAgent(false, 1_000);
			agent.start();
			try {
				var dummyBatches = new BPrepareBatches.Data();
				dummyBatches.getDatas().put(RAFT_STUB, new BPrepareBatch.Data("", "db", "t1", 1L, 1L, null));
				assertThrows(CommitAgent.ServerDrainingException.class,
						() -> agent.commit(ep.getKey(), ep.getValue(), dummyBatches, 5_000));
				assertEquals(Commit.eResolveAbort, agent.resolve(ep.getKey(), ep.getValue(), 12345L, 5_000),
						"draining 期间 Resolve(tid) 必须保持可用");
			} finally {
				agent.stop();
			}
		}

		// 3. 客户端发包前 failover（PreSendConnectException / ServerDrainingException 切换下一台，已发包超时绝不切换）
		var clientXml = Dbh2AgentStubSupport.writeRemoteCommitConfig(tempDir, "127.0.0.1:21001,127.0.0.1:21002,127.0.0.1:21003");
		var manager = new Dbh2AgentManager(Config.load(clientXml.toString()));
		try {
			var visited = new java.util.ArrayList<Integer>();
			var failMode = new AtomicInteger(0); // 0=前两台发包前失败+draining，第3台成功；1=首台已发包后超时（严禁切换）
			var caField = Dbh2AgentManager.class.getDeclaredField("commitAgent");
			caField.setAccessible(true);
			((CommitAgent)caField.get(manager)).stop();
			caField.set(manager, new CommitAgent(true, 500) {
				@Override
				public void commit(String host, int port, BPrepareBatches.Data batches, int rpcTimeout) {
					visited.add(port);
					if (failMode.get() == 0) {
						if (visited.size() == 1)
							throw new PreSendConnectException("down", null);
						if (visited.size() == 2)
							throw new ServerDrainingException(host + ":" + port);
						return;
					}
					throw new RuntimeException("post-send timeout (unknown outcome)");
				}
			});

			var batches = new BPrepareBatches.Data();
			batches.getDatas().put(RAFT_STUB, new BPrepareBatch.Data("", "db", "t1", 1L, 1L, null));

			manager.commit(batches);
			assertEquals(3, visited.size(), "发包前失败与 draining 必须依次 failover 到第 3 台健康实例");
			assertEquals(java.util.Set.of(21001, 21002, 21003), new java.util.HashSet<>(visited));

			visited.clear();
			failMode.set(1);
			assertThrows(RuntimeException.class, () -> manager.commit(batches));
			assertEquals(1, visited.size(), "已发包后的未知超时绝不得切换至其他 CommitServer 重发");
		} finally {
			manager.stop();
		}
	}

	@Test
	void testMasterAutoDiscoveryScaleOutDrainAndDisconnectPush(@TempDir Path tempDir) throws Exception {
		Task.tryInitThreadPool();
		try (var master = new Dbh2AgentStubSupport.LocalMaster(tempDir.resolve("master-discovery"))) {
			int sep = master.name.lastIndexOf('_');
			var masterHost = master.name.substring(0, sep);
			int masterPort = Integer.parseInt(master.name.substring(sep + 1));

			// CommitServer-1 通过 XML 配置 Zeze.Dbh2.Master.Agent 启动即自动连 Master 注册
			var cs1Xml = tempDir.resolve("cs1-auto.xml");
			java.nio.file.Files.writeString(cs1Xml, """
					<?xml version="1.0" encoding="utf-8"?>
					<zeze ServiceManager="disable">
						<CustomizeConf Name="Dbh2Config" CommitRocksHome="%s"/>
						<ServiceConf Name="Zeze.Dbh2.Commit">
							<Acceptor Ip="127.0.0.1" Port="0"/>
						</ServiceConf>
						<ServiceConf Name="Zeze.Dbh2.Master.Agent">
							<Connector HostNameOrAddress="%s" Port="%d"/>
						</ServiceConf>
					</zeze>
					""".formatted(tempDir.resolve("cs1-rocks").toString().replace("\\", "/"), masterHost, masterPort));

			// 客户端免配 CommitServerAddress，完全依赖 Master 自动发现
			var clientXml = tempDir.resolve("client-auto.xml");
			java.nio.file.Files.writeString(clientXml, """
					<?xml version="1.0" encoding="utf-8"?>
					<zeze ServiceManager="disable">
						<CustomizeConf Name="Dbh2Config"/>
					</zeze>
					""");

			var manager = new Dbh2AgentManager(Config.load(clientXml.toString()));
			try (var server1 = new CommitServer(Config.load(cs1Xml.toString()), 931);
				 var server2 = newCommitServer(tempDir.resolve("cs2-rocks"), 932)) {
				var ep1 = server1.getAcceptorAddress();
				var ep2 = server2.getAcceptorAddress();

				manager.start();
				assertTrue(manager.getCommitServers().isEmpty());

				// 1. 客户端连接 Master 自动订阅并立即发现 CommitServer-1
				manager.openMasterAgent(master.name);
				assertEquals(java.util.List.of(ep1), manager.getCommitServers(),
						"连接 Master 后必须同步发现已注册的 CommitServer-1");

				// 2. 动态扩容：CommitServer-2 注册到 Master -> 实时推送给客户端，无需重启业务服
				server2.connectMaster(master.name);
				awaitCommitServers(manager, java.util.Set.of(ep1, ep2));

				// 3. 优雅排空缩容：CommitServer-1 进入 drain -> 上报 Draining=true -> Master 实时通知客户端摘除
				assertTrue(server1.drain(5_000L));
				awaitCommitServers(manager, java.util.Set.of(ep2));

				// 4. 最后一个实例断开连接 -> Master OnSocketClose 清理并推送空列表
				server2.close();
				awaitCommitServers(manager, java.util.Set.of());
			} finally {
				manager.stop();
			}
		}
	}

	@Test
	void testDiscoveryVersionOrderingNoStaticResurrectionAndClosedSocketGuard(@TempDir Path tempDir) throws Exception {
		Task.tryInitThreadPool();

		// 1. 客户端乱序版本号拦截 & 动态发现后收空列表绝不复活静态兜底地址
		var cfgXml = Dbh2AgentStubSupport.writeRemoteCommitConfig(tempDir, "127.0.0.1:22001");
		var manager = new Dbh2AgentManager(Config.load(cfgXml.toString()));
		try {
			assertEquals(java.util.List.of(Zeze.Util.KVNotNull.create("127.0.0.1", 22001)),
					manager.getCommitServers());

			var v2 = new Zeze.Builtin.Dbh2.Master.BCommitServerList.Data();
			v2.setVersion(2L);
			v2.getServers().add(new Zeze.Builtin.Dbh2.Master.BCommitServerInfo.Data("127.0.0.1", 22002, false));
			manager.onMasterCommitServers(v2);
			assertEquals(java.util.List.of(Zeze.Util.KVNotNull.create("127.0.0.1", 22002)),
					manager.getCommitServers());

			// 乱序到达的旧版本 v1 必须被丢弃
			var staleV1 = new Zeze.Builtin.Dbh2.Master.BCommitServerList.Data();
			staleV1.setVersion(1L);
			staleV1.getServers().add(new Zeze.Builtin.Dbh2.Master.BCommitServerInfo.Data("127.0.0.1", 22009, false));
			manager.onMasterCommitServers(staleV1);
			assertEquals(java.util.List.of(Zeze.Util.KVNotNull.create("127.0.0.1", 22002)),
					manager.getCommitServers(), "乱序旧版本视图不得覆盖更高版本");

			// 更高版本 v3 下发空列表：必须同步清空，绝不得复活静态配置 22001
			var emptyV3 = new Zeze.Builtin.Dbh2.Master.BCommitServerList.Data();
			emptyV3.setVersion(3L);
			manager.onMasterCommitServers(emptyV3);
			assertTrue(manager.getCommitServers().isEmpty(),
					"动态发现后收到空列表必须清空，不得复活可能已排空的静态 CommitServerAddress");

			// 1b. Master 重启会话隔离 & version=0 初始空列表不拆健康连接
			var v4 = new Zeze.Builtin.Dbh2.Master.BCommitServerList.Data();
			v4.setVersion(4L);
			v4.getServers().add(new Zeze.Builtin.Dbh2.Master.BCommitServerInfo.Data("127.0.0.1", 22004, false));
			var svc = new Zeze.Net.Service("test-session-isolation");
			var oldMasterSock = newStubSocket(svc, false);
			var newMasterSock = newStubSocket(svc, false);
			var activeSockField = Dbh2AgentManager.class.getDeclaredField("activeMasterSocket");
			activeSockField.setAccessible(true);
			var verField = Dbh2AgentManager.class.getDeclaredField("lastCommitServersVersion");
			verField.setAccessible(true);

			activeSockField.set(manager, oldMasterSock);
			manager.onMasterCommitServers(oldMasterSock, v4);
			assertEquals(java.util.List.of(Zeze.Util.KVNotNull.create("127.0.0.1", 22004)),
					manager.getCommitServers());

			// 模拟 Master 重启重连新 socket：宽限内收到 (v=0, []) 不得清空现有健康列表
			activeSockField.set(manager, newMasterSock);
			var connNanosField = Dbh2AgentManager.class.getDeclaredField("masterConnectedNanos");
			connNanosField.setAccessible(true);
			connNanosField.setLong(manager, System.nanoTime());
			verField.setLong(manager, -1L);
			var restartEmptyV0 = new Zeze.Builtin.Dbh2.Master.BCommitServerList.Data();
			restartEmptyV0.setVersion(0L);
			manager.onMasterCommitServers(newMasterSock, restartEmptyV0);
			assertEquals(java.util.List.of(Zeze.Util.KVNotNull.create("127.0.0.1", 22004)),
					manager.getCommitServers(), "Master 重启后宽限内收到 (v=0, []) 不得清空现有健康 CommitServer");

			// 旧 Master socket 滞留的高版本 v10 推送必须被会话代次隔离拦截，不得覆盖或卡死新 Master 版本
			var staleOldMasterV10 = new Zeze.Builtin.Dbh2.Master.BCommitServerList.Data();
			staleOldMasterV10.setVersion(10L);
			staleOldMasterV10.getServers().add(new Zeze.Builtin.Dbh2.Master.BCommitServerInfo.Data("127.0.0.1", 22099, false));
			manager.onMasterCommitServers(oldMasterSock, staleOldMasterV10);
			assertEquals(java.util.List.of(Zeze.Util.KVNotNull.create("127.0.0.1", 22004)),
					manager.getCommitServers(), "旧 Master 连接滞留的高版本推送必须被丢弃");
			assertEquals(0L, verField.getLong(manager), "旧 Master 连接不得抬高新会话的 lastCommitServersVersion");

			// 超过 Master 重启宽限期且旧连接全断时，(v=0, []) 允许清空避免永久空转重连
			connNanosField.setLong(manager, System.nanoTime() - TimeUnit.SECONDS.toNanos(60));
			manager.onMasterCommitServers(newMasterSock, restartEmptyV0);
			assertTrue(manager.getCommitServers().isEmpty(),
					"超 Master 重启宽限且旧协调器全部失联时，(v=0, []) 应允许清空");

			// 新 Master 真实更新 v1 正常生效
			var newMasterV1 = new Zeze.Builtin.Dbh2.Master.BCommitServerList.Data();
			newMasterV1.setVersion(1L);
			newMasterV1.getServers().add(new Zeze.Builtin.Dbh2.Master.BCommitServerInfo.Data("127.0.0.1", 22005, false));
			manager.onMasterCommitServers(newMasterSock, newMasterV1);
			assertEquals(java.util.List.of(Zeze.Util.KVNotNull.create("127.0.0.1", 22005)),
					manager.getCommitServers());
		} finally {
			manager.stop();
		}

		// 2. Master 侧拒绝已关闭连接的幽灵注册/订阅，以及同连接 draining=true -> false 倒退
		var master = new Zeze.Dbh2.Master.Master(tempDir.resolve("master-guard").toString(), new Config());
		try {
			var service = new Zeze.Net.Service("test-master-guard");
			var closedSocket = newStubSocket(service, true);

			var regClosed = new Zeze.Builtin.Dbh2.Master.RegisterCommitServer();
			regClosed.setSender(closedSocket);
			regClosed.Argument.setHost("127.0.0.1");
			regClosed.Argument.setPort(23001);
			regClosed.Argument.setDraining(false);
			var procReg = Zeze.Dbh2.Master.Master.class.getDeclaredMethod(
					"ProcessRegisterCommitServerRequest", Zeze.Builtin.Dbh2.Master.RegisterCommitServer.class);
			procReg.setAccessible(true);
			assertEquals(0L, procReg.invoke(master, regClosed));

			var subClosed = new Zeze.Builtin.Dbh2.Master.SubscribeCommitServers();
			subClosed.setSender(closedSocket);
			var procSub = Zeze.Dbh2.Master.Master.class.getDeclaredMethod(
					"ProcessSubscribeCommitServersRequest", Zeze.Builtin.Dbh2.Master.SubscribeCommitServers.class);
			procSub.setAccessible(true);
			assertEquals(0L, procSub.invoke(master, subClosed));

			var csField = Zeze.Dbh2.Master.Master.class.getDeclaredField("commitServers");
			csField.setAccessible(true);
			var subsField = Zeze.Dbh2.Master.Master.class.getDeclaredField("commitServerSubscribers");
			subsField.setAccessible(true);
			assertTrue(((java.util.Map<?, ?>)csField.get(master)).isEmpty(), "已关闭连接不得写入 commitServers");
			assertTrue(((java.util.Set<?>)subsField.get(master)).isEmpty(), "已关闭连接不得写入 commitServerSubscribers");

			// 未关闭连接先注册 draining=true，再尝试发送 draining=false 必须被忽略
			var openSocket = newStubSocket(service, false);
			var regDraining = new Zeze.Builtin.Dbh2.Master.RegisterCommitServer();
			regDraining.setSender(openSocket);
			regDraining.Argument.setHost("127.0.0.1");
			regDraining.Argument.setPort(23002);
			regDraining.Argument.setDraining(true);
			assertEquals(0L, procReg.invoke(master, regDraining));

			var regRevert = new Zeze.Builtin.Dbh2.Master.RegisterCommitServer();
			regRevert.setSender(openSocket);
			regRevert.Argument.setHost("127.0.0.1");
			regRevert.Argument.setPort(23002);
			regRevert.Argument.setDraining(false);
			assertEquals(0L, procReg.invoke(master, regRevert));

			@SuppressWarnings("unchecked")
			var map = (java.util.Map<Zeze.Net.AsyncSocket, Zeze.Builtin.Dbh2.Master.BCommitServerInfo.Data>)csField.get(master);
			assertTrue(requireNonNull(map.get(openSocket)).isDraining(),
					"同连接已上报 draining=true 后不得被晚到的 draining=false 倒退覆盖");
		} finally {
			master.close();
		}
	}

	@Test
	void testCommitAgentPreSendIsTransientAndPostSendDisconnectNeverFailsOver(@TempDir Path tempDir) throws Exception {
		Task.tryInitThreadPool();

		// 1. PreSendConnectException 必须继承 PreCommitConflictException（避免上层误判 TAINTED_HALT）
		var preSend = new CommitAgent.PreSendConnectException("connect down", null);
		assertInstanceOf(CommitRocks.PreCommitConflictException.class, preSend);

		// 2. 启动一个收到 Commit 请求后立即强断连接的桩服务端（触发客户端已发包后 Procedure.ErrorSendFail）：
		//    CommitAgent.commit() 必须抛普通 RuntimeException 而绝非 PreSendConnectException（杜绝发包后双写 failover）
		var dropService = new Zeze.Net.Service("test-drop-after-recv", new Config());
		dropService.getConfig().addAcceptor(new Acceptor(0, "127.0.0.1"));
		dropService.AddFactoryHandle(Zeze.Builtin.Dbh2.Commit.Commit.TypeId_,
				new Zeze.Net.Service.ProtocolFactoryHandle<>(Zeze.Builtin.Dbh2.Commit.Commit::new, p -> {
					var sender = p.getSender();
					if (sender != null)
						sender.close(null);
					return 0;
				}, Zeze.Transaction.TransactionLevel.None, Zeze.Transaction.DispatchMode.Normal));
		dropService.start();
		var agent = new CommitAgent(false, 1_000);
		agent.start();
		try {
			var port = new int[1];
			dropService.getConfig().forEachAcceptor2(a -> {
				var tcp = a.getSocket() instanceof Zeze.Net.TcpSocket ts ? ts.getLocalInet() : null;
				port[0] = tcp != null ? tcp.getPort() : a.getPort();
				return false;
			});
			var batches = new BPrepareBatches.Data();
			batches.getDatas().put(RAFT_STUB, new BPrepareBatch.Data("", "db", "t1", 1L, 1L, null));

			var ex = assertThrows(RuntimeException.class,
					() -> agent.commit("127.0.0.1", port[0], batches, 5_000));
			assertFalse(ex instanceof CommitAgent.PreSendConnectException,
					"已发包后的连接中断（ErrorSendFail）绝不得映射为 PreSendConnectException 触发 failover: " + ex);
			assertFalse(ex instanceof CommitRocks.PreCommitConflictException,
					"已发包后的未知断连结果不得归类为 PreCommitConflictException: " + ex);
		} finally {
			agent.stop();
			dropService.stop();
		}
	}

	@Test
	void testDrainWaitsForPreInFlightCommitStopsCleanlyAndCachesAcceptor(@TempDir Path tempDir) throws Exception {
		Task.tryInitThreadPool();
		var server = newCommitServer(tempDir.resolve("cs-drain-toctou"), 939);
		try {
			// 1. commitServiceAcceptor 启动后缓存同一实例（避免每笔请求重复解析主机地址）
			var epFirst = server.getAcceptorAddress();
			var epSecond = server.getAcceptorAddress();
			assertSame(epFirst, epSecond, "启动后 commitServiceAcceptor 应返回缓存实例");

			// 2. 模拟请求已进入 ProcessCommitRequest（activeCommits=1）但尚未进入 inFlightTids（如阻塞在 nextTransactionId）
			var activeField = Commit.class.getDeclaredField("activeCommits");
			activeField.setAccessible(true);
			var activeCommits = (AtomicInteger)activeField.get(server.getCommit());
			activeCommits.incrementAndGet();
			try {
				assertEquals(0, server.getInFlightCount());
				assertFalse(server.drain(150L),
						"activeCommits > 0 时即使 inFlightTids==0，drain() 也必须等待而不得误判排空完成");
			} finally {
				activeCommits.decrementAndGet();
			}
			assertTrue(server.drain(2_000L), "activeCommits 归零后 drain() 应立即成功");
		} finally {
			server.close();
		}
		// 3. close() 后调用 drain() 必须返回 false，Commit.stop() 已置 draining=true，且 countPendingCommits() 返回 -1
		assertTrue(server.isDraining(), "Commit.stop() 必须先置 draining=true 便于停机窗口优雅拒绝");
		assertFalse(server.drain(1_000L), "已关闭的 CommitServer 调用 drain() 必须返回 false");
		assertEquals(-1, server.countPendingCommits(), "已关闭的 CommitServer countPendingCommits() 必须返回 -1");

		// 3b. 并发 connectMaster 卡在不可达端口时，CommitServer.close() 必须毫秒级返回而不被 masterInitLock 阻塞 5s~20s
		var csBlocking = newCommitServer(tempDir.resolve("cs-close-unblock"), 941);
		int deadPort;
		try (var ss = new java.net.ServerSocket(0)) {
			deadPort = ss.getLocalPort();
		}
		var connectStarted = new CountDownLatch(1);
		var connectFinished = new CountDownLatch(1);
		new Thread(() -> {
			connectStarted.countDown();
			try {
				csBlocking.connectMaster("127.0.0.1_" + deadPort);
			} catch (Throwable ignored) {
			} finally {
				connectFinished.countDown();
			}
		}, "cs-connect-unreachable").start();
		assertTrue(connectStarted.await(2, TimeUnit.SECONDS));
		Thread.sleep(100);
		long closeStart = System.nanoTime();
		csBlocking.close();
		long closeElapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - closeStart);
		assertTrue(closeElapsedMs < 2_500L,
				"CommitServer.close() 不得被阻塞中的 ensureMasterConnection 拖死，实际耗时=" + closeElapsedMs + "ms");
		assertTrue(connectFinished.await(3, TimeUnit.SECONDS), "close() 必须唤醒阻塞中的 connectMaster 线程");

		// 4. CommitRocks.nextTransactionId 瞬态故障归类为 PreCommitConflictException；close() 后 countPendingCommits 返回 -1
		try (var failingHost = new Dbh2AgentStubSupport.SequencedCoordinatorHost() {
			@Override
			public long nextTransactionId(String masterName) {
				throw new IllegalStateException("Send Fail.");
			}
		}) {
			var rocks = newRocks(tempDir.resolve("rocks-tid-fail"), failingHost, 940);
			try {
				var batches = new BPrepareBatches.Data();
				batches.getDatas().put(RAFT_STUB, new BPrepareBatch.Data("", "db", "t1", 1L, 1L, null));
				assertThrows(CommitRocks.PreCommitConflictException.class,
						() -> rocks.commitDecide("127.0.0.1", 1, batches),
						"nextTransactionId 瞬态失败必须归类为 PreCommitConflictException，避免误触发 TAINTED_HALT");
			} finally {
				rocks.close();
			}
			assertEquals(-1, rocks.countPendingCommits(), "CommitRocks 关闭后 countPendingCommits 必须返回 -1 而非 0");
		}
	}

	@Test
	void testCommitAgentInlineDispatchNoDeadlockAndStoppedNotTransient(@TempDir Path tempDir) throws Exception {
		Task.tryInitThreadPool();

		// 1. 构造立即回包的桩 Commit 服务端，验证 CommitAgent.Service.dispatchRpcResponse 内联执行（不依赖 Normal 线程池）
		var okService = new Zeze.Net.Service("test-inline-commit", new Config());
		okService.getConfig().addAcceptor(new Acceptor(0, "127.0.0.1"));
		okService.AddFactoryHandle(Zeze.Builtin.Dbh2.Commit.Commit.TypeId_,
				new Zeze.Net.Service.ProtocolFactoryHandle<>(Zeze.Builtin.Dbh2.Commit.Commit::new, p -> {
					p.SendResult();
					return 0;
				}, Zeze.Transaction.TransactionLevel.None, Zeze.Transaction.DispatchMode.Direct));
		okService.start();
		var agent = new CommitAgent(false, 1_000);
		agent.start();
		try {
			var port = new int[1];
			okService.getConfig().forEachAcceptor2(a -> {
				var tcp = a.getSocket() instanceof Zeze.Net.TcpSocket ts ? ts.getLocalInet() : null;
				port[0] = tcp != null ? tcp.getPort() : a.getPort();
				return false;
			});

			// 验证 dispatchRpcResponse 直接同步在调用线程执行回调（无需 Normal 池调度）
			var callerThread = Thread.currentThread();
			var callbackThread = new AtomicReference<Thread>();
			var svcField = CommitAgent.class.getDeclaredField("service");
			svcField.setAccessible(true);
			var commitAgentService = (CommitAgent.Service)svcField.get(agent);
			var dummyCommit = new Zeze.Builtin.Dbh2.Commit.Commit();
			commitAgentService.dispatchRpcResponse(dummyCommit, p -> {
				callbackThread.set(Thread.currentThread());
				return 0;
			}, null);
			assertSame(callerThread, callbackThread.get(),
					"CommitAgent.Service.dispatchRpcResponse 必须内联执行，避免 Normal 线程池饱和自死锁");

			var batches = new BPrepareBatches.Data();
			batches.getDatas().put(RAFT_STUB, new BPrepareBatch.Data("", "db", "t1", 1L, 1L, null));
			assertDoesNotThrow(() -> agent.commit("127.0.0.1", port[0], batches, 5_000));

			// 2. stopped 后调用 commit() 必须直接抛 IllegalStateException，绝不包装为 PreSendConnectException
			agent.stop();
			RuntimeException stoppedEx = assertThrows(RuntimeException.class,
					() -> agent.commit("127.0.0.1", port[0], batches, 5_000));
			assertInstanceOf(IllegalStateException.class, stoppedEx);
			assertFalse(stoppedEx instanceof CommitRocks.PreCommitConflictException,
					"CommitAgent stopped 后绝不得误判为可重试 PreSendConnectException");
		} finally {
			agent.stop();
			okService.stop();
		}
	}

	@Test
	void testReconcileConnectorsDefersStopUntilInFlightCommitCompletes() throws Exception {
		Task.tryInitThreadPool();
		var inFlightEntered = new CountDownLatch(1);
		var releaseReply = new CountDownLatch(1);
		var slowService = new Zeze.Net.Service("test-drain-inflight-commit", new Config());
		slowService.getConfig().addAcceptor(new Acceptor(0, "127.0.0.1"));
		slowService.AddFactoryHandle(Zeze.Builtin.Dbh2.Commit.Commit.TypeId_,
				new Zeze.Net.Service.ProtocolFactoryHandle<>(Zeze.Builtin.Dbh2.Commit.Commit::new, p -> {
					inFlightEntered.countDown();
					try {
						releaseReply.await(10, TimeUnit.SECONDS);
					} catch (InterruptedException ignored) {
						Thread.currentThread().interrupt();
					}
					p.SendResult();
					return 0;
				}, Zeze.Transaction.TransactionLevel.None, Zeze.Transaction.DispatchMode.Normal));
		slowService.start();
		var agent = new CommitAgent(true, 2_000);
		agent.start();
		try {
			var port = new int[1];
			slowService.getConfig().forEachAcceptor2(a -> {
				var tcp = a.getSocket() instanceof Zeze.Net.TcpSocket ts ? ts.getLocalInet() : null;
				port[0] = tcp != null ? tcp.getPort() : a.getPort();
				return false;
			});

			var batches = new BPrepareBatches.Data();
			batches.getDatas().put(RAFT_STUB, new BPrepareBatch.Data("", "db", "t1", 1L, 1L, null));
			var commitError = new AtomicReference<Throwable>();
			var commitDone = new CountDownLatch(1);
			new Thread(() -> {
				try {
					agent.commit("127.0.0.1", port[0], batches, 5_000);
				} catch (Throwable ex) {
					commitError.set(ex);
				} finally {
					commitDone.countDown();
				}
			}, "inflight-commit").start();

			assertTrue(inFlightEntered.await(5, TimeUnit.SECONDS), "Commit RPC 应已送达服务端并处于在途态");

			// 模拟 CommitServer.drain() 导致 Master 摘除该节点，同时传入非法端口验证 ensureNew 异常也不跳过清理
			agent.reconcileConnectors(java.util.Set.of(), java.util.List.of(), true);
			assertFalse(agent.isConnected("127.0.0.1", port[0]), "摘除后不得再被视为活跃可路由连接");

			var drainingField = CommitAgent.class.getDeclaredField("drainingConnectors");
			drainingField.setAccessible(true);
			var draining = (java.util.Set<?>)drainingField.get(agent);
			assertEquals(1, draining.size(), "存在在途 Commit RPC 时必须延迟关闭连接器而非强杀");
			var managed = draining.iterator().next();
			var connField = managed.getClass().getDeclaredField("connector");
			connField.setAccessible(true);
			var drainingConnector = (Zeze.Net.Connector)connField.get(managed);
			assertFalse(drainingConnector.isAutoReconnect(), "移入 drainingConnectors 时必须关闭 autoReconnect 防无效重连");

			// 放行服务端回包：在途 Commit 必须完整成功返回，随后连接器自动关闭清空 drainingConnectors
			releaseReply.countDown();
			assertTrue(commitDone.await(5, TimeUnit.SECONDS));
			assertNull(commitError.get(), "优雅摘除 draining 节点绝不得强杀在途 Commit RPC");
			assertTrue(draining.isEmpty(), "最后一笔在途 Commit 完成后必须立刻停止并释放已摘除连接器");
		} finally {
			releaseReply.countDown();
			agent.stop();
			slowService.stop();
		}
	}

	private static Zeze.Net.AsyncSocket newStubSocket(Zeze.Net.Service service, boolean closed) {
		var so = new Zeze.Net.AsyncSocket(service) {
			@Override
			public Type getType() {
				return Type.eServerSocket;
			}

			@Override
			protected void doClose(@org.jspecify.annotations.Nullable Throwable ex, boolean gracefully) {
			}

			@Override
			public boolean Send(byte[] bytes, int offset, int length) {
				return !isClosed();
			}

			@Override
			public Zeze.Util.@org.jspecify.annotations.Nullable TimeThrottle getTimeThrottle() {
				return null;
			}

			@Override
			public java.net.@org.jspecify.annotations.Nullable SocketAddress getRemoteAddress() {
				return null;
			}
		};
		if (closed)
			so.close(null);
		return so;
	}

	private static void awaitCommitServers(Dbh2AgentManager manager,
										   java.util.Set<Zeze.Util.KVNotNull<String, Integer>> expected)
			throws InterruptedException {
		long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
		while (System.nanoTime() < deadline) {
			if (new java.util.HashSet<>(manager.getCommitServers()).equals(expected))
				return;
			Thread.sleep(20);
		}
		assertEquals(expected, new java.util.HashSet<>(manager.getCommitServers()));
	}
}
