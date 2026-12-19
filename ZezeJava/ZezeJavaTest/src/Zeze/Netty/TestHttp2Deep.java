package Zeze.Netty;

import static java.util.Objects.requireNonNull;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.ConcurrentLinkedQueue;

import Zeze.Netty.HttpExchange;
import Zeze.Netty.HttpServer;
import Zeze.Netty.Netty;
import Zeze.Transaction.DispatchMode;
import Zeze.Transaction.TransactionLevel;
import Zeze.Util.Task;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import harness.Fast;
import io.netty.channel.ChannelHandlerContext;
import io.netty.handler.codec.http.HttpMethod;
import io.netty.handler.codec.http.HttpResponseStatus;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

/**
 * h2深度测试族（PR3）：并发stream乱序完成交织（h2的核心价值——h1序化器下同场景是
 * B等A，h2下B先走）、多帧上传累积（100KB跨多个DATA帧）、sendFile的h2分块路径
 * （HttpFileService手写分块，无零拷贝）、exchange生命周期防漏
 * （createHttpExchange收集+轮询isClosed，对齐Fnd727范式）。
 */
@Fast
public class TestHttp2Deep {

	// 收集全部exchange的生命周期观察服务器（对齐Fnd727的残留断言范式）
	static final class CollectingServer extends HttpServer {
		final ConcurrentLinkedQueue<HttpExchange> created = new ConcurrentLinkedQueue<>();

		@Override
		public HttpExchange createHttpExchange(ChannelHandlerContext context) {
			var x = new HttpExchange(this, context);
			created.add(x);
			return x;
		}
	}

	@Test
	public void testConcurrentStreamsOutOfOrderCompletion() throws Exception {
		Task.tryInitThreadPool();
		var netty = new FixtureNetty();
		var server = new CollectingServer();
		var first = new CompletableFuture<HttpExchange>();
		var second = new CompletableFuture<HttpExchange>();
		server.addHandler("/slow", 8192, TransactionLevel.None, DispatchMode.Normal, x -> {
			var uri = requireNonNull(x.request()).uri();
			(uri.endsWith("=A") ? first : second).complete(x.detach());
		});
		try (var client = new H2TestClient()) {
			var port = start(server, netty);
			client.connect(port);
			var a = client.request(HttpMethod.GET, "/slow?id=A", null);
			var b = client.request(HttpMethod.GET, "/slow?id=B", null);
			var pendingA = first.get(10, TimeUnit.SECONDS);
			var pendingB = second.get(10, TimeUnit.SECONDS);
			pendingB.close(pendingB.sendPlainText(HttpResponseStatus.OK, "done-B"));
			Assertions.assertEquals("done-B", b.await().bodyText());
			Assertions.assertFalse(a.done().isDone(), "A must still be in flight");
			pendingA.close(pendingA.sendPlainText(HttpResponseStatus.OK, "done-A"));
			Assertions.assertEquals("done-A", a.await().bodyText());
			awaitAllReleased(server, 2);
		} finally {
			server.close();
			netty.close();
		}
	}

	@Test
	public void testMultiFrameUpload() throws Exception {
		Task.tryInitThreadPool();
		var netty = new FixtureNetty();
		var server = new CollectingServer();
		// 100KB体跨多个DATA帧（客户端默认16KB帧上限），验证累积路径content()的完整性
		server.addHandler("/up", 256 * 1024, TransactionLevel.None, DispatchMode.Normal,
				x -> x.sendPlainText(HttpResponseStatus.OK, x.contentBytes()));
		try (var client = new H2TestClient()) {
			var port = start(server, netty);
			client.connect(port);
			var body = new byte[100 * 1024];
			for (int i = 0; i < body.length; i++)
				body[i] = (byte)(i % 251);
			body[0] = 0x5a;
			body[body.length - 1] 	= 0x61;
			var result = client.request(HttpMethod.POST, "/up", body).await();
			Assertions.assertEquals(HttpResponseStatus.OK, result.status());
			Assertions.assertArrayEquals(body, result.body());
			awaitAllReleased(server, 1);
		} finally {
			server.close();
			netty.close();
		}
	}

	@Test
	public void testSendFileChunkedOverH2() throws Exception {
		Task.tryInitThreadPool();
		var netty = new FixtureNetty();
		var server = new CollectingServer();
		var file = Files.createTempFile("h2chunk", ".bin");
		try {
			// 60KB模式文件：跨4个16KB DATA帧（多帧覆盖）。限制在默认流控窗内——裸netty自栈的
			// 测试客户端不回补接收窗，>64KB会与服务端发送窗死锁（协议正确性无碍，真实h2客户端
			// 按RFC必回窗；跨窗边界的下载验证待真实h2客户端可用时补充）。
			var expected = new byte[60 * 1024];
			for (int i = 0; i < expected.length; i++)
				expected[i] = (byte)(i % 241);
			Files.write(file, expected);
			server.addHandler("/file", 8192, TransactionLevel.None, DispatchMode.Normal,
					x -> x.sendFile(file.toFile(), 0));
			try (var client = new H2TestClient()) {
				var port = start(server, netty);
				client.connect(port);
				var result = client.request(HttpMethod.GET, "/file", null).await();
				Assertions.assertEquals(HttpResponseStatus.OK, result.status());
				Assertions.assertArrayEquals(expected, result.body(), "分块传输必须字节级一致");
				awaitAllReleased(server, 1);
			}
		} finally {
			Files.deleteIfExists(file);
			server.close();
			netty.close();
		}
	}

	private static int start(HttpServer server, Netty netty) throws Exception {
		var port = ((java.net.InetSocketAddress)server.start(netty, 0).sync().channel().localAddress()).getPort();
		return port;
	}

	private static void awaitAllReleased(CollectingServer server, int expected) throws Exception {
		Assertions.assertEquals(expected, server.created.size());
		var deadline = System.currentTimeMillis() + 10_000;
		while (System.currentTimeMillis() < deadline) {
			var allClosed = server.created.stream().allMatch(HttpExchange::isClosed);
			if (allClosed && server.created.stream().allMatch(x -> x.request() == null))
				return;
			//noinspection BusyWait
			Thread.sleep(20);
		}
		Assertions.fail("h2 exchange未全部释放: " + server.created.size());
	}
}
