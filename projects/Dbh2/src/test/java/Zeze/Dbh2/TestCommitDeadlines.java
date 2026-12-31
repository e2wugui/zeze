package Zeze.Dbh2;

import static java.util.Objects.requireNonNull;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import harness.Fast;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import Zeze.Builtin.Dbh2.BBatchTid;
import Zeze.Builtin.Dbh2.BPrepareBatch;
import Zeze.Builtin.Dbh2.Commit.BPrepareBatches;
import Zeze.Builtin.Dbh2.CommitBatch;
import Zeze.Builtin.Dbh2.PrepareBatch;
import Zeze.Builtin.Dbh2.UndoBatch;
import Zeze.Raft.RaftRpc;
import Zeze.Serialize.ByteBuffer;
import Zeze.Transaction.EmptyBean;
import Zeze.Transaction.LeaseFence;
import Zeze.Transaction.Procedure;
import Zeze.Util.Task;
import Zeze.Util.TaskCompletionSource;
import Zeze.Util.TaskCompletionSourceX;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

@Fast
@Timeout(20)
public class TestCommitDeadlines {
	private final CommitRocks.CoordinatorHost host = mock(CommitRocks.CoordinatorHost.class);
	private final BPrepareBatches.Data batches = new BPrepareBatches.Data();
	private final Dbh2Agent agent = mock(Dbh2Agent.class);
	private long prepareMs = 80_000;
	private long totalMs = 210_000;
	private final Dbh2Config config = new Dbh2Config() {
		@Override
		public long getPrepareMaxTime() {
			return prepareMs;
		}

		@Override
		public long getCommitRpcTimeout() {
			return totalMs;
		}
	};
	private CommitRocks rocks;

	@BeforeEach
	void setup(@TempDir Path home) throws Exception {
		Task.tryInitThreadPool();
		config.setCommitRocksHome(home.resolve("commit").toString());
		when(host.getDbh2Config()).thenReturn(config);
		when(host.nextTransactionId("master")).thenReturn(42L);
		when(host.openBucket(anyString())).thenReturn(agent);
		rocks = new CommitRocks(host, 0);
		add("a", "biz");
		when(agent.prepareBatch(any())).thenAnswer(call -> prepared(0));
		when(agent.undoBatch(42L)).thenAnswer(call -> ack(new UndoBatch()));
	}

	@AfterEach
	void close() {
		if (rocks != null)
			rocks.close();
	}

	private void add(String name, String table) {
		batches.getDatas().put(name, new BPrepareBatch.Data("master", "db", table,
				batches.getDatas().size() + 1L, 1L, null));
	}

	private static TaskCompletionSourceX<RaftRpc<BPrepareBatch.Data, EmptyBean.Data>> prepared(long code) {
		var future = new TaskCompletionSourceX<RaftRpc<BPrepareBatch.Data, EmptyBean.Data>>();
		var reply = new PrepareBatch();
		reply.setResultCode(code);
		future.setResult(reply);
		return future;
	}

	private static TaskCompletionSource<RaftRpc<BBatchTid.Data, EmptyBean.Data>> ack(
			RaftRpc<BBatchTid.Data, EmptyBean.Data> reply) {
		var future = new TaskCompletionSource<RaftRpc<BBatchTid.Data, EmptyBean.Data>>();
		future.setResult(reply);
		return future;
	}

	private CommitRocks.CommitDecision decide() {
		return rocks.commitDecide("127.0.0.1", 1, batches);
	}

	@ParameterizedTest
	@ValueSource(booleans = {false, true})
	void closingReplayStopsFurtherDispatchAndRetainsDecision(boolean abort) throws Exception {
		add("b", "second");
		decide();
		if (abort) {
			var state = requireNonNull(rocks.queryForTest(42L));
			state.setState(Commit.eAborted);
			var key = new byte[8];
			ByteBuffer.longBeHandler.set(key, 0, 42L);
			rocks.getCommitPoint().put(key, ByteBuffer.encode(state).Copy());
		}
		rocks.close();
		rocks = new CommitRocks(host, 0);
		var field = CommitRocks.class.getDeclaredField("redoWorkers");
		field.setAccessible(true);
		var workers = (ExecutorService)field.get(rocks);
		var entered = new CountDownLatch(1);
		var resume = new CountDownLatch(1);
		var dispatched = new AtomicInteger();
		org.mockito.stubbing.Answer<TaskCompletionSource<RaftRpc<BBatchTid.Data, EmptyBean.Data>>> send = call -> {
			if (dispatched.incrementAndGet() == 1) {
				entered.countDown();
				try {
					resume.await(5, TimeUnit.SECONDS);
				} catch (InterruptedException ignored) {
					// 模拟底层调用延迟退出并吞掉中断，必须依赖关闭标记停止下一桶。
					resume.await(5, TimeUnit.SECONDS);
				}
				throw new IllegalStateException("first dispatch failed");
			}
			return ack(abort ? new UndoBatch() : new CommitBatch());
		};
		if (abort)
			when(agent.undoBatch(42L)).thenAnswer(send);
		else
			when(agent.commitBatch(42L)).thenAnswer(send);
		rocks.redoTimer();
		try {
			assertTrue(entered.await(5, TimeUnit.SECONDS));
			rocks.close();
		} finally {
			resume.countDown();
		}
		assertTrue(workers.awaitTermination(5, TimeUnit.SECONDS));
		assertEquals(1, dispatched.get());
		rocks = new CommitRocks(host, 0);
		assertEquals(abort ? Commit.eAborted : Commit.eCommitting, requireNonNull(rocks.queryForTest(42L)).getState());
		Dbh2AgentStubSupport.awaitRedo(rocks);
		assertEquals(3, dispatched.get());
		assertEquals(0, rocks.countPendingCommits());
	}

	@Test
	void sameSlowBucketCannotOccupyAllReplayWorkers() throws Exception {
		var sequence = new AtomicLong();
		when(host.nextTransactionId("master")).thenAnswer(call -> sequence.incrementAndGet());
		for (int i = 0; i < 8; ++i)
			decide();
		batches.getDatas().clear();
		add("healthy", "other");
		decide();
		rocks.close();
		rocks = new CommitRocks(host, 0);
		var slowAck = new TaskCompletionSource<RaftRpc<BBatchTid.Data, EmptyBean.Data>>();
		var slowStarted = new CountDownLatch(2);
		var slowCalls = new AtomicInteger();
		var healthy = new CountDownLatch(1);
		when(agent.commitBatch(anyLong())).thenAnswer(call -> {
			if ((long)call.getArgument(0) == 9L) {
				healthy.countDown();
				return ack(new CommitBatch());
			}
			slowCalls.incrementAndGet();
			slowStarted.countDown();
			return slowAck;
		});
		var tasks = rocks.redoTimer();
		try {
			assertTrue(slowStarted.await(5, TimeUnit.SECONDS));
			assertTrue(healthy.await(5, TimeUnit.SECONDS), "healthy bucket waited for slow ACK");
			rocks.redoTimer();
			assertEquals(2, slowCalls.get());
		} finally {
			slowAck.setResult(new CommitBatch());
		}
		for (var task : tasks)
			task.get(5, TimeUnit.SECONDS);
		for (long tid = 1; tid <= 9; ++tid)
			verify(agent).commitBatch(tid);
		assertEquals(0, rocks.countPendingCommits());
	}

	@Test
	void replayOfIndependentBucketFinishesWhileFirstAckIsPending() throws Exception {
		// 同一条带上的两个 tid 也不能跨 RPC 相互阻塞。
		when(host.nextTransactionId("master")).thenReturn(42L, 298L);
		decide();
		batches.getDatas().clear();
		add("b", "other");
		decide();
		rocks.close();
		rocks = new CommitRocks(host, 0);
		var pending = new TaskCompletionSource<RaftRpc<BBatchTid.Data, EmptyBean.Data>>();
		var firstSent = new CountDownLatch(1);
		when(agent.commitBatch(42L)).thenAnswer(call -> {
			firstSent.countDown();
			return pending;
		});
		when(agent.commitBatch(298L)).thenReturn(ack(new CommitBatch()));
		rocks.start();
		try {
			assertTrue(firstSent.await(5, TimeUnit.SECONDS));
			long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
			while (rocks.queryForTest(298L) != null) {
				assertTrue(System.nanoTime() < deadline, "second transaction blocked by first ACK");
				Thread.sleep(10);
			}
			assertNotNull(rocks.queryForTest(42L));
			assertTrue(rocks.redoTimer().stream().anyMatch(task -> !task.isDone()));
		} finally {
			pending.setResult(new CommitBatch());
		}
		Dbh2AgentStubSupport.awaitRedo(rocks);
		verify(agent).commitBatch(42L);
		verify(agent).commitBatch(298L);
		assertEquals(0, rocks.countPendingCommits());
	}

	@Test
	void prepareRetryShortensRaftTimeoutAndReservesGrace() {
		prepareMs = 16_000;
		config.setRpcTimeout(15_000);
		var timeouts = new ArrayList<Integer>();
		when(agent.prepareBatch(any(), anyInt())).thenAnswer(call -> {
			timeouts.add(call.getArgument(1));
			return prepared(timeouts.size() == 1 ? Procedure.RaftRetry : 0);
		});
		var decision = decide();
		assertEquals(2, timeouts.size());
		assertTrue(timeouts.getFirst() <= prepareMs - Dbh2Agent.SendForWaitGraceMs);
		assertTrue(timeouts.getLast() <= timeouts.getFirst() - 190);
		assertTrue(timeouts.getLast() > 0);
		when(agent.commitBatch(42L)).thenReturn(ack(new CommitBatch()));
		rocks.commitDeliver(decision);
	}

	@Test
	void shortConfiguredTimeoutStillAllowsPrepare() {
		prepareMs = 2_000;
		config.setRpcTimeout(1_000);
		when(agent.commitBatch(42L)).thenReturn(ack(new CommitBatch()));
		rocks.commitDeliver(decide());
		verify(agent).prepareBatch(any());
	}

	@Test
	void exhaustedPrepareSkipsDispatchButUndoesEveryParticipant() throws Exception {
		prepareMs = 0;
		add("b", "biz");
		assertThrows(CommitRocks.PreCommitConflictException.class, this::decide);
		verify(agent, never()).prepareBatch(any());
		verify(agent, never()).prepareBatch(any(), anyInt());
		verify(agent, times(2)).undoBatch(42L);
		assertNull(rocks.queryForTest(42L));
	}

	@Test
	void dispatchFailureDrainsSentPrepareWithinBudget() throws Exception {
		prepareMs = 600;
		config.setRpcTimeout(100);
		add("b", "biz");
		var waits = new ArrayList<Long>();
		var pending = new TaskCompletionSourceX<RaftRpc<BPrepareBatch.Data, EmptyBean.Data>>() {
			@Override
			public RaftRpc<BPrepareBatch.Data, EmptyBean.Data> get(long timeout, TimeUnit unit) {
				waits.add(unit.toMillis(timeout));
				return super.get(timeout, unit);
			}
		};
		var dispatchError = new IllegalStateException("second dispatch failed");
		when(agent.prepareBatch(any())).thenReturn(pending).thenThrow(dispatchError);
		var failure = assertThrows(CommitRocks.PreCommitConflictException.class, this::decide);
		assertSame(dispatchError, failure.getCause());
		assertEquals(1, waits.size());
		assertTrue(waits.getFirst() > 0 && waits.getFirst() <= prepareMs);
		verify(agent, times(2)).undoBatch(42L);
		assertNull(rocks.queryForTest(42L));
	}

	@Test
	void prepareTimeoutSharesWaitAndUndoHasIndependentBudget() throws Exception {
		prepareMs = 600;
		config.setRpcTimeout(100);
		add("b", "biz");
		var waits = new ArrayList<Long>();
		when(agent.prepareBatch(any())).thenAnswer(call ->
				new TaskCompletionSourceX<RaftRpc<BPrepareBatch.Data, EmptyBean.Data>>() {
					@Override
					public RaftRpc<BPrepareBatch.Data, EmptyBean.Data> get(long timeout, TimeUnit unit) {
						waits.add(unit.toMillis(timeout));
						return super.get(timeout, unit);
					}
				});
		var undoWaits = new ArrayList<Long>();
		var undo = new TaskCompletionSource<RaftRpc<BBatchTid.Data, EmptyBean.Data>>() {
			@Override
			public RaftRpc<BBatchTid.Data, EmptyBean.Data> get(long timeout, TimeUnit unit) {
				undoWaits.add(unit.toMillis(timeout));
				return super.get(timeout, unit);
			}
		};
		undo.setResult(new UndoBatch());
		when(agent.undoBatch(42L)).thenReturn(undo);
		var failure = assertThrows(CommitRocks.PreCommitConflictException.class, this::decide);
		assertInstanceOf(TimeoutException.class, Task.getRootCause(failure));
		assertEquals(2, waits.size());
		assertTrue(waits.getFirst() > 0 && waits.getFirst() <= prepareMs);
		assertEquals(0L, waits.getLast());
		assertEquals(2, undoWaits.size());
		assertTrue(undoWaits.getLast() > 0 && undoWaits.getFirst() <= 5_100);
		verify(agent, times(2)).undoBatch(42L);
		assertNull(rocks.queryForTest(42L));
	}

	@Test
	void undoDeadlineRetainsOnlyUnconfirmedParticipant() throws Exception {
		// 扣除应答余量后仅有 600ms，第一项超时后仍应收集第二项已经到达的 ACK。
		totalMs = 5_600;
		config.setRpcTimeout(100);
		prepareMs = 600;
		add("b", "biz");
		when(agent.prepareBatch(any())).thenReturn(prepared(Procedure.Exception));
		when(agent.undoBatch(42L)).thenReturn(new TaskCompletionSource<>()).thenReturn(ack(new UndoBatch()));
		var failure = assertThrows(RuntimeException.class, this::decide);
		assertFalse(failure instanceof CommitRocks.PreCommitConflictException);
		assertInstanceOf(TimeoutException.class, Task.getRootCause(failure.getSuppressed()[0]));
		var state = requireNonNull(rocks.queryForTest(42L));
		assertEquals(Commit.eAborted, state.getState());
		assertEquals(1, state.getBuckets().size());
		verify(agent, times(2)).undoBatch(42L);
	}

	@Test
	void commitDeadlineCollectsCompletedAckAndRedoFinishes() throws Exception {
		add("b", "biz");
		totalMs = 5_600;
		prepareMs = 600;
		config.setRpcTimeout(100);
		var decision = decide();
		when(agent.commitBatch(42L)).thenReturn(new TaskCompletionSource<>()).thenReturn(ack(new CommitBatch()));
		var failure = assertThrows(RuntimeException.class, () -> rocks.commitDeliver(decision));
		assertInstanceOf(TimeoutException.class, Task.getRootCause(failure));
		var state = requireNonNull(rocks.queryForTest(42L));
		assertEquals(Commit.eCommitting, state.getState());
		assertEquals(1, state.getBuckets().size());
		assertEquals(0, rocks.getInFlightCount());
		replay(decision);
		verify(agent, times(3)).commitBatch(42L);
	}

	private void replay(CommitRocks.CommitDecision decision) throws Exception {
		rocks.close();
		rocks = new CommitRocks(host, 0);
		var redo = CommitRocks.class.getDeclaredMethod("redo", byte[].class, long.class);
		redo.setAccessible(true);
		assertEquals(true, redo.invoke(rocks, decision.tidBytes, decision.tid));
		assertNull(rocks.queryForTest(decision.tid));
	}

	@Test
	void fenceWaitUsesRemainingForegroundBudget() throws Exception {
		add("f", LeaseFence.TABLE_NAME);
		// 前台预算低于单次 RPC 等待上限 5100ms，同时给 Prepare 和业务桶裁剪留出余量。
		long foregroundMs = 3_000;
		long businessDelayMs = 100;
		totalMs = 5_000 + foregroundMs;
		prepareMs = foregroundMs;
		config.setRpcTimeout(100);
		var waits = new ArrayList<Long>();
		when(agent.commitBatch(42L)).thenAnswer(call -> {
			var future = new TaskCompletionSource<RaftRpc<BBatchTid.Data, EmptyBean.Data>>() {
				@Override
				public RaftRpc<BBatchTid.Data, EmptyBean.Data> get(long timeout, TimeUnit unit) {
					waits.add(unit.toMillis(timeout));
					return super.get(timeout, unit);
				}
			};
			if (waits.isEmpty()) {
				Thread.sleep(businessDelayMs);
				future.setResult(new CommitBatch());
			}
			return future;
		});
		var decision = decide();
		var failure = assertThrows(RuntimeException.class, () -> rocks.commitDeliver(decision));
		assertInstanceOf(TimeoutException.class, Task.getRootCause(failure));
		assertEquals(2, waits.size());
		assertTrue(waits.getLast() > 0 && waits.getLast() <= foregroundMs - businessDelayMs + 10, waits.toString());
		var state = requireNonNull(rocks.queryForTest(42L));
		assertEquals(List.of("f"), state.getBuckets());
		assertEquals(Commit.eResolveCommit, rocks.resolve(42L));
	}

	@Test
	void expiredForegroundBudgetSkipsFenceAndRetainsRedo() throws Exception {
		add("f", LeaseFence.TABLE_NAME);
		long foregroundMs = 3_000;
		totalMs = 5_000 + foregroundMs;
		prepareMs = foregroundMs;
		config.setRpcTimeout(100);
		var fence = mock(Dbh2Agent.class);
		when(host.openBucket("f")).thenReturn(fence);
		when(fence.prepareBatch(any())).thenReturn(prepared(0));
		when(fence.commitBatch(42L)).thenReturn(ack(new CommitBatch()));
		when(agent.commitBatch(42L)).thenAnswer(call -> {
			// 在业务桶派发中耗尽整个预算，返回的已完成 ACK 仍应被收集并裁剪。
			Thread.sleep(foregroundMs);
			return ack(new CommitBatch());
		});

		var decision = decide();
		var failure = assertThrows(RuntimeException.class, () -> rocks.commitDeliver(decision));
		assertEquals("commit delivery deadline exceeded tid=42", Task.getRootCause(failure).getMessage());
		verify(agent).commitBatch(42L);
		verify(fence, never()).commitBatch(42L);
		assertEquals(0, rocks.getInFlightCount());
		var state = requireNonNull(rocks.queryForTest(42L));
		assertEquals(Commit.eCommitting, state.getState());
		assertEquals(List.of("f"), state.getBuckets());
		assertEquals(List.of("f"), state.getFenceBuckets());
		assertEquals(Commit.eResolveCommit, rocks.resolve(42L));

		replay(decision);
		verify(agent, times(1)).commitBatch(42L);
		verify(fence).commitBatch(42L);
	}
}
