package Zeze.Netty;

import org.jspecify.annotations.Nullable;

import static java.util.Objects.requireNonNull;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ConcurrentLinkedQueue;
import Zeze.Netty.HttpServer;
import Zeze.Netty.Netty;
import Zeze.Transaction.DispatchMode;
import Zeze.Transaction.TransactionLevel;
import Zeze.Util.Task;
import harness.Fast;
import harness.Regression;
import io.netty.channel.Channel;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.handler.codec.http.DefaultFullHttpRequest;
import io.netty.handler.codec.http.HttpMethod;
import io.netty.handler.codec.http.HttpVersion;
import io.netty.channel.socket.SocketChannel;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * FND7-26回归：checkTimeout由调度线程对idleTime做get→+interval→set读改写，
 * HttpExchange.channelRead在channel的EventLoop上set(null)清零——Netty的AttributeMap
 * 单次读写原子但读-改-写序列不原子，清零落在get与set之间时被写回旧值：长时间空闲的
 * keep-alive连接恰在检查瞬间开始收新请求（只收不发，如大上传）会被误判空闲，
 * CLOSE_TIMEOUT关闭正在活跃收流的连接，违反"超时只长不短"契约。
 * 修复：检查主体投递到channel自己的EventLoop执行，与清零同队列串行。
 */
@Fast
public class TestHttpServerIdleCheck {
	private static @Nullable Netty netty;
	private static @Nullable AffinityServer affinityServer; // 检查间隔设为1小时：测试期间真实调度器永不tick
	private static int affinityPort;
	private static @Nullable UploadServer uploadServer; // 短超时：真实调度器每秒检查
	private static int uploadPort;

	@Test
	void recentRequestDoesNotConsumeAWholeCheckInterval() {
		try (var server = new HttpServer()) {
			server.setCheckIdleInterval(60);
			server.setReadIdleTimeout(60);
			server.setWriteIdleTimeout(60);
			server.addHandler("/", 0, TransactionLevel.None, DispatchMode.Direct, HttpExchange::detach);
			var channel = new EmbeddedChannel(server);
			try {
				channel.writeInbound(new DefaultFullHttpRequest(HttpVersion.HTTP_1_1, HttpMethod.GET, "/"));
				server.checkTimeout0(channel);
				Assertions.assertTrue(channel.isActive());
				var activity = channel.attr(HttpServer.lastActivityKey);
				Assertions.assertNotNull(activity.get());
				activity.set(System.nanoTime() - java.util.concurrent.TimeUnit.SECONDS.toNanos(50));
				server.checkTimeout0(channel);
				Assertions.assertTrue(channel.isActive());
				activity.set(System.nanoTime() - java.util.concurrent.TimeUnit.SECONDS.toNanos(60));
				server.checkTimeout0(channel);
				Assertions.assertFalse(channel.isActive());
			} finally {
				channel.finishAndReleaseAll();
			}
		}
	}

	// 亲和性验证用：记录checkTimeout0实际执行的线程与accept的channel
	public static final class AffinityServer extends HttpServer {
		public volatile @Nullable Thread lastCheckThread;
		public final ConcurrentLinkedQueue<Channel> accepted = new ConcurrentLinkedQueue<>();

		@Override
		protected void initChannel(SocketChannel ch) throws Exception {
			super.initChannel(ch);
			accepted.add(ch);
		}

		@Override
		protected void checkTimeout0(Channel channel) {
			lastCheckThread = Thread.currentThread();
			super.checkTimeout0(channel);
		}

		public void checkTimeoutForTest(Channel channel) {
			checkTimeout(channel);
		}
	}

	public static final class UploadServer extends HttpServer {
		final java.util.concurrent.Semaphore checks = new java.util.concurrent.Semaphore(0);
		volatile int clientPort;

		@Override
		protected void checkTimeout0(Channel channel) {
			super.checkTimeout0(channel);
			if (channel.remoteAddress() instanceof InetSocketAddress peer && peer.getPort() == clientPort)
				checks.release();
		}
	}

	@BeforeAll
	public static void setUp() throws Exception {
		Task.tryInitThreadPool();
		netty = new Netty(2);
		affinityServer = new AffinityServer();
		affinityServer.setCheckIdleInterval(3600); // 真实调度器测试期内不tick，只留手工调用
		affinityServer.setReadIdleTimeout(7200);
		affinityServer.setWriteIdleTimeout(7200);
		affinityServer.addHandler("/ok", 8192, TransactionLevel.None, DispatchMode.Direct,
				x -> x.sendPlainText(io.netty.handler.codec.http.HttpResponseStatus.OK, "ok"));
		affinityPort = ((InetSocketAddress)affinityServer.start(netty, 0).sync().channel().localAddress()).getPort();

		uploadServer = new UploadServer();
		uploadServer.setCheckIdleInterval(1);
		uploadServer.setReadIdleTimeout(2); // 2秒无读即达读超时阈值
		uploadServer.setWriteIdleTimeout(3); // 3秒无读无写进度即关闭
		uploadServer.addHandler("/upload", 1024 * 1024, TransactionLevel.None, DispatchMode.Direct,
				x -> x.sendPlainText(io.netty.handler.codec.http.HttpResponseStatus.OK,
						Integer.toString(x.content().readableBytes())));
		uploadServer.addHandler("/h2stream", 8192, TransactionLevel.None, DispatchMode.Normal, x -> {
			var headers = HttpServer.setDate(new io.netty.handler.codec.http.DefaultHttpHeaders())
					.set(io.netty.handler.codec.http.HttpHeaderNames.CONTENT_TYPE, "text/plain; charset=utf-8");
			x.beginStream(io.netty.handler.codec.http.HttpResponseStatus.OK, headers);
			for (int i = 0; i < 8; i++) {
				//noinspection BusyWait
				Thread.sleep(500);
				x.sendStream(("chunk-" + i + "\n").getBytes(StandardCharsets.UTF_8));
			}
			x.endStream();
		});
		uploadPort = ((InetSocketAddress)uploadServer.start(netty, 0).sync().channel().localAddress()).getPort();
	}

	@AfterAll
	public static void tearDown() {
		requireNonNull(uploadServer).close();
		requireNonNull(affinityServer).close();
		requireNonNull(netty).close();
	}

	private static void await(String what, long timeoutMillis, java.util.function.BooleanSupplier cond)
			throws InterruptedException {
		var deadline = System.currentTimeMillis() + timeoutMillis;
		while (!cond.getAsBoolean()) {
			Assertions.assertTrue(System.currentTimeMillis() < deadline, "timeout waiting: " + what);
			//noinspection BusyWait
			Thread.sleep(10);
		}
	}

	// 修复的本质：空闲检查的读-改-写必须与channelRead的清零在同一个EventLoop队列串行。
	// 手工从测试线程调用checkTimeout，检查主体必须跑到channel自己的EventLoop线程上，
	// 而不是调用方（调度线程）线程上——修复前内联执行于调用线程，此断言确定性失败。
	@Test
	public void testCheckRunsOnChannelEventLoop() throws Exception {
		var res = HttpClient.newHttpClient().send(HttpRequest.newBuilder()
				.uri(URI.create("http://127.0.0.1:" + affinityPort + "/ok")).GET().build(),
				HttpResponse.BodyHandlers.ofString());
		Assertions.assertEquals(200, res.statusCode());
		await("accepted channel recorded", 10_000, () -> !requireNonNull(affinityServer).accepted.isEmpty());
		var ch = requireNonNull(affinityServer).accepted.peek();

		final Thread[] elThread = new Thread[1];
		requireNonNull(ch).eventLoop().submit(() -> elThread[0] = Thread.currentThread()).get(10, java.util.concurrent.TimeUnit.SECONDS);
		Assertions.assertNotNull(elThread[0]);

		// isActive前后对比（30轮压测轮24假红）：本用例验证的是"手工检查不得关闭无空闲连接"
		// （checkTimeout0在interval=3600/timeout=7200下数学上必早退）——客户端/OS侧断开
		// （网络异常窗口）是无关变量，不得使断言假红。
		var activeBefore = ch.isActive();
		affinityServer.lastCheckThread = null;
		affinityServer.checkTimeoutForTest(ch); // 模拟调度线程发起检查
		await("check executed", 10_000, () -> requireNonNull(affinityServer).lastCheckThread != null);
		Assertions.assertSame(elThread[0], affinityServer.lastCheckThread,
				"checkTimeout必须在channel的EventLoop上执行（与活动清零串行），不得在调度/调用线程上读改写");
		if (activeBefore)
			Assertions.assertTrue(ch.isActive(), "无空闲连接不得被检查关闭");
	}

	// 行为守卫：跨四轮真实空闲检查持续收流（超过read=2/write=3的关闭阈值全程无响应写出），
	// 期间真实调度器每秒检查——持续活跃的连接不得被误杀，请求最终正常完成并得到200。
	@Regression
	@Test
	public void testActiveSlowUploadNotKilled() throws Exception {
		try (var sock = new Socket("127.0.0.1", uploadPort)) {
			sock.setSoTimeout(15_000);
			var os = sock.getOutputStream();
			os.write("POST /upload HTTP/1.1\r\nHost: a\r\nContent-Length: 8000\r\n\r\n"
					.getBytes(StandardCharsets.ISO_8859_1));
			os.flush();
			var chunk = new byte[400];
			var scanner = requireNonNull(uploadServer);
			scanner.clientPort = sock.getLocalPort();
			try {
				for (int round = 0; round < 4; ++round) {
					Assertions.assertTrue(scanner.checks.tryAcquire(5, java.util.concurrent.TimeUnit.SECONDS),
							"no idle scan during upload, round=" + round);
					for (int i = 0; i < 5; ++i)
						os.write(chunk);
					os.flush();
				}
			} finally {
				scanner.clientPort = 0;
			}
			var br = new BufferedReader(new InputStreamReader(sock.getInputStream(), StandardCharsets.ISO_8859_1));
			var statusLine = br.readLine();
			Assertions.assertNotNull(statusLine, "connection killed during active upload");
			Assertions.assertEquals("HTTP/1.1 200 OK", statusLine);
			for (var line = br.readLine(); line != null && !line.isEmpty(); line = br.readLine()) {
				// 消化响应头
			}
			var body = new char[4];
			for (int i = 0; i < body.length; ++i)
				body[i] = (char)br.read();
			Assertions.assertEquals("8000", new String(body));
		}
	}

	// HTTP/2 服务端单向持续写流（每500ms写一个小块持续4秒，超过read=2/write=3超时阈值，
	// 期间客户端不发入站帧且未达窗口更新阈值）：H2ActivityMarker.write须更新写活跃标记，不得误杀。
	@Regression
	@Test
	public void testH2ActiveStreamWriteNotKilled() throws Exception {
		try (var client = new H2TestClient()) {
			client.connect(uploadPort);
			var result = client.request(io.netty.handler.codec.http.HttpMethod.GET, "/h2stream", null).done().get(10, java.util.concurrent.TimeUnit.SECONDS);
			Assertions.assertEquals(io.netty.handler.codec.http.HttpResponseStatus.OK, result.status());
			var expected = new StringBuilder();
			for (int i = 0; i < 8; i++)
				expected.append("chunk-").append(i).append('\n');
			Assertions.assertEquals(expected.toString(), result.bodyText());
		}
	}
}
