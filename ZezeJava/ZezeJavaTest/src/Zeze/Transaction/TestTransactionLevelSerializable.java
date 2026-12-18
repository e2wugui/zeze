package Zeze.Transaction;

import static java.util.Objects.requireNonNull;

import org.jspecify.annotations.NullMarked;

import java.util.concurrent.Future;
import java.util.ArrayList;
import java.util.Random;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import Zeze.Util.TaskSpec;
import demo.App;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

@NullMarked
public class TestTransactionLevelSerializable {
	@BeforeEach
	public final void testInit() throws Exception {
		demo.App.getInstance().Start();
	}

	private static final long LEFT = -7311931L;
	private static final long RIGHT = -7311932L;
	private volatile boolean done;

	@Test
	public final void Test2() throws Exception {
		var app = requireNonNull(App.Instance.Zeze);
		var table = requireNonNull(App.Instance.demo_Module1).getTable1();
		Assertions.assertEquals(Procedure.Success, app.newProcedure(() -> {
			table.getOrAdd(LEFT).setInt_1(100_000);
			table.getOrAdd(RIGHT).setInt_1(0);
			return Procedure.Success;
		}, "test_init").call());

		var firstRead = new CountDownLatch(1);
		var published = new CountDownLatch(1);
		var checked = new CountDownLatch(1);
		var verifier = TaskSpec.ofFunc0(() -> {
			int checks = 0;
			do {
				int[] snapshot = new int[2];
				long rc = app.newProcedure(() -> {
					snapshot[0] = requireNonNull(table.get(LEFT)).getInt_1();
					if (firstRead.getCount() > 0) {
						firstRead.countDown();
						Assertions.assertTrue(published.await(10, TimeUnit.SECONDS));
					}
					snapshot[1] = requireNonNull(table.get(RIGHT)).getInt_1();
					return Procedure.Success;
				}, "test_verify", TransactionLevel.Serializable).call();
				Assertions.assertEquals(Procedure.Success, rc);
				Assertions.assertEquals(100_000, snapshot[0] + snapshot[1], "snapshot " + checks);
				if (checks++ == 0) {
					Assertions.assertEquals(99_999, snapshot[0]);
					checked.countDown();
				}
			} while (!done);
			return checks;
		}).submitNow();
		int balance = 99_999;
		var tasks = new ArrayList<Future<Long>>(20_000);
		try {
			try {
				Assertions.assertTrue(firstRead.await(10, TimeUnit.SECONDS));
				Assertions.assertEquals(Procedure.Success, app.newProcedure(() -> trade(1), "tradeAcrossRead").call());
			} finally {
				published.countDown();
			}
			Assertions.assertTrue(checked.await(10, TimeUnit.SECONDS), "missing cross-commit snapshot");
			var random = new Random(0x731193);
			for (int i = 0; i < 20_000; ++i) {
				int amount = random.nextInt(1000) * (random.nextBoolean() ? 1 : -1);
				balance -= amount;
				tasks.add(TaskSpec.ofProcedure(app.newProcedure(() -> trade(amount), "test_trade")).submitNow());
			}
			long deadline = System.nanoTime() + TimeUnit.MINUTES.toNanos(2);
			for (var task : tasks)
				Assertions.assertEquals(Procedure.Success, task.get(deadline - System.nanoTime(), TimeUnit.NANOSECONDS));
		} finally {
			done = true;
			for (var task : tasks)
				task.cancel(true);
			Assertions.assertTrue(verifier.get(10, TimeUnit.SECONDS) > 0);
		}

		int[] result = new int[2];
		Assertions.assertEquals(Procedure.Success, app.newProcedure(() -> {
			result[0] = requireNonNull(table.get(LEFT)).getInt_1();
			result[1] = requireNonNull(table.get(RIGHT)).getInt_1();
			table.remove(LEFT);
			table.remove(RIGHT);
			return Procedure.Success;
		}, "test_final").call());
		Assertions.assertArrayEquals(new int[]{balance, 100_000 - balance}, result);
	}

	private static long trade(int amount) {
		var table = requireNonNull(App.Instance.demo_Module1).getTable1();
		var left = requireNonNull(table.get(LEFT));
		var right = requireNonNull(table.get(RIGHT));
		left.setInt_1(left.getInt_1() - amount);
		right.setInt_1(right.getInt_1() + amount);
		return Procedure.Success;
	}
}
