package Zeze.Component;

import static java.util.Objects.requireNonNull;

import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import Zeze.Transaction.Procedure;
import Zeze.Transaction.Transaction;
import demo.App;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

public class TestTimer {
	private static final LinkedBlockingQueue<TimerContext> boundary = new LinkedBlockingQueue<>();
	private static final LinkedBlockingQueue<TimerContext> plain = new LinkedBlockingQueue<>();
	private static final LinkedBlockingQueue<TimerContext> counted = new LinkedBlockingQueue<>();
	private static final LinkedBlockingQueue<TimerContext> canceled = new LinkedBlockingQueue<>();

	public static class TestTimerHandle1 implements TimerHandle {
		@Override
		public void onTimer(TimerContext context) {
			Transaction.whileCommit(() -> plain.add(context));
		}
	}

	public static class BoundaryHandle implements TimerHandle {
		@Override
		public void onTimer(TimerContext context) {
			Transaction.whileCommit(() -> boundary.add(context));
		}
	}

	public static class TestTimerHandle2 implements TimerHandle {
		@Override
		public void onTimer(TimerContext context) {
			var bean = (TestBean)requireNonNull(context.customData);
			Transaction.whileCommit(() -> {
				bean.addValue();
				counted.add(context);
			});
		}
	}

	public static class TestTimerHandle3 implements TimerHandle {
		@Override
		public void onTimer(TimerContext context) {
			var bean = (TestBean)requireNonNull(context.customData);
			// happenTimes 随事务回滚，普通字段只在最终提交后改变。
			if (context.happenTimes <= 6) {
				Transaction.whileCommit(() -> {
					bean.addValue();
					if (context.happenTimes == 6)
						bean.loseConnection();
				});
			} else if (!bean.checkLiving()) {
				context.timer.cancel(context.timerId);
				Transaction.whileCommit(() -> canceled.add(context));
			}
		}
	}

	private static void expect(LinkedBlockingQueue<TimerContext> events, String id, int count) throws Exception {
		for (int n = 1; n <= count; n++) {
			var event = events.poll(5, TimeUnit.SECONDS);
			Assertions.assertNotNull(event, id + " #" + n);
			Assertions.assertEquals(id, event.timerId);
			Assertions.assertEquals(n, event.happenTimes, id);
		}
		Assertions.assertTrue(events.isEmpty(), id);
	}

	@Test
	public void test1BasicTimer() throws Exception {
		App.getInstance().Start();
		var app = requireNonNull(App.getInstance().Zeze);
		var timer = app.getTimer();
		timer.start();
		plain.clear();
		boundary.clear();
		counted.clear();
		canceled.clear();
		int period = 50;
		int times = 10;
		var bean = new TestBean();
		var disconnect = new TestBean();
		var ids = new String[4];
		try {
			Assertions.assertEquals(Procedure.Success, app.newProcedure(() -> {
				ids[0] = timer.schedule(TimerSpec.ofDelay(1).period(period).times(times), TestTimerHandle1.class);
				ids[1] = timer.schedule(TimerSpec.ofDelay(1).period(period).times(times), TestTimerHandle2.class, bean);
				ids[2] = timer.schedule(TimerSpec.ofDelay(1).period(period), TestTimerHandle3.class, disconnect);
				return Procedure.Success;
			}, "basicTimer.schedule").call());

			var event = canceled.poll(5, TimeUnit.SECONDS);
			Assertions.assertNotNull(event, "断线后应由下一次回调取消");
			Assertions.assertEquals(ids[2], event.timerId);
			Assertions.assertEquals(7, event.happenTimes);
			Assertions.assertFalse(disconnect.checkLiving());
			Assertions.assertEquals(6, disconnect.getTestValue());
			Assertions.assertEquals(Procedure.Success, app.newProcedure(() -> {
				Assertions.assertNull(timer.getTimerIndex(ids[2]));
				// 用同一调度器实际越过四周期作为观察边界。
				ids[3] = timer.schedule(TimerSpec.ofDelay(4L * period).times(1), BoundaryHandle.class);
				return Procedure.Success;
			}, "basicTimer.afterCancel").call());
			expect(counted, ids[1], times);
			Assertions.assertEquals(times, bean.getTestValue());
			expect(plain, ids[0], times);
			expect(boundary, ids[3], 1);
			Assertions.assertEquals(6, disconnect.getTestValue());
			Assertions.assertTrue(canceled.isEmpty());
			Assertions.assertEquals(Procedure.Success, app.newProcedure(() -> {
				for (var id : ids)
					Assertions.assertNull(timer.getTimerIndex(id), id);
				return Procedure.Success;
			}, "basicTimer.finished").call());
		} finally {
			Assertions.assertEquals(Procedure.Success, app.newProcedure(() -> {
				for (var id : ids)
					if (id != null && timer.getTimerIndex(id) != null)
						timer.cancel(id);
				return Procedure.Success;
			}, "basicTimer.cleanup").call());
		}
	}
}
