package Zeze.Transaction;

import java.util.UUID;
import Zeze.Config;
import Zeze.Util.StableHash;
import harness.Fast;
import org.jspecify.annotations.NullMarked;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 范式 D 通用 {@link LeaseFenceDatabaseContractSupport} 契约自检（Memory 后端在 Fast 套件中实时执行）。
 */
@Fast
@Timeout(30)
@NullMarked
public class TestLeaseFenceDatabaseContract {
	@Test
	void memoryBackendSatisfiesUnifiedLeaseFenceContract() throws Exception {
		var conf = new Config.DatabaseConf();
		conf.setDatabaseType(Config.DbType.Memory);
		conf.setDatabaseUrl("lease_fence_unified_" + UUID.randomUUID());
		var db = new DatabaseMemory(null, conf);
		try {
			var tableName = "t_fence_biz_" + UUID.randomUUID().toString().replace("-", "");
			var table = assertInstanceOf(Database.AbstractKVTable.class, db.openTable(tableName, StableHash.hash32(tableName)));
			try {
				LeaseFenceDatabaseContractSupport.verifyAll(
						db, table, LeaseFenceDatabaseContractSupport.ConcurrencyModel.OPTIMISTIC_CONFLICT);
			} finally {
				table.close();
			}

			// P2-10: 同事务内对同一 FenceKey 重复 checkAndAdvanceFence 出现 seq 倒退必须被拒绝
			db.activateFenceSlot("dep-dup-seq", 10L, 0);
			try (var tx = db.beginTransaction()) {
				db.checkAndAdvanceFence(tx, "dep-dup-seq", 10L, 0, 2L);
				db.checkAndAdvanceFence(tx, "dep-dup-seq", 10L, 0, 1L);
				assertThrows(LeaseFence.FenceRejectedException.class, tx::commit);
			}
		} finally {
			db.close();
		}
	}
}
