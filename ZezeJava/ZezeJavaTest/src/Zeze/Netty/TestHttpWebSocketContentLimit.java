package Zeze.Netty;

import static java.util.Objects.requireNonNull;

import org.jspecify.annotations.Nullable;

import harness.Fast;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import Zeze.Netty.HttpExchange;
import Zeze.Netty.HttpServer;
import Zeze.Netty.HttpWebSocketHandle;
import Zeze.Netty.Netty;
import Zeze.Transaction.DispatchMode;
import Zeze.Transaction.TransactionLevel;
import Zeze.Util.Task;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * FND-N2-4回归:WebSocket分片消息(首帧isFinal=false+无限Continuation帧)默认在HttpExchange.content
 * 无上限累积,MaxContentLength只作为单帧上限(maxFramePayloadLength),单条连接即可耗尽堆内存。
 * 修复后分片消息的累积总量同样以MaxContentLength为上限,超限回CloseWebSocketFrame(1009)并关闭连接。
 */
@Fast
public class TestHttpWebSocketContentLimit {
	private static final int MaxFrame = 2048;
	private static @Nullable Netty netty;
	private static @Nullable HttpServer server;
	private static int port;
	private static final java.util.concurrent.atomic.AtomicLong rawBytes = new java.util.concurrent.atomic.AtomicLong();

	@BeforeAll
	public static void setUp() throws Exception {
		Task.tryInitThreadPool();
		netty = new FixtureNetty();
		server = new HttpServer(); // 无zeze, noProcedure, Direct派发inline执行
		// maxFrameLength=2048:既是单帧上限(maxFramePayloadLength)也是分片消息累积上限(修复后)
		server.addHandler("/ws", MaxFrame, TransactionLevel.None, DispatchMode.Direct, new HttpWebSocketHandle() {
			@Override
			public void onText(HttpExchange x, String text) {
				x.sendWebSocket(text); // 回显完整消息
			}
		});
		// NY1-F6：自定义onContent（不经HttpExchange.content累积）的分片消息同样受总量上限——
		// 修复前checkWebSocketContentSize读content恒空（帧经fireWebSocket提前return，
		// addContent不可达），对自定义处理的分片是死检查，单连接可无上限累积。
		server.addHandler("/ws-raw", MaxFrame, TransactionLevel.None, DispatchMode.Direct, new HttpWebSocketHandle() {

			@Override
			public void onContent(HttpExchange x, io.netty.buffer.ByteBuf content,
								  boolean isText, boolean isFinal) {
				rawBytes.addAndGet(content.readableBytes()); // 自行消化分片，不写入exchange.content
			}
		});
		var channel = server.start(netty, 0).sync().channel();
		port = ((InetSocketAddress)channel.localAddress()).getPort();
	}

	@AfterAll
	public static void tearDown() {
		requireNonNull(server).close();
		requireNonNull(netty).close();
	}

	private static String repeat(char c, int n) {
		return String.valueOf(c).repeat(n);
	}

	private static final class Listener implements WebSocket.Listener {
		final StringBuilder text = new StringBuilder();
		final CountDownLatch done = new CountDownLatch(1);
		final java.util.concurrent.CompletableFuture<Integer> closed = new java.util.concurrent.CompletableFuture<>();

		@Override
		public @Nullable CompletionStage<?> onText(WebSocket ws, CharSequence data, boolean last) {
			text.append(data);
			if (last)
				done.countDown();
			ws.request(1);
			return null;
		}

		@Override
		public @Nullable CompletionStage<?> onClose(WebSocket ws, int statusCode, String reason) {
			closed.complete(statusCode);
			return null;
		}

		@Override
		public void onError(WebSocket ws, Throwable ex) {
			closed.completeExceptionally(ex);
		}
	}

	// 正常路径:分片消息总量在上限内,完整回显
	@Test
	public void testFragmentedWithinLimit() throws Exception {
		var listener = new Listener();
		var ws = HttpClient.newHttpClient().newWebSocketBuilder().buildAsync(
				URI.create("ws://127.0.0.1:" + port + "/ws"), listener).get(10, TimeUnit.SECONDS);
		try {
			var part = repeat('a', 1000);
			ws.sendText(part, false).get(10, TimeUnit.SECONDS);
			ws.sendText(part, false).get(10, TimeUnit.SECONDS);
			ws.sendText("end", true).get(10, TimeUnit.SECONDS); // 总量2003 <= 2048
			Assertions.assertTrue(listener.done.await(10, TimeUnit.SECONDS), "echo not received");
			Assertions.assertEquals(part + part + "end", listener.text.toString());
			ws.sendClose(WebSocket.NORMAL_CLOSURE, "").get(10, TimeUnit.SECONDS);
		} finally {
			abort(ws);
		}
	}

	// 超限路径:分片累积总量超过MaxContentLength,服务器必须回1009关闭连接而不是无限累积
	@Test
	public void testFragmentedOverLimit() throws Exception {
		var listener = new Listener();
		var ws = HttpClient.newHttpClient().newWebSocketBuilder().buildAsync(
				URI.create("ws://127.0.0.1:" + port + "/ws"), listener).get(10, TimeUnit.SECONDS);
		try {
			var part = repeat('b', 1000);
			ws.sendText(part, false).get(10, TimeUnit.SECONDS);
			ws.sendText(part, false).get(10, TimeUnit.SECONDS); // 2000
			ws.sendText(part, true).get(10, TimeUnit.SECONDS);
			Assertions.assertEquals(1009, listener.closed.get(10, TimeUnit.SECONDS));
			Assertions.assertTrue(listener.text.isEmpty(), "oversized message was echoed");
		} finally {
			abort(ws);
		}
	}

	// NY1-F6：自定义onContent（不写入exchange.content）的分片消息同样受总量上限。
	// 修复前checkWebSocketContentSize读的content恒空（ws帧不经addContent路径），
	// 对此类handler的分片累积是死检查——超限后连接必须被1009关闭。
	@Test
	public void testFragmentedOverLimitWithCustomOnContent() throws Exception {
		var listener = new Listener();
		var ws = HttpClient.newHttpClient().newWebSocketBuilder().buildAsync(
				URI.create("ws://127.0.0.1:" + port + "/ws-raw"), listener).get(10, TimeUnit.SECONDS);
		try {
			long before = rawBytes.get();
			var part = repeat('c', 1000);
			ws.sendText(part, false).get(10, TimeUnit.SECONDS);
			ws.sendText(part, false).get(10, TimeUnit.SECONDS);
			ws.sendText(part, false).get(10, TimeUnit.SECONDS);
			Assertions.assertEquals(1009, listener.closed.get(10, TimeUnit.SECONDS));
			Assertions.assertEquals(2000, rawBytes.get() - before, "over-limit fragment reached the handler");
		} finally {
			abort(ws);
		}
	}

	private static void abort(WebSocket ws) {
		try {
			ws.abort();
		} catch (Throwable ignored) {
		}
	}
}
