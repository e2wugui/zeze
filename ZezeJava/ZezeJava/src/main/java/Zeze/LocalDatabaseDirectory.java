package Zeze;

import java.io.File;
import java.io.IOException;
import java.nio.file.FileSystemException;
import java.nio.file.AccessDeniedException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.DosFileAttributes;
import java.util.concurrent.TimeUnit;
import org.jspecify.annotations.Nullable;

/** 本地数据库目录的安全删除。 */
final class LocalDatabaseDirectory {
	private static final boolean WINDOWS = File.separatorChar == '\\';
	private static final long DELETE_RETRY_NANOS = TimeUnit.SECONDS.toNanos(10);

	private LocalDatabaseDirectory() {
	}

	/** 不跟随符号链接或Windows目录联接；不存在视为已删除，遍历失败保留原始文件系统异常。 */
	static void deleteDirectory(File directory) throws IOException, InterruptedException {
		long deadline = System.nanoTime() + DELETE_RETRY_NANOS;
		try {
			Files.walkFileTree(directory.toPath(), new SimpleFileVisitor<>() {
				@Override
				public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) throws IOException {
					if (isDirectoryLink(attrs)) {
						deletePath(dir, deadline);
						return FileVisitResult.SKIP_SUBTREE;
					}
					return FileVisitResult.CONTINUE;
				}

				@Override
				public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
					deletePath(file, deadline);
					return FileVisitResult.CONTINUE;
				}

				@Override
				public FileVisitResult postVisitDirectory(Path dir, @Nullable IOException error) throws IOException {
					if (error != null)
						throw error;
					deletePath(dir, deadline);
					return FileVisitResult.CONTINUE;
				}

				@Override
				public FileVisitResult visitFileFailed(Path file, IOException error) throws IOException {
					// 失效或不可访问的目录联接在打开目标时会触发遍历失败；先检查条目自身再将 NoSuchFileException 视为不存在。
					if (WINDOWS) {
						BasicFileAttributes attrs = null;
						try {
							attrs = Files.readAttributes(file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
						} catch (IOException ignored) {
							// 无法检查条目时保留遍历器的原始异常。
						}
						if (attrs != null && isDirectoryLink(attrs)) {
							deletePath(file, deadline);
							return FileVisitResult.CONTINUE;
						}
					}
					if (error instanceof NoSuchFileException)
						return FileVisitResult.CONTINUE;
					throw error;
				}
			});
		} catch (DeleteInterruptedException e) {
			throw e.interrupted;
		}
	}

	private static boolean isDirectoryLink(BasicFileAttributes attrs) {
		// Windows 目录联接同时标记为 directory 和 other，而非 symbolic link。
		return WINDOWS && attrs.isDirectory() && attrs.isOther();
	}

	// Windows 共享句柄或 delete-pending 文件可能暂时拒绝删除，整棵目录树共用重试期限退避重试。
	private static void deletePath(Path path, long deadline) throws IOException {
		for (long delayMillis = 10; ; delayMillis = Math.min(delayMillis * 2, 100)) {
			try {
				Files.deleteIfExists(path);
				return;
			} catch (FileSystemException e) {
				long remaining = deadline - System.nanoTime();
				if (!WINDOWS || remaining <= 0 || e instanceof AccessDeniedException && isReadOnlyFile(path))
					throw e;
				try {
					TimeUnit.NANOSECONDS.sleep(Math.min(TimeUnit.MILLISECONDS.toNanos(delayMillis), remaining));
				} catch (InterruptedException interrupted) {
					throw new DeleteInterruptedException(interrupted);
				}
			}
		}
	}

	private static boolean isReadOnlyFile(Path path) {
		try {
			var attrs = Files.readAttributes(path, DosFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
			return attrs.isRegularFile() && attrs.isReadOnly();
		} catch (IOException ignored) {
			return false; // 属性读取失败不覆盖原始删除异常，仍交给有界重试。
		}
	}

	// FileVisitor 只能抛 IOException；在边界还原中断，保持 open/stop 的中断处理契约。
	private static final class DeleteInterruptedException extends IOException {
		final InterruptedException interrupted;

		DeleteInterruptedException(InterruptedException interrupted) {
			super(interrupted);
			this.interrupted = interrupted;
		}
	}
}
