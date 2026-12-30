package Zeze.Dbh2;

import static java.util.Objects.requireNonNull;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import harness.Fast;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import Zeze.Builtin.Dbh2.BBatchTid;
import Zeze.Builtin.Dbh2.BPrepareBatch;
import Zeze.Builtin.Dbh2.Commit.BPrepareBatches;
import Zeze.Builtin.Dbh2.CommitBatch;
import Zeze.Builtin.Dbh2.PrepareBatch;
import Zeze.Builtin.Dbh2.UndoBatch;
import Zeze.Raft.RaftRpc;
import Zeze.Serialize.ByteBuffer;
import Zeze.Transaction.EmptyBean;
import Zeze.Util.Task;
import Zeze.Util.TaskCompletionSource;
import Zeze.Util.TaskCompletionSourceX;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.rocksdb.RocksDB;
import org.rocksdb.WriteOptions;

@Fast
@Timeout(30)
public class TestCommitRecordCleanup {
	private static final long TID = 42;

	@Test
	void confirmedCommitRetriesCleanupWithBackoff(@TempDir Path home) throws Exception {
		checkCleanup(home, false);
	}

	@Test
	void confirmedUndoPreservesConflictAndCannotExpireOnDeleteFailure(@TempDir Path home) throws Exception {
		checkCleanup(home, true);
	}

	private static void checkCleanup(Path home, boolean abort) throws Exception {
		Task.tryInitThreadPool();
		RocksDB.loadLibrary();
		var config = new Dbh2Config();
		config.setCommitRocksHome(home.resolve("commit").toString());
		var host = mock(CommitRocks.CoordinatorHost.class);
		var bucket = mock(Dbh2Agent.class);
		when(host.getDbh2Config()).thenReturn(config);
		when(host.nextTransactionId("master")).thenReturn(TID);
		when(host.openBucket("raft")).thenReturn(bucket);
		var batches = new BPrepareBatches.Data();
		var pb = new BPrepareBatch.Data("master", "db", "table", 1, 1, null);
		batches.getDatas().put("raft", pb);
		var prepared = new TaskCompletionSourceX<RaftRpc<BPrepareBatch.Data, EmptyBean.Data>>();
		var response = new PrepareBatch(pb);
		if (abort)
			response.setResultCode(-1);
		prepared.setResult(response);
		when(bucket.prepareBatch(same(pb))).thenReturn(prepared);

		var recovered = new AtomicBoolean();
		try (var invalid = new WriteOptions().setSync(true).setDisableWAL(true)) {
			var rocks = new CommitRocks(host, 0);
			try {
				var valid = rocks.getWriteOptions();
				// 仅在参与桶已确认时切换选项，让真实 RocksDB 拒绝清理批次，不干扰决策落盘。
				var delivery = abort ? when(bucket.undoBatch(TID)) : when(bucket.commitBatch(TID));
				delivery.thenAnswer(call -> {
					rocks.setWriteOptions(recovered.get() ? valid : invalid);
					var ack = new TaskCompletionSource<RaftRpc<BBatchTid.Data, EmptyBean.Data>>();
					ack.setResult(abort ? new UndoBatch() : new CommitBatch());
					return ack;
				});
				if (abort) {
					var conflict = assertThrowsExactly(CommitRocks.PreCommitConflictException.class,
							() -> rocks.commitDecide("127.0.0.1", 1, batches));
					assertEquals("prepare error=-1", conflict.getCause().getMessage());
				} else {
					var decision = rocks.commitDecide("127.0.0.1", 1, batches);
					assertDoesNotThrow(() -> rocks.commitDeliver(decision));
				}
				assertEquals(0, rocks.getInFlightCount());
				assertEquals(1, rocks.countPendingCommits());
				assertEquals(abort ? Commit.eAborted : Commit.eCommitting,
						requireNonNull(rocks.queryForTest(TID)).getState());

				// 不启动周期扫描，等待前台触发的快速 redo 自行进入退避。
				var field = CommitRocks.class.getDeclaredField("redoBackoffs");
				field.setAccessible(true);
				var backoffs = (Map<?, ?>)field.get(rocks);
				long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
				while (!backoffs.containsKey(TID)) {
					assertTrue(System.nanoTime() < deadline, "cleanup failure must enter redo backoff");
					Thread.sleep(10);
				}
				var retry = requireNonNull(backoffs.get(TID));
				var type = retry.getClass();
				long last = (long)type.getDeclaredMethod("lastAttemptNanos").invoke(retry);
				long next = (long)type.getDeclaredMethod("nextRetryNanos").invoke(retry);
				assertEquals(TimeUnit.SECONDS.toNanos(1), next - last);
				if (abort) {
					var expire = CommitRocks.class.getDeclaredMethod("tryExpireAbortedRecord", byte[].class, long.class);
					expire.setAccessible(true);
					var key = new byte[8];
					ByteBuffer.longBeHandler.set(key, 0, TID);
					assertEquals(false, expire.invoke(rocks, key, TID));
					assertEquals(1, rocks.countPendingCommits());
				}

				recovered.set(true);
				while (rocks.countPendingCommits() != 0 || backoffs.containsKey(TID)) {
					assertTrue(System.nanoTime() < deadline, "scheduled retry must finish cleanup");
					Thread.sleep(10);
				}
				assertNull(rocks.queryForTest(TID));
			} finally {
				rocks.close();
			}
		}
	}
}
