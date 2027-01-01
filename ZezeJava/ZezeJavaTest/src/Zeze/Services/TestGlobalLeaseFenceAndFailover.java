package Zeze.Services;

import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.net.InetAddress;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import Zeze.Application;
import Zeze.Config;
import Zeze.Net.TcpSocket;
import Zeze.Transaction.CheckpointMode;
import Zeze.Transaction.Database;
import Zeze.Transaction.DatabaseMemory;
import Zeze.Transaction.GlobalAgent;
import Zeze.Transaction.LeaseFence;
import Zeze.Transaction.Procedure;
import Zeze.Transaction.Storage;
import Zeze.Transaction.TableX;
import Zeze.Transaction.TransactionLevel;
import Zeze.Util.BootClock;
import Zeze.Util.LongConcurrentHashMap;
import Zeze.Util.Task;
import demo.Module1.BValue;
import demo.Module1.tflush;
import harness.Fast;
import harness.FastServerIds;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.parallel.ResourceAccessMode;
import org.junit.jupiter.api.parallel.ResourceLock;

/**
 * 范式 D（global-direct）端到端对抗与契约测试：
 * <ol>
 *     <li>数据库栅栏契约（懒激活、严格单调 seq、先吊销后激活墓碑保护、GC）；</li>
 *     <li>僵尸 Checkpoint 滞留写盘被 D-Direct _ZezeLeaseFence_ 确定性阻断并触发 halt，不覆盖新主数据；</li>
 *     <li>单库 commitEntered 后不确定异常在同槽位原位 seq+1 重试自愈，且迟到旧 seq 被拒绝；</li>
 *     <li>跨多库 commitEntered 后提交失败立即 TAINTED_HALT，不重放已提交库；</li>
 *     <li>读租约过期后 5 处读旁路（load/AllowDirtyWhenAllRead/selectCopy/selectDirty/walk/walkMemory/finalRollback）全部熔断；</li>
 *     <li>热备 GlobalCoordinator 切主 Modify-Only RECLAIM：保留健康 GS 的 Modify 锁、O(1) shareGen 失效旧 Share、超时自动 D-Direct 吊销失联 GS；</li>
 *     <li>GlobalCoordinator 分片拓扑变更（3->2 缩容）自动吊销孤立分片活跃租约且全局 epoch 严格单调；</li>
 *     <li>同步版 GlobalCoordinatorServer 范式 D 完整对等能力；</li>
 *     <li>多 GS 模式显式拒绝 TiKV Raw（distTxn=false）。</li>
 * </ol>
 */
@Fast
@Timeout(90)
public class TestGlobalLeaseFenceAndFailover {
	private static final AtomicInteger nextId = new AtomicInteger(FastServerIds.TEST_GLOBAL_LEASE_FENCE_AND_FAILOVER);
	private static final AtomicInteger nextUrlSeq = new AtomicInteger(1);

	private static Field findField(Class<?> cls, String name) throws NoSuchFieldException {
		for (Class<?> cur = cls; cur != null; cur = cur.getSuperclass()) {
			try {
				Field f = cur.getDeclaredField(name);
				f.setAccessible(true);
				return f;
			} catch (NoSuchFieldException ignored) {
			}
		}
		throw new NoSuchFieldException(cls.getName() + "." + name);
	}

	private static Object readField(Object obj, String name) throws Exception {
		return Objects.requireNonNull(findField(obj.getClass(), name).get(obj));
	}

	private static void writeField(Object obj, String name, Object value) throws Exception {
		findField(obj.getClass(), name).set(obj, value);
	}

	private static int portOf(Object global) throws Exception {
		return Objects.requireNonNull(((TcpSocket)readField(global, "serverSocket")).getLocalInet()).getPort();
	}

	private static Config globalConfigWithMemoryDb(String dbUrl) {
		var cfg = new Config();
		var db = new Config.DatabaseConf();
		db.setDatabaseType(Config.DbType.Memory);
		db.setDatabaseUrl(dbUrl);
		cfg.getDatabaseConfMap().put("", db);
		return cfg;
	}

	private static final class Node implements AutoCloseable {
		final Application app;
		final tflush table = new tflush();
		final AtomicInteger haltExitCode = new AtomicInteger(0);

		Node(int serverId, int globalPort, String dbUrl) throws Exception {
			this(serverId, globalPort, dbUrl, CheckpointMode.Table);
		}

		Node(int serverId, int globalPort, String dbUrl, CheckpointMode mode) throws Exception {
			var conf = new Config();
			conf.setServerId(serverId);
			conf.setServiceManager("disable");
			conf.setDefaultTableConf(new Config.TableConf());
			conf.setCheckpointMode(mode);
			conf.setCheckpointPeriod(3_600_000);
			conf.setGlobalCoordinatorHostNameOrAddress("127.0.0.1");
			conf.setGlobalCoordinatorPort(globalPort);
			var db = new Config.DatabaseConf();
			db.setDatabaseType(Config.DbType.Memory);
			db.setDatabaseUrl(dbUrl);
			conf.getDatabaseConfMap().put("", db);
			app = new Application("GlobalLeaseFence" + serverId, conf);
			app.setHaltHandlerForTest(haltExitCode::set);
			app.addTable("", table);
			app.start();
		}

		GlobalAgent.Agent agent() {
			return ((GlobalAgent)Objects.requireNonNull(app.getGlobalAgent())).getAgents()[0];
		}

		void write(long key, int val) {
			Assertions.assertEquals(Procedure.Success, app.newProcedure(() -> {
				table.getOrAdd(key).setInt_1(val);
				return Procedure.Success;
			}, "Write." + key).call());
		}

		void delete(long key) {
			Assertions.assertEquals(Procedure.Success, app.newProcedure(() -> {
				table.remove(key);
				return Procedure.Success;
			}, "Delete." + key).call());
		}

		int read(long key) {
			var out = new AtomicInteger(-1);
			Assertions.assertEquals(Procedure.Success, app.newProcedure(() -> {
				var v = table.get(key);
				out.set(v != null ? v.getInt_1() : -1);
				return Procedure.Success;
			}, "Read." + key).call());
			return out.get();
		}

		int stored(long key) {
			BValue v = table.selectFromDatabase(key);
			return v != null ? v.getInt_1() : -1;
		}

		@Override
		public void close() throws Exception {
			try {
				app.stop();
			} catch (Application.LeaseHaltedError halted) {
				// 故障注入允许租约熔断；停机仍须完成，其他异常不得被掩盖。
				org.junit.jupiter.api.Assertions.assertTrue(app.isHalted());
				org.junit.jupiter.api.Assertions.assertEquals(Application.StartState.eStopped, app.getStartState());
				for (var error : halted.getSuppressed())
					org.junit.jupiter.api.Assertions.assertInstanceOf(Application.LeaseHaltedError.class, error);
			}
		}
	}

	@Test
	public void raftWarmupReadsOneControlSnapshotAndCachesOnlyRevocations() throws Exception {
		Task.tryInitThreadPool();
		String dep = "warmup-" + java.util.UUID.randomUUID();
		var conf = new Config.DatabaseConf();
		conf.setDatabaseType(Config.DbType.Memory);
		conf.setDatabaseUrl("lease_" + dep);
		var db = new DatabaseMemory(null, conf);
		try {
			var cp = new DatabaseLeaseControlPlane(db, List.of(db));
			var coord = GlobalLeaseCoordinator.openForRaft(null, cp, List.of(db), dep, 0, 1, 30000, 40000, 4);
			try {
				coord.onRaftLeaderReady(1);
				var epochs = new ArrayList<Long>();
				for (int i = 1; i <= 32; i++)
					epochs.add(coord.allocateEpochForRaft(1, i, 100L + i));
				long term = cp.getCurrentTerm(dep, 0);
				cp.markLeasesClosedCleanly(dep, 0, term, epochs.subList(1, 16));
				cp.markLeaseRevokedAndFence(dep, 0, term, epochs.get(16), 4, false);
				epochs.add(epochs.getLast() + 1); // 尚未分配的 epoch 不能误判为已吊销。
				var ops = db.requireDirectOperates();
				var reads = new AtomicInteger();
				writeField(db, "directOperates", Proxy.newProxyInstance(Database.Operates.class.getClassLoader(),
						new Class<?>[]{Database.Operates.class}, (proxy, method, args) -> {
							if (method.getName().equals("getDataWithVersion"))
								reads.incrementAndGet();
							return method.invoke(ops, args);
						}));
				coord.warmUpRaftRevocations(1, List.of());
				coord.warmUpRaftRevocations(2, epochs);
				Assertions.assertEquals(0, reads.get());
				coord.warmUpRaftRevocations(1, epochs);
				Assertions.assertEquals(1, reads.get());
				for (long ep : epochs)
					Assertions.assertEquals(cp.isEpochRevoked(dep, ep), coord.isEpochRevokedLocal(ep), "epoch=" + ep);
				long live = epochs.getFirst();
				cp.markLeaseClosedCleanly(dep, 0, term, live);
				Assertions.assertTrue(coord.isEpochRevoked(live), "预热后仍须实时查询未吊销的代次");
				coord.onRaftStepDown(1);
				reads.set(0);
				coord.warmUpRaftRevocations(1, epochs);
				Assertions.assertEquals(0, reads.get());
			} finally {
				coord.close();
			}
		} finally {
			db.close();
		}
	}

	@Test
	public void leaseWindowMustAllowIdleRenewal() {
		for (boolean raft : new boolean[]{false, true}) {
			String dep = "short-window-" + java.util.UUID.randomUUID();
			String url = "mem_" + dep;
			for (int lease : new int[]{1, 100, 499})
				Assertions.assertThrows(IllegalArgumentException.class, () -> openWindow(raft, url, dep, lease, 2000));
			var coord = openWindow(raft, url, dep, 500, 2000);
			try {
				Assertions.assertEquals(500, coord.getLeaseDurationMs());
			} finally {
				coord.close();
			}
		}
	}

	@Test
	public void leaseWindowMustFitDaemonKillTimeout() {
		int maxLease = Integer.MAX_VALUE - 3_000;
		Assertions.assertEquals(1000, AchillesHeelConfig.leaseKillTimeoutMs(500));
		Assertions.assertEquals(33_000, AchillesHeelConfig.leaseKillTimeoutMs(30_000));
		for (boolean raft : new boolean[]{false, true}) {
			String dep = "long-window-" + java.util.UUID.randomUUID();
			String url = "mem_" + dep;
			for (int lease : new int[]{maxLease + 1, 2_147_482_000}) {
				var failure = Assertions.assertThrows(IllegalArgumentException.class,
						() -> openWindow(raft, url, dep, lease, Integer.MAX_VALUE));
				Assertions.assertTrue(failure.getMessage().contains("Daemon kill timeout"));
			}
			var coord = openWindow(raft, url, dep, maxLease, Integer.MAX_VALUE);
			try {
				Assertions.assertEquals(Integer.MAX_VALUE, AchillesHeelConfig.leaseKillTimeoutMs(coord.getLeaseDurationMs()));
			} finally {
				coord.close();
			}
		}
	}

	@Test
	public void testLeaseWindowBoundBeforeAsyncAndRaftTakeover() {
		for (boolean raft : new boolean[]{false, true}) {
			String dep = "window-" + java.util.UUID.randomUUID();
			String url = "mem_" + dep;
			var original = openWindow(raft, url, dep, 3000, 4000);
			try {
				long epoch = raft ? original.allocateEpochForRaft(1, 123, 456)
						: original.allocateEpochAndRegister(123, 456);
				var cp = original.getControlPlane();
				long term = cp.getCurrentTerm(dep, 0);
				for (int[] window : new int[][]{{500, 700}, {3000, 3500}, {2000, 4000}}) {
					var ex = Assertions.assertThrows(IllegalStateException.class,
							() -> openWindow(raft, url, dep, window[0], window[1]));
					Assertions.assertTrue(ex.getMessage().contains("lease configuration mismatch"));
					Assertions.assertEquals(term, cp.getCurrentTerm(dep, 0));
					Assertions.assertEquals(epoch, cp.listShardActiveLeases(dep, 0).get(0).permissionEpoch());
				}
				var replacement = openWindow(raft, url, dep, 3000, 4000);
				try {
					if (raft)
						Assertions.assertTrue(replacement.allocateEpochForRaft(2, 124, 457) > epoch);
					else
						Assertions.assertTrue(replacement.isReclaiming());
					Assertions.assertTrue(cp.getCurrentTerm(dep, 0) > term);
				} finally {
					replacement.close();
				}
			} finally {
				original.close();
			}
		}
	}

	private static GlobalLeaseCoordinator openWindow(boolean raft, String url, String dep, int lease, int reclaim) {
		var cfg = globalConfigWithMemoryDb(url);
		return raft ? GlobalLeaseCoordinator.openForRaft(cfg, null, null, dep, 0, 1, lease, reclaim, 4)
				: GlobalLeaseCoordinator.open(cfg, null, null, dep, 0, 1, "", lease, reclaim, 4);
	}

	@Test
	public void testDatabaseFenceContractAndRevokeBeforeActivate() throws Exception {
		var dbConf = new Config.DatabaseConf();
		dbConf.setDatabaseType(Config.DbType.Memory);
		dbConf.setDatabaseUrl("lease_fence_contract_" + nextUrlSeq.getAndIncrement());
		var db = new DatabaseMemory(null, dbConf);
		try {
			Assertions.assertTrue(db.supportsLeaseFence());
			db.ensureLeaseFenceTable();

			// 正常激活与严格单调 seq
			db.activateFenceSlot("dep1", 10L, 0);
			db.activateFenceSlot("dep1", 10L, 0); // 幂等
			try (var tx = db.beginTransaction()) {
				db.checkAndAdvanceFence(tx, "dep1", 10L, 0, 1L);
				tx.commit();
			}
			// 重复旧 seq 拒绝
			try (var tx = db.beginTransaction()) {
				Assertions.assertThrows(LeaseFence.FenceRejectedException.class, () -> {
					db.checkAndAdvanceFence(tx, "dep1", 10L, 0, 1L);
					tx.commit();
				});
				tx.rollback();
			}
			// 推进到 seq=2 成功，迟到 seq=1 被拒
			try (var tx = db.beginTransaction()) {
				db.checkAndAdvanceFence(tx, "dep1", 10L, 0, 2L);
				tx.commit();
			}
			try (var tx = db.beginTransaction()) {
				Assertions.assertThrows(LeaseFence.FenceRejectedException.class, () -> {
					db.checkAndAdvanceFence(tx, "dep1", 10L, 0, 1L);
					tx.commit();
				});
				tx.rollback();
			}

			// 关键对抗：先吊销（写入全槽位 REVOKED 墓碑），再懒激活 -> 墓碑必须不被覆盖且拒绝写入！
			db.revokeFenceEpoch("dep1", 20L, 8);
			db.activateFenceSlot("dep1", 20L, 3);
			try (var tx = db.beginTransaction()) {
				Assertions.assertThrows(LeaseFence.FenceRejectedException.class, () -> {
					db.checkAndAdvanceFence(tx, "dep1", 20L, 3, 1L);
					tx.commit();
				});
				tx.rollback();
			}

			// 吊销活跃 epoch 后立即拒绝后续写入
			db.revokeFenceEpoch("dep1", 10L, 8);
			try (var tx = db.beginTransaction()) {
				Assertions.assertThrows(LeaseFence.FenceRejectedException.class, () -> {
					db.checkAndAdvanceFence(tx, "dep1", 10L, 0, 3L);
					tx.commit();
				});
				tx.rollback();
			}

			db.gcRevokedFences("dep1", 15L);
			// epoch 20 仍高于 watermark，保持墓碑拒绝
			try (var tx = db.beginTransaction()) {
				Assertions.assertThrows(LeaseFence.FenceRejectedException.class, () -> {
					db.checkAndAdvanceFence(tx, "dep1", 20L, 3, 1L);
					tx.commit();
				});
				tx.rollback();
			}
			// epoch 10 < floor(15)：即使墓碑已被 GC 物理清理，单调 floor_epoch 哨兵也必须永久拒绝延迟 activateFenceSlot！
			Assertions.assertThrows(LeaseFence.FenceRejectedException.class,
					() -> db.activateFenceSlot("dep1", 10L, 0));
			try (var tx = db.beginTransaction()) {
				Assertions.assertThrows(LeaseFence.FenceRejectedException.class, () -> {
					db.checkAndAdvanceFence(tx, "dep1", 10L, 0, 1L);
					tx.commit();
				});
				tx.rollback();
			}
		} finally {
			db.close();
		}
	}

	@Test
	public void testZombieCheckpointBlockedByDirectDbFence() throws Exception {
		Task.tryInitThreadPool();
		int baseId = nextId.getAndAdd(2);
		String dbUrl = "lease_fence_zombie_" + baseId;
		var global = new GlobalCoordinatorServer();
		global.setShardMeta("dep-zombie-" + baseId, 0, 1, "127.0.0.1");
		global.start(InetAddress.getLoopbackAddress(), 0, globalConfigWithMemoryDb(dbUrl));
		try (var a = new Node(baseId, portOf(global), dbUrl);
			 var b = new Node(baseId + 1, portOf(global), dbUrl)) {
			// A 写入脏数据但未 flush（包括先吊销后首次激活槽位的场景！）
			a.write(1L, 100);
			a.write(2L, 101);
			Assertions.assertEquals(-1, a.stored(1L));

			// 模拟 A 挂起超过 GlobalCoordinator 租约期限：先停 A 的守护线程，推进 GlobalCoordinator 侧单调活跃时间并触发真实守护巡检
			Objects.requireNonNull(a.app.getAchillesHeelDaemon()).stopAndJoin();
			var sessions = (LongConcurrentHashMap<?>)readField(global, "sessions");
			var holderA = Objects.requireNonNull(sessions.get(baseId));
			writeField(holderA, "activeBootNanos", BootClock.bootTimeNanos() - TimeUnit.SECONDS.toNanos(120));
			var daemonMethod = GlobalCoordinatorServer.class.getDeclaredMethod("achillesHeelDaemon");
			daemonMethod.setAccessible(true);
			daemonMethod.invoke(global);

			// 等待异步 D-Direct 吊销与 O(1) 逻辑释放完成
			long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
			while (sessions.get(baseId) != null && System.nanoTime() < deadline)
				Thread.sleep(10);
			while (!"REVOKED".equals(readField(holderA, "leaseState").toString()) && System.nanoTime() < deadline)
				Thread.sleep(10);
			Assertions.assertEquals("REVOKED", readField(holderA, "leaseState").toString(),
					"GlobalCoordinator must logically release expired A keys after D-Direct revoke");

			// B 安全接管并写入新值且落库（同时覆盖 update 与 delete 场景）
			b.write(1L, 200);
			b.write(2L, 201);
			b.app.checkpointRun();
			Assertions.assertEquals(200, b.stored(1L));
			Assertions.assertEquals(201, b.stored(2L));

			// A 苏醒后尝试执行僵尸 Checkpoint：即便 A 本地租约检查尚未触发，DB 栅栏也必须硬阻断并 halt！
			Assertions.assertThrows(Application.LeaseHaltedError.class, () -> a.app.checkpointRun());
			Assertions.assertTrue(a.app.isHalted(), "Zombie GS A must halt on DB fence rejection");
			Assertions.assertEquals(200, b.stored(1L), "B's committed value must NOT be overwritten by zombie A");
			Assertions.assertEquals(201, b.stored(2L), "B's committed value must NOT be overwritten by zombie A");
		} finally {
			global.stop();
		}
	}

	@Test
	public void testSingleDbUncertainCommitRetriesInPlaceWithNextSeq() throws Exception {
		Task.tryInitThreadPool();
		int baseId = nextId.getAndAdd(1);
		String dbUrl = "lease_fence_retry_" + baseId;
		var global = new GlobalCoordinatorServer();
		global.setShardMeta("dep-retry-" + baseId, 0, 1, "127.0.0.1");
		global.start(InetAddress.getLoopbackAddress(), 0, globalConfigWithMemoryDb(dbUrl));
		try (var a = new Node(baseId, portOf(global), dbUrl)) {
			// 先刷清启动期内内置表（如 Takeover）的脏集，确保后续测试批次严格只涉及单一业务库。
			a.app.checkpointRun();
			// 给 A 的后端 DB 注入一次单库 commit 阶段的不确定异常
			var origStorage = Objects.requireNonNull(a.table.internalGetStorageForTestOnly("IKnownWhatIAmDoing"));
			var origDbTable = origStorage.getDatabaseTable();
			var origDb = origDbTable.getDatabase();
			var commitAttempts = new AtomicInteger();
			var observedSeqs = new ArrayList<Long>();
			var observedSlots = new ArrayList<Integer>();

			class FlakyCommitDb extends Database {
				FlakyCommitDb() {
					super(a.app, origDb.getConf());
				}

				@Override
				public boolean supportsLeaseFence() {
					return origDb.supportsLeaseFence();
				}

				@Override
				public void activateFenceSlot(String deploymentId, long permissionEpoch, int slotId) {
					origDb.activateFenceSlot(deploymentId, permissionEpoch, slotId);
				}

				@Override
				public void checkAndAdvanceFence(Database.Transaction tx, String deploymentId,
												 long permissionEpoch, int slotId, long nextSeq) {
					observedSlots.add(slotId);
					observedSeqs.add(nextSeq);
					origDb.checkAndAdvanceFence(((WrapTx)tx).inner, deploymentId, permissionEpoch, slotId, nextSeq);
				}

				final class WrapTx implements Database.Transaction {
					final Database.Transaction inner = origDb.beginTransaction();

					@Override
					public void commit() {
						if (commitAttempts.incrementAndGet() == 1) {
							inner.rollback(); // 模拟网络断链/提交结果不确定
							throw new RuntimeException("simulated uncertain commit timeout");
						}
						inner.commit();
					}

					@Override
					public void rollback() {
						inner.rollback();
					}

					@Override
					public void close() throws Exception {
						inner.close();
					}
				}

				@Override
				public Database.Transaction beginTransaction() {
					return new WrapTx();
				}

				@Override
				public Database.Table openTable(String name, int id) {
					return (Database.Table)Proxy.newProxyInstance(Database.Table.class.getClassLoader(),
							new Class<?>[]{Database.Table.class}, (proxy, method, args) -> {
								if (method.getName().equals("getDatabase"))
									return this;
								if (args != null && args.length > 0 && args[0] instanceof WrapTx wt)
									args[0] = wt.inner;
								try {
									return method.invoke(origDbTable, args);
								} catch (InvocationTargetException e) {
									throw e.getCause();
								}
							});
				}
			}

			var flakyDb = new FlakyCommitDb();
			var dbField = Zeze.Transaction.Table.class.getDeclaredField("database");
			dbField.setAccessible(true);
			dbField.set(a.table, flakyDb);
			var storageField = TableX.class.getDeclaredField("storage");
			storageField.setAccessible(true);
			storageField.set(a.table, new Storage<>(a.table, flakyDb, a.table.getName()));

			a.write(7L, 777);
			a.app.checkpointRun();

			Assertions.assertFalse(a.app.isHalted(), "Single-DB uncertain commit must recover via seq+1 retry without halting");
			Assertions.assertEquals(2, commitAttempts.get(), "Must have retried commit once");
			Assertions.assertEquals(2, observedSlots.size());
			Assertions.assertEquals(observedSlots.get(0), observedSlots.get(1),
					"Retry must stay on the exact same exclusive slotId");
			Assertions.assertEquals(2, observedSeqs.size());
			Assertions.assertEquals(observedSeqs.get(0) + 1L, observedSeqs.get(1),
					"Retry must strictly advance seq by +1 on the same slot");
			Assertions.assertEquals(777, a.stored(7L), "Dirty value must be persisted after in-place retry");

			// 模拟迟到旧包（第一次提交用的 seq）在重试成功后到达：必须被数据库栅栏拒绝
			long staleSeq = observedSeqs.get(0);
			int slotId = observedSlots.get(0);
			try (var tx = origDb.beginTransaction()) {
				Assertions.assertThrows(LeaseFence.FenceRejectedException.class, () -> {
					origDb.checkAndAdvanceFence(tx, a.agent().getDeploymentId(),
							a.agent().getPermissionEpoch(), slotId, staleSeq);
					tx.commit();
				});
				tx.rollback();
			}
		} finally {
			global.stop();
		}
	}

	@Test
	public void testMultiDbUncertainCommitHaltsWithoutReplay() throws Exception {
		Task.tryInitThreadPool();
		int baseId = nextId.getAndAdd(1);
		String dbUrl1 = "lease_fence_multidb1_" + baseId;
		String dbUrl2 = "lease_fence_multidb2_" + baseId;
		var globalCfg = globalConfigWithMemoryDb(dbUrl1);
		var dbConf2 = new Config.DatabaseConf();
		dbConf2.setName("db2");
		dbConf2.setDatabaseType(Config.DbType.Memory);
		dbConf2.setDatabaseUrl(dbUrl2);
		globalCfg.getDatabaseConfMap().put("db2", dbConf2);

		var global = new GlobalCoordinatorServer();
		global.setShardMeta("dep-multidb-" + baseId, 0, 1, "127.0.0.1");
		global.start(InetAddress.getLoopbackAddress(), 0, globalCfg);

		var conf = new Config();
		conf.setServerId(baseId);
		conf.setServiceManager("disable");
		conf.setDefaultTableConf(new Config.TableConf());
		conf.setCheckpointMode(CheckpointMode.Table);
		conf.setCheckpointPeriod(3_600_000);
		conf.setGlobalCoordinatorHostNameOrAddress("127.0.0.1");
		conf.setGlobalCoordinatorPort(portOf(global));
		var cdb1 = new Config.DatabaseConf();
		cdb1.setDatabaseType(Config.DbType.Memory);
		cdb1.setDatabaseUrl(dbUrl1);
		conf.getDatabaseConfMap().put("", cdb1);
		var cdb2 = new Config.DatabaseConf();
		cdb2.setName("db2");
		cdb2.setDatabaseType(Config.DbType.Memory);
		cdb2.setDatabaseUrl(dbUrl2);
		conf.getDatabaseConfMap().put("db2", cdb2);

		var app = new Application("GlobalMultiDb" + baseId, conf);
		var haltCode = new AtomicInteger();
		app.setHaltHandlerForTest(haltCode::set);
		var t1 = new tflush();
		var t2 = new demo.Module1.tflush("second_db");
		app.addTable("", t1);
		app.addTable("db2", t2);
		app.start();
		try {
			// 给 t2 所在的 db2 注入 commit 失败，验证 db1 提交后 db2 失败直接 TAINTED_HALT 不重放
			var origDbTable2 = Objects.requireNonNull(t2.internalGetStorageForTestOnly("IKnownWhatIAmDoing")).getDatabaseTable();
			var origDb2 = origDbTable2.getDatabase();
			var db2CommitCalls = new AtomicInteger();
			class FailingDb2 extends Database {
				FailingDb2() {
					super(app, origDb2.getConf());
				}

				@Override
				public boolean supportsLeaseFence() {
					return origDb2.supportsLeaseFence();
				}

				@Override
				public void activateFenceSlot(String dep, long ep, int slot) {
					origDb2.activateFenceSlot(dep, ep, slot);
				}

				@Override
				public void checkAndAdvanceFence(Database.Transaction tx, String dep, long ep, int slot, long seq) {
					origDb2.checkAndAdvanceFence(((WrapTx)tx).inner, dep, ep, slot, seq);
				}

				final class WrapTx implements Database.Transaction {
					final Database.Transaction inner = origDb2.beginTransaction();

					@Override
					public void commit() {
						db2CommitCalls.incrementAndGet();
						inner.rollback();
						throw new RuntimeException("simulated db2 commit crash");
					}

					@Override
					public void rollback() {
						inner.rollback();
					}

					@Override
					public void close() throws Exception {
						inner.close();
					}
				}

				@Override
				public Database.Transaction beginTransaction() {
					return new WrapTx();
				}

				@Override
				public Database.Table openTable(String name, int id) {
					return (Database.Table)Proxy.newProxyInstance(Database.Table.class.getClassLoader(),
							new Class<?>[]{Database.Table.class}, (proxy, method, args) -> {
								if (method.getName().equals("getDatabase"))
									return this;
								if (args != null && args.length > 0 && args[0] instanceof WrapTx wt)
									args[0] = wt.inner;
								try {
									return method.invoke(origDbTable2, args);
								} catch (InvocationTargetException e) {
									throw e.getCause();
								}
							});
				}
			}

			var failDb2 = new FailingDb2();
			var dbField2 = Zeze.Transaction.Table.class.getDeclaredField("database");
			dbField2.setAccessible(true);
			dbField2.set(t2, failDb2);
			var storageField = TableX.class.getDeclaredField("storage");
			storageField.setAccessible(true);
			storageField.set(t2, new Storage<>(t2, failDb2, t2.getName()));

			Assertions.assertEquals(Procedure.Success, app.newProcedure(() -> {
				t1.getOrAdd(1L).setInt_1(10);
				t2.getOrAdd(1L).setInt_1(20);
				return Procedure.Success;
			}, "MultiDbWrite").call());

			Assertions.assertThrows(Application.LeaseHaltedError.class, app::checkpointRun);
			Assertions.assertTrue(app.isHalted(), "Multi-DB partial commit failure must immediately TAINTED_HALT");
			Assertions.assertEquals(1, db2CommitCalls.get(), "Multi-DB uncertain commit must NOT retry/replay");
		} finally {
			try {
				Assertions.assertThrows(Application.LeaseHaltedError.class, app::stop);
			} finally {
				global.stop();
			}
		}
	}

	@Test
	public void testReadLeaseExpiryHaltsAllReadBypassesAndRollback() throws Exception {
		Task.tryInitThreadPool();
		int baseId = nextId.getAndAdd(1);
		String dbUrl = "lease_fence_bypasses_" + baseId;
		var global = new GlobalCoordinatorServer();
		global.setShardMeta("dep-bypass-" + baseId, 0, 1, "127.0.0.1");
		global.start(InetAddress.getLoopbackAddress(), 0, globalConfigWithMemoryDb(dbUrl));
		try (var a = new Node(baseId, portOf(global), dbUrl)) {
			// 先预热缓存：key=1 有值，key=2 为负缓存（MISSING_VALUE）
			a.write(1L, 42);
			a.app.checkpointRun();
			Assertions.assertEquals(-1, a.read(2L));

			// 停掉守护避免自动续期，人为将本 Node 租约截止线拨到过去（不污染全局 BootClock，类级并行安全）
			Objects.requireNonNull(a.app.getAchillesHeelDaemon()).stopAndJoin();
			var ga = (GlobalAgent)Objects.requireNonNull(a.app.getGlobalAgent());
			var agent = a.agent();
			long expiredDeadline = BootClock.bootTimeNanos() - TimeUnit.SECONDS.toNanos(1);
			writeField(agent, "leaseDeadlineBootNanos", expiredDeadline);
			writeField(readField(ga, "leaseGuard"), "minLeaseDeadlineBootNanos", expiredDeadline);

			// 1. 普通事务 load（含缓存命中 & 负缓存）
			Assertions.assertThrows(Application.LeaseHaltedError.class, () -> a.read(1L));
			Assertions.assertTrue(a.app.isHalted());
			// 重置 halt 状态继续逐项验证其余 5 处旁路均独立拦截
			resetHaltAndExpire(a, ga, agent, expiredDeadline);
			Assertions.assertThrows(Application.LeaseHaltedError.class, () -> a.read(2L));

			// 2. AllowDirtyWhenAllRead
			resetHaltAndExpire(a, ga, agent, expiredDeadline);
			Assertions.assertThrows(Application.LeaseHaltedError.class, () -> a.app.newProcedure(() -> {
				a.table.get(1L);
				return Procedure.Success;
			}, "AllowDirtyRead", TransactionLevel.AllowDirtyWhenAllRead).call());

			// 3. selectCopy
			resetHaltAndExpire(a, ga, agent, expiredDeadline);
			Assertions.assertThrows(Application.LeaseHaltedError.class, () -> a.table.selectCopy(1L));

			// 4. selectDirty
			resetHaltAndExpire(a, ga, agent, expiredDeadline);
			Assertions.assertThrows(Application.LeaseHaltedError.class, () -> a.table.selectDirty(1L));

			// 5. walkMemory & Storage.walk
			resetHaltAndExpire(a, ga, agent, expiredDeadline);
			Assertions.assertThrows(Application.LeaseHaltedError.class, () -> a.table.walkMemory((k, v) -> true));

			resetHaltAndExpire(a, ga, agent, expiredDeadline);
			Assertions.assertThrows(Application.LeaseHaltedError.class, () -> a.table.walk((k, v) -> true));

			// 6. finalRollback（事务中途租约过期且返回非 0 逻辑码）
			long validDeadline = BootClock.bootTimeNanos() + TimeUnit.SECONDS.toNanos(30);
			resetHaltAndExpire(a, ga, agent, validDeadline);
			Assertions.assertThrows(Application.LeaseHaltedError.class, () -> a.app.newProcedure(() -> {
				var v = a.table.get(1L);
				Assertions.assertNotNull(v);
				// 事务读取后、返回非 0 回滚前租约到期
				try {
					writeField(agent, "leaseDeadlineBootNanos", expiredDeadline);
					writeField(readField(ga, "leaseGuard"), "minLeaseDeadlineBootNanos", expiredDeadline);
				} catch (Exception e) {
					throw new RuntimeException(e);
				}
				return Procedure.LogicError;
			}, "RollbackAfterExpiry").call());
		} finally {
			global.stop();
		}
	}

	private static int startOnNonEphemeralPort(GlobalCoordinatorServer global, Config config) throws Exception {
		Throwable lastErr = null;
		for (int port = 38100; port < 38200; port++) {
			try {
				global.start(InetAddress.getLoopbackAddress(), port, config);
				return port;
			} catch (Throwable ex) {
				lastErr = ex;
				global.stop();
			}
		}
		throw new IllegalStateException("No free port in [38100, 38200)", lastErr);
	}

	private static Config smallReclaimConfig(String dbUrl) {
		var config = globalConfigWithMemoryDb(dbUrl);
		config.getDefaultServiceConf().getSocketOptions().setInputBufferMaxProtocolSize(128);
		return config;
	}

	private static GlobalCoordinatorServer startRebindWithRetry(String depId, int port, String dbUrl)
			throws Exception {
		Throwable lastErr = null;
		long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
		while (System.nanoTime() < deadline) {
			var global = new GlobalCoordinatorServer();
			global.setShardMeta(depId, 0, 1, "127.0.0.1");
			global.setLeaseTimeouts(4_000, 5_000);
			try {
				global.start(InetAddress.getLoopbackAddress(), port, smallReclaimConfig(dbUrl));
				return global;
			} catch (Throwable ex) {
				lastErr = ex;
				global.stop();
				Thread.sleep(25);
			}
		}
		throw new IllegalStateException("Failed to rebind standby GlobalCoordinator on port " + port, lastErr);
	}

	private static void resetHaltAndExpire(Node node, GlobalAgent ga, GlobalAgent.Agent agent, long deadline) throws Exception {
		node.app.setHaltHandlerForTest(node.haltExitCode::set);
		writeField(readField(node.app, "processHalt"), "fatalStopping", false);
		var guard = readField(ga, "leaseGuard");
		writeField(guard, "anyTainted", false);
		writeField(agent, "leaseState", GlobalAgent.LeaseState.ACTIVE);
		writeField(agent, "leaseDeadlineBootNanos", deadline);
		writeField(guard, "minLeaseDeadlineBootNanos", deadline);
	}

	@Test
	@harness.Regression
	@Timeout(45)
	public void clientRetriesOnlyUnconfirmedReclaimBatch() throws Exception {
		Task.tryInitThreadPool();
		int id = nextId.getAndIncrement();
		String url = "lease_reclaim_batch_" + id;
		var global = new GlobalCoordinatorServer();
		global.setShardMeta("reclaim-batch-" + id, 0, 1, "127.0.0.1");
		global.setCacheCapacity(0);
		int port = startOnNonEphemeralPort(global, smallReclaimConfig(url));
		try (var node = new Node(id, port, url)) {
			for (long i = 1; i <= 32; i++)
				node.write(i, (int)i);
			var agent = node.agent();
			var connector = (Zeze.Net.Connector)readField(agent, "connector");
			long logins = agent.getLoginTimes().get();
			connector.setAutoReconnect(false);
			connector.stop();
			global.stop();
			global.start(InetAddress.getLoopbackAddress(), port, smallReclaimConfig(url));
			var service = (Zeze.Net.Service)readField(global, "server");
			@SuppressWarnings("unchecked")
			var factory = (Zeze.Net.Service.ProtocolFactoryHandle<Zeze.Services.GlobalCoordinator.Reclaim>)
					Objects.requireNonNull(service.findProtocolFactoryHandle(Zeze.Services.GlobalCoordinator.Reclaim.TypeId_));
			var original = Objects.requireNonNull(factory.Handle);
			var batches = new java.util.concurrent.CopyOnWriteArrayList<Zeze.Services.GlobalCoordinator.Reclaim>();
			factory.Handle = rpc -> {
				batches.add(rpc);
				if (batches.size() == 2) {
					// 模拟第二批未推进偏移的临时失败，其他请求均走正式处理流程。
					rpc.SendResultCode(GlobalCoordinatorConst.GlobalReclaiming);
					return 0;
				}
				return original.handle(rpc);
			};
			connector.start();
			connector.GetReadySocket(10000);
			Assertions.assertTrue(batches.size() >= 3);
			Assertions.assertTrue(batches.get(1).Argument.offset > 0);
			Assertions.assertEquals(batches.get(1).Argument.offset, batches.get(2).Argument.offset);
			Assertions.assertEquals(batches.get(1).Argument.modifyKeys, batches.get(2).Argument.modifyKeys);
			Assertions.assertTrue(batches.stream().allMatch(rpc -> rpc.getSender() == batches.getFirst().getSender()));
			Assertions.assertEquals(logins + 1, agent.getLoginTimes().get());
			Assertions.assertFalse(Objects.requireNonNull(global.getLeaseCoordinatorOrNull()).isReclaiming());
			Assertions.assertFalse(node.app.isHalted());
		} finally {
			global.stop();
		}
	}

	@Test
	public void testStandbyGlobalFailoverModifyOnlyReclaimAndShareGenInvalidation() throws Exception {
		Task.tryInitThreadPool();
		int baseId = nextId.getAndAdd(3);
		String dbUrl = "lease_fence_failover_" + baseId;
		String depId = "dep-failover-" + baseId;

		var global1 = new GlobalCoordinatorServer();
		global1.setShardMeta(depId, 0, 1, "127.0.0.1");
		// 严格遵守心跳 < 读租约(4s) < GlobalCoordinator 回收/RECLAIM 超时(5s) 的范式 D 不变式
		global1.setLeaseTimeouts(4_000, 5_000);
		// 热备重绑复用同一端口：选用非 OS 临时端口段 [38100, 38999] 避免停机瞬间被并行测试出站连接抢占。
		int port = startOnNonEphemeralPort(global1, smallReclaimConfig(dbUrl));

		GlobalCoordinatorServer global2 = null;
		try (var a = new Node(baseId, port, dbUrl);
			 var b = new Node(baseId + 1, port, dbUrl);
			 var c = new Node(baseId + 2, port, dbUrl)) {
			// B 写 key=2 并落库，A 读 key=2 持有 StateShare
			b.write(2L, 222);
			Assertions.assertEquals(222, a.read(2L));
			// A 持 key=1 的 Modify（脏未刷盘）
			a.write(1L, 111);
			// 主备均只接收 128 字节，迫使真实 GlobalClient 发送多个批次。
			for (long key = 10; key < 26; key++)
				a.write(key, (int)key);
			// C 持 key=3 的 Modify（脏未刷盘），随后模拟 C 彻底断网失联
			c.write(3L, 333);
			long oldTermA = a.agent().getGlobalTerm();
			int oldShareGenA = ((GlobalAgent)Objects.requireNonNull(a.app.getGlobalAgent())).getShareGen();

			// 切断 C 的连接与守护，模拟故障失联节点（不发 NormalClose）
			Objects.requireNonNull(c.app.getAchillesHeelDaemon()).stopAndJoin();
			var cConnector = (Zeze.Net.Connector)readField(c.agent(), "connector");
			cConnector.stop();

			// 模拟 global1 崩溃停机，立即在同一端口拉起热备 global2（共享同一业务库控制面）
			global1.stop();

			global2 = startRebindWithRetry(depId, port, dbUrl);

			var coord2 = Objects.requireNonNull(global2.getLeaseCoordinatorOrNull());
			Assertions.assertTrue(coord2.getGlobalTerm() > oldTermA, "Standby global2 must advance globalTerm");

			// 等待 A 与 B 自动 ReLogin + Modify-Only RECLAIM，且失联 C 在 1.2s RECLAIM 超时后被 D-Direct 吊销
			long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
			while ((coord2.isReclaiming()
					|| a.agent().getGlobalTerm() < coord2.getGlobalTerm()
					|| b.agent().getGlobalTerm() < coord2.getGlobalTerm())
					&& System.nanoTime() < deadline) {
				Thread.sleep(25);
			}
			Assertions.assertFalse(coord2.isReclaiming(), "global2 must exit RECLAIM into SERVING");
			Assertions.assertFalse(a.app.isHalted(), "Healthy GS A must survive failover without halting");
			Assertions.assertFalse(b.app.isHalted(), "Healthy GS B must survive failover without halting");
			Assertions.assertTrue(
					((GlobalAgent)Objects.requireNonNull(a.app.getGlobalAgent())).getShareGen() > oldShareGenA,
					"shareGen must increment on RECLAIM to invalidate old StateShare O(1)");

			// 验证 1：A 重建的 Modify(key=1) 仍在 global2 的锁表中，B 读 key=1 会触发 Reduce(A) 刷出 111
			Assertions.assertEquals(111, b.read(1L));

			for (long key = 10; key < 26; key++)
				Assertions.assertEquals((int)key, b.read(key));

			// 验证 2：A 旧的 StateShare(key=2) 已被 shareGen O(1) 作废；B 修改 key=2 为 223 后 A 必读到 223
			b.write(2L, 223);
			Assertions.assertEquals(223, a.read(2L));

			// 验证 3：失联 C 已被 RECLAIM 超时 D-Direct 吊销，其僵尸 Checkpoint 必须被 DB 栅栏拦截！
			Assertions.assertTrue(coord2.isEpochRevoked(c.agent().getPermissionEpoch()));
			Assertions.assertThrows(Application.LeaseHaltedError.class, () -> c.app.checkpointRun());
			Assertions.assertTrue(c.app.isHalted(), "Missing GS C must halt on zombie checkpoint after RECLAIM revoke");
		} finally {
			global1.stop();
			if (global2 != null)
				global2.stop();
		}
	}

	@Test
	public void testTopologyChangeRevokesOrphanShardLeasesAndMonotonicEpoch() throws Exception {
		var dbConf = new Config.DatabaseConf();
		dbConf.setDatabaseType(Config.DbType.Memory);
		dbConf.setDatabaseUrl("lease_fence_topology_" + nextUrlSeq.getAndIncrement());
		var db = new DatabaseMemory(null, dbConf);
		try {
			var cp = new DatabaseLeaseControlPlane(db, List.of(db));
			var snap0 = cp.electLeaderAndBumpTerm("dep-topo", 0, "topo-3", 3, 16);
			var snap1 = cp.electLeaderAndBumpTerm("dep-topo", 1, "topo-3", 3, 16);
			var snap2 = cp.electLeaderAndBumpTerm("dep-topo", 2, "topo-3", 3, 16);

			long ep0 = cp.allocateEpochAndRegisterLease("dep-topo", 0, snap0.globalTerm(), 1, 1001L, 16);
			long ep1 = cp.allocateEpochAndRegisterLease("dep-topo", 1, snap1.globalTerm(), 1, 1001L, 16);
			long ep2 = cp.allocateEpochAndRegisterLease("dep-topo", 2, snap2.globalTerm(), 1, 1001L, 16);
			Assertions.assertTrue(ep0 < ep1 && ep1 < ep2, "Epochs must be globally monotonic across shards");

			// 拓扑缩容 3 -> 2：哈希环变更使全部分片路由重排，旧拓扑下全部活跃租约（含孤立分片 shardIndex=2）
			// 均须自动吊销并落库墓碑，防止旧路由缓存跨分片双写。
			var snapShrink = cp.electLeaderAndBumpTerm("dep-topo", 0, "topo-2", 2, 16);
			Assertions.assertTrue(cp.isEpochRevoked("dep-topo", ep0), "Old-topology lease ep0 must be revoked on shard-count change");
			Assertions.assertTrue(cp.isEpochRevoked("dep-topo", ep1), "Old-topology lease ep1 must be revoked on shard-count change");
			Assertions.assertTrue(cp.isEpochRevoked("dep-topo", ep2), "Orphan shard lease ep2 must be revoked on shrink");

			try (var tx = db.beginTransaction()) {
				Assertions.assertThrows(LeaseFence.FenceRejectedException.class, () -> {
					db.checkAndAdvanceFence(tx, "dep-topo", ep2, 0, 1L);
					tx.commit();
				});
				tx.rollback();
			}

			long epAfterShrink = cp.allocateEpochAndRegisterLease("dep-topo", 0, snapShrink.globalTerm(), 2, 2002L, 16);
			Assertions.assertTrue(epAfterShrink > ep2, "Epoch must keep increasing monotonically across topology changes");
		} finally {
			db.close();
		}
	}

	@Test
	public void testTikvRawRejectedUnderMultiGsGlobal() throws Exception {
		int serverId = nextId.getAndIncrement();
		var conf = new Config();
		conf.setServerId(serverId);
		conf.setServiceManager("disable");
		conf.setDefaultTableConf(new Config.TableConf());
		conf.setGlobalCoordinatorHostNameOrAddress("127.0.0.1");
		conf.setGlobalCoordinatorPort(5002);
		var tikvConf = new Config.DatabaseConf();
		tikvConf.setDatabaseType(Config.DbType.Tikv);
		tikvConf.setDatabaseUrl("127.0.0.1:2379");
		tikvConf.setDistTxn(false);
		conf.getDatabaseConfMap().put("", tikvConf);

		// GlobalLeaseCoordinator 启动路径也必须拒绝 TiKV Raw
		Assertions.assertThrows(IllegalStateException.class, () ->
				GlobalLeaseCoordinator.open(conf, null, null, "dep-tikv", 0, 1, "127.0.0.1", 30_000, 35_000, 64));
	}

	@Test
	public void testConcurrentFirstInsertControlPlaneNoDualLeader() throws Exception {
		var dbConf = new Config.DatabaseConf();
		dbConf.setDatabaseType(Config.DbType.Memory);
		dbConf.setDatabaseUrl("lease_fence_cas_first_" + nextUrlSeq.getAndIncrement());
		var db = new DatabaseMemory(null, dbConf);
		try {
			int threads = 8;
			var pool = java.util.concurrent.Executors.newFixedThreadPool(threads);
			var startGate = new java.util.concurrent.CountDownLatch(1);
			var futures = new ArrayList<java.util.concurrent.Future<Long>>(threads);
			for (int i = 0; i < threads; i++) {
				// 每个线程持独立 DatabaseLeaseControlPlane 实例模拟多 GlobalCoordinator 进程同时冷启动竞选
				var cp = new DatabaseLeaseControlPlane(db, List.of(db));
				futures.add(pool.submit(() -> {
					startGate.await();
					return cp.electLeaderAndBumpTerm("dep-cas-race", 0, "127.0.0.1", 1, 16).globalTerm();
				}));
			}
			startGate.countDown();
			var terms = new java.util.HashSet<Long>();
			for (var f : futures)
				terms.add(f.get(15, TimeUnit.SECONDS));
			pool.shutdownNow();
			Assertions.assertEquals(threads, terms.size(),
					"Concurrent cold-start electLeaderAndBumpTerm must produce strictly distinct globalTerms (no dual term=1): " + terms);
		} finally {
			db.close();
		}
	}

	@Test
	public void testSingleDbUncertainCommitPreCommitFailureOnRetryStillHalts() throws Exception {
		Task.tryInitThreadPool();
		int baseId = nextId.getAndAdd(1);
		String dbUrl = "lease_fence_ever_commit_" + baseId;
		var global = new GlobalCoordinatorServer();
		global.setShardMeta("dep-ever-" + baseId, 0, 1, "127.0.0.1");
		global.start(InetAddress.getLoopbackAddress(), 0, globalConfigWithMemoryDb(dbUrl));
		try (var a = new Node(baseId, portOf(global), dbUrl)) {
			a.app.checkpointRun();
			var origStorage = Objects.requireNonNull(a.table.internalGetStorageForTestOnly("IKnownWhatIAmDoing"));
			var origDbTable = origStorage.getDatabaseTable();
			var origDb = origDbTable.getDatabase();
			var beginCalls = new AtomicInteger();

			class CommitThenBeginFailDb extends Database {
				CommitThenBeginFailDb() {
					super(a.app, origDb.getConf());
				}

				@Override
				public boolean supportsLeaseFence() {
					return origDb.supportsLeaseFence();
				}

				@Override
				public void activateFenceSlot(String dep, long ep, int slot) {
					origDb.activateFenceSlot(dep, ep, slot);
				}

				@Override
				public void checkAndAdvanceFence(Database.Transaction tx, String dep, long ep, int slot, long seq) {
					origDb.checkAndAdvanceFence(((WrapTx)tx).inner, dep, ep, slot, seq);
				}

				final class WrapTx implements Database.Transaction {
					final Database.Transaction inner = origDb.beginTransaction();

					@Override
					public void commit() {
						inner.rollback();
						throw new RuntimeException("simulated uncertain commit on attempt 1");
					}

					@Override
					public void rollback() {
						inner.rollback();
					}

					@Override
					public void close() throws Exception {
						inner.close();
					}
				}

				@Override
				public Database.Transaction beginTransaction() {
					if (beginCalls.incrementAndGet() >= 2)
						throw new RuntimeException("simulated pre-commit failure on retry");
					return new WrapTx();
				}

				@Override
				public Database.Table openTable(String name, int id) {
					return (Database.Table)Proxy.newProxyInstance(Database.Table.class.getClassLoader(),
							new Class<?>[]{Database.Table.class}, (proxy, method, args) -> {
								if (method.getName().equals("getDatabase"))
									return this;
								if (args != null && args.length > 0 && args[0] instanceof WrapTx wt)
									args[0] = wt.inner;
								try {
									return method.invoke(origDbTable, args);
								} catch (InvocationTargetException e) {
									throw e.getCause();
								}
							});
				}
			}

			var flakyDb = new CommitThenBeginFailDb();
			var dbField = Zeze.Transaction.Table.class.getDeclaredField("database");
			dbField.setAccessible(true);
			dbField.set(a.table, flakyDb);
			var storageField = TableX.class.getDeclaredField("storage");
			storageField.setAccessible(true);
			storageField.set(a.table, new Storage<>(a.table, flakyDb, a.table.getName()));

			a.write(9L, 999);
			// 第一次 commit 不确定后，后续重试均在 commit 前失败 -> 必须仍按 everEnteredCommit 耗尽后 TAINTED_HALT！
			Assertions.assertThrows(Application.LeaseHaltedError.class, () -> a.app.checkpointRun());
			Assertions.assertTrue(a.app.isHalted(),
					"Retry failing before commit after everEnteredCommit must TAINTED_HALT instead of silently escaping");
			Assertions.assertTrue(beginCalls.get() >= 4, "Must exhaust uncertainCommitRetries before halting");
		} finally {
			global.stop();
		}
	}

	@Test
	public void testReduceShareStaleShareGenDowngradesToInvalidAndAdditionalReadBypasses() throws Exception {
		Task.tryInitThreadPool();
		int baseId = nextId.getAndAdd(1);
		String dbUrl = "lease_fence_reduce_gen_" + baseId;
		var global = new GlobalCoordinatorServer();
		global.setShardMeta("dep-rgen-" + baseId, 0, 1, "127.0.0.1");
		global.start(InetAddress.getLoopbackAddress(), 0, globalConfigWithMemoryDb(dbUrl));
		try (var a = new Node(baseId, portOf(global), dbUrl)) {
			// 校验 BootClock 正值与单调性
			long t1 = BootClock.bootTimeNanos();
			BootClock.refreshBootOffset();
			long t2 = BootClock.bootTimeNanos();
			Assertions.assertTrue(t1 > 0L && t2 >= t1, "BootClock must be strictly positive and monotonic");

			a.write(11L, 110);
			a.app.checkpointRun();

			var ga = (GlobalAgent)Objects.requireNonNull(a.app.getGlobalAgent());
			int genBeforeReclaim = ga.getShareGen();
			// 模拟收包时捕获旧 shareGen，随后热备切主 RECLAIM 递增了 shareGen
			var invMethod = GlobalAgent.class.getDeclaredMethod("invalidateAllShares");
			invMethod.setAccessible(true);
			invMethod.invoke(ga);
			Assertions.assertTrue(ga.getShareGen() > genBeforeReclaim);

			var gkey = a.table.encodeGlobalKey(11L);
			var reduce = new Zeze.Services.GlobalCoordinator.Reduce(gkey, GlobalCoordinatorConst.StateShare);
			reduce.capturedShareGen = genBeforeReclaim;
			var bb = Zeze.Serialize.ByteBuffer.Wrap(gkey);
			bb.ReadInt4();
			a.table.reduceShare(reduce, bb);
			Assertions.assertEquals(GlobalCoordinatorConst.StateInvalid, reduce.Result.state,
					"Stale Reduce(StateShare) across RECLAIM must downgrade to StateInvalid instead of resurrecting StateShare");
			var modifyKeys = (java.util.Set<?>)readField(a.agent(), "modifyKeys");
			Assertions.assertFalse(modifyKeys.contains(gkey), "reduceShare must release modifyKeys");

			// 校验新增读旁路（walkCacheKey / selectFromDatabase / walkDatabaseRaw）在租约过期后全部熔断
			Objects.requireNonNull(a.app.getAchillesHeelDaemon()).stopAndJoin();
			long expired = BootClock.bootTimeNanos() - TimeUnit.SECONDS.toNanos(1);
			writeField(a.agent(), "leaseDeadlineBootNanos", expired);
			writeField(readField(ga, "leaseGuard"), "minLeaseDeadlineBootNanos", expired);

			Assertions.assertThrows(Application.LeaseHaltedError.class, () -> a.table.walkCacheKey(k -> true));
			resetHaltAndExpire(a, ga, a.agent(), expired);
			Assertions.assertThrows(Application.LeaseHaltedError.class, () -> a.table.selectFromDatabase(11L));
			resetHaltAndExpire(a, ga, a.agent(), expired);
			Assertions.assertThrows(Application.LeaseHaltedError.class, () -> a.table.walkDatabaseRaw((k, v) -> true));
		} finally {
			global.stop();
		}
	}

	@Test
	public void testLeaderCheckDueWithinTwoDaemonTicks() throws Exception {
		for (int reclaimMs : new int[]{0, 35_000, 30_500, 30_050}) {
			var coord = GlobalLeaseCoordinator.open(null, new InMemoryLeaseControlPlane(), null,
					"dep-leader-ticks", 0, 1, "local", 0, reclaimMs, 16);
			try {
				Assertions.assertEquals(reclaimMs == 0 ? 40_000 : reclaimMs, coord.getGlobalReclaimTimeoutMs());
				long window = (long)readField(coord, "leaderLeaseWindowNanos");
				var deadline = (java.util.concurrent.atomic.AtomicLong)readField(coord, "leaderLeaseDeadlineBootNanos");
				long firstCheck = (long)readField(coord, "nextLeaderCheckBootNanos");
				long periodMs = coord.recommendedDaemonPeriodMs();
				Assertions.assertTrue(periodMs >= 10 && periodMs <= 500);
				Assertions.assertTrue(deadline.get() - window + TimeUnit.MILLISECONDS.toNanos(2 * periodMs) >= firstCheck,
						"Leader check misses second tick for reclaimMs=" + reclaimMs);
			} finally {
				coord.close();
			}
		}
	}

	@Test
	public void testDeposedOldGlobalCannotRevokeLiveSessionAndStepsDown() throws Exception {
		Task.tryInitThreadPool();
		int baseId = nextId.getAndAdd(2);
		String dbUrl = "lease_fence_deposed_" + baseId;
		String depId = "dep-deposed-" + baseId;

		var global1 = new GlobalCoordinatorServer();
		global1.setShardMeta(depId, 0, 1, "127.0.0.1");
		global1.setLeaseTimeouts(30_000, 35_000);
		global1.start(InetAddress.getLoopbackAddress(), 0, globalConfigWithMemoryDb(dbUrl));
		GlobalCoordinatorServer global2 = null;
		try (var a = new Node(baseId, portOf(global1), dbUrl)) {
			long epochA = a.agent().getPermissionEpoch();
			a.write(1L, 100);
			a.app.checkpointRun();

			// 热备 global2 接管并推进 globalTerm = 2
			global2 = new GlobalCoordinatorServer();
			global2.setShardMeta(depId, 0, 1, "127.0.0.1");
			global2.setLeaseTimeouts(30_000, 35_000);
			global2.start(InetAddress.getLoopbackAddress(), 0, globalConfigWithMemoryDb(dbUrl));
			var coord1 = Objects.requireNonNull(global1.getLeaseCoordinatorOrNull());
			var coord2 = Objects.requireNonNull(global2.getLeaseCoordinatorOrNull());
			Assertions.assertTrue(coord2.getGlobalTerm() > coord1.getGlobalTerm());

			// 旧主 global1 尝试反向吊销活跃 epochA：必须因 TermPreemptedException 被控制面拒绝并触发退位，绝不写库吊销 epochA！
			var cp = coord1.getControlPlane();
			Assertions.assertThrows(LeaseControlPlane.TermPreemptedException.class,
					() -> cp.markLeaseRevokedAndFence(depId, 0, coord1.getGlobalTerm(), epochA, 64, false));
			Assertions.assertFalse(coord2.isEpochRevoked(epochA),
					"Deposed old GlobalCoordinator must NOT be able to revoke active lease on new leader");

			// 触发 global1 定期任期自检：global1 立即感知被抢占并置 deposed=true、isLeaderAuthorityValid=false
			writeField(coord1, "nextLeaderCheckBootNanos", 0L);
			coord1.tickReclaimTimeout();
			long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
			while (!coord1.isDeposed() && System.nanoTime() < deadline)
				Thread.sleep(10);
			Assertions.assertTrue(coord1.isDeposed(), "Old GlobalCoordinator coordinator must step down once term is preempted");
			Assertions.assertFalse(coord1.isLeaderAuthorityValid(), "Deposed GlobalCoordinator must refuse KeepAlive/Acquire renewals");

			// 健康 GS A 的数据库栅栏未被旧主破坏，仍可继续刷盘
			a.write(1L, 200);
			a.app.checkpointRun();
			Assertions.assertEquals(200, a.stored(1L));
		} finally {
			if (global2 != null)
				global2.stop();
			global1.stop();
		}
	}

	@Test
	public void testReclaimedPendingSessionExpiryMustFenceDbAndProcedurePropagatesHalt() throws Exception {
		Task.tryInitThreadPool();
		int baseId = nextId.getAndAdd(1);
		String dbUrl = "lease_fence_reclaim_exp_" + baseId;
		String depId = "dep-reclaim-exp-" + baseId;

		var global1 = new GlobalCoordinatorServer();
		global1.setShardMeta(depId, 0, 1, "127.0.0.1");
		global1.setLeaseTimeouts(500, 700);
		global1.start(InetAddress.getLoopbackAddress(), 0, globalConfigWithMemoryDb(dbUrl));
		long epochA;
		try (var a = new Node(baseId, portOf(global1), dbUrl)) {
			epochA = a.agent().getPermissionEpoch();
			a.write(1L, 100);
			// 验证 Procedure.call() 不吞掉 LeaseHaltedError
			Objects.requireNonNull(a.app.getAchillesHeelDaemon()).stopAndJoin();
			var ga = (GlobalAgent)Objects.requireNonNull(a.app.getGlobalAgent());
			long expired = BootClock.bootTimeNanos() - TimeUnit.SECONDS.toNanos(1);
			writeField(a.agent(), "leaseDeadlineBootNanos", expired);
			writeField(readField(ga, "leaseGuard"), "minLeaseDeadlineBootNanos", expired);
			Assertions.assertThrows(Application.LeaseHaltedError.class, () -> a.app.newProcedure(() -> {
				a.table.get(1L);
				return Procedure.Success;
			}, "HaltedProc").call());
		} finally {
			global1.stop();
		}
		// 模拟旧会话未 NormalClose（因 halt 跳过 NormalClose），重启新主进入 RECLAIM
		var global2 = new GlobalCoordinatorServer();
		global2.setShardMeta(depId, 0, 1, "127.0.0.1");
		global2.setLeaseTimeouts(500, 700);
		global2.start(InetAddress.getLoopbackAddress(), 0, globalConfigWithMemoryDb(dbUrl));
		try {
			var coord2 = Objects.requireNonNull(global2.getLeaseCoordinatorOrNull());
			Assertions.assertTrue(coord2.isReclaiming(), "New GlobalCoordinator must enter RECLAIM for halted old epoch");
			long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
			while (coord2.isReclaiming() && System.nanoTime() < deadline)
				Thread.sleep(20);
			Assertions.assertFalse(coord2.isReclaiming(), "RECLAIM must complete after timeout");
			Assertions.assertTrue(coord2.isEpochRevoked(epochA), "Unreclaimed old epoch must be D-Direct revoked");
		} finally {
			global2.stop();
		}
	}

	@Test
	public void testImmediatelyModeFlushesDirtyOnReduceAndHaltsDirectlyOnFinalCommitFailure() throws Exception {
		Task.tryInitThreadPool();
		int baseId = nextId.getAndAdd(2);
		String dbUrl = "lease_fence_immediately_" + baseId;
		String depId = "dep-imm-" + baseId;
		var global = new GlobalCoordinatorServer();
		global.setShardMeta(depId, 0, 1, "127.0.0.1");
		global.start(InetAddress.getLoopbackAddress(), 0, globalConfigWithMemoryDb(dbUrl));
		try (var a = new Node(baseId, portOf(global), dbUrl, CheckpointMode.Immediately);
			 var b = new Node(baseId + 1, portOf(global), dbUrl, CheckpointMode.Immediately)) {
			// 1. Immediately 模式正常写入直接带 _ZezeLeaseFence_ 落盘
			a.write(1L, 100);
			Assertions.assertEquals(100, a.stored(1L));

			// 模拟 Immediately 模式下记录出现残留脏标记：被 Reduce 时 flushWhenReduce 必须真实落盘，不得静默降级丢脏
			var cacheField = TableX.class.getDeclaredField("cache");
			cacheField.setAccessible(true);
			var cacheA = Objects.requireNonNull(cacheField.get(a.table));
			var cacheGet = Zeze.Transaction.TableCache.class.getDeclaredMethod("get", Comparable.class);
			cacheGet.setAccessible(true);
			var recA = (Zeze.Transaction.Record)Objects.requireNonNull(cacheGet.invoke(cacheA, 1L));
			var enterFair = Zeze.Transaction.Record.class.getDeclaredMethod("enterFairLock");
			var exitFair = Zeze.Transaction.Record.class.getDeclaredMethod("exitFairLock");
			var setSoftValue = Zeze.Transaction.Record.class.getDeclaredMethod("setSoftValue", Zeze.Transaction.Bean.class);
			enterFair.setAccessible(true);
			exitFair.setAccessible(true);
			setSoftValue.setAccessible(true);
			enterFair.invoke(recA);
			try {
				var dirtyVal = new BValue();
				dirtyVal.setInt_1(222);
				dirtyVal.initRootInfo(recA.createRootInfoIfNeed(new Zeze.Transaction.TableKey(a.table.getId(), 1L)), null);
				setSoftValue.invoke(recA, dirtyVal);
				recA.setDirty();
			} finally {
				exitFair.invoke(recA);
			}
			// B 读取 key=1 触发对 A 的 Reduce -> flushWhenReduce 必须把 222 刷入数据库
			Assertions.assertEquals(222, b.read(1L));
			Assertions.assertEquals(222, b.stored(1L));

			// 2. Immediately 模式下 finalCommit 失败必须直接 haltNow，绝不在释放 holdLocks 后才 halt
			var origDbTable = Objects.requireNonNull(
					a.table.internalGetStorageForTestOnly("IKnownWhatIAmDoing")).getDatabaseTable();
			var origDb = origDbTable.getDatabase();
			var failAtBegin = new AtomicBoolean(true);
			class FailingImmediatelyDb extends Database {
				FailingImmediatelyDb() {
					super(a.app, origDb.getConf());
				}

				@Override
				public boolean supportsLeaseFence() {
					return origDb.supportsLeaseFence();
				}

				@Override
				public void activateFenceSlot(String dep, long ep, int slot) {
					origDb.activateFenceSlot(dep, ep, slot);
				}

				@Override
				public Transaction beginTransaction() {
					if (failAtBegin.get())
						throw new RuntimeException("injected Immediately beginTransaction failure");
					var inner = origDb.beginTransaction();
					return new Transaction() {
						@Override
						public void commit() {
							inner.rollback();
							throw new RuntimeException("injected Immediately finalCommit failure");
						}

						@Override
						public void rollback() {
							inner.rollback();
						}

						@Override
						public void close() throws Exception {
							inner.close();
						}
					};
				}

				@Override
				public void checkAndAdvanceFence(Transaction tx, String deploymentId, long permissionEpoch, int slotId,
												 long nextSeq) {
					// no-op for wrapper tx; failure occurs at commit()
				}

				@Override
				public Database.Table openTable(String name, int id) {
					return (Database.Table)Proxy.newProxyInstance(Database.Table.class.getClassLoader(),
							new Class<?>[]{Database.Table.class}, (proxy, method, args) -> {
								if (method.getName().equals("getDatabase"))
									return this;
								if (method.getName().equals("replace") || method.getName().equals("remove"))
									return null;
								try {
									return method.invoke(origDbTable, args);
								} catch (InvocationTargetException e) {
									throw e.getCause();
								}
							});
				}
			}

			var failDb = new FailingImmediatelyDb();
			var dbField = Zeze.Transaction.Table.class.getDeclaredField("database");
			dbField.setAccessible(true);
			dbField.set(a.table, failDb);
			var storageField = TableX.class.getDeclaredField("storage");
			storageField.setAccessible(true);
			storageField.set(a.table, new Storage<>(a.table, failDb, a.table.getName()));

			// 2a. beginTransaction 抛错 -> Transaction.perform 在 Immediately 模式下直接 haltNow(543543)（不释放锁）
			Assertions.assertThrows(Application.LeaseHaltedError.class, () -> a.app.newProcedure(() -> {
				a.table.getOrAdd(1L).setInt_1(333);
				return Procedure.Success;
			}, "ImmBeginFail").call());
			Assertions.assertTrue(a.app.isHalted(),
					"Immediately finalCommit failure must halt immediately");
			Assertions.assertEquals(543543, a.haltExitCode.get(),
					"Immediately finalCommit failure must invoke haltNow(543543) directly");

			// 2b. commit() 阶段不确定失败 -> Checkpoint.flush 直接 TAINTED_HALT(44002)
			a.haltExitCode.set(0);
			var gaA = (GlobalAgent)Objects.requireNonNull(a.app.getGlobalAgent());
			resetHaltAndExpire(a, gaA, a.agent(), BootClock.bootTimeNanos() + TimeUnit.SECONDS.toNanos(30));
			failAtBegin.set(false);
			Assertions.assertThrows(Application.LeaseHaltedError.class, () -> a.app.newProcedure(() -> {
				a.table.getOrAdd(1L).setInt_1(444);
				return Procedure.Success;
			}, "ImmCommitFail").call());
			Assertions.assertTrue(a.app.isHalted(),
					"Immediately uncertain commit failure must halt immediately");
			Assertions.assertEquals(44002, a.haltExitCode.get(),
					"Immediately uncertain commit failure must invoke TAINTED_HALT(44002)");
		} finally {
			global.stop();
		}
	}

	@Test
	public void testControlPlaneMultiShardTermBumpTrimContractAndAtomicReclaim() throws Exception {
		Task.tryInitThreadPool();
		var dbConf = new Config.DatabaseConf();
		dbConf.setDatabaseType(Config.DbType.Memory);
		dbConf.setDatabaseUrl("lease_cp_adversarial_" + nextUrlSeq.getAndIncrement());
		var db = new DatabaseMemory(null, dbConf);
		try {
			var cp = new DatabaseLeaseControlPlane(db, List.of(db));
			String dep = "dep-cp-adv";

			// 1. P0-6: 多片拓扑变更必须递增所有已知分片 term，迫使旧环残留分片退位
			var s0 = cp.electLeaderAndBumpTerm(dep, 0, "topo-v1", 2, 16);
			var s1 = cp.electLeaderAndBumpTerm(dep, 1, "topo-v1", 2, 16);
			Assertions.assertEquals(1L, s0.globalTerm());
			Assertions.assertEquals(1L, s1.globalTerm());

			var s0New = cp.electLeaderAndBumpTerm(dep, 0, "topo-v2", 3, 16);
			Assertions.assertEquals(2L, s0New.globalTerm());
			Assertions.assertEquals(2L, cp.getCurrentTerm(dep, 1),
					"Topology change must also bump other shards' terms so old-ring shards step down");

			// 2. P0-8: minActiveEpoch 被长寿会话钉死导致 revokedEpochs 淘汰后，isEpochRevoked 仍必须返回 true
			long pinnedEp = cp.allocateEpochAndRegisterLease(dep, 0, s0New.globalTerm(), 1, 1001L, 16);
			long oldRevoked = cp.allocateEpochAndRegisterLease(dep, 0, s0New.globalTerm(), 2, 1002L, 16);
			cp.markLeaseRevokedAndFence(dep, 0, s0New.globalTerm(), oldRevoked, 4, false);
			for (int i = 0; i < 4105; i++) {
				long ep = cp.allocateEpochAndRegisterLease(dep, 0, s0New.globalTerm(), 100 + (i % 64), 2000L + i, 16);
				cp.markLeaseRevokedAndFence(dep, 0, s0New.globalTerm(), ep, 1, false);
			}
			Assertions.assertFalse(cp.isEpochRevoked(dep, pinnedEp), "Active pinned epoch must stay active");
			Assertions.assertTrue(cp.isEpochRevoked(dep, oldRevoked),
					"Evicted historical revoked epoch must still report revoked=true");

			// 3. P0-7 & P0-9: GlobalLeaseCoordinator 满缓存淘汰不得踢出刚标记的 protectEpoch，且 tryCompleteReclaim 原子互斥
			// 先以与 GlobalLeaseCoordinator.open 相同的拓扑规格初始化（避免 raw 与 sha256 拓扑串不一致触发拓扑变更吊销）
			var coord0 = GlobalLeaseCoordinator.open(
					null, cp, List.of(db), dep, 0, 3, "topo-v2", 30_000, 35_000, 4);
			long reclaimEp;
			try {
				reclaimEp = coord0.allocateEpochAndRegister(11, 1101L);
			} finally {
				coord0.close();
			}
			var coord = GlobalLeaseCoordinator.open(
					null, cp, List.of(db), dep, 0, 3, "topo-v2", 30_000, 35_000, 4);
			try {
				for (long ep = 10000L; ep < 10000L + 8192L; ep++)
					coord.markLocalRevoked(ep);
				coord.markLocalRevoked(10L);
				Assertions.assertTrue(coord.isEpochRevokedLocal(10L),
						"Newly marked protectEpoch=10 must NOT be immediately evicted by ascending trim");

				// 校验真实 PENDING RECLAIM 条目的原子抢占（首次成功，二次与已吊销均返回 false）
				Assertions.assertTrue(coord.tryCompleteReclaim(reclaimEp),
						"First tryCompleteReclaim on PENDING/unrevoked epoch succeeds");
				Assertions.assertFalse(coord.tryCompleteReclaim(reclaimEp),
						"Second tryCompleteReclaim on already-completed epoch must return false");
				coord.markLocalRevoked(oldRevoked);
				Assertions.assertFalse(coord.tryCompleteReclaim(oldRevoked),
						"tryCompleteReclaim must reject locally revoked epoch");
			} finally {
				coord.close();
			}
		} finally {
			db.close();
		}
	}

	@Test
	public void testHaltAfterCheckpointMinValueUnderflowModifyKeysGuardAndDatabaseWalkChecks() throws Exception {
		Task.tryInitThreadPool();
		int baseId = nextId.getAndAdd(1);
		String dbUrl = "lease_fence_round2_gs_" + baseId;
		var global = new GlobalCoordinatorServer();
		global.setShardMeta("dep-r2-gs-" + baseId, 0, 1, "127.0.0.1");
		global.start(InetAddress.getLoopbackAddress(), 0, globalConfigWithMemoryDb(dbUrl));
		try (var a = new Node(baseId, portOf(global), dbUrl)) {
			a.write(1L, 100);
			a.write(2L, 200);
			a.app.checkpointRun();

			// 1. P0-12: TableX.reduceInvalid 在缓存缺失（r == null）时绝不可误删 agent.modifyKeys 中并发重建的键
			var gkeyMissing = a.table.encodeGlobalKey(999L);
			var ga = (GlobalAgent)Objects.requireNonNull(a.app.getGlobalAgent());
			ga.onModifyAcquired(gkeyMissing);
			var reduce = new Zeze.Services.GlobalCoordinator.Reduce(gkeyMissing, GlobalCoordinatorConst.StateInvalid);
			var bb = Zeze.Serialize.ByteBuffer.Wrap(gkeyMissing);
			bb.ReadInt4();
			a.table.reduceInvalid(reduce, bb);
			var modifyKeys = (java.util.Set<?>)readField(a.agent(), "modifyKeys");
			Assertions.assertTrue(modifyKeys.contains(gkeyMissing),
					"reduceInvalid on r==null must NOT wipe modifyKeys (prevents race with concurrent TableX.load)");
			ga.onModifyReleased(gkeyMissing);

			// 2. P0-13: walkDatabaseRaw / walkDatabase 逐行租约校验 + getDatabaseSize 租约校验
			Objects.requireNonNull(a.app.getAchillesHeelDaemon()).stopAndJoin();
			long expired = BootClock.bootTimeNanos() - TimeUnit.SECONDS.toNanos(1);
			// 2a. 扫描中途租约过期 -> 下一行回调前即抛出 LeaseHaltedError
			var rowsSeen = new AtomicInteger();
			Assertions.assertThrows(Application.LeaseHaltedError.class, () -> a.table.walkDatabaseRaw((k, v) -> {
				rowsSeen.incrementAndGet();
				try {
					writeField(a.agent(), "leaseDeadlineBootNanos", expired);
					writeField(readField(ga, "leaseGuard"), "minLeaseDeadlineBootNanos", expired);
				} catch (Exception e) {
					throw new RuntimeException(e);
				}
				return true;
			}));
			Assertions.assertEquals(1, rowsSeen.get(), "walkDatabaseRaw must halt before 2nd row after lease expiry");

			// 2b. getDatabaseSize / getDatabaseSizeApproximation 在租约过期后必须熔断
			resetHaltAndExpire(a, ga, a.agent(), expired);
			Assertions.assertThrows(Application.LeaseHaltedError.class, () -> a.table.getDatabaseSize());
			resetHaltAndExpire(a, ga, a.agent(), expired);
			Assertions.assertThrows(Application.LeaseHaltedError.class, () -> a.table.getDatabaseSizeApproximation());

			// 3. P0-11: minLeaseDeadlineBootNanos == Long.MIN_VALUE（即使 anyTainted 尚未可见）绝不因减法下溢跳过熔断
			resetHaltAndExpire(a, ga, a.agent(), Long.MIN_VALUE);
			writeField(readField(ga, "leaseGuard"), "anyTainted", false);
			a.haltExitCode.set(0);
			Assertions.assertThrows(Application.LeaseHaltedError.class,
					() -> Application.haltAfterCheckpoint(a.app, 777));
			Assertions.assertEquals(777, a.haltExitCode.get(),
					"haltAfterCheckpoint must immediately halt on Long.MIN_VALUE deadline without signed underflow");
		} finally {
			global.stop();
		}
	}

	@Test
	public void testRound3QuarantinePersistenceDeposedReclaimAndSmallMargin() throws Exception {
		Task.tryInitThreadPool();
		var dbConf = new Config.DatabaseConf();
		dbConf.setDatabaseType(Config.DbType.Memory);
		dbConf.setDatabaseUrl("lease_cp_round3_" + nextUrlSeq.getAndIncrement());
		var db = new DatabaseMemory(null, dbConf);
		try {
			var cp = new DatabaseLeaseControlPlane(db, List.of(db));
			String dep = "dep-cp-r3";

			// 1. P0-1a: 拓扑变更强制吊销活跃租约后，即使 shardActiveLeases 为空也必须持久化读租约隔离期，新主不得 0ms 进入 SERVING
			var coordV1 = GlobalLeaseCoordinator.open(
					null, cp, List.of(db), dep, 0, 1, "topo-r3-v1", 500, 650, 8);
			long activeEp;
			try {
				activeEp = coordV1.allocateEpochAndRegister(1, 1001L);
			} finally {
				coordV1.close();
			}
			Assertions.assertTrue(activeEp > 0);
			var coordTopo = GlobalLeaseCoordinator.open(
					null, cp, List.of(db), dep, 0, 2, "topo-r3-v2", 500, 650, 8);
			try {
				Assertions.assertTrue(coordTopo.isReclaiming(),
						"P0-1: Topology change revoking active leases must keep successor in RECLAIM quarantine");
				Assertions.assertFalse(coordTopo.tryCompleteReclaim(activeEp),
						"P0-3: tryCompleteReclaim must reject revoked/missing entry");
				// 等待隔离窗口到期并 tick 排空后才退出 RECLAIM
				long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
				while (coordTopo.isReclaiming() && System.nanoTime() < deadline) {
					coordTopo.tickReclaimTimeout();
					Thread.sleep(20);
				}
				Assertions.assertFalse(coordTopo.isReclaiming(),
						"Quarantine must exit cleanly after reclaimDeadlineBootNanos elapses");
			} finally {
				coordTopo.close();
			}

			// 2. P0-1b: 非死亡证明早吊销（keepQuarantine=true）在旧 GlobalCoordinator 崩溃切主后，新主必须继承隔离期
			var coordEarly = GlobalLeaseCoordinator.open(
					null, cp, List.of(db), dep, 0, 2, "topo-r3-v2", 500, 650, 8);
			try {
				long earlyEp = coordEarly.allocateEpochAndRegister(2, 2002L);
				cp.markLeaseRevokedAndFence(dep, 0, coordEarly.getGlobalTerm(), earlyEp, 8, true);
			} finally {
				coordEarly.close();
			}
			var coordCrash = GlobalLeaseCoordinator.open(
					null, cp, List.of(db), dep, 0, 2, "topo-r3-v2", 500, 650, 8);
			try {
				Assertions.assertTrue(coordCrash.isReclaiming(),
						"P0-1: Non-death-proof early revoke must persist quarantine across GlobalCoordinator crash/failover");
				long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
				while (coordCrash.isReclaiming() && System.nanoTime() < deadline) {
					coordCrash.tickReclaimTimeout();
					Thread.sleep(20);
				}
				Assertions.assertFalse(coordCrash.isReclaiming());
			} finally {
				coordCrash.close();
			}

			// 3. P0-2 & P0-3 & P2-7: revokeAndScheduleRelease 在 safeReleaseBootNanos 到期前不得提前退出 RECLAIM；
			//    退位/空 entry 时 tryCompleteReclaim 必返回 false；小裕度 (<200ms) 下 leaderLeaseWindowNanos < marginNanos
			dep = "dep-cp-r3-small-margin";
			var coordPre = GlobalLeaseCoordinator.open(
					null, cp, List.of(db), dep, 0, 2, "topo-r3-v2", 1000, 1080, 8);
			long ep3;
			try {
				ep3 = coordPre.allocateEpochAndRegister(3, 3003L);
			} finally {
				coordPre.close();
			}
			var coordDelay = GlobalLeaseCoordinator.open(
					null, cp, List.of(db), dep, 0, 2, "topo-r3-v2", 1000, 1080, 8);
			try {
				long leaderWindowNanos = (long)readField(coordDelay, "leaderLeaseWindowNanos");
				Assertions.assertTrue(leaderWindowNanos < TimeUnit.MILLISECONDS.toNanos(80),
						"P2-7: leaderLeaseWindowNanos must stay strictly below marginNanos even when margin < 200ms");
				Assertions.assertTrue(coordDelay.isReclaiming());
				Assertions.assertFalse(coordDelay.tryCompleteReclaim(999_999L),
						"P0-3: tryCompleteReclaim must return false when entry == null");

				var released = new java.util.concurrent.CountDownLatch(1);
				long safeRelease = BootClock.bootTimeNanos() + TimeUnit.MILLISECONDS.toNanos(400);
				coordDelay.revokeAndScheduleRelease(ep3, false, safeRelease, released::countDown);
				// DB 墓碑很快落盘，但 400ms 安全释放窗尚未到期，必须保持 RECLAIM
				Thread.sleep(100);
				Assertions.assertTrue(coordDelay.isReclaiming(),
						"P0-2: revokeAndScheduleRelease must NOT exit RECLAIM before safeReleaseBootNanos");
				Assertions.assertEquals(1, released.getCount());

				Assertions.assertTrue(released.await(5, TimeUnit.SECONDS),
						"Delayed release callback must fire once safeReleaseBootNanos elapses");
				long waitEnd = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
				while (coordDelay.isReclaiming() && System.nanoTime() < waitEnd)
					Thread.sleep(10);
				Assertions.assertFalse(coordDelay.isReclaiming(),
						"RECLAIM must complete after delayed release finishes");

				// 退位后 tryCompleteReclaim 必返回 false
				var markDeposed = GlobalLeaseCoordinator.class.getDeclaredMethod("markDeposed", String.class);
				markDeposed.setAccessible(true);
				markDeposed.invoke(coordDelay, "unit-test-deposed");
				Assertions.assertFalse(coordDelay.isLeaderAuthorityValid());
				Assertions.assertFalse(coordDelay.tryCompleteReclaim(ep3));
			} finally {
				coordDelay.close();
			}
		} finally {
			db.close();
		}
	}

	@Test
	public void testRound3UndrainedStopRefusesNormalCloseAndDeposedAsyncReturnsGlobalNotLeader() throws Exception {
		Task.tryInitThreadPool();
		int baseId = nextId.getAndAdd(1);
		String dbUrl = "lease_fence_r3_stop_" + baseId;
		var global = new GlobalCoordinatorServer();
		global.setShardMeta("dep-r3-stop-" + baseId, 0, 1, "127.0.0.1");
		global.start(InetAddress.getLoopbackAddress(), 0, globalConfigWithMemoryDb(dbUrl));
		try (var a = new Node(baseId, portOf(global), dbUrl)) {
			a.write(1L, 123);
			a.app.checkpointRun();
			var coord = (GlobalLeaseCoordinator)readField(global, "leaseCoordinator");
			long epoch = a.agent().getPermissionEpoch();
			Assertions.assertTrue(epoch > 0);

			// P0-8: 校验 inactiveSessionErrorCode 在常规退位（非本地吊销）时返回 GlobalNotLeader 而非 SessionRevoked
			@SuppressWarnings("unchecked")
			var sessions = (Zeze.Util.LongConcurrentHashMap<Object>)readField(global, "sessions");
			var holder = sessions.get(baseId);
			Assertions.assertNotNull(holder);
			var inactiveMethod = GlobalCoordinatorServer.class.getDeclaredMethod(
					"inactiveSessionErrorCode", GlobalLeaseCoordinator.class, holder.getClass());
			inactiveMethod.setAccessible(true);
			var deposedField = GlobalLeaseCoordinator.class.getDeclaredField("deposed");
			deposedField.setAccessible(true);
			var deposedFlag = (java.util.concurrent.atomic.AtomicBoolean)deposedField.get(coord);
			deposedFlag.set(true);
			try {
				long code = (long)inactiveMethod.invoke(null, coord, holder);
				Assertions.assertEquals(GlobalCoordinatorConst.GlobalNotLeader, code,
						"P0-8: Deposed non-revoked session must get GlobalNotLeader instead of SessionRevoked");
			} finally {
				deposedFlag.set(false);
			}

			// P0-4: 若停机终检点残留未排空脏集（如 DB 持续不可写导致终检点 3 轮均失败），
			// Application.stop() 严禁发送 NormalClose 跳过 DB 栅栏吊销，必须先污点熔断
			var failFlush = new AtomicBoolean();
			var origDbTable = Objects.requireNonNull(
					a.table.internalGetStorageForTestOnly("IKnownWhatIAmDoing")).getDatabaseTable();
			var origDb = origDbTable.getDatabase();
			class FailingStopDb extends Database {
				FailingStopDb() {
					super(a.app, origDb.getConf());
				}

				@Override
				public boolean supportsLeaseFence() {
					return origDb.supportsLeaseFence();
				}

				@Override
				public void activateFenceSlot(String dep, long ep, int slot) {
					origDb.activateFenceSlot(dep, ep, slot);
				}

				@Override
				public Transaction beginTransaction() {
					if (failFlush.get())
						throw new IllegalStateException("simulated DB outage during final checkpoint");
					return origDb.beginTransaction();
				}

				@Override
				public void checkAndAdvanceFence(Transaction tx, String dep, long ep, int slot, long nextSeq) {
					origDb.checkAndAdvanceFence(tx, dep, ep, slot, nextSeq);
				}

				@Override
				public Database.Table openTable(String name, int id) {
					return (Database.Table)Proxy.newProxyInstance(Database.Table.class.getClassLoader(),
							new Class<?>[]{Database.Table.class}, (proxy, method, args) -> {
								if (method.getName().equals("getDatabase"))
									return this;
								try {
									return method.invoke(origDbTable, args);
								} catch (InvocationTargetException e) {
									throw e.getCause();
								}
							});
				}
			}
			var flakyDb = new FailingStopDb();
			var dbField = Zeze.Transaction.Table.class.getDeclaredField("database");
			dbField.setAccessible(true);
			dbField.set(a.table, flakyDb);
			var storageField = TableX.class.getDeclaredField("storage");
			storageField.setAccessible(true);
			storageField.set(a.table, new Storage<>(a.table, flakyDb, a.table.getName()));

			var agentA = a.agent();
			a.write(2L, 456);
			failFlush.set(true);
			Assertions.assertThrows(Application.LeaseHaltedError.class, a.app::stop);
			Assertions.assertEquals(44002, a.haltExitCode.get(),
					"P0-4: Undrained checkpoint stop must trigger TAINTED_HALT(44002) and refuse NormalClose");
			Assertions.assertEquals(GlobalAgent.LeaseState.TAINTED_HALT, agentA.getLeaseState(),
					"P0-4: Undrained stop must mark lease TAINTED_HALT and NOT RELEASED via NormalClose");
			Assertions.assertNotNull(sessions.get(baseId),
					"P0-4: Undrained stop must NOT send NormalClose to remove active session from GlobalCoordinator");
		} finally {
			global.stop();
		}
	}

	@Test
	public void testRound4StateInvalidModifyKeysGuardSummaryTaintedNoNormalCloseAndInsertionOrderTrim() throws Exception {
		Task.tryInitThreadPool();
		int baseId = nextId.getAndAdd(1);
		String dbUrl = "lease_fence_r4_" + baseId;
		var global = new GlobalCoordinatorServer();
		global.setShardMeta("dep-r4-" + baseId, 0, 1, "127.0.0.1");
		global.start(InetAddress.getLoopbackAddress(), 0, globalConfigWithMemoryDb(dbUrl));
		try (var a = new Node(baseId, portOf(global), dbUrl)) {
			a.write(1L, 100);
			a.app.checkpointRun();
			var ga = (GlobalAgent)Objects.requireNonNull(a.app.getGlobalAgent());
			var gkey = a.table.encodeGlobalKey(1L);
			@SuppressWarnings("unchecked")
			var modifyKeys = (java.util.Set<Zeze.Net.Binary>)readField(a.agent(), "modifyKeys");
			Assertions.assertTrue(modifyKeys.contains(gkey));

			// 1. R4 P1-1: 当 GlobalCoordinator 侧 cs.acquireStatePending=StateModify（并发 Reduce 在途）时，
			//    Acquire(StateInvalid) 返回 rc=0, resultState=StateModify，客户端绝不可重新写回 modifyKeys！
			var cs = Objects.requireNonNull(global.getGlobalStoreForTest().getIfPresent(gkey));
			var pendingField = cs.getClass().getDeclaredField("acquireStatePending");
			pendingField.setAccessible(true);
			pendingField.setInt(cs, GlobalCoordinatorConst.StateModify);
			try {
				ga.onModifyReleased(gkey);
				Assertions.assertFalse(modifyKeys.contains(gkey));
				var res = ga.acquire(gkey, GlobalCoordinatorConst.StateInvalid, false, false);
				Assertions.assertEquals(GlobalCoordinatorConst.StateModify, res.resultState());
				Assertions.assertFalse(modifyKeys.contains(gkey),
						"R4 P1-1: Acquire(StateInvalid) returning StateModify under noWait must NOT re-insert into modifyKeys");
			} finally {
				pendingField.setInt(cs, GlobalCoordinatorConst.StateInvalid);
			}

			// 1b. R4 P0-2: StateShare -> StateModify 升级在 acquire() 飞行期间发生切主（shareGen 递增）时，
			//     _check_under_fair_lock_ 必须复核 shareGen 失配并退回 Invalid + RedoAndReleaseLock，严禁基于旧快照静默覆盖！
			var invalidateMethod = GlobalAgent.class.getDeclaredMethod("invalidateAllShares");
			invalidateMethod.setAccessible(true);
			var recMock = new Zeze.Transaction.Record(null) {
				@Override
				public Zeze.Transaction.Table getTable() {
					return a.table;
				}

				@Override
				public Object getObjectKey() {
					return 777L;
				}

				@Override
				public void setDirty() {
				}

				@Override
				public Zeze.Transaction.IGlobalAgent.AcquireResult acquire(int state, boolean fresh, boolean noWait) {
					try {
						invalidateMethod.invoke(ga); // 模拟 Acquire(StateModify) 飞行期间经历切主 RECLAIM
					} catch (Exception e) {
						throw new RuntimeException(e);
					}
					return new Zeze.Transaction.IGlobalAgent.AcquireResult(0L, GlobalCoordinatorConst.StateModify,
							Zeze.Util.Id128.Zero, ga.getShareGen());
				}

				@Override
				public void commit(Zeze.Transaction.RecordAccessed accessed) {
				}
			};
			var stateField = Zeze.Transaction.Record.class.getDeclaredField("state");
			stateField.setAccessible(true);
			var shareGenField = Zeze.Transaction.Record.class.getDeclaredField("shareGen");
			shareGenField.setAccessible(true);
			var tsField = Zeze.Transaction.Record.class.getDeclaredField("timestamp");
			tsField.setAccessible(true);
			stateField.setInt(recMock, GlobalCoordinatorConst.StateShare);
			shareGenField.setInt(recMock, ga.getShareGen());
			long ts = tsField.getLong(recMock);
			var ra = new Zeze.Transaction.RecordAccessed(
					new Zeze.Transaction.AtomicTupleRecord<>(new Zeze.Transaction.Record1<>(a.table, 777L, null), null, ts));
			var checkMethod = Zeze.Transaction.Transaction.class.getDeclaredMethod(
					"_check_under_fair_lock_", boolean.class,
					Zeze.Transaction.RecordAccessed.class, Zeze.Transaction.Record.class);
			checkMethod.setAccessible(true);
			var checkRes = checkMethod.invoke(null, true, ra, recMock);
			Assertions.assertEquals("RedoAndReleaseLock", checkRes.toString(),
					"R4 P0-2: Share->Modify upgrade crossing shareGen bump must return RedoAndReleaseLock");
			Assertions.assertEquals(GlobalCoordinatorConst.StateInvalid, stateField.getInt(recMock),
					"R4 P0-2: Stale Share->Modify record must be invalidated to force storage reload");

			// 2. R4 P1-2: 即使单分片 agent.leaseState 仍为 ACTIVE，只要 owner.anyTainted=true，Agent.close() 严禁发 NormalClose
			@SuppressWarnings("unchecked")
			var sessions = (Zeze.Util.LongConcurrentHashMap<Object>)readField(global, "sessions");
			var agentA = a.agent();
			ga.markSummaryTainted();
			Assertions.assertThrows(Application.LeaseHaltedError.class, a.app::stop);
			Assertions.assertNotEquals(GlobalAgent.LeaseState.RELEASED, agentA.getLeaseState(),
					"R4 P1-2: Summary-tainted Agent.close() must NOT mark RELEASED via NormalClose");
			Assertions.assertNotNull(sessions.get(baseId),
					"R4 P1-2: Summary-tainted Agent.close() must NOT send NormalClose to GlobalCoordinator");
		} finally {
			global.stop();
		}

		// 3. R4 P1-7 & P1-8: 缩容裁剪 shardQuarantineEpochs；本地已吊销缓存按插入序淘汰，保护刚吊销的长寿旧代次
		var dbConf = new Config.DatabaseConf();
		dbConf.setDatabaseType(Config.DbType.Memory);
		dbConf.setDatabaseUrl("lease_cp_r4_trim_" + nextUrlSeq.getAndIncrement());
		var db = new DatabaseMemory(null, dbConf);
		try {
			var cp = new DatabaseLeaseControlPlane(db, List.of(db));
			String dep = "dep-r4-trim";
			var c3 = GlobalLeaseCoordinator.open(null, cp, List.of(db), dep, 0, 3, "topo-3", 1000, 1500, 4);
			long oldEp;
			try {
				oldEp = c3.allocateEpochAndRegister(1, 1001L);
			} finally {
				c3.close();
			}
			// 缩容到 1 分片：分片 1/2 的隔离标记应被裁剪
			var c1 = GlobalLeaseCoordinator.open(null, cp, List.of(db), dep, 0, 1, "topo-1", 1000, 1500, 4);
			try {
				Assertions.assertTrue(c1.isReclaiming());
				// 写入 8192 条较新代次（200..8391），再插入一条数值更小的刚吊销长寿代次 100，再触发淘汰
				for (long ep = 200L; ep < 200L + 8192L; ep++)
					c1.markLocalRevoked(ep);
				c1.markLocalRevoked(100L);
				c1.markLocalRevoked(9000L);
				Assertions.assertTrue(c1.isEpochRevokedLocal(100L),
						"R4 P1-8: Insertion-order trim must NOT immediately evict freshly revoked older epoch=100");
				Assertions.assertTrue(c1.isEpochRevokedLocal(9000L));
				Assertions.assertTrue(oldEp > 0);
			} finally {
				c1.close();
			}
			// 确认越界分片 (shardIndex=2 >= shardCount=1) 选主会被 fail-closed 拒绝，
			// 且持久化控制面中的 shardQuarantineEpochs 已裁剪全部 sid >= shardCount 条目（R4 P1-7 + R11 P1-3）
			Assertions.assertThrows(IllegalArgumentException.class,
					() -> cp.electLeaderAndBumpTerm(dep, 2, "topo-1", 1, 4),
					"Out-of-range shardIndex >= shardCount must be rejected fail-closed");
			var controlKeyMethod = DatabaseLeaseControlPlane.class.getDeclaredMethod("controlKey", String.class);
			controlKeyMethod.setAccessible(true);
			var dv = db.requireDirectOperates().getDataWithVersion(
					(Zeze.Serialize.ByteBuffer)controlKeyMethod.invoke(null, dep));
			Assertions.assertNotNull(dv);
			var persisted = new LeaseControlState();
			persisted.decode(dv.data);
			@SuppressWarnings("unchecked")
			var persistedQ = (java.util.Set<Integer>)readField(persisted, "quarantinedShards");
			Assertions.assertTrue(persistedQ.stream().noneMatch(sid -> sid >= 1),
					"R4 P1-7: Removed shard >= shardCount must have its quarantine entry pruned");
		} finally {
			db.close();
		}
	}

	@Test
	public void testRound5QuarantinePropagationShareGenFailClosedAndCleanCloseRetry() throws Exception {
		Task.tryInitThreadPool();

		// 1. R5 P0-1: 拓扑变更缩容（2 -> 1）时，旧分片 1 已有的 shardQuarantineEpochs 必须广播保留到幸存分片 0
		var dbConf = new Config.DatabaseConf();
		dbConf.setDatabaseType(Config.DbType.Memory);
		dbConf.setDatabaseUrl("lease_cp_r5_p01_" + nextUrlSeq.getAndIncrement());
		var db = new DatabaseMemory(null, dbConf);
		try {
			for (LeaseControlPlane cp : List.of(
					new DatabaseLeaseControlPlane(db, List.of(db)),
					new InMemoryLeaseControlPlane(List.of(db)))) {
				String dep = "dep-r5-p01-" + cp.getClass().getSimpleName();
				var s0 = cp.electLeaderAndBumpTerm(dep, 0, "topo-v1", 2, 4);
				var s1 = cp.electLeaderAndBumpTerm(dep, 1, "topo-v1", 2, 4);
				long epOnShard1 = cp.allocateEpochAndRegisterLease(dep, 1, s1.globalTerm(), 11, 1101L, 4);
				// 非死亡证明早吊销：从 shardActiveLeases 移除并写入 quarantinedShards[1]
				cp.markLeaseRevokedAndFence(dep, 1, s1.globalTerm(), epOnShard1, 4, true);
				Assertions.assertEquals(1L, s0.globalTerm());

				// 缩容/改拓扑为 1 分片：幸存分片 0 必须继承来自旧分片 1 的隔离标记（绝不可 0ms 进入 SERVING）
				var s0Shrunk = cp.electLeaderAndBumpTerm(dep, 0, "topo-v2", 1, 4);
				Assertions.assertTrue(s0Shrunk.shardQuarantined(),
						"R5 P0-1 (" + cp.getClass().getSimpleName()
								+ "): Surviving shard 0 must inherit quarantine on topology shrink");
			}
		} finally {
			db.close();
		}

		// 2. R5 P1-8 & P2-2: 持久化库全部 DisableOperates=true 必须 fail-closed 抛 IllegalStateException；
		//    非法超时参数必须在调用 controlPlane 前即拒绝
		var disabledConf = new Config.DatabaseConf();
		disabledConf.setName("disabled_mysql");
		disabledConf.setDatabaseType(Config.DbType.MySql);
		disabledConf.setDatabaseUrl("jdbc:mysql://127.0.0.1:1/test");
		disabledConf.setDisableOperates(true);
		var disabledPersistentDb = new Database(null, disabledConf) {
			@Override
			public Database.Table openTable(String name, int id) {
				throw new UnsupportedOperationException();
			}

			@Override
			public Transaction beginTransaction() {
				throw new UnsupportedOperationException();
			}
		};
		Assertions.assertThrows(IllegalStateException.class,
				() -> GlobalLeaseCoordinator.open(null, null, List.of(disabledPersistentDb),
						"dep-r5-p18", 0, 1, "topo-1", 1000, 1500, 4),
				"R5 P1-8: All persistent DBs with DisableOperates=true must fail-closed instead of InMemory fallback");

		var electCalled = new AtomicBoolean();
		var delegateSpyCp = new InMemoryLeaseControlPlane();
		var spyCp = (LeaseControlPlane)Proxy.newProxyInstance(
				LeaseControlPlane.class.getClassLoader(),
				new Class<?>[]{LeaseControlPlane.class},
				(proxy, method, args) -> {
					if (method.getName().equals("electLeaderAndBumpTerm"))
						electCalled.set(true);
					try {
						return method.invoke(delegateSpyCp, args);
					} catch (InvocationTargetException e) {
						throw e.getCause();
					}
				});
		Assertions.assertThrows(IllegalArgumentException.class,
				() -> GlobalLeaseCoordinator.open(null, spyCp, null, "dep-r5-p22", 0, 1, "topo-1", 2000, 2000, 4),
				"R5 P2-2: Invalid reclaimTimeoutMs <= leaseDurationMs must throw before touching controlPlane");
		Assertions.assertFalse(electCalled.get(),
				"R5 P2-2: ControlPlane must NOT be touched when lease timeout validation fails");

		// 3. R5 P1-9: markClosedCleanlyAsync 失败后必须入队并在后续 tickReclaimTimeout 重试成功
		var closeAttempts = new AtomicInteger();
		var delegateFlakyCp = new InMemoryLeaseControlPlane();
		var flakyCloseCp = (LeaseControlPlane)Proxy.newProxyInstance(
				LeaseControlPlane.class.getClassLoader(),
				new Class<?>[]{LeaseControlPlane.class},
				(proxy, method, args) -> {
					if (method.getName().equals("markLeaseClosedCleanly") && closeAttempts.incrementAndGet() == 1)
						throw new RuntimeException("transient DB error on clean close");
					if (method.getName().equals("markLeasesClosedCleanly"))
						closeAttempts.incrementAndGet();
					try {
						return method.invoke(delegateFlakyCp, args);
					} catch (InvocationTargetException e) {
						throw e.getCause();
					}
				});
		var coordRetry = GlobalLeaseCoordinator.open(null, flakyCloseCp, null, "dep-r5-p19", 0, 1, "topo-1", 1000, 1500, 4);
		try {
			long ep = coordRetry.allocateEpochAndRegister(1, 1001L);
			coordRetry.markClosedCleanlySync(ep);
			Assertions.assertEquals(1, closeAttempts.get());
			// 重置退避时间以便立即触发重试
			writeField(coordRetry, "nextReconcileRetryBootNanos", 0L);
			coordRetry.tickReclaimTimeout();
			long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
			while (closeAttempts.get() < 2 && System.nanoTime() < deadline)
				Thread.sleep(20);
			Assertions.assertTrue(closeAttempts.get() >= 2,
					"R5 P1-9: Failed clean-close must be retried in background by tickReclaimTimeout");
		} finally {
			coordRetry.close();
		}

		// 4. R5 P1-1: Transaction.lockAndCheck(Procedure) 在多键校验期间遭遇 shareGen 递增必须返回 RedoAndReleaseLock
		int baseId = nextId.getAndAdd(1);
		String dbUrl = "lease_fence_r5_p11_" + baseId;
		var global = new GlobalCoordinatorServer();
		global.setShardMeta("dep-r5-p11-" + baseId, 0, 1, "127.0.0.1");
		global.start(InetAddress.getLoopbackAddress(), 0, globalConfigWithMemoryDb(dbUrl));
		try (var a = new Node(baseId, portOf(global), dbUrl)) {
			a.write(1L, 10);
			a.write(2L, 20);
			a.app.checkpointRun();
			var ga = (GlobalAgent)Objects.requireNonNull(a.app.getGlobalAgent());
			var invalidateMethod = GlobalAgent.class.getDeclaredMethod("invalidateAllShares");
			invalidateMethod.setAccessible(true);

			// 模拟在 Transaction.lockAndCheck 遍历第 1 键（只读 StateShare）与第 2 键（已持 StateModify 写入）之间发生热备切主（shareGen 递增）
			var assertCalls = new AtomicInteger();
			var bumped = new AtomicBoolean();
			var proc = a.app.newProcedure(() -> {
				a.table.get(1L);
				a.table.getOrAdd(2L).setInt_1(22);
				return Procedure.Success;
			}, "R5ShareGenSplit");
			var gaField = Application.class.getDeclaredField("globalAgent");
			gaField.setAccessible(true);
			var proxyGa = (Zeze.Transaction.IGlobalAgent)Proxy.newProxyInstance(
					Zeze.Transaction.IGlobalAgent.class.getClassLoader(),
					new Class<?>[]{Zeze.Transaction.IGlobalAgent.class},
					(proxy, method, args) -> {
						if (method.getName().equals("assertAllLeasesValidOrHalt")) {
							if (assertCalls.incrementAndGet() == 2 && bumped.compareAndSet(false, true))
								invalidateMethod.invoke(ga); // 第 1 键 StateShare 校验完后、第 2 键 StateModify 校验时触发热备切主
						}
						try {
							return method.invoke(ga, args);
						} catch (InvocationTargetException e) {
							throw e.getCause();
						}
					});
			gaField.set(a.app, proxyGa);
			var tx = Zeze.Transaction.Transaction.create(a.app.getLocks());
			try {
				var accessedField = Zeze.Transaction.Transaction.class.getDeclaredField("accessedRecords");
				accessedField.setAccessible(true);
				@SuppressWarnings("unchecked")
				var accessed = (java.util.TreeMap<Zeze.Transaction.TableKey, Zeze.Transaction.RecordAccessed>)accessedField.get(tx);

				var stateField = Zeze.Transaction.Record.class.getDeclaredField("state");
				stateField.setAccessible(true);
				var shareGenField = Zeze.Transaction.Record.class.getDeclaredField("shareGen");
				shareGenField.setAccessible(true);
				var tsField = Zeze.Transaction.Record.class.getDeclaredField("timestamp");
				tsField.setAccessible(true);

				int curGen = ga.getShareGen();
				var rec1 = new Zeze.Transaction.Record1<>(a.table, 1001L, null);
				var rec2 = new Zeze.Transaction.Record1<>(a.table, 1002L, null);
				stateField.setInt(rec1, GlobalCoordinatorConst.StateShare);
				shareGenField.setInt(rec1, curGen);
				stateField.setInt(rec2, GlobalCoordinatorConst.StateModify);
				shareGenField.setInt(rec2, curGen);

				var ra1 = new Zeze.Transaction.RecordAccessed(
						new Zeze.Transaction.AtomicTupleRecord<>(rec1, null, tsField.getLong(rec1)));
				var ra2 = new Zeze.Transaction.RecordAccessed(
						new Zeze.Transaction.AtomicTupleRecord<>(rec2, null, tsField.getLong(rec2)));
				writeField(ra2, "dirty", true);
				accessed.put(new Zeze.Transaction.TableKey(a.table.getId(), 1001L), ra1);
				accessed.put(new Zeze.Transaction.TableKey(a.table.getId(), 1002L), ra2);

				var lockAndCheckMethod = Zeze.Transaction.Transaction.class.getDeclaredMethod("lockAndCheck", Procedure.class);
				lockAndCheckMethod.setAccessible(true);
				var res = lockAndCheckMethod.invoke(tx, proc);
				Assertions.assertTrue(bumped.get(), "R5 P1-1: Second key validation must trigger shareGen bump");
				Assertions.assertEquals("RedoAndReleaseLock", res.toString(),
						"R5 P1-1: Multi-record lockAndCheck crossing shareGen bump must return RedoAndReleaseLock");
			} finally {
				gaField.set(a.app, ga);
				var unlockAll = Zeze.Transaction.Transaction.class.getDeclaredMethod("_unlock_start_", int.class, int.class);
				unlockAll.setAccessible(true);
				var holdLocksField = Zeze.Transaction.Transaction.class.getDeclaredField("holdLocks");
				holdLocksField.setAccessible(true);
				int held = ((java.util.List<?>)holdLocksField.get(tx)).size();
				if (held > 0)
					unlockAll.invoke(tx, 0, held);
				Zeze.Transaction.Transaction.destroy();
			}
		} finally {
			global.stop();
		}
	}

	@Test
	public void testRound6MixedDbPrimaryFailClosedBatchCleanClosePausedRevokeAndKeepAliveClose() throws Exception {
		Task.tryInitThreadPool();

		// 1. R6 P0-1: 混合持久化库 + Memory 库配置下绝不可把 Memory 选为控制面主库，也不能绕过 DisableOperates=true 的 fail-closed
		var memConf = new Config.DatabaseConf();
		memConf.setName("");
		memConf.setDatabaseType(Config.DbType.Memory);
		memConf.setDatabaseUrl("r6_mixed_mem_" + nextUrlSeq.getAndIncrement());
		var memDb = new DatabaseMemory(null, memConf);

		var disPersistConf = new Config.DatabaseConf();
		disPersistConf.setName("z_mysql");
		disPersistConf.setDatabaseType(Config.DbType.MySql);
		disPersistConf.setDatabaseUrl("jdbc:mysql://127.0.0.1:1/test");
		disPersistConf.setDisableOperates(true);
		var disPersistDb = new Database(null, disPersistConf) {
			@Override
			public Database.Table openTable(String name, int id) {
				throw new UnsupportedOperationException();
			}

			@Override
			public Transaction beginTransaction() {
				throw new UnsupportedOperationException();
			}
		};

		var enPersistConf = new Config.DatabaseConf();
		enPersistConf.setName("z_mysql_ok");
		enPersistConf.setDatabaseType(Config.DbType.MySql);
		enPersistConf.setDatabaseUrl("jdbc:mysql://127.0.0.1:1/ok");
		enPersistConf.setDisableOperates(false);
		var enPersistDb = new Database(null, enPersistConf) {
			@Override
			public boolean supportsLeaseFence() {
				return true;
			}

			@Override
			public void ensureLeaseFenceTable() {
			}

			@Override
			public Database.Table openTable(String name, int id) {
				throw new UnsupportedOperationException();
			}

			@Override
			public Transaction beginTransaction() {
				throw new UnsupportedOperationException();
			}
		};

		try {
			// Trigger B: 持久化库全部 DisableOperates=true 且存在 Memory("") 时，必须 fail-closed 抛 IllegalStateException
			Assertions.assertThrows(IllegalStateException.class,
					() -> GlobalLeaseCoordinator.open(null, null, List.of(memDb, disPersistDb),
							"dep-r6-p01-b", 0, 1, "topo-1", 1000, 1500, 4),
					"R6 P0-1: Mixed Memory + disabled persistent DB must fail-closed instead of picking Memory");

			// Trigger A: pickPrimaryDatabase 在混合 Memory("") + 持久化库("z_mysql_ok") 时必须选中持久化库
			var pickMethod = GlobalLeaseCoordinator.class.getDeclaredMethod(
					"pickPrimaryDatabase", java.util.Collection.class, String.class);
			pickMethod.setAccessible(true);
			Assertions.assertSame(enPersistDb, pickMethod.invoke(null, List.of(memDb, enPersistDb), ""),
					"R6 P0-1: pickPrimaryDatabase must prioritize persistent DB over Memory('')");

			// DatabaseLeaseControlPlane 构造硬断言：禁止 Memory 主库混合持久化栅栏库
			Assertions.assertThrows(IllegalStateException.class,
					() -> new DatabaseLeaseControlPlane(memDb, List.of(memDb, enPersistDb)),
					"R6 P0-1: DatabaseLeaseControlPlane must reject Memory primary alongside persistent fence DB");
		} finally {
			memDb.close();
		}

		// 2. R6 P2-2: 过小安全裕度 (<50ms) 必须拒绝
		Assertions.assertThrows(IllegalArgumentException.class,
				() -> GlobalLeaseCoordinator.open(null, new InMemoryLeaseControlPlane(), null,
						"dep-r6-p22", 0, 1, "topo-1", 1000, 1020, 4),
				"R6 P2-2: Tiny margin (<50ms) must be rejected by validateLeaseTimeouts");

		// 3. R6 P1-2: retryPendingCleanCloses 对多条积压 epoch 走单次批量 markLeasesClosedCleanly
		var batchCalls = new AtomicInteger();
		var singleCalls = new AtomicInteger();
		var failSingle = new AtomicBoolean(true);
		var delegateBatchCp = new InMemoryLeaseControlPlane();
		var batchSpyCp = (LeaseControlPlane)Proxy.newProxyInstance(
				LeaseControlPlane.class.getClassLoader(),
				new Class<?>[]{LeaseControlPlane.class},
				(proxy, method, args) -> {
					if (method.getName().equals("markLeaseClosedCleanly")) {
						singleCalls.incrementAndGet();
						if (failSingle.get())
							throw new RuntimeException("transient DB outage");
					} else if (method.getName().equals("markLeasesClosedCleanly")) {
						batchCalls.incrementAndGet();
					}
					try {
						return method.invoke(delegateBatchCp, args);
					} catch (InvocationTargetException e) {
						throw e.getCause();
					}
				});
		var coordBatch = GlobalLeaseCoordinator.open(null, batchSpyCp, null, "dep-r6-p12", 0, 1, "topo-1", 1000, 1500, 4);
		try {
			long ep1 = coordBatch.allocateEpochAndRegister(1, 101L);
			long ep2 = coordBatch.allocateEpochAndRegister(2, 102L);
			coordBatch.markClosedCleanlySync(ep1);
			coordBatch.markClosedCleanlySync(ep2);
			Assertions.assertEquals(2, singleCalls.get());
			failSingle.set(false);
			writeField(coordBatch, "nextReconcileRetryBootNanos", 0L);
			coordBatch.tickReclaimTimeout();
			long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
			while (batchCalls.get() < 1 && System.nanoTime() < deadline)
				Thread.sleep(20);
			Assertions.assertEquals(1, batchCalls.get(),
					"R6 P1-2: Multiple pending clean closes must drain in one batched markLeasesClosedCleanly call");
		} finally {
			coordBatch.close();
		}

		// 4. R6 P1-3, P1-6, P1-8:
		//    (a) 领导权过期（GC 停顿旧主）调用 freezeAndRevokeLease 必须返回 false 且不污染 localRevokedEpochs
		//    (b) activeClose=true 时 keepAlive 直接返回不触发误杀
		//    (c) markTaintedBeforeClose 在断链前同步发布 TAINTED_HALT 与 Long.MIN_VALUE 截止线
		int baseId = nextId.getAndAdd(1);
		String dbUrl = "lease_fence_r6_srv_" + baseId;
		var global = new GlobalCoordinatorServer();
		global.setShardMeta("dep-r6-srv-" + baseId, 0, 1, "127.0.0.1");
		global.start(InetAddress.getLoopbackAddress(), 0, globalConfigWithMemoryDb(dbUrl));
		try (var a = new Node(baseId, portOf(global), dbUrl)) {
			a.write(1L, 77);
			a.app.checkpointRun();
			var coord = (GlobalLeaseCoordinator)readField(global, "leaseCoordinator");
			@SuppressWarnings("unchecked")
			var sessions = (Zeze.Util.LongConcurrentHashMap<Object>)readField(global, "sessions");
			var holder = Objects.requireNonNull(sessions.get(baseId));
			long liveEpoch = (long)readField(holder, "permissionEpoch");

			// 模拟旧主领导权过期且 holder 看似超期
			var deadlineField = GlobalLeaseCoordinator.class.getDeclaredField("leaderLeaseDeadlineBootNanos");
			deadlineField.setAccessible(true);
			var deadlineAtomic = (java.util.concurrent.atomic.AtomicLong)deadlineField.get(coord);
			long savedDeadline = deadlineAtomic.get();
			long savedActiveBoot = (long)readField(holder, "activeBootNanos");
			deadlineAtomic.set(BootClock.bootTimeNanos() - TimeUnit.SECONDS.toNanos(1));
			writeField(holder, "activeBootNanos", savedActiveBoot - TimeUnit.MINUTES.toNanos(5));
			try {
				var freezeMethod = GlobalCoordinatorServer.class.getDeclaredMethod(
						"freezeAndRevokeLease", holder.getClass(), boolean.class, boolean.class, boolean.class);
				freezeMethod.setAccessible(true);
				boolean frozen = (boolean)freezeMethod.invoke(global, holder, false, true, true);
				Assertions.assertFalse(frozen,
						"R6 P1-3: GC-paused leader with expired authority MUST NOT freeze healthy holder");
				Assertions.assertFalse(coord.isEpochRevokedLocal(liveEpoch),
						"R6 P1-3: GC-paused leader MUST NOT poison localRevokedEpochs");
				Assertions.assertSame(holder, sessions.get(baseId));
			} finally {
				writeField(holder, "activeBootNanos", savedActiveBoot);
				deadlineAtomic.set(savedDeadline);
			}

			// 验证 R6 P1-6 & P1-8
			var ga = (GlobalAgent)Objects.requireNonNull(a.app.getGlobalAgent());
			var agentA = a.agent();
			writeField(agentA, "activeClose", true);
			try {
				agentA.keepAlive(); // 不应抛错或发送/触发停机误杀
				Assertions.assertEquals(0, a.haltExitCode.get());
			} finally {
				writeField(agentA, "activeClose", false);
			}
			var markBeforeClose = agentA.getClass().getDeclaredMethod("markTaintedBeforeClose");
			markBeforeClose.setAccessible(true);
			markBeforeClose.invoke(agentA);
			Assertions.assertEquals(GlobalAgent.LeaseState.TAINTED_HALT, agentA.getLeaseState());
			Assertions.assertTrue(ga.isAnyLeaseTainted());
			Assertions.assertEquals(Long.MIN_VALUE, ga.getMinLeaseDeadlineBootNanos(),
					"R6 P1-8: markTaintedBeforeClose must publish tainted state & Long.MIN_VALUE before socket close");
		} finally {
			global.stop();
		}
	}

	@Test
	public void testRound7NormalCloseGuardsAcquireExpiredAuthorityAndControlPlanePrimary() throws Exception {
		Task.tryInitThreadPool();

		// 1. R7 P2-3: DatabaseLeaseControlPlane 构造必须拒绝 localSingleProcess 主库，且始终将 primary 加入 fenceDatabases
		var localConf = new Config.DatabaseConf();
		localConf.setName("local_single");
		localConf.setDatabaseType(Config.DbType.RocksDb);
		localConf.setDatabaseUrl("local_single_dir");
		var localPrimaryDb = new Database(null, localConf) {
			@Override
			public boolean isLocalSingleProcess() {
				return true;
			}

			@Override
			public Database.Table openTable(String name, int id) {
				throw new UnsupportedOperationException();
			}

			@Override
			public Transaction beginTransaction() {
				throw new UnsupportedOperationException();
			}
		};
		var memA = new Config.DatabaseConf();
		memA.setName("mem_a");
		memA.setDatabaseType(Config.DbType.Memory);
		memA.setDatabaseUrl("r7_mem_a_" + nextUrlSeq.getAndIncrement());
		var memB = new Config.DatabaseConf();
		memB.setName("mem_b");
		memB.setDatabaseType(Config.DbType.Memory);
		memB.setDatabaseUrl("r7_mem_b_" + nextUrlSeq.getAndIncrement());
		var dbA = new DatabaseMemory(null, memA);
		var dbB = new DatabaseMemory(null, memB);
		try {
			Assertions.assertThrows(IllegalStateException.class,
					() -> new DatabaseLeaseControlPlane(localPrimaryDb, List.of(localPrimaryDb, dbA)),
					"R7 P2-3: DatabaseLeaseControlPlane must reject localSingleProcess primary");
			var cpMissingPrimary = new DatabaseLeaseControlPlane(dbA, List.of(dbB));
			@SuppressWarnings("unchecked")
			var fenceDbs = (List<Database>)readField(cpMissingPrimary, "fenceDatabases");
			Assertions.assertTrue(fenceDbs.contains(dbA) && fenceDbs.contains(dbB),
					"R7 P2-3: primaryDatabase must always be included in fenceDatabases");
		} finally {
			dbA.close();
			dbB.close();
		}

		// 2. R7 Finding 1: Async GlobalCoordinator processNormalClose 必须拦截 reclaimPending、失权旧主与已过期会话
		int baseId = nextId.getAndAdd(2);
		String dbUrl = "lease_fence_r7_nc_" + baseId;
		var global = new GlobalCoordinatorServer();
		global.setShardMeta("dep-r7-nc-" + baseId, 0, 1, "127.0.0.1");
		global.start(InetAddress.getLoopbackAddress(), 0, globalConfigWithMemoryDb(dbUrl));
		try (var a = new Node(baseId, portOf(global), dbUrl)) {
			a.write(1L, 11);
			a.app.checkpointRun();
			var coord = (GlobalLeaseCoordinator)readField(global, "leaseCoordinator");
			@SuppressWarnings("unchecked")
			var sessions = (Zeze.Util.LongConcurrentHashMap<Object>)readField(global, "sessions");
			var holder = Objects.requireNonNull(sessions.get(baseId));
			long liveEpoch = (long)readField(holder, "permissionEpoch");
			var server = (Zeze.Net.Service)readField(global, "server");
			var liveSocket = Objects.requireNonNull(server.GetSocket((long)readField(holder, "sessionId")));

			var procNormalClose = GlobalCoordinatorServer.class.getDeclaredMethod(
					"processNormalClose", Zeze.Services.GlobalCoordinator.NormalClose.class);
			procNormalClose.setAccessible(true);

			// 2a. reclaimPending=true 时必须拒绝并返回 GlobalReclaiming（严禁跳过 RECLAIM 提前退出）
			writeField(holder, "reclaimPending", true);
			try {
				var nc1 = new Zeze.Services.GlobalCoordinator.NormalClose() {
					@Override
					public void SendResult(Zeze.Net.Binary result) {
					}
				};
				nc1.setSender(liveSocket);
				procNormalClose.invoke(global, nc1);
				Assertions.assertEquals(GlobalCoordinatorConst.GlobalReclaiming, nc1.getResultCode(),
						"R7 F1: processNormalClose must return GlobalReclaiming when reclaimPending=true");
				Assertions.assertSame(holder, sessions.get(baseId));
			} finally {
				writeField(holder, "reclaimPending", false);
			}

			// 2b. 领导权失效时必须返回 GlobalNotLeader
			var deadlineField = GlobalLeaseCoordinator.class.getDeclaredField("leaderLeaseDeadlineBootNanos");
			deadlineField.setAccessible(true);
			var deadlineAtomic = (java.util.concurrent.atomic.AtomicLong)deadlineField.get(coord);
			long savedDeadline = deadlineAtomic.get();
			deadlineAtomic.set(BootClock.bootTimeNanos() - TimeUnit.SECONDS.toNanos(1));
			try {
				var nc2 = new Zeze.Services.GlobalCoordinator.NormalClose() {
					@Override
					public void SendResult(Zeze.Net.Binary result) {
					}
				};
				nc2.setSender(liveSocket);
				procNormalClose.invoke(global, nc2);
				Assertions.assertEquals(GlobalCoordinatorConst.GlobalNotLeader, nc2.getResultCode(),
						"R7 F1: processNormalClose on authority-lapsed GlobalCoordinator must return GlobalNotLeader");
				Assertions.assertSame(holder, sessions.get(baseId));
			} finally {
				deadlineAtomic.set(savedDeadline);
			}

			// 2c. 会话已过回收线时严禁走干净关闭跳过 DB 墓碑，必须转吊销并返回 SessionRevoked
			long savedActiveBoot = (long)readField(holder, "activeBootNanos");
			writeField(holder, "activeBootNanos", savedActiveBoot - TimeUnit.MINUTES.toNanos(5));
			try {
				var nc3 = new Zeze.Services.GlobalCoordinator.NormalClose() {
					@Override
					public void SendResult(Zeze.Net.Binary result) {
					}
				};
				nc3.setSender(liveSocket);
				procNormalClose.invoke(global, nc3);
				Assertions.assertEquals(GlobalCoordinatorConst.SessionRevoked, nc3.getResultCode(),
						"R7 F1: Expired session NormalClose must revoke & return SessionRevoked instead of clean close");
				Assertions.assertTrue(coord.isEpochRevokedLocal(liveEpoch),
						"R7 F1: Expired session NormalClose must mark epoch locally revoked");
			} finally {
				writeField(holder, "activeBootNanos", savedActiveBoot);
			}
		} finally {
			global.stop();
		}
	}

	@Test
	public void testFenceSlotCountShrinkOnFailoverStillFencesHighSlots() throws Exception {
		int seq = nextUrlSeq.getAndIncrement();

		// 1. DatabaseLeaseControlPlane（非 Raft）：旧主 64 槽位，新主缩容到 16 槽位，吊销必须覆盖高槽位 31
		String dbUrl = "lease_fence_shrink_db_" + seq;
		var dbConf = new Config.DatabaseConf();
		dbConf.setDatabaseType(Config.DbType.Memory);
		dbConf.setDatabaseUrl(dbUrl);
		var db = new DatabaseMemory(null, dbConf);
		try {
			var cp = new DatabaseLeaseControlPlane(db, List.of(db));
			String dep = "dep-shrink-db-" + seq;
			var e1 = cp.electLeaderAndBumpTerm(dep, 0, "127.0.0.1:5002", 1, 64);
			long ep1 = cp.allocateEpochAndRegisterLease(dep, 0, e1.globalTerm(), 101, 1001L, 64);

			db.activateFenceSlot(dep, ep1, 31);
			try (var tx = db.beginTransaction()) {
				db.checkAndAdvanceFence(tx, dep, ep1, 31, 1L);
				tx.commit();
			}

			// 新主以缩容后的 fenceSlotCount=16 接管并吊销 ep1
			var e2 = cp.electLeaderAndBumpTerm(dep, 0, "127.0.0.1:5002", 1, 16);
			cp.markLeaseRevokedAndFence(dep, 0, e2.globalTerm(), ep1, 16, false);

			Assertions.assertThrows(LeaseFence.FenceRejectedException.class, () -> {
				try (var tx = db.beginTransaction()) {
					db.checkAndAdvanceFence(tx, dep, ep1, 31, 2L);
					tx.commit();
				}
			}, "P0 #1: Shrinking FenceSlotCount 64->16 on failover must still fence high slot 31");

			// 2. DatabaseLeaseControlPlane（Raft 模式）：64 -> 16 同样必须覆盖高槽位 31
			String depRaft = "dep-shrink-raft-" + seq;
			var r1 = cp.electRaftLeader(depRaft, 0, 1, 1L, 64);
			long epRaft = cp.allocateEpochAndRegisterLease(depRaft, 0, r1.globalTerm(), 102, 1002L, 64);
			db.activateFenceSlot(depRaft, epRaft, 31);
			try (var tx = db.beginTransaction()) {
				db.checkAndAdvanceFence(tx, depRaft, epRaft, 31, 1L);
				tx.commit();
			}
			var r2 = cp.electRaftLeader(depRaft, 0, 1, 2L, 16);
			cp.markLeaseRevokedAndFence(depRaft, 0, r2.globalTerm(), epRaft, 16, false);
			Assertions.assertThrows(LeaseFence.FenceRejectedException.class, () -> {
				try (var tx = db.beginTransaction()) {
					db.checkAndAdvanceFence(tx, depRaft, epRaft, 31, 2L);
					tx.commit();
				}
			}, "P0 #1: Raft path shrinking FenceSlotCount 64->16 must still fence high slot 31");
		} finally {
			db.close();
		}

		// 3. InMemoryLeaseControlPlane：与 DatabaseLeaseControlPlane 共享 LeaseControlState 行为完全一致
		String memUrl = "lease_fence_shrink_mem_" + seq;
		var memConf = new Config.DatabaseConf();
		memConf.setDatabaseType(Config.DbType.Memory);
		memConf.setDatabaseUrl(memUrl);
		var memDb = new DatabaseMemory(null, memConf);
		try {
			var memCp = new InMemoryLeaseControlPlane(List.of(memDb));
			String dep = "dep-shrink-mem-" + seq;
			var e1 = memCp.electLeaderAndBumpTerm(dep, 0, "127.0.0.1:5002", 1, 64);
			long ep1 = memCp.allocateEpochAndRegisterLease(dep, 0, e1.globalTerm(), 201, 2001L, 64);
			memDb.activateFenceSlot(dep, ep1, 31);
			try (var tx = memDb.beginTransaction()) {
				memDb.checkAndAdvanceFence(tx, dep, ep1, 31, 1L);
				tx.commit();
			}
			var e2 = memCp.electLeaderAndBumpTerm(dep, 0, "127.0.0.1:5002", 1, 16);
			memCp.markLeaseRevokedAndFence(dep, 0, e2.globalTerm(), ep1, 16, false);
			Assertions.assertThrows(LeaseFence.FenceRejectedException.class, () -> {
				try (var tx = memDb.beginTransaction()) {
					memDb.checkAndAdvanceFence(tx, dep, ep1, 31, 2L);
					tx.commit();
				}
			}, "P0 #1: InMemoryLeaseControlPlane shrinking FenceSlotCount 64->16 must still fence high slot 31");
		} finally {
			memDb.close();
		}
	}

	@Test
	public void testLeaseControlStateDecodeShardTermAndMaxSlots() {
		var state = new LeaseControlState();
		state.electLeader(0, "h0,h1,h2", 3, 64);
		state.electLeader(1, "h0,h1,h2", 3, 16);
		state.electLeader(1, "h0,h1,h2", 3, 16);
		state.electLeader(2, "h0,h1,h2", 3, 32);
		long ep = state.allocateEpoch(1, 2L, 10, 100L, 48, 0L);
		state.markRevoked(1, 2L, ep, 16, false);

		var bb = Zeze.Serialize.ByteBuffer.Allocate();
		state.encode(bb);
		byte[] encoded = bb.Copy();

		var decoded = new LeaseControlState();
		decoded.decode(Zeze.Serialize.ByteBuffer.Wrap(encoded));
		Assertions.assertEquals(64, decoded.effectiveSlots(16),
				"maxFenceSlotCount must be monotonically persisted across encode/decode");
		Assertions.assertEquals(decoded.currentTerm(0),
				LeaseControlState.decodeShardTerm(Zeze.Serialize.ByteBuffer.Wrap(encoded), 0));
		Assertions.assertEquals(decoded.currentTerm(1),
				LeaseControlState.decodeShardTerm(Zeze.Serialize.ByteBuffer.Wrap(encoded), 1));
		Assertions.assertEquals(decoded.currentTerm(2),
				LeaseControlState.decodeShardTerm(Zeze.Serialize.ByteBuffer.Wrap(encoded), 2));
		Assertions.assertEquals(0L,
				LeaseControlState.decodeShardTerm(Zeze.Serialize.ByteBuffer.Wrap(encoded), 99));
		Assertions.assertTrue(decoded.isRevoked(ep));
	}

	@Test
	public void largeReclaimCountsEachEpochOnceAcrossCompletionAndClose() throws Exception {
		Task.tryInitThreadPool();
		String dep = "dep-bulk-reclaim-" + nextUrlSeq.getAndIncrement();
		var cp = new InMemoryLeaseControlPlane();
		var seed = GlobalLeaseCoordinator.open(null, cp, null, dep, 0, 1, "topo", 30_000, 120_000, 4);
		var epochs = new long[8192];
		try {
			for (int i = 0; i < epochs.length; i++)
				epochs[i] = seed.allocateEpochAndRegister(i + 1, i + 101L);
		} finally {
			seed.close();
		}
		var coord = GlobalLeaseCoordinator.open(null, cp, null, dep, 0, 1, "topo", 30_000, 120_000, 4);
		try {
			var count = (AtomicInteger)readField(coord, "pendingReclaims");
			Assertions.assertEquals(epochs.length, count.get());
			int last = epochs.length - 1;
			for (int i = 0; i < last - 2; i++)
				Assertions.assertTrue(coord.tryCompleteReclaim(epochs[i]));
			Assertions.assertFalse(coord.tryCompleteReclaim(epochs[0]));
			Assertions.assertEquals(3, count.get());
			Assertions.assertTrue(coord.markClosedCleanlySync(epochs[last - 2]));
			coord.markClosedCleanlyAsync(epochs[last - 1]);
			coord.markClosedCleanlyAsync(epochs[last - 1]);
			Assertions.assertEquals(1, count.get());
			Assertions.assertTrue(coord.isReclaiming());
			try (var workers = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
				var one = workers.submit(() -> coord.tryCompleteReclaim(epochs[last]));
				var two = workers.submit(() -> coord.tryCompleteReclaim(epochs[last]));
				Assertions.assertNotEquals(one.get(5, TimeUnit.SECONDS), two.get(5, TimeUnit.SECONDS));
			}
			Assertions.assertEquals(0, count.get());
			Assertions.assertFalse(coord.isReclaiming());
		} finally {
			coord.close();
		}
	}

	@Test
	public void failedRevokeDoesNotBlockOtherEpochsOrCleanClose() throws Exception {
		Task.tryInitThreadPool();
		String dep = "dep-revoke-" + nextUrlSeq.getAndIncrement();
		var inner = new InMemoryLeaseControlPlane();
		var blocked = new java.util.concurrent.atomic.AtomicLong();
		var failed = new java.util.concurrent.CountDownLatch(1);
		var released = new java.util.concurrent.CountDownLatch(1);
		var recovered = new java.util.concurrent.CountDownLatch(1);
		var closed = new java.util.concurrent.CountDownLatch(1);
		var proxyCp = (LeaseControlPlane)Proxy.newProxyInstance(LeaseControlPlane.class.getClassLoader(),
				new Class<?>[]{LeaseControlPlane.class}, (proxy, method, args) -> {
					if (method.getName().equals("markLeaseRevokedAndFence") && (long)args[3] == blocked.get()) {
						failed.countDown();
						throw new IllegalStateException("one epoch unavailable");
					}
					var result = method.invoke(inner, args);
					if (method.getName().equals("markLeasesClosedCleanly"))
						closed.countDown();
					return result;
				});
		var coord = GlobalLeaseCoordinator.open(null, proxyCp, null, dep, 0, 1, "topo", 30_000, 35_000, 16);
		try {
			long first = coord.allocateEpochAndRegister(1, 101);
			long second = coord.allocateEpochAndRegister(2, 102);
			long third = coord.allocateEpochAndRegister(3, 103);
			blocked.set(first);
			coord.revokeAndScheduleRelease(first, true, 0, recovered::countDown);
			Assertions.assertTrue(failed.await(3, TimeUnit.SECONDS));
			coord.revokeAndScheduleRelease(second, true, 0, released::countDown);
			coord.markClosedCleanlyAsync(third);
			Assertions.assertTrue(released.await(3, TimeUnit.SECONDS));
			Assertions.assertTrue(closed.await(3, TimeUnit.SECONDS));
			Assertions.assertEquals(1, recovered.getCount());
			var remaining = inner.listShardActiveLeases(dep, 0);
			Assertions.assertEquals(1, remaining.size());
			Assertions.assertEquals(first, remaining.getFirst().permissionEpoch());
			blocked.set(0);
			long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
			while (!recovered.await(20, TimeUnit.MILLISECONDS) && System.nanoTime() < deadline)
				coord.tickReclaimTimeout();
			Assertions.assertEquals(0, recovered.getCount());
			Assertions.assertTrue(inner.listShardActiveLeases(dep, 0).isEmpty());
		} finally {
			coord.close();
		}
	}

	@Test
	public void testR8AuditRegressions() throws Exception {
		Task.tryInitThreadPool();
		int seq = nextUrlSeq.getAndIncrement();

		// 1. maxSlots=0 分配后缩容到 16 仍必须按 DEFAULT_SLOT_COUNT 吊销槽位 31
		String dbUrl = "lease_fence_r8_f1_" + seq;
		var dbConf = new Config.DatabaseConf();
		dbConf.setDatabaseType(Config.DbType.Memory);
		dbConf.setDatabaseUrl(dbUrl);
		var db = new DatabaseMemory(null, dbConf);
		try {
			var cp = new DatabaseLeaseControlPlane(db, List.of(db));
			String dep = "dep-r8-f1-" + seq;
			var rSnap = cp.electRaftLeader(dep, 0, 1, 1L, 0);
			long epDefault = cp.allocateEpochAndRegisterLease(dep, 0, rSnap.globalTerm(), 301, 3001L, 0);
			db.activateFenceSlot(dep, epDefault, 31);
			try (var tx = db.beginTransaction()) {
				db.checkAndAdvanceFence(tx, dep, epDefault, 31, 1L);
				tx.commit();
			}
			cp.markLeaseRevokedAndFence(dep, 0, rSnap.globalTerm(), epDefault, 16, false);
			Assertions.assertThrows(LeaseFence.FenceRejectedException.class, () -> {
				try (var tx = db.beginTransaction()) {
					db.checkAndAdvanceFence(tx, dep, epDefault, 31, 2L);
					tx.commit();
				}
			}, "R8 F1b: Default maxSlots=0 must record DEFAULT_SLOT_COUNT");

			// 2. R8 F7: topologySpec="" 且 shardCount=0 与 shardCount=1 必须生成一致 topoHash，不误触发拓扑变更吊销
			String depTopo = "dep-r8-topo-" + seq;
			var coord0 = GlobalLeaseCoordinator.open(null, cp, List.of(db), depTopo, 0, 0, "", 30_000, 35_000, 16);
			long epKeep = coord0.allocateEpochAndRegister(401, 4001L);
			coord0.close();
			var coord1 = GlobalLeaseCoordinator.open(null, cp, List.of(db), depTopo, 0, 1, "", 30_000, 35_000, 16);
			try {
				Assertions.assertFalse(coord1.isEpochRevokedLocal(epKeep),
						"R8 F7: Clamped shardCount 0->1 with empty topologySpec must NOT trigger topologyChanged revocation");
				Assertions.assertNotNull(coord1.lookupPendingReclaim(401, 4001L, epKeep),
						"R8 F7: Active lease must remain reclaimable across shardCount 0->1 restart");
			} finally {
				coord1.close();
			}

			// 3. DB 整体故障时限制单轮失败次数，下一轮从未处理的 epoch 继续。
			var revokeAttempts = new java.util.ArrayList<Long>();
			var depBackoff = "dep-r8-backoff-" + seq;
			var cpInner = new InMemoryLeaseControlPlane(List.of(db));
			var coordSeed = GlobalLeaseCoordinator.open(null, cpInner, List.of(db),
					depBackoff, 0, 1, "topo-b", 30_000, 35_000, 16);
			for (int i = 1; i <= 17; i++)
				coordSeed.allocateEpochAndRegister(500 + i, 5000L + i);
			coordSeed.close();
			var failingCp = (LeaseControlPlane)Proxy.newProxyInstance(
					LeaseControlPlane.class.getClassLoader(),
					new Class<?>[]{LeaseControlPlane.class},
					(proxy, method, args) -> {
						if (method.getName().equals("markLeaseRevokedAndFence")) {
							revokeAttempts.add((Long)args[3]);
							throw new RuntimeException("simulated DB outage");
						}
						return method.invoke(cpInner, args);
					});
			var coordBackoff = GlobalLeaseCoordinator.open(null, failingCp, List.of(db),
					depBackoff, 0, 1, "topo-b", 30_000, 35_000, 16);
			try {
				long beforeTick = BootClock.bootTimeNanos();
				writeField(coordBackoff, "reclaimDeadlineBootNanos", beforeTick - 1L);
				var reconcile = GlobalLeaseCoordinator.class.getDeclaredMethod("reconcileOnce");
				reconcile.setAccessible(true);
				reconcile.invoke(coordBackoff);
				Assertions.assertEquals(16, revokeAttempts.size());
				reconcile.invoke(coordBackoff);
				Assertions.assertEquals(17, revokeAttempts.size());
				Assertions.assertEquals(17, new java.util.HashSet<>(revokeAttempts).size());
				var entries = (java.util.Map<?, ?>)readField(coordBackoff, "trackedEpochs");
				for (var entry : entries.values()) {
					Assertions.assertTrue((long)readField(entry, "nextRevokeRetryBootNanos") > beforeTick);
					writeField(entry, "nextRevokeRetryBootNanos", Long.MAX_VALUE);
				}
				reconcile.invoke(coordBackoff);
				Assertions.assertEquals(17, revokeAttempts.size());
			} finally {
				coordBackoff.close();
			}
		} finally {
			db.close();
		}

		// 4. R8 F14: GlobalAgentBase.assertLeaseValidOrHalt 必须在未绑定态前拦截 TAINTED_HALT
		var haltCode = new AtomicInteger();
		var cfg = globalConfigWithMemoryDb("lease_fence_r8_f14_" + seq);
		cfg.setServerId(nextId.getAndIncrement());
		cfg.setServiceManager("disable");
		var app = new Application("r8-f14-app", cfg);
		app.setHaltHandlerForTest(code -> {
			haltCode.set(code);
			throw new Application.LeaseHaltedError(code, "halted-" + code);
		});
		var unboundAgent = new Zeze.Transaction.GlobalAgentBase(app) {
			@Override
			public void keepAlive() {
			}
		};
		Assertions.assertFalse(unboundAgent.isLeaseBound());
		unboundAgent.markTaintedNoHalt();
		Assertions.assertThrows(Application.LeaseHaltedError.class, unboundAgent::assertLeaseValidOrHalt,
				"R8 F14: assertLeaseValidOrHalt must halt on TAINTED_HALT even when unbound");
		Assertions.assertEquals(44001, haltCode.get());
	}

	@Test
	public void testR9AuditRegressions() throws Exception {
		Task.tryInitThreadPool();
		int seq = nextUrlSeq.getAndIncrement();
		String dbUrl = "lease_fence_r9_" + seq;
		var dbConf = new Config.DatabaseConf();
		dbConf.setDatabaseType(Config.DbType.Memory);
		dbConf.setDatabaseUrl(dbUrl);
		var db = new DatabaseMemory(null, dbConf);
		try {
			// 1. R9 F2: 失权旧主（isLeaderAuthorityValid==false）的 expireReclaims / notifyExitedInstance
			//    严禁冻结并污染 localRevokedEpochs，防止误杀健康 GS
			String depF2 = "dep-r9-f2-" + seq;
			var cpMem = new InMemoryLeaseControlPlane(List.of(db));
			var cSeed = GlobalLeaseCoordinator.open(null, cpMem, List.of(db), depF2, 0, 1, "topo-f2", 30_000, 35_000, 16);
			long epHealthy = cSeed.allocateEpochAndRegister(601, 6001L);
			cSeed.close();
			var cStale = GlobalLeaseCoordinator.open(null, cpMem, List.of(db), depF2, 0, 1, "topo-f2", 30_000, 35_000, 16);
			try {
				var deadlineField = GlobalLeaseCoordinator.class.getDeclaredField("leaderLeaseDeadlineBootNanos");
				deadlineField.setAccessible(true);
				((java.util.concurrent.atomic.AtomicLong)deadlineField.get(cStale))
						.set(BootClock.bootTimeNanos() - TimeUnit.SECONDS.toNanos(1));
				writeField(cStale, "reclaimDeadlineBootNanos", BootClock.bootTimeNanos() - 1L);
				cStale.tickReclaimTimeout();
				cStale.notifyExitedInstance(6001L);
				Assertions.assertFalse(cStale.isEpochRevokedLocal(epHealthy),
						"R9 F2: Authority-lapsed GlobalCoordinator must NOT pollute localRevokedEpochs on expireReclaims/notifyExitedInstance");
				Assertions.assertTrue(cStale.isReclaimPending(epHealthy),
						"R9 F2: Authority-lapsed GlobalCoordinator must keep pending reclaim entry in RECLAIM_PENDING");
			} finally {
				cStale.close();
			}

			// 2. R9 F10: Reconciler 遇 DB 吊销失败熔断必须保持 trackedEpochs 中的条目并禁止清隔离标记
			String depF10 = "dep-r9-f10-" + seq;
			var clearQuarantineCalls = new AtomicInteger();
			var cpQ = new InMemoryLeaseControlPlane(List.of(db));
			var cqSeed = GlobalLeaseCoordinator.open(null, cpQ, List.of(db), depF10, 0, 1, "topo-f10", 30_000, 35_000, 16);
			long epFail = cqSeed.allocateEpochAndRegister(611, 6101L);
			cqSeed.close();
			var failingCpQ = (LeaseControlPlane)Proxy.newProxyInstance(
					LeaseControlPlane.class.getClassLoader(),
					new Class<?>[]{LeaseControlPlane.class},
					(proxy, method, args) -> {
						if (method.getName().equals("markLeaseRevokedAndFence"))
							throw new RuntimeException("simulated DB outage");
						if (method.getName().equals("clearShardQuarantine"))
							clearQuarantineCalls.incrementAndGet();
						return method.invoke(cpQ, args);
					});
			var cqCoord = GlobalLeaseCoordinator.open(null, failingCpQ, List.of(db),
					depF10, 0, 1, "topo-f10", 30_000, 35_000, 16);
			try {
				writeField(cqCoord, "startupQuarantined", true);
				writeField(cqCoord, "reclaimDeadlineBootNanos", BootClock.bootTimeNanos() - 1L);
				cqCoord.tickReclaimTimeout();
				var running = (AtomicBoolean)readField(cqCoord, "reconcilerRunning");
				long waitUntil = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
				while (running.get() && System.nanoTime() < waitUntil) {
					Thread.sleep(20);
				}
				Assertions.assertFalse(running.get());
				Assertions.assertEquals(0, clearQuarantineCalls.get(),
						"R9 F10: Failed revoke must NOT clear shard quarantine while RECLAIM is still active");
				Assertions.assertTrue(cqCoord.isReclaiming(),
						"R9 F10: Must remain in RECLAIM after DB revoke failure");
				@SuppressWarnings("unchecked")
				var tracked = (java.util.Map<Long, ?>)readField(cqCoord, "trackedEpochs");
				Assertions.assertTrue(tracked.containsKey(epFail),
						"R9 F10: failed epoch must remain in trackedEpochs for retry");
				Assertions.assertTrue((long)readField(tracked.get(epFail), "nextRevokeRetryBootNanos") > 0);
			} finally {
				cqCoord.close();
			}

			// 3. R9 F11: DatabaseLeaseControlPlane.gcRevokedFencesInternal 必须持久化推进 revokedWatermark 并收敛 revokedEpochs
			String depF11 = "dep-r9-f11-" + seq;
			var dbCp = new DatabaseLeaseControlPlane(db, List.of(db));
			var snap = dbCp.electLeaderAndBumpTerm(depF11, 0, "topo-f11", 1, 16);
			long e1 = dbCp.allocateEpochAndRegisterLease(depF11, 0, snap.globalTerm(), 701, 7001L, 16);
			long e2 = dbCp.allocateEpochAndRegisterLease(depF11, 0, snap.globalTerm(), 702, 7002L, 16);
			long e3 = dbCp.allocateEpochAndRegisterLease(depF11, 0, snap.globalTerm(), 703, 7003L, 16);
			dbCp.markLeaseRevokedAndFence(depF11, 0, snap.globalTerm(), e1, 16, false);
			dbCp.markLeaseRevokedAndFence(depF11, 0, snap.globalTerm(), e2, 16, false);
			long wm = dbCp.gcRevokedFences(depF11, 0, snap.globalTerm(), 16);
			Assertions.assertEquals(e2, wm);
			var snapAfterGc = dbCp.electLeaderAndBumpTerm(depF11, 0, "topo-f11", 1, 16);
			Assertions.assertEquals(e2, snapAfterGc.revokedWatermark(),
					"R9 F11: DatabaseLeaseControlPlane GC must persist revokedWatermark");
			Assertions.assertTrue(snapAfterGc.revokedEpochs().isEmpty(),
					"R9 F11: Persisted revokedEpochs <= revokedWatermark must be pruned after GC");
			Assertions.assertEquals(1, snapAfterGc.shardActiveLeases().size());
			Assertions.assertEquals(e3, snapAfterGc.shardActiveLeases().getFirst().permissionEpoch());

			// 4. R9 F1: DatabaseMongoDb.OperatesMongoDb 在副本集拓扑下必须强制 MAJORITY 写、PRIMARY 读与 LINEARIZABLE 读
			var mockClient = org.mockito.Mockito.mock(com.mongodb.client.MongoClient.class);
			var mockMongoDb = org.mockito.Mockito.mock(com.mongodb.client.MongoDatabase.class);
			@SuppressWarnings("unchecked")
			var mockCol = (com.mongodb.client.MongoCollection<org.bson.Document>)
					org.mockito.Mockito.mock(com.mongodb.client.MongoCollection.class);
			@SuppressWarnings("unchecked")
			var mockFind = (com.mongodb.client.FindIterable<org.bson.Document>)
					org.mockito.Mockito.mock(com.mongodb.client.FindIterable.class);
			org.mockito.Mockito.when(mockClient.getDatabase(org.mockito.ArgumentMatchers.anyString()))
					.thenReturn(mockMongoDb);
			org.mockito.Mockito.when(mockClient.getClusterDescription()).thenReturn(
					new com.mongodb.connection.ClusterDescription(
							com.mongodb.connection.ClusterConnectionMode.MULTIPLE,
							com.mongodb.connection.ClusterType.REPLICA_SET,
							List.of()));
			org.mockito.Mockito.when(mockMongoDb.getCollection(org.mockito.ArgumentMatchers.anyString()))
					.thenReturn(mockCol);
			org.mockito.Mockito.when(mockCol.withWriteConcern(org.mockito.ArgumentMatchers.any()))
					.thenReturn(mockCol);
			org.mockito.Mockito.when(mockCol.withReadPreference(org.mockito.ArgumentMatchers.any()))
					.thenReturn(mockCol);
			org.mockito.Mockito.when(mockCol.withReadConcern(org.mockito.ArgumentMatchers.any()))
					.thenReturn(mockCol);
			org.mockito.Mockito.when(mockCol.find(org.mockito.ArgumentMatchers.any(org.bson.conversions.Bson.class)))
					.thenReturn(mockFind);
			org.mockito.Mockito.when(mockFind.first()).thenReturn(null);

			var mongoConf = new Config.DatabaseConf();
			mongoConf.setDatabaseType(Config.DbType.MongoDb);
			mongoConf.setDatabaseUrl("mongodb://127.0.0.1:27017/zeze_test");
			var mongoCtor = Zeze.Transaction.DatabaseMongoDb.class.getDeclaredConstructor(
					Application.class, Config.DatabaseConf.class, com.mongodb.client.MongoClient.class);
			mongoCtor.setAccessible(true);
			var mongoDb = mongoCtor.newInstance(null, mongoConf, mockClient);
			mongoDb.start();
			try {
				mongoDb.requireDirectOperates().getDataWithVersion(Zeze.Serialize.ByteBuffer.Wrap(new byte[]{1, 2, 3}));
				org.mockito.Mockito.verify(mockCol, org.mockito.Mockito.atLeastOnce())
						.withWriteConcern(com.mongodb.WriteConcern.MAJORITY);
				org.mockito.Mockito.verify(mockCol, org.mockito.Mockito.atLeastOnce())
						.withReadPreference(com.mongodb.ReadPreference.primary());
				org.mockito.Mockito.verify(mockCol, org.mockito.Mockito.atLeastOnce())
						.withReadConcern(com.mongodb.ReadConcern.LINEARIZABLE);
			} finally {
				mongoDb.close();
			}

			// 5. R9 F6: GlobalAgent.Agent.connect() 在 TAINTED_HALT 时必须抛 LeaseHaltedError 而非 IllegalStateException
			var cfgF6 = globalConfigWithMemoryDb("lease_fence_r9_f6_" + seq);
			cfgF6.setServerId(nextId.getAndIncrement());
			cfgF6.setServiceManager("disable");
			var appF6 = new Application("r9-f6-app", cfgF6);
			appF6.setHaltHandlerForTest(code -> {
				throw new Application.LeaseHaltedError(code, "halted-" + code);
			});
			var gaF6 = new GlobalAgent(appF6, new String[]{"127.0.0.1"}, 1);
			gaF6.getAgents()[0].markTaintedNoHalt();
			Assertions.assertThrows(Application.LeaseHaltedError.class, () -> gaF6.getAgents()[0].connect(),
					"R9 F6: GlobalAgent.Agent.connect() must throw LeaseHaltedError when tainted");
		} finally {
			db.close();
		}
	}

	@Test
	public void testR10AuditRegressions() throws Exception {
		Task.tryInitThreadPool();
		int seq = nextUrlSeq.getAndIncrement();
		String dbUrl = "lease_fence_r10_" + seq;
		var dbConf = new Config.DatabaseConf();
		dbConf.setDatabaseType(Config.DbType.Memory);
		dbConf.setDatabaseUrl(dbUrl);
		var db = new DatabaseMemory(null, dbConf);
		try {
			var cpMem = new InMemoryLeaseControlPlane(List.of(db));

			// 1. R10 F1 (Mode 1A): onReclaimFreeze 冻结并短暂失权后恢复，Reconciler 必须完成吊销、执行释锁回调并退出 RECLAIM
			String dep1A = "dep-r10-f1a-" + seq;
			var seed1A = GlobalLeaseCoordinator.open(null, cpMem, List.of(db), dep1A, 0, 1, "topo-1a", 30_000, 35_000, 16);
			long ep1A = seed1A.allocateEpochAndRegister(801, 8001L);
			seed1A.close();
			var coord1A = GlobalLeaseCoordinator.open(null, cpMem, List.of(db), dep1A, 0, 1, "topo-1a", 30_000, 35_000, 16);
			try {
				var deadlineField = GlobalLeaseCoordinator.class.getDeclaredField("leaderLeaseDeadlineBootNanos");
				deadlineField.setAccessible(true);
				var deadlineAtomic = (java.util.concurrent.atomic.AtomicLong)deadlineField.get(coord1A);
				var lapseOnce = new AtomicBoolean(true);
				var afterCommitted = new AtomicBoolean(false);
				coord1A.setOnReclaimFreeze((sid, ep) -> {
					if (lapseOnce.compareAndSet(true, false)) {
						deadlineAtomic.set(BootClock.bootTimeNanos() - TimeUnit.SECONDS.toNanos(1));
						return null; // 模拟冻结前瞬态失权拒绝
					}
					coord1A.markLocalRevoked(ep);
					return () -> afterCommitted.set(true);
				});

				writeField(coord1A, "reclaimDeadlineBootNanos", BootClock.bootTimeNanos() - 1L);
				coord1A.tickReclaimTimeout();
				var running1A = (AtomicBoolean)readField(coord1A, "reconcilerRunning");
				long wait1 = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
				while ((running1A.get() || lapseOnce.get()) && System.nanoTime() < wait1)
					Thread.sleep(10);
				Assertions.assertTrue(coord1A.isReclaimPending(ep1A),
						"R10 F1a: Transient authority lapse must keep pending reclaim entry in RECLAIM_PENDING");
				Assertions.assertTrue(coord1A.isReclaiming());

				// 恢复领导权 -> 下一次 tick 必须完成 DB 吊销、触发释锁回调并退出 RECLAIM
				deadlineAtomic.set(BootClock.bootTimeNanos() + TimeUnit.SECONDS.toNanos(10));
				coord1A.tickReclaimTimeout();
				long wait2 = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
				while (coord1A.isReclaiming() && System.nanoTime() < wait2)
					Thread.sleep(10);
				Assertions.assertFalse(coord1A.isReclaiming(),
						"R10 F1a: Shard must recover from transient lapse and exit RECLAIM cleanly");
				Assertions.assertTrue(afterCommitted.get(),
						"R10 F1a: onReleased callback must fire after recovery");
				Assertions.assertTrue(coord1A.isEpochRevoked(ep1A));
			} finally {
				coord1A.close();
			}

			// 2. R10 F1 (Mode 1B): onReclaimFreeze 返回 null（瞬态失权拒绝冻结），条目必须保持 RECLAIM_PENDING 且不污染本地吊销缓存
			String dep1B = "dep-r10-f1b-" + seq;
			var seed1B = GlobalLeaseCoordinator.open(null, cpMem, List.of(db), dep1B, 0, 1, "topo-1b", 30_000, 35_000, 16);
			long ep1B = seed1B.allocateEpochAndRegister(802, 8002L);
			seed1B.close();
			var coord1B = GlobalLeaseCoordinator.open(null, cpMem, List.of(db), dep1B, 0, 1, "topo-1b", 30_000, 35_000, 16);
			try {
				var cbCalls = new AtomicInteger();
				coord1B.setOnReclaimFreeze((sid, ep) -> {
					cbCalls.incrementAndGet();
					return null;
				});
				writeField(coord1B, "reclaimDeadlineBootNanos", BootClock.bootTimeNanos() - 1L);
				coord1B.tickReclaimTimeout();
				var running1B = (AtomicBoolean)readField(coord1B, "reconcilerRunning");
				long wait = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
				while ((running1B.get() || cbCalls.get() == 0) && System.nanoTime() < wait)
					Thread.sleep(10);
				Assertions.assertTrue(coord1B.isReclaiming(),
						"R10 F1b: Aborted freeze (null) must NOT exit RECLAIM");
				Assertions.assertTrue(coord1B.isReclaimPending(ep1B),
						"R10 F1b: Aborted freeze must stay in RECLAIM_PENDING");
				Assertions.assertNotNull(coord1B.lookupPendingReclaim(802, 8002L, ep1B),
						"R10 F1b: Entry must remain MATCHED in RECLAIM_PENDING");
				Assertions.assertFalse(coord1B.isEpochRevokedLocal(ep1B),
						"R10 F1b: Aborted freeze must NOT pollute localRevokedEpochs");
			} finally {
				coord1B.close();
			}

			// 3. R10 F5 & F9: DatabaseMongoDb 在 LOAD_BALANCED 拓扑下强制 LINEARIZABLE 读，
			//    且 fenceCollection 与 TableMongoDb 均强制 ReadPreference.primary()
			var mockClient = org.mockito.Mockito.mock(com.mongodb.client.MongoClient.class);
			var mockMongoDb = org.mockito.Mockito.mock(com.mongodb.client.MongoDatabase.class);
			@SuppressWarnings("unchecked")
			var mockCol = (com.mongodb.client.MongoCollection<org.bson.Document>)
					org.mockito.Mockito.mock(com.mongodb.client.MongoCollection.class);
			@SuppressWarnings("unchecked")
			var mockFind = (com.mongodb.client.FindIterable<org.bson.Document>)
					org.mockito.Mockito.mock(com.mongodb.client.FindIterable.class);
			org.mockito.Mockito.when(mockClient.getDatabase(org.mockito.ArgumentMatchers.anyString()))
					.thenReturn(mockMongoDb);
			org.mockito.Mockito.when(mockClient.getClusterDescription()).thenReturn(
					new com.mongodb.connection.ClusterDescription(
							com.mongodb.connection.ClusterConnectionMode.LOAD_BALANCED,
							com.mongodb.connection.ClusterType.LOAD_BALANCED,
							List.of()));
			org.mockito.Mockito.when(mockMongoDb.getCollection(org.mockito.ArgumentMatchers.anyString()))
					.thenReturn(mockCol);
			org.mockito.Mockito.when(mockCol.withWriteConcern(org.mockito.ArgumentMatchers.any()))
					.thenReturn(mockCol);
			org.mockito.Mockito.when(mockCol.withReadPreference(org.mockito.ArgumentMatchers.any()))
					.thenReturn(mockCol);
			org.mockito.Mockito.when(mockCol.withReadConcern(org.mockito.ArgumentMatchers.any()))
					.thenReturn(mockCol);
			org.mockito.Mockito.when(mockCol.find(org.mockito.ArgumentMatchers.any(org.bson.conversions.Bson.class)))
					.thenReturn(mockFind);
			org.mockito.Mockito.when(mockFind.first()).thenReturn(null);

			var mongoConf = new Config.DatabaseConf();
			mongoConf.setDatabaseType(Config.DbType.MongoDb);
			mongoConf.setDatabaseUrl("mongodb://127.0.0.1:27017/zeze_lb");
			var mongoCtor = Zeze.Transaction.DatabaseMongoDb.class.getDeclaredConstructor(
					Application.class, Config.DatabaseConf.class, com.mongodb.client.MongoClient.class);
			mongoCtor.setAccessible(true);
			var mongoDb = mongoCtor.newInstance(null, mongoConf, mockClient);
			mongoDb.start();
			try {
				mongoDb.requireDirectOperates().getDataWithVersion(Zeze.Serialize.ByteBuffer.Wrap(new byte[]{7}));
				mongoDb.ensureLeaseFenceTable();
				org.mockito.Mockito.verify(mockCol, org.mockito.Mockito.atLeastOnce())
						.withReadConcern(com.mongodb.ReadConcern.LINEARIZABLE);
				// TableMongoDb(schemas) + OperatesMongoDb(controlCollection) + fenceCollection 均须设 ReadPreference.primary()
				org.mockito.Mockito.verify(mockCol, org.mockito.Mockito.atLeast(3))
						.withReadPreference(com.mongodb.ReadPreference.primary());
			} finally {
				mongoDb.close();
			}
		} finally {
			db.close();
		}
	}

	@Test
	void testLeaseFenceReadLeaseAndControlPlaneGuardContracts() throws Exception {
		Task.tryInitThreadPool();
		int seq = nextUrlSeq.getAndIncrement();
		var memDbConf = new Config.DatabaseConf();
		memDbConf.setDatabaseType(Config.DbType.Memory);
		memDbConf.setDatabaseUrl("lease_fence_r11_guards_" + seq);
		var db = new DatabaseMemory(null, memDbConf);
		try {
			var cpMem = new InMemoryLeaseControlPlane(List.of(db));

			// 1. onReclaimFreeze 拒绝冻结时条目保持 RECLAIM_PENDING，健康 GS 仍可原子完成 RECLAIM
			String depRev = "dep-reclaim-retry-" + seq;
			var seed = GlobalLeaseCoordinator.open(null, cpMem, List.of(db), depRev, 0, 1, "topo-rev", 30_000, 35_000, 16);
			long epRev = seed.allocateEpochAndRegister(901, 9001L);
			seed.close();
			var coordRev = GlobalLeaseCoordinator.open(null, cpMem, List.of(db), depRev, 0, 1, "topo-rev", 30_000, 35_000, 16);
			try {
				var entered = new java.util.concurrent.CountDownLatch(1);
				var release = new java.util.concurrent.CountDownLatch(1);
				coordRev.setOnReclaimFreeze((sid, ep) -> {
					entered.countDown();
					try {
						release.await(10, TimeUnit.SECONDS);
					} catch (InterruptedException ignored) {
					}
					return null; // 模拟瞬态失权拒绝冻结
				});
				writeField(coordRev, "reclaimDeadlineBootNanos", BootClock.bootTimeNanos() - 1L);
				coordRev.tickReclaimTimeout();
				Assertions.assertTrue(entered.await(5, TimeUnit.SECONDS));
				Assertions.assertFalse(coordRev.isEpochRevokedLocal(epRev));
				release.countDown();
				var running = (AtomicBoolean)readField(coordRev, "reconcilerRunning");
				long wait = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
				while (running.get() && System.nanoTime() < wait)
					Thread.sleep(10);
				// 冻结被拒绝后条目仍在 RECLAIM_PENDING，健康 GS 提交 RECLAIM 可原子成功完成
				Assertions.assertTrue(coordRev.tryCompleteReclaim(epRev),
						"After aborted freeze, tryCompleteReclaim must succeed");
			} finally {
				coordRev.close();
			}

			// 2. P1-2: 租约进入 RELEASED（停服交权）后，assertAllLeasesValidOrHalt / assertLeaseValidOrHalt 必须 fail-closed 抛异常且不触发 haltNow
			var appConf = new Config();
			appConf.setServerId(nextId.getAndIncrement());
			var dbConf = new Config.DatabaseConf();
			dbConf.setName("");
			dbConf.setDatabaseType(Config.DbType.Memory);
			dbConf.setDatabaseUrl("mem://r11-release-gate-" + seq);
			appConf.getDatabaseConfMap().put("", dbConf);
			var app = new Application("r11-release-app-" + seq, appConf);
			var halted = new AtomicBoolean();
			app.setHaltHandlerForTest(code -> halted.set(true));
			var ga = new GlobalAgent(app, new String[]{"127.0.0.1"}, 1);
			var agent0 = ga.getAgents()[0];
			writeField(agent0, "leaseState", GlobalAgent.LeaseState.ACTIVE);
			writeField(agent0, "leaseDeadlineBootNanos", BootClock.bootTimeNanos() + TimeUnit.SECONDS.toNanos(30));
			var recompute = GlobalAgent.class.getDeclaredMethod("recomputeMinLeaseDeadline");
			recompute.setAccessible(true);
			recompute.invoke(ga);
			Assertions.assertDoesNotThrow(ga::assertAllLeasesValidOrHalt);
			agent0.markReleased();
			Assertions.assertThrows(IllegalStateException.class, ga::assertAllLeasesValidOrHalt,
					"After markReleased, assertAllLeasesValidOrHalt must fail-closed");
			Assertions.assertThrows(IllegalStateException.class, agent0::assertLeaseValidOrHalt,
					"After markReleased, assertLeaseValidOrHalt must fail-closed");
			Assertions.assertFalse(halted.get(), "Graceful RELEASED guard must throw IllegalStateException without haltNow");

			// 3. P1-3: shardIndex / shardCount 越界必须拒绝，且 GlobalConfig 正确解析 ShardIndex/ShardCount/TopologySpec
			Assertions.assertThrows(IllegalArgumentException.class,
					() -> GlobalLeaseCoordinator.open(null, cpMem, List.of(db), "dep-bad-shard-1-" + seq, 1, 1, "t", 30_000, 35_000, 16));
			Assertions.assertThrows(IllegalArgumentException.class,
					() -> GlobalLeaseCoordinator.open(null, cpMem, List.of(db), "dep-bad-shard-2-" + seq, -1, 1, "t", 30_000, 35_000, 16));
			Assertions.assertThrows(IllegalArgumentException.class,
					() -> GlobalLeaseCoordinator.open(null, cpMem, List.of(db), "dep-bad-shard-3-" + seq, 0, -1, "t", 30_000, 35_000, 16));
			var badState = new LeaseControlState();
			Assertions.assertThrows(IllegalArgumentException.class,
					() -> badState.electLeader(1, "h", 1, 16));
			var docBuilder = javax.xml.parsers.DocumentBuilderFactory.newInstance().newDocumentBuilder();
			var xmlDoc = docBuilder.parse(new java.io.ByteArrayInputStream(
					"<GlobalCoordinator DeploymentId=\"dep-xml\" ShardIndex=\"2\" ShardCount=\"4\" TopologySpec=\"h0,h1,h2,h3\"/>"
							.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
			var globalConf = new GlobalConfig();
			globalConf.parse(xmlDoc.getDocumentElement());
			Assertions.assertEquals("dep-xml", readField(globalConf, "deploymentId"));
			Assertions.assertEquals(2, readField(globalConf, "shardIndex"));
			Assertions.assertEquals(4, readField(globalConf, "shardCount"));
			Assertions.assertEquals("h0,h1,h2,h3", readField(globalConf, "topologySpec"));

			// 4. P1-4 & P1-5: MongoDB 控制面使用 LINEARIZABLE，普通点查默认 MAJORITY，
			//    且 revokeFenceEpochPerSlot 事务强制 ReadPreference.primary()
			var mockClient = org.mockito.Mockito.mock(com.mongodb.client.MongoClient.class);
			var mockMongoDb = org.mockito.Mockito.mock(com.mongodb.client.MongoDatabase.class);
			@SuppressWarnings("unchecked")
			var mockCol = (com.mongodb.client.MongoCollection<org.bson.Document>)
					org.mockito.Mockito.mock(com.mongodb.client.MongoCollection.class);
			@SuppressWarnings("unchecked")
			var mockFind = (com.mongodb.client.FindIterable<org.bson.Document>)
					org.mockito.Mockito.mock(com.mongodb.client.FindIterable.class);
			@SuppressWarnings("unchecked")
			var mockCursor = (com.mongodb.client.MongoCursor<org.bson.Document>)
					org.mockito.Mockito.mock(com.mongodb.client.MongoCursor.class);
			var mockSession = org.mockito.Mockito.mock(com.mongodb.client.ClientSession.class);
			org.mockito.Mockito.when(mockClient.getDatabase(org.mockito.ArgumentMatchers.anyString()))
					.thenReturn(mockMongoDb);
			org.mockito.Mockito.when(mockClient.getClusterDescription()).thenReturn(
					new com.mongodb.connection.ClusterDescription(
							com.mongodb.connection.ClusterConnectionMode.MULTIPLE,
							com.mongodb.connection.ClusterType.REPLICA_SET,
							List.of()));
			org.mockito.Mockito.when(mockClient.startSession()).thenReturn(mockSession);
			org.mockito.Mockito.when(mockMongoDb.getCollection(org.mockito.ArgumentMatchers.anyString()))
					.thenReturn(mockCol);
			org.mockito.Mockito.when(mockCol.withWriteConcern(org.mockito.ArgumentMatchers.any()))
					.thenReturn(mockCol);
			org.mockito.Mockito.when(mockCol.withReadPreference(org.mockito.ArgumentMatchers.any()))
					.thenReturn(mockCol);
			org.mockito.Mockito.when(mockCol.withReadConcern(org.mockito.ArgumentMatchers.any()))
					.thenReturn(mockCol);
			org.mockito.Mockito.when(mockCol.find()).thenReturn(mockFind);
			org.mockito.Mockito.when(mockCol.find(org.mockito.ArgumentMatchers.any(org.bson.conversions.Bson.class)))
					.thenReturn(mockFind);
			org.mockito.Mockito.when(mockFind.first()).thenReturn(null);
			org.mockito.Mockito.when(mockFind.maxTime(
					org.mockito.ArgumentMatchers.anyLong(), org.mockito.ArgumentMatchers.any()))
					.thenReturn(mockFind);
			org.mockito.Mockito.when(mockFind.iterator()).thenReturn(mockCursor);
			org.mockito.Mockito.when(mockCursor.hasNext()).thenReturn(false);
			org.mockito.Mockito.when(mockCol.countDocuments()).thenReturn(0L);

			var mongoConf = new Config.DatabaseConf();
			mongoConf.setDatabaseType(Config.DbType.MongoDb);
			mongoConf.setDatabaseUrl("mongodb://127.0.0.1:27017/zeze_rs");
			var mongoCtor = Zeze.Transaction.DatabaseMongoDb.class.getDeclaredConstructor(
					Application.class, Config.DatabaseConf.class, com.mongodb.client.MongoClient.class);
			mongoCtor.setAccessible(true);
			var mongoDb = mongoCtor.newInstance(null, mongoConf, mockClient);
			mongoDb.start();
			try {
				mongoDb.requireDirectOperates().getDataWithVersion(Zeze.Serialize.ByteBuffer.Wrap(new byte[]{9}));
				org.mockito.Mockito.verify(mockCol).withReadConcern(com.mongodb.ReadConcern.LINEARIZABLE);
				var tbl = (Zeze.Transaction.DatabaseMongoDb.TableMongoDb)mongoDb.openTable("t_r11_test", 1);
				tbl.find(Zeze.Serialize.ByteBuffer.Wrap(new byte[]{1}));
				org.mockito.Mockito.verify(mockCol).withReadConcern(com.mongodb.ReadConcern.MAJORITY);
				org.mockito.Mockito.verify(mockFind, org.mockito.Mockito.times(2))
						.maxTime(5_000L, TimeUnit.MILLISECONDS);
				tbl.walk((k, v) -> true);
				tbl.getSize();
				org.mockito.Mockito.verify(mockCol, org.mockito.Mockito.times(3))
						.withReadConcern(com.mongodb.ReadConcern.MAJORITY);

				var perSlot = Zeze.Transaction.DatabaseMongoDb.class.getDeclaredMethod(
						"revokeFenceEpochPerSlot", com.mongodb.client.MongoCollection.class,
						String.class, long.class, int.class, long.class);
				perSlot.setAccessible(true);
				perSlot.invoke(mongoDb, mockCol, "dep-rs", 7L, 1, System.nanoTime() + TimeUnit.SECONDS.toNanos(10));
				var txOptsCaptor = org.mockito.ArgumentCaptor.forClass(com.mongodb.TransactionOptions.class);
				org.mockito.Mockito.verify(mockSession).startTransaction(txOptsCaptor.capture());
				Assertions.assertEquals(com.mongodb.ReadPreference.primary(),
						txOptsCaptor.getValue().getReadPreference(),
						"revokeFenceEpochPerSlot must enforce ReadPreference.primary()");
			} finally {
				mongoDb.close();
			}

			org.mockito.Mockito.clearInvocations(mockCol, mockFind);
			mongoConf.setMongoFindReadConcern(Config.MongoFindReadConcern.LINEARIZABLE);
			var strictDb = mongoCtor.newInstance(null, mongoConf, mockClient);
			strictDb.start();
			try {
				var tbl = (Zeze.Transaction.DatabaseMongoDb.TableMongoDb)strictDb.openTable("t_strict", 2);
				tbl.find(Zeze.Serialize.ByteBuffer.Wrap(new byte[]{1}));
				org.mockito.Mockito.verify(mockCol).withReadConcern(com.mongodb.ReadConcern.LINEARIZABLE);
				org.mockito.Mockito.verify(mockFind).maxTime(5_000L, TimeUnit.MILLISECONDS);
				tbl.getSize();
				org.mockito.Mockito.verify(mockCol).withReadConcern(com.mongodb.ReadConcern.MAJORITY);
			} finally {
				strictDb.close();
			}
		} finally {
			db.close();
		}
	}

	@Test
	void testScaleDownDepositionRaftTransitionShutdownReduceAndPartialCliMerge() throws Exception {
		Task.tryInitThreadPool();
		int seq = nextUrlSeq.getAndIncrement();
		var memDbConf = new Config.DatabaseConf();
		memDbConf.setDatabaseType(Config.DbType.Memory);
		memDbConf.setDatabaseUrl("lease_fence_r12_guards_" + seq);
		var db = new DatabaseMemory(null, memDbConf);
		try {
			// 1. P1-1: 缩容后旧分片必须先收到 TermPreemptedException 触发退位（不得先抛 IAE），
			//    且控制面严格锁定部署模式（Non-Raft 与 Raft 不支持跨模式热切，误混部必抛 IllegalStateException）
			var st = new LeaseControlState();
			st.electLeader(0, "h3", 3, 16);
			st.electLeader(1, "h3", 3, 16);
			st.electLeader(2, "h3", 3, 16);
			long epShard2 = st.allocateEpoch(2, 1L, 20, 200L, 16, 0L);
			st.electLeader(0, "h1", 1, 16); // 缩容至 1 片，推高 shard 2 term -> 2
			Assertions.assertThrows(LeaseControlPlane.TermPreemptedException.class,
					() -> st.allocateEpoch(2, 1L, 21, 201L, 16, 0L),
					"Scale-down stale shard allocateEpoch must throw TermPreemptedException");
			Assertions.assertThrows(LeaseControlPlane.TermPreemptedException.class,
					() -> st.markRevoked(2, 1L, epShard2, 16, true),
					"Scale-down stale shard markRevoked must throw TermPreemptedException");
			Assertions.assertThrows(LeaseControlPlane.TermPreemptedException.class,
					() -> st.allocateEpoch(0, 0L, 22, 202L, 16, 0L),
					"expectedGlobalTerm <= 0 must throw TermPreemptedException");
			Assertions.assertThrows(IllegalStateException.class,
					() -> st.electRaftLeader(0, 1, 1L, 16),
					"Cross-mode NON_RAFT -> RAFT must be rejected with IllegalStateException");

			// 2. RAFT 模式同样拒绝跨模式切向 NON_RAFT
			var stRaftOnly = new LeaseControlState();
			var rInit = stRaftOnly.electRaftLeader(0, 1, 1L, 16);
			long raftEp = stRaftOnly.allocateEpoch(0, rInit.snapshot().globalTerm(), 30, 300L, 16, 0L);
			Assertions.assertTrue(raftEp > 0);
			Assertions.assertThrows(IllegalStateException.class,
					() -> stRaftOnly.electLeader(0, "topo-2", 2, 16),
					"Cross-mode RAFT -> NON_RAFT must be rejected with IllegalStateException");

			// 3. R11 P2-2: trimRevokedIfNeeded 不得将 revokedWatermark 推过未落盘的 pendingFenceRevokeEpochs
			var stTrim = new LeaseControlState();
			stTrim.electLeader(0, "h-trim", 1, 16);
			for (int i = 0; i < 4100; i++)
				stTrim.allocateEpoch(0, 1L, 100 + i, 1000L + i, 16, 0L);
			for (long ep = 1L; ep <= 4100L; ep++)
				stTrim.markRevoked(0, 1L, ep, 16, false);
			long wm = (Long)readField(stTrim, "revokedWatermark");
			Assertions.assertEquals(0L, wm,
					"trimRevokedIfNeeded must NOT advance revokedWatermark past pendingFenceRevokeEpochs(ep=1)");

			// 4. P1-2 & P2-1: 干净停服 RELEASED 后，assertAllLeasesValidOrHalt 抛 IllegalStateException，
			//    而 assertAllLeasesNotTaintedOrExpiredOrHalt 放行（供在途 Reduce/finalRollback 收尾），但污点仍立即 halt
			var appConf = new Config();
			appConf.setServerId(nextId.getAndIncrement());
			var dbConf = new Config.DatabaseConf();
			dbConf.setName("");
			dbConf.setDatabaseType(Config.DbType.Memory);
			dbConf.setDatabaseUrl("mem://r12-reduce-gate-" + seq);
			appConf.getDatabaseConfMap().put("", dbConf);
			var app = new Application("r12-reduce-app-" + seq, appConf);
			var halted = new AtomicBoolean();
			app.setHaltHandlerForTest(code -> halted.set(true));
			var ga = new GlobalAgent(app, new String[]{"127.0.0.1"}, 1);
			var agent0 = ga.getAgents()[0];
			writeField(agent0, "leaseState", GlobalAgent.LeaseState.ACTIVE);
			writeField(agent0, "leaseDeadlineBootNanos", BootClock.bootTimeNanos() + TimeUnit.SECONDS.toNanos(30));
			agent0.markReleased();
			Assertions.assertThrows(IllegalStateException.class, ga::assertAllLeasesValidOrHalt);
			Assertions.assertDoesNotThrow(ga::assertAllLeasesNotTaintedOrExpiredOrHalt,
					"Clean shutdown RELEASED must allow in-flight Reduce/finalRollback");
			Assertions.assertFalse(halted.get());
			ga.markSummaryTainted();
			Assertions.assertThrows(Application.LeaseHaltedError.class, ga::assertAllLeasesNotTaintedOrExpiredOrHalt,
					"Tainted state must still halt via assertAllLeasesNotTaintedOrExpiredOrHalt");
			Assertions.assertTrue(halted.get(), "Tainted state must invoke haltNow");

			// 5. P1-4: lookupPendingReclaim 单次原子判态，freeze 拒绝后条目保持 MATCHED，吊销后转为 NOT_FOUND
			var cpMem = new InMemoryLeaseControlPlane(List.of(db));
			String depLookup = "dep-r12-lookup-" + seq;
			var seed = GlobalLeaseCoordinator.open(null, cpMem, List.of(db), depLookup, 0, 1, "topo-l", 30_000, 35_000, 16);
			long epLookup = seed.allocateEpochAndRegister(911, 9110L);
			seed.close();
			var coord = GlobalLeaseCoordinator.open(null, cpMem, List.of(db), depLookup, 0, 1, "topo-l", 30_000, 35_000, 16);
			try {
				coord.setOnReclaimFreeze((sid, ep) -> null);
				writeField(coord, "reclaimDeadlineBootNanos", BootClock.bootTimeNanos() - 1L);
				coord.tickReclaimTimeout();
				var running = (AtomicBoolean)readField(coord, "reconcilerRunning");
				long wait = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
				while (running.get() && System.nanoTime() < wait)
					Thread.sleep(10);
				Assertions.assertNotNull(
						coord.lookupPendingReclaim(911, 9110L, epLookup),
						"After aborted freeze, lookupPendingReclaim must return matching record");
				var released = new java.util.concurrent.CountDownLatch(1);
				coord.revokeAndScheduleRelease(epLookup, true, 0L, released::countDown);
				Assertions.assertNull(
						coord.lookupPendingReclaim(911, 9110L, epLookup),
						"After revokeAndScheduleRelease, lookupPendingReclaim must return null");
				Assertions.assertTrue(released.await(5, TimeUnit.SECONDS));
			} finally {
				coord.close();
			}

			// 6. P1-3: 部分 CLI 参数（仅覆盖 deploymentId 或 shardIndex）与 XML GlobalConfig 逐字段合并，不得误覆写为 0/1
			var xmlCfg = globalConfigWithMemoryDb("lease_fence_r12_cli_" + seq);
			var docBuilder = javax.xml.parsers.DocumentBuilderFactory.newInstance().newDocumentBuilder();
			var xmlDoc = docBuilder.parse(new java.io.ByteArrayInputStream(
					"<GlobalCoordinator DeploymentId=\"dep-xml\" ShardIndex=\"2\" ShardCount=\"4\" TopologySpec=\"h0,h1,h2,h3\"/>"
							.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
			var asyncServer = new GlobalCoordinatorServer();
			asyncServer.getGlobalConfig().parse(xmlDoc.getDocumentElement());
			asyncServer.setLeaseControlPlane(cpMem);
			asyncServer.setFenceDatabases(List.of(db));
			asyncServer.setCliShardOverrides("dep-cli-only-" + seq, null, null, null);
			asyncServer.start(java.net.InetAddress.getByName("127.0.0.1"), 0, xmlCfg);
			try {
				var startedCoord = Objects.requireNonNull(asyncServer.getLeaseCoordinatorOrNull());
				Assertions.assertEquals("dep-cli-only-" + seq, startedCoord.getDeploymentId());
				Assertions.assertEquals(2, readField(startedCoord, "shardIndex"),
						"Partial CLI -deploymentId must preserve XML ShardIndex=2");
				Assertions.assertEquals(4, readField(startedCoord, "shardCount"),
						"Partial CLI -deploymentId must preserve XML ShardCount=4");
			} finally {
				asyncServer.stop();
			}

			// 7. P0-1: GlobalCoordinatorWithRaft.raftQuorumLeaseMaxAgeNanos 必须受 Raft 最小选举静默窗口约束（<= 2700ms < 3200ms）
			var tmpRaftDir = java.nio.file.Files.createTempDirectory("r12-raft-lease-bound-");
			try {
				var raftXml = """
						<raft Name="127.0.0.1:19680" DbHome="%s">
						  <node Host="127.0.0.1" Port="19680"/>
						  <node Host="127.0.0.1" Port="19681"/>
						  <node Host="127.0.0.1" Port="19682"/>
						</raft>
						""".formatted(tmpRaftDir);
				var raftCfg = Zeze.Raft.RaftConfig.loadFromString(raftXml);
				try (var globalRaft = new GlobalCoordinatorWithRaft(
						"127.0.0.1:19680", raftCfg, xmlCfg, cpMem, List.of(db),
						"dep-r12-raft-bound-" + seq, 0, 1, 30_000, 35_000, 16)) {
					var boundMethod = GlobalCoordinatorWithRaft.class.getDeclaredMethod(
							"raftQuorumLeaseMaxAgeNanos", Zeze.Raft.Raft.class);
					boundMethod.setAccessible(true);
					var raftObj = Objects.requireNonNull(globalRaft.getRocks().getRaft());
					long maxAgeNanos = (Long)boundMethod.invoke(globalRaft, raftObj);
					long minElectionNanos = TimeUnit.MILLISECONDS.toNanos(
							(long)raftCfg.getLeaderHeartbeatTimer() + Zeze.Raft.RaftConfig.ElectionTimeoutBase);
					Assertions.assertTrue(maxAgeNanos > 0 && maxAgeNanos <= raftObj.defaultQuorumLeaseMaxAgeNanos()
									&& maxAgeNanos < minElectionNanos,
							"P0-1: raftQuorumLeaseMaxAgeNanos (" + maxAgeNanos
									+ ") must be strictly below Raft minElectionNanos (" + minElectionNanos + ")");
				}
			} finally {
				Zeze.Raft.LogSequence.deleteDirectory(tmpRaftDir.toFile());
			}
		} finally {
			db.close();
		}
	}

	@Test
	void testControlPlaneRaftTermFencingOrphanReconcileAndProtocolGuards() throws Exception {
		int seq = nextUrlSeq.getAndIncrement();
		var memDbConf = new Config.DatabaseConf();
		memDbConf.setDatabaseType(Config.DbType.Memory);
		memDbConf.setDatabaseUrl("lease_fence_cp_raft_guard_" + seq);
		var db = new DatabaseMemory(null, memDbConf);
		try {
			var cp = new DatabaseLeaseControlPlane(db, List.of(db));
			String dep = "dep-cp-raft-guard-" + seq;

			// 1. Raft 控制面任期围栏：旧 Raft 主停顿后调用 revokeSyncForRaft 必须遭 TermPreemptedException 拦截，严禁误吊销新主健康 GS
			var coordA = GlobalLeaseCoordinator.openForRaft(null, cp, List.of(db), dep, 0, 1, 30_000, 35_000, 16);
			var coordB = GlobalLeaseCoordinator.openForRaft(null, cp, List.of(db), dep, 0, 1, 30_000, 35_000, 16);
			try {
				long epLive = coordA.allocateEpochForRaft(1L, 101, 1001L);
				db.activateFenceSlot(dep, epLive, 0);
				// 新 Raft Leader B 在 term=2 抢占控制面任期
				long epNew = coordB.allocateEpochForRaft(2L, 102, 1002L);
				Assertions.assertTrue(epNew > epLive);
				// 旧 Raft Leader A（term=1）醒来尝试吊销 epLive：必须被控制面任期围栏拦截，epLive 槽位完好无损
				Assertions.assertThrows(LeaseControlPlane.TermPreemptedException.class,
						() -> coordA.revokeSyncForRaft(1L, epLive),
						"Paused deposed Raft leader must be blocked by control-plane term fence before writing DB tombstones");
				Assertions.assertFalse(cp.isEpochRevoked(dep, epLive),
						"Live healthy GS epoch must remain active after stale Raft leader preemption");
				try (var tx = db.beginTransaction()) {
					db.checkAndAdvanceFence(tx, dep, epLive, 0, 1L);
					tx.commit();
				}
				coordB.markClosedCleanlySyncForRaft(2L, epLive);
				coordB.markClosedCleanlySyncForRaft(2L, epNew);
			} finally {
				coordA.close();
				coordB.close();
			}

			// 2. 控制面部署模式强锁定：Non-Raft 部署拒绝 Raft 接入，Raft 部署拒绝 Non-Raft 接入
			String depMigNr = "dep-lock-nr-" + seq;
			cp.electLeaderAndBumpTerm(depMigNr, 0, "H1", 2, 16);
			Assertions.assertThrows(IllegalStateException.class,
					() -> cp.electRaftLeader(depMigNr, 0, 1, 1L, 16),
					"DatabaseLeaseControlPlane must reject NON_RAFT -> RAFT cross-mode takeover");
			String depMigRaft = "dep-lock-raft-" + seq;
			cp.electRaftLeader(depMigRaft, 0, 1, 1L, 16);
			Assertions.assertThrows(IllegalStateException.class,
					() -> cp.electLeaderAndBumpTerm(depMigRaft, 0, "H1", 2, 16),
					"DatabaseLeaseControlPlane must reject RAFT -> NON_RAFT cross-mode takeover");

			// 3. BReclaimParam.decode 拒绝超大 count（防未认证 OOM）与高位负 count（防静默空解码）
			var bbOom = Zeze.Serialize.ByteBuffer.Allocate(64);
			bbOom.WriteInt(1);
			bbOom.WriteInt(0);
			bbOom.WriteLong8(1L);
			bbOom.WriteLong(1L);
			bbOom.WriteLong(1L);
			bbOom.WriteUInt(0);
			bbOom.WriteUInt(Integer.MAX_VALUE);
			bbOom.WriteUInt(Integer.MAX_VALUE);
			var reclaimParam = new Zeze.Services.GlobalCoordinator.BReclaimParam();
			Assertions.assertThrows(IllegalStateException.class,
					() -> reclaimParam.decode(Zeze.Serialize.ByteBuffer.Wrap(bbOom.Bytes, 0, bbOom.WriteIndex)),
					"BReclaimParam.decode must reject count > remaining bytes before ensureCapacity");
			var bbNeg = Zeze.Serialize.ByteBuffer.Allocate(64);
			bbNeg.WriteInt(1);
			bbNeg.WriteInt(0);
			bbNeg.WriteLong8(1L);
			bbNeg.WriteLong(1L);
			bbNeg.WriteLong(1L);
			bbNeg.WriteUInt(0);
			bbNeg.WriteUInt(Integer.MAX_VALUE);
			bbNeg.WriteUInt(Integer.MIN_VALUE);
			Assertions.assertThrows(IllegalStateException.class,
					() -> reclaimParam.decode(Zeze.Serialize.ByteBuffer.Wrap(bbNeg.Bytes, 0, bbNeg.WriteIndex)),
					"BReclaimParam.decode must reject negative count instead of silently decoding empty list");

			// 4. 低裕度 / LeaseDurationMs=0 归一化守护周期必须 <= leaderCheckIntervalNanos，且 lookupPendingReclaim 拒绝 instanceId=0 绕过
			var cpMem = new InMemoryLeaseControlPlane(List.of(db));
			String depLow = "dep-low-margin-" + seq;
			var coordLow = GlobalLeaseCoordinator.open(null, cpMem, List.of(db), depLow, 0, 1, "low", 0, 30_500, 16);
			try {
				Assertions.assertTrue(coordLow.recommendedDaemonPeriodMs() <= 83L,
						"LeaseDurationMs=0 + 30500ms reclaim must derive normalized daemon period <= 83ms, got "
								+ coordLow.recommendedDaemonPeriodMs());
				long epInst = coordLow.allocateEpochAndRegister(301, 3001L);
				Assertions.assertThrows(IllegalStateException.class, () ->
						GlobalLeaseCoordinator.open(null, cpMem, List.of(db), depLow, 0, 1, "low", 30_000, 30_050, 16));
				var tight = GlobalLeaseCoordinator.open(null, cpMem, List.of(db), depLow + "-tight", 0, 1, "low", 30_000, 30_050, 16);
				try {
					Assertions.assertTrue(tight.recommendedDaemonPeriodMs() <= 10L);
				} finally {
					tight.close();
				}
				var coordNext = GlobalLeaseCoordinator.open(null, cpMem, List.of(db), depLow, 0, 1, "low", 30_000, 30_500, 16);
				try {
					Assertions.assertNull(
							coordNext.lookupPendingReclaim(301, 0L, epInst),
							"lookupPendingReclaim must not bypass instanceId verification when client passes instanceId=0");
					Assertions.assertNotNull(
							coordNext.lookupPendingReclaim(301, 3001L, epInst));
					// InMemoryLeaseControlPlane.gcRevokedFences 推进水位前必须校验 requireTerm
					Assertions.assertThrows(LeaseControlPlane.TermPreemptedException.class,
							() -> cpMem.gcRevokedFences(depLow, 0, coordLow.getGlobalTerm(), 16),
							"Deposed shard must receive TermPreemptedException on InMemoryLeaseControlPlane.gcRevokedFences");
				} finally {
					coordNext.close();
				}
			} finally {
				coordLow.close();
			}

			// 5. MySQL 存储过程必须包含 SQLEXCEPTION 回滚处理器，TiKV Lock TTL 必须为显式 OLTP 值（< 20s）
			for (var fieldName : List.of("PROC_SET_IN_USE_SQL", "PROC_SAVE_DATA_WITH_SAME_VERSION_SQL", "PROC_CLEAR_IN_USE_SQL")) {
				var f = Zeze.Transaction.DatabaseMySql.class.getDeclaredField(fieldName);
				f.setAccessible(true);
				String sql = (String)f.get(null);
				Assertions.assertTrue(sql.contains("DECLARE EXIT HANDLER FOR SQLEXCEPTION")
								&& sql.contains("ROLLBACK") && sql.contains("RESIGNAL"),
						fieldName + " must declare SQLEXCEPTION ROLLBACK+RESIGNAL handler to prevent Druid pool poisoning");
			}
			var tikvTransClass = Class.forName("Zeze.Transaction.DatabaseTikv$TikvDistTrans");
			var ttlField = tikvTransClass.getDeclaredField("TIKV_LOCK_TTL_MS");
			ttlField.setAccessible(true);
			long tikvTtl = ttlField.getLong(null);
			Assertions.assertTrue(tikvTtl > 0L && tikvTtl < 20_000L,
					"TiKV Percolator lock TTL must be explicit OLTP value (< 20s), got " + tikvTtl);
		} finally {
			db.close();
		}
	}

	@Test
	void testMonotonicRaftTermMigrationFenceInFlightRevokeAndShutdownTaint() throws Exception {
		int seq = nextUrlSeq.getAndIncrement();
		var memDbConf = new Config.DatabaseConf();
		memDbConf.setDatabaseType(Config.DbType.Memory);
		memDbConf.setDatabaseUrl("lease_fence_monotonic_mig_" + seq);
		var db = new DatabaseMemory(null, memDbConf);
		try {
			var cp = new DatabaseLeaseControlPlane(db, List.of(db));

			// 1. electRaftLeader 强制单调 Raft 任期：同任期幂等返回，低任期旧主必遭 TermPreemptedException
			String depTerm = "dep-raft-mono-" + seq;
			var snap3 = cp.electRaftLeader(depTerm, 0, 1, 3L, 16);
			var snap3Again = cp.electRaftLeader(depTerm, 0, 1, 3L, 16);
			Assertions.assertEquals(snap3.globalTerm(), snap3Again.globalTerm(),
					"Same raftTerm electRaftLeader must be idempotent and return identical control-plane globalTerm");
			Assertions.assertThrows(LeaseControlPlane.TermPreemptedException.class,
					() -> cp.electRaftLeader(depTerm, 0, 1, 2L, 16),
					"Stale raftTerm < curRaftTerm must be rejected with TermPreemptedException");
			var snap4 = cp.electRaftLeader(depTerm, 0, 1, 4L, 16);
			Assertions.assertTrue(snap4.globalTerm() > snap3.globalTerm(),
					"Higher raftTerm must advance control-plane globalTerm");

			// 2. 跨模式锁定验证：已选 Non-Raft 主的部署拒绝 electRaftLeader（不支持跨模式热切）
			String depMig = "dep-nonraft-to-raft-" + seq;
			var nrSnap = cp.electLeaderAndBumpTerm(depMig, 0, "topo-nr", 1, 16);
			long legacyEp = cp.allocateEpochAndRegisterLease(depMig, 0, nrSnap.globalTerm(), 501, 5010L, 16);
			Assertions.assertTrue(legacyEp > 0);
			Assertions.assertThrows(IllegalStateException.class,
					() -> cp.electRaftLeader(depMig, 0, 1, 1L, 16),
					"Cross-mode NON_RAFT -> RAFT must be rejected with IllegalStateException");

			// 3. trackedEpochs 保护在途吊销代次不被周期孤儿对账误走 cleanClose 绕过写库墓碑
			String depInFlight = "dep-inflight-revoke-" + seq;
			var coord = GlobalLeaseCoordinator.open(null, cp, List.of(db), depInFlight, 0, 1, "topo-if", 30_000, 35_000, 16);
			try {
				long epInFlight = coord.allocateEpochAndRegister(601, 6010L);
				long epOrphan = coord.allocateEpochAndRegister(602, 6020L);
				coord.setLiveActiveEpochsSupplier(java.util.Set::of);
				// 标记 epInFlight 已进入本地吊销跟踪（模拟 freezeAndRevoke 登记在途吊销）
				coord.markLocalRevoked(epInFlight);
				var reconcileMethod = GlobalLeaseCoordinator.class.getDeclaredMethod(
						"reconcileOrphanActiveLeasesLocked", long.class);
				reconcileMethod.setAccessible(true);
				reconcileMethod.invoke(coord, coord.getGlobalTerm());
				var remaining = cp.listShardActiveLeases(depInFlight, 0);
				Assertions.assertTrue(remaining.stream().anyMatch(r -> r.permissionEpoch() == epInFlight),
						"Epoch marked for revoke must NOT be clean-closed by orphan reconciliation");
				Assertions.assertFalse(remaining.stream().anyMatch(r -> r.permissionEpoch() == epOrphan),
						"True orphan epoch must still be cleaned up by orphan reconciliation");
			} finally {
				coord.close();
			}

			// 4. Raft 退位后，同/旧 raftTerm 的 allocateEpochForRaft 必须抛 TermPreemptedException
			String depCompat = "dep-raft-compat-" + seq;
			var raftCoord = GlobalLeaseCoordinator.openForRaft(null, cp, List.of(db), depCompat, 0, 1, 30_000, 35_000, 16);
			try {
				long ep1 = raftCoord.allocateEpochForRaft(1L, 701, 7010L);
				Assertions.assertTrue(ep1 > 0);
				raftCoord.onRaftStepDown(1L);
				Assertions.assertThrows(LeaseControlPlane.TermPreemptedException.class,
						() -> raftCoord.allocateEpochForRaft(1L, 702, 7020L),
						"allocateEpochForRaft must throw TermPreemptedException after step-down");
			} finally {
				raftCoord.close();
			}

			// 5. GlobalAgent.Agent.close() 在 NormalClose 失败时必须标污点并广播全局，阻断兄弟分片与 clearInUse
			var appConf = new Config();
			appConf.setServerId(nextId.getAndIncrement());
			var dbConf = new Config.DatabaseConf();
			dbConf.setName("");
			dbConf.setDatabaseType(Config.DbType.Memory);
			dbConf.setDatabaseUrl("mem://nc-fail-taint-" + seq);
			appConf.getDatabaseConfMap().put("", dbConf);
			var app = new Application("nc-fail-taint-app-" + seq, appConf);
			app.setHaltHandlerForTest(code -> {});
			var ga = new GlobalAgent(app, new String[]{"127.0.0.1_1", "127.0.0.1_2"}, 1);
			var a0 = ga.getAgents()[0];
			writeField(a0, "leaseState", GlobalAgent.LeaseState.ACTIVE);
			writeField(a0, "leaseDeadlineBootNanos", BootClock.bootTimeNanos() + TimeUnit.SECONDS.toNanos(30));
			a0.close(); // 无 readySocket -> NormalClose 失败
			Assertions.assertEquals(GlobalAgent.LeaseState.TAINTED_HALT, a0.getLeaseState(),
					"Failed NormalClose during shutdown must mark agent tainted");
			Assertions.assertTrue(ga.isAnyLeaseTainted(),
					"Failed NormalClose must propagate taint to GlobalAgent summary to block sibling shards & clearInUse");

			// 6. 短租约（400ms）下 canCoalesceLeaseRenew 必须按租期比例收紧窗口且过半后停止合并
			var a1 = ga.getAgents()[1];
			writeField(a1, "leaseState", GlobalAgent.LeaseState.ACTIVE);
			writeField(a1, "leaseDurationNanos", TimeUnit.MILLISECONDS.toNanos(400));
			long nowBoot = BootClock.bootTimeNanos();
			writeField(a1, "lastConfirmedSendBootNanos", nowBoot - TimeUnit.MILLISECONDS.toNanos(120));
			writeField(a1, "leaseDeadlineBootNanos", nowBoot + TimeUnit.MILLISECONDS.toNanos(300));
			var coalesceMethod = Zeze.Transaction.GlobalAgentBase.class.getDeclaredMethod("canCoalesceLeaseRenew", long.class);
			coalesceMethod.setAccessible(true);
			Assertions.assertFalse((Boolean)coalesceMethod.invoke(a1, nowBoot),
					"400ms lease must cap coalesce window to 100ms (leaseDuration/4) rather than 250ms");
			writeField(a1, "lastConfirmedSendBootNanos", nowBoot - TimeUnit.MILLISECONDS.toNanos(10));
			writeField(a1, "leaseDeadlineBootNanos", nowBoot + TimeUnit.MILLISECONDS.toNanos(150));
			Assertions.assertFalse((Boolean)coalesceMethod.invoke(a1, nowBoot),
					"Past halfway to lease expiry, canCoalesceLeaseRenew must not skip renewal");

			// 7. MySQL PROC_SAVE_DATA_WITH_SAME_VERSION_SQL 消除冗余 SELECT COUNT(*)，改用单句 IF old_ver IS NOT NULL
			var saveProcField = Zeze.Transaction.DatabaseMySql.class.getDeclaredField("PROC_SAVE_DATA_WITH_SAME_VERSION_SQL");
			saveProcField.setAccessible(true);
			String saveProcSql = (String)saveProcField.get(null);
			Assertions.assertFalse(saveProcSql.contains("SELECT COUNT(*)"),
					"MySQL saveDataWithSameVersion stored procedure must not issue redundant SELECT COUNT(*)");
			Assertions.assertTrue(saveProcSql.contains("IF old_ver IS NOT NULL THEN"),
					"MySQL saveDataWithSameVersion stored procedure must check old_ver IS NOT NULL directly");
		} finally {
			db.close();
		}
	}

	@Test
	void testLeaderLeaseExpiryReclaimExclusionEmptyRevokeAndClientCloseGuards() throws Exception {
		Task.tryInitThreadPool();
		int seq = nextUrlSeq.getAndIncrement();
		var dbConf = new Config.DatabaseConf();
		dbConf.setDatabaseType(Config.DbType.Memory);
		dbConf.setDatabaseUrl("lease_fence_audit_guards_" + seq);
		var db = new DatabaseMemory(null, dbConf);
		try {
			// 1. 非 Raft 主权威截止线必须严格有限（绝不卡在 Long.MAX_VALUE），分区失联超时后必须失效
			var cpMem = new InMemoryLeaseControlPlane(List.of(db));
			String depLease = "dep-leader-lease-bound-" + seq;
			var coordLease = GlobalLeaseCoordinator.open(null, cpMem, List.of(db), depLease, 0, 1, "topo-ll", 500, 600, 8);
			try {
				var deadlineAtomic = (java.util.concurrent.atomic.AtomicLong)readField(coordLease, "leaderLeaseDeadlineBootNanos");
				long bound = deadlineAtomic.get();
				Assertions.assertNotEquals(Long.MAX_VALUE, bound,
						"leaderLeaseDeadlineBootNanos must be anchored to finite BootClock deadline, not Long.MAX_VALUE");
				Assertions.assertTrue(coordLease.isLeaderAuthorityValid());
				Thread.sleep(100);
				Assertions.assertFalse(coordLease.isLeaderAuthorityValid(),
						"Partitioned non-Raft leader authority must expire once leaderLeaseWindowNanos elapses");
			} finally {
				coordLease.close();
			}

			// 2. hasReconcilerWork 在 CLEAN_CLOSING 退避期内不得短路跳过已到期的 QUARANTINED 释锁
			String depWork = "dep-reconciler-work-" + seq;
			var coordWork = GlobalLeaseCoordinator.open(null, cpMem, List.of(db), depWork, 0, 1, "topo-w", 30_000, 35_000, 8);
			try {
				long epClean = coordWork.allocateEpochAndRegister(101, 1010L);
				long epQuar = coordWork.allocateEpochAndRegister(102, 1020L);
				@SuppressWarnings("unchecked")
				var tracked = (java.util.Map<Long, Object>)readField(coordWork, "trackedEpochs");
				var entryClass = Class.forName("Zeze.Services.GlobalLeaseCoordinator$EpochEntry");
				var stageEnum = Class.forName("Zeze.Services.GlobalLeaseCoordinator$EpochStage");
				var entryCtor = entryClass.getDeclaredConstructor(
						long.class, LeaseControlPlane.ActiveLeaseRecord.class, stageEnum, boolean.class, long.class, Runnable.class);
				entryCtor.setAccessible(true);
				@SuppressWarnings({"unchecked", "rawtypes"})
				Object cleanStage = Enum.valueOf((Class<Enum>)stageEnum, "CLEAN_CLOSING");
				@SuppressWarnings({"unchecked", "rawtypes"})
				Object quarStage = Enum.valueOf((Class<Enum>)stageEnum, "QUARANTINED");
				long nowBoot = BootClock.bootTimeNanos();
				tracked.put(epClean, entryCtor.newInstance(epClean, null, cleanStage, false, 0L, null));
				tracked.put(epQuar, entryCtor.newInstance(epQuar, null, quarStage, false, nowBoot - 1L, null));
				writeField(coordWork, "nextReconcileRetryBootNanos", nowBoot + TimeUnit.SECONDS.toNanos(10));
				var hasWork = GlobalLeaseCoordinator.class.getDeclaredMethod("hasReconcilerWork", long.class);
				hasWork.setAccessible(true);
				Assertions.assertTrue((Boolean)hasWork.invoke(coordWork, nowBoot),
						"hasReconcilerWork must not short-circuit on backed-off CLEAN_CLOSING and starve expired QUARANTINED");
			} finally {
				coordWork.close();
			}

			// 2b. P1-5: reconcileOnce Step 1 在 onReclaimFreeze 期间若 tryCompleteReclaim 已完成，严禁误标 localRevokedEpochs；
			//     若并发路径已推入 REVOKING，必须挂载本次 freezeFn 返回的 releaseCb 不得丢弃
			String depStep1 = "dep-reconciler-step1-" + seq;
			long epRaceComplete;
			long epRaceRevoking;
			var coordPrev = GlobalLeaseCoordinator.open(null, cpMem, List.of(db), depStep1, 0, 1, "topo-s1", 30_000, 35_000, 8);
			try {
				epRaceComplete = coordPrev.allocateEpochAndRegister(201, 2010L);
				epRaceRevoking = coordPrev.allocateEpochAndRegister(202, 2020L);
			} finally {
				coordPrev.close();
			}
			var coordStep1 = GlobalLeaseCoordinator.open(null, cpMem, List.of(db), depStep1, 0, 1, "topo-s1", 30_000, 35_000, 8);
			try {
				Assertions.assertTrue(coordStep1.isReclaimPending(epRaceComplete));
				Assertions.assertTrue(coordStep1.isReclaimPending(epRaceRevoking));
				var cbAttachedRan = new AtomicBoolean(false);
				var freezeCalledComplete = new AtomicBoolean(false);
				var freezeCalledRevoking = new AtomicBoolean(false);
				coordStep1.setOnReclaimFreeze((sid, ep) -> {
					if (ep == epRaceComplete) {
						freezeCalledComplete.set(true);
						// 模拟并发 finishReclaim 抢先完成 RECLAIM
						Assertions.assertTrue(coordStep1.tryCompleteReclaim(epRaceComplete));
						return () -> {};
					}
					if (ep == epRaceRevoking) {
						freezeCalledRevoking.set(true);
						// 模拟并发 revokeAndScheduleRelease 先推入 REVOKING
						coordStep1.revokeAndScheduleRelease(epRaceRevoking, false, 0L, () -> {});
						return () -> cbAttachedRan.set(true);
					}
					return () -> {};
				});
				writeField(coordStep1, "reclaimDeadlineBootNanos", BootClock.bootTimeNanos() - 1L);
				// 占住 reconcilerRunning 避免 revokeAndScheduleRelease 内的 kickReconciler 并发重入 reconcileOnce
				var runningFlag = (AtomicBoolean)readField(coordStep1, "reconcilerRunning");
				Assertions.assertTrue(runningFlag.compareAndSet(false, true));
				try {
					var reconcileOnce = GlobalLeaseCoordinator.class.getDeclaredMethod("reconcileOnce");
					reconcileOnce.setAccessible(true);
					reconcileOnce.invoke(coordStep1);
				} finally {
					runningFlag.set(false);
				}
				Assertions.assertTrue(freezeCalledComplete.get(), "onReclaimFreeze must have run for epRaceComplete");
				Assertions.assertTrue(freezeCalledRevoking.get(), "onReclaimFreeze must have run for epRaceRevoking");
				Assertions.assertFalse(coordStep1.isEpochRevokedLocal(epRaceComplete),
						"Step 1 must NOT mark localRevokedEpochs when tryCompleteReclaim already completed the epoch");
				Assertions.assertTrue(cbAttachedRan.get(),
						"Step 1 must attach and run releaseCb when entry concurrently transitioned to REVOKING");
			} finally {
				coordStep1.close();
			}

			// 3. InMemoryLeaseControlPlane 自动过滤不支持 LeaseFence 的本地单机库（如 RocksDB 桩）
			var localConf = new Config.DatabaseConf();
			localConf.setName("local_nofence");
			localConf.setDatabaseType(Config.DbType.RocksDb);
			localConf.setDatabaseUrl("local_nofence_" + seq);
			var localNoFenceDb = new Zeze.Transaction.Database(null, localConf) {
				@Override
				public boolean isLocalSingleProcess() {
					return true;
				}

				@Override
				public boolean supportsLeaseFence() {
					return false;
				}

				@Override
				public Table openTable(String name, int id) {
					throw new UnsupportedOperationException();
				}

				@Override
				public Transaction beginTransaction() {
					throw new UnsupportedOperationException();
				}
			};
			var mixedMemCp = new InMemoryLeaseControlPlane(List.of(db, localNoFenceDb));
			var mixedSnap = mixedMemCp.electLeaderAndBumpTerm("dep-mixed-mem-" + seq, 0, "topo-mm", 1, 8);
			long mixedEp = mixedMemCp.allocateEpochAndRegisterLease("dep-mixed-mem-" + seq, 0, mixedSnap.globalTerm(), 1, 100L, 8);
			Assertions.assertDoesNotThrow(() -> mixedMemCp.markLeaseRevokedAndFence(
					"dep-mixed-mem-" + seq, 0, mixedSnap.globalTerm(), mixedEp, 8, false));
			Assertions.assertThrows(LeaseControlPlane.TermPreemptedException.class,
					() -> mixedMemCp.gcRevokedFences("dep-nonexistent-" + seq, 0, 1L, 8),
					"gcRevokedFences on missing deployment with non-zero expectedTerm must throw TermPreemptedException");

			// 4. 异步 GlobalCoordinator：空会话故障吊销必须置 LeaseState.REVOKED 且返回 SessionRevoked（非 NormalCloseUnbindFail），
			//    且 RECLAIM 已完成后 freezeReclaimEpoch 返回 null 不误杀活跃会话
			var global = new GlobalCoordinatorServer();
			global.setLeaseControlPlane(cpMem);
			global.setFenceDatabases(List.of(db));
			global.setShardMeta("dep-async-guards-" + seq, 0, 1, "127.0.0.1");
			global.start(InetAddress.getLoopbackAddress(), 0, globalConfigWithMemoryDb("lease_fence_audit_guards_" + seq));
			try (var a = new Node(nextId.getAndIncrement(), portOf(global), "lease_fence_audit_guards_" + seq)) {
				var coord = Objects.requireNonNull(global.getLeaseCoordinatorOrNull());
				var sm = (GlobalSessionManager<?>)readField(global, "sessionManager");
				@SuppressWarnings("unchecked")
				var sessions = (LongConcurrentHashMap<GlobalSessionManager.SessionHandle>)readField(global, "sessions");
				int sidA = a.app.getConfig().getServerId();
				var holderA = Objects.requireNonNull(sessions.get(sidA));
				long epA = holderA.permissionEpoch();

				// RECLAIM 不再处于 PENDING 时，freezeReclaimEpoch 必须返回 null 且不污染 localRevokedEpochs
				Assertions.assertNull(sm.freezeReclaimEpoch(coord, sidA, epA),
						"freezeReclaimEpoch must return null when epoch is no longer RECLAIM_PENDING");
				Assertions.assertFalse(coord.isEpochRevokedLocal(epA),
						"Aborted freezeReclaimEpoch must NOT mark live epoch locally revoked");
				Assertions.assertTrue(holderA.isActive());

				// 空会话（everGranted=false）故障冻结后必须为 REVOKED 且标记本地吊销
				holderA.setEverGranted(false);
				Assertions.assertFalse(holderA.everGranted());
				@SuppressWarnings({"unchecked", "rawtypes"})
				boolean froze = ((GlobalSessionManager)sm).freezeAndRevoke(holderA, false, true, false);
				Assertions.assertTrue(froze);
				Assertions.assertEquals("REVOKED", readField(holderA, "leaseState").toString(),
						"Fault-revoked empty session must transition to REVOKED, not CLOSED");
				Assertions.assertEquals(GlobalCoordinatorConst.SessionRevoked,
						GlobalSessionManager.inactiveSessionErrorCode(coord, holderA),
						"Fault-revoked empty session must return SessionRevoked, not NormalCloseUnbindFail");
				Assertions.assertEquals(GlobalCoordinatorConst.SessionRevoked,
						GlobalSessionManager.revokeResultErrorCode(coord, holderA, false),
						"Concurrent expiry loser on empty session must return SessionRevoked, not BindConflict");

				// P1-4：finishReclaim 遇 Modify 冲突必须在同一次 slotLock 内原子冻结并摘除 sessions，
				// 后续同会话 Reclaim 重试绝不能在无锁空窗抢先完成 RECLAIM
				int sidConflict = nextId.getAndIncrement();
				long epConflict = coord.allocateEpochAndRegister(sidConflict, sidConflict * 100L);
				@SuppressWarnings({"unchecked", "rawtypes"})
				var holderConflict = ((GlobalSessionManager.Host)readField(sm, "host"))
						.newHolder(sidConflict, sidConflict * 100L, epConflict, coord.getGlobalTerm(), 0);
				var conflictSocket = new Zeze.Net.AsyncSocket(null) {
					@Override
					public Type getType() {
						return Type.eServerSocket;
					}

					@Override
					protected void doClose(Throwable ex, boolean gracefully) {
					}

					@Override
					public boolean Send(byte[] bytes, int offset, int length) {
						return true;
					}

					@Override
					public Zeze.Util.TimeThrottle getTimeThrottle() {
						return null;
					}

					@Override
					public java.net.SocketAddress getRemoteAddress() {
						return null;
					}
				};
				Assertions.assertTrue(holderConflict.bindInitialSocket(conflictSocket));
				holderConflict.setReclaimPending(true);
				sessions.put(sidConflict, holderConflict);
				var reclaimRpc1 = new Zeze.Services.GlobalCoordinator.Reclaim() {
					@Override
					public void SendResult(Zeze.Net.Binary result) {
					}
				};
				reclaimRpc1.setSender(conflictSocket);
				Assertions.assertTrue(holderConflict.reclaimProgress().begin(conflictSocket.getSessionId(), reclaimRpc1));
				@SuppressWarnings({"unchecked", "rawtypes"})
				var smRaw = (GlobalSessionManager)sm;
				smRaw.finishReclaim(coord, holderConflict, reclaimRpc1, GlobalSessionManager.ReclaimResult.CONFLICT);
				Assertions.assertEquals(GlobalCoordinatorConst.SessionRevoked, reclaimRpc1.getResultCode(),
						"finishReclaim(conflict=true) must immediately revoke session");
				Assertions.assertFalse(holderConflict.isActive(),
						"finishReclaim(conflict=true) must freeze holder atomically inside slotLock");
				Assertions.assertNull(sessions.get(sidConflict),
						"finishReclaim(conflict=true) must remove holder from sessions atomically inside slotLock");
				Assertions.assertTrue(coord.isEpochRevokedLocal(epConflict),
						"finishReclaim(conflict=true) must mark epoch locally revoked inside slotLock");
				var reclaimRpc2 = new Zeze.Services.GlobalCoordinator.Reclaim() {
					@Override
					public void SendResult(Zeze.Net.Binary result) {
					}
				};
				smRaw.finishReclaim(coord, holderConflict, reclaimRpc2, GlobalSessionManager.ReclaimResult.INSTALLED);
				Assertions.assertEquals(GlobalCoordinatorConst.SessionRevoked, reclaimRpc2.getResultCode(),
						"Retry finishReclaim(conflict=false) must see SessionRevoked and never succeed");
			} finally {
				global.stop();
			}

			// 5. GlobalAgent.Agent.close() 重复调用不得误标污点；ClusterLeaseGuard 停服前先 recompute 捕获未回刷过期分片；
			//    Transaction.perform() 在 fatalStopping + 污点窗口必须抛 LeaseHaltedError
			var appConf = new Config();
			appConf.setServerId(nextId.getAndIncrement());
			appConf.setServiceManager("disable");
			var memDbConf = new Config.DatabaseConf();
			memDbConf.setName("");
			memDbConf.setDatabaseType(Config.DbType.Memory);
			memDbConf.setDatabaseUrl("mem://audit-client-guards-" + seq);
			appConf.getDatabaseConfMap().put("", memDbConf);
			var app = new Application("audit-client-guards-" + seq, appConf);
			var halted = new AtomicBoolean();
			app.setHaltHandlerForTest(code -> {
				halted.set(true);
				throw new Application.LeaseHaltedError(code, "halted-" + code);
			});
			var ga = new GlobalAgent(app, new String[]{"127.0.0.1_1", "127.0.0.1_2"}, 1);
			var agent0 = ga.getAgents()[0];
			var agent1 = ga.getAgents()[1];
			// 重复调用 close() 在 activeClose=true 时直接返回，不得落入 finally 误标污点
			writeField(agent0, "leaseState", GlobalAgent.LeaseState.DRAINING);
			writeField(agent0, "activeClose", true);
			agent0.close();
			Assertions.assertEquals(GlobalAgent.LeaseState.DRAINING, agent0.getLeaseState(),
					"Duplicate Agent.close() must return before finally without tainting DRAINING agent");
			Assertions.assertFalse(ga.isAnyLeaseTainted());

			// ClusterLeaseGuard.taintAllIfExpiredBeforeStop 必须先 recompute 捕获未刷进缓存的过期分片
			writeField(agent0, "leaseState", GlobalAgent.LeaseState.ACTIVE);
			writeField(agent0, "leaseDeadlineBootNanos", BootClock.bootTimeNanos() + TimeUnit.SECONDS.toNanos(30));
			writeField(agent1, "leaseState", GlobalAgent.LeaseState.ACTIVE);
			writeField(agent1, "leaseDeadlineBootNanos", BootClock.bootTimeNanos() - TimeUnit.SECONDS.toNanos(1));
			var guard = (Zeze.Transaction.ClusterLeaseGuard)readField(ga, "leaseGuard");
			writeField(guard, "minLeaseDeadlineBootNanos", BootClock.bootTimeNanos() + TimeUnit.SECONDS.toNanos(30));
			guard.taintAllIfExpiredBeforeStop(ga.getAgents());
			Assertions.assertTrue(ga.isAnyLeaseTainted(),
					"taintAllIfExpiredBeforeStop must recompute and catch newly expired shard");

			// Transaction.perform() 在 fatalStopping 或 checkpoint==null 窗口遇到污点必须直接 halt，不得静默返回 Procedure.Closed
			app.start();
			try {
				var processHalt = readField(app, "processHalt");
				writeField(app, "globalAgent", ga);
				writeField(processHalt, "fatalStopping", true);
				Assertions.assertThrows(Application.LeaseHaltedError.class,
						() -> app.newProcedure(() -> Procedure.Success, "FatalWindowProc").call(),
						"Transaction.perform must halt on tainted lease during fatalStopping window");
				Assertions.assertTrue(halted.get());

				// R17 P2-10: fatalStopping=false 但 checkpoint==null 且租约已污点时，同样必须 halt
				writeField(processHalt, "fatalStopping", false);
				var savedCpApp = readField(app, "checkpoint");
				writeField(app, "checkpoint", null);
				try {
					Assertions.assertThrows(Application.LeaseHaltedError.class,
							() -> app.newProcedure(() -> Procedure.Success, "NullCheckpointTaintedProc").call(),
							"Transaction.perform must halt on tainted lease when checkpoint == null");
				} finally {
					writeField(app, "checkpoint", savedCpApp);
				}
			} finally {
				writeField(app, "globalAgent", null);
				writeField(readField(app, "processHalt"), "fatalStopping", false);
				app.stop();
			}
		} finally {
			db.close();
		}
	}
}
