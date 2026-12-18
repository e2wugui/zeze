package Zeze.Services;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.channels.FileChannel;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import Zeze.Util.Action1;
import harness.Fast;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

@Fast
@org.junit.jupiter.api.parallel.ResourceLock("Zeze.Services.Daemon.subprocess")
public class TestDaemonDestroySubprocessIdempotent {
	private static final long FAKE_PID = 424242;

	private static class FakeProcess extends Process {
		int destroyCount;
		int destroyForciblyCount;
		boolean waitForTimedOut;
		int waits;
		long forcedWaitNanos;

		FakeProcess() {
		}

		FakeProcess(boolean waitForTimedOut) {
			this.waitForTimedOut = waitForTimedOut;
		}

		@Override
		public Process destroyForcibly() {
			destroyForciblyCount++;
			return this;
		}

		@Override
		public long pid() {
			return FAKE_PID;
		}

		@Override
		public void destroy() {
			destroyCount++;
		}

		@Override
		public boolean isAlive() {
			return false;
		}

		@Override
		public int exitValue() {
			return 0;
		}

		@Override
		public boolean waitFor(long timeout, TimeUnit unit) throws InterruptedException {
			waits++;
			if (Thread.interrupted())
				throw new InterruptedException();
			if (destroyForciblyCount != 0) {
				forcedWaitNanos = unit.toNanos(timeout);
				return true;
			}
			return !waitForTimedOut;
		}

		@Override
		public int waitFor() {
			return 0;
		}

		@Override
		public OutputStream getOutputStream() {
			return OutputStream.nullOutputStream();
		}

		@Override
		public InputStream getInputStream() {
			return InputStream.nullInputStream();
		}

		@Override
		public InputStream getErrorStream() {
			return InputStream.nullInputStream();
		}
	}

	@Test
	public void authorityDeadlineForcesTerminationBeforeAnyGracefulWait() throws Exception {
		var fake = new FakeProcess();
		var field = Daemon.class.getDeclaredField("subprocess");
		field.setAccessible(true);
		var method = Daemon.class.getDeclaredMethod("destroySubprocess", boolean.class);
		method.setAccessible(true);
		try {
			field.set(null, fake);
			method.invoke(null, true);
			method.invoke(null, true);
			assertEquals(1, fake.destroyForciblyCount);
			assertEquals(0, fake.destroyCount, "authority deadline must not run graceful shutdown hooks");
		} finally { field.set(null, null); }
	}

	@Test
	public void testDestroySubprocessIdempotent() throws Exception {
		// 同一轮多个 global 触发销毁，诊断和销毁都只能执行一次。
		var fake = new FakeProcess();
		var field = Daemon.class.getDeclaredField("subprocess");
		field.setAccessible(true);
		var captures = new AtomicInteger();
		Action1<Long> capture = pid -> {
			assertEquals(FAKE_PID, pid);
			captures.incrementAndGet();
		};
		try {
			field.set(null, fake);
			Daemon.destroySubprocess(false, capture);
			Daemon.destroySubprocess(false, capture);
			assertNull(field.get(null));
		} finally {
			field.set(null, null);
		}
		assertEquals(1, captures.get());
		assertEquals(1, fake.destroyCount);
	}

	@Test
	public void testReapDiagnosticForciblyOnTimeout() {
		var timedOut = new FakeProcess(true);
		Daemon.reapDiagnosticProcess(timedOut, 30_000);
		assertEquals(1, timedOut.destroyForciblyCount);
		assertEquals(2, timedOut.waits);
		assertTrue(timedOut.forcedWaitNanos > 0 && timedOut.forcedWaitNanos <= TimeUnit.SECONDS.toNanos(2));
		var normal = new FakeProcess();
		Daemon.reapDiagnosticProcess(normal, 30_000);
		assertEquals(0, normal.destroyForciblyCount);
		assertEquals(1, normal.waits);
	}

	@Test
	public void interruptedDiagnosticStillWaitsForTermination() {
		var fake = new FakeProcess();
		try {
			Thread.currentThread().interrupt();
			Daemon.reapDiagnosticProcess(fake, 30_000);
			assertTrue(Thread.currentThread().isInterrupted());
			assertEquals(1, fake.destroyForciblyCount);
			assertEquals(2, fake.waits);
			assertTrue(fake.forcedWaitNanos > 0);
		} finally {
			Thread.interrupted();
		}
	}

	@Test
	public void testJstackOverwritesPreexistingFileOnPidReuse(@TempDir Path dir) throws Exception {
		Assumptions.assumeTrue(jstackAvailable(), "环境无jstack，跳过");
		var jstackFile = dir.resolve("jstack." + FAKE_PID);
		try {
			Files.writeString(jstackFile, "OLD");
			Daemon.captureJstack(FAKE_PID, dir);
			var content = Files.readString(jstackFile);
			assertNotEquals("OLD", content, "pid复用时必须覆盖旧现场文件");
			assertFalse(content.isBlank());
		} finally {
			deleteDiagnostic(jstackFile, Thread::sleep);
		}
	}

	// Windows 外部读取者可能短暂持有诊断文件。仅重试此测试文件，耗尽后传播删除异常。
	private static void deleteDiagnostic(Path path, Action1<Integer> sleep) throws Exception {
		int[] delays = {20, 50, 100, 200};
		for (int i = 0; ; i++) {
			try {
				Files.deleteIfExists(path);
				return;
			} catch (FileSystemException e) {
				if (File.separatorChar != '\\' || i == delays.length)
					throw e;
				sleep.run(delays[i]);
			}
		}
	}

	@Test
	@EnabledOnOs(OS.WINDOWS)
	public void cleanupRetriesOnlyWhileDiagnosticIsLocked(@TempDir Path dir) throws Exception {
		var file = Files.writeString(dir.resolve("jstack." + FAKE_PID), "trace");
		var waits = new ArrayList<Integer>();
		try (var held = FileChannel.open(file, StandardOpenOption.READ,
				com.sun.nio.file.ExtendedOpenOption.NOSHARE_DELETE)) {
			assertThrows(FileSystemException.class, () -> deleteDiagnostic(file, waits::add));
			assertEquals(4, waits.size());
			assertTrue(waits.stream().allMatch(delay -> delay > 0 && delay <= 200));
			waits.clear();
			deleteDiagnostic(file, delay -> {
				waits.add(delay);
				held.close();
			});
			assertEquals(1, waits.size());
			assertTrue(waits.get(0) > 0);
			assertFalse(Files.exists(file));
		}
	}

	private static boolean jstackAvailable() {
		try {
			var probe = new ProcessBuilder("jstack", "-h").redirectErrorStream(true)
					.redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
			Daemon.reapDiagnosticProcess(probe, 5_000);
			return true;
		} catch (IOException e) {
			return false;
		}
	}
}
