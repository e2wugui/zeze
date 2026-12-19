package Zeze.Net;

import harness.Fast;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.util.concurrent.atomic.AtomicInteger;
import Zeze.Net.AsyncSocket;
import Zeze.Net.Connector;
import Zeze.Net.Service;
import Zeze.Netty.FixtureNetty;
import Zeze.Netty.HttpServer;
import Zeze.Netty.HttpWebSocketHandle;
import Zeze.Transaction.DispatchMode;
import Zeze.Transaction.TransactionLevel;
import Zeze.Util.Task;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

@Fast
public class TestWebsocketClient {
	private static final long TIMEOUT_MS = 10_000;

	public static final class TestWsService extends Service {
		final java.util.concurrent.LinkedBlockingQueue<AsyncSocket> closed = new java.util.concurrent.LinkedBlockingQueue<>();
		public final AtomicInteger closeCount = new AtomicInteger();

		public TestWsService() {
			super("test.ws.client.service");
		}

		@Override
		public void OnSocketClose(AsyncSocket so, @Nullable Throwable e) throws Exception {
			closeCount.incrementAndGet();
			closed.add(so);
			super.OnSocketClose(so, e);
		}
	}

	// N-1缺陷①: 握手失败(HTTP 拒绝)时buildAsync的future被丢弃,close()永不被调用,
	// Connector.socket永远非null导致TryReconnect直接return,重连循环永远不启动。
	// 修复后: 每次握手失败都走close() -> OnSocketClose,重连按1s/2s退避持续推进。
	@Test
	public void testHandshakeFailureReconnect() throws Exception {
		Task.tryInitThreadPool();
		var service = new TestWsService();
		try (var endpoint = new java.net.ServerSocket(0, 2, java.net.InetAddress.getByName("127.0.0.1"))) {
			endpoint.setSoTimeout((int)TIMEOUT_MS);
			var connector = new Connector(true, "ws://127.0.0.1:" + endpoint.getLocalPort() + "/reject");
			connector.SetService(service);
			try {
				connector.start();
				AsyncSocket previous = null;
				for (int attempt = 0; attempt < 2; ++attempt) {
					try (var request = endpoint.accept()) {
						request.setSoTimeout((int)TIMEOUT_MS);
						var headers = new java.io.BufferedReader(new java.io.InputStreamReader(
								request.getInputStream(), java.nio.charset.StandardCharsets.US_ASCII));
						Assertions.assertEquals("GET /reject HTTP/1.1", headers.readLine());
						boolean upgrade = false;
						for (String line; !(line = java.util.Objects.requireNonNull(headers.readLine())).isEmpty(); )
							upgrade |= line.equalsIgnoreCase("Upgrade: websocket");
						Assertions.assertTrue(upgrade, "expected WebSocket upgrade");
						request.getOutputStream().write(("HTTP/1.1 403 Forbidden\r\n"
								+ "Connection: close\r\nContent-Length: 0\r\n\r\n")
								.getBytes(java.nio.charset.StandardCharsets.US_ASCII));
					}
					var closed = service.closed.poll(TIMEOUT_MS, java.util.concurrent.TimeUnit.MILLISECONDS);
					Assertions.assertNotNull(closed);
					Assertions.assertNotSame(previous, closed);
					previous = closed;
				}
			} finally {
				connector.stop();
			}
		} finally {
			service.stop();
		}
	}

	// N-1缺陷②: close()只通知Service不通知Connector(对照TcpSocket两者都通知),
	// 即使握手成功后断线,Connector.OnSocketClose不被调用,futureSocket永不刷新,断线后永不重连。
	// 修复后: close()通知Connector -> stop+TryReconnect -> 1s后重连成功,新socket握手完成。
	@Test
	public void testDisconnectReconnect() throws Exception {
		Task.tryInitThreadPool();
		var netty = new FixtureNetty();
		var server = new HttpServer();
		try {
			server.addHandler("/ws", TransactionLevel.None, DispatchMode.Direct,
					new HttpWebSocketHandle() {
					});
			var port = ((InetSocketAddress)server.start(netty, 0).sync().channel().localAddress()).getPort();

			var service = new TestWsService();
			var connector = new Connector(true, "ws://127.0.0.1:" + port + "/ws");
			connector.SetService(service);
			try {
				connector.start();
				var so = connector.WaitReady(); // 连接并握手成功
				Assertions.assertNotNull(so);
				so.close(new IOException("test disconnect")); // 模拟断线
				long deadline = System.currentTimeMillis() + TIMEOUT_MS;
				AsyncSocket reconnected = null;
				while (System.currentTimeMillis() < deadline) {
					var so2 = connector.TryGetReadySocket();
					if (so2 != null && so2 != so) {
						reconnected = so2;
						break;
					}
					//noinspection BusyWait
					Thread.sleep(10);
				}
				Assertions.assertNotNull(reconnected, "no reconnect after disconnect");
			} finally {
				connector.stop();
				service.stop();
			}
		} finally {
			server.close();
			netty.close();
		}
	}

	// N-1缺陷③(FND4-35): onOpen从不回调Connector.OnSocketConnected, isConnected恒false,
	// 重连退避(reConnectDelay*2封顶)永不回落——连接曾长时间健康,故障恢复后每次重连仍慢8秒,
	// 与TCP连接器行为不一致。修复后: 握手成功即isConnected()=true(对齐TcpSocket.doConnectSuccess)。
	@Test
	public void testConnectedHookState() throws Exception {
		Task.tryInitThreadPool();
		var netty = new FixtureNetty();
		var server = new HttpServer();
		try {
			server.addHandler("/ws", TransactionLevel.None, DispatchMode.Direct,
					new HttpWebSocketHandle() {
					});
			var port = ((InetSocketAddress)server.start(netty, 0).sync().channel().localAddress()).getPort();

			var service = new TestWsService();
			var connector = new Connector(true, "ws://127.0.0.1:" + port + "/ws");
			connector.SetService(service);
			try {
				connector.start();
				var so = connector.WaitReady(); // 连接并握手成功
				Assertions.assertNotNull(so);
				Assertions.assertTrue(connector.isConnected(),
						"握手完成后Connector.isConnected必须为true（onOpen需回调OnSocketConnected）");
			} finally {
				connector.stop();
				service.stop();
			}
		} finally {
			server.close();
			netty.close();
		}
	}
}
