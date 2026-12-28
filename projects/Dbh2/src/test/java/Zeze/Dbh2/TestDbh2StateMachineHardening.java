package Zeze.Dbh2;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Objects;
import Zeze.Builtin.Dbh2.BBatch;
import Zeze.Builtin.Dbh2.BBucketMeta;
import Zeze.Builtin.Dbh2.PrepareBatch;
import Zeze.Config;
import Zeze.IModule;
import Zeze.Net.Binary;
import Zeze.Raft.Raft;
import Zeze.Raft.RaftConfig;
import Zeze.Raft.RaftLog;
import Zeze.Raft.RaftRetryException;
import Zeze.Util.Task;
import harness.Fast;
import harness.RaftTestConfig;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 回归测试：Dbh2StateMachine / TidAllocator / Dbh2AppliedState / Lockey 安全性加固。
 */
@Fast
public class TestDbh2StateMachineHardening {
	@TempDir
	Path tempDir;

	@BeforeAll
	public static void initPool() {
		Task.tryInitThreadPool();
	}

	private static Binary bin(String s) {
		return new Binary(s.getBytes(StandardCharsets.UTF_8));
	}

	private static BBucketMeta.Data bucketMeta(String first, String last) {
		var meta = new BBucketMeta.Data();
		meta.setDatabaseName("db");
		meta.setTableName("tbl");
		meta.setKeyFirst(bin(first));
		meta.setKeyLast(bin(last));
		meta.setRaftConfig("raft-1");
		return meta;
	}

	private static BBatch.Data batch(long tid, String key, String val) {
		var b = new BBatch.Data();
		b.setTid(tid);
		b.getPuts().put(bin(key), bin(val));
		return b;
	}

	private Raft createHeadlessRaft(Dbh2StateMachine sm, int serverId) throws Exception {
		RaftConfig rc = RaftTestConfig.newRaftConfig(serverId, tempDir.resolve("node-" + serverId).toString());
		var raft = new Raft(sm, RaftTestConfig.raftName(serverId), rc, new Config());
		sm.openBucket();
		return raft;
	}

	@Test
	public void testDuplicateTidRejectedWhenTombstonedInUndonePending() throws Exception {
		var sm = new Dbh2StateMachine(null);
		var raft = createHeadlessRaft(sm, 9101);
		try {
			sm.setBucketMeta(bucketMeta("a", "z"));
			assertEquals(0L, sm.prepareBatch(batch(1001L, "k1", "v1")));
			// 自主超时 undo：进入 undonePending 墓碑
			sm.undoBatch(1001L, false);
			assertTrue(sm.isTombstonedPending(1001L));

			// 同 tid 再次 PrepareBatch 必须被拒绝（不得覆写墓碑或当作新事务落盘）
			long rc = sm.prepareBatch(batch(1001L, "k1", "v2"));
			assertEquals(-1L, rc, "tombstoned tid must be rejected as duplicate");
			assertFalse(sm.getTransactions().containsKey(1001L));
			assertTrue(sm.isTombstonedPending(1001L));

			// 迟到 CommitBatch 仍按原始墓碑数据复活（v1，而非被污染的 v2）
			sm.commitBatch(1001L);
			assertEquals(bin("v1"), Objects.requireNonNull(sm.getBucket()).get(bin("k1")));
		} finally {
			raft.shutdown();
			sm.close();
		}
	}

	@Test
	public void testAbortedTidBarrierBlocksLatePrepareAfterCoordinatorUndo() throws Exception {
		var sm = new Dbh2StateMachine(null);
		var raft = createHeadlessRaft(sm, 9102);
		try {
			sm.setBucketMeta(bucketMeta("a", "z"));
			// 协调者因 Prepare 超时先发 UndoBatch(fromCoordinator=true)，桶侧尚无该 tid
			sm.undoBatch(2002L, true);
			assertTrue(sm.isAbortedTid(2002L));

			// 迟到 PrepareBatch 到达时必须被确定性拒绝，绝不落盘或持锁
			long rc = sm.prepareBatch(batch(2002L, "k1", "late"));
			assertEquals(-1L, rc, "late PrepareBatch after coordinator UndoBatch must be rejected");
			assertFalse(sm.getTransactions().containsKey(2002L));
			assertNull(Objects.requireNonNull(sm.getBucket()).get(bin("k1")));
		} finally {
			raft.shutdown();
			sm.close();
		}
	}

	@Test
	public void testFenceGuardsKeyOutOfBucketRejectedInPrepareBatch() throws Exception {
		var sm = new Dbh2StateMachine(null);
		var raft = createHeadlessRaft(sm, 9103);
		try {
			sm.setBucketMeta(bucketMeta("b", "d"));
			var b = new BBatch.Data();
			b.setTid(3003L);
			b.getPuts().put(bin("c"), bin("v"));
			b.getFenceGuards().put(bin("z"), AbstractDbh2.eFenceCheckFloor);

			long rc = sm.prepareBatch(b);
			assertEquals(-1L, rc, "out-of-bucket fenceGuards key must be rejected");
			assertFalse(sm.getTransactions().containsKey(3003L));
		} finally {
			raft.shutdown();
			sm.close();
		}
	}

	@Test
	public void testTidAllocatorTermBindingAndNonPositiveRangeIgnored() throws Exception {
		var sm = new Dbh2StateMachine(null);
		var raft = createHeadlessRaft(sm, 9104);
		try {
			var stateField = Raft.class.getDeclaredField("state");
			stateField.setAccessible(true);
			stateField.set(raft, Raft.RaftState.Leader);
			raft.getLogSequence().trySetTerm(3);

			// 非正数 range 被忽略
			sm.allocateTid(0);
			sm.allocateTid(-10);
			assertEquals(0L, Objects.requireNonNull(sm.getBucket()).getTid());

			// 本任期 Leader 申请发号区间 [1, 64]
			var holder = new RaftLog(3, 1, new LogAllocateTid(64));
			holder.setLeaderCallback((l, ok) -> {});
			sm.apply(holder);

			var ta = Objects.requireNonNull(sm.getTidAllocator());
			assertTrue(ta.hasRangeForTerm(3));
			assertEquals(1L, ta.next(sm));

			// 任期推进到 4（模拟换主后重任），旧任期 3 的区间必须作废
			raft.getLogSequence().trySetTerm(4);
			assertFalse(ta.hasRangeForTerm(4));

			// 退位成 Follower 后调用 next() 必须立即抛 RaftRetryException
			stateField.set(raft, Raft.RaftState.Follower);
			assertThrows(RaftRetryException.class, () -> ta.next(sm));
		} finally {
			raft.shutdown();
			sm.close();
		}
	}

	@Test
	public void testClosedStateMachineAppliedStateSafeAndLockeyUnallocatedThrows() throws Exception {
		var sm = new Dbh2StateMachine(null);
		var raft = createHeadlessRaft(sm, 9105);
		try {
			raft.shutdown();
			sm.close();
			assertNull(sm.readAppliedWatermark());
			assertThrows(RaftRetryException.class, () -> sm.getUniqueAppliedStub(new PrepareBatch()));
			sm.removeExpiredUniqueStubTables(Long.MAX_VALUE);
		} finally {
			sm.close();
		}

		// Lockey 未 alloc 时调用 lockShared 抛 IllegalStateException
		var unallocated = new Lockey(bin("k"));
		assertThrows(IllegalStateException.class, unallocated::lockShared);
		assertEquals(AbstractDbh2.eDuplicateTid, IModule.getErrorCode(IModule.errorCode(AbstractDbh2.ModuleId, AbstractDbh2.eDuplicateTid)));
	}
}
