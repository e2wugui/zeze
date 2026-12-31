package Zeze.Dbh2;

import static java.util.Objects.requireNonNull;
import static org.junit.jupiter.api.Assertions.*;

import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import Zeze.Builtin.Dbh2.Commit.BPrepareBatches;
import Zeze.Config;
import Zeze.Net.AcceptorConf;
import Zeze.Net.ServiceConf;
import Zeze.Raft.RaftConfig;
import Zeze.Serialize.ByteBuffer;
import Zeze.Transaction.LeaseFence;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.rocksdb.WriteOptions;

/** 两个独立的协调器共享 Master 和三副本桶。用 Decide/Deliver 边界控制交错，不依赖 RPC 耗时。 */
public class TestTransactionOrdering {
	private final Dbh2TestEnv env = new Dbh2TestEnv();
	private CommitServer first;
	private CommitServer second;

	private static Config config(int port) {
		var config = new Config();
		config.setServiceManager("disable");
		var service = new ServiceConf();
		service.addAcceptor(new AcceptorConf(port, "127.0.0.1"));
		config.getServiceConfMap().put("Zeze.Dbh2.Commit", service);
		return config;
	}

	@BeforeEach
	void setup() throws Exception {
		env.prepareNewEnvironment();
		first = requireNonNull(env.commitServer);
		second = new CommitServer(config(0), 102);
	}

	@AfterEach
	void cleanup() throws Exception {
		try {
			if (second != null)
				second.close();
		} finally {
			env.stopAll();
		}
	}

	private static ByteBuffer bytes(int n) {
		return ByteBuffer.Wrap(new byte[]{(byte)n});
	}

	private BPrepareBatches.Data write(int key, int value, int... tables) throws Exception {
		return batches(key, value, 0, tables);
	}

	private BPrepareBatches.Data batches(int key, int value, long seq, int... tables) throws Exception {
		var db = requireNonNull(env.database);
		try (var tx = (Database.Dbh2Transaction)db.beginTransaction()) {
			for (int table : tables)
				env.tables.get(table).replace(tx, bytes(key), bytes(value));
			if (seq > 0)
				db.checkAndAdvanceFence(tx, "ordering", 1, 0, seq);
			var field = Database.Dbh2Transaction.class.getDeclaredField("batches");
			field.setAccessible(true);
			var result = (BPrepareBatches.Data)field.get(tx);
			// 直接调用 Decide 时补上 Dbh2Transaction.commit 的标志传播。
			if (seq > 0) {
				for (var pb : result.getDatas().values())
					pb.getBatch().setFenced(true);
			}
			return result;
		}
	}

	private static CommitRocks.CommitDecision decide(CommitServer server, BPrepareBatches.Data batches) {
		var address = server.getAcceptorAddress();
		return requireNonNull(server.getRocks()).commitDecide(address.getKey(), address.getValue(), batches);
	}

	private static void commit(CommitServer server, BPrepareBatches.Data batches) {
		requireNonNull(server.getRocks()).commitDeliver(decide(server, batches));
	}

	private static void conflict(CommitServer server, BPrepareBatches.Data batches) throws Exception {
		var ex = assertThrowsExactly(CommitRocks.PreCommitConflictException.class, () -> decide(server, batches));
		assertEquals("prepare error=-1", ex.getCause().getMessage());
		assertEquals(0, server.countPendingCommits());
	}

	private static String bucket(BPrepareBatches.Data batches, int index) {
		return batches.getDatas().entrySet().stream()
				.filter(e -> e.getValue().getTable().equals("table" + index)).findFirst().orElseThrow().getKey();
	}

	// 桶已提交，但不把 ACK 交给协调器，保留持久化的提交点。
	private static void apply(CommitServer server, String raft, long tid) throws Exception {
		assertEquals(0, server.openBucket(raft).commitBatch(tid).getNonNull(30, TimeUnit.SECONDS).getResultCode());
		assertEquals(1, server.countPendingCommits());
	}

	private static void restartAndRedo(CommitServer server, int id) throws Exception {
		assertEquals(1, server.countPendingCommits());
		int port = server.getAcceptorAddress().getValue();
		server.close();
		try (var restarted = new CommitServer(config(port), id)) {
			assertTrue(restarted.drain(30_000));
			assertEquals(0, restarted.countPendingCommits());
		}
	}

	private void check(int table, int key, int value) throws Exception {
		assertEquals(bytes(value), env.tables.get(table).find(bytes(key)));
	}

	@Test
	void pendingCommitBlocksConflictingPrepare() throws Exception {
		var pending = decide(first, write(1, 10, 0));
		assertEquals(Commit.eResolveCommit, requireNonNull(first.getRocks()).resolve(pending.tid));
		conflict(second, write(1, 20, 0));
		assertNull(env.tables.getFirst().find(bytes(1)));
		restartAndRedo(first, 100);
		check(0, 1, 10);
		commit(second, write(1, 20, 0));
		check(0, 1, 20);
	}

	@Test
	void lateCommitDoesNotOverwriteNewValue() throws Exception {
		var old = write(1, 10, 0);
		apply(first, bucket(old, 0), decide(first, old).tid);
		check(0, 1, 10);
		commit(second, write(1, 20, 0));
		restartAndRedo(first, 100);
		check(0, 1, 20);
	}

	@Test
	void lateUndoDoesNotRemoveNewValue() throws Exception {
		var blocker = decide(first, write(1, 10, 1));
		var failed = write(1, 11, 0, 1);
		conflict(second, failed);
		var raft = bucket(failed, 0);
		long aborted = failed.getDatas().get(raft).getBatch().getTid();
		assertTrue(aborted > 0);
		assertNull(env.tables.getFirst().find(bytes(1)));
		commit(first, write(1, 20, 0));
		assertEquals(0, second.openBucket(raft).undoBatch(aborted).getNonNull(30, TimeUnit.SECONDS).getResultCode());
		check(0, 1, 20);
		requireNonNull(first.getRocks()).commitDeliver(blocker);
		check(1, 1, 10);
	}

	@Test
	void independentKeysCanCommitOutOfTidOrder() throws Exception {
		var a = decide(first, write(1, 10, 0));
		var b = decide(second, write(2, 20, 0));
		assertNotEquals(a.tid, b.tid);
		boolean aFirst = a.tid > b.tid;
		requireNonNull((aFirst ? first : second).getRocks()).commitDeliver(aFirst ? a : b);
		check(0, aFirst ? 1 : 2, aFirst ? 10 : 20);
		assertNull(env.tables.getFirst().find(bytes(aFirst ? 2 : 1)));
		requireNonNull((aFirst ? second : first).getRocks()).commitDeliver(aFirst ? b : a);
		check(0, 1, 10);
		check(0, 2, 20);
	}

	@Test
	void partialCommitAllowsLaterIndependentWrite() throws Exception {
		var old = write(1, 10, 0, 1);
		var pending = decide(first, old);
		apply(first, bucket(old, 0), pending.tid);
		check(0, 1, 10);
		assertNull(env.tables.get(1).find(bytes(1)));
		conflict(second, write(1, 15, 0, 1));
		commit(second, write(1, 20, 0));
		restartAndRedo(first, 100);
		check(0, 1, 20);
		check(1, 1, 10);
	}

	private static boolean compete(CyclicBarrier barrier, CommitServer server, BPrepareBatches.Data batches)
			throws Exception {
		barrier.await(10, TimeUnit.SECONDS);
		try {
			decide(server, batches);
			return true;
		} catch (CommitRocks.PreCommitConflictException ex) {
			assertEquals("prepare error=-1", ex.getCause().getMessage());
			return false;
		}
	}

	@Test
	void concurrentCoordinatorsConflictOnSameKey() throws Exception {
		var barrier = new CyclicBarrier(2);
		var a = write(1, 10, 0);
		var b = write(1, 20, 0);
		try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
			var f1 = pool.submit(() -> compete(barrier, first, a));
			var f2 = pool.submit(() -> compete(barrier, second, b));
			boolean won = f1.get(60, TimeUnit.SECONDS);
			assertNotEquals(won, f2.get(60, TimeUnit.SECONDS));
			assertEquals(0, (won ? second : first).countPendingCommits());
			restartAndRedo(won ? first : second, won ? 100 : 102);
			check(0, 1, won ? 10 : 20);
		}
	}

	@Test
	void deliveredCommitSurvivesCleanupFailureAndRestart() throws Exception {
		int port = first.getAcceptorAddress().getValue();
		var rocks = requireNonNull(first.getRocks());
		var decision = decide(first, write(1, 10, 0));
		// 决策已落盘。同步写和禁用 WAL 互斥，让 RocksDB 拒绝后续的本地清理批次。
		try (var invalid = new WriteOptions().setSync(true).setDisableWAL(true)) {
			rocks.setWriteOptions(invalid);
			try {
				assertDoesNotThrow(() -> rocks.commitDeliver(decision));
				assertEquals(0, rocks.getInFlightCount());
				assertEquals(Commit.eCommitting, requireNonNull(rocks.queryForTest(decision.tid)).getState());
				assertEquals(1, first.countPendingCommits());
				check(0, 1, 10);
				assertFalse(first.drain(150));
			} finally {
				first.close();
			}
		}
		try (var restarted = new CommitServer(config(port), 100)) {
			assertTrue(restarted.drain(30_000));
			assertEquals(0, restarted.countPendingCommits());
			assertNull(requireNonNull(restarted.getRocks()).queryForTest(decision.tid));
		}
		check(0, 1, 10);
	}

	@Test
	void boundedPendingCountPreservesExactCountAndClosedState() throws Exception {
		var rocks = requireNonNull(first.getRocks());
		assertEquals(0, rocks.countPendingCommits(1));
		assertThrows(IllegalArgumentException.class, () -> rocks.countPendingCommits(0));
		var a = decide(first, write(1, 10, 0));
		var b = decide(first, write(2, 20, 0));
		var c = decide(first, write(3, 30, 0));
		assertEquals(1, rocks.countPendingCommits(1));
		assertEquals(2, rocks.countPendingCommits(2));
		assertEquals(3, rocks.countPendingCommits(4));
		assertEquals(3, first.countPendingCommits());
		rocks.commitDeliver(a);
		rocks.commitDeliver(b);
		rocks.commitDeliver(c);
		assertTrue(first.drain(2_000));
		assertEquals(0, rocks.countPendingCommits(1));
		assertEquals(0, first.countPendingCommits());
		first.close();
		assertEquals(-1, rocks.countPendingCommits(1));
		assertEquals(-1, rocks.countPendingCommits());
	}

	@Test
	void redoFromDifferentCoordinatorsPreservesLatestValue() throws Exception {
		var a = write(1, 10, 0);
		var b = write(1, 20, 0);
		apply(first, bucket(a, 0), decide(first, a).tid);
		int port = first.getAcceptorAddress().getValue();
		first.close();
		// 只暂停旧 redo 的发送时机。新事务进入 Prepare 并由第二个协调器重做后，再发送旧 Commit。
		var entered = new CountDownLatch(1);
		var release = new CountDownLatch(1);
		try (var restarted = new CommitServer(config(port), 100) {
			@Override
			public Dbh2Agent openBucket(String raftConfig) {
				entered.countDown();
				try {
					if (!release.await(90, TimeUnit.SECONDS))
						throw new IllegalStateException("timed out waiting for newer redo");
				} catch (InterruptedException e) {
					Thread.currentThread().interrupt();
					throw new IllegalStateException(e);
				}
				return super.openBucket(raftConfig);
			}
		}) {
			try {
				assertTrue(entered.await(15, TimeUnit.SECONDS));
				// 重启后没有前台事务，仅持久化的提交点仍须阻止 drain 成功。
				assertEquals(0, restarted.getInFlightCount());
				assertFalse(restarted.drain(100));
				decide(second, b);
				restartAndRedo(second, 102);
				check(0, 1, 20);
				assertEquals(1, restarted.countPendingCommits());
			} finally {
				release.countDown();
			}
			assertTrue(restarted.drain(30_000));
		}
		check(0, 1, 20);
	}

	@Test
	void fenceSequenceAcrossCoordinators() throws Exception {
		requireNonNull(env.database).activateFenceSlot("ordering", 1, 0);
		var old = batches(1, 10, 1, 0);
		var pending = decide(first, old);
		apply(first, bucket(old, 0), pending.tid);
		assertEquals(Commit.eResolvePending, requireNonNull(first.getRocks()).resolve(pending.tid));
		conflict(second, batches(2, 20, 2, 0));
		restartAndRedo(first, 100);
		commit(second, batches(2, 20, 2, 0));
		for (long seq : new long[]{1, 2}) {
			var stale = batches(2, 30, seq, 0);
			assertThrows(LeaseFence.FenceRejectedException.class, () -> decide(second, stale));
		}
		check(0, 1, 10);
		check(0, 2, 20);
	}

	@Test
	void latePrepareWithMissingDecisionResolvesAbort() throws Exception {
		commit(second, write(1, 20, 0));
		var old = write(1, 10, 0);
		var raft = bucket(old, 0);
		var pb = old.getDatas().get(raft);
		var endpoint = first.getAcceptorAddress();
		long tid = first.nextTransactionId(pb.getMaster());
		pb.getBatch().setTid(tid);
		pb.getBatch().setQueryIp(endpoint.getKey());
		pb.getBatch().setQueryPort(endpoint.getValue());
		assertEquals(Commit.eResolveAbort, requireNonNull(first.getRocks()).resolve(tid));

		// 模拟墓碑已淘汰，协调器也没有记录。只在测试集群缩短桶主动 Resolve 的等待。
		var names = RaftConfig.loadFromString(raft).getSortedNames();
		var field = Dbh2Manager.class.getDeclaredField("dbh2s");
		field.setAccessible(true);
		var age = Dbh2Config.class.getDeclaredField("bucketMaxTime");
		age.setAccessible(true);
		var nodes = new java.util.ArrayList<Dbh2>();
		for (var manager : env.managers) {
			@SuppressWarnings("unchecked")
			var buckets = (Map<String, Dbh2>)field.get(manager);
			var node = requireNonNull(buckets.get(names));
			age.setLong(node.getDbh2Config(), 1_000L);
			nodes.add(node);
		}
		var request = first.openBucket(raft).prepareBatch(pb, 10_000).getNonNull(15, TimeUnit.SECONDS);
		assertEquals(0, request.getResultCode());
		assertEquals(10_000, request.getTimeout());
		check(0, 1, 20);
		long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
		for (var node : nodes) {
			var sm = node.getStateMachine();
			while (!sm.isAbortedTid(tid) || sm.getTransactions().containsKey(tid)) {
				assertTrue(System.nanoTime() < deadline, "Resolve did not release the prepared key");
				Thread.sleep(20);
			}
			// 原 Raft 请求的已执行记录独立于 tid 墓碑，重发可回放原结果。
			assertTrue(requireNonNull(sm.getUniqueAppliedStub(request)).isApplied());
		}
		check(0, 1, 20);
		commit(second, write(1, 30, 0));
		check(0, 1, 30);
	}

	@Test
	void restartRestoresPreparedKeyLocks() throws Exception {
		var pending = decide(first, write(1, 10, 0));
		for (var manager : env.managers)
			manager.stop();
		env.managers.clear();
		for (int i = 0; i < 3; i++) {
			var manager = new Dbh2Manager(env.managerHome(i).toString(), "zeze" + i + ".xml");
			env.managers.add(manager);
			manager.start();
		}
		commit(second, write(2, 20, 0));
		conflict(second, write(1, 30, 0));
		requireNonNull(first.getRocks()).commitDeliver(pending);
		check(0, 1, 10);
		check(0, 2, 20);
		commit(second, write(1, 30, 0));
		check(0, 1, 30);
	}
}
