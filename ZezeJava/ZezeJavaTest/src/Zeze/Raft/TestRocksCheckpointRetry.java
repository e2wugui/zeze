package Zeze.Raft;

import static java.util.Objects.requireNonNull;

import java.io.File;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import Zeze.Config;
import Zeze.Raft.RocksRaft.Rocks;
import Zeze.Raft.RocksRaft.RocksMode;
import Zeze.Raft.RocksRaft.TestFlushRetryApply.BListBean;
import Zeze.Util.RocksDatabase;
import Zeze.Util.Task;
import harness.Fast;
import harness.FastServerIds;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.rocksdb.Checkpoint;
import org.rocksdb.FlushOptions;
import org.rocksdb.InfoLogLevel;
import org.rocksdb.Options;
import org.rocksdb.RocksDB;
import org.rocksdb.RocksDBException;
import org.rocksdb.Status;

import static org.junit.jupiter.api.Assertions.*;

@Fast
public class TestRocksCheckpointRetry {
	@TempDir
	private Path home;

	private Rocks openRocks() throws Exception {
		Task.tryInitThreadPool();
		Rocks.registerLog(() -> new Zeze.Raft.RocksRaft.LogList1<>(Integer.class));
		int id = FastServerIds.TEST_ROCKS_CHECKPOINT_RETRY;
		return new Rocks(RaftHeadlessSupport.raftName(id), RocksMode.Pessimism,
				RaftHeadlessSupport.newRaftConfig(id, home.toString()), new Config());
	}

	private static RocksDBException renameFailure(String dir) {
		return new RocksDBException(new Status(Status.Code.IOError, Status.SubCode.None,
				"Failed to rename: " + dir + ".tmp to: " + dir + ": Access is denied.\r\n"));
	}

	@Test
	public void retryCapturesApplyDuringBackoff() throws Exception {
		try (var rocks = openRocks(); var workers = Executors.newVirtualThreadPerTaskExecutor()) {
			var raft = requireNonNull(rocks.getRaft());
			rocks.registerTableTemplate("tRetry", Integer.class, BListBean.class);
			var table = requireNonNull(rocks.<Integer, BListBean>getTableTemplate("tRetry")).openTable(0);
			RaftHeadlessSupport.seedStorage(table, 1, 10, 20);
			RaftHeadlessSupport.applyEntry(rocks, table, 1, 30);
			var result = new StateMachine.SnapshotResult();
			var attempts = new ArrayList<String>();
			var checkpoint = RocksCheckpoint.create(raft, result, () -> false, dir -> {
				attempts.add(dir);
				if (attempts.size() == 1) {
					assertTrue(new File(dir + ".tmp").mkdir());
					throw renameFailure(dir);
				}
				try (var cp = requireNonNull(rocks.getStorage()).newCheckpoint()) {
					cp.createCheckpoint(dir);
				}
			}, true, millis -> {
				assertEquals(20, millis);
				assertEquals(0, result.lastIncludedIndex);
				// Raft 定时任务也会短暂持锁。验证另一个线程能在本次退避结束前完成 apply。
				var apply = workers.submit(() -> {
					raft.lock();
					try {
						RaftHeadlessSupport.applyEntry(rocks, table, 2, 40);
					} finally {
						raft.unlock();
					}
					return null;
				});
				assertDoesNotThrow(() -> apply.get(5, TimeUnit.SECONDS), "backoff must release the Raft lock");
			});
			assertEquals(2, attempts.size());
			assertNotEquals(attempts.get(0), checkpoint);
			assertFalse(Files.exists(Path.of(attempts.get(0) + ".tmp")));
			assertEquals(2, result.lastIncludedIndex);
			assertEquals(1, result.lastIncludedTerm);

			// 再推进一次，恢复后验证物理数据、持久化水位和对外报告的边界一致。
			RaftHeadlessSupport.applyEntry(rocks, table, 3, 50);
			var backup = Files.createDirectory(home.resolve("backup")).toString();
			RocksDatabase.backup(requireNonNull(checkpoint), backup);
			rocks.restore(backup);
			assertEquals(result.lastIncludedIndex, requireNonNull(rocks.readAppliedWatermark()).index());
			assertEquals(List.of(10, 20, 30, 40), RaftHeadlessSupport.readStorage(table, 1));
		}
	}

	@Test
	public void persistentFailureIsBoundedAndKeepsFirstCause() throws Exception {
		try (var rocks = openRocks()) {
			var errors = new ArrayList<RocksDBException>();
			var delays = new ArrayList<Integer>();
			var result = new StateMachine.SnapshotResult();
			var thrown = assertThrows(RocksDBException.class, () -> RocksCheckpoint.create(
					requireNonNull(rocks.getRaft()), result, () -> false, dir -> {
						assertTrue(new File(dir + ".tmp").mkdir());
						assertTrue(new File(dir).mkdir());
						var error = renameFailure(dir);
						errors.add(error);
						throw error;
					}, true, delays::add));
			assertEquals(3, delays.size());
			assertTrue(delays.stream().allMatch(delay -> delay > 0 && delay <= 100), delays::toString);
			assertEquals(4, errors.size());
			assertSame(errors.get(0), thrown);
			assertEquals(errors.subList(1, 4), List.of(thrown.getSuppressed()));
			assertEquals(0, result.lastIncludedIndex);
			assertEquals(0, result.lastIncludedTerm);
			try (var paths = Files.newDirectoryStream(home, "checkpoint_*")) {
				assertFalse(paths.iterator().hasNext());
			}
		}
	}

	@Test
	public void unrelatedFailuresAndOtherPlatformsDoNotRetry() throws Exception {
		try (var rocks = openRocks()) {
			var raft = requireNonNull(rocks.getRaft());
			for (var error : List.of(new RocksDBException("no status"), renameFailure("other"),
					new RocksDBException(new Status(Status.Code.IOError, Status.SubCode.None, "read error")))) {
				assertSame(error, assertThrows(RocksDBException.class, () -> RocksCheckpoint.create(raft,
						new StateMachine.SnapshotResult(), () -> false, dir -> {
							throw error;
						}, true, millis -> fail("unexpected retry"))));
			}
			assertThrows(RocksDBException.class, () -> RocksCheckpoint.create(raft,
					new StateMachine.SnapshotResult(), () -> false, dir -> {
						throw renameFailure(dir);
					}, false, millis -> fail("unexpected retry outside Windows")));
		}
	}

	@Test
	public void retryRechecksLegacyPendingFlush() throws Exception {
		try (var rocks = openRocks()) {
			var pending = new AtomicBoolean();
			var result = new StateMachine.SnapshotResult();
			assertNull(RocksCheckpoint.create(requireNonNull(rocks.getRaft()), result, pending::get, dir -> {
				assertFalse(pending.get());
				throw renameFailure(dir);
			}, true, millis -> pending.set(true)));
			assertTrue(pending.get());
			assertEquals(0, result.lastIncludedIndex);
		}
	}

	@Test
	public void interruptStopsBackoffAndPreservesCause() throws Exception {
		try (var rocks = openRocks()) {
			var interrupted = new InterruptedException();
			try {
				var error = assertThrows(RocksDBException.class, () -> RocksCheckpoint.create(
						requireNonNull(rocks.getRaft()), new StateMachine.SnapshotResult(), () -> false, dir -> {
							throw renameFailure(dir);
						}, true, millis -> {
							throw interrupted;
						}));
				assertTrue(Thread.currentThread().isInterrupted());
				assertEquals(List.of(interrupted), List.of(error.getSuppressed()));
			} finally {
				Thread.interrupted();
			}
		}
	}

	// 同步的 native 日志回调在建立 SST 硬链接后、发布目录前打开文件，避免靠轮询抢时序。
	private static final class SstReader extends org.rocksdb.Logger {
		private final Thread owner = Thread.currentThread();
		private @Nullable Path staging;
		private @Nullable FileChannel held;
		private @Nullable IOException failure;
		private int opens;

		private SstReader() {
			super(InfoLogLevel.INFO_LEVEL);
		}

		@Override
		protected void log(InfoLogLevel level, String message) {
			if (Thread.currentThread() != owner || staging == null || held != null || !Files.isDirectory(staging))
				return;
			try (var files = Files.newDirectoryStream(staging, "*.sst")) {
				for (var file : files) {
					held = FileChannel.open(file, StandardOpenOption.READ,
							com.sun.nio.file.ExtendedOpenOption.NOSHARE_DELETE);
					opens++;
					break;
				}
			} catch (IOException e) {
				failure = e;
			}
		}

		private void checkpoint(RocksDB db, String dir, boolean block) throws RocksDBException {
			staging = block ? Path.of(dir + ".tmp") : null;
			try (var cp = Checkpoint.create(db)) {
				cp.createCheckpoint(dir);
			} finally {
				staging = null;
				if (held != null) {
					assertDoesNotThrow(held::close);
					held = null;
				}
				assertNull(failure);
			}
		}
	}

	@ParameterizedTest
	@ValueSource(booleans = {false, true})
	@EnabledOnOs(OS.WINDOWS)
	public void nativeCheckpointWithOpenSst(boolean blockEveryAttempt) throws Exception {
		try (var rocks = openRocks(); var reader = new SstReader();
			 var opts = new Options().setCreateIfMissing(true).setLogger(reader);
			 var db = RocksDB.open(opts, home.resolve("source").toString());
			 var flush = new FlushOptions().setWaitForFlush(true)) {
			var key = new byte[]{1};
			var value = new byte[]{42};
			db.put(key, value);
			db.flush(flush);
			var attempts = new ArrayList<String>();
			var raft = requireNonNull(rocks.getRaft());
			var result = new StateMachine.SnapshotResult();
			RocksCheckpoint.Writer writer = dir -> {
				attempts.add(dir);
				reader.checkpoint(db, dir, blockEveryAttempt || attempts.size() == 1);
			};
			if (blockEveryAttempt) {
				assertThrows(RocksDBException.class, () ->
						RocksCheckpoint.create(raft, result, () -> false, writer, true, Thread::sleep));
				assertEquals(4, reader.opens);
			} else {
				var checkpoint = RocksCheckpoint.create(raft, result, () -> false, writer, true, Thread::sleep);
				assertEquals(1, reader.opens);
				assertEquals(2, attempts.size());
				try (var copy = RocksDB.openReadOnly(requireNonNull(checkpoint))) {
					assertArrayEquals(value, copy.get(key));
				}
			}
			assertEquals(attempts.size(), attempts.stream().distinct().count());
			for (var dir : attempts)
				assertFalse(Files.exists(Path.of(dir + ".tmp")));
		}
	}
}
