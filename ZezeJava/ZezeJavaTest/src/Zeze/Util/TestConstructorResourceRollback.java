package Zeze.Util;

import java.io.File;
import java.net.URLClassLoader;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.FileSystemException;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import com.sun.nio.file.ExtendedOpenOption;
import harness.Fast;
import harness.proc.Procs;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import org.rocksdb.RocksDB;
import org.rocksdb.RocksDBException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Fast
public class TestConstructorResourceRollback {
	@Test
	public void rejectedRegistrationsReleaseTimersAndDatabase(@TempDir Path dir) throws Exception {
		runChild(dir, "lru", "cache-lru", "cache-cleanup");
	}

	@Test
	@EnabledOnOs(OS.WINDOWS)
	public void metadataReadersDoNotMasqueradeAsDatabaseLockLeaks(@TempDir Path dir) throws Exception {
		runChild(dir, "cache-current-reader");
	}

	@Test
	public void lockProbeDistinguishesLiveAndClosedDatabase(@TempDir Path dir) throws Exception {
		runChild(dir, "lock-control");
	}

	private static void runChild(Path dir, String... scenarios) throws Exception {
		// 子进程拥有自己的 Task 池，避免修改并行快速测试的静态调度器。
		var entries = new LinkedHashSet<String>();
		for (var loader = TestConstructorResourceRollback.class.getClassLoader(); loader != null;
				loader = loader.getParent()) {
			if (loader instanceof URLClassLoader urls) {
				for (var url : urls.getURLs())
					entries.add(Path.of(url.toURI()).toString());
			}
		}
		entries.addAll(java.util.List.of(System.getProperty("java.class.path").split(File.pathSeparator)));
		var output = dir.resolve("child.log");
		var command = Procs.shortLivedJavaArgs("-ea", "-cp", String.join(File.pathSeparator, entries),
				TestConstructorResourceRollback.class.getName(), dir.toString());
		command.addFirst(ProcessHandle.current().info().command().orElseThrow());
		command.addAll(java.util.List.of(scenarios));
		var child = new ProcessBuilder(command)
				.redirectErrorStream(true).redirectOutput(output.toFile()).start();
		try {
			var deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60L * scenarios.length);
			for (var scenario : scenarios) {
				var probeDir = dir.resolve(scenario);
				if (scenario.equals("lock-control"))
					awaitProbe(child, probeDir, false, deadline, output);
				if (!scenario.equals("lru"))
					awaitProbe(child, probeDir, true, deadline, output);
			}
			assertTrue(child.waitFor(deadline - System.nanoTime(), TimeUnit.NANOSECONDS),
					() -> "child timeout: " + output);
			assertEquals(0, child.exitValue(), () -> {
				try {
					return Files.readString(output);
				} catch (java.io.IOException e) {
					return e.toString();
				}
			});
		} finally {
			if (child.isAlive()) {
				child.destroyForcibly();
				assertTrue(child.waitFor(5, TimeUnit.SECONDS));
			}
		}
	}

	private static final class RejectingScheduler extends ScheduledThreadPoolExecutor {
		final ArrayList<ScheduledFuture<?>> registered = new ArrayList<>();
		int remaining = Integer.MAX_VALUE;
		@Nullable Path currentToRead;
		@Nullable FileChannel currentReader;

		RejectingScheduler() {
			super(1);
		}

		@Override
		public ScheduledFuture<?> scheduleWithFixedDelay(Runnable command, long initialDelay,
				long delay, TimeUnit unit) {
			if (remaining-- == 0) {
				if (currentToRead != null) {
					try {
						currentReader = FileChannel.open(currentToRead, StandardOpenOption.READ,
								ExtendedOpenOption.NOSHARE_DELETE);
					} catch (java.io.IOException e) {
						throw new AssertionError(e);
					}
				}
				throw new RejectedExecutionException("cleanup registration rejected");
			}
			var future = super.scheduleWithFixedDelay(command, initialDelay, delay, unit);
			registered.add(future);
			return future;
		}
	}

	// Parent owns no database handles. The child keeps the exact state until the probe acknowledges it.
	private static void awaitProbe(Process child, Path dir, boolean available, long deadline, Path output) throws Exception {
		var ready = dir.resolve("probe-" + available);
		while (!Files.exists(ready)) {
			if (child.waitFor(20, TimeUnit.MILLISECONDS) || System.nanoTime() >= deadline)
				throw new AssertionError("missing " + ready + "\n" + Files.readString(output));
		}
		// Must run in another process: POSIX record locks are owned by PID, not by Java channel.
		var lockFile = dir.resolve("db").resolve("LOCK");
		try (var channel = FileChannel.open(lockFile, StandardOpenOption.READ);
			 var lock = channel.tryLock(0, Long.MAX_VALUE, true)) {
			if (available)
				assertNotNull(lock, "构造失败后原生数据库锁必须已释放");
			else
				assertNull(lock, "探针必须识别另一个进程仍持有的原生数据库锁");
		} catch (FileSystemException denied) {
			// Windows RocksDB holds LOCK without read sharing, so contention can reject open itself.
			// The released-state assertion must still open and lock successfully; it never accepts I/O failure.
			if (File.separatorChar != '\\' || available)
				throw denied;
			assertTrue(Files.isRegularFile(lockFile), () -> "锁文件必须存在: " + denied);
		}
		child.getOutputStream().write(1);
		child.getOutputStream().flush();
	}

	private static void requestProbe(Path dir, boolean available) throws Exception {
		Files.createFile(dir.resolve("probe-" + available));
		assertEquals(1, System.in.read(), "parent must acknowledge lock probe");
	}

	public static void main(String[] args) throws Exception {
		for (int i = 1; i < args.length; i++) {
			System.out.println("scenario=" + args[i]);
			runScenario(Files.createDirectory(Path.of(args[0], args[i])), args[i]);
		}
	}

	private static void runScenario(Path dir, String scenario) throws Exception {
		assertNull(Task.getThreadPoolOrNull());
		var dbName = dir.resolve("db").toString();
		if (scenario.equals("lock-control")) {
			RocksDB.loadLibrary();
			try (var db = RocksDB.open(dbName)) {
				requestProbe(dir, false);
			}
			requestProbe(dir, true);
			return;
		}
		var scheduler = new RejectingScheduler();
		Task.initThreadPool(Executors.newSingleThreadExecutor(), scheduler);
		try {
			scheduler.registered.clear();
			if (scenario.equals("lru")) {
				scheduler.remaining = 1;
				assertThrows(RejectedExecutionException.class,
						() -> new ConcurrentLruLike<>("failed-constructor", 10, null, 30_000, 30_000));
				assertEquals(1, scheduler.registered.size());
			} else {
				RocksDB.loadLibrary();
				scheduler.remaining = scenario.equals("cache-lru") ? 0 : 2;
				var expectedTimers = scheduler.remaining;
				if (scenario.equals("cache-current-reader"))
					scheduler.currentToRead = Path.of(dbName, "CURRENT");
				assertThrows(RejectedExecutionException.class,
						() -> new Cache(dbName, 10, id -> null, (id, bb) -> null));
				assertEquals(expectedTimers, scheduler.registered.size());
				if (scenario.equals("cache-current-reader")) {
					assertNotNull(scheduler.currentReader);
					// This unrelated reader reproduces the old oracle's failure despite successful cleanup.
					var failure = assertThrows(RocksDBException.class, () -> RocksDB.open(dbName));
					assertTrue(failure.getMessage().contains("rename"), failure::toString);
					assertTrue(failure.getMessage().contains("CURRENT"));
				}
				requestProbe(dir, true);
			}
			for (var future : scheduler.registered)
				assertTrue(future.isCancelled(), "构造失败必须取消已经注册的任务");
		} finally {
			if (scheduler.currentReader != null)
				scheduler.currentReader.close();
			Task.shutdownNow(5000);
		}
	}
}
