package Zeze;

import java.io.File;
import java.io.IOException;
import java.nio.channels.SeekableByteChannel;
import java.nio.file.FileSystemException;
import java.nio.file.AccessDeniedException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import com.sun.nio.file.ExtendedOpenOption;
import harness.Fast;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

@Fast
public class TestLocalDatabaseDirectoryDeletion {
	@TempDir
	Path temp;

	@Test
	void missingDirectoryIsAlreadyDeleted() throws Exception {
		LocalDatabaseDirectory.deleteDirectory(temp.resolve("missing").toFile());
	}

	@Test
	void deletesNestedFilesAndDirectories() throws Exception {
		var root = Files.createDirectories(temp.resolve("cache/sub/child"));
		Files.writeString(root.resolve("data"), "cache");
		Files.writeString(root.getParent().resolve("other"), "cache");
		LocalDatabaseDirectory.deleteDirectory(temp.resolve("cache").toFile());
		assertFalse(Files.exists(temp.resolve("cache")));
	}

	@Test
	void deletesLinksWithoutDeletingTheirTargets() throws Exception {
		var cache = Files.createDirectory(temp.resolve("cache"));
		var outside = Files.createDirectory(temp.resolve("outside"));
		var marker = Files.writeString(outside.resolve("keep"), "keep");
		var missing = Files.createDirectory(temp.resolve("missing"));
		createDirectoryLink(cache.resolve("link"), outside);
		createDirectoryLink(cache.resolve("broken"), missing);
		Files.delete(missing);
		LocalDatabaseDirectory.deleteDirectory(cache.toFile());
		assertFalse(Files.exists(cache, LinkOption.NOFOLLOW_LINKS));
		assertEquals("keep", Files.readString(marker));
	}

	@Test
	void deletesARootLinkWithoutDeletingItsTarget() throws Exception {
		var outside = Files.createDirectory(temp.resolve("outside"));
		var marker = Files.writeString(outside.resolve("keep"), "keep");
		var link = temp.resolve("cache");
		createDirectoryLink(link, outside);
		LocalDatabaseDirectory.deleteDirectory(link.toFile());
		assertFalse(Files.exists(link, LinkOption.NOFOLLOW_LINKS));
		assertEquals("keep", Files.readString(marker));
	}

	@Test
	void deletesABrokenRootLink() throws Exception {
		var missing = Files.createDirectory(temp.resolve("missing"));
		var link = temp.resolve("cache");
		createDirectoryLink(link, missing);
		Files.delete(missing);
		assertTrue(Files.exists(link, LinkOption.NOFOLLOW_LINKS));
		LocalDatabaseDirectory.deleteDirectory(link.toFile());
		assertFalse(Files.exists(link, LinkOption.NOFOLLOW_LINKS));
	}

	private void createDirectoryLink(Path link, Path target) throws Exception {
		assertTrue(link.toAbsolutePath().normalize().startsWith(temp.toAbsolutePath().normalize()));
		assertTrue(target.toAbsolutePath().normalize().startsWith(temp.toAbsolutePath().normalize()));
		if (File.separatorChar != '\\') {
			Files.createSymbolicLink(link, target);
			return;
		}
		// NTFS junctions exercise real directory redirection without the symlink privilege.
		var builder = new ProcessBuilder("powershell.exe", "-NoLogo", "-NoProfile", "-NonInteractive", "-Command",
				"$ErrorActionPreference='Stop'; New-Item -ItemType Junction -Path $env:ZEZE_TEST_LINK "
						+ "-Target $env:ZEZE_TEST_TARGET | Out-Null").redirectErrorStream(true);
		builder.environment().put("ZEZE_TEST_LINK", link.toAbsolutePath().toString());
		builder.environment().put("ZEZE_TEST_TARGET", target.toAbsolutePath().toString());
		var child = builder.start();
		try {
			assertTrue(child.waitFor(10, TimeUnit.SECONDS), "directory link creation did not finish");
			assertEquals(0, child.exitValue(), () -> {
				try {
					return new String(child.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
				} catch (IOException e) {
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

	@Test
	void deletesAFileUsedAsTheRoot() throws Exception {
		var file = Files.writeString(temp.resolve("file"), "keep");
		LocalDatabaseDirectory.deleteDirectory(file.toFile());
		assertFalse(Files.exists(file));
	}

	private static SeekableByteChannel preventDeletion(Path file) throws IOException {
		return Files.newByteChannel(file, StandardOpenOption.READ, ExtendedOpenOption.NOSHARE_DELETE);
	}

	private static void awaitRetry(Thread worker) throws InterruptedException {
		long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
		while (worker.isAlive() && System.nanoTime() < deadline) {
			// 一次观察到退避即满足前置条件；随后重新取状态可能已正常醒来。
			if (worker.getState() == Thread.State.TIMED_WAITING)
				return;
			Thread.sleep(1);
		}
		fail("delete should be waiting to retry, state=" + worker.getState());
	}

	@Test
	@EnabledOnOs(OS.WINDOWS)
	void retriesAnOpenFileUntilItsHandleIsClosed() throws Exception {
		var cache = Files.createDirectory(temp.resolve("cache"));
		var file = Files.writeString(cache.resolve("locked"), "cache");
		var failure = new AtomicReference<@Nullable Throwable>();
		var worker = Thread.ofPlatform().daemon().unstarted(() -> {
			try {
				LocalDatabaseDirectory.deleteDirectory(cache.toFile());
			} catch (Throwable e) {
				failure.set(e);
			}
		});
		try (var handle = preventDeletion(file)) {
			assertThrows(FileSystemException.class, () -> Files.delete(file));
			worker.start();
			awaitRetry(worker);
		} finally {
			worker.join(5_000);
			if (worker.isAlive())
				worker.interrupt();
		}
		assertFalse(worker.isAlive());
		assertNull(failure.get());
		assertFalse(Files.exists(cache));
	}

	@Test
	@EnabledOnOs(OS.WINDOWS)
	void interruptStopsRetryingAndLeavesTheLockedFile() throws Exception {
		var file = Files.writeString(temp.resolve("locked"), "keep");
		var failure = new AtomicReference<@Nullable Throwable>();
		var worker = Thread.ofPlatform().daemon().unstarted(() -> {
			try {
				LocalDatabaseDirectory.deleteDirectory(file.toFile());
			} catch (Throwable e) {
				failure.set(e);
			}
		});
		try (var handle = preventDeletion(file)) {
			worker.start();
			try {
				awaitRetry(worker);
			} finally {
				worker.interrupt();
				worker.join(5_000);
			}
			assertFalse(worker.isAlive());
			assertInstanceOf(InterruptedException.class, failure.get());
			assertTrue(Files.exists(file));
		}
	}

	@Test
	@EnabledOnOs(OS.WINDOWS)
	void readOnlyFileFailsWithoutSleepingOrConsumingTheInterruptFlag() throws Exception {
		var file = Files.writeString(temp.resolve("readonly"), "keep");
		Files.setAttribute(file, "dos:readonly", true);
		Thread.currentThread().interrupt();
		try {
			assertThrows(AccessDeniedException.class, () -> LocalDatabaseDirectory.deleteDirectory(file.toFile()));
			assertTrue(Thread.currentThread().isInterrupted(), "permanent read-only failure must not enter sleep");
		} finally {
			Thread.interrupted();
			Files.setAttribute(file, "dos:readonly", false);
		}
	}

	@Test
	@EnabledOnOs(OS.WINDOWS)
	@Timeout(20)
	void aPermanentlyOpenFileEventuallyReportsItsFilesystemError() throws Exception {
		var file = Files.writeString(temp.resolve("locked"), "keep");
		try (var handle = preventDeletion(file)) {
			var error = assertThrows(FileSystemException.class,
					() -> LocalDatabaseDirectory.deleteDirectory(file.toFile()));
			assertEquals(file.toString(), error.getFile());
			assertTrue(Files.exists(file));
		}
	}
}
