package Zeze.Raft;

import java.nio.file.Path;
import java.nio.file.Files;
import java.io.IOException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.ExecutionException;
import Zeze.Config;
import Zeze.Util.Task;
import Zeze.Util.TaskCompletionSource;
import harness.Fast;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.Isolated;
import static org.mockito.Mockito.*;
import static org.junit.jupiter.api.Assertions.*;
import static java.util.Objects.requireNonNull;

@Fast
@Isolated // 拒绝测试短暂替换 Task 的默认执行器。
public class TestSnapshotShutdownDrain {
	private static Raft createRaft(Path home, StateMachine sm) throws Exception {
		Task.tryInitThreadPool();
		// 不启动 server，不绑定端口；独立临时目录，不使用 Application 或全局内存库。
		var conf = RaftConfig.loadFromString("""
				<raft Name="127.0.0.1:19490" DbHome="%s">
				    <node Host="127.0.0.1" Port="19490"/>
				    <node Host="127.0.0.1" Port="19491"/>
				    <node Host="127.0.0.1" Port="19492"/>
				</raft>
				""".formatted(home));
		return new Raft(sm, null, conf, new Config());
	}

	@Test
	void rejectedTrimReleasesWaitersAndAllowsRetry(@TempDir Path home) throws Exception {
		var raft = createRaft(home, new StateMachine() {
			@Override public SnapshotResult snapshot(String path) { return new SnapshotResult(); }
			@Override public void loadSnapshot(String path) { }
		});
		var seq = raft.getLogSequence();
		var rejected = new AtomicReference<TaskCompletionSource<Boolean>>();
		try {
			var deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
			while (seq.removeLogBeforeFuture != null) {
				assertTrue(System.nanoTime() < deadline, "启动裁剪未退出");
				Thread.onSpinWait();
			}
			var field = Task.class.getDeclaredField("threadPoolDefault");
			field.setAccessible(true);
			var original = Task.getThreadPool();
			var submitter = Thread.currentThread();
			var pool = mock(ExecutorService.class);
			doAnswer(call -> {
				var trim = seq.removeLogBeforeFuture;
				if (Thread.currentThread() == submitter && trim != null && rejected.compareAndSet(null, trim))
					throw new RejectedExecutionException("trim");
				original.execute(call.getArgument(0));
				return null;
			}).when(pool).execute(any());
			var candidate = Files.writeString(home.resolve("candidate"), "snapshot");
			field.set(null, pool);
			try {
				assertThrows(RejectedExecutionException.class, () -> seq.commitSnapshotNow(candidate, 0));
			} finally {
				field.set(null, original);
			}
			assertEquals("snapshot", Files.readString(seq.genSnapshotPath(0)));
			assertFalse(requireNonNull(rejected.get()).get(2, TimeUnit.SECONDS));
			assertNull(seq.removeLogBeforeFuture);
			TaskCompletionSource<Boolean> retry;
			raft.lock();
			try {
				seq.commitSnapshotNow(Files.writeString(candidate, "snapshot"), 0);
				retry = requireNonNull(seq.removeLogBeforeFuture);
			} finally {
				raft.unlock();
			}
			assertTrue(retry.get(5, TimeUnit.SECONDS));
		} finally {
			// 即使回归失败，未入队的任务也不能挂死清理。
			if (rejected.get() != null)
				rejected.get().setResult(false);
			raft.shutdown();
		}
	}

	@Test
	void logCloseCannotBypassQueuedTrim(@TempDir Path home) throws Exception {
		var raft = createRaft(home, new StateMachine() {
			@Override public SnapshotResult snapshot(String path) { return new SnapshotResult(); }
			@Override public void loadSnapshot(String path) { }
		});
		try {
			var seq = raft.getLogSequence();
			var start = LogSequence.class.getDeclaredMethod("startRemoveLogOnlyBefore", long.class);
			start.setAccessible(true);
			long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
			while (seq.removeLogBeforeFuture != null) {
				assertTrue(System.nanoTime() < deadline, "启动裁剪未退出");
				Thread.sleep(1);
			}
			// 持锁投递一次真实裁剪，确保它在提前关库时尚未取得迭代器。
			TaskCompletionSource<Boolean> trim;
			raft.lock();
			try {
				start.invoke(seq, 0L);
				trim = requireNonNull(seq.removeLogBeforeFuture);
				assertFalse(trim.isDone());
				assertThrows(IllegalStateException.class, seq::close);
				assertNotNull(seq.readLog(0));
			} finally {
				raft.unlock();
			}
			assertTrue(trim.get(5, TimeUnit.SECONDS), "裁剪应读到索引 0 的哨兵");
		} finally {
			raft.shutdown();
		}
		assertNull(raft.getLogSequence().readLog(0));
	}

	@Test
	void shutdownWaitsForRunningSnapshotBeforeClosingLogs(@TempDir Path home) throws Exception {
		verifyShutdownDrain(home, false);
	}

	@Test
	void failedSnapshotAlsoReleasesShutdown(@TempDir Path home) throws Exception {
		verifyShutdownDrain(home, true);
	}

	@Test
	void interruptedShutdownStillDrainsApplyAndClosesLogs(@TempDir Path home) throws Exception {
		var raft = createRaft(home, new StateMachine() {
			@Override public SnapshotResult snapshot(String path) { return new SnapshotResult(); }
			@Override public void loadSnapshot(String path) { }
		});
		var entered = new CountDownLatch(1);
		var resumed = new CountDownLatch(1);
		var waits = new AtomicInteger();
		var apply = new TaskCompletionSource<Boolean>() {
			@Override
			public Boolean get() {
				(waits.getAndIncrement() == 0 ? entered : resumed).countDown();
				return requireNonNull(super.get());
			}
		};
		var logSequence = raft.getLogSequence();
		logSequence.applyFuture = apply;
		var shutdownThread = new AtomicReference<Thread>();
		var worker = Executors.newSingleThreadExecutor();
		try {
			var shutdown = worker.submit(() -> {
				shutdownThread.set(Thread.currentThread());
				assertThrows(InterruptedException.class, raft::shutdown);
				assertTrue(Thread.currentThread().isInterrupted());
			});
			assertTrue(entered.await(5, TimeUnit.SECONDS));
			requireNonNull(shutdownThread.get()).interrupt();
			assertTrue(resumed.await(5, TimeUnit.SECONDS));
			assertNotNull(logSequence.readLog(0));
			apply.setResult(true);
			shutdown.get(5, TimeUnit.SECONDS);
			assertNull(logSequence.readLog(0));
		} finally {
			apply.setResult(true);
			worker.shutdown();
			assertTrue(worker.awaitTermination(5, TimeUnit.SECONDS));
			raft.shutdown();
		}
	}

	private static void verifyShutdownDrain(Path home, boolean fail) throws Exception {
		var entered = new CountDownLatch(1);
		var release = new CountDownLatch(1);
		var sm = new StateMachine() {
			@Override
			public SnapshotResult snapshot(String path) throws Exception {
				entered.countDown();
				assertTrue(release.await(5, TimeUnit.SECONDS));
				// 模拟快照最终读取/提交阶段：关闭必须等待这段使用日志库的工作结束。
				assertNotNull(requireNonNull(getRaft()).getLogSequence().lastAppliedLogTermIndex());
				if (fail)
					throw new IOException("snapshot failed after resources used");
				return new SnapshotResult();
			}

			@Override
			public void loadSnapshot(String path) {
			}
		};
		var raft = createRaft(home, sm);
		var workers = Executors.newFixedThreadPool(2);
		try {
			var snapshot = workers.submit(() -> {
				raft.getLogSequence().snapshot();
				return null;
			});
			assertTrue(entered.await(5, TimeUnit.SECONDS));
			var shutdownEntered = new CountDownLatch(1);
			var shutdown = workers.submit(() -> {
				shutdownEntered.countDown();
				raft.shutdown();
				return null;
			});
			assertTrue(shutdownEntered.await(5, TimeUnit.SECONDS));
			assertThrows(TimeoutException.class, () -> shutdown.get(200, TimeUnit.MILLISECONDS),
					"运行中的快照尚未结束，shutdown 不得返回并允许外部删除 DbHome");
			release.countDown();
			if (fail)
				assertInstanceOf(IOException.class,
						assertThrows(ExecutionException.class, () -> snapshot.get(5, TimeUnit.SECONDS)).getCause());
			else
				snapshot.get(5, TimeUnit.SECONDS);
			shutdown.get(5, TimeUnit.SECONDS);
		} finally {
			release.countDown();
			workers.shutdown();
			assertTrue(workers.awaitTermination(5, TimeUnit.SECONDS));
			raft.shutdown();
		}
	}

	@Test
	void queuedSnapshotDoesNotStartAfterShutdown(@TempDir Path home) throws Exception {
		var runs = new AtomicInteger();
		var sm = new StateMachine() {
			@Override
			public SnapshotResult snapshot(String path) {
				runs.incrementAndGet();
				return new SnapshotResult();
			}

			@Override
			public void loadSnapshot(String path) {
			}
		};
		var raft = createRaft(home, sm);
		try {
			raft.shutdown();
			raft.getLogSequence().snapshot(); // 已排队任务晚于 shutdown 才获得执行机会。
			assertEquals(0, runs.get(), "不得在已关闭的状态机上启动新快照");
		} finally {
			raft.shutdown();
		}
	}
}
