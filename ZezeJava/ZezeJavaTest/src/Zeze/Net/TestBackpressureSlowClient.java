package Zeze.Net;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import Zeze.Netty.FixtureNetty;
import Zeze.Netty.HttpResponseWithBodyStream;
import Zeze.Netty.HttpServer;
import Zeze.Transaction.DispatchMode;
import Zeze.Transaction.TransactionLevel;
import Zeze.Util.Task;
import harness.Fast;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.socket.SocketChannel;
import io.netty.handler.codec.http.HttpResponseStatus;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

/**
 * 背压回归：慢客户端+大响应不得被断连。原先channelWritabilityChanged在outbound缓冲越过水位
 * （writePendingLimit）时error+flush().close()直接杀连接——慢读客户端叠加文件/流式大响应必然
 * 触发，合法流量被误杀。修复后：越水位只是背压信号（info日志），ChunkedBodyStream越水位阻塞
 * 等待积压排出（awaitWritable），持续拥塞由写空闲超时兜底。watermark压到32KB加速触发。
 */
@Fast
public class TestBackpressureSlowClient {

	public static final class TestServer extends HttpServer {
		final CountDownLatch blocked = new CountDownLatch(1);
		final CountDownLatch resumed = new CountDownLatch(1);

		@Override
		protected void initChannel(SocketChannel ch) throws Exception {
			writePendingLimit = 32 * 1024;
			ch.config().setSendBufferSize(16 * 1024);
			super.initChannel(ch);
		}

		@Override
		public void channelWritabilityChanged(ChannelHandlerContext ctx) throws Exception {
			super.channelWritabilityChanged(ctx);
			if (!ctx.channel().isWritable())
				blocked.countDown();
			else if (blocked.getCount() == 0)
				resumed.countDown();
		}
	}

	// 固定长度模式：单次1MB响应写向慢读客户端——越过水位后连接必须存活并完整送达。
	// 修复前：1MB写入即越过32KB水位，writability事件直接close，客户端读到EOF数据不全。
	@Test
	public void testFixedLengthSurvivesSlowClient() throws Exception {
		Task.tryInitThreadPool();
		var netty = new FixtureNetty();
		var server = new TestServer();
		var total = 1024 * 1024;
		var done = new CompletableFuture<Boolean>();
		server.addHandler("/big", 8192, TransactionLevel.None, DispatchMode.Normal, x -> {
			x.detach();
			try {
				var out = HttpResponseWithBodyStream.sendHeadersAndGetBody(x,
						HttpResponseStatus.OK, Map.of("Content-Type", "application/octet-stream"), total);
				var block = new byte[4096];
				for (int i = 0; i < total / block.length; i++) {
					Arrays.fill(block, (byte)i);
					out.write(block, 0, block.length);
				}
				out.close();
				done.complete(true);
			} catch (Exception e) {
				done.completeExceptionally(e);
			}
		});
		try {
			var port = ((InetSocketAddress)server.start(netty, 0).sync().channel().localAddress()).getPort();
			try (var sock = new Socket()) {
				sock.setReceiveBufferSize(16 * 1024);
				sock.connect(new InetSocketAddress("127.0.0.1", port), 5000);
				sock.setSoTimeout(30_000);
				sock.getOutputStream().write("GET /big HTTP/1.1\r\nHost: a\r\n\r\n".getBytes(StandardCharsets.ISO_8859_1));
				sock.getOutputStream().flush();

				assertStream(server, sock, done, total, false);
			}
		} finally {
			server.close();
			netty.close();
		}
	}

	// 客户端在第一次越过水位后才开始读，读取到最后一个终止块。
	@Test
	public void testChunkedSurvivesSlowClient() throws Exception {
		Task.tryInitThreadPool();
		var netty = new FixtureNetty();
		var server = new TestServer();
		var chunks = 256;
		var chunkSize = 4096;
		var total = chunks * chunkSize;
		var done = new CompletableFuture<Boolean>();
		server.addHandler("/chunked", 8192, TransactionLevel.None, DispatchMode.Normal, x -> {
			x.detach();
			try {
				var out = HttpResponseWithBodyStream.sendHeadersAndGetBody(x,
						HttpResponseStatus.OK, Map.of("Content-Type", "application/octet-stream"), 0);
				for (int i = 0; i < chunks; i++) {
					var block = new byte[chunkSize]; // 每块新数组：sendStream包装不拷贝，回调前不得修改
					Arrays.fill(block, (byte)i);
					out.write(block, 0, chunkSize); // 越水位时awaitWritable阻塞等待
				}
				out.close();
				done.complete(true);
			} catch (Exception e) {
				done.completeExceptionally(e);
			}
		});
		try {
			var port = ((InetSocketAddress)server.start(netty, 0).sync().channel().localAddress()).getPort();
			try (var sock = new Socket()) {
				sock.setReceiveBufferSize(16 * 1024);
				sock.connect(new InetSocketAddress("127.0.0.1", port), 5000);
				sock.setSoTimeout(30_000);
				sock.getOutputStream().write("GET /chunked HTTP/1.1\r\nHost: a\r\n\r\n".getBytes(StandardCharsets.ISO_8859_1));
				sock.getOutputStream().flush();

				assertStream(server, sock, done, total, true);
			}
		} finally {
			server.close();
			netty.close();
		}
	}

	private static void assertStream(TestServer server, Socket socket, CompletableFuture<Boolean> done,
			int total, boolean chunked) throws Exception {
		Assertions.assertTrue(server.blocked.await(10, TimeUnit.SECONDS), "未触发写背压");
		var in = new BufferedInputStream(socket.getInputStream());
		Assertions.assertTrue(readLine(in).startsWith("HTTP/1.1 200 "));
		while (!readLine(in).isEmpty()) {
			// skip response headers
		}
		byte[] actual;
		if (chunked) {
			var body = new ByteArrayOutputStream(total);
			for (;;) {
				int size = Integer.parseInt(readLine(in), 16);
				Assertions.assertTrue(size >= 0 && size <= total - body.size(), "非法分块长度 " + size);
				var bytes = in.readNBytes(size);
				Assertions.assertEquals(size, bytes.length, "分块截断");
				Assertions.assertEquals("", readLine(in), "分块尾部必须为 CRLF");
				if (size == 0)
					break;
				body.write(bytes);
			}
			actual = body.toByteArray();
		} else
			actual = in.readNBytes(total);
		Assertions.assertTrue(done.get(10, TimeUnit.SECONDS), "server side stream must complete");
		Assertions.assertTrue(server.resumed.await(10, TimeUnit.SECONDS), "写背压未解除");
		var expected = new byte[total];
		for (int i = 0; i < total; i++)
			expected[i] = (byte)(i / 4096);
		Assertions.assertArrayEquals(expected, actual);
	}

	private static String readLine(InputStream in) throws Exception {
		var line = new StringBuilder();
		while (line.length() < 8192) {
			int c = in.read();
			if (c == '\r') {
				Assertions.assertEquals((int)'\n', in.read(), "缺少 LF");
				return line.toString();
			}
			Assertions.assertNotEquals(-1, c, "响应行未完成");
			line.append((char)c);
		}
		return Assertions.fail("响应行过长");
	}
}
