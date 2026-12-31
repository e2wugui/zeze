package Zeze.Raft;

import static java.util.Objects.requireNonNull;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import Zeze.Builtin.GlobalCoordinatorWithRaft.BAcquiredState;
import Zeze.Config;
import Zeze.Raft.RocksRaft.Changes;
import Zeze.Raft.RocksRaft.Rocks;
import Zeze.Raft.RocksRaft.RocksMode;
import Zeze.Util.Task;
import harness.Fast;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/**
 * 验证 Raft 日志命运未决（appendLog 等待两轮超时返回 Undetermined 或退位取消在途日志）时的 fail-closed 行为：
 * 1. 调用方释放悲观锁前立即登记未决门禁水位并迫使当前任期 Leader 主动退位；
 * 2. 门禁激活期间阻断新 RocksRaft 事务、在途事务的表访问及非 HeartbeatLog 追加，放行 HeartbeatLog；
 * 3. tryApply 追平或冲突截断清除全部未决条目后自动解除门禁，部分截断仅收窄门禁水位不误放行。
 */
@Fast
@Timeout(30)
public class TestUndeterminedLogFenceAndStepDown {
	@TempDir
	Path directory;

	private RaftConfig newConfig(String name, String subDir) {
		var config = RaftConfig.loadFromString("""
				<raft Name="%s" AppendEntriesTimeout="1000" LeaderHeartbeatTimer="1200">
					<node Host="127.0.0.1" Port="17680"/>
					<node Host="127.0.0.1" Port="17681"/>
					<node Host="127.0.0.1" Port="17682"/>
				</raft>
				""".formatted(name));
		config.setDbHome(directory.resolve(subDir).toString());
		return config;
	}

	private static void forceLeaderState(Raft raft) throws Exception {
		var state = Raft.class.getDeclaredField("state");
		state.setAccessible(true);
		state.set(raft, Raft.RaftState.Leader);
	}

	@Test
	public void testUndeterminedTimeoutStepsDownAndFencesUntilApplied() throws Exception {
		Task.tryInitThreadPool();
		try (var rocks = new Rocks(null, RocksMode.Pessimism, newConfig("127.0.0.1:17680", "raft-stepdown"), new Config())) {
			rocks.registerTableTemplate("UndeterminedFence", Integer.class, BAcquiredState.class);
			var table = requireNonNull(rocks.<Integer, BAcquiredState>getTableTemplate("UndeterminedFence")).openTable(0);
			var raft = requireNonNull(rocks.getRaft());
			var seq = raft.getLogSequence();

			var stepDownCount = new AtomicInteger();
			raft.setOnStepDown(stepDownCount::incrementAndGet);

			// 模拟单机处于 Leader 态且无任何 Follower 响应复制，真实走完 appendLog 两轮超时路径。
			raft.lock();
			try {
				seq.trySetTerm(1);
				forceLeaderState(raft);
			} finally {
				raft.unlock();
			}

			long beforeIndex = seq.getLastIndex();
			long rc = rocks.newProcedure(() -> {
				table.put(1, new BAcquiredState(7));
				return 0L;
			}).call();

			assertEquals(Zeze.Transaction.Procedure.RaftRetry, rc);
			long pendingIndex = beforeIndex + 1;
			assertEquals(pendingIndex, seq.getLastIndex(), "超时后日志仍滞留在日志序列中");
			assertFalse(raft.isLeader(), "未决日志超时释放悲观锁前必须迫使当前 Leader 主动退位");
			assertEquals(1, stepDownCount.get(), "主动退位应触发 onStepDown 回调");
			assertTrue(raft.hasUndeterminedPendingLog(), "必须拉起未决日志门禁");
			assertEquals(pendingIndex, seq.getUndeterminedPendingIndex());

			// 即使重新切回 Leader 态，在未决日志尚未 apply/截断前，新事务与非心跳日志必须继续被门禁阻断。
			raft.lock();
			try {
				forceLeaderState(raft);
			} finally {
				raft.unlock();
			}
			var bodyExecuted = new AtomicBoolean();
			long blockedRc = rocks.newProcedure(() -> {
				bodyExecuted.set(true);
				table.put(1, new BAcquiredState(9));
				return 0L;
			}).call();
			assertEquals(Zeze.Transaction.Procedure.RaftRetry, blockedRc);
			assertFalse(bodyExecuted.get(), "门禁激活时不得进入事务体读取旧状态");
			assertThrows(RaftRetryException.class, () -> seq.appendLog(new Changes(rocks), null, -1),
					"门禁激活时必须阻止追加普通业务日志");

			// HeartbeatLog（如新任期 SetLeaderReadyEvent）必须放行，以推进 commitIndex/lastApplied 解除门禁。
			var hbResult = seq.appendLog(new HeartbeatLog(HeartbeatLog.SetLeaderReadyEvent), null, -1);
			assertEquals(pendingIndex + 1, hbResult.index);

			// 模拟未决日志后续提交并被 tryApply 追平（因原 leaderAppendLogs 已移除，将走 followerApply 路径）。
			raft.lock();
			try {
				var pendingLog = seq.readLog(pendingIndex);
				seq.tryApply(pendingLog, Long.MAX_VALUE);
			} finally {
				raft.unlock();
			}

			assertFalse(raft.hasUndeterminedPendingLog(), "lastApplied 追平未决索引后应自动解除门禁");
			assertEquals(0L, seq.getUndeterminedPendingIndex());

			// 解除门禁后读取应观察到已应用的未决写入结果。
			var observed = new AtomicInteger(-1);
			long readRc = rocks.newProcedure(() -> {
				var v = table.get(1);
				observed.set(v != null ? v.getState() : -2);
				return -1L; // 只读退出，不追加新日志
			}).call();
			assertEquals(-1L, readRc);
			assertEquals(7, observed.get());
		}
	}

	@Test
	public void testCancelPendingAppendLogFuturesFencesAndTruncationNarrows() throws Exception {
		Task.tryInitThreadPool();
		try (var rocks = new Rocks(null, RocksMode.Pessimism, newConfig("127.0.0.1:17680", "raft-truncate"), new Config())) {
			var raft = requireNonNull(rocks.getRaft());
			var seq = raft.getLogSequence();

			raft.lock();
			try {
				seq.trySetTerm(1);
				forceLeaderState(raft);
				// 写入两条在途日志（带 leaderCallback 登记于 leaderAppendLogs）。
				var r1 = seq.appendLog(new HeartbeatLog(), (l, ok) -> {
				}, 1);
				var r2 = seq.appendLog(new HeartbeatLog(), (l, ok) -> {
				}, 1);
				assertEquals(1L, r1.index);
				assertEquals(2L, r2.index);

				// 退位取消所有在途 future 时，须登记最高未决索引 2。
				seq.cancelPendingAppendLogFutures();
				assertTrue(seq.hasUndeterminedPendingLog());
				assertEquals(2L, seq.getUndeterminedPendingIndex());

				// 收到新任期日志仅截断 index=2（保留未应用的 index=1）：门禁应收窄至 1 而非清零。
				var onTruncate = LogSequence.class.getDeclaredMethod("onTruncateUndetermined", long.class);
				onTruncate.setAccessible(true);
				onTruncate.invoke(seq, 2L);
				assertTrue(seq.hasUndeterminedPendingLog(), "仍有未应用的 index=1 未决，不能误清门禁");
				assertEquals(1L, seq.getUndeterminedPendingIndex());

				// 继续截断至 index=1（剩余最大索引 0 == lastApplied）：门禁彻底清零。
				onTruncate.invoke(seq, 1L);
				assertFalse(seq.hasUndeterminedPendingLog());
				assertEquals(0L, seq.getUndeterminedPendingIndex());
			} finally {
				raft.unlock();
			}
		}
	}

	@Test
	public void testInFlightTransactionAbortsOnTableAccessAfterFenceRaised() throws Exception {
		Task.tryInitThreadPool();
		try (var rocks = new Rocks(null, RocksMode.Pessimism, newConfig("127.0.0.1:17680", "raft-inflight"), new Config())) {
			rocks.registerTableTemplate("InFlightFence", Integer.class, BAcquiredState.class);
			var table = requireNonNull(rocks.<Integer, BAcquiredState>getTableTemplate("InFlightFence")).openTable(0);
			var raft = requireNonNull(rocks.getRaft());
			var seq = raft.getLogSequence();

			var reachedAfterGet = new AtomicBoolean();
			long rc = rocks.newProcedure(() -> {
				// 模拟事务已通过 perform 入口检查，但在访问表前另一线程拉起了未决门禁。
				raft.lock();
				try {
					seq.trySetTerm(1);
					forceLeaderState(raft);
					seq.appendLog(new HeartbeatLog(), (l, ok) -> {
					}, 1);
					seq.cancelPendingAppendLogFutures();
				} finally {
					raft.unlock();
				}
				assertTrue(raft.hasUndeterminedPendingLog());
				table.get(1); // 应立即抛 RaftRetryException
				reachedAfterGet.set(true);
				return 0L;
			}).call();

			assertEquals(Zeze.Transaction.Procedure.RaftRetry, rc);
			assertFalse(reachedAfterGet.get(), "门禁拉起后表访问必须立即中止，防止与后台 followerApply 竞态");
		}
	}
}
