package Zeze.Transaction;

import harness.Fast;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * setInUse的并发首启动窗口：A/B同时首启动且global行不存在时，双方快照读都
 * 看不到对方未提交的行，都走插入分支；B的插入撞A未提交主键阻塞，A提交后
 * B的INSERT IGNORE/ON CONFLICT DO NOTHING被静默丢弃——若不校验插入行数并
 * 重读比较，cur_global<>in_global的一致性校验整体旁路，不同global的两个
 * 实例双双启动成功（ret=4防护恰在需要它的窗口失效）。
 * 过程体必须：插入后校验行数，为0即重读global并比较；MySQL为REPEATABLE READ，
 * 重读必须是FOR UPDATE锁定读（普通读仍是旧快照）。真实MySQL/PG服务不可用，
 * 这里对启动时下发的过程体文本做契约断言（行为确认待真实环境）。
 */
@Fast
public class TestSetInUseConcurrentGlobalCheck {

	private static void assertConflictPath(String sql, String insert, String reread, String mismatch) {
		var normalized = sql.replaceAll("--[^\\r\\n]*", "").replaceAll("\\s+", " ");
		int pos = 0;
		for (String step : new String[]{"SELECT data INTO cur_global", insert, "IF row_count = 0 THEN",
				reread, mismatch, "ROLLBACK"}) {
			int next = normalized.indexOf(step, pos);
			assertTrue(next >= 0, "冲突分支缺少或错序: " + step);
			pos = next + step.length();
		}
	}

	@Test
	public void pgReReadsGlobalWhenInsertNoOps() {
		assertConflictPath(DatabasePostgreSQL.PROC_SET_IN_USE_SQL, "ON CONFLICT (id) DO NOTHING",
				"SELECT data INTO cur_global FROM _ZezeDataWithVersion_ WHERE id=empty_bin;",
				"cur_global IS DISTINCT FROM in_global THEN ret_value := 4;");
	}

	@Test
	public void mySqlReReadsGlobalWithLockingRead() {
		assertConflictPath(DatabaseMySql.PROC_SET_IN_USE_SQL, "INSERT IGNORE INTO _ZezeDataWithVersion_",
				"SELECT data INTO cur_global FROM _ZezeDataWithVersion_ WHERE id=empty_bin FOR UPDATE;",
				"cur_global <> in_global THEN SET ret_value=4;");
	}
}
