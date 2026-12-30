package Zeze.Services;

import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.nio.channels.FileChannel;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.DirectoryIteratorException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.jspecify.annotations.Nullable;

/** 实例锁覆盖整个 RocksDB 生命周期，根锁只保护目录及其 owner 文件的创建、回收和删除。 */
final class GlobalSpillDirectory implements AutoCloseable {
	private static final Logger logger = LogManager.getLogger(GlobalSpillDirectory.class);
	static final String ROOT_LOCK = ".zeze-global.lock";
	private static final String pid = Long.toString(ProcessHandle.current().pid());
	private static final String process = pid + "-" + ManagementFactory.getRuntimeMXBean().getStartTime();
	private static final Pattern namePattern = Pattern.compile(
			"global-s[0-9]+-p[0-9]+-([0-9]+-[0-9]+)-([0-9a-f]{32}|[0-9a-f]{8})");

	private final Path dir;
	private final Object rootMonitor;
	private final FileChannel owner;
	private final AtomicBoolean closed = new AtomicBoolean();

	static GlobalSpillDirectory open(Path root, int shard, int port) throws IOException {
		Files.createDirectories(root);
		var name = "global-s" + shard + "-p" + port + "-" + process + "-" + UUID.randomUUID().toString().replace("-", "");
		return new GlobalSpillDirectory(root.toRealPath().resolve(name));
	}

	Path path() {
		return dir;
	}

	private static Path ownerFile(Path dir) {
		return dir.resolveSibling(dir.getFileName() + ".owner");
	}

	// 根锁文件永久保留，所有扫描者在打开 owner 之前取得根锁，直到 owner 关闭并删除后才释放。
	private FileChannel openRootLock() throws IOException {
		return FileChannel.open(dir.resolveSibling(ROOT_LOCK), StandardOpenOption.CREATE,
				StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS);
	}

	private GlobalSpillDirectory(Path dir) throws IOException {
		this.dir = dir;
		// 各 ClassLoader 须在 open 前互斥，POSIX 上关闭第二个通道可能释放第一个锁。
		// 优先按文件系统标识合并同一目录的不同挂载路径，取不到时使用真实路径。
		var key = Files.readAttributes(dir.getParent(), BasicFileAttributes.class).fileKey();
		rootMonitor = ("Zeze.Services.GlobalSpillDirectory:" + (key != null ? key : dir.getParent())).intern();
		synchronized (rootMonitor) {
			try (var root = openRootLock(); var ignored = root.lock()) {
				cleanupAbandoned(dir.getParent());
				owner = FileChannel.open(ownerFile(dir), StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
				try {
					if (owner.tryLock() == null)
						throw new IOException("Cannot lock GlobalCoordinator spill directory: " + dir);
					Files.createDirectory(dir);
				} catch (Throwable e) {
					try {
						owner.close();
					} catch (IOException suppressed) {
						e.addSuppressed(suppressed);
					}
					try {
						Files.deleteIfExists(ownerFile(dir));
					} catch (IOException suppressed) {
						e.addSuppressed(suppressed);
					}
					throw e;
				}
			}
		}
	}

	@Override
	public void close() {
		if (!closed.compareAndSet(false, true))
			return;
		synchronized (rootMonitor) {
			try (owner; var root = openRootLock(); var ignored = root.lock()) {
				deleteDirectoryQuietly(dir);
				owner.close();
				if (Files.notExists(dir, LinkOption.NOFOLLOW_LINKS))
					Files.deleteIfExists(ownerFile(dir));
			} catch (IOException e) {
				logger.warn("release GlobalCoordinator spill directory failed: {}", dir, e);
			}
		}
	}

	static boolean isForeignInstance(String name) {
		var matcher = namePattern.matcher(name);
		if (!matcher.matches())
			return false;
		// 旧版名称包含 PID 和序号，没有启动时间；同 PID 时保守跳过。
		return matcher.group(2).length() == 8 ? !matcher.group(1).startsWith(pid + "-")
				: !process.equals(matcher.group(1));
	}

	private static void cleanupAbandoned(Path root) {
		try (var dirs = Files.newDirectoryStream(root, "global-s*")) {
			for (var dir : dirs) {
				if (!isForeignInstance(dir.getFileName().toString()))
					continue;
				try {
					var marker = ownerFile(dir);
					if (!Files.isRegularFile(marker, LinkOption.NOFOLLOW_LINKS))
						continue;
					try (var channel = FileChannel.open(marker, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS);
						 var lock = channel.tryLock()) {
						if (lock == null || !Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS))
							continue;
						deleteDirectoryQuietly(dir);
					}
					if (Files.notExists(dir, LinkOption.NOFOLLOW_LINKS))
						Files.deleteIfExists(marker);
				} catch (NoSuchFileException | OverlappingFileLockException ignored) {
					// 兼容仍在运行的旧版实例。
				} catch (IOException e) {
					logger.warn("check GlobalCoordinator spill directory failed: {}", dir, e);
				}
			}
		} catch (IOException | DirectoryIteratorException e) {
			logger.warn("scan GlobalCoordinator spill root failed: {}", root, e);
		}
	}

	private static void deleteDirectoryQuietly(Path dir) {
		if (!Files.exists(dir))
			return;
		try {
			Files.walkFileTree(dir, new SimpleFileVisitor<>() {
				@Override
				public FileVisitResult preVisitDirectory(Path d, BasicFileAttributes attrs) {
					// Windows 目录联接点可能同时标为 directory 和 other，禁止进入其目标。
					return attrs.isOther() ? FileVisitResult.SKIP_SUBTREE : FileVisitResult.CONTINUE;
				}

				@Override
				public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
					Files.deleteIfExists(file);
					return FileVisitResult.CONTINUE;
				}

				@Override
				public FileVisitResult postVisitDirectory(Path d, @Nullable IOException exc) throws IOException {
					Files.deleteIfExists(d);
					return FileVisitResult.CONTINUE;
				}
			});
		} catch (Throwable e) {
			logger.warn("cleanup temporary GlobalCoordinator RocksDB spill directory failed: {}", dir, e);
		}
	}
}
