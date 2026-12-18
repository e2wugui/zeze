package Zeze.Transaction;

import org.jspecify.annotations.NullMarked;

import Zeze.Transaction.Procedure;
import Zeze.Transaction.Transaction;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import Zeze.Util.TaskSpec;
import demo.App;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Created by zyao on 2021/11/24 11:15
 */
@NullMarked
public class TestProcedureRedo {

	@BeforeEach
	public final void testInit() throws Exception {
		App.getInstance().Start();
	}

	@AfterEach
	public void testCleanup() {
		Assertions.assertEquals(Procedure.Success, App.getInstance().getZeze().newProcedure(() -> {
			java.util.Objects.requireNonNull(App.getInstance().demo_Module1).getTable1().remove(16785L);
			return Procedure.Success;
		}, "redo.cleanup").call());
	}

	@Test
	public void testProcedureRedo() throws Exception {
		var app = App.getInstance().getZeze();
		var table = java.util.Objects.requireNonNull(App.getInstance().demo_Module1).getTable1();
		Assertions.assertEquals(Procedure.Success, app.newProcedure(() -> {
			var row = table.getOrAdd(16785L);
			row.setLong2(1L);
			row.getMap15().clear();
			row.getMap15().put(1L, 100L);
			return Procedure.Success;
		}, "redo.seed").call());

		var readOld = new CountDownLatch(1);
		var writerDone = new CountDownLatch(1);
		var attempts = new AtomicInteger();
		var commits = new AtomicInteger();
		var committedValue = new AtomicLong();
		var reader = TaskSpec.ofProcedure(app.newProcedure(() -> {
			var row = java.util.Objects.requireNonNull(table.get(16785L));
			long key = row.getLong2();
			long value = java.util.Objects.requireNonNull(row.getMap15().get(key));
			Transaction.whileCommit(() -> {
				commits.incrementAndGet();
				committedValue.set(value);
			});
			if (attempts.incrementAndGet() == 1) {
				Assertions.assertEquals(100L, value);
				readOld.countDown();
				Assertions.assertTrue(writerDone.await(10, TimeUnit.SECONDS), "写事务未结束");
			}
			return Procedure.Success;
		}, "redo.reader")).submitNow();

		try {
			Assertions.assertTrue(readOld.await(10, TimeUnit.SECONDS), "未观察到旧值");
			var writer = TaskSpec.ofProcedure(app.newProcedure(() -> {
				var row = java.util.Objects.requireNonNull(table.get(16785L));
				long oldKey = row.getLong2();
				Assertions.assertEquals(100L, java.util.Objects.requireNonNull(row.getMap15().remove(oldKey)).longValue());
				row.setLong2(2L);
				row.getMap15().put(2L, 200L);
				return Procedure.Success;
			}, "redo.writer")).submitNow();
			try {
				Assertions.assertEquals(Procedure.Success, writer.get(10, TimeUnit.SECONDS).longValue());
			} finally {
				writer.cancel(true);
			}
			writerDone.countDown();
			Assertions.assertEquals(Procedure.Success, reader.get(10, TimeUnit.SECONDS).longValue());
			Assertions.assertTrue(attempts.get() >= 2, "冲突后未重读");
			Assertions.assertEquals(1, commits.get(), "重做前的回调不得提交");
			Assertions.assertEquals(200L, committedValue.get());
		} finally {
			writerDone.countDown();
			reader.cancel(true);
		}
	}
}
