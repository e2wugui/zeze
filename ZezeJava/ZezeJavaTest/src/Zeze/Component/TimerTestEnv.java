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

	/** Holds the public one-by-one queue until a scheduled fire has been dispatched into it. */
	static final class QueueBlock implements AutoCloseable {
		final String key;
		private final CompletableFuture<Boolean> released = new CompletableFuture<>();
		private final int bucket;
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
				// Locate the blocked bucket with a marker, without duplicating the scheduler's hash function.
				var queues = Task.getOneByOne();
				var sizes = new int[queues.getConcurrencyLevel()];
				for (int i = 0; i < sizes.length; i++)
					sizes[i] = queues.getQueueSize(i);
				TaskSpec.ofAction(() -> {}).executeOneByOne(key);
				int changed = -1;
				for (int i = 0; i < sizes.length; i++) {
					if (queues.getQueueSize(i) > sizes[i]) {
						Assertions.assertEquals(-1, changed, "ambiguous queue marker");
						changed = i;
					}
				}
				Assertions.assertTrue(changed >= 0, "same-key marker must queue behind blocker");
				bucket = changed;
				blockedSize = sizes[bucket] + 1;
			} catch (Throwable e) {
				release.countDown();
				throw e;
			}
		}

		void awaitDispatch(Future<?> scheduled) throws Exception {
			Assertions.assertNotNull(scheduled, "timer must have been scheduled");
			scheduled.get(5, TimeUnit.SECONDS);
			Assertions.assertEquals(blockedSize + 1, Task.getOneByOne().getQueueSize(bucket),
					"old fire must be queued behind the marker");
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
