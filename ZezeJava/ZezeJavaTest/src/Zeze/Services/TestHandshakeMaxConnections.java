package Zeze.Services;

import static java.util.Objects.requireNonNull;

import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.nio.file.Path;
import Zeze.Config;
import Zeze.Net.ServiceConf;
import Zeze.Net.TcpSocket;
import Zeze.Services.Handshake.Constant;
import Zeze.Util.Task;
import harness.Fast;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * FND-S3-2 回归：HandshakeServer/HandshakeBoth/TokenServer 覆写 OnSocketAccept 后，
 * Service.OnSocketAccept 默认实现里的 maxConnections 检查被丢掉，连接上限静默失效。
 * 修复后覆写点统一先调用 HandshakeBase.checkMaxConnections()，超限连接在 accept 时被关闭。
 * 自包含（临时目录+本机端口），标 @Fast。
 */
@Fast
@ResourceLock("token.rocksdb") // Token经全局System property定位DB目录，与同族测试并行互相覆盖路径
public class TestHandshakeMaxConnections {
	// ServiceConf 的 maxConnections 无公开 setter，测试用反射设置。
	private static void setMaxConnections(ServiceConf conf, int value) throws Exception {
		var field = ServiceConf.class.getDeclaredField("maxConnections");
		field.setAccessible(true);
		field.setInt(conf, value);
	}

	private static int allocPort() throws Exception {
		try (var ss = new ServerSocket(0)) {
			return ss.getLocalPort();
		}
	}

	// 断言连接被服务端关闭：EOF(-1) 或 connection reset；
	// 若连接未被关闭（修复缺失时），read 会阻塞到 SO_TIMEOUT 抛 SocketTimeoutException 使测试失败。
	// SO_TIMEOUT 窗口需容忍慢 accept（30s）：全套件并行跑时全局 Selectors 可能仍是默认单线程
	// （L5 增加并行测试后实测负载下 accept 处理可远超 5s，曾报 expected:<2> but was:<1>）。
	private static void assertClosedByServer(Socket so) throws Exception {
		so.setSoTimeout(30_000);
		try {
			Assertions.assertEquals(-1, so.getInputStream().read(), "connection should be closed by server");
		} catch (SocketException e) {
			// connection reset 也是被服务端关闭的正常表现
		}
	}

	private static void waitSocketCount(HandshakeBase server, int expected) throws InterruptedException {
		for (int i = 0; i < 150 && server.getSocketCount() != expected; ++i)
			Thread.sleep(200);
		Assertions.assertEquals(expected, server.getSocketCount());
	}

	private static void assertCapacity(HandshakeBase server, int port, int limit) throws Exception {
		var clients = new java.util.ArrayList<Socket>();
		try {
			for (int i = 1; i <= limit; i++) {
				clients.add(new Socket("127.0.0.1", port));
				waitSocketCount(server, i);
			}
			var existing = new java.util.ArrayList<Zeze.Net.AsyncSocket>();
			server.foreach(existing::add);
			Assertions.assertEquals(limit, existing.size());
			try (var rejected = new Socket("127.0.0.1", port)) {
				assertClosedByServer(rejected);
			}
			for (var accepted : existing)
				Assertions.assertFalse(accepted.isClosed(), "超额连接不得挤掉已有连接");
			clients.get(0).close();
			waitSocketCount(server, limit - 1);
			try (var replacement = new Socket("127.0.0.1", port)) {
				waitSocketCount(server, limit);
				var ports = new java.util.HashSet<Integer>();
				server.foreach(so -> ports.add(so.getRemoteInet().getPort()));
				Assertions.assertTrue(ports.contains(replacement.getLocalPort()));
			}
		} finally {
			for (var client : clients)
				client.close();
		}
	}

	private static int listenPort(HandshakeBase server) throws Exception {
		var listener = (TcpSocket)server.newServerSocket(new InetSocketAddress("127.0.0.1", 0), null);
		var local = listener.getLocalInet();
		Assertions.assertNotNull(local);
		return local.getPort();
	}

	@Test
	public void testHandshakeServerEnforcesMaxConnections() throws Exception {
		Task.tryInitThreadPool();
		var conf = new Config();
		var sconf = new ServiceConf();
		sconf.getHandshakeOptions().setEncryptType(Constant.eEncryptTypeDisable);
		setMaxConnections(sconf, 2);
		conf.getServiceConfMap().put("TestHsMaxConnServer", sconf);

		var server = new HandshakeServer("TestHsMaxConnServer", conf);
		try {
			assertCapacity(server, listenPort(server), 2);
		} finally {
			server.stop();
		}
	}

	@Test
	public void testHandshakeBothEnforcesMaxConnections() throws Exception {
		Task.tryInitThreadPool();
		var conf = new Config();
		var sconf = new ServiceConf();
		sconf.getHandshakeOptions().setEncryptType(Constant.eEncryptTypeDisable);
		setMaxConnections(sconf, 1);
		conf.getServiceConfMap().put("TestHsMaxConnBoth", sconf);

		var server = new HandshakeBoth("TestHsMaxConnBoth", conf);
		try {
			assertCapacity(server, listenPort(server), 1);
		} finally {
			server.stop();
		}
	}

	@Test
	public void testTokenServerEnforcesMaxConnections(@TempDir Path tempDir) throws Exception {
		Task.tryInitThreadPool();
		// Token 的 RocksDB 目录重定向到临时目录（参考 TestTokenKeepAlive）。
		var previous = System.getProperty("token.rocksdb");
		var conf = new Config();
		var sconf = new ServiceConf();
		setMaxConnections(sconf, 1);
		conf.getServiceConfMap().put("TokenServer", sconf);

		var port = allocPort();
		System.setProperty("token.rocksdb", tempDir.resolve("token_db").toString());
		try {
			var tokenServer = new Token().start(conf, null, port);
			try {
				assertCapacity(requireNonNull(tokenServer.getService()), port, 1);
			} finally {
				tokenServer.stop();
				tokenServer.closeDb();
			}
		} finally {
			if (previous == null)
				System.clearProperty("token.rocksdb");
			else
				System.setProperty("token.rocksdb", previous);
		}
	}
}
