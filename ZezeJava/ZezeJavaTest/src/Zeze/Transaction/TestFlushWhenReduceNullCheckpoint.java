package Zeze.Transaction;

import harness.FastServerIds;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.InvocationTargetException;
import static java.util.Objects.requireNonNull;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import Zeze.Application;
import Zeze.Config;
import demo.Module1.Table3;
import harness.Fast;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * FND7-55 回归：stop窗口内Reduce降级路径（reduceShare/reduceInvalid/reduceInvalidAllLocalOnly）
 * 对null Checkpoint解引用——TableX.flushWhenReduce把getZeze().getCheckpoint()无判空传给
 * RelativeRecordSet.flushWhenReduce(@NotNull Checkpoint)，终检点已过后到达的Reduce直接NPE，
 * "降级前先落库"（durability-before-downgrade）承诺被打破且异常不可辨。
 * 修复：checkpoint==null时抛IllegalStateException——Reduce由finally以默认
 * StateReduceException fail-safe应答（对端acquire失败重试），本地不再静默NPE、
 * 不把未落库的降级当成功应答（那会让GlobalCoordinator把权限授予他人后跨进程丢失更新）。
 * 说明：FND7-54的停机拒绝生效后，通过公开API在checkpoint==null时已无法产生新的脏记录，
 * 到达此守卫只剩极窄的残余竞态——用反射直接调用私有flushWhenReduce钉死守卫行为
 * （临时模拟终检点清空引用的窗口，保留真实脏记录）。
 */
@Fast
public class TestFlushWhenReduceNullCheckpoint {
	// 独立serverId+url：@Fast类并行时避免本地RocksCache目录互撞（对齐TestCheckpointRunThreadSentinel）。
	private static final int SERVER_ID = FastServerIds.TEST_FLUSH_WHEN_REDUCE_NULL_CHECKPOINT;

	private Application app;
	private Table3 table;

	@BeforeEach
	public void setUp() throws Exception {
		var conf = new Config();
		conf.setServiceManager("disable");
		conf.setCheckpointPeriod(3_600_000);
		conf.setServerId(SERVER_ID);
		conf.setDefaultTableConf(new Config.TableConf()); // 裸Config不会补默认值
		var dbConf = new Config.DatabaseConf();
		dbConf.setDatabaseType(Config.DbType.Memory);
		dbConf.setDatabaseUrl("reduce_flush_" + SERVER_ID);
		conf.getDatabaseConfMap().put("", dbConf);
		app = new Application("TestFlushWhenReduceNullCheckpoint", conf);
		table = new Table3();
		app.addTable("", table);
		app.start();
	}

	@AfterEach
	public void tearDown() throws Exception {
		if (app.getStartState() != Application.StartState.eStopped)
			app.stop(); // 已停实例幂等
	}

	@Test
	public void testExplicitIllegalStateInsteadOfNpeWhenCheckpointStopped() throws Exception {
		assertEquals(Procedure.Success, app.newProcedure(() -> {
			table.getOrAdd(1L).setInt_1(42);
			return Procedure.Success;
		}, "seed dirty record").call());
		var record = requireNonNull(requireNonNull(table.getCache()).get(1L));
		assertTrue(record.getDirty());
		assertNull(table.selectFromDatabase(1L));
		var method = TableX.class.getDeclaredMethod("flushWhenReduce", Record.class);
		method.setAccessible(true);
		var field = Application.class.getDeclaredField("checkpoint");
		field.setAccessible(true);
		var checkpoint = requireNonNull(app.getCheckpoint());
		try {
			field.set(app, null);
			var ex = assertThrows(InvocationTargetException.class, () -> method.invoke(table, record));
			assertInstanceOf(IllegalStateException.class, ex.getCause());
			assertTrue(record.getDirty());
			assertNull(table.selectFromDatabase(1L));
		} finally {
			field.set(app, checkpoint);
		}
		checkpoint.flush(java.util.List.of(record));
		assertEquals(42, requireNonNull(table.selectFromDatabase(1L)).getInt_1());
	}
}
