package Zeze.Transaction;

import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import Zeze.Serialize.ByteBuffer;
import org.jspecify.annotations.NullMarked;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 各后端（JDBC MySQL/PostgreSQL/SqlServer、MongoDB、TiKV distTxn、Memory）共用的范式 D
 * {@code _ZezeLeaseFence_} 栅栏契约验证助手。
 * <p>
 * 每次运行使用唯一 {@code deploymentId}，并在 {@code finally} 中吊销并 GC 清理自身测试行，不污染共享库。
 */
@NullMarked
final class LeaseFenceDatabaseContractSupport {
	enum ConcurrencyModel {
		/** 行锁/文档锁阻塞或写冲突重试等待在途事务提交（MySQL / PostgreSQL / SqlServer / MongoDB）。 */
		PESSIMISTIC_ROW_LOCK,
		/** 乐观快照冲突：revoke 先提交导致未决旧事务 commit 失败（TiKV Percolator / Memory）。 */
		OPTIMISTIC_CONFLICT
	}

	private LeaseFenceDatabaseContractSupport() {
	}

	static void verifyAll(Database db, Database.AbstractKVTable bizTable, ConcurrencyModel model) throws Exception {
		assertTrue(db.supportsLeaseFence(), "database must support Paradigm-D lease fence: " + db.getClass().getSimpleName());
		// 幂等建表/建集合校验
		db.ensureLeaseFenceTable();
		db.ensureLeaseFenceTable();

		var dep = "zeze_fence_" + UUID.randomUUID().toString().replace("-", "");
		long ep1 = 1001L;
		long epClean = 1002L;
		long ep2 = 1003L;
		int maxSlots = 8;

		try {
			// 1. 未激活槽位必须拒绝
			assertFenceRejected(db, bizTable, dep, ep1, 0, 1L, 100, 1000);
			assertNull(bizTable.find(integer(100)), "unactivated fence rejection must not persist business row");

			// 2. 激活槽位 0 并同事务提交业务数据 + 推进 seq=1
			db.activateFenceSlot(dep, ep1, 0);
			try (var tx = db.beginTransaction()) {
				db.checkAndAdvanceFence(tx, dep, ep1, 0, 1L);
				bizTable.replace(tx, integer(1), integer(11));
				tx.commit();
			}
			assertValue(bizTable, 1, 11);

			// 3. 重复 activate 不得将已有 seq=1 重置回 0；重复/倒退 seq 必须拒绝且不覆盖业务数据
			db.activateFenceSlot(dep, ep1, 0);
			assertFenceRejected(db, bizTable, dep, ep1, 0, 1L, 1, 999);
			assertFenceRejected(db, bizTable, dep, ep1, 0, 0L, 1, 998);
			assertValue(bizTable, 1, 11);

			// 4. 并发在途事务 vs D-Direct revokeFenceEpoch
			if (model == ConcurrencyModel.PESSIMISTIC_ROW_LOCK) {
				verifyPessimisticConcurrentRevoke(db, bizTable, dep, ep1, maxSlots);
			} else {
				verifyOptimisticConcurrentRevoke(db, bizTable, dep, ep1, maxSlots);
			}

			// 5. 吊销后继续推进更大 seq 必须被 FenceRejectedException 拒绝且回滚业务写
			assertFenceRejected(db, bizTable, dep, ep1, 0, 10L, 3, 33);
			assertNull(bizTable.find(integer(3)), "post-revoke write must be rolled back");

			// 6. 先吊销后激活墓碑保护：槽位 5 从未激活，吊销后再 activate 绝不得复活
			db.activateFenceSlot(dep, ep1, 5);
			assertFenceRejected(db, bizTable, dep, ep1, 5, 1L, 4, 44);
			assertNull(bizTable.find(integer(4)), "revoked-before-activate tombstone must block writes");

			// 7. 新 epoch 多槽位独立并发可用 + 干净关闭未吊销的 epClean + gcRevokedFences 清理全部低于 ep2 的旧行（含 ACTIVE）且保留活跃 ep2
			db.activateFenceSlot(dep, epClean, 0);
			try (var tx = db.beginTransaction()) {
				db.checkAndAdvanceFence(tx, dep, epClean, 0, 1L);
				bizTable.replace(tx, integer(8), integer(88));
				tx.commit();
			}
			assertValue(bizTable, 8, 88);

			db.activateFenceSlot(dep, ep2, 0);
			db.activateFenceSlot(dep, ep2, 1);
			try (var tx = db.beginTransaction()) {
				db.checkAndAdvanceFence(tx, dep, ep2, 0, 1L);
				bizTable.replace(tx, integer(5), integer(55));
				tx.commit();
			}
			try (var tx = db.beginTransaction()) {
				db.checkAndAdvanceFence(tx, dep, ep2, 1, 1L);
				bizTable.replace(tx, integer(6), integer(66));
				tx.commit();
			}
			assertValue(bizTable, 5, 55);
			assertValue(bizTable, 6, 66);

			db.gcRevokedFences(dep, ep2);
			try (var tx = db.beginTransaction()) {
				db.checkAndAdvanceFence(tx, dep, ep2, 0, 2L);
				bizTable.replace(tx, integer(5), integer(555));
				tx.commit();
			}
			assertValue(bizTable, 5, 555);
			// 验证 gcRevokedFences 推进了库侧单调 floor_epoch 底线：即使 ep1 旧墓碑已被物理删除，
			// 迟到的 activateFenceSlot(ep1) 也必须被 FenceRejectedException 硬拒绝，绝不可复活！
			assertThrows(LeaseFence.FenceRejectedException.class, () -> db.activateFenceSlot(dep, ep1, 0),
					"delayed activateFenceSlot below GC floor must be rejected");
			assertFenceRejected(db, bizTable, dep, ep1, 0, 1L, 7, 77);
			assertNull(bizTable.find(integer(7)), "below-floor epoch write must not persist");
			// R8 F5: 干净关闭未吊销的 epClean（原 STATE_ACTIVE）在 GC 后也必须物理删除，不得泄漏且后续提交必被拒绝
			assertFenceRejected(db, bizTable, dep, epClean, 0, 2L, 9, 99);
			assertNull(bizTable.find(integer(9)), "cleanly-closed epoch below GC floor must be removed and rejected");
		} finally {
			// 清理本用例写入的 _ZezeLeaseFence_ 行
			try {
				db.revokeFenceEpoch(dep, ep1, maxSlots);
				db.revokeFenceEpoch(dep, ep2, maxSlots);
				db.gcRevokedFences(dep, ep2 + 1);
			} catch (Throwable ignored) {
			}
		}
	}

	private static void verifyPessimisticConcurrentRevoke(
			Database db, Database.AbstractKVTable bizTable, String dep, long ep1, int maxSlots) throws Exception {
		var executor = Executors.newSingleThreadExecutor();
		boolean isMongo = db instanceof DatabaseMongoDb;
		try {
			boolean txACommitted = false;
			try (var txA = db.beginTransaction()) {
				db.checkAndAdvanceFence(txA, dep, ep1, 0, 2L);
				bizTable.replace(txA, integer(2), integer(22));

				// txA 持有槽位 0 行锁/文档锁未提交期间，异步发起 D-Direct 吊销
				var revokeFuture = executor.submit(() -> {
					db.revokeFenceEpoch(dep, ep1, maxSlots);
					return null;
				});
				if (!isMongo) {
					Thread.sleep(150);
					assertFalse(revokeFuture.isDone(),
							"D-Direct revokeFenceEpoch must wait for in-flight transaction holding fence slot");
				}
				try {
					txA.commit();
					txACommitted = true;
				} catch (RuntimeException ex) {
					if (!isMongo)
						throw ex;
					txA.rollback();
				}
				revokeFuture.get(15, TimeUnit.SECONDS);
			}
			if (txACommitted)
				assertValue(bizTable, 2, 22);
			else
				assertNull(bizTable.find(integer(2)), "aborted Mongo transaction must not persist business row");
		} finally {
			executor.shutdownNow();
			executor.awaitTermination(5, TimeUnit.SECONDS);
		}
	}

	private static void verifyOptimisticConcurrentRevoke(
			Database db, Database.AbstractKVTable bizTable, String dep, long ep1, int maxSlots) throws Exception {
		try (var txA = db.beginTransaction()) {
			db.checkAndAdvanceFence(txA, dep, ep1, 0, 2L);
			bizTable.replace(txA, integer(2), integer(22));

			// 乐观后端下 revoke 先提交；滞留未提交的 txA 随后 commit 必须失败且不落盘业务行
			db.revokeFenceEpoch(dep, ep1, maxSlots);
			assertThrows(RuntimeException.class, txA::commit,
					"stale optimistic transaction must fail commit after D-Direct revoke");
			txA.rollback();
		}
		assertNull(bizTable.find(integer(2)), "failed stale optimistic transaction must not persist business row");
	}

	private static void assertFenceRejected(Database db, Database.AbstractKVTable bizTable,
											String dep, long epoch, int slot, long seq,
											int bizKey, int bizVal) throws Exception {
		try (var tx = db.beginTransaction()) {
			var thrown = assertThrows(Throwable.class, () -> {
				db.checkAndAdvanceFence(tx, dep, epoch, slot, seq);
				bizTable.replace(tx, integer(bizKey), integer(bizVal));
				tx.commit();
			});
			assertTrue(thrown instanceof LeaseFence.FenceRejectedException
							|| Zeze.Util.Task.getRootCause(thrown) instanceof LeaseFence.FenceRejectedException,
					"expected FenceRejectedException, got: " + thrown);
			tx.rollback();
		}
	}

	private static ByteBuffer integer(int value) {
		var buffer = ByteBuffer.Allocate();
		buffer.WriteInt(value);
		return buffer;
	}

	private static void assertValue(Database.AbstractKVTable table, int key, int expected) {
		var value = table.find(integer(key));
		assertNotNull(value, "expected key to exist: " + key);
		assertEquals(expected, value.ReadInt());
		assertEquals(0, value.size());
	}
}
