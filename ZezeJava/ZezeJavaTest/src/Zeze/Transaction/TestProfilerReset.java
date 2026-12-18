package Zeze.Transaction;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import harness.Fast;
import org.junit.jupiter.api.Test;

/**
 * T3-F3 回归：Profiler.reset() 原先以 count!=0 为门，onProcedureBegin 置位过
 * startTime 但全程无 Context（count==0）时 startTime 残留，随池化 Transaction
 * 污染同线程下一个事务的诊断输出。修复：reset() 无条件清零两个状态。
 */
@Fast
public class TestProfilerReset {
	@Test
	public void testResetClearsStartTimeWhenCountZero() {
		var transaction = Transaction.create(new Locks());
		try {
			var profiler = transaction.profiler;
			var name = getClass().getName();
			long now = System.nanoTime();
			profiler.onProcedureEnd(name, now, 3_000_000_000L);
			profiler.onProcedureBegin(name, now);
			profiler.reset();
			assertNull(Profiler.begin("stale"));
			profiler.reset();
			assertNull(Profiler.begin("still stale"));

			profiler.onProcedureBegin(name, now);
			try (var context = Profiler.begin("reactivated")) {
				assertNotNull(context);
			}
		} finally {
			Transaction.destroy();
		}
	}
}
