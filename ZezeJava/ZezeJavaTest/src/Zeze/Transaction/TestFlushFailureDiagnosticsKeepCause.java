package Zeze.Transaction;

import static java.util.Objects.requireNonNull;

import org.jspecify.annotations.NullMarked;

import java.util.concurrent.atomic.AtomicInteger;

import Zeze.Application;
import Zeze.Config;
import Zeze.Transaction.Checkpoint;
import Zeze.Transaction.Record;
import harness.Fast;
import harness.FastServerIds;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

/**
 * Checkpoint.flushInternal 失败重抛前用 extractTableNames 组装诊断信息（表名清单），
 * 组装过程（再次遍历记录集）若抛出二次异常，会顶掉真正的 flush 失败原因——
 * 双重故障下原始 cause 丢失。
 *
 * 修复：诊断组装整体兜底，失败退化为占位，原始异常保持为 cause。
 * 用两轮各抛不同异常的 rigged 记录集精确构造双重故障。
 */
@Fast
@NullMarked
public class TestFlushFailureDiagnosticsKeepCause {
	// 独立serverId隔离本地zeze_cache目录与其他@Fast测试（16373，growth=1；上限16383）。
	private static final int SERVER_ID = FastServerIds.TEST_FLUSH_DIAGNOSTICS_KEEP_CAUSE;

	private static Application newApp() throws Exception {
		var conf = new Config();
		conf.setServiceManager("disable");
		conf.setServerId(SERVER_ID);
		conf.setDefaultTableConf(new Config.TableConf());
		var dbConf = new Config.DatabaseConf();
		dbConf.setDatabaseUrl("flush_diag_cause_" + conf.getServerId());
		conf.getDatabaseConfMap().putIfAbsent("", dbConf);
		return new Application("TestFlushFailureDiagnosticsKeepCause", conf);
	}

	@Test
	public void testDiagnosticsFailureDoesNotMaskFlushCause() throws Exception {
		var app = newApp();
		app.start();
		try {
			Checkpoint checkpoint = app.getCheckpoint();
			var source = new IllegalStateException("flush-source");
			var diagnostic = new NullPointerException("diagnostic-rethrow");
			var iterations = new AtomicInteger();
			// flush 和失败诊断会分别获取迭代器，轮次必须跨越两次调用。
			Iterable<Record> records = () -> {
				if (iterations.incrementAndGet() == 1)
					throw source;
				throw diagnostic;
			};
			var ex = Assertions.assertThrows(RuntimeException.class,
					() -> requireNonNull(checkpoint).flush(records));
			Assertions.assertTrue(iterations.get() >= 2, "未触发诊断阶段的二次故障");
			Assertions.assertSame(source, ex.getCause());
		} finally {
			app.stop();
		}
	}
}
