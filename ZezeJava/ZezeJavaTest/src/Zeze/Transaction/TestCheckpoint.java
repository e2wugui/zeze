package Zeze.Transaction;

import org.jspecify.annotations.Nullable;

import org.jspecify.annotations.NullMarked;

import Zeze.Serialize.ByteBuffer;
import Zeze.Transaction.Procedure;
import demo.App;
import demo.Module1.BValue;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

@SuppressWarnings("DataFlowIssue")
@NullMarked
public class TestCheckpoint {
	@BeforeEach
	public final void testInit() throws Exception {
		demo.App.startInstance();
	}

	@Test
	public final void testModeTable() throws Exception {
		var table = App.getInstance().demo_Module1.getTable1();
		Assertions.assertEquals(Procedure.Success, App.getInstance().Zeze.newProcedure(() -> {
			for (long key = 731101; key <= 731104; key++)
				table.getOrAdd(key).setInt_1(-1);
			return Procedure.Success;
		}, "checkpoint.seed").call());
		App.getInstance().Zeze.checkpointRun();
		Assertions.assertEquals(Procedure.Success, App.getInstance().Zeze.newProcedure(() -> {
			table.get(731101L);
			table.getOrAdd(731102L).setInt_1(222);
			return 0L;
		}, "12").call());
		Assertions.assertEquals(Procedure.Success, App.getInstance().Zeze.newProcedure(() -> {
			table.get(731103L);
			table.getOrAdd(731104L).setInt_1(444);
			return 0L;
		}, "34").call());
		Assertions.assertEquals(Procedure.Success, App.getInstance().Zeze.newProcedure(() -> {
			table.get(731102L);
			table.getOrAdd(731103L).setInt_1(333);
			return 0L;
		}, "23").call());
		App.getInstance().Zeze.checkpointRun();

		Assertions.assertEquals(-1, table.selectFromDatabase(731101L).getInt_1());
		Assertions.assertEquals(222, table.selectFromDatabase(731102L).getInt_1());
		Assertions.assertEquals(444, table.selectFromDatabase(731104L).getInt_1());
		Assertions.assertEquals(333, table.selectFromDatabase(731103L).getInt_1());
	}

	// 严格断言（不轮询）：这是"checkpointRun()返回即storage可读"产品契约的回归守卫——
	// dbh2远程提交自2026-11-12起CommitServer同步投递（decide+deliver串行后才应答），
	// 若回退为异步投递，本测试将立刻读空/读旧而红。
	@Test
	public final void testCp() throws Exception {
		Assertions.assertEquals(Procedure.Success, App.getInstance().Zeze.newProcedure(TestCheckpoint::ProcClear, "ProcClear").call());
		Assertions.assertEquals(Procedure.Success, App.getInstance().Zeze.newProcedure(this::ProcChange, "ProcChange").call());
		demo.App.getInstance().Zeze.checkpointRun();
		demo.Module1.Table1 table = demo.App.getInstance().demo_Module1.getTable1();
		var value = table.selectFromDatabase(731156L);
		Assertions.assertNotNull(value);
		var bValueTrans = new BValue();
		bValueTrans.decode(ByteBuffer.Wrap(bytesInTrans));
		Assertions.assertEquals(resetVersion(value), resetVersion(bValueTrans));
	}

	private static ByteBuffer resetVersion(Bean value) {
		value.version(0);
		var result = ByteBuffer.Allocate();
		value.encode(result);
		return result;
	}

	private static long ProcClear() {
		demo.App.getInstance().demo_Module1.getTable1().remove(731156L);
		return Procedure.Success;
	}

	private @Nullable ByteBuffer bytesInTrans;

	private long ProcChange() {
		BValue v = demo.App.getInstance().demo_Module1.getTable1().getOrAdd(731156L);
		v.setInt_1(1);
		bytesInTrans = ByteBuffer.Allocate();
		v.encode(bytesInTrans);
		return Procedure.Success;
	}
}
