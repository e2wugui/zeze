package Zeze.Netty;

import static java.util.Objects.requireNonNull;

import harness.Fast;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import Zeze.Netty.HttpExchange;
import Zeze.Netty.HttpFileUploadHandle;
import Zeze.Netty.HttpServer;
import Zeze.Netty.Netty;
import Zeze.Transaction.DispatchMode;
import Zeze.Transaction.TransactionLevel;
import Zeze.Util.Task;
import Zeze.Util.TaskSpec;
import io.netty.channel.ChannelHandlerContext;
import io.netty.handler.codec.http.multipart.HttpPostMultipartRequestDecoder;
import io.netty.handler.codec.http.multipart.InterfaceHttpPostRequestDecoder;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

/**
 * FND8-58回归：HttpServer.close()的shutdown(true)清扫取消流式任务时，fireEndStreamHandle
 * 的onCancel补偿只close exchange——channel attr上的multipart解码器/上传缓冲（堆数据、
 * 临时文件、未关fileChannel）从不销毁，永久驻留static工厂的requestFileDeleteMap，
 * 跨close→start重启累积无上界（正常断连路径经closeInEventLoop重新派发onEndStream会销毁，
 * 泄漏只在停机窗口）。
 * 修复后：cancel补偿内做资源级销毁（attr getAndSet(null)"取走即负责"，Netty destroy()
 * 非幂等），不跑用户回调；defaultHttpDataFactory补deleteOnExit(true)的JVM退出兜底。
 */
@Fast
public class TestShutdownUploadCleanup {

	public static final class TestServer extends HttpServer {
		public final ConcurrentLinkedQueue<HttpExchange> created = new ConcurrentLinkedQueue<>();

		@Override
		public HttpExchange createHttpExchange(ChannelHandlerContext context) {
			var x = new HttpExchange(this, context);
			created.add(x);
			return x;
		}
	}

	private static void await(String what, int timeoutMillis, java.util.function.BooleanSupplier cond)
			throws InterruptedException {
		long deadline = System.currentTimeMillis() + timeoutMillis;
		while (!cond.getAsBoolean()) {
			Assertions.assertTrue(System.currentTimeMillis() < deadline, "timeout waiting: " + what);
			//noinspection BusyWait
			Thread.sleep(5);
		}
	}

	@Test
	public void testShutdownWaitsForUploadDecoderPublicationBeforeCleanup() throws Exception {
		Task.tryInitThreadPool();
		var beginEntered = new CountDownLatch(1);
		var queueCancelled = new CountDownLatch(1);
		var publishDecoder = new CountDownLatch(1);
		var decoderDestroyed = new CountDownLatch(1);
		var netty = new FixtureNetty();
		var server = new TestServer();
		server.addHandler("/upload", DispatchMode.Normal, new HttpMultipartHandle() {
			@Override
			public InterfaceHttpPostRequestDecoder newDecoder(HttpExchange x) {
				return new HttpPostMultipartRequestDecoder(getHttpDataFactory(x), requireNonNull(x.request)) {
					@Override
					public void destroy() {
						super.destroy();
						decoderDestroyed.countDown();
					}
				};
			}

			@Override
			public void onBeginStream(HttpExchange x, long from, long to, long size) throws Exception {
				beginEntered.countDown();
				Assertions.assertTrue(publishDecoder.await(15, TimeUnit.SECONDS));
				HttpMultipartHandle.super.onBeginStream(x, from, to, size);
			}
		});
		try {
			var port = ((InetSocketAddress)server.start(netty, 0).sync().channel().localAddress()).getPort();
			try (var socket = new Socket("127.0.0.1", port)) {
				var out = socket.getOutputStream();
				out.write(("POST /upload HTTP/1.1\r\nHost: localhost\r\nContent-Length: 128\r\n"
						+ "Content-Type: multipart/form-data; boundary=upload\r\n\r\n")
						.getBytes(StandardCharsets.ISO_8859_1));
				out.flush();
				Assertions.assertTrue(beginEntered.await(10, TimeUnit.SECONDS));
				var exchange = requireNonNull(server.created.peek());
				var channel = exchange.channel();
				channel.eventLoop().submit(exchange::closeConnectionNow).get(10, TimeUnit.SECONDS);
				TaskSpec.ofAction(() -> { }).onCancel(queueCancelled::countDown)
						.executeOneByOne(channel.id(), server.task11Executor);
				var closer = Thread.ofVirtual().start(server::close);
				try {
					Assertions.assertTrue(queueCancelled.await(10, TimeUnit.SECONDS));
					publishDecoder.countDown();
					Assertions.assertTrue(decoderDestroyed.await(10, TimeUnit.SECONDS));
					Assertions.assertNull(channel.attr(HttpMultipartHandle.decoderKey).get());
				} finally {
					publishDecoder.countDown();
					Assertions.assertTrue(closer.join(Duration.ofSeconds(10)));
				}
			}
		} finally {
			publishDecoder.countDown();
			server.close();
			netty.close();
		}
	}

	// 停机清扫在途raw上传：cancel补偿必须释放channel attr上的MixedFileUpload（取走即销毁）
	@Test
	public void testShutdownCleansInflightUpload() throws Exception {
		Task.tryInitThreadPool();
		var netty = new FixtureNetty();
		var server = new TestServer();
		server.addHandler("/upload", DispatchMode.Normal,
				new HttpFileUploadHandle() { }); // multipart重载：begin/content/end全接，流模式生效 // Normal模式：收尾任务走队列，可被shutdown(true)清扫
		try {
			var port = ((InetSocketAddress)server.start(netty, 0).sync().channel().localAddress()).getPort();
			try (var sock = new Socket("127.0.0.1", port)) {
				sock.setSoTimeout(15_000);
				OutputStream os = sock.getOutputStream();
				// raw上传（非multipart）：onBeginStream把MixedFileUpload装入fileUploadKey attr
				os.write(("POST /upload?filename=shutdownUpload.bin HTTP/1.1\r\nHost: a\r\n"
						+ "Content-Type: application/octet-stream\r\n"
						+ "Content-Length: 100000\r\n\r\n").getBytes(StandardCharsets.ISO_8859_1));
				os.flush();
				os.write(new byte[65536]); // 部分body（>MemoryBufSize，混合缓冲落盘），不发LastHttpContent
				os.flush();

				await("upload exchange created", 10_000, () -> !server.created.isEmpty());
				var x = server.created.peek();
				await("fileUpload in channel attr", 10_000,
						() -> requireNonNull(x).channel().attr(HttpFileUploadHandle.fileUploadKey).get() != null);

				// 停机：closeConnectionNow→closeInEventLoop→fireEndStreamHandle提交即被shutdown清扫→
				// 内联onCancel。修复前cancel只close，attr永驻；修复后getAndSet取走并release。
				server.close();
				await("fileUpload released by cancel compensation", 10_000,
						() -> requireNonNull(x).channel().attr(HttpFileUploadHandle.fileUploadKey).get() == null);
			}
		} finally {
			server.close();
			netty.close();
		}
	}

	// 正常完结的上传不受影响：onEndStream先行取走销毁，停机cancel拿到null为no-op，无双跑
	@Test
	public void testCompletedUploadThenShutdownNoError() throws Exception {
		Task.tryInitThreadPool();
		var netty = new FixtureNetty();
		var server = new TestServer();
		var completed = new java.util.concurrent.CompletableFuture<io.netty.handler.codec.http.multipart.FileUpload>();
		var aborts = new java.util.concurrent.atomic.AtomicInteger();
		server.addHandler("/upload", DispatchMode.Normal, new HttpFileUploadHandle() {
			@Override
			public void onFileCompleted(HttpExchange x, io.netty.handler.codec.http.multipart.FileUpload upload) {
				// Hold one reference so a second cleanup is visible even if the framework swallows release errors.
				completed.complete(upload.retain());
			}

			@Override
			public void onAbortRequest(HttpExchange x) {
				aborts.incrementAndGet();
			}
		});
		try {
			var port = ((InetSocketAddress)server.start(netty, 0).sync().channel().localAddress()).getPort();
			try (var sock = new Socket("127.0.0.1", port)) {
				sock.setSoTimeout(15_000);
				OutputStream os = sock.getOutputStream();
				os.write(("POST /upload?filename=shutdownUploadB.bin HTTP/1.1\r\nHost: a\r\n"
						+ "Content-Type: application/octet-stream\r\n"
						+ "Content-Length: 4\r\n\r\n").getBytes(StandardCharsets.ISO_8859_1));
				os.write("abcd".getBytes(StandardCharsets.ISO_8859_1)); // 完整body，正常完结路径
				os.flush();

				var upload = completed.get(10, TimeUnit.SECONDS);
				try {
					var reader = new java.io.BufferedReader(new java.io.InputStreamReader(
							sock.getInputStream(), StandardCharsets.ISO_8859_1));
					Assertions.assertEquals("HTTP/1.1 200 OK", reader.readLine());
					var channel = requireNonNull(server.created.peek()).channel();
					Assertions.assertNull(channel.attr(HttpFileUploadHandle.fileUploadKey).get());
					server.close();
					channel.closeFuture().get(10, TimeUnit.SECONDS);
					Assertions.assertEquals(0, aborts.get());
					Assertions.assertEquals(1, upload.refCnt(), "only the test reference should remain");
				} finally {
					if (upload.refCnt() > 0)
						upload.release();
				}
			}
		} finally {
			server.close();
			netty.close();
		}
	}
}
