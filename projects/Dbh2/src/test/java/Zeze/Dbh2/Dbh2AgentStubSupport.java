package Zeze.Dbh2;

import static java.util.Objects.requireNonNull;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import Zeze.Config;
import Zeze.Dbh2.Master.Master;
import Zeze.Net.Service;
import Zeze.Net.TcpSocket;

/** Dbh2 测试共用的发号协调器宿主与远程提交配置。 */
final class Dbh2AgentStubSupport {
	private Dbh2AgentStubSupport() {
	}

	static void awaitRedo(CommitRocks rocks) throws Exception {
		for (var task : rocks.redoTimer())
			task.get(10, TimeUnit.SECONDS);
	}

	static class SequencedCoordinatorHost implements CommitRocks.CoordinatorHost, AutoCloseable {
		private final Dbh2Config dbh2Config = new Dbh2Config();
		private final BucketClientPool pool;
		private final AtomicLong next = new AtomicLong(1);

		SequencedCoordinatorHost(Config config) {
			config.parseCustomize(dbh2Config);
			this.pool = new BucketClientPool(dbh2Config, 30 * 60_000L);
		}

		SequencedCoordinatorHost() {
			this(new Config());
		}

		@Override
		public Dbh2Config getDbh2Config() {
			return dbh2Config;
		}

		@Override
		public long nextTransactionId(String masterName) {
			return next.getAndIncrement();
		}

		@Override
		public Dbh2Agent openBucket(String raftConfig) {
			return pool.openBucket(raftConfig);
		}

		public void stop() throws Exception {
			pool.stop();
		}

		@Override
		public void close() throws Exception {
			stop();
		}
	}

	static final class LocalMaster implements AutoCloseable {
		final Master master;
		private final Service service;
		final String name;

		LocalMaster(Path home) throws Exception {
			master = new Master(home.toString(), new Config());
			service = new Service("Dbh2Test.Master") {
				@Override
				public void OnSocketClose(Zeze.Net.AsyncSocket so, @org.jspecify.annotations.Nullable Throwable e) throws Exception {
					super.OnSocketClose(so, e);
					master.onSocketClose(so);
				}
			};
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

	/** 最小远程提交配置文件（测试不触碰提交路径时，地址用不可达端口即可）。 */
	static Path writeRemoteCommitConfig(Path tempDir) throws Exception {
		return writeRemoteCommitConfig(tempDir, "127.0.0.1:1");
	}

	static Path writeRemoteCommitConfig(Path tempDir, String commitServerAddress) throws Exception {
		var xml = tempDir.resolve("remote-commit.xml");
		Files.writeString(xml, """
				<?xml version="1.0" encoding="utf-8"?>
				<zeze>
					<CustomizeConf Name="Dbh2Config" CommitServerAddress="%s"/>
				</zeze>
				""".formatted(commitServerAddress));
		return xml;
	}
}
