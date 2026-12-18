package Zeze.Transaction;

import static java.util.Objects.requireNonNull;

import org.jspecify.annotations.Nullable;

import org.jspecify.annotations.NullMarked;

import harness.FastServerIds;
import java.util.concurrent.atomic.AtomicInteger;

import Zeze.Application;
import Zeze.Config;
import Zeze.Util.TaskSpec;
import demo.Bean1;
import demo.Module1.BValue;
import demo.Module1.Table1;
import harness.Fast;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

/**
 * FND7-06 回归：PList2.set/add(index) 先 initRootInfoWithRedo 后越界检查。
 * 挂接直接改写bean归属且不受事务回滚保护：越界IOOBE后调用方catch继续时，item携带
 * 脏归属——复用（再加入任何容器）抛HasManagedException，原位字段修改的日志被encode期
 * 静默丢弃。修复：先按getList()验界（set要求0<=index<size，add要求0<=index<=size）
 * 再挂接，异常类型仍为IOOBE（FND6-02"先验后挂"判例的越界维度）。
 */
@Fast
@NullMarked
public class TestPList2AttachOrder {
	private static final AtomicInteger nextServerId = new AtomicInteger(FastServerIds.TEST_PLIST2_ATTACH_ORDER);

	private static Application newApp() throws Exception {
		var conf = new Config();
		conf.setServiceManager("disable");
		conf.setServerId(nextServerId.getAndIncrement());
		conf.setDefaultTableConf(new Config.TableConf());
		var dbConf = new Config.DatabaseConf();
		dbConf.setDatabaseUrl("plist2_attach_" + conf.getServerId());
		conf.getDatabaseConfMap().putIfAbsent("", dbConf); // Memory库，独立url=独立存储
		var app = new Application("TestPList2AttachOrder@" + conf.getServerId(), conf);
		// Table1是关系映射表，open需要Schemas（对齐TestDynamicBeanCollect的搭建方式）。
		app.setSchemas(new demo.Schemas());
		app.addTable(requireNonNull(conf.getTableConf("demo_Module1_Table1")).getDatabaseName(), new Table1());
		app.start();
		return app;
	}

	@Test
	public void testOutOfBoundsCheckedBeforeAttach() throws Exception {
		var app = newApp();
		var table = (Table1)app.getTable("demo_Module1_Table1");
		Assertions.assertNotNull(table);
		try {
			// 建记录：list9托管，size=1。
			Assertions.assertEquals(0L, TaskSpec.ofProcedure(app.newProcedure(() -> {
				var v = new BValue();
				v.getList9().add(new Bean1());
				table.insert(1L, v);
				return 0L;
			}, "TestPList2Attach.setup")).call());

			// 越界set/add：IOOBE必须抛出，且item不得被挂接（调用方catch后继续，事务正常提交）。
			final var items = new Bean1[4];
			Assertions.assertEquals(0L, TaskSpec.ofProcedure(app.newProcedure(() -> {
				var list = table.getOrAdd(1L).getList9();
				var size = list.size();
				for (var i = 0; i < 4; i++)
					items[i] = new Bean1();
				Assertions.assertThrows(IndexOutOfBoundsException.class, () -> list.set(size, items[0]), "set(size)");
				Assertions.assertThrows(IndexOutOfBoundsException.class, () -> list.add(size + 1, items[1]), "add(size + 1)");
				Assertions.assertThrows(IndexOutOfBoundsException.class, () -> list.set(-1, items[2]), "set(-1)");
				Assertions.assertThrows(IndexOutOfBoundsException.class, () -> list.add(-1, items[3]), "add(-1)");
				return 0L;
			}, "TestPList2Attach.oob")).call());

			for (var i = 0; i < 4; i++)
				Assertions.assertFalse(items[i].isManaged(),
						"越界set/add的item不得携带脏归属（isManaged必须为false），item[" + i + "]");

			// 脏归属的实质危害验证：未被挂接的item可以正常复用（加入容器不得抛HasManagedException）。
			final var sizeAfterReuse = new int[] {-1};
			Assertions.assertEquals(0L, TaskSpec.ofProcedure(app.newProcedure(() -> {
				table.getOrAdd(1L).getList9().add(items[0]); // 复用越界set的item
				sizeAfterReuse[0] = table.getOrAdd(1L).getList9().size();
				return 0L;
			}, "TestPList2Attach.reuse")).call());
			Assertions.assertEquals(2, sizeAfterReuse[0]);

			// 合法index行为不变：set返回旧值，add中间插入。
			final var oldSet = new @Nullable Bean1[] {null};
			final var sizeAfterLegal = new int[] {-1};
			Assertions.assertEquals(0L, TaskSpec.ofProcedure(app.newProcedure(() -> {
				var list = table.getOrAdd(1L).getList9();
				oldSet[0] = list.set(0, new Bean1());
				list.add(1, new Bean1());
				sizeAfterLegal[0] = list.size();
				return 0L;
			}, "TestPList2Attach.legal")).call());
			Assertions.assertNotNull(oldSet[0]);
			Assertions.assertEquals(3, sizeAfterLegal[0]);

			// 第二项已经受管时必须真正进入挂接阶段并中止；最终回滚不保证前项解除归属。
			Assertions.assertEquals(Procedure.AbortException, app.newProcedure(() -> {
				var list = requireNonNull(table.get(1L)).getList9();
				list.addAll(java.util.List.of(new Bean1(), list.get(0)));
				return Procedure.Success;
			}, "TestPList2Attach.managedTail").call());
			Assertions.assertEquals(Procedure.Success, app.newProcedure(() -> {
				Assertions.assertEquals(3, requireNonNull(table.get(1L)).getList9().size());
				return Procedure.Success;
			}, "TestPList2Attach.afterAbort").call());
		} finally {
			app.stop();
		}
	}
}
