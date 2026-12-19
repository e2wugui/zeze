package Zeze.Raft;

import static java.util.Objects.requireNonNull;

import java.util.IdentityHashMap;
import Zeze.Raft.RocksRaft.Rocks;

/** 空闲集群没有后续写入携带 leaderCommit。仅在等待业务状态收敛时，由等待线程主动发送真实心跳。 */
public final class CommitNotice {
	private final IdentityHashMap<Server.ConnectorEx, Long> sent = new IdentityHashMap<>();

	public void send(Rocks node) {
		var raft = requireNonNull(node.getRaft());
		if (!raft.isReadyLeader() || !raft.tryLock())
			return;
		try {
			if (!raft.isReadyLeader() || raft.isShutdown)
				return;
			var log = raft.getLogSequence();
			long index = log.getCommitIndex();
			raft.getServer().getConfig().forEachConnector(c -> {
				var peer = (Server.ConnectorEx)c;
				// 多数派确认时，另一个副本可能仍有在途复制。sendHeartbeatTo 此时会直接返回，
				// 不能把它也算作已通知。每条连接每个新水位至多一次，其余重试由 Raft 负责。
				if (index <= sent.getOrDefault(peer, -1L) || peer.getPending() != null || !peer.isHandshakeDone()
						|| log.getSendSnapshotting().contains(peer.getName()))
					return;
				sent.put(peer, index);
				log.sendHeartbeatTo(peer);
			});
		} finally {
			raft.unlock();
		}
	}
}
