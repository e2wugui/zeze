package Zeze.Services;

import static java.util.Objects.requireNonNull;

import java.util.List;
import java.util.concurrent.TimeUnit;
import Zeze.Raft.Raft;
import Zeze.Raft.RocksRaft.Rocks;

final class RaftClusterWait {
	private RaftClusterWait() {
	}

	// SM 业务事务已由 dispatchRaftRequest 移出 IO 线程。三节点和客户端共用四个
	// Selector，避免每个独立 JVM 都按整机 CPU 数扩容。故障测试仍允许多个 IO 循环并发。
	static void prepareSmSelectors() {
		var selectors = Zeze.Net.Selectors.getInstance();
		int missing = Math.min(4, Runtime.getRuntime().availableProcessors()) - selectors.getCount();
		if (missing > 0)
			selectors.add(missing);
	}

	// A quiet cluster can stall before the ready entry is replicated. In that case
	// preserve the original five-second election window and the caller's write probe.
	static int awaitLeader(List<Rocks> nodes) throws InterruptedException {
		Zeze.Raft.InitialElection.afterHandshake(nodes);
		long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(90);
		long since = 0;
		int previous = -1;
		var progress = new CommitNotice();
		while (System.nanoTime() < deadline) {
			int leader = -1;
			for (int i = 0; i < nodes.size(); i++) {
				if (nodes.get(i).isLeader()) {
					if (leader >= 0) {
						leader = -1;
						break;
					}
					leader = i;
				}
			}
			if (leader != previous) {
				previous = leader;
				since = System.nanoTime();
			}
			if (leader >= 0)
				progress.send(nodes.get(leader));
			if (leader >= 0 && (converged(nodes, leader) || System.nanoTime() - since >= TimeUnit.SECONDS.toNanos(5)))
				return leader;
			Thread.sleep(100);
		}
		throw new AssertionError("No stable Raft leader within 90s");
	}

	// 空闲集群没有后续写入携带 leaderCommit。每个新水位只主动发送一次真实心跳，
	// 在途复制、失联等仍由生产心跳重试。只用于等待状态同步，不介入故障窗口。
	static final class CommitNotice {
		private long sent = -1;

		void send(Rocks node) {
			var raft = requireNonNull(node.getRaft());
			if (!raft.isReadyLeader() || !raft.tryLock())
				return;
			try {
				var log = raft.getLogSequence();
				if (!raft.isReadyLeader() || raft.isShutdown || log.getCommitIndex() <= sent)
					return;
				sent = log.getCommitIndex();
				raft.getServer().getConfig().forEachConnector(c ->
						log.sendHeartbeatTo((Zeze.Raft.Server.ConnectorEx)c));
			} finally {
				raft.unlock();
			}
		}
	}

	// Sample one node at a time. Never hold a Raft lock while waiting for another node.
	private static boolean converged(List<Rocks> nodes, int index) {
		var leader = requireNonNull(nodes.get(index).getRaft());
		if (!leader.tryLock())
			return false;
		long term;
		long last;
		try {
			if (leader.isShutdown || !leader.isReadyLeader())
				return false;
			var log = leader.getLogSequence();
			term = log.getTerm();
			last = log.getLastIndex();
			if (log.getLastApplied() != last)
				return false;
		} finally {
			leader.unlock();
		}
		for (var node : nodes) {
			var follower = requireNonNull(node.getRaft());
			if (follower == leader)
				continue;
			if (!follower.tryLock())
				return false;
			try {
				var log = follower.getLogSequence();
				if (follower.isShutdown || follower.getState() != Raft.RaftState.Follower
						|| !leader.getName().equals(follower.getLeaderId()) || log.getTerm() != term
						|| log.getLastIndex() != last || log.getLastApplied() != last)
					return false;
			} finally {
				follower.unlock();
			}
		}
		return leader.isLeader() && leader.getLogSequence().getTerm() == term;
	}
}
