package Zeze.Dbh2;

import static java.util.Objects.requireNonNull;
import static org.mockito.AdditionalAnswers.delegatesTo;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.withSettings;

import harness.Extra;
import harness.Fast;
import java.io.File;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import Zeze.Builtin.Dbh2.BPrepareBatch;
import Zeze.Builtin.Dbh2.Get;
import Zeze.Builtin.Dbh2.Master.BMigrationPlan;
import Zeze.IModule;
import Zeze.Net.Binary;
import Zeze.Raft.LogSequence;
import Zeze.Raft.RaftConfig;
import Zeze.Util.RocksDatabase;
import Zeze.Util.Task;
import Zeze.Util.TaskOneByOneByKey;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * 收尾 apply 与锁外并发查询的“正向交错”确定性回归：
 * 查询线程已按旧 epoch 通过入口校验、在读数据之前暂停，收尾（begin/freeze/finalizeMigration）在其间完整执行
 * （更新 descriptor + 物理删除迁出键域），查询恢复后读数据——此时 Get/Walk/WalkKey 必须检测 descriptor 变化
 * 并返回 eEpochMismatch，绝不得返回权威 null 或正常 bucketEnd 导致数据静默丢失。
 */
@Fast
@Extra
public class TestQueryPausedAcrossFinalizeRedirectsNotFalseMiss {
	private static final TaskOneByOneByKey taskOneByOne = new TaskOneByOneByKey();

	private static final String RAFT = """
			<?xml version="1.0" encoding="utf-8"?>
			<raft Name="">
				<node Host="127.0.0.1" Port="19380"/>
				<node Host="127.0.0.1" Port="19381"/>
				<node Host="127.0.0.1" Port="19382"/>
			</raft>
			""";

	private static final long EPOCH_MISMATCH = IModule.errorCode(AbstractDbh2.ModuleId, AbstractDbh2.eEpochMismatch);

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

	private static Zeze.Dbh2.Dbh2 waitLeaderNode(List<Zeze.Dbh2.Dbh2> nodes) throws InterruptedException {
		for (var i = 0; i < 300; ++i) {
			for (var n : nodes)
				if (n.getRaft().isLeader())
					return n;
			Thread.sleep(50);
		}
		throw new AssertionError("raft leader not elected");
	}

	private static final AtomicInteger tid = new AtomicInteger();

	private static void put(Dbh2Agent agent, String db, String table, Binary key) throws Exception {
		var batch = new BPrepareBatch.Data("", db, table, 1L, 1L, null);
		batch.getBatch().getPuts().put(key, new Binary(new byte[]{(byte)9}));
		batch.getBatch().setTid(tid.incrementAndGet());
		var f = agent.prepareBatch(batch);
		f.await();
		Assertions.assertEquals(0, f.get().getResultCode());
		agent.commitBatch(batch.getBatch().getTid()).await();
	}

	private static final class Interleave {
		final CountDownLatch queryAtPausePoint = new CountDownLatch(1);
		final CountDownLatch finalizeDone = new CountDownLatch(1);
		final Bucket bucket;
		final Bucket delegate;
		final AtomicBoolean armed = new AtomicBoolean(true);

		Interleave(Dbh2StateMachine stateMachine) throws ReflectiveOperationException {
			delegate = requireNonNull(stateMachine.getBucket());
			bucket = mock(Bucket.class, withSettings().defaultAnswer(delegatesTo(delegate)));
			var field = Dbh2StateMachine.class.getDeclaredField("bucket");
			field.setAccessible(true);
			field.set(stateMachine, bucket);
		}

		void pauseGet(Binary key) throws Exception {
			doAnswer(invocation -> {
				pauseUntilFinalized();
				return delegate.get(key);
			}).when(bucket).get(key);
		}

		void pauseWalk() {
			doAnswer(invocation -> {
				pauseUntilFinalized();
				return delegate.getData();
			}).when(bucket).getData();
		}

		void pauseUntilFinalized() {
			if (!armed.compareAndSet(true, false))
				return;
			queryAtPausePoint.countDown();
			try {
				Assertions.assertTrue(finalizeDone.await(30, TimeUnit.SECONDS), "finalize within budget");
			} catch (InterruptedException e) {
				throw new RuntimeException(e);
			}
		}

		void runFinalizeAndRelease(Runnable finalizeApply) {
			try {
				Assertions.assertTrue(queryAtPausePoint.await(30, TimeUnit.SECONDS), "query at pause point");
			} catch (InterruptedException e) {
				throw new RuntimeException(e);
			}
			try {
				finalizeApply.run();
			} finally {
				finalizeDone.countDown();
			}
		}
	}

	private static void closeNodes(List<Zeze.Dbh2.Dbh2> nodes, RocksDatabase rocks) throws Exception {
		for (var n : nodes) {
			n.close();
			LogSequence.deleteDirectory(new File(requireNonNull(n.getRaft().getRaftConfig().getDbHome())));
		}
		rocks.close();
	}

	@Timeout(120)
	@Test
	public void testGetPausedAfterMetaCheckAcrossSplitFinalizeAnswersEpochMismatch(@TempDir Path tempDir) throws Exception {
		Task.tryInitThreadPool();
		var db = "database";
		var table = "table1";
		var rocks = new RocksDatabase(tempDir.resolve("dbh2ForwardSplit").toString());
		var nodes = startBucket(rocks, tempDir);
		var agent = new Dbh2Agent(RAFT);
		try {
			RaftBucketTopologySupport.initServingBucket(agent, db, table, 1L, 1L);
			var leaderNode = waitLeaderNode(nodes);
			var leader = leaderNode.getStateMachine();

			var key = new Binary(new byte[]{0x30});
			put(agent, db, table, key);
			Assertions.assertNotNull(agent.get(db, table, key, 1L, 1L).value());

			var interleave = new Interleave(leader);
			interleave.pauseGet(key);
			var get = new Get();
			get.Argument.setDatabase(db);
			get.Argument.setTable(table);
			get.Argument.setKey(key);
			get.Argument.setExpectedBucketId(1L);
			get.Argument.setExpectedEpoch(1L);
			var rc = new AtomicLong(-1);
			var getError = new AtomicReference<@Nullable Throwable>();
			var getThread = new Thread(() -> {
				try {
					rc.set(leaderNode.ProcessGetRequest(get));
				} catch (Throwable e) {
					getError.set(e);
				}
			});
			getThread.start();
			var plan = new BMigrationPlan.Data();
			plan.setMigrationId(10L);
			plan.setSourceBucketId(1L);
			plan.setSourceEpoch(1L);
			plan.setIsMove(false);
			plan.setSplitKey(new Binary(new byte[]{0x28}));
			plan.setNewSourceEpoch(2L);
			interleave.runFinalizeAndRelease(() -> {
				Assertions.assertTrue(leader.beginMigration(plan));
				Assertions.assertTrue(leader.freezeMigration(10L));
				Assertions.assertTrue(leader.finalizeMigration(plan));
			});
			getThread.join(30_000);
			Assertions.assertFalse(getThread.isAlive());
			Assertions.assertNull(getError.get());
			Assertions.assertNull(leader.getBucket().getData().get(key.bytesUnsafe(), key.getOffset(), key.size()));
			Assertions.assertFalse(rc.get() == 0 && get.Result.isNull(), "正向交错下 Get 不得权威 null");
			Assertions.assertEquals(EPOCH_MISMATCH, rc.get(), "正向交错下 Get 必须返回 eEpochMismatch");
		} finally {
			agent.close();
			closeNodes(nodes, rocks);
		}
	}

	@Timeout(120)
	@Test
	public void testGetPausedAfterMetaCheckAcrossMoveFinalizeAnswersEpochMismatch(@TempDir Path tempDir) throws Exception {
		Task.tryInitThreadPool();
		var db = "database";
		var table = "table1";
		var rocks = new RocksDatabase(tempDir.resolve("dbh2ForwardMove").toString());
		var nodes = startBucket(rocks, tempDir);
		var agent = new Dbh2Agent(RAFT);
		try {
			RaftBucketTopologySupport.initServingBucket(agent, db, table, 1L, 1L);
			var leaderNode = waitLeaderNode(nodes);
			var leader = leaderNode.getStateMachine();

			var key = new Binary(new byte[]{0x55});
			put(agent, db, table, key);
			Assertions.assertNotNull(agent.get(db, table, key, 1L, 1L).value());

			var interleave = new Interleave(leader);
			interleave.pauseGet(key);
			var get = new Get();
			get.Argument.setDatabase(db);
			get.Argument.setTable(table);
			get.Argument.setKey(key);
			get.Argument.setExpectedBucketId(1L);
			get.Argument.setExpectedEpoch(1L);
			var rc = new AtomicLong(-1);
			var getError = new AtomicReference<@Nullable Throwable>();
			var getThread = new Thread(() -> {
				try {
					rc.set(leaderNode.ProcessGetRequest(get));
				} catch (Throwable e) {
					getError.set(e);
				}
			});
			getThread.start();
			var plan = new BMigrationPlan.Data();
			plan.setMigrationId(11L);
			plan.setSourceBucketId(1L);
			plan.setSourceEpoch(1L);
			plan.setIsMove(true);
			plan.setNewSourceEpoch(2L);
			interleave.runFinalizeAndRelease(() -> {
				Assertions.assertTrue(leader.beginMigration(plan));
				Assertions.assertTrue(leader.freezeMigration(11L));
				Assertions.assertTrue(leader.finalizeMigration(plan));
			});
			getThread.join(30_000);
			Assertions.assertFalse(getThread.isAlive());
			Assertions.assertNull(getError.get());
			Assertions.assertFalse(rc.get() == 0 && get.Result.isNull(), "正向交错下 Get 不得权威 null");
			Assertions.assertEquals(EPOCH_MISMATCH, rc.get(), "正向交错下 Get 必须返回 eEpochMismatch");
		} finally {
			agent.close();
			closeNodes(nodes, rocks);
		}
	}

	@Timeout(120)
	@ParameterizedTest
	@CsvSource({"false,false", "false,true", "true,false", "true,true"})
	public void testWalkPausedAfterMetaCheckAcrossSplitFinalizeAnswersEpochMismatch(boolean keyOnly, boolean desc,
																					@TempDir Path tempDir) throws Exception {
		Task.tryInitThreadPool();
		var db = "database";
		var table = "table1";
		var rocks = new RocksDatabase(tempDir.resolve("dbh2ForwardWalk").toString());
		var nodes = startBucket(rocks, tempDir);
		var agent = new Dbh2Agent(RAFT);
		try {
			RaftBucketTopologySupport.initServingBucket(agent, db, table, 1L, 1L);
			var leaderNode = waitLeaderNode(nodes);
			var leader = leaderNode.getStateMachine();

			for (var i = 1; i <= 9; ++i)
				put(agent, db, table, new Binary(new byte[]{(byte)i}));

			var interleave = new Interleave(leader);
			var cursorKey = new Binary(new byte[]{6});
			interleave.pauseWalk();
			var resultCode = new AtomicLong(-1);
			var rows = new AtomicInteger(-1);
			var walkError = new AtomicReference<@Nullable Throwable>();
			var walkThread = new Thread(() -> {
				try {
					if (keyOnly) {
						var r = agent.walkKey(cursorKey, 3, desc, null, 1L, 1L);
						resultCode.set(r.getResultCode());
						rows.set(r.Result.getKeys().size());
					} else {
						var r = agent.walk(cursorKey, 3, desc, null, 1L, 1L);
						resultCode.set(r.getResultCode());
						rows.set(r.Result.getKeyValues().size());
					}
				} catch (Throwable e) {
					walkError.set(e);
				}
			});
			walkThread.start();
			var plan = new BMigrationPlan.Data();
			plan.setMigrationId(12L);
			plan.setSourceBucketId(1L);
			plan.setSourceEpoch(1L);
			plan.setIsMove(false);
			plan.setSplitKey(new Binary(new byte[]{5}));
			plan.setNewSourceEpoch(2L);
			interleave.runFinalizeAndRelease(() -> {
				Assertions.assertTrue(leader.beginMigration(plan));
				Assertions.assertTrue(leader.freezeMigration(12L));
				Assertions.assertTrue(leader.finalizeMigration(plan));
			});
			walkThread.join(30_000);
			Assertions.assertFalse(walkThread.isAlive());
			Assertions.assertNull(walkError.get());
			Assertions.assertEquals(EPOCH_MISMATCH, resultCode.get(),
					"正向交错下 Walk 必须返回 eEpochMismatch（触发 reload 重定位）");
			Assertions.assertEquals(0, rows.get(), "epoch mismatch 应答不得携带行");
		} finally {
			agent.close();
			closeNodes(nodes, rocks);
		}
	}
}
