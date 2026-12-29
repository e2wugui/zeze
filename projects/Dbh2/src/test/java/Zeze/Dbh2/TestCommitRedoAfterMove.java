package Zeze.Dbh2;

import static java.util.Objects.requireNonNull;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import harness.Fast;
import java.nio.file.Path;
import java.util.List;
import Zeze.Builtin.Dbh2.BBatchTid;
import Zeze.Builtin.Dbh2.BBucketMeta;
import Zeze.Builtin.Dbh2.BPrepareBatch;
import Zeze.Builtin.Dbh2.Commit.BPrepareBatches;
import Zeze.Builtin.Dbh2.CommitBatch;
import Zeze.Builtin.Dbh2.PrepareBatch;
import Zeze.Dbh2.Master.MasterTable;
import Zeze.Net.Binary;
import Zeze.Raft.RaftRpc;
import Zeze.Transaction.EmptyBean;
import Zeze.Transaction.LeaseFence;
import Zeze.Util.Task;
import Zeze.Util.TaskCompletionSource;
import Zeze.Util.TaskCompletionSourceX;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

@Fast
@Timeout(30)
public class TestCommitRedoAfterMove {
	private final CommitRocks.CoordinatorHost host = mock(CommitRocks.CoordinatorHost.class);
	private final BPrepareBatches.Data batches = new BPrepareBatches.Data();

	@BeforeEach
	void setup(@TempDir Path home) {
		var config = new Dbh2Config();
		config.setCommitRocksHome(home.resolve("commit").toString());
		when(host.getDbh2Config()).thenReturn(config);
		when(host.nextTransactionId("master")).thenReturn(42L);
	}

	private Dbh2Agent participant(String raft, String table, long id) {
		var agent = mock(Dbh2Agent.class);
		when(host.openBucket(raft)).thenReturn(agent);
		var pb = new BPrepareBatch.Data("master", "db", table, id, 1L, null);
		batches.getDatas().put(raft, pb);
		var prepared = new TaskCompletionSourceX<RaftRpc<BPrepareBatch.Data, EmptyBean.Data>>();
		prepared.setResult(new PrepareBatch(pb));
		when(agent.prepareBatch(same(pb))).thenReturn(prepared);
		return agent;
	}

	private static TaskCompletionSource<RaftRpc<BBatchTid.Data, EmptyBean.Data>> reply(boolean ok) {
		var result = new TaskCompletionSource<RaftRpc<BBatchTid.Data, EmptyBean.Data>>();
		if (ok)
			result.setResult(new CommitBatch());
		else
			result.setException(new RuntimeException("commit ACK unavailable"));
		return result;
	}

	private static MasterTable.Data topology(long id, long epoch) {
		var snapshot = new MasterTable.Data();
		var meta = new BBucketMeta.Data();
		meta.setBucketId(id);
		meta.setEpoch(epoch);
		snapshot.getBuckets().put(Binary.Empty, meta);
		return snapshot;
	}

	// 决策落盘后关闭并重开真实 CommitRocks，不启动定时器，逐轮驱动后台重做。
	private CommitRocks.CommitDecision decide() throws Exception {
		var rocks = new CommitRocks(host, 0);
		try {
			return rocks.commitDecide("127.0.0.1", 1, batches);
		} finally {
			rocks.close();
		}
	}

	private boolean replay(CommitRocks.CommitDecision decision, String... remaining) throws Exception {
		var rocks = new CommitRocks(host, 0);
		try {
			var redo = CommitRocks.class.getDeclaredMethod("redo", byte[].class, long.class);
			redo.setAccessible(true);
			boolean done = (boolean)redo.invoke(rocks, decision.tidBytes, decision.tid);
			var state = rocks.queryForTest(decision.tid);
			if (remaining.length == 0) {
				assertNull(state);
				assertEquals(0, rocks.countPendingCommits());
			} else {
				assertEquals(1, rocks.countPendingCommits());
				assertEquals(Commit.eCommitting, requireNonNull(state).getState());
				assertEquals("master", state.getMaster());
				assertEquals(remaining.length, state.getBuckets().size());
				assertTrue(state.getBuckets().containsAll(List.of(remaining)));
				assertEquals(remaining.length, state.getBucketIdentities().size());
				for (int i = 0; i < remaining.length; i++) {
					var pb = batches.getDatas().get(state.getBuckets().get(i));
					var id = state.getBucketIdentities().get(i);
					assertEquals(pb.getExpectedBucketId(), id.getBucketId());
					assertEquals(pb.getTable(), id.getTable());
					assertEquals(pb.getDatabase(), id.getDatabase());
				}
				assertEquals(decision.state.getFenceBuckets().stream().filter(state.getBuckets()::contains).toList(),
						state.getFenceBuckets());
			}
			return done;
		} finally {
			rocks.close();
		}
	}

	@Test
	void lostAckThenMoveCompletesAfterRestart() throws Exception {
		var a = participant("a", "orders", 1);
		when(a.commitBatch(42)).thenReturn(reply(false));
		when(host.getMasterBuckets("master", "db", "orders")).thenReturn(topology(2, 2));
		assertTrue(replay(decide()));
		verify(a).commitBatch(42);
	}

	@Test
	void failedLookupEmptySnapshotAndSplitKeepParticipant() throws Exception {
		var a = participant("a", "orders", 1);
		when(a.commitBatch(42)).thenReturn(reply(false));
		when(host.getMasterBuckets("master", "db", "orders"))
				.thenThrow(new RuntimeException("master offline"))
				.thenReturn(new MasterTable.Data()).thenReturn(topology(1, 5)).thenReturn(topology(7, 6));
		var decision = decide();
		for (int i = 0; i < 3; i++)
			assertFalse(replay(decision, "a"));
		assertTrue(replay(decision));
	}

	@Test
	void partialAcksAndMovesKeepIdentitiesAlignedAndFenceLast() throws Exception {
		var a = participant("a", "orders", 1);
		var b = participant("b", "orders", 2);
		var c = participant("c", "orders", 3);
		var d = participant("d", "orders", 4);
		var fence = participant("f", LeaseFence.TABLE_NAME, 5);
		when(a.commitBatch(42)).thenReturn(reply(false));
		when(b.commitBatch(42)).thenReturn(reply(true));
		when(c.commitBatch(42)).thenReturn(reply(false)).thenReturn(reply(false)).thenReturn(reply(true));
		when(d.commitBatch(42)).thenReturn(reply(false));
		when(fence.commitBatch(42)).thenReturn(reply(true));
		when(host.getMasterBuckets("master", "db", "orders")).thenReturn(topology(3, 2));
		var decision = decide();
		assertFalse(replay(decision, "c", "f"));
		verify(fence, never()).commitBatch(42);
		verify(host).getMasterBuckets("master", "db", "orders");
		verify(host, never()).getMasterBuckets("master", "db", LeaseFence.TABLE_NAME);
		assertTrue(replay(decision));
		verify(a).commitBatch(42);
		verify(b).commitBatch(42);
		verify(d).commitBatch(42);
		verify(fence).commitBatch(42);
	}

	@Test
	void retiredFenceIsPrunedBeforeFloorAndSurvivesRestart() throws Exception {
		var first = participant("first", LeaseFence.TABLE_NAME, 10);
		var floor = participant("floor", LeaseFence.TABLE_NAME, 11);
		batches.getDatas().get("floor").getBatch().getFenceGuards().put(Binary.Empty, AbstractDbh2.eFenceCheckFloor);
		when(first.commitBatch(42)).thenReturn(reply(false));
		when(floor.commitBatch(42)).thenReturn(reply(false)).thenReturn(reply(true));
		when(host.getMasterBuckets("master", "db", LeaseFence.TABLE_NAME)).thenReturn(topology(11, 1));
		var decision = decide();
		assertFalse(replay(decision, "floor"));
		assertTrue(replay(decision));
		verify(first).commitBatch(42);
		verify(floor, times(2)).commitBatch(42);
	}

	@Test
	void foregroundDeliveryNeverConsultsTopology() throws Exception {
		Task.tryInitThreadPool();
		var a = participant("a", "orders", 1);
		when(a.commitBatch(42)).thenReturn(reply(false));
		var rocks = new CommitRocks(host, 0);
		CommitRocks.CommitDecision decision;
		try {
			decision = rocks.commitDecide("127.0.0.1", 1, batches);
			assertThrows(RuntimeException.class, () -> rocks.commitDeliver(decision));
			verify(host, never()).getMasterBuckets(anyString(), anyString(), anyString());
			assertEquals(1, rocks.countPendingCommits());
		} finally {
			rocks.close();
		}
		when(host.getMasterBuckets("master", "db", "orders")).thenReturn(topology(2, 2));
		assertTrue(replay(decision));
	}

	@Test
	void successfulReplayDoesNotQueryMaster() throws Exception {
		var a = participant("a", "orders", 1);
		when(a.commitBatch(42)).thenReturn(reply(true));
		assertTrue(replay(decide()));
		verify(host, never()).getMasterBuckets(anyString(), anyString(), anyString());
	}
}
