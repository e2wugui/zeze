package Zeze.Raft;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.jspecify.annotations.Nullable;
import org.rocksdb.Checkpoint;
import org.rocksdb.RocksDBException;
import org.rocksdb.Status;

/** RocksRaft 和 Dbh2 共用的物理快照。每次尝试都在同一个 Raft 临界区内读取水位并创建 checkpoint。 */
public final class RocksCheckpoint {
	private static final Logger logger = LogManager.getLogger(RocksCheckpoint.class);
	private static final int[] retryDelays = {20, 50, 100};
	private static final AtomicLong lastId = new AtomicLong();
	private static final Pattern checkpointName = Pattern.compile("checkpoint_[0-9]+(?:\\.tmp)?");

	private RocksCheckpoint() {
	}

	@FunctionalInterface
	interface Writer {
		void create(String dir) throws RocksDBException;
	}

	@FunctionalInterface
	interface Delay {
		void sleep(int millis) throws InterruptedException;
	}

	/** 没有持久化水位且仍有待刷盘的 apply 时，返回 null 推迟本次快照。 */
	public static @Nullable String create(Raft raft, StateMachine.SnapshotResult result,
										 BooleanSupplier hasPendingFlush, Supplier<Checkpoint> openCheckpoint)
			throws RocksDBException {
		return create(raft, result, hasPendingFlush, dir -> {
			try (var cp = openCheckpoint.get()) {
				cp.createCheckpoint(dir);
			}
		}, File.separatorChar == '\\', Thread::sleep);
	}

	private static String nextDirectory(String home) {
		// 失败的 .tmp 可能被 native 清理了一半。避免同毫秒重试或进程重启后复用旧路径。
		for (;;) {
			long id = lastId.updateAndGet(prev -> Math.max(prev + 1, System.currentTimeMillis()));
			var path = Path.of(home, "checkpoint_" + id);
			if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)
					&& !Files.exists(Path.of(path + ".tmp"), LinkOption.NOFOLLOW_LINKS))
				return path.toString();
		}
	}

	// 与 tryApply 同持 Raft 锁。旧库无水位时，未刷完的 apply 可能已改变物理数据。
	private static StateMachine.@Nullable AppliedWatermark readWatermark(Raft raft, BooleanSupplier hasPendingFlush)
			throws RocksDBException {
		var watermark = raft.getStateMachine().readAppliedWatermark();
		if (watermark != null)
			return watermark;
		if (hasPendingFlush.getAsBoolean()) {
			logger.info("snapshot deferred: pending apply, lastApplied={}", raft.getLogSequence().getLastApplied());
			return null;
		}
		var log = raft.getLogSequence().lastAppliedLogTermIndex();
		return new StateMachine.AppliedWatermark(log.getIndex(), log.getTerm());
	}

	static @Nullable String create(Raft raft, StateMachine.SnapshotResult result, BooleanSupplier hasPendingFlush,
								  Writer writer, boolean windows, Delay delay) throws RocksDBException {
		var home = Objects.requireNonNull(raft.getRaftConfig().getDbHome());
		@Nullable RocksDBException first = null;
		for (int attempt = 0; ; attempt++) {
			var dir = nextDirectory(home);
			boolean cleanup = false;
			try {
				raft.lock();
				try {
					var watermark = readWatermark(raft, hasPendingFlush);
					if (watermark == null)
						return null;
					cleanup = true;
					writer.create(dir);
					cleanup = false;
					result.lastIncludedIndex = watermark.index();
					result.lastIncludedTerm = watermark.term();
					return dir;
				} finally {
					raft.unlock();
				}
			} catch (RocksDBException e) {
				if (!cleanup || !windows || !isPublishFailure(e, dir)) {
					if (first != null && first != e)
						e.addSuppressed(first);
					throw e;
				}
				if (first == null)
					first = e;
				else if (first != e)
					first.addSuppressed(e);
				if (attempt == retryDelays.length)
					throw first;
				int millis = retryDelays[attempt];
				logger.warn("checkpoint rename failed, retrying in {} ms: {}", millis, e.getMessage());
				try {
					delay.sleep(millis);
				} catch (InterruptedException interrupted) {
					Thread.currentThread().interrupt();
					first.addSuppressed(interrupted);
					throw first;
				}
			} finally {
				if (cleanup) {
					deleteOnce(new File(dir + ".tmp"));
					deleteOnce(new File(dir));
				}
			}
		}
	}

	// JNI 不提供 Win32 错误码。只匹配本次目录发布的 IO 错误，不依赖本地化的系统错误文本。
	private static boolean isPublishFailure(RocksDBException e, String dir) {
		var status = e.getStatus();
		if (status == null || status.getCode() != Status.Code.IOError || status.getSubCode() != Status.SubCode.None)
			return false;
		var state = status.getState();
		return state != null && state.startsWith("Failed to rename: " + dir + ".tmp to: " + dir + ": ");
	}

	// 失败尝试不能因文件持续占用而逐次阻塞数秒。残留目录留给下一次快照清扫。
	private static void deleteOnce(File dir) {
		try {
			LogSequence.deleteDirectory(dir);
			if (Files.exists(dir.toPath(), LinkOption.NOFOLLOW_LINKS))
				logger.warn("failed to clean up checkpoint directory: {}", dir);
		} catch (SecurityException e) {
			logger.warn("failed to clean up checkpoint directory: {}", dir, e);
		}
	}

	/** 只在本地快照开始前调用，由 LogSequence 的 snapshotting 守卫排除并发快照。 */
	public static void sweep(String home) {
		var files = new File(home).listFiles();
		if (files != null) {
			for (var file : files) {
				if (checkpointName.matcher(file.getName()).matches()
						&& Files.isDirectory(file.toPath(), LinkOption.NOFOLLOW_LINKS))
					deleteOnce(file);
			}
		}
	}
}
