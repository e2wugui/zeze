package Zeze.Raft;

import java.util.List;
import Zeze.Net.Connector;
import Zeze.Raft.RocksRaft.Rocks;

import static java.util.Objects.requireNonNull;

/** Only for fresh business fixtures. Leave voting, replication and all subsequent elections to Raft. */
public final class InitialElection {
	private InitialElection() {
	}

	public static void afterHandshake(List<Rocks> nodes) throws InterruptedException {
		afterRaftHandshake(nodes.stream().map(node -> requireNonNull(node.getRaft())).toList());
	}

	public static void afterRaftHandshake(List<Raft> group) throws InterruptedException {
		if (group.size() != 3 || group.stream().anyMatch(raft -> raft.getLogSequence().getTerm() != 0))
			return;
		long deadline = System.nanoTime() + 5_000_000_000L;
		for (var raft : group) {
			while (!raft.getServer().getConfig().forEachConnector2(Connector::isHandshakeDone)) {
				if (raft.getLogSequence().getTerm() != 0 || System.nanoTime() >= deadline)
					return; // 正常选举已开始或连接较慢，退回自然选举。
				Thread.sleep(20);
			}
		}
		// 只推进空库初始静默期。所有节点允许 PreVote，保留随机错峰和正常的定时器驱动。
		long now = System.currentTimeMillis();
		for (var raft : group) {
			raft.lock();
			try {
				var log = raft.getLogSequence();
				if (log.getTerm() != 0 || raft.getState() != Raft.RaftState.Follower)
					return;
				log.setLeaderActiveTime(now - raft.getRaftConfig().getLeaderHeartbeatTimer()
						- RaftConfig.ElectionTimeoutBase);
			} finally {
				raft.unlock();
			}
		}
	}
}
