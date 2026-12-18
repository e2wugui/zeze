package Zeze.Transaction;

import static java.util.Objects.requireNonNull;

import org.jspecify.annotations.Nullable;

import org.jspecify.annotations.NullMarked;

import java.util.concurrent.atomic.AtomicReference;

import Zeze.Application;
import Zeze.Config;
import Zeze.Transaction.GoBackZeze;
import Zeze.Transaction.Procedure;
import Zeze.Transaction.Transaction;
import harness.Fast;
import harness.FastServerIds;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

/**
 * Transaction.perform 重试耗尽（TooManyTry）只返回错误码，驱动重做的原始异常
 * （GoBackZeze 等）与过程日志不随结果带出，事后只能翻日志且限频日志可能丢失末轮信息。
 *
 * 修复：perform 暂存最近一个异常轮的原始异常，终局 error 全栈记录，
 * 并经 Transaction.getLastRoundException() 可读。
 *
 * 构造：action 每轮直接 throwRedo（GoBackZeze 异常形态走 catch 的 case Redo 重试，
 * 持锁不释放不 sleep，256 轮快速耗尽），断言 TooManyTry 后事务上仍能读到末轮异常。
 */
@Fast
@NullMarked
public class TestTooManyTryKeepsLastException {
	// 独立serverId隔离本地zeze_cache目录与其他@Fast测试（16375，growth=1；上限16383）。
	private static final int SERVER_ID = FastServerIds.TEST_TOO_MANY_TRY_LAST_EXCEPTION;

	private static Application newApp() throws Exception {
		var conf = new Config();
		conf.setServiceManager("disable");
		conf.setServerId(SERVER_ID);
		conf.setDefaultTableConf(new Config.TableConf());
		var dbConf = new Config.DatabaseConf();
		dbConf.setDatabaseUrl("too_many_try_last_ex_" + conf.getServerId());
		conf.getDatabaseConfMap().putIfAbsent("", dbConf);
		return new Application("TestTooManyTryKeepsLastException", conf);
	}

	@Test
	public void testTooManyTryRetainsLastRoundException() throws Exception {
		var app = newApp();
		app.start();
		try {
			var lastThrown = new AtomicReference<@Nullable GoBackZeze>();
			var txnRef = new AtomicReference<@Nullable Transaction>();
			var result = app.newProcedure(() -> {
				try {
					requireNonNull(Transaction.getCurrent()).throwRedo(0, "Redo: constant conflict");
					return Procedure.Success; // unreachable
				} catch (GoBackZeze redo) {
					txnRef.set(Transaction.getCurrent());
					lastThrown.set(redo);
					throw redo;
				}
			}, "alwaysRedo").call();

			Assertions.assertEquals(Procedure.TooManyTry, result);
			var last = requireNonNull(lastThrown.get());
			Assertions.assertTrue(last.getMessage().contains("constant conflict"));
			Assertions.assertSame(last, requireNonNull(txnRef.get()).getLastRoundException());

			var atEntry = new AtomicReference<@Nullable Throwable>(last);
			Assertions.assertEquals(Procedure.Success, app.newProcedure(() -> {
				atEntry.set(requireNonNull(Transaction.getCurrent()).getLastRoundException());
				return Procedure.Success;
			}, "clean").call());
			Assertions.assertNull(atEntry.get(), "新事务 perform 开始时 lastRoundException 应清零");
			Assertions.assertNull(requireNonNull(txnRef.get()).getLastRoundException());
		} finally {
			app.stop();
		}
	}
}
