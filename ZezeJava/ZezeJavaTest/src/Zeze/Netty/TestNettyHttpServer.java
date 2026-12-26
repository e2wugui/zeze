package Zeze.Netty;

import static java.util.Objects.requireNonNull;

import harness.Fast;
import java.io.File;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.WebSocket;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;
import Zeze.Netty.Http;
import Zeze.Netty.HttpExchange;
import Zeze.Netty.HttpServer;
import Zeze.Netty.HttpWebSocketHandle;
import Zeze.Netty.Netty;
import Zeze.Serialize.ByteBuffer;
import Zeze.Transaction.DispatchMode;
import Zeze.Transaction.TransactionLevel;
import Zeze.Util.Str;
import Zeze.Util.Task;
import io.netty.buffer.CompositeByteBuf;
import io.netty.handler.codec.http.DefaultHttpHeaders;
import io.netty.handler.codec.http.HttpHeaderNames;
import io.netty.handler.codec.http.HttpResponseStatus;
import io.netty.util.AttributeKey;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

@Fast
public class TestNettyHttpServer {
	private static @Nullable Netty netty;
	private static @Nullable HttpServer server;
	private static int port;
	private static final HttpClient http = HttpClient.newHttpClient();
	private static @Nullable File sendFileTmp;
	private static byte @Nullable [] sendFileData;

	@Http.Get(transactionLevel = TransactionLevel.Serializable, dispatchMode = DispatchMode.Direct)
	public static void testFull(HttpExchange x) {
		x.sendPlainText(HttpResponseStatus.OK, "fullBody");
	}

	@Http.Get(transactionLevel = TransactionLevel.Serializable, dispatchMode = DispatchMode.Direct)
	public static void testSendFile(HttpExchange x) throws Exception {
		x.sendFile(requireNonNull(sendFileTmp), 10);
	}

	@BeforeAll
	public static void setUp() throws Exception {
		Task.tryInitThreadPool();
		netty = new FixtureNetty();
		server = new HttpServer();

		sendFileTmp = File.createTempFile("zeze-test-sendfile", ".bin");
		sendFileData = new byte[1000];
		for (int i = 0; i < sendFileData.length; i++)
			sendFileData[i] = (byte)i;
		try (var out = new java.io.FileOutputStream(sendFileTmp)) {
			out.write(sendFileData);
		}

		Http.register(server, TestNettyHttpServer.class);

		var ck = AttributeKey.<@Nullable CompositeByteBuf>valueOf("c");
		server.addHandler("/testStream", TransactionLevel.None, DispatchMode.Direct,
				(x, from, to, size) -> x.attributes().attr(ck).set(x.channel().alloc().compositeBuffer()),
				(x, c) -> requireNonNull(x.attributes().attr(ck).get()).addComponent(true, c.content().retain()),
				x -> {
					var b = x.attributes().attr(ck).getAndSet(null);
					x.sendPlainText(HttpResponseStatus.OK, requireNonNull(b).toString(StandardCharsets.UTF_8));
					b.release();
				});

		var channel = server.start(netty, 0).sync().channel();
		port = ((InetSocketAddress)channel.localAddress()).getPort();
		System.out.println("netty bind port " + port);
	}

	@AfterAll
	public static void tearDown() {
		http.close();
		requireNonNull(server).close();
		requireNonNull(netty).close();
		//noinspection ResultOfMethodCallIgnored
		requireNonNull(sendFileTmp).delete();
	}

	public static final class HttpResponseStringBody implements HttpResponse.BodySubscriber<String> {
		private final CompletableFuture<String> cf = new CompletableFuture<>();
		private final ByteBuffer buffer = ByteBuffer.Allocate();

		@Override
		public CompletionStage<String> getBody() {
			return cf;
		}

		@Override
		public void onSubscribe(Flow.Subscription subs) {
			subs.request(1024); // onNext最多处理的item数量
		}

		@Override
		public void onNext(List<java.nio.ByteBuffer> list) {
			for (var bb : list) {
				var size = bb.remaining();
				buffer.EnsureWrite(size);
				bb.get(buffer.Bytes, buffer.WriteIndex, size);
				buffer.WriteIndex += size;
			}
		}

		@Override
		public void onComplete() {
			cf.complete(new String(buffer.Bytes, buffer.ReadIndex, buffer.size(), StandardCharsets.UTF_8));
		}

		@Override
		public void onError(Throwable ex) {
			//noinspection CallToPrintStackTrace
			ex.printStackTrace();
		}
	}

	public static final class HttpRequestStringBody implements HttpRequest.BodyPublisher {
		private final byte[] body;

		public HttpRequestStringBody(String body) {
			this.body = body.getBytes(StandardCharsets.UTF_8);
		}

		@Override
		public void subscribe(Flow.Subscriber<? super java.nio.ByteBuffer> subscriber) {
			subscriber.onSubscribe(new Flow.Subscription() {
				private boolean canceled;
				private boolean finished;

				@Override
				public void request(long n) {
					if (canceled)
						return;
					if (n <= 0)
						subscriber.onError(new IllegalArgumentException());
					else if (!finished) {
						finished = true;
						subscriber.onNext(java.nio.ByteBuffer.wrap(body));
					} else
						subscriber.onComplete();
				}

				@Override
				public void cancel() {
					canceled = true;
				}
			});
		}

		@Override
		public long contentLength() {
			return -1; // for chunked
		}
	}

	@Test
	public void testFullHttp() throws IOException, InterruptedException {
		var res = http.send(HttpRequest.newBuilder().timeout(java.time.Duration.ofSeconds(10))
				.uri(URI.create("http://127.0.0.1:" + port + "/testFull")).GET().build(), h -> {
			Assertions.assertEquals(200, h.statusCode());
			return new HttpResponseStringBody();
		});
		Assertions.assertEquals("fullBody", res.body());
	}

	@Test
	public void testStreamHttp() throws IOException, InterruptedException {
		var res = http.send(HttpRequest.newBuilder().timeout(java.time.Duration.ofSeconds(10))
				.uri(URI.create("http://127.0.0.1:" + port + "/testStream"))
				.POST(new HttpRequestStringBody("streamBody")).build(), h -> {
			Assertions.assertEquals(200, h.statusCode());
			return new HttpResponseStringBody();
		});
		Assertions.assertEquals("streamBody", res.body());
	}

	private static void rangeGet(@Nullable String range, int expectStatus, long from, long toExcl)
			throws Exception {
		rangeGet(range, expectStatus, from, toExcl, null);
	}

	private static void rangeGet(@Nullable String range, int expectStatus, long from, long toExcl,
			@Nullable String ifRange) throws Exception {
		var b = HttpRequest.newBuilder().timeout(java.time.Duration.ofSeconds(10))
				.uri(URI.create("http://127.0.0.1:" + port + "/testSendFile")).GET();
		if (ifRange != null)
			b.header("If-Range", ifRange);
		if (range != null)
			b.header("Range", range);
		var res = http.send(b.build(), HttpResponse.BodyHandlers.ofByteArray());
		Assertions.assertEquals(expectStatus, res.statusCode(), "status, range=" + range);
		Assertions.assertEquals(toExcl - from, res.body().length, "body length, range=" + range);
		Assertions.assertArrayEquals(java.util.Arrays.copyOfRange(requireNonNull(sendFileData), (int)from, (int)toExcl), res.body(),
				"body content, range=" + range);
		var actualRange = res.headers().firstValue("content-range");
		if (expectStatus == 206)
			Assertions.assertEquals("bytes " + from + "-" + (toExcl - 1) + "/1000", actualRange.orElse(""), range);
		else if (expectStatus == 416)
			Assertions.assertEquals("bytes */1000", actualRange.orElse(""), range);
		else
			Assertions.assertTrue(actualRange.isEmpty(), "no content-range expected: " + range);
	}

	@Test
	public void unverifiableIfRangeReturnsWholeFile() throws Exception {
		var modified = requireNonNull(sendFileTmp).lastModified() / 1000;
		rangeGet("bytes=100-", 200, 0, 1000, HttpServer.getDate(modified - 60).toString());
		rangeGet("bytes=1500-", 200, 0, 1000, HttpServer.getDate(modified - 60).toString());
		rangeGet("bytes=100-", 200, 0, 1000, "\"version\"");
		// 秒级时间戳无法区分同一秒内的多次改写。
		rangeGet("bytes=100-", 200, 0, 1000, HttpServer.getDate(modified).toString());
	}

	// N-4缺陷: sendFile把Range的to按exclusive处理（RFC 7233为inclusive闭区间右端点），
	// bytes=0-499只发499字节且Content-Range不匹配；to不截断到fsize-1；后缀bytes=-N解析错误。
	// RFC 7233状态码合规: 部分内容必须206（200语义为完整文件，严格客户端会把半截body当全量写坏本地文件）；
	// 不可满足范围必须416+Content-Range: bytes */fsize（客户端据此检测远端文件截断）；
	// 多段Range需multipart/byteranges（暂不支持），降级200全量；无Range不发Content-Range。
	@Test
	public void testSendFileRange() throws Exception {
		rangeGet("bytes=0-499", 206, 0, 500);
		rangeGet("bytes=100-199", 206, 100, 200);
		rangeGet("bytes=100-", 206, 100, 1000);
		rangeGet(null, 200, 0, 1000);
		rangeGet("bytes=0-999999", 206, 0, 1000);
		rangeGet("bytes=-300", 206, 700, 1000);
		rangeGet("bytes=1500-", 416, 0, 0);
		rangeGet("bytes=500-200", 416, 0, 0);
		rangeGet("bytes=0-99,200-299", 200, 0, 1000);
	}

	@Test
	public void testWebSocket() throws Exception {
		checkWebSocketClose(false, "/testWebSocket", "/testWebSocket");
	}

	@Test
	public void testWebSocketDelayedDemand() throws Exception {
		checkWebSocketClose(true, "/testWebSocketDelayed", "/testWebSocketDelayed");
	}

	@Test
	public void webSocketQueryAndEncodedPath() throws Exception {
		checkWebSocketClose(false, "/socket", "/socket?room=1");
		checkWebSocketClose(false, "/socket", "/%73ocket");
	}

	private static void checkWebSocketClose(boolean delayedDemand, String path, String target) throws Exception {
		var http = requireNonNull(server);
		var opened = new CompletableFuture<String>();
		var serverClosed = new CompletableFuture<Void>();
		http.addHandler(path, TransactionLevel.None, DispatchMode.Direct, new HttpWebSocketHandle() {
			@Override
			public void onOpen(HttpExchange x) {
				opened.complete(x.path());
			}

			@Override
			public void onText(HttpExchange x, String text) {
				x.sendWebSocket(text);
			}

			@Override
			public void onClose(HttpExchange x, int status, String reason) {
				x.channel().closeFuture().addListener(ignored -> serverClosed.complete(null));
			}
		});
		var text = new StringBuilder();
		var closed = new CompletableFuture<Integer>();
		var listener = new WebSocket.Listener() {
			@Override
			public @Nullable CompletionStage<?> onText(WebSocket ws, CharSequence data, boolean last) {
				text.append(data);
				if (last) {
					ws.sendClose(WebSocket.NORMAL_CLOSURE, "").whenComplete((ignored, error) -> {
						if (error != null)
							closed.completeExceptionally(error);
					});
					// 等服务端 TCP 连接关闭后才补充接收请求，客户端仍应读到 Close 帧。
					if (delayedDemand) {
						serverClosed.thenRun(() -> ws.request(1));
						return null;
					}
				}
				ws.request(1);
				return null;
			}

			@Override
			public @Nullable CompletionStage<?> onClose(WebSocket ws, int status, String reason) {
				closed.complete(status);
				return null;
			}

			@Override
			public void onError(WebSocket ws, Throwable ex) {
				closed.completeExceptionally(ex);
			}
		};
		var client = HttpClient.newHttpClient();
		try {
			var ws = client.newWebSocketBuilder().buildAsync(
					URI.create("ws://127.0.0.1:" + port + target), listener).get(10, TimeUnit.SECONDS);
			try {
				Assertions.assertEquals(path, opened.get(10, TimeUnit.SECONDS));
				ws.sendText("webSocketText", true).get(10, TimeUnit.SECONDS);
				Assertions.assertEquals(WebSocket.NORMAL_CLOSURE, closed.get(10, TimeUnit.SECONDS));
				Assertions.assertEquals("webSocketText", text.toString());
				serverClosed.get(10, TimeUnit.SECONDS);
			} finally {
				ws.abort();
			}
		} finally {
			client.shutdownNow();
			http.removeHandler(path);
		}
	}

	public static void main(String[] args) throws Exception {
		// ResourceLeakDetector.setLevel(ResourceLeakDetector.Level.PARANOID);
		Task.tryInitThreadPool();

		// 运行，用浏览器访问 127.0.0.1/hello;127.0.0.1/exp;127.0.0.1/404
		try (var netty = new Netty(); var http = new HttpServer(null)) {
			http.setCheckIdleInterval(1);
			http.setReadIdleTimeout(1);
			http.setWriteIdleTimeout(2);
			http.addFileHandler("/file/", ".", true);
			http.addHandler("/hello", // 显示一个文本结果。
					8192, TransactionLevel.Serializable, DispatchMode.Direct,
					(x) -> {
						var sb = new StringBuilder();
						var req = x.request();
						assert req != null;
						sb.append("remoteAddress: ").append(x.channel().remoteAddress()).append('\n');
						sb.append("method: ").append(req.method()).append("\n");
						sb.append("uri: ").append(req.uri()).append("\n");
						sb.append("protocolVersion: ").append(req.protocolVersion()).append("\n");
						sb.append("path: ").append(x.path()).append("\n");
						sb.append("query: ").append(x.query()).append("\n");
						sb.append("------\n");
						for (var e : x.queryMap().entrySet())
							sb.append(e.getKey()).append(": ").append(e.getValue()).append('\n');
						sb.append("------\n");
						for (var header : req.headers())
							sb.append(header.getKey()).append(": ").append(header.getValue()).append("\n");
						sb.append("------\n");
						for (var cookie : x.getCookieList()) {
							sb.append(cookie.name()).append(": ").append(cookie.value())
									.append(", domain=").append(cookie.domain())
									.append(", path=").append(cookie.path())
									.append(", maxAge=").append(cookie.maxAge())
									.append(", wrap=").append(cookie.wrap())
									.append(", isSecure=").append(cookie.isSecure())
									.append(", isHttpOnly=").append(cookie.isHttpOnly())
									.append('\n');
						}
						sb.append("------\n");
						sb.append("content.readableBytes: ").append(x.content().readableBytes()).append('\n');
						x.addCookie("SESSIONID", "1234"); // set-cookie: SESSIONID=1234
						x.sendPlainText(HttpResponseStatus.OK, sb.toString());
					});
			http.addHandler("/ex", // 抛异常
					8192, TransactionLevel.Serializable, DispatchMode.Direct,
					(x) -> {
						throw new UnsupportedOperationException();
					});
			http.addHandler("/stream", TransactionLevel.None, DispatchMode.Direct,
					(x, from, to, size) -> System.out.println("begin: from=" + from + ", to=" + to + ", size=" + size),
					(x, c) -> System.out.println("content: " + c.content().readableBytes()),
					x -> {
						System.out.println("end");
						var headers = new DefaultHttpHeaders();
						headers.add(HttpHeaderNames.CONTENT_TYPE, "text/plain; charset=utf-8");
						x.beginStream(HttpResponseStatus.OK, headers);
						trunkCount = 0;
						sendTrunk(x);
						/*
						try {
							Thread.sleep(2000);
						} catch (InterruptedException e) {
							throw new RuntimeException(e);
						}
						*/
					});
			var future = http.start(netty, 80);
			future.sync().channel().closeFuture().sync(); // 同步等待直到被停止
		}
	}

	private static int trunkCount;

	private static void sendTrunk(HttpExchange x) {
		trunkCount++;
		x.sendStream(("content " + trunkCount + "-").getBytes(StandardCharsets.UTF_8)).addListener(future -> {
			System.out.println("sent: " + trunkCount);
			if (future.isSuccess()) {
				if (trunkCount > 3)
					x.endStream();
				else
					sendTrunk(x);
				return;
			}
			System.out.println("error: " + Str.stacktrace(future.cause()));
			System.out.flush();
			x.closeConnectionNow();
		});
	}
}
/*
Nginx反向代理设置:
http {
    ......
    upstream keepalive-upstream {
        server 127.0.0.1:80;
        keepalive 64;
    }
    server {
        ......
        location /hello {
            proxy_pass http://keepalive-upstream;
            proxy_http_version 1.1;
            proxy_set_header Host $host;
            proxy_set_header X-Real-IP $remote_addr;
            proxy_set_header X-Real-Port $remote_port;
        }
    }
}
*/
