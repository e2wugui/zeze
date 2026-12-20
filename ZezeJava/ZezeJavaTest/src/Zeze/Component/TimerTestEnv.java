package Zeze.Component;

import org.jspecify.annotations.Nullable;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import Zeze.Application;
import Zeze.Arch.ProviderApp;
import Zeze.Util.FuncLong;
import Zeze.Util.Task;
import Zeze.Util.TaskSpec;
import org.junit.jupiter.api.Assertions;

/** Real Timer assembly with an independent server id and Memory database. */
final class TimerTestEnv implements AutoCloseable {
	final Application app;
	final Timer timer;
	final TakeoverTestEnv.TestAppBase appBase;
	final @Nullable TestOnline online;

	TimerTestEnv(String name) throws Exception {
		this(name, false);
	}

	TimerTestEnv(String name, boolean withOnline) throws Exception {
		Task.tryInitThreadPool();
		var conf = TakeoverTestEnv.newConf("off", 600_000, 600_000);
		app = new Application(name + conf.getServerId(), conf);
		new ProviderApp(app);
		appBase = new TakeoverTestEnv.TestAppBase(app);
		app.initialize(appBase);
		online = withOnline ? new TestOnline(appBase) : null;
		app.start();
		timer = app.getTimer();
		timer.start();
	}

	void transaction(FuncLong action) {
		Assertions.assertEquals(0L, app.newProcedure(action, "TimerTestEnv.transaction").call());
	}

	@Override
	public void close() throws Exception {
		app.stop();
	}

	static final class TestOnline extends Zeze.Game.Online {
		TestOnline(TakeoverTestEnv.TestAppBase appBase) {
			super(appBase);
		}
	}

	// 远期 cron 避免自然触发与手动出队竞争。仍走生产 cron 注册和派发。
	static CronTimerSpec pendingCron() {
		return TimerSpec.ofCron("0 0 0 1 " + java.time.LocalDate.now().plusMonths(2).getMonthValue() + " ?");
	}

	static void firePending(Future<?> scheduled) throws Exception {
		harness.ScheduledActions.firePending(scheduled);
	}

	/** Holds the public one-by-one queue until a scheduled fire has been dispatched into it. */
	static final class QueueBlock implements AutoCloseable {
		final String key;
		private final CompletableFuture<Boolean> released = new CompletableFuture<>();
		private final Zeze.Util.TaskOneByOneQueue queue;
		private final int blockedSize;
		private final CountDownLatch release = new CountDownLatch(1);

		QueueBlock(String key) throws InterruptedException {
			this.key = key;
			var entered = new CountDownLatch(1);
			TaskSpec.ofAction(() -> {
				entered.countDown();
				try {
					released.complete(release.await(30, TimeUnit.SECONDS));
				} catch (InterruptedException e) {
					Thread.currentThread().interrupt();
					released.completeExceptionally(e);
				}
			}).executeOneByOne(key);
			try {
				Assertions.assertTrue(entered.await(5, TimeUnit.SECONDS), "queue blocker must enter");
				queue = Zeze.Util.KeyedQueueRig.queueFor(key);
				blockedSize = queue.size();
			} catch (Throwable e) {
				release.countDown();
				throw e;
			}
		}

		void awaitDispatch(Future<?> scheduled) throws Exception {
			Assertions.assertNotNull(scheduled, "timer must have been scheduled");
			scheduled.get(5, TimeUnit.SECONDS);
			Assertions.assertTrue(queue.size() > blockedSize, "timer fire must be queued behind the blocker");
		}

		// The contract is ordering, not elapsed time. Dispatch the actual one-shot task on
		// its own executor only after proving the stale fire left it pending and installed.
		void drainAndFireReplacement(Timer timer, String timerId) throws Exception {
			var task = java.util.Objects.requireNonNull(timer.timerFutures.get(timerId));
			drain();
			Assertions.assertSame(task, timer.timerFutures.get(timerId));
			Assertions.assertFalse(task.isDone(), "replacement must still be pending after old fire");
			// 单次回调提交时会取消自身的 Future。先阻塞同键队列，确认派发完成且回调已入队，再放行。
			try (var replacementQueue = new QueueBlock(key)) {
				firePending(task);
				replacementQueue.awaitDispatch(task);
			}
		}

		void drain() throws Exception {
			var drained = new CountDownLatch(1);
			TaskSpec.ofAction(drained::countDown).executeOneByOne(key);
			release.countDown();
			Assertions.assertTrue(released.get(5, TimeUnit.SECONDS), "queue blocker timed out");
			Assertions.assertTrue(drained.await(5, TimeUnit.SECONDS), "queued fire must finish");
		}

		@Override
		public void close() {
			release.countDown();
		}
	}
}
