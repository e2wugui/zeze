package Zeze.Raft;

import static java.util.Objects.requireNonNull;

import java.util.ArrayList;
import java.util.List;
import Zeze.Raft.RocksRaft.Rocks;
import org.junit.jupiter.api.Assertions;

/** 在原任期内阻塞复制。恢复时从当前时间重新计算选举超时，避免积压的定时器抢先发起选举。 */
public final class PausedFollowers implements AutoCloseable {
	private final ArrayList<Raft> followers = new ArrayList<>();

	public PausedFollowers(List<Rocks> nodes, Rocks leader) {
		try {
			for (var node : nodes) {
				if (node != leader) {
					var raft = requireNonNull(node.getRaft());
					raft.lock();
					followers.add(raft);
					Assertions.assertEquals(Raft.RaftState.Follower, raft.getState());
				}
			}
		} catch (Throwable e) {
			close();
			throw e;
		}
	}

	@Override
	public void close() {
		for (var raft : followers.reversed()) {
			try {
				raft.getLogSequence().setLeaderActiveTime(Zeze.Util.BootClock.bootTimeMillis());
			} finally {
				raft.unlock();
			}
		}
		followers.clear();
	}
}
