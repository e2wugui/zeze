package Zeze.Netty;

import java.util.ArrayDeque;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import Zeze.Transaction.DispatchMode;
import Zeze.Transaction.TransactionLevel;
import Zeze.Util.Task;
import Zeze.Util.TaskOneByOneByKey;
import harness.Fast;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.handler.codec.http.websocketx.BinaryWebSocketFrame;
import io.netty.handler.codec.http.websocketx.ContinuationWebSocketFrame;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

@Fast
public class TestHttpWebSocketFrameLifetime {
	private static HttpExchange connect(HttpServer server, EmbeddedChannel channel, HttpWebSocketHandle handle) {
		var x = new HttpExchange(server, channel.pipeline().firstContext());
		x.handler = new HttpHandler(TransactionLevel.None, DispatchMode.Normal, handle);
		x.inStreamMode = true;
		server.exchanges.put(channel.id(), x);
		return x;
	}

	private static BinaryWebSocketFrame firstFrame() {
		return new BinaryWebSocketFrame(false, 0, Unpooled.wrappedBuffer(new byte[]{1, 2}));
	}

	@Test
	void disconnectDuringBinaryCallbackKeepsFragmentsReadable() throws Exception {
		Task.tryInitThreadPool();
		var entered = new CompletableFuture<ByteBuf>();
		var resume = new CountDownLatch(1);
		var read = new CompletableFuture<byte[]>();
		var closed = new CountDownLatch(1);
		try (var server = new HttpServer()) {
			var channel = new EmbeddedChannel(server);
			var x = connect(server, channel, new HttpWebSocketHandle() {
				@Override
				public void onBinary(HttpExchange exchange, ByteBuf content) {
					entered.complete(content);
					try {
						Assertions.assertTrue(resume.await(10, TimeUnit.SECONDS));
						read.complete(ByteBufUtil.getBytes(content));
					} catch (Throwable e) {
						read.completeExceptionally(e);
					}
				}

				@Override
				public void onClose(HttpExchange exchange, int status, String reason) {
					closed.countDown();
				}
			});
			var first = firstFrame();
			var last = new ContinuationWebSocketFrame(true, 0, Unpooled.wrappedBuffer(new byte[]{3, 4}));
			try {
				channel.writeInbound(first, last);
				var aggregate = entered.get(5, TimeUnit.SECONDS);
				channel.close().sync();
				Assertions.assertTrue(x.isClosed());
				Assertions.assertEquals(1, closed.getCount());
				resume.countDown();
				Assertions.assertArrayEquals(new byte[]{1, 2, 3, 4}, read.get(5, TimeUnit.SECONDS));
				Assertions.assertTrue(closed.await(5, TimeUnit.SECONDS));
				Assertions.assertEquals(0, aggregate.refCnt());
				Assertions.assertEquals(0, first.refCnt());
				Assertions.assertEquals(0, last.refCnt());
			} finally {
				resume.countDown();
				channel.finishAndReleaseAll();
			}
		}
	}

	@Test
	void disconnectBeforeFirstFragmentRunsReleasesPartialMessage() {
		var queued = new ArrayDeque<Runnable>();
		try (var server = new HttpServer()) {
			server.task11Executor = new TaskOneByOneByKey(1, queued::add);
			var channel = new EmbeddedChannel(server);
			var x = connect(server, channel, new HttpWebSocketHandle() { });
			var first = firstFrame();
			try {
				channel.writeInbound(first);
			} finally {
				channel.finishAndReleaseAll();
				while (!queued.isEmpty())
					queued.remove().run();
			}
			Assertions.assertEquals(0, first.refCnt());
			Assertions.assertSame(Unpooled.EMPTY_BUFFER, x.content());
		}
	}

	@Test
	void cancelledAndRejectedFramesReleaseOnlyTheirOwnReference() {
		for (boolean reject : new boolean[]{false, true}) {
			try (var server = new HttpServer()) {
				server.task11Executor = new TaskOneByOneByKey(1, task -> {
					throw new RejectedExecutionException();
				});
				if (!reject)
					server.task11Executor.shutdown(true);
				var channel = new EmbeddedChannel(server);
				var x = connect(server, channel, new HttpWebSocketHandle() { });
				var pending = x.addContent(Unpooled.wrappedBuffer(new byte[]{0}));
				var frame = firstFrame();
				try {
					if (reject)
						Assertions.assertThrows(RejectedExecutionException.class, () -> x.fireWebSocket(frame));
					else
						x.fireWebSocket(frame);
					Assertions.assertEquals(1, frame.refCnt());
					if (reject)
						Assertions.assertThrows(RejectedExecutionException.class, x::closeConnectionNow);
				} finally {
					frame.release();
					channel.finishAndReleaseAll();
				}
				Assertions.assertEquals(0, pending.refCnt());
			}
		}
	}
}
