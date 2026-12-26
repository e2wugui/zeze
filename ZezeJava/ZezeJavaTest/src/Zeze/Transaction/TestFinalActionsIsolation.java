package Zeze.Transaction;

import static java.util.Objects.requireNonNull;

import org.jspecify.annotations.NullMarked;

import harness.FastServerIds;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import Zeze.Application;
import Zeze.Config;
import Zeze.Transaction.Transaction;
import Zeze.Util.TaskSpec;
import demo.Module1.tMemorySize;
import harness.Fast;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

/**
 * FND7-02 回归：finalCommit/finalRollback 对 logActions 无逐项异常隔离。
 * 任一 logAction（如用户替换的 Procedure.logAction 注册的异常记录动作）抛错
 * 会吞掉后续 logActions、ChangeListener 通知与全部 whileCommit/whileRollback 回调
 * （典型是 Rpc 应答，丢失即静默丢语义）。修复后逐项 try-catch（与 triggerActions 同型）。
 */
@Fast
@NullMarked
public class TestFinalActionsIsolation {
	private static final AtomicInteger nextServerId = new AtomicInteger(FastServerIds.TEST_FINAL_ACTIONS_ISOLATION);

	private static Application newApp() throws Exception {
		var conf = new Config();
		conf.setServiceManager("disable");
		conf.setServerId(nextServerId.getAndIncrement());
		conf.setDefaultTableConf(new Config.TableConf());
		var dbConf = new Config.DatabaseConf();
		dbConf.setDatabaseUrl("finalactions_" + conf.getServerId());
		conf.getDatabaseConfMap().putIfAbsent("", dbConf);
		return new Application("TestFinalActionsIsolation@" + conf.getServerId(), conf);
	}

	@Test
	public void reentrantLogActionsDoNotInterruptFinalization() throws Exception {
		var app = Map2TestSupport.newApp("reentrantLogActions");
		try {
			var table = (demo.Module1.tflush)requireNonNull(app.getTable("demo_Module1_tflush"));
			var events = new ArrayList<String>();
			table.getChangeListenerMap().addListener((key, record) -> events.add("listener"));
			for (long result : new long[]{Procedure.Success, Procedure.LogicError}) {
				events.clear();
				Assertions.assertEquals(result, app.newProcedure(() -> {
					var txn = requireNonNull(Transaction.getCurrent());
					txn.addLogAction(() -> {
						events.add("first");
						txn.addLogAction(() -> events.add("reentrant"));
					});
					txn.addLogAction(() -> events.add("second"));
					Transaction.whileCommit(() -> events.add("commit"));
					Transaction.whileRollback(() -> events.add("rollback"));
					table.getOrAdd(1L).setInt_1((int)result);
					return result;
				}, "reentrantLog").call());
				Assertions.assertEquals(result == Procedure.Success
						? List.of("first", "second", "listener", "commit")
						: List.of("first", "second", "rollback"), events);
			}
		} finally {
			app.stop();
		}
	}

	@Test
	public void testThrowingLogActionNotSwallowCommitCallbacks() throws Exception {
		var app = newApp();
		var table = new tMemorySize();
		app.addTable("", table);
		app.start();
		try {
			var failed = new AtomicInteger();
			var following = new AtomicInteger();
			var callback = new AtomicInteger();
			var rc = TaskSpec.ofProcedure(app.newProcedure(() -> {
				var t = Transaction.getCurrent();
				// 第一个logAction抛错，第二个必须仍执行。
				requireNonNull(t).addLogAction(() -> {
					failed.incrementAndGet();
					throw new RuntimeException("logAction boom-commit");
				});
				t.addLogAction(following::incrementAndGet);
				Transaction.whileCommit(callback::incrementAndGet);
				table.put(1L, new demo.Bean1());
				return 0L;
			}, "FinalActions.commit")).call();
			Assertions.assertEquals(0L, rc);
			Assertions.assertEquals(1, failed.get(), "throwing logAction");
			Assertions.assertEquals(1, following.get(), "following logAction");
			Assertions.assertEquals(1, callback.get(), "final callback");
		} finally {
			app.stop();
		}
	}

	@Test
	public void testThrowingLogActionNotSwallowRollbackCallbacks() throws Exception {
		var app = newApp();
		var table = new tMemorySize();
		app.addTable("", table);
		app.start();
		try {
			var failed = new AtomicInteger();
			var following = new AtomicInteger();
			var callback = new AtomicInteger();
			var rc = TaskSpec.ofProcedure(app.newProcedure(() -> {
				var t = Transaction.getCurrent();
				requireNonNull(t).addLogAction(() -> {
					failed.incrementAndGet();
					throw new RuntimeException("logAction boom-rollback");
				});
				t.addLogAction(following::incrementAndGet);
				Transaction.whileRollback(callback::incrementAndGet);
				table.put(2L, new demo.Bean1());
				return 1L; // 非0：rollback → finalRollback
			}, "FinalActions.rollback")).call();
			Assertions.assertEquals(1L, rc);
			Assertions.assertEquals(1, failed.get(), "throwing logAction");
			Assertions.assertEquals(1, following.get(), "following logAction");
			Assertions.assertEquals(1, callback.get(), "final callback");
		} finally {
			app.stop();
		}
	}
}
