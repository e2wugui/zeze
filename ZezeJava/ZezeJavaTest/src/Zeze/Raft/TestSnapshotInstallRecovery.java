package Zeze.Raft;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import Zeze.Config;
import Zeze.Net.Binary;
import Zeze.Util.RocksDatabase;
import Zeze.Util.Task;
import Zeze.Util.TaskOneByOneByKey;
import harness.Fast;
import harness.FastServerIds;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.rocksdb.RocksDBException;
import org.rocksdb.WriteOptions;

import static org.junit.jupiter.api.Assertions.*;

@Fast
public class TestSnapshotInstallRecovery {
	private static final int id = FastServerIds.TEST_SNAPSHOT_INSTALL_RECOVERY;
	private static final String name = RaftHeadlessSupport.raftName(id).replace(':', '_');

	@TempDir
	Path home;

	@BeforeAll
	static void init() {
		Task.tryInitThreadPool();
	}

	private static final class Cursor extends StateMachine {
		private int next;

		@Override
		public SnapshotResult snapshot(String path) {
			throw new UnsupportedOperationException();
		}

		@Override
		public void loadSnapshot(String path) throws IOException {
			next = Files.readAllBytes(Path.of(path))[0];
		}

		int allocate() {
			int start = next;
			next += 100;
			return start;
		}
	}

	private static final class InterruptedInstall extends RocksDatabase {
		boolean afterCommit;

		InterruptedInstall(Path home) throws RocksDBException {
			super(home.resolve("db").toString());
			// 预置相同任期，避免先触发换届写批次。
			getOrAddTable(name + ".rafts").put(LogSequence.makeRaftsKey(0), new byte[]{1});
		}

		@Override
		public Batch borrowBatch() {
			return new Batch() {
				@Override
				public void commit(WriteOptions options) throws RocksDBException {
					if (afterCommit)
						super.commit(options);
					throw new RocksDBException("interrupt install");
				}
			};
		}
	}

	private Raft open(RocksDatabase db, Cursor cursor) throws Exception {
		var config = RaftHeadlessSupport.newRaftConfig(id, home.toString());
		config.setSnapshotCommitDelayed(true);
		return new Raft(cursor, name, db, config, new Config(), "Zeze.Raft.Server", Server::new,
				new TaskOneByOneByKey());
	}

	private static InstallSnapshot snapshot() {
		var rpc = new InstallSnapshot();
		rpc.Argument.setTerm(1);
		rpc.Argument.setLeaderId(RaftHeadlessSupport.raftName(id + 1));
		rpc.Argument.setLastIncludedTerm(1);
		rpc.Argument.setLastIncludedIndex(2);
		rpc.Argument.setLastIncludedLog(new Binary(new RaftLog(1, 2, new HeartbeatLog()).encode()));
		rpc.Argument.setDone(true);
		rpc.Argument.setData(new Binary(new byte[]{100}));
		return rpc;
	}

	@Test
	void interruptedBeforeCommitPreservesOldLogAndCannotPromoteReceivedFile() throws Exception {
		try (var db = new InterruptedInstall(home)) {
			var raft = open(db, new Cursor());
			try {
				var logs = raft.getLogSequence();
				logs.saveLog(new RaftLog(1, 1, new HeartbeatLog()));
				assertThrows(RocksDBException.class, () -> raft.processInstallSnapshot(snapshot()));
				assertNotNull(logs.readLog(0));
				assertNotNull(logs.readLog(1));
				assertNull(logs.readLog(2));
				assertTrue(Files.exists(logs.genSnapshotPath(2)));
				var local = Files.write(home.resolve("local.tmp"), new byte[]{0});
				logs.commitSnapshot(local.toString(), 1);
				assertEquals(0, logs.getFirstIndex(), "失败的安装不能成为延迟提交的上一代");
			} finally {
				raft.shutdown();
			}
		}
		try (var db = new RocksDatabase(home.resolve("db").toString())) {
			var raft = open(db, new Cursor());
			try {
				var logs = raft.getLogSequence();
				assertEquals(0, logs.getFirstIndex());
				assertEquals(1, logs.getLastIndex());
				assertFalse(Files.exists(logs.genSnapshotPath(2)));
			} finally {
				raft.shutdown();
			}
		}
	}

	@Test
	void interruptedAfterCommitRestoresCursorBeforeNextAllocation() throws Exception {
		try (var db = new InterruptedInstall(home)) {
			db.getOrAddTable(name + ".rafts").put(LogSequence.makeRaftsKey(3), new byte[]{1});
			var raft = open(db, new Cursor());
			try {
				var logs = raft.getLogSequence();
				assertTrue(logs.getNodeReady());
				assertNull(db.getOrAddTable(name + ".rafts").get(LogSequence.makeRaftsKey(2)));
				db.afterCommit = true;
				assertThrows(RocksDBException.class, () -> raft.processInstallSnapshot(snapshot()));
			} finally {
				raft.shutdown();
			}
		}
		try (var db = new RocksDatabase(home.resolve("db").toString())) {
			var cursor = new Cursor();
			var raft = open(db, cursor);
			try {
				var logs = raft.getLogSequence();
				assertTrue(logs.getNodeReady());
				assertNull(logs.readLog(0));
				assertEquals(2, logs.getLastApplied());
				assertEquals(2, logs.getLastIndex());
				assertEquals(100, cursor.allocate(), "已交付号段不能再次分配");
				assertNotNull(db.getOrAddTable(name + ".rafts").get(LogSequence.makeRaftsKey(2)));
			} finally {
				raft.shutdown();
			}
		}
	}

	@Test
	void publishFailureKeepsSentinel() throws Exception {
		try (var db = new RocksDatabase(home.resolve("db").toString())) {
			var raft = open(db, new Cursor());
			try {
				var logs = raft.getLogSequence();
				Files.createDirectory(logs.genSnapshotPath(2));
				assertThrows(IOException.class, () -> raft.processInstallSnapshot(snapshot()));
				assertNotNull(logs.readLog(0));
				assertNull(logs.readLog(2));
			} finally {
				raft.shutdown();
			}
		}
	}

	@Test
	void missingPointerAndSnapshotCannotTurnBoundaryIntoAppliedPrefix() throws Exception {
		try (var db = new RocksDatabase(home.resolve("db").toString())) {
			var logs = db.getOrAddTable(name + ".logs");
			var original = new RaftLog(1, 2, new HeartbeatLog()).encode().CopyIf();
			logs.put(new byte[]{2}, original);
			var failure = assertThrows(IllegalStateException.class, () -> open(db, new Cursor()).shutdown());
			assertTrue(failure.getMessage().contains("snapshot"));
			assertArrayEquals(original, logs.get(new byte[]{2}));
		}
	}
}
