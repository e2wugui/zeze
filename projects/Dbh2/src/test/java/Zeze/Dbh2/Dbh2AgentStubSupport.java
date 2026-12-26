package Zeze.Dbh2;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicLong;
import Zeze.Config;
import Zeze.Dbh2.Master.Master;
import Zeze.Net.Service;
import Zeze.Net.TcpSocket;
import static java.util.Objects.requireNonNull;

/** Dbh2 测试共用的发号代理和远程提交配置。 */
final class Dbh2AgentStubSupport {
	private Dbh2AgentStubSupport() {
	}

	static class SequencedManager extends Dbh2AgentManager {
		private final AtomicLong next = new AtomicLong(1);

		SequencedManager(Config config, int serverId) throws Exception {
			super(config, serverId, true);
		}

		@Override
		long nextTransactionId(String masterName) {
			return next.getAndIncrement();
		}
	}

	static final class LocalMaster implements AutoCloseable {
		private final Master master;
		private final Service service = new Service("Dbh2Test.Master");
		final String name;

		LocalMaster(Path home) throws Exception {
			master = new Master(home.toString(), new Config());
			try {
				master.RegisterProtocols(service);
				service.start();
				var listener = (TcpSocket)service.newServerSocket("127.0.0.1", 0, null);
				name = "127.0.0.1_" + requireNonNull(listener.getLocalInet()).getPort();
			} catch (Throwable e) {
				close();
				throw e;
			}
		}

		@Override
		public void close() throws Exception {
			try {
				service.stop();
			} finally {
				master.close();
			}
		}
	}

	/**
	 * 远程提交模式（Dbh2Config.LocalCommit=false + CommitServerAddress直连）的最小配置文件。
	 * 该模式下Dbh2AgentManager构造不创建本地Commit/CommitRocks（省去CommitRocksHome系统属性
	 * 与磁盘副作用，@Fast车道无全局状态竞争）；本组测试不触碰提交路径，地址用不可达值即可。
	 */
	static Path writeRemoteCommitConfig(Path tempDir) throws Exception {
		var xml = tempDir.resolve("remote-commit.xml");
		Files.writeString(xml, """
				<?xml version="1.0" encoding="utf-8"?>
				<zeze>
					<CustomizeConf Name="Dbh2Config" LocalCommit="false" CommitServerAddress="127.0.0.1:1"/>
				</zeze>
				""");
		return xml;
	}
}
