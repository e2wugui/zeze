package harness;

import Zeze.Raft.RaftConfig;

/** 无网络的 Raft 测试按 serverId 构造三个节点，端口从 30000 + serverId 开始。 */
public final class RaftTestConfig {
	private RaftTestConfig() {
	}

	public static String raftName(int serverId) {
		return "127.0.0.1:" + (30000 + serverId);
	}

	/** 显式DbHome的3节点配置（Name与端口由serverId派生，见{@link #raftName(int)}）。 */
	public static RaftConfig newRaftConfig(int serverId, String dbHome) {
		var name = raftName(serverId);
		var port = 30000 + serverId;
		return RaftConfig.loadFromString("""
				<?xml version="1.0" encoding="utf-8"?>
				<raft Name="%s" DbHome="%s">
					<node Host="127.0.0.1" Port="%d"/>
					<node Host="127.0.0.1" Port="%d"/>
					<node Host="127.0.0.1" Port="%d"/>
				</raft>
				""".formatted(name, dbHome, port, port + 1, port + 2));
	}
}
