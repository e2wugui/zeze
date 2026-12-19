package Zeze.Services;

import static java.util.Objects.requireNonNull;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.atomic.AtomicLong;
import Zeze.Builtin.ServiceManagerWithRaft.Edit;
import Zeze.Builtin.ServiceManagerWithRaft.KeepAlive;
import Zeze.Builtin.ServiceManagerWithRaft.Login;
import Zeze.Builtin.ServiceManagerWithRaft.Subscribe;
import Zeze.Builtin.ServiceManagerWithRaft.UnSubscribe;
import Zeze.Config;
import Zeze.Net.AsyncSocket;
import Zeze.Net.Connector;
import Zeze.Raft.LeaderIs;
import Zeze.Raft.LogSequence;
import Zeze.Raft.RaftConfig;
import Zeze.Raft.RaftRpc;
import Zeze.Raft.RocksRaft.Rocks;
import Zeze.Services.ServiceManager.BServiceInfo;
import Zeze.Services.ServiceManager.BSubscribeInfo;
import Zeze.Transaction.DispatchMode;
import Zeze.Transaction.TransactionLevel;
import Zeze.Util.Task;
import org.junit.jupiter.api.Assertions;
import org.jspecify.annotations.Nullable;

/** 每个测试方法由 @ForkedJvm 隔离进程和数据库。同类方法串行，不同类使用独立端口段。 */
final class SmRaftTestCluster implements AutoCloseable {
	// 32400–32499，避开 DualStackPortAllocator 的 32200–32399 和系统临时端口。
	enum PortRange {
		OWNERSHIP, UNSUBSCRIBE, PENDING_LOG, LOAD_ACK, PENDING_KEEP_ALIVE;

		int[] freePorts() throws java.io.IOException {
			int first = 32400 + ordinal() * 20;
			var result = new int[3];
			int count = 0;
			for (int port = first; port < first + 20; port++) {
				try (var socket = new java.net.ServerSocket()) {
					socket.setReuseAddress(true);
					socket.bind(new java.net.InetSocketAddress("127.0.0.1", port));
					result[count++] = port;
					if (count == result.length)
						return result;
				} catch (java.net.BindException ignored) {
					// 外部占用或上轮节点尚在关闭，跳过该端口。
				}
			}
			throw new java.net.BindException("SM Raft " + this + " 可用端口不足: " + first + "-" + (first + 19));
		}
	}

	private final int[] ports;
	private static final AtomicLong REQUEST_IDS = new AtomicLong();
	private final ArrayList<ServiceManagerWithRaft> servers = new ArrayList<>();
	private final ArrayList<Rocks> rocks = new ArrayList<>();
	private final ArrayList<Peer> peers = new ArrayList<>();
	final Path directory;
	final Path configFile;

	SmRaftTestCluster(PortRange range) throws Exception {
		ports = range.freePorts();
		Task.tryInitThreadPool();
		directory = Files.createTempDirectory("sm-session-cluster-");
		configFile = directory.resolve("raft.xml");
		var xml = new StringBuilder("<raft Name=\"sm_session_cluster\">");
		for (int port : ports)
			xml.append("<node Host=\"127.0.0.1\" Port=\"").append(port).append("\"/>");
		xml.append("</raft>");
		Files.writeString(configFile, xml);
		try {
			var field = ServiceManagerWithRaft.class.getDeclaredField("rocks");
			field.setAccessible(true);
			for (int port : ports) {
				var conf = RaftConfig.loadFromString(xml.toString());
				conf.setDbHome(directory.resolve("node-" + port).toString());
				var server = new ServiceManagerWithRaft(
						"127.0.0.1:" + port, conf, new Config());
				servers.add(server);
				rocks.add((Rocks)field.get(server));
			}
			long deadline = System.nanoTime() + 90_000_000_000L;
			while (true) {
				for (var node : rocks)
					if (requireNonNull(node.getRaft()).isReadyLeader())
						return;
				Assertions.assertTrue(System.nanoTime() < deadline, "Raft leader must become ready");
				Thread.sleep(50);
			}
		} catch (Throwable e) {
			close();
			throw e;
		}
	}

	int leaderPort() {
		for (int i = 0; i < rocks.size(); ++i)
			if (requireNonNull(rocks.get(i).getRaft()).isReadyLeader())
				return ports[i];
		throw new IllegalStateException("no ready leader");
	}

	ServiceManagerWithRaft leaderServer() {
		var port = leaderPort();
		for (int i = 0; i < ports.length; ++i)
			if (ports[i] == port)
				return servers.get(i);
		throw new IllegalStateException("no ready leader");
	}

	List<Rocks> nodes() {
		return List.copyOf(rocks);
	}

	Peer login(String sessionName) throws Exception {
		var peer = new Peer("SM.Session.Peer." + peers.size());
		peers.add(peer);
		// WaitReady()固定5s超时：满负载下连接建立可能超时（soak-20261022两批3中），
		// 有界重试：失败连接remove+stop后按当前leader重建（CommitThenResponse.Peer.connect同款）。
		for (int attempt = 1; ; ++attempt) {
			var connector = new Connector("127.0.0.1", leaderPort(), false);
			peer.getConfig().addConnector(connector);
			peer.start();
			try {
				peer.socket = connector.WaitReady();
				break;
			} catch (Exception e) { // 超时经Task.forceThrow sneaky-throw受检TimeoutException，编译期不可见
				if (!(e instanceof java.util.concurrent.TimeoutException) || attempt >= 6)
					throw e;
				peer.getConfig().removeConnector(connector);
				connector.stop();
				//noinspection BusyWait
				Thread.sleep(200);
			}
		}
		var login = new Login();
		login.Argument.setSessionName(sessionName);
		Assertions.assertEquals(0, peer.call(login));
		return peer;
	}

	@Override
	public void close() throws Exception {
		try {
			for (var peer : peers)
				peer.stop();
			// 先停止所有 Raft 网络，再逆序释放库，避免拆一节点时其余节点重新选举。
			for (var node : rocks)
				requireNonNull(node.getRaft()).getServer().stop();
			for (var server : servers)
				server.close();
		} finally {
			LogSequence.deleteDirectory(directory.toFile());
		}
	}

	static final class Peer extends HandshakeClient {
		@Nullable AsyncSocket socket;
		volatile boolean answerKeepAlive = true;
		volatile long keepAliveResultCode;
		final CountDownLatch answered = new CountDownLatch(1);
		final CountDownLatch failed = new CountDownLatch(1);
		final CountDownLatch ignored = new CountDownLatch(1);
		final LinkedBlockingQueue<BServiceInfo> additions = new LinkedBlockingQueue<>();

		Peer(String name) {
			super(name, new Config());
			AddFactoryHandle(LeaderIs.TypeId_, new ProtocolFactoryHandle<>(
					LeaderIs::new, p -> 0, TransactionLevel.None, DispatchMode.Direct));
			AddFactoryHandle(Login.TypeId_, new ProtocolFactoryHandle<>(
					Login::new, null, TransactionLevel.None, DispatchMode.Direct));
			AddFactoryHandle(KeepAlive.TypeId_, new ProtocolFactoryHandle<>(
					KeepAlive::new, p -> {
						var answer = answerKeepAlive;
						var code = keepAliveResultCode;
						if (!answer)
							ignored.countDown();
						else if (p.trySendResultCode(code))
							(code == 0 ? answered : failed).countDown();
						return 0;
					}, TransactionLevel.None, DispatchMode.Direct));
			AddFactoryHandle(Edit.TypeId_, new ProtocolFactoryHandle<>(
					Edit::new, p -> {
						additions.addAll(p.Argument.getAdd());
						p.SendResult();
						return 0;
					}, TransactionLevel.None, DispatchMode.Direct));
			AddFactoryHandle(Subscribe.TypeId_, new ProtocolFactoryHandle<>(
					Subscribe::new, null, TransactionLevel.None, DispatchMode.Direct));
			AddFactoryHandle(UnSubscribe.TypeId_, new ProtocolFactoryHandle<>(
					UnSubscribe::new, null, TransactionLevel.None, DispatchMode.Direct));
		}

		long call(RaftRpc<?, ?> request) throws Exception {
			request.getUnique().setRequestId(REQUEST_IDS.incrementAndGet());
			request.setCreateTime(System.currentTimeMillis());
			Assertions.assertTrue(request.SendForWait(requireNonNull(socket), 15_000).await(15_000), "RPC response");
			Assertions.assertFalse(request.isTimeout(), "RPC timeout");
			return request.getResultCode();
		}

		Subscribe subscribe(String serviceName) throws Exception {
			var request = new Subscribe();
			request.Argument.subs.add(new BSubscribeInfo(serviceName, 0));
			Assertions.assertEquals(0, call(request));
			return request;
		}
	}
}
