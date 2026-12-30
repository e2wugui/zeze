package Zeze.Transaction;

import java.net.InetAddress;
import java.util.ArrayList;
import java.util.Objects;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import Zeze.Application;
import Zeze.Config;
import Zeze.Net.TcpSocket;
import Zeze.Services.GlobalCoordinatorServer;
import Zeze.Services.GlobalCoordinatorConst;
import Zeze.Util.Task;
import Zeze.Util.TaskSpec;
import demo.Module1.tMemorySize;
import demo.Module1.tflush;
import harness.Fast;
import harness.FastServerIds;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * 跨进程 Global 缓存场景下，事务在 Redo 保留 holdLocks 时必须维持 TableKey 全局锁序：
 * 1. load(A) 需向 GlobalCoordinator 发起 Acquire(A) 时，必须先释放 holdLocks 中 >= A 的锁，避免与对端 Reduce 构成跨进程死锁；
 * 2. load(A)/selectDirty(A) 遇 r(A).fairLock 竞争时，须先释放 > A 的本地锁再等待，避免三方死锁；
 * 3. lockAndCheck 在 c == 0 路径需将 StateShare 提升为 StateModify（或遇 fairLock 竞争）时，须先释放 > A 的后缀锁；
 * 4. 缓存命中快路径与升序 Acquire 不应无谓释放既有 holdLocks。
 */
@Fast
@NullMarked
@Timeout(30)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
public class TestGlobalRedoLoadLockOrder {

	private static final AtomicInteger nextId = new AtomicInteger(FastServerIds.TEST_GLOBAL_REDO_LOAD_LOCK_ORDER);

	private static final class Node implements AutoCloseable {
		final Application app;
		final tflush table = new tflush();

		Node(int id, int port, String databaseUrl) throws Exception {
			var config = new Config();
			config.setServiceManager("disable");
			config.setServerId(id);
			config.setDefaultTableConf(new Config.TableConf());
			config.setGlobalCoordinatorHostNameOrAddress("127.0.0.1");
			config.setGlobalCoordinatorPort(port);
			config.setCheckpointMode(CheckpointMode.Table);
			config.setCheckpointPeriod(3_600_000);
			var database = new Config.DatabaseConf();
			database.setDatabaseType(Config.DbType.Memory);
			database.setDatabaseUrl(databaseUrl);
			config.getDatabaseConfMap().put("", database);
			app = new Application("GlobalRedoLoadLockOrder" + id, config);
			app.setSchemas(new demo.Schemas());
			app.addTable("", table);
			app.start();
		}

		Lockey lockey(long key) {
			return app.getLocks().get(new TableKey(table.getId(), key));
		}

		TableCache<Long, demo.Module1.BValue> cache() {
			return Objects.requireNonNull(table.getCache());
		}

		void writeKey(long key, int value) {
			Assertions.assertEquals(Procedure.Success, app.newProcedure(() -> {
				table.getOrAdd(key).setInt_1(value);
				return Procedure.Success;
			}, "Seed." + key).call());
		}

		int readKey(long key) {
			var out = new AtomicInteger(-1);
			Assertions.assertEquals(Procedure.Success, app.newProcedure(() -> {
				var v = table.get(key);
				int snapshot = v != null ? v.getInt_1() : -1;
				Transaction.whileCommit(() -> out.set(snapshot));
				return Procedure.Success;
			}, "Read." + key).call());
			return out.get();
		}

		@Override
		public void close() throws Exception {
			app.stop();
		}
	}

	// 同类方法串行。锁序场景各用独立键段，避免上个场景的缓存命中替代本次跨节点 Acquire。
	// 显式 checkpoint 的内存表用例仍单独部署。每个场景单独收口放行信号和工作任务。
	private @Nullable Deployment shared;

	@AfterAll
	@Timeout(30)
	void stopCluster() throws Exception {
		if (shared != null)
			shared.close();
	}

	private final class Scenario implements AutoCloseable {
		final Node nodeA;
		final Node nodeB;
		final ArrayList<CountDownLatch> gates = new ArrayList<>();
		final ArrayList<Future<Long>> workers = new ArrayList<>();

		Scenario() throws Exception {
			if (shared == null)
				shared = new Deployment();
			nodeA = shared.nodeA;
			nodeB = shared.nodeB;
		}

		CountDownLatch latch(int count) {
			var gate = new CountDownLatch(count);
			gates.add(gate);
			return gate;
		}

		Future<Long> submit(Procedure procedure) {
			Future<Long> worker = TaskSpec.ofProcedure(procedure).submitNow();
			workers.add(worker);
			return worker;
		}

		@Override
		public void close() {
			for (var gate : gates) {
				while (gate.getCount() > 0)
					gate.countDown();
			}
			// 断言中途失败也先放行并等待实际退出。cancel(true) 本身不能证明事务已经结束。
			try {
				Assertions.assertAll(workers.stream().map(worker ->
						(org.junit.jupiter.api.function.Executable)() -> worker.get(10, TimeUnit.SECONDS)));
			} finally {
				for (var worker : workers) {
					if (!worker.isDone())
						worker.cancel(true);
				}
			}
		}
	}

	private static final class Deployment implements AutoCloseable {
		final GlobalCoordinatorServer global = new GlobalCoordinatorServer();
		final Node nodeA;
		final Node nodeB;

		Deployment() throws Exception {
			Task.tryInitThreadPool();
			global.start(InetAddress.getLoopbackAddress(), 0, new Config());
			try {
				var field = GlobalCoordinatorServer.class.getDeclaredField("serverSocket");
				field.setAccessible(true);
				int port = Objects.requireNonNull(((TcpSocket)field.get(global)).getLocalInet()).getPort();
				int id = nextId.getAndAdd(2);
				String databaseUrl = "global_redo_load_lock_order_" + id;
				nodeA = new Node(id, port, databaseUrl);
				try {
					nodeB = new Node(id + 1, port, databaseUrl);
				} catch (Throwable e) {
					nodeA.close();
					throw e;
				}
			} catch (Throwable e) {
				global.stop();
				throw e;
			}
		}

		@Override
		public void close() throws Exception {
			try {
				nodeB.close();
			} finally {
				try {
					nodeA.close();
				} finally {
					global.stop();
				}
			}
		}
	}

	@Test
	void memoryTablesAreLocalWithGlobalCacheEnabled() throws Exception {
		try (var d = new Deployment()) {
			var tableA = new TableDynamic<>(d.nodeA.app, "MemoryWithGlobalCache", new tMemorySize());
			var tableB = new TableDynamic<>(d.nodeB.app, "MemoryWithGlobalCache", new tMemorySize());
			Assertions.assertNotNull(d.nodeA.app.getGlobalAgent());
			Assertions.assertNotNull(d.nodeB.app.getGlobalAgent());
			Assertions.assertFalse(tableA.hasGlobalAgent());
			Assertions.assertFalse(tableB.hasGlobalAgent());
			Assertions.assertEquals(Procedure.Success, d.nodeA.app.newProcedure(() -> {
				tableA.getOrAdd(1L).setV1(11);
				return Procedure.Success;
			}, "memory.local.nodeA").call());
			Assertions.assertEquals(Procedure.Success, d.nodeB.app.newProcedure(() -> {
				tableB.getOrAdd(1L).setV1(22);
				return Procedure.Success;
			}, "memory.local.nodeB").call());
			d.nodeA.app.checkpointRun();
			d.nodeB.app.checkpointRun();

			Assertions.assertEquals(11, Objects.requireNonNull(tableA.selectFromDatabase(1L)).getV1());
			Assertions.assertEquals(22, Objects.requireNonNull(tableB.selectFromDatabase(1L)).getV1());
		}
	}

	/**
	 * 复现核心跨进程死锁场景：
	 * nodeA 事务 1 在 Redo 轮持锁 A(1)，调用 load(B=2) 触发 Acquire(B) -> Reduce(B) on nodeB；
	 * nodeB 事务 2 在 Redo 轮持锁 B(2)，调用 load(A=1) 触发 Acquire(A) -> Reduce(A) on nodeA。
	 * 修复后：事务 2 在 load(A) 发起 Acquire 前先释放 B，双方均在远小于 reduceTimeout(17s) 内成功提交。
	 */
	@Test
	public void testRedoHoldLockLoadReverseOrderDoesNotDeadlock() throws Exception {
		try (var d = new Scenario()) {
			final long keyA = 1L;
			final long keyB = 2L;
			d.nodeA.writeKey(keyA, 10);
			d.nodeB.writeKey(keyB, 20);

			var t1Round = new AtomicInteger();
			var t2Round = new AtomicInteger();
			var t1Round1Loaded = d.latch(1);
			var t2Round1Loaded = d.latch(1);
			var t1ConflictDone = d.latch(1);
			var t2ConflictDone = d.latch(1);
			var bothInRound2 = d.latch(2);
			var t1HeldAOnRound2 = new AtomicBoolean(false);
			var t2HeldBOnRound2 = new AtomicBoolean(false);
			var t2ReleasedBAfterLoadA = new AtomicBoolean(false);

			Future<Long> f1 = d.submit(d.nodeA.app.newProcedure(() -> {
				int r = t1Round.incrementAndGet();
				var a = d.nodeA.table.getOrAdd(keyA);
				if (r == 1) {
					t1Round1Loaded.countDown();
					if (!t1ConflictDone.await(10, TimeUnit.SECONDS))
						return Procedure.Exception;
					a.setInt_1(a.getInt_1() + 1);
					return Procedure.Success;
				}
				if (r == 2) {
					t1HeldAOnRound2.set(d.nodeA.lockey(keyA).isWriteLockHeld());
					bothInRound2.countDown();
					if (!bothInRound2.await(10, TimeUnit.SECONDS))
						return Procedure.Exception;
				}
				var b = d.nodeA.table.getOrAdd(keyB);
				a.setInt_1(a.getInt_1() + 100);
				b.setInt_1(b.getInt_1() + 100);
				return Procedure.Success;
			}, "T1.HoldA.LoadB", TransactionLevel.Serializable));

			Future<Long> f2 = d.submit(d.nodeB.app.newProcedure(() -> {
				int r = t2Round.incrementAndGet();
				var b = d.nodeB.table.getOrAdd(keyB);
				if (r == 1) {
					t2Round1Loaded.countDown();
					if (!t2ConflictDone.await(10, TimeUnit.SECONDS))
						return Procedure.Exception;
					b.setInt_1(b.getInt_1() + 1);
					return Procedure.Success;
				}
				if (r == 2) {
					t2HeldBOnRound2.set(d.nodeB.lockey(keyB).isWriteLockHeld());
					bothInRound2.countDown();
					if (!bothInRound2.await(10, TimeUnit.SECONDS))
						return Procedure.Exception;
				}
				var a = d.nodeB.table.getOrAdd(keyA);
				if (r == 2)
					t2ReleasedBAfterLoadA.set(!d.nodeB.lockey(keyB).isWriteLockHeld());
				a.setInt_1(a.getInt_1() + 1000);
				b.setInt_1(b.getInt_1() + 1000);
				return Procedure.Success;
			}, "T2.HoldB.LoadA", TransactionLevel.Serializable));

			Assertions.assertTrue(t1Round1Loaded.await(10, TimeUnit.SECONDS));
			Assertions.assertTrue(t2Round1Loaded.await(10, TimeUnit.SECONDS));

			// 分别在本地制造一次冲突，使 T1/T2 均带 holdLocks 进入第 2 轮
			d.nodeA.writeKey(keyA, 11);
			d.nodeB.writeKey(keyB, 21);
			t1ConflictDone.countDown();
			t2ConflictDone.countDown();

			long start = System.nanoTime();
			Assertions.assertEquals(Procedure.Success, (long)f1.get(10, TimeUnit.SECONDS));
			Assertions.assertEquals(Procedure.Success, (long)f2.get(10, TimeUnit.SECONDS));
			long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);

			Assertions.assertTrue(t1HeldAOnRound2.get(), "T1 第 2 轮入口应保持 keyA 写锁");
			Assertions.assertTrue(t2HeldBOnRound2.get(), "T2 第 2 轮入口应保持 keyB 写锁");
			Assertions.assertTrue(t2ReleasedBAfterLoadA.get(), "T2 在 load(A) 发起 Acquire 前应已释放大于 A 的 keyB 锁");
			Assertions.assertTrue(elapsedMs < 8_000, "不应等待 reduceTimeout(17s)，实际耗时=" + elapsedMs + "ms");
			Assertions.assertEquals(11 + 100 + 1000, d.nodeA.readKey(keyA));
			Assertions.assertEquals(21 + 100 + 1000, d.nodeB.readKey(keyB));
		}
	}

	/**
	 * 验证 r(A).fairLock 三方死锁防护（load 路径）：
	 * nodeA 事务 1 持 A 等 Acquire(B)；nodeB 事务 3 持 r(A).fairLock 等 Acquire(A)；
	 * nodeB 事务 2 持 B 调 load(A) 时通过 tryEnterFairLock 发现竞争，先放 B 再阻塞等 fairLock，立即破环。
	 */
	@Test
	public void testRedoHoldLockFairLockContentionThreePartyDoesNotDeadlock() throws Exception {
		runFairLockContentionThreeParty(false, 11L, 12L);
	}

	/**
	 * 验证 r(A).fairLock 三方死锁防护（selectDirty 路径）：
	 * nodeB 事务 2 持 B 在事务内调 selectDirty(A) 遇 T3 占 fairLock 竞争时，同样须先放 B 再等待破环。
	 */
	@Test
	public void testRedoHoldLockSelectDirtyFairLockContentionThreePartyDoesNotDeadlock() throws Exception {
		runFairLockContentionThreeParty(true, 15L, 16L);
	}

	private void runFairLockContentionThreeParty(boolean useSelectDirty, long keyA, long keyB) throws Exception {
		try (var d = new Scenario()) {
			d.nodeA.writeKey(keyA, 10);
			d.nodeB.writeKey(keyB, 20);

			var t1Round = new AtomicInteger();
			var t2Round = new AtomicInteger();
			var t1Round1Loaded = d.latch(1);
			var t2Round1Loaded = d.latch(1);
			var t1ConflictDone = d.latch(1);
			var t2ConflictDone = d.latch(1);
			var t1InRound2 = d.latch(1);
			var t2InRound2 = d.latch(1);
			var t3HoldingFairLock = d.latch(1);
			var t2ReleasedBAfterContention = new AtomicBoolean(false);

			Future<Long> f1 = d.submit(d.nodeA.app.newProcedure(() -> {
				int r = t1Round.incrementAndGet();
				var a = d.nodeA.table.getOrAdd(keyA);
				if (r == 1) {
					t1Round1Loaded.countDown();
					if (!t1ConflictDone.await(10, TimeUnit.SECONDS))
						return Procedure.Exception;
					a.setInt_1(a.getInt_1() + 1);
					return Procedure.Success;
				}
				if (r == 2) {
					t1InRound2.countDown();
					if (!t3HoldingFairLock.await(10, TimeUnit.SECONDS))
						return Procedure.Exception;
				}
				var b = d.nodeA.table.getOrAdd(keyB);
				a.setInt_1(a.getInt_1() + 100);
				b.setInt_1(b.getInt_1() + 100);
				return Procedure.Success;
			}, "T1.ThreeParty", TransactionLevel.Serializable));

			Future<Long> f2 = d.submit(d.nodeB.app.newProcedure(() -> {
				int r = t2Round.incrementAndGet();
				var b = d.nodeB.table.getOrAdd(keyB);
				if (r == 1) {
					t2Round1Loaded.countDown();
					if (!t2ConflictDone.await(10, TimeUnit.SECONDS))
						return Procedure.Exception;
					b.setInt_1(b.getInt_1() + 1);
					return Procedure.Success;
				}
				if (r == 2) {
					t2InRound2.countDown();
					if (!t3HoldingFairLock.await(10, TimeUnit.SECONDS))
						return Procedure.Exception;
				}
				if (useSelectDirty) {
					d.nodeB.table.selectDirty(keyA);
					if (r == 2)
						t2ReleasedBAfterContention.set(!d.nodeB.lockey(keyB).isWriteLockHeld());
					b.setInt_1(b.getInt_1() + 1000);
				} else {
					var a = d.nodeB.table.getOrAdd(keyA);
					if (r == 2)
						t2ReleasedBAfterContention.set(!d.nodeB.lockey(keyB).isWriteLockHeld());
					a.setInt_1(a.getInt_1() + 1000);
					b.setInt_1(b.getInt_1() + 1000);
				}
				return Procedure.Success;
			}, useSelectDirty ? "T2.ThreePartySelectDirty" : "T2.ThreeParty", TransactionLevel.Serializable));

			Assertions.assertTrue(t1Round1Loaded.await(10, TimeUnit.SECONDS));
			Assertions.assertTrue(t2Round1Loaded.await(10, TimeUnit.SECONDS));
			d.nodeA.writeKey(keyA, 11);
			d.nodeB.writeKey(keyB, 21);
			t1ConflictDone.countDown();
			t2ConflictDone.countDown();

			Assertions.assertTrue(t1InRound2.await(10, TimeUnit.SECONDS));
			Assertions.assertTrue(t2InRound2.await(10, TimeUnit.SECONDS));

			// 启动 nodeB 事务 3：不持任何锁，调用 load(A)，持 r(A).fairLock 阻塞在 Acquire(A)（等 nodeA T1）
			Future<Long> f3 = d.submit(d.nodeB.app.newProcedure(() -> {
				d.nodeB.table.get(keyA);
				return Procedure.Success;
			}, "T3.HoldFairLockA", TransactionLevel.Serializable));

			// 等待 T3 已在 nodeB 缓存创建 keyA 记录并持住 r(A).fairLock
			// T3 的 Acquire(A) 会让服务端请求 nodeA 降级 A，确认降级在 T1 的写锁后排队。
			var field = Lockey.class.getDeclaredField("rwLock");
			field.setAccessible(true);
			var lock = (ReentrantReadWriteLock)field.get(d.nodeA.lockey(keyA));
			long waitDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
			while (System.nanoTime() < waitDeadline) {
				var rA = d.nodeB.cache().get(keyA);
				if (rA != null && rA.isLocked() && lock.hasQueuedThreads())
					break;
				Assertions.assertFalse(f3.isDone(), "T3 finished before the reduce request queued");
				java.util.concurrent.locks.LockSupport.parkNanos(500_000);
			}
			Assertions.assertTrue(lock.hasQueuedThreads(), "nodeA did not queue the reduce request for A");
			var rAOnB = d.nodeB.cache().get(keyA);
			Assertions.assertNotNull(rAOnB, "T3 应在 nodeB 缓存创建 keyA 记录");
			Assertions.assertTrue(rAOnB.isLocked(), "T3 应正持有 r(A).fairLock 等待 Acquire(A)");

			long start = System.nanoTime();
			t3HoldingFairLock.countDown();

			Assertions.assertEquals(Procedure.Success, (long)f1.get(10, TimeUnit.SECONDS));
			Assertions.assertEquals(Procedure.Success, (long)f2.get(10, TimeUnit.SECONDS));
			Assertions.assertEquals(Procedure.Success, (long)f3.get(10, TimeUnit.SECONDS));
			long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);

			Assertions.assertTrue(t2ReleasedBAfterContention.get(), "T2 遇 r(A).fairLock 竞争前应已释放大于 A 的 keyB 锁");
			Assertions.assertTrue(elapsedMs < 8_000, "三方场景不应超时卡死，实际耗时=" + elapsedMs + "ms");
			Assertions.assertEquals(useSelectDirty ? 11 + 100 : 11 + 100 + 1000, d.nodeA.readKey(keyA));
			Assertions.assertEquals(21 + 100 + 1000, d.nodeB.readKey(keyB));
		}
	}

	/**
	 * 验证 lockAndCheck 中 c == 0 路径提升 StateShare -> StateModify 前释放 > 当前键的后缀锁：
	 * nodeB 事务 2 上轮因 keyA StateRemoved 保留了 holdLocks=[A(W), B(W)]，本轮命中他线程加载的 A(StateShare)
	 * 与本地 B(StateModify) 后进入 lockAndCheck 升级 A；同时 nodeA 事务 1 持 A(R) 正在 Acquire(B)。
	 */
	@Test
	public void testLockAndCheckStateShareUpgradeReleasesGreaterHoldLocks() throws Exception {
		try (var d = new Scenario()) {
			final long keyA = 21L;
			final long keyB = 22L;
			d.nodeA.writeKey(keyA, 10);
			// nodeB 读一次 keyA，使双方同时持有 keyA 的 StateShare
			Assertions.assertEquals(10, d.nodeB.readKey(keyA));
			d.nodeB.writeKey(keyB, 20);

			var t1Round = new AtomicInteger();
			var t1Round1Loaded = d.latch(1);
			var t1ConflictDone = d.latch(1);
			var t1ReadyInRound2 = d.latch(1);

			var t2Round = new AtomicInteger();
			var t2Round1Loaded = d.latch(1);
			var t2EvictedA = d.latch(1);
			var t2InRound2BeforeLoad = d.latch(1);
			var t2HelperLoadedShare = d.latch(1);
			var bothProceed = d.latch(1);

			// nodeB 事务 2：第 1 轮写 A(Share) 与 B(Modify) 后，A 在进入 lockAndCheck 前被驱逐为 StateRemoved 触发 Redo，
			// 从而保留 holdLocks=[A(W), B(W)] 进入第 2 轮
			Future<Long> f2 = d.submit(d.nodeB.app.newProcedure(() -> {
				int r = t2Round.incrementAndGet();
				if (r == 1) {
					var a = d.nodeB.table.getOrAdd(keyA);
					var b = d.nodeB.table.getOrAdd(keyB);
					// 先写日志（此时 r1(A) 仍为 StateShare，通过 verifyRecordForWrite），再等待驱逐后进入 lockAndCheck
					a.setInt_1(a.getInt_1() + 1);
					b.setInt_1(b.getInt_1() + 1);
					t2Round1Loaded.countDown();
					if (!t2EvictedA.await(10, TimeUnit.SECONDS))
						return Procedure.Exception;
					return Procedure.Success;
				}
				if (r == 2) {
					Assertions.assertTrue(d.nodeB.lockey(keyA).isWriteLockHeld(), "T2 第 2 轮入口应持 keyA 写锁");
					Assertions.assertTrue(d.nodeB.lockey(keyB).isWriteLockHeld(), "T2 第 2 轮入口应持 keyB 写锁");
					t2InRound2BeforeLoad.countDown();
					if (!t2HelperLoadedShare.await(10, TimeUnit.SECONDS))
						return Procedure.Exception;
					if (!bothProceed.await(10, TimeUnit.SECONDS))
						return Procedure.Exception;
				}
				// 命中缓存中他线程已加载的 A(StateShare) 与 B(StateModify)，load 阶段不发 Acquire，
				// 到 lockAndCheck c == 0 时才需将 A 从 StateShare 升级为 StateModify
				var a = d.nodeB.table.getOrAdd(keyA);
				var b = d.nodeB.table.getOrAdd(keyB);
				a.setInt_1(a.getInt_1() + 100);
				b.setInt_1(b.getInt_1() + 100);
				return Procedure.Success;
			}, "T2.UpgradeAWhileHoldingB", TransactionLevel.Serializable));

			Assertions.assertTrue(t2Round1Loaded.await(10, TimeUnit.SECONDS));
			// 将 nodeB 上干净的 r1(keyA) 标记驱逐（模拟 TableCache 驱逐窗口）
			var r1A = Objects.requireNonNull(d.nodeB.cache().get(keyA));
			r1A.enterFairLock();
			try {
				d.nodeB.cache().remove(keyA, r1A);
			} finally {
				r1A.exitFairLock();
			}
			t2EvictedA.countDown();
			Assertions.assertTrue(t2InRound2BeforeLoad.await(10, TimeUnit.SECONDS));

			// nodeB 另一线程用 AllowDirtyWhenAllRead 将 keyA 装回缓存（StateShare）且不与 T2 的 keyA 写锁冲突，
			// 使 T2 第 2 轮 load(A) 走缓存命中路径，直到 lockAndCheck c == 0 才发 Acquire(StateModify)
			Assertions.assertEquals(Procedure.Success, d.nodeB.app.newProcedure(() -> {
				var v = d.nodeB.table.get(keyA);
				Assertions.assertNotNull(v);
				Assertions.assertEquals(10, v.getInt_1());
				return Procedure.Success;
			}, "HelperLoadShareA", TransactionLevel.AllowDirtyWhenAllRead).call());
			var r2A = Objects.requireNonNull(d.nodeB.cache().get(keyA));
			Assertions.assertEquals(GlobalCoordinatorConst.StateShare, r2A.getState());
			t2HelperLoadedShare.countDown();

			// nodeA 事务 1：第 1 轮在本地另一键触发 Redo 使其保留 A(R) 进入第 2 轮，第 2 轮 Acquire(B)
			final long keyAHelper = 20L; // < keyA
			d.nodeA.writeKey(keyAHelper, 1);
			Future<Long> f1 = d.submit(d.nodeA.app.newProcedure(() -> {
				int r = t1Round.incrementAndGet();
				var h = d.nodeA.table.getOrAdd(keyAHelper);
				var a = d.nodeA.table.get(keyA);
				Assertions.assertNotNull(a);
				if (r == 1) {
					t1Round1Loaded.countDown();
					if (!t1ConflictDone.await(10, TimeUnit.SECONDS))
						return Procedure.Exception;
					h.setInt_1(h.getInt_1() + 1);
					return Procedure.Success;
				}
				if (r == 2) {
					t1ReadyInRound2.countDown();
					if (!bothProceed.await(10, TimeUnit.SECONDS))
						return Procedure.Exception;
				}
				// T1 此时持 [keyAHelper(W), keyA(R)]，读取 keyB(> keyA) 触发 Acquire(B) -> Reduce(B) on nodeB
				var b = d.nodeA.table.get(keyB);
				Assertions.assertNotNull(b);
				h.setInt_1(h.getInt_1() + 10);
				return Procedure.Success;
			}, "T1.HoldARead.LoadB", TransactionLevel.Serializable));

			Assertions.assertTrue(t1Round1Loaded.await(10, TimeUnit.SECONDS));
			d.nodeA.writeKey(keyAHelper, 2);
			t1ConflictDone.countDown();
			Assertions.assertTrue(t1ReadyInRound2.await(10, TimeUnit.SECONDS));

			long start = System.nanoTime();
			bothProceed.countDown();

			Assertions.assertEquals(Procedure.Success, (long)f1.get(10, TimeUnit.SECONDS));
			Assertions.assertEquals(Procedure.Success, (long)f2.get(10, TimeUnit.SECONDS));
			long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);

			Assertions.assertTrue(elapsedMs < 8_000, "lockAndCheck 升级路径不应死锁，实际耗时=" + elapsedMs + "ms");
			Assertions.assertEquals(110, d.nodeA.readKey(keyA));
			Assertions.assertEquals(120, d.nodeB.readKey(keyB));
		}
	}

	/**
	 * 回归验证：不破坏既有 Redo 保锁收益——
	 * 1. 持 B(2) 时 load(A=1) 若命中本地有效缓存，不应释放 B；
	 * 2. 持 B(2) 时 load(C=3 > B) 发起升序 Acquire，不应释放 B。
	 */
	@Test
	public void testRedoHoldLockPreservedOnCacheHitAndAscendingAcquire() throws Exception {
		try (var d = new Scenario()) {
			final long keyA = 31L;
			final long keyB = 32L;
			final long keyC = 33L;
			d.nodeA.writeKey(keyA, 1);
			d.nodeA.writeKey(keyB, 2);
			d.nodeB.writeKey(keyC, 3);

			var round = new AtomicInteger();
			var round1Loaded = d.latch(1);
			var conflictDone = d.latch(1);
			var keptBAfterCacheHitA = new AtomicBoolean(false);
			var keptBAfterAscendingAcquireC = new AtomicBoolean(false);

			Future<Long> f = d.submit(d.nodeA.app.newProcedure(() -> {
				int r = round.incrementAndGet();
				var b = d.nodeA.table.getOrAdd(keyB);
				if (r == 1) {
					round1Loaded.countDown();
					if (!conflictDone.await(10, TimeUnit.SECONDS))
						return Procedure.Exception;
					b.setInt_1(b.getInt_1() + 1);
					return Procedure.Success;
				}
				Assertions.assertTrue(d.nodeA.lockey(keyB).isWriteLockHeld(), "第 2 轮入口应持 keyB 写锁");
				// A < B 但本地已缓存 StateModify，命中快路径不应释放 B
				var a = d.nodeA.table.get(keyA);
				Assertions.assertNotNull(a);
				keptBAfterCacheHitA.set(d.nodeA.lockey(keyB).isWriteLockHeld());
				// C > B 需要跨进程 Acquire(C)，属升序获取不应释放 B
				var c = d.nodeA.table.get(keyC);
				Assertions.assertNotNull(c);
				keptBAfterAscendingAcquireC.set(d.nodeA.lockey(keyB).isWriteLockHeld());
				b.setInt_1(b.getInt_1() + c.getInt_1());
				return Procedure.Success;
			}, "PreserveHoldLockFastPath", TransactionLevel.Serializable));

			Assertions.assertTrue(round1Loaded.await(10, TimeUnit.SECONDS));
			d.nodeA.writeKey(keyB, 10);
			conflictDone.countDown();

			Assertions.assertEquals(Procedure.Success, (long)f.get(10, TimeUnit.SECONDS));
			Assertions.assertTrue(keptBAfterCacheHitA.get(), "缓存命中较小键不应释放既有较大键锁");
			Assertions.assertTrue(keptBAfterAscendingAcquireC.get(), "升序 Acquire 较大键不应释放既有较小键锁");
			Assertions.assertEquals(13, d.nodeA.readKey(keyB));
		}
	}
}
