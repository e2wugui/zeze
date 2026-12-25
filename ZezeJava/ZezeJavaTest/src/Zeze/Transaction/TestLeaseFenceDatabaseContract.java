package Zeze.Transaction;

import java.util.UUID;
import Zeze.Config;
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
			var table = assertInstanceOf(Database.AbstractKVTable.class, db.openTable(tableName, Bean.hash32(tableName)));
			try {
				LeaseFenceDatabaseContractSupport.verifyAll(
						db, table, LeaseFenceDatabaseContractSupport.ConcurrencyModel.OPTIMISTIC_CONFLICT);
			} finally {
				table.close();
			}
		} finally {
			db.close();
		}
	}
}
