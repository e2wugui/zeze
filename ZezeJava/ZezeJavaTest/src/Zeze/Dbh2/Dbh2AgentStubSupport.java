package Zeze.Dbh2;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicLong;
import Zeze.Util.AutoKey;
import Zeze.Util.IAutoKeyAgent;

/** Dbh2 测试共用的发号代理和远程提交配置。 */
final class Dbh2AgentStubSupport {
	private Dbh2AgentStubSupport() {
	}

	static final class NullServiceAgent implements IAutoKeyAgent {
		@Override
		public void allocate(AutoKey autoKey, int pool) {
			throw new UnsupportedOperationException();
		}
	}

	static IAutoKeyAgent sequencedAgent() {
		var next = new AtomicLong(1);
		return (key, pool) -> key.setCurrentAndCount(next.getAndAdd(pool), pool);
	}

	/**
	 * 远程提交模式（Dbh2LocalCommit=false + CommitServerAddress直连）的最小配置文件。
	 * 该模式下Dbh2AgentManager构造不创建本地Commit/CommitRocks（省去CommitRocksHome系统属性
	 * 与磁盘副作用，@Fast车道无全局状态竞争）；本组测试不触碰提交路径，地址用不可达值即可。
	 */
	static Path writeRemoteCommitConfig(Path tempDir) throws Exception {
		var xml = tempDir.resolve("remote-commit.xml");
		Files.writeString(xml, """
				<?xml version="1.0" encoding="utf-8"?>
				<zeze Dbh2LocalCommit="false">
					<CustomizeConf Name="Dbh2Config" CommitServerAddress="127.0.0.1:1"/>
				</zeze>
				""");
		return xml;
	}
}
