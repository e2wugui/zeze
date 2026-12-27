package Zeze.Raft;

import java.nio.file.Path;
import Zeze.Config;
import Zeze.Util.Task;
import harness.Fast;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

@Fast
public class TestGrantedVoteElectionWindow {
	@Test
	void grantsRefreshTimerAndRejectionsDoNotDelayElection(@TempDir Path home) throws Exception {
		Task.tryInitThreadPool();
		var config = RaftConfig.loadFromString("""
				<raft Name="127.0.0.1:19610" DbHome="%s">
				  <node Host="127.0.0.1" Port="19610"/>
				  <node Host="127.0.0.1" Port="19611"/>
				  <node Host="127.0.0.1" Port="19612"/>
				</raft>
				""".formatted(home));
		var raft = new Raft(new StateMachine() {
			@Override public SnapshotResult snapshot(String path) { throw new UnsupportedOperationException(); }
			@Override public void loadSnapshot(String path) { }
		}, null, config, new Config());
		try {
			raft.lock();
			try {
				var sequence = raft.getLogSequence();
				sequence.trySetTerm(2);
				long silentAt = Zeze.Util.BootClock.bootTimeMillis()
						- config.getLeaderHeartbeatTimer() - RaftConfig.ElectionTimeoutBase - 1;
				sequence.setLeaderActiveTime(silentAt);
				var process = Raft.class.getDeclaredMethod("processRequestVote", RequestVote.class);
				process.setAccessible(true);
				var vote = new RequestVote();
				vote.Argument.setTerm(2);
				vote.Argument.setCandidateId("127.0.0.1_19611");
				long before = Zeze.Util.BootClock.bootTimeMillis();
				process.invoke(raft, vote);
				assertTrue(vote.Result.getVoteGranted());
				assertTrue(sequence.getLeaderActiveTime() >= before);
				var timer = Raft.class.getDeclaredField("nextVoteTime");
				timer.setAccessible(true);
				assertEquals(sequence.getLeaderActiveTime() + sequence.getElectionTimeout(), timer.getLong(raft));
				var state = Raft.class.getDeclaredField("state");
				state.setAccessible(true);
				state.set(raft, Raft.RaftState.Candidate);
				timer.setLong(raft, 7);
				sequence.setLeaderActiveTime(silentAt);
				var rejected = new RequestVote();
				rejected.Argument.setTerm(2);
				rejected.Argument.setCandidateId("127.0.0.1_19612");
				process.invoke(raft, rejected);
				assertFalse(rejected.Result.getVoteGranted());
				assertEquals(silentAt, sequence.getLeaderActiveTime());
				assertEquals(7, timer.getLong(raft));
			} finally {
				raft.unlock();
			}
		} finally {
			raft.shutdown();
		}
	}

	@Test
	void higherTermRejectedVoteDoesNotResetElectionTimer(@TempDir Path home) throws Exception {
		Task.tryInitThreadPool();
		var config = RaftConfig.loadFromString("""
				<raft Name="127.0.0.1:19620" DbHome="%s">
				  <node Host="127.0.0.1" Port="19620"/>
				  <node Host="127.0.0.1" Port="19621"/>
				  <node Host="127.0.0.1" Port="19622"/>
				</raft>
				""".formatted(home));
		var raft = new Raft(new StateMachine() {
			@Override public SnapshotResult snapshot(String path) { throw new UnsupportedOperationException(); }
			@Override public void loadSnapshot(String path) { }
		}, null, config, new Config());
		try {
			raft.lock();
			try {
				var sequence = raft.getLogSequence();
				sequence.trySetTerm(2);
				sequence.saveLog(new RaftLog(2, 1, new HeartbeatLog()));
				var lastIndexField = LogSequence.class.getDeclaredField("lastIndex");
				lastIndexField.setAccessible(true);
				lastIndexField.setLong(sequence, 1);

				var process = Raft.class.getDeclaredMethod("processRequestVote", RequestVote.class);
				process.setAccessible(true);

				// Follower 收到更高任期但日志落后的 RequestVote：更新 term 但拒投，不得重置 leaderActiveTime。
				long silentAt = Zeze.Util.BootClock.bootTimeMillis()
						- config.getLeaderHeartbeatTimer() - RaftConfig.ElectionTimeoutBase - 1;
				sequence.setLeaderActiveTime(silentAt);
				var staleFollowerVote = new RequestVote();
				staleFollowerVote.Argument.setTerm(3);
				staleFollowerVote.Argument.setCandidateId("127.0.0.1_19621");
				staleFollowerVote.Argument.setLastLogIndex(0);
				staleFollowerVote.Argument.setLastLogTerm(0);
				process.invoke(raft, staleFollowerVote);
				assertFalse(staleFollowerVote.Result.getVoteGranted());
				assertEquals(3, sequence.getTerm());
				assertEquals(silentAt, sequence.getLeaderActiveTime(), "更高任期被拒 RequestVote 不得刷新 Follower 选举计时");

				// Candidate 收到更高任期但日志落后的 RequestVote：退回 Follower 且拒投，不得重置 leaderActiveTime。
				var stateField = Raft.class.getDeclaredField("state");
				stateField.setAccessible(true);
				stateField.set(raft, Raft.RaftState.Candidate);
				sequence.setLeaderActiveTime(silentAt);
				var staleCandidateVote = new RequestVote();
				staleCandidateVote.Argument.setTerm(4);
				staleCandidateVote.Argument.setCandidateId("127.0.0.1_19622");
				staleCandidateVote.Argument.setLastLogIndex(0);
				staleCandidateVote.Argument.setLastLogTerm(0);
				process.invoke(raft, staleCandidateVote);
				assertFalse(staleCandidateVote.Result.getVoteGranted());
				assertEquals(4, sequence.getTerm());
				assertEquals(Raft.RaftState.Follower, raft.getState());
				assertEquals(silentAt, sequence.getLeaderActiveTime(), "更高任期被拒 RequestVote 不得刷新 Candidate 选举计时");

				// Leader -> Follower 退位必须刷新 leaderActiveTime（Leader 期间不维护该计时）。
				stateField.set(raft, Raft.RaftState.Leader);
				sequence.setLeaderActiveTime(silentAt);
				long beforeStepDown = Zeze.Util.BootClock.bootTimeMillis();
				raft.convertStateTo(Raft.RaftState.Follower);
				assertTrue(sequence.getLeaderActiveTime() >= beforeStepDown, "Leader 退位必须刷新 leaderActiveTime");
			} finally {
				raft.unlock();
			}
		} finally {
			raft.shutdown();
		}
	}

	@Test
	void quorumLeaseRequiresLeaderReadyTermAndActiveLeaderRejectsDisruptiveVote(@TempDir Path home) throws Exception {
		Task.tryInitThreadPool();
		var config = RaftConfig.loadFromString("""
				<raft Name="127.0.0.1:19630" DbHome="%s" PreVote="false">
				  <node Host="127.0.0.1" Port="19630"/>
				  <node Host="127.0.0.1" Port="19631"/>
				  <node Host="127.0.0.1" Port="19632"/>
				</raft>
				""".formatted(home));
		var raft = new Raft(new StateMachine() {
			@Override public SnapshotResult snapshot(String path) { throw new UnsupportedOperationException(); }
			@Override public void loadSnapshot(String path) { }
		}, null, config, new Config());
		try {
			raft.lock();
			try {
				var sequence = raft.getLogSequence();
				sequence.trySetTerm(5);

				// P0-2: Follower 刚收到活跃 Leader 心跳（未满最小选举沉默窗口）时，即使 preVote=false 也必须拒投且不推高 term
				sequence.setLeaderActiveTime(Zeze.Util.BootClock.bootTimeMillis());
				var process = Raft.class.getDeclaredMethod("processRequestVote", RequestVote.class);
				process.setAccessible(true);
				var disruptiveVote = new RequestVote();
				disruptiveVote.Argument.setTerm(6);
				disruptiveVote.Argument.setCandidateId("127.0.0.1_19631");
				process.invoke(raft, disruptiveVote);
				assertFalse(disruptiveVote.Result.getVoteGranted(), "活跃 Leader 租约窗口内必须拒绝 RequestVote");
				assertEquals(5, sequence.getTerm(), "被活跃 Leader 窗口拒绝的 RequestVote 不得推高本地 term");

				// P0-1: Leader 在 SetLeaderReadyEvent 尚未 apply 到本任期前（leaderReadyTerm != term），
				// 即使已收到多数派心跳 ACK 也绝不得返回 isLeaderQuorumFresh == true
				var stateField = Raft.class.getDeclaredField("state");
				stateField.setAccessible(true);
				stateField.set(raft, Raft.RaftState.Leader);
				long nowBoot = Zeze.Util.BootClock.bootTimeNanos();
				raft.getServer().getConfig().forEachConnector(
						c -> ((Server.ConnectorEx)c).recordQuorumAck(5L, nowBoot));
				var readyTermField = Raft.class.getDeclaredField("leaderReadyTerm");
				readyTermField.setAccessible(true);
				readyTermField.setLong(raft, 3L); // 旧任期就绪号，本任期尚未 apply
				assertFalse(raft.isLeaderQuorumFresh(5L, java.util.concurrent.TimeUnit.SECONDS.toNanos(10)),
						"SetLeaderReadyEvent 未在本任期 apply 前，isLeaderQuorumFresh 必须返回 false");

				readyTermField.setLong(raft, 5L);
				assertFalse(raft.isLeaderQuorumFresh(5L, 0L), "maxAgeNanos <= 0 必须返回 false");
				long minElectionNanos = java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(
						(long)config.getLeaderHeartbeatTimer() + RaftConfig.ElectionTimeoutBase);
				long defaultLeaseNanos = raft.defaultQuorumLeaseMaxAgeNanos();
				assertTrue(defaultLeaseNanos > 0 && defaultLeaseNanos < minElectionNanos,
						"defaultQuorumLeaseMaxAgeNanos 必须严格小于最小选举静默窗口");
				assertTrue(raft.isLeaderQuorumFresh(5L, defaultLeaseNanos),
						"本任期 leaderReadyTerm 匹配且多数派 ACK 新鲜时应返回 true");
			} finally {
				raft.unlock();
			}
		} finally {
			raft.shutdown();
		}
	}
}
