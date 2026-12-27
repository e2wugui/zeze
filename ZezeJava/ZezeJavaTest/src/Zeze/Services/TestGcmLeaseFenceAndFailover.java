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
 * 范式 D（gcm-direct）端到端对抗与契约测试：
 * <ol>
 *     <li>数据库栅栏契约（懒激活、严格单调 seq、先吊销后激活墓碑保护、GC）；</li>
 *     <li>僵尸 Checkpoint 滞留写盘被 D-Direct _ZezeLeaseFence_ 确定性阻断并触发 halt，不覆盖新主数据；</li>
 *     <li>单库 commitEntered 后不确定异常在同槽位原位 seq+1 重试自愈，且迟到旧 seq 被拒绝；</li>
 *     <li>跨多库 commitEntered 后提交失败立即 TAINTED_HALT，不重放已提交库；</li>
 *     <li>读租约过期后 5 处读旁路（load/AllowDirtyWhenAllRead/selectCopy/selectDirty/walk/walkMemory/finalRollback）全部熔断；</li>
 *     <li>热备 GCM 切主 Modify-Only RECLAIM：保留健康 GS 的 Modify 锁、O(1) shareGen 失效旧 Share、超时自动 D-Direct 吊销失联 GS；</li>
 *     <li>GCM 分片拓扑变更（3->2 缩容）自动吊销孤立分片活跃租约且全局 epoch 严格单调；</li>
 *     <li>同步版 GlobalCacheManagerServer 范式 D 完整对等能力；</li>
 *     <li>多 GS 模式显式拒绝 TiKV Raw（distTxn=false）。</li>
 * </ol>
 */
@Fast
@Timeout(90)
public class TestGcmLeaseFenceAndFailover {
	private static final AtomicInteger nextId = new AtomicInteger(FastServerIds.TEST_GCM_LEASE_FENCE_AND_FAILOVER);

	private static Object readField(Object obj, String name) throws Exception {
		Field f = obj.getClass().getDeclaredField(name);
		f.setAccessible(true);
		return Objects.requireNonNull(f.get(obj));
	}

	private static void writeField(Object obj, String name, Object value) throws Exception {
		Field f = obj.getClass().getDeclaredField(name);
		f.setAccessible(true);
		f.set(obj, value);
	}

	private static int portOf(Object gcm) throws Exception {
		return Objects.requireNonNull(((TcpSocket)readField(gcm, "serverSocket")).getLocalInet()).getPort();
	}

	private static Config gcmConfigWithMemoryDb(String dbUrl) {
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

		Node(int serverId, int gcmPort, String dbUrl) throws Exception {
			this(serverId, gcmPort, dbUrl, CheckpointMode.Table);
		}

		Node(int serverId, int gcmPort, String dbUrl, CheckpointMode mode) throws Exception {
			var conf = new Config();
			conf.setServerId(serverId);
			conf.setServiceManager("disable");
			conf.setDefaultTableConf(new Config.TableConf());
			conf.setCheckpointMode(mode);
			conf.setCheckpointPeriod(3_600_000);
			conf.setGlobalCacheManagerHostNameOrAddress("127.0.0.1");
			conf.setGlobalCacheManagerPort(gcmPort);
			var db = new Config.DatabaseConf();
			db.setDatabaseType(Config.DbType.Memory);
			db.setDatabaseUrl(dbUrl);
			conf.getDatabaseConfMap().put("", db);
			app = new Application("GcmLeaseFence" + serverId, conf);
			app.setHaltHandlerForTest(haltExitCode::set);
			app.setSchemas(new demo.Schemas());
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
			app.stop();
		}
	}

	@Test
	public void testDatabaseFenceContractAndRevokeBeforeActivate() throws Exception {
		var dbConf = new Config.DatabaseConf();
		dbConf.setDatabaseType(Config.DbType.Memory);
		dbConf.setDatabaseUrl("lease_fence_contract_" + nextId.getAndIncrement());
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
		var gcm = new GlobalCacheManagerAsyncServer();
		gcm.setShardMeta("dep-zombie-" + baseId, 0, 1, "127.0.0.1");
		gcm.start(InetAddress.getLoopbackAddress(), 0, gcmConfigWithMemoryDb(dbUrl));
		try (var a = new Node(baseId, portOf(gcm), dbUrl);
			 var b = new Node(baseId + 1, portOf(gcm), dbUrl)) {
			// A 写入脏数据但未 flush（包括先吊销后首次激活槽位的场景！）
			a.write(1L, 100);
			a.write(2L, 101);
			Assertions.assertEquals(-1, a.stored(1L));

			// 模拟 A 挂起超过 GCM 租约期限：先停 A 的守护线程，推进 GCM 侧单调活跃时间并触发真实守护巡检
			Objects.requireNonNull(a.app.getAchillesHeelDaemon()).stopAndJoin();
			var sessions = (LongConcurrentHashMap<?>)readField(gcm, "sessions");
			var holderA = Objects.requireNonNull(sessions.get(baseId));
			writeField(holderA, "activeBootNanos", BootClock.bootTimeNanos() - TimeUnit.SECONDS.toNanos(120));
			var daemonMethod = GlobalCacheManagerAsyncServer.class.getDeclaredMethod("achillesHeelDaemon");
			daemonMethod.setAccessible(true);
			daemonMethod.invoke(gcm);

			// 等待异步 D-Direct 吊销与锁释放完成
			long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
			while (sessions.get(baseId) != null && System.nanoTime() < deadline)
				Thread.sleep(10);
			var acquired = (java.util.Map<?, ?>)readField(holderA, "acquired");
			while (!acquired.isEmpty() && System.nanoTime() < deadline)
				Thread.sleep(10);
			Assertions.assertTrue(acquired.isEmpty(), "GCM must release expired A keys after D-Direct revoke");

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
			gcm.stop();
		}
	}

	@Test
	public void testSingleDbUncertainCommitRetriesInPlaceWithNextSeq() throws Exception {
		Task.tryInitThreadPool();
		int baseId = nextId.getAndAdd(1);
		String dbUrl = "lease_fence_retry_" + baseId;
		var gcm = new GlobalCacheManagerAsyncServer();
		gcm.setShardMeta("dep-retry-" + baseId, 0, 1, "127.0.0.1");
		gcm.start(InetAddress.getLoopbackAddress(), 0, gcmConfigWithMemoryDb(dbUrl));
		try (var a = new Node(baseId, portOf(gcm), dbUrl)) {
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
			gcm.stop();
		}
	}

	@Test
	public void testMultiDbUncertainCommitHaltsWithoutReplay() throws Exception {
		Task.tryInitThreadPool();
		int baseId = nextId.getAndAdd(1);
		String dbUrl1 = "lease_fence_multidb1_" + baseId;
		String dbUrl2 = "lease_fence_multidb2_" + baseId;
		var gcmCfg = gcmConfigWithMemoryDb(dbUrl1);
		var dbConf2 = new Config.DatabaseConf();
		dbConf2.setName("db2");
		dbConf2.setDatabaseType(Config.DbType.Memory);
		dbConf2.setDatabaseUrl(dbUrl2);
		gcmCfg.getDatabaseConfMap().put("db2", dbConf2);

		var gcm = new GlobalCacheManagerAsyncServer();
		gcm.setShardMeta("dep-multidb-" + baseId, 0, 1, "127.0.0.1");
		gcm.start(InetAddress.getLoopbackAddress(), 0, gcmCfg);

		var conf = new Config();
		conf.setServerId(baseId);
		conf.setServiceManager("disable");
		conf.setDefaultTableConf(new Config.TableConf());
		conf.setCheckpointMode(CheckpointMode.Table);
		conf.setCheckpointPeriod(3_600_000);
		conf.setGlobalCacheManagerHostNameOrAddress("127.0.0.1");
		conf.setGlobalCacheManagerPort(portOf(gcm));
		var cdb1 = new Config.DatabaseConf();
		cdb1.setDatabaseType(Config.DbType.Memory);
		cdb1.setDatabaseUrl(dbUrl1);
		conf.getDatabaseConfMap().put("", cdb1);
		var cdb2 = new Config.DatabaseConf();
		cdb2.setName("db2");
		cdb2.setDatabaseType(Config.DbType.Memory);
		cdb2.setDatabaseUrl(dbUrl2);
		conf.getDatabaseConfMap().put("db2", cdb2);

		var app = new Application("GcmMultiDb" + baseId, conf);
		var haltCode = new AtomicInteger();
		app.setHaltHandlerForTest(haltCode::set);
		var t1 = new tflush();
		var t2 = new demo.Module1.tflush("second_db");
		app.setSchemas(new demo.Schemas());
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
			app.stop();
			gcm.stop();
		}
	}

	@Test
	public void testReadLeaseExpiryHaltsAllReadBypassesAndRollback() throws Exception {
		Task.tryInitThreadPool();
		int baseId = nextId.getAndAdd(1);
		String dbUrl = "lease_fence_bypasses_" + baseId;
		var gcm = new GlobalCacheManagerAsyncServer();
		gcm.setShardMeta("dep-bypass-" + baseId, 0, 1, "127.0.0.1");
		gcm.start(InetAddress.getLoopbackAddress(), 0, gcmConfigWithMemoryDb(dbUrl));
		try (var a = new Node(baseId, portOf(gcm), dbUrl)) {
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
			writeField(ga, "minLeaseDeadlineBootNanos", expiredDeadline);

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
					writeField(ga, "minLeaseDeadlineBootNanos", expiredDeadline);
				} catch (Exception e) {
					throw new RuntimeException(e);
				}
				return Procedure.LogicError;
			}, "RollbackAfterExpiry").call());
		} finally {
			gcm.stop();
		}
	}

	private static int startOnNonEphemeralPort(GlobalCacheManagerAsyncServer gcm, Config config) throws Exception {
		Throwable lastErr = null;
		for (int port = 38100; port < 38200; port++) {
			try {
				gcm.start(InetAddress.getLoopbackAddress(), port, config);
				return port;
			} catch (Throwable ex) {
				lastErr = ex;
				gcm.stop();
			}
		}
		throw new IllegalStateException("No free port in [38100, 38200)", lastErr);
	}

	private static GlobalCacheManagerAsyncServer startRebindWithRetry(String depId, int port, String dbUrl)
			throws Exception {
		Throwable lastErr = null;
		long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
		while (System.nanoTime() < deadline) {
			var gcm = new GlobalCacheManagerAsyncServer();
			gcm.setShardMeta(depId, 0, 1, "127.0.0.1");
			gcm.setLeaseTimeouts(4_000, 5_000);
			try {
				gcm.start(InetAddress.getLoopbackAddress(), port, gcmConfigWithMemoryDb(dbUrl));
				return gcm;
			} catch (Throwable ex) {
				lastErr = ex;
				gcm.stop();
				Thread.sleep(25);
			}
		}
		throw new IllegalStateException("Failed to rebind standby GCM on port " + port, lastErr);
	}

	private static void resetHaltAndExpire(Node node, GlobalAgent ga, GlobalAgent.Agent agent, long deadline) throws Exception {
		node.app.setHaltHandlerForTest(node.haltExitCode::set);
		writeField(node.app, "fatalStopping", false);
		writeField(ga, "anyTainted", false);
		writeField(agent, "leaseState", GlobalAgent.LeaseState.ACTIVE);
		writeField(agent, "leaseDeadlineBootNanos", deadline);
		writeField(ga, "minLeaseDeadlineBootNanos", deadline);
	}

	@Test
	public void testStandbyGcmFailoverModifyOnlyReclaimAndShareGenInvalidation() throws Exception {
		Task.tryInitThreadPool();
		int baseId = nextId.getAndAdd(3);
		String dbUrl = "lease_fence_failover_" + baseId;
		String depId = "dep-failover-" + baseId;

		var gcm1 = new GlobalCacheManagerAsyncServer();
		gcm1.setShardMeta(depId, 0, 1, "127.0.0.1");
		// 严格遵守心跳 < 读租约(4s) < GCM 回收/RECLAIM 超时(5s) 的范式 D 不变式
		gcm1.setLeaseTimeouts(4_000, 5_000);
		// 热备重绑复用同一端口：选用非 OS 临时端口段 [38100, 38999] 避免停机瞬间被并行测试出站连接抢占。
		int port = startOnNonEphemeralPort(gcm1, gcmConfigWithMemoryDb(dbUrl));

		GlobalCacheManagerAsyncServer gcm2 = null;
		try (var a = new Node(baseId, port, dbUrl);
			 var b = new Node(baseId + 1, port, dbUrl);
			 var c = new Node(baseId + 2, port, dbUrl)) {
			// B 写 key=2 并落库，A 读 key=2 持有 StateShare
			b.write(2L, 222);
			Assertions.assertEquals(222, a.read(2L));
			// A 持 key=1 的 Modify（脏未刷盘）
			a.write(1L, 111);
			// C 持 key=3 的 Modify（脏未刷盘），随后模拟 C 彻底断网失联
			c.write(3L, 333);
			long oldTermA = a.agent().getGcmTerm();
			int oldShareGenA = ((GlobalAgent)Objects.requireNonNull(a.app.getGlobalAgent())).getShareGen();

			// 切断 C 的连接与守护，模拟故障失联节点（不发 NormalClose）
			Objects.requireNonNull(c.app.getAchillesHeelDaemon()).stopAndJoin();
			var cConnector = (Zeze.Net.Connector)readField(c.agent(), "connector");
			cConnector.stop();

			// 模拟 GCM1 崩溃停机，立即在同一端口拉起热备 GCM2（共享同一业务库控制面）
			gcm1.stop();

			gcm2 = startRebindWithRetry(depId, port, dbUrl);

			var coord2 = Objects.requireNonNull(gcm2.getLeaseCoordinatorOrNull());
			Assertions.assertTrue(coord2.getGcmTerm() > oldTermA, "Standby GCM2 must advance gcmTerm");

			// 等待 A 与 B 自动 ReLogin + Modify-Only RECLAIM，且失联 C 在 1.2s RECLAIM 超时后被 D-Direct 吊销
			long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
			while ((coord2.isReclaiming()
					|| a.agent().getGcmTerm() < coord2.getGcmTerm()
					|| b.agent().getGcmTerm() < coord2.getGcmTerm())
					&& System.nanoTime() < deadline) {
				Thread.sleep(25);
			}
			Assertions.assertFalse(coord2.isReclaiming(), "GCM2 must exit RECLAIM into SERVING");
			Assertions.assertFalse(a.app.isHalted(), "Healthy GS A must survive failover without halting");
			Assertions.assertFalse(b.app.isHalted(), "Healthy GS B must survive failover without halting");
			Assertions.assertTrue(
					((GlobalAgent)Objects.requireNonNull(a.app.getGlobalAgent())).getShareGen() > oldShareGenA,
					"shareGen must increment on RECLAIM to invalidate old StateShare O(1)");

			// 验证 1：A 重建的 Modify(key=1) 仍在 GCM2 锁表中，B 读 key=1 会触发 Reduce(A) 刷出 111
			Assertions.assertEquals(111, b.read(1L));

			// 验证 2：A 旧的 StateShare(key=2) 已被 shareGen O(1) 作废；B 修改 key=2 为 223 后 A 必读到 223
			b.write(2L, 223);
			Assertions.assertEquals(223, a.read(2L));

			// 验证 3：失联 C 已被 RECLAIM 超时 D-Direct 吊销，其僵尸 Checkpoint 必须被 DB 栅栏拦截！
			Assertions.assertTrue(coord2.isEpochRevoked(c.agent().getPermissionEpoch()));
			Assertions.assertThrows(Application.LeaseHaltedError.class, () -> c.app.checkpointRun());
			Assertions.assertTrue(c.app.isHalted(), "Missing GS C must halt on zombie checkpoint after RECLAIM revoke");
		} finally {
			gcm1.stop();
			if (gcm2 != null)
				gcm2.stop();
		}
	}

	@Test
	public void testTopologyChangeRevokesOrphanShardLeasesAndMonotonicEpoch() throws Exception {
		var dbConf = new Config.DatabaseConf();
		dbConf.setDatabaseType(Config.DbType.Memory);
		dbConf.setDatabaseUrl("lease_fence_topology_" + nextId.getAndIncrement());
		var db = new DatabaseMemory(null, dbConf);
		try {
			var cp = new DatabaseLeaseControlPlane(db, List.of(db));
			var snap0 = cp.electLeaderAndBumpTerm("dep-topo", 0, "topo-3", 3, 16);
			var snap1 = cp.electLeaderAndBumpTerm("dep-topo", 1, "topo-3", 3, 16);
			var snap2 = cp.electLeaderAndBumpTerm("dep-topo", 2, "topo-3", 3, 16);

			long ep0 = cp.allocateEpochAndRegisterLease("dep-topo", 0, snap0.gcmTerm(), 1, 1001L);
			long ep1 = cp.allocateEpochAndRegisterLease("dep-topo", 1, snap1.gcmTerm(), 1, 1001L);
			long ep2 = cp.allocateEpochAndRegisterLease("dep-topo", 2, snap2.gcmTerm(), 1, 1001L);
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

			long epAfterShrink = cp.allocateEpochAndRegisterLease("dep-topo", 0, snapShrink.gcmTerm(), 2, 2002L);
			Assertions.assertTrue(epAfterShrink > ep2, "Epoch must keep increasing monotonically across topology changes");
		} finally {
			db.close();
		}
	}

	@Test
	@ResourceLock(value = "GlobalCacheManagerServer.instance", mode = ResourceAccessMode.READ_WRITE)
	public void testSyncGcmParadigmDParity() throws Exception {
		Task.tryInitThreadPool();
		int baseId = nextId.getAndAdd(2);
		String dbUrl = "lease_fence_sync_" + baseId;
		var gcm = GlobalCacheManagerServer.getInstance();
		gcm.resetLeaseConfig();
		gcm.setShardMeta("dep-sync-" + baseId, 0, 1, "127.0.0.1");
		gcm.start(InetAddress.getLoopbackAddress(), 0, gcmConfigWithMemoryDb(dbUrl));
		try (var a = new Node(baseId, portOf(gcm), dbUrl);
			 var b = new Node(baseId + 1, portOf(gcm), dbUrl)) {
			a.write(10L, 555);
			Assertions.assertEquals(555, b.read(10L));
			a.write(10L, 666);

			// 模拟同步版 GCM 守护吊销超时 A -> B 接管写 777 -> A 僵尸 Checkpoint 被 DB 栅栏拦截
			Objects.requireNonNull(a.app.getAchillesHeelDaemon()).stopAndJoin();
			var sessions = (LongConcurrentHashMap<?>)readField(gcm, "sessions");
			var holderA = Objects.requireNonNull(sessions.get(baseId));
			writeField(holderA, "activeBootNanos", BootClock.bootTimeNanos() - TimeUnit.SECONDS.toNanos(120));
			var daemonMethod = GlobalCacheManagerServer.class.getDeclaredMethod("achillesHeelDaemon");
			daemonMethod.setAccessible(true);
			daemonMethod.invoke(gcm);

			long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
			var acquired = (java.util.Map<?, ?>)readField(holderA, "acquired");
			while ((!acquired.isEmpty() || sessions.get(baseId) != null) && System.nanoTime() < deadline)
				Thread.sleep(10);
			Assertions.assertTrue(acquired.isEmpty());

			b.write(10L, 777);
			b.app.checkpointRun();
			Assertions.assertEquals(777, b.stored(10L));

			Assertions.assertThrows(Application.LeaseHaltedError.class, () -> a.app.checkpointRun());
			Assertions.assertTrue(a.app.isHalted());
			Assertions.assertEquals(777, b.stored(10L));
		} finally {
			gcm.stop();
			gcm.resetLeaseConfig();
		}
	}

	@Test
	public void testTikvRawRejectedUnderMultiGsGcm() throws Exception {
		int serverId = nextId.getAndIncrement();
		var conf = new Config();
		conf.setServerId(serverId);
		conf.setServiceManager("disable");
		conf.setDefaultTableConf(new Config.TableConf());
		conf.setGlobalCacheManagerHostNameOrAddress("127.0.0.1");
		conf.setGlobalCacheManagerPort(5002);
		var tikvConf = new Config.DatabaseConf();
		tikvConf.setDatabaseType(Config.DbType.Tikv);
		tikvConf.setDatabaseUrl("127.0.0.1:2379");
		tikvConf.setDistTxn(false);
		conf.getDatabaseConfMap().put("", tikvConf);

		// GcmLeaseCoordinator 启动路径也必须拒绝 TiKV Raw
		Assertions.assertThrows(IllegalStateException.class, () ->
				GcmLeaseCoordinator.open(conf, null, null, "dep-tikv", 0, 1, "127.0.0.1", 30_000, 35_000, 64));
	}

	@Test
	public void testConcurrentFirstInsertControlPlaneNoDualLeader() throws Exception {
		var dbConf = new Config.DatabaseConf();
		dbConf.setDatabaseType(Config.DbType.Memory);
		dbConf.setDatabaseUrl("lease_fence_cas_first_" + nextId.getAndIncrement());
		var db = new DatabaseMemory(null, dbConf);
		try {
			int threads = 8;
			var pool = java.util.concurrent.Executors.newFixedThreadPool(threads);
			var startGate = new java.util.concurrent.CountDownLatch(1);
			var futures = new ArrayList<java.util.concurrent.Future<Long>>(threads);
			for (int i = 0; i < threads; i++) {
				// 每个线程持独立 DatabaseLeaseControlPlane 实例模拟多 GCM 进程同时冷启动竞选
				var cp = new DatabaseLeaseControlPlane(db, List.of(db));
				futures.add(pool.submit(() -> {
					startGate.await();
					return cp.electLeaderAndBumpTerm("dep-cas-race", 0, "127.0.0.1", 1, 16).gcmTerm();
				}));
			}
			startGate.countDown();
			var terms = new java.util.HashSet<Long>();
			for (var f : futures)
				terms.add(f.get(15, TimeUnit.SECONDS));
			pool.shutdownNow();
			Assertions.assertEquals(threads, terms.size(),
					"Concurrent cold-start electLeaderAndBumpTerm must produce strictly distinct gcmTerms (no dual term=1): " + terms);
		} finally {
			db.close();
		}
	}

	@Test
	public void testSingleDbUncertainCommitPreCommitFailureOnRetryStillHalts() throws Exception {
		Task.tryInitThreadPool();
		int baseId = nextId.getAndAdd(1);
		String dbUrl = "lease_fence_ever_commit_" + baseId;
		var gcm = new GlobalCacheManagerAsyncServer();
		gcm.setShardMeta("dep-ever-" + baseId, 0, 1, "127.0.0.1");
		gcm.start(InetAddress.getLoopbackAddress(), 0, gcmConfigWithMemoryDb(dbUrl));
		try (var a = new Node(baseId, portOf(gcm), dbUrl)) {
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
			gcm.stop();
		}
	}

	@Test
	public void testReduceShareStaleShareGenDowngradesToInvalidAndAdditionalReadBypasses() throws Exception {
		Task.tryInitThreadPool();
		int baseId = nextId.getAndAdd(1);
		String dbUrl = "lease_fence_reduce_gen_" + baseId;
		var gcm = new GlobalCacheManagerAsyncServer();
		gcm.setShardMeta("dep-rgen-" + baseId, 0, 1, "127.0.0.1");
		gcm.start(InetAddress.getLoopbackAddress(), 0, gcmConfigWithMemoryDb(dbUrl));
		try (var a = new Node(baseId, portOf(gcm), dbUrl)) {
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
			var reduce = new Zeze.Services.GlobalCacheManager.Reduce(gkey, GlobalCacheManagerConst.StateShare);
			reduce.capturedShareGen = genBeforeReclaim;
			var bb = Zeze.Serialize.ByteBuffer.Wrap(gkey);
			bb.ReadInt4();
			a.table.reduceShare(reduce, bb);
			Assertions.assertEquals(GlobalCacheManagerConst.StateInvalid, reduce.Result.state,
					"Stale Reduce(StateShare) across RECLAIM must downgrade to StateInvalid instead of resurrecting StateShare");
			var modifyKeys = (java.util.Set<?>)readField(a.agent(), "modifyKeys");
			Assertions.assertFalse(modifyKeys.contains(gkey), "reduceShare must release modifyKeys");

			// 校验新增读旁路（walkCacheKey / selectFromDatabase / walkDatabaseRaw）在租约过期后全部熔断
			Objects.requireNonNull(a.app.getAchillesHeelDaemon()).stopAndJoin();
			long expired = BootClock.bootTimeNanos() - TimeUnit.SECONDS.toNanos(1);
			writeField(a.agent(), "leaseDeadlineBootNanos", expired);
			writeField(ga, "minLeaseDeadlineBootNanos", expired);

			Assertions.assertThrows(Application.LeaseHaltedError.class, () -> a.table.walkCacheKey(k -> true));
			resetHaltAndExpire(a, ga, a.agent(), expired);
			Assertions.assertThrows(Application.LeaseHaltedError.class, () -> a.table.selectFromDatabase(11L));
			resetHaltAndExpire(a, ga, a.agent(), expired);
			Assertions.assertThrows(Application.LeaseHaltedError.class, () -> a.table.walkDatabaseRaw((k, v) -> true));
		} finally {
			gcm.stop();
		}
	}

	@Test
	public void testDeposedOldGcmCannotRevokeLiveSessionAndStepsDown() throws Exception {
		Task.tryInitThreadPool();
		int baseId = nextId.getAndAdd(2);
		String dbUrl = "lease_fence_deposed_" + baseId;
		String depId = "dep-deposed-" + baseId;

		var gcm1 = new GlobalCacheManagerAsyncServer();
		gcm1.setShardMeta(depId, 0, 1, "127.0.0.1");
		gcm1.setLeaseTimeouts(30_000, 35_000);
		gcm1.start(InetAddress.getLoopbackAddress(), 0, gcmConfigWithMemoryDb(dbUrl));
		GlobalCacheManagerAsyncServer gcm2 = null;
		try (var a = new Node(baseId, portOf(gcm1), dbUrl)) {
			long epochA = a.agent().getPermissionEpoch();
			a.write(1L, 100);
			a.app.checkpointRun();

			// 热备 gcm2 接管并推进 gcmTerm = 2
			gcm2 = new GlobalCacheManagerAsyncServer();
			gcm2.setShardMeta(depId, 0, 1, "127.0.0.1");
			gcm2.setLeaseTimeouts(30_000, 35_000);
			gcm2.start(InetAddress.getLoopbackAddress(), 0, gcmConfigWithMemoryDb(dbUrl));
			var coord1 = Objects.requireNonNull(gcm1.getLeaseCoordinatorOrNull());
			var coord2 = Objects.requireNonNull(gcm2.getLeaseCoordinatorOrNull());
			Assertions.assertTrue(coord2.getGcmTerm() > coord1.getGcmTerm());

			// 旧主 gcm1 尝试反向吊销活跃 epochA：必须因 TermPreemptedException 被控制面拒绝并触发退位，绝不写库吊销 epochA！
			var cp = coord1.getControlPlane();
			Assertions.assertThrows(LeaseControlPlane.TermPreemptedException.class,
					() -> cp.markLeaseRevokedAndFence(depId, 0, coord1.getGcmTerm(), epochA, 64));
			Assertions.assertFalse(coord2.isEpochRevoked(epochA),
					"Deposed old GCM must NOT be able to revoke active lease on new leader");

			// 触发 gcm1 定期任期自检：gcm1 立即感知被抢占并置 deposed=true、isLeaderAuthorityValid=false
			writeField(coord1, "nextLeaderCheckBootNanos", 0L);
			coord1.tickReclaimTimeout();
			long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
			while (!coord1.isDeposed() && System.nanoTime() < deadline)
				Thread.sleep(10);
			Assertions.assertTrue(coord1.isDeposed(), "Old GCM coordinator must step down once term is preempted");
			Assertions.assertFalse(coord1.isLeaderAuthorityValid(), "Deposed GCM must refuse KeepAlive/Acquire renewals");

			// 健康 GS A 的数据库栅栏未被旧主破坏，仍可继续刷盘
			a.write(1L, 200);
			a.app.checkpointRun();
			Assertions.assertEquals(200, a.stored(1L));
		} finally {
			if (gcm2 != null)
				gcm2.stop();
			gcm1.stop();
		}
	}

	@Test
	public void testReclaimedPendingSessionExpiryMustFenceDbAndProcedurePropagatesHalt() throws Exception {
		Task.tryInitThreadPool();
		int baseId = nextId.getAndAdd(1);
		String dbUrl = "lease_fence_reclaim_exp_" + baseId;
		String depId = "dep-reclaim-exp-" + baseId;

		var gcm1 = new GlobalCacheManagerAsyncServer();
		gcm1.setShardMeta(depId, 0, 1, "127.0.0.1");
		gcm1.start(InetAddress.getLoopbackAddress(), 0, gcmConfigWithMemoryDb(dbUrl));
		long epochA;
		try (var a = new Node(baseId, portOf(gcm1), dbUrl)) {
			epochA = a.agent().getPermissionEpoch();
			a.write(1L, 100);
			// 验证 Procedure.call() 不吞掉 LeaseHaltedError
			Objects.requireNonNull(a.app.getAchillesHeelDaemon()).stopAndJoin();
			var ga = (GlobalAgent)Objects.requireNonNull(a.app.getGlobalAgent());
			long expired = BootClock.bootTimeNanos() - TimeUnit.SECONDS.toNanos(1);
			writeField(a.agent(), "leaseDeadlineBootNanos", expired);
			writeField(ga, "minLeaseDeadlineBootNanos", expired);
			Assertions.assertThrows(Application.LeaseHaltedError.class, () -> a.app.newProcedure(() -> {
				a.table.get(1L);
				return Procedure.Success;
			}, "HaltedProc").call());
		} finally {
			gcm1.stop();
		}
		// 模拟旧会话未 NormalClose（因 halt 跳过 NormalClose），重启新主进入 RECLAIM
		var gcm2 = new GlobalCacheManagerAsyncServer();
		gcm2.setShardMeta(depId, 0, 1, "127.0.0.1");
		gcm2.setLeaseTimeouts(500, 700);
		gcm2.start(InetAddress.getLoopbackAddress(), 0, gcmConfigWithMemoryDb(dbUrl));
		try {
			var coord2 = Objects.requireNonNull(gcm2.getLeaseCoordinatorOrNull());
			Assertions.assertTrue(coord2.isReclaiming(), "New GCM must enter RECLAIM for halted old epoch");
			long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
			while (coord2.isReclaiming() && System.nanoTime() < deadline)
				Thread.sleep(20);
			Assertions.assertFalse(coord2.isReclaiming(), "RECLAIM must complete after timeout");
			Assertions.assertTrue(coord2.isEpochRevoked(epochA), "Unreclaimed old epoch must be D-Direct revoked");
		} finally {
			gcm2.stop();
		}
	}

	@Test
	public void testImmediatelyModeFlushesDirtyOnReduceAndHaltsDirectlyOnFinalCommitFailure() throws Exception {
		Task.tryInitThreadPool();
		int baseId = nextId.getAndAdd(2);
		String dbUrl = "lease_fence_immediately_" + baseId;
		String depId = "dep-imm-" + baseId;
		var gcm = new GlobalCacheManagerAsyncServer();
		gcm.setShardMeta(depId, 0, 1, "127.0.0.1");
		gcm.start(InetAddress.getLoopbackAddress(), 0, gcmConfigWithMemoryDb(dbUrl));
		try (var a = new Node(baseId, portOf(gcm), dbUrl, CheckpointMode.Immediately);
			 var b = new Node(baseId + 1, portOf(gcm), dbUrl, CheckpointMode.Immediately)) {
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
			gcm.stop();
		}
	}

	@Test
	public void testControlPlaneMultiShardTermBumpTrimContractAndAtomicReclaim() throws Exception {
		Task.tryInitThreadPool();
		var dbConf = new Config.DatabaseConf();
		dbConf.setDatabaseType(Config.DbType.Memory);
		dbConf.setDatabaseUrl("lease_cp_adversarial_" + nextId.getAndIncrement());
		var db = new DatabaseMemory(null, dbConf);
		try {
			var cp = new DatabaseLeaseControlPlane(db, List.of(db));
			String dep = "dep-cp-adv";

			// 1. P0-6: 多片拓扑变更必须递增所有已知分片 term，迫使旧环残留分片退位
			var s0 = cp.electLeaderAndBumpTerm(dep, 0, "topo-v1", 2, 16);
			var s1 = cp.electLeaderAndBumpTerm(dep, 1, "topo-v1", 2, 16);
			Assertions.assertEquals(1L, s0.gcmTerm());
			Assertions.assertEquals(1L, s1.gcmTerm());

			var s0New = cp.electLeaderAndBumpTerm(dep, 0, "topo-v2", 3, 16);
			Assertions.assertEquals(2L, s0New.gcmTerm());
			Assertions.assertEquals(2L, cp.getCurrentTerm(dep, 1),
					"Topology change must also bump other shards' terms so old-ring shards step down");

			// 2. P0-8: minActiveEpoch 被长寿会话钉死导致 revokedEpochs 淘汰后，isEpochRevoked 仍必须返回 true
			long pinnedEp = cp.allocateEpochAndRegisterLease(dep, 0, s0New.gcmTerm(), 1, 1001L);
			long oldRevoked = cp.allocateEpochAndRegisterLease(dep, 0, s0New.gcmTerm(), 2, 1002L);
			cp.markLeaseRevokedAndFence(dep, 0, s0New.gcmTerm(), oldRevoked, 4);
			for (int i = 0; i < 4105; i++) {
				long ep = cp.allocateEpochAndRegisterLease(dep, 0, s0New.gcmTerm(), 100 + (i % 64), 2000L + i);
				cp.markLeaseRevokedAndFence(dep, 0, s0New.gcmTerm(), ep, 1);
			}
			Assertions.assertFalse(cp.isEpochRevoked(dep, pinnedEp), "Active pinned epoch must stay active");
			Assertions.assertTrue(cp.isEpochRevoked(dep, oldRevoked),
					"Evicted historical revoked epoch must still report revoked=true");

			// 3. P0-7 & P0-9: GcmLeaseCoordinator 满缓存淘汰不得踢出刚标记的 protectEpoch，且 tryCompleteReclaim 原子互斥
			var coord = GcmLeaseCoordinator.open(
					null, cp, List.of(db), dep, 0, 3, "topo-v2", 30_000, 35_000, 4);
			try {
				for (long ep = 10000L; ep < 10000L + 8192L; ep++)
					coord.markLocalRevoked(ep);
				coord.markLocalRevoked(10L);
				Assertions.assertTrue(coord.isEpochRevokedLocal(10L),
						"Newly marked protectEpoch=10 must NOT be immediately evicted by ascending trim");

				// 构造 RECLAIM 条目验证 tryCompleteReclaim 原子抢占
				Assertions.assertTrue(coord.tryCompleteReclaim(pinnedEp),
						"First tryCompleteReclaim on PENDING/unrevoked epoch succeeds");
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
		var gcm = new GlobalCacheManagerAsyncServer();
		gcm.setShardMeta("dep-r2-gs-" + baseId, 0, 1, "127.0.0.1");
		gcm.start(InetAddress.getLoopbackAddress(), 0, gcmConfigWithMemoryDb(dbUrl));
		try (var a = new Node(baseId, portOf(gcm), dbUrl)) {
			a.write(1L, 100);
			a.write(2L, 200);
			a.app.checkpointRun();

			// 1. P0-12: TableX.reduceInvalid 在缓存缺失（r == null）时绝不可误删 agent.modifyKeys 中并发重建的键
			var gkeyMissing = a.table.encodeGlobalKey(999L);
			var ga = (GlobalAgent)Objects.requireNonNull(a.app.getGlobalAgent());
			ga.onModifyAcquired(gkeyMissing);
			var reduce = new Zeze.Services.GlobalCacheManager.Reduce(gkeyMissing, GlobalCacheManagerConst.StateInvalid);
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
					writeField(ga, "minLeaseDeadlineBootNanos", expired);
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
			writeField(ga, "anyTainted", false);
			a.haltExitCode.set(0);
			Assertions.assertThrows(Application.LeaseHaltedError.class,
					() -> Application.haltAfterCheckpoint(a.app, 777));
			Assertions.assertEquals(777, a.haltExitCode.get(),
					"haltAfterCheckpoint must immediately halt on Long.MIN_VALUE deadline without signed underflow");
		} finally {
			gcm.stop();
		}
	}
}
