package Zeze.Netty;

import java.io.IOException;
import java.nio.channels.ClosedChannelException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import Zeze.Transaction.DispatchMode;
import Zeze.Transaction.TransactionLevel;
import Zeze.Util.Task;
import Zeze.Util.TaskOneByOneByKey;
import harness.Fast;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelOutboundHandlerAdapter;
import io.netty.channel.ChannelPromise;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.handler.codec.http.DefaultFullHttpRequest;
import io.netty.handler.codec.http.HttpMethod;
import io.netty.handler.codec.http.HttpVersion;
import io.netty.handler.codec.http.websocketx.CloseWebSocketFrame;
import io.netty.handler.codec.http.websocketx.TextWebSocketFrame;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Fast
public class TestHttpWebSocketClose {
	private static HttpExchange connect(HttpServer server, EmbeddedChannel channel, DispatchMode mode,
										HttpWebSocketHandle handle) {
		var x = new HttpExchange(server, channel.pipeline().context(server));
		x.handler = new HttpHandler(TransactionLevel.None, mode, handle);
		x.inStreamMode = true;
		server.exchanges.put(channel.id(), x);
		return x;
	}

	// 消息正常出站，单独控制写回执，让 onClose 中的强制关闭与未完成的写入确定性交错。
	private static final class PendingWrites extends ChannelOutboundHandlerAdapter {
		final ArrayDeque<ChannelPromise> promises = new ArrayDeque<>();

		@Override
		public void write(ChannelHandlerContext ctx, Object msg, ChannelPromise promise) {
			promises.add(promise);
			ctx.write(msg);
		}
	}

	@ParameterizedTest
	@ValueSource(booleans = {true, false})
	void callbackCannotCloseBeforeReplyCompletes(boolean writeSucceeds) {
		Task.tryInitThreadPool();
		try (var server = new HttpServer()) {
			var writes = new PendingWrites();
			var channel = new EmbeddedChannel(writes, server);
			var notifications = new ArrayList<String>();
			var incoming = new CloseWebSocketFrame(4001, "客户端退出");
			try {
				connect(server, channel, DispatchMode.Direct, new HttpWebSocketHandle() {
					@Override
					public void onClose(HttpExchange x, int status, String reason) {
						notifications.add(status + reason);
						x.closeConnectionNow(); // WebsocketHandle 收到对端关闭时也会走到这里。
					}
				});
				channel.writeInbound(incoming);
				assertEquals(List.of("4001客户端退出"), notifications);
				assertTrue(channel.isActive());
				assertEquals(1, writes.promises.size());
				CloseWebSocketFrame reply = channel.readOutbound();
				assertNotNull(reply);
				try {
					assertEquals(4001, reply.statusCode());
					assertEquals("客户端退出", reply.reasonText());
				} finally {
					reply.release();
				}
				assertEquals(0, incoming.refCnt());
				if (writeSucceeds)
					writes.promises.remove().setSuccess();
				else
					writes.promises.remove().setFailure(new IOException("write failed"));
				channel.runPendingTasks();
				assertFalse(channel.isActive());
				assertEquals(1, notifications.size());
				assertNull(channel.readOutbound());
			} finally {
				channel.finishAndReleaseAll();
			}
		}
	}

	@Test
	void synchronousReplyKeepsRequestAliveThroughCallback() {
		Task.tryInitThreadPool();
		try (var server = new HttpServer()) {
			var channel = new EmbeddedChannel(server);
			var request = new DefaultFullHttpRequest(HttpVersion.HTTP_1_1, HttpMethod.GET, "/ws");
			var observed = new ArrayList<Integer>();
			try {
				var exchange = connect(server, channel, DispatchMode.Direct, new HttpWebSocketHandle() {
					@Override
					public void onClose(HttpExchange x, int status, String reason) {
						if (x.request() == request)
							observed.add(request.refCnt());
					}
				});
				exchange.request = request;
				channel.writeInbound(new CloseWebSocketFrame(1000, ""));
				assertEquals(List.of(1), observed);
				assertFalse(exchange.hasRequest());
				assertEquals(0, request.refCnt());
			} finally {
				channel.finishAndReleaseAll();
			}
		}
	}

	@ParameterizedTest
	@ValueSource(booleans = {false, true})
	void queuedClosePreservesFirstEmptyPayload(boolean disconnectBeforeDispatch) {
		Task.tryInitThreadPool();
		try (var server = new HttpServer()) {
			var queue = new ArrayDeque<Runnable>();
			server.task11Executor = new TaskOneByOneByKey(1, queue::add);
			var channel = new EmbeddedChannel(server);
			var notifications = new ArrayList<Integer>();
			var first = new CloseWebSocketFrame();
			var second = new CloseWebSocketFrame(1000, "duplicate");
			try {
				connect(server, channel, DispatchMode.Normal, new HttpWebSocketHandle() {
					@Override
					public void onClose(HttpExchange x, int status, String reason) {
						notifications.add(status);
					}
				});
				channel.writeInbound(first, second);
				if (disconnectBeforeDispatch)
					channel.close().syncUninterruptibly();
				while (!queue.isEmpty())
					queue.remove().run();
				channel.runPendingTasks();
				assertEquals(List.of(-1), notifications);
				if (!disconnectBeforeDispatch) {
					CloseWebSocketFrame reply = channel.readOutbound();
					assertNotNull(reply);
					try {
						assertEquals(0, reply.content().readableBytes());
					} finally {
						reply.release();
					}
				}
				assertEquals(0, first.refCnt());
				assertEquals(0, second.refCnt());
				assertNull(channel.readOutbound());
				assertFalse(channel.isActive());
			} finally {
				channel.finishAndReleaseAll();
			}
		}
	}

	@Test
	void peerReplyToLocalCloseDoesNotSendAnotherFrame() {
		Task.tryInitThreadPool();
		try (var server = new HttpServer()) {
			var writes = new PendingWrites();
			var channel = new EmbeddedChannel(writes, server);
			try {
				var x = connect(server, channel, DispatchMode.Direct, new HttpWebSocketHandle() { });
				x.sendWebSocket(new CloseWebSocketFrame(1000, "done"));
				var late = new TextWebSocketFrame("late");
				assertInstanceOf(ClosedChannelException.class, x.sendWebSocket(late).cause());
				assertEquals(0, late.refCnt());
				channel.writeInbound(new CloseWebSocketFrame(1000, "done"));
				assertEquals(1, writes.promises.size());
				assertTrue(channel.isActive());
				writes.promises.remove().setSuccess();
				channel.runPendingTasks();
				assertFalse(channel.isActive());
				CloseWebSocketFrame sent = channel.readOutbound();
				assertNotNull(sent);
				sent.release();
				assertNull(channel.readOutbound());
			} finally {
				channel.finishAndReleaseAll();
			}
		}
	}
}
