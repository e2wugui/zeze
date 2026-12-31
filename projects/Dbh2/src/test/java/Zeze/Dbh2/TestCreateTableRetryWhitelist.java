package Zeze.Dbh2;

import org.jspecify.annotations.Nullable;

import harness.Extra;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import Zeze.Config;
import Zeze.Dbh2.Database;
import Zeze.Dbh2.Dbh2AgentManager;
import Zeze.Dbh2.Master.MasterAgent;
import Zeze.Dbh2.Master.MasterTable;
import Zeze.Util.Action3;
import Zeze.Util.Task;
import harness.Fast;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/**
 * FND19 GA-D04回归：客户端建表异步重试+错误码白名单+总预算（拍板方案A）。
 * eTableNotFound/eTooFewManager是master/manager空窗的暂时性失败（master侧createTable
 * 幂等），1s起指数退避封顶30s重试；其他错误码（配置类）立即失败。
 * bug时一次失败即setException，openTable的waitReady直接抛，master重启窗口内启动的
 * 应用崩溃循环。钉住两个契约：白名单码前两次失败第三次成功→waitReady成功；
 * 非白名单码立即失败且不重试。
 * 形态：纯桩直构——MasterAgent.createTableAsync脚本化返回码序列（成功时返回空分桶表，
 * 不触发openBucket），Dbh2AgentManager只覆写openDatabase返回该桩。
 */
@Fast
@Extra
public class TestCreateTableRetryWhitelist {

	// 建表结果脚本化的master：按序返回rc，rc==0返回空分桶表（isNew=true）。
	// 调用序列：首次在测试线程（Dbh2Table构造内同步发起），重试在Task调度线程；
	// 串行推进（下一次重试在上一次回调后才调度），ArrayDeque无并发访问。
	private static final class ScriptedMasterAgent extends MasterAgent {
		private final ArrayDeque<Integer> script = new ArrayDeque<>();
		final AtomicInteger attempts = new AtomicInteger();
		int timeoutMs;

		ScriptedMasterAgent(Integer... rcs) {
			super(new Config());
			script.addAll(List.of(rcs));
		}

		@Override
		public void createTableAsync(String database, String table,
									 Action3<Integer, Boolean, MasterTable.@Nullable Data> callback, int timeoutMs) {
			this.timeoutMs = timeoutMs;
			createTableAsync(database, table, callback);
		}

		@Override
		public void createTableAsync(String database, String table,
									 Action3<Integer, Boolean, MasterTable.@Nullable Data> callback) {
			attempts.incrementAndGet();
			var rc = script.remove();
			try {
				if (rc == 0)
					callback.run(0, true, new MasterTable.Data());
				else
					callback.run(rc, false, null);
			} catch (Exception e) {
				throw new RuntimeException(e);
			}
		}
	}

	private static Database.Dbh2Table openTable(Dbh2AgentManager manager) {
		var conf = new Config.DatabaseConf();
		conf.setDatabaseType(Config.DbType.Dbh2);
		conf.setDatabaseUrl("dbh2://127.0.0.1:11000/dbh2d04");
		conf.setName("dbh2");
		var database = new Database(null, manager, conf);
		database.start();
		return (Database.Dbh2Table)database.openTable("t1", 1);
	}

	private static Dbh2AgentManager manager(Path dir, MasterAgent master) throws Exception {
		Task.tryInitThreadPool();
		return new Dbh2AgentManager(Config.load(Dbh2AgentStubSupport.writeRemoteCommitConfig(dir).toString())) {
			@Override
			public MasterAgent openDatabase(String masterName, String databaseName) {
				return master;
			}
		};
	}

	static void assertRetried(Path dir, Integer... script) throws Exception {
		var master = new ScriptedMasterAgent(script);
		var manager = manager(dir, master);
		try {
			var table = openTable(manager);
			table.waitReady();
			Assertions.assertEquals(script.length, master.attempts.get(), List.of(script).toString());
			Assertions.assertTrue(table.isNew(), "成功回调的 isNew 必须传播");
		} finally {
			manager.stop();
		}
	}

	@Timeout(60)
	@Test
	public void testWhitelistRetriedUntilSuccess(@TempDir Path tempDir) throws Exception {
		assertRetried(tempDir, MasterAgent.eTableNotFound, MasterAgent.eTooFewManager, 0);
	}

	@Test
	@Timeout(10)
	void remainingBudgetLimitsRpcAndPreventsLateRetry(@TempDir Path tempDir) throws Exception {
		var master = new ScriptedMasterAgent(MasterAgent.eTooFewManager, 0);
		var manager = manager(tempDir, master);
		long previous = Database.Dbh2Table.createTableRetryBudgetMs;
		try {
			Database.Dbh2Table.createTableRetryBudgetMs = 250;
			var table = openTable(manager);
			try {
				var error = Assertions.assertThrows(RuntimeException.class, table::waitReady);
				Assertions.assertTrue(error.getMessage().contains("budget exhausted"));
				Assertions.assertTrue(master.timeoutMs > 0 && master.timeoutMs <= 250);
				Assertions.assertEquals(1, master.attempts.get());
			} finally {
				table.close();
			}
		} finally {
			Database.Dbh2Table.createTableRetryBudgetMs = previous;
			manager.stop();
		}
	}

	@Timeout(60)
	@Test
	public void testTimeoutRetriedUntilSuccess(@TempDir Path tempDir) throws Exception {
		assertRetried(tempDir, (int)Zeze.Transaction.Procedure.Timeout, 0);
	}

	@Timeout(10)
	@Test
	public void testOtherCodeFailsImmediately(@TempDir Path tempDir) throws Exception {
		var master = new ScriptedMasterAgent(MasterAgent.eDatabaseNotFound, 0); // 误重试将立即成功，使拒绝断言失败
		var manager = manager(tempDir, master);
		try {
			var table = openTable(manager);
			var ex = Assertions.assertThrows(RuntimeException.class, table::waitReady);
			Assertions.assertTrue(ex.getMessage().contains("rc=" + MasterAgent.eDatabaseNotFound),
					"失败必须携带原始错误码: " + ex.getMessage());
			Assertions.assertEquals(1, master.attempts.get(), "非白名单码（配置类错误）不得重试");
		} finally {
			manager.stop();
		}
	}
}
