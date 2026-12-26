package Zeze.Netty;

import java.net.InetAddress;
import java.net.ServerSocket;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import io.netty.channel.ChannelFuture;
import Zeze.Netty.HttpServer;
import Zeze.Netty.Netty;
import harness.Fast;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

/**
 * FND4-39 回归：HttpServer.start先注册scheduler后bind。
 * bind同步失败时scheduler已非null残留，再次start抛
 * IllegalStateException("already started")（服务器无法重试启动），
 * 且每5秒的checkTimeout任务对空channels永久空转。修复：scheduler注册
 * 移到bind之后，bind同步失败不产生半启动态。
 * 使用超出范围的端口保证全平台确定性同步失败。
 */
@Fast
public class TestHttpServerStartRollback {
	@Test
	public void failedBindCanBeRetriedBeforeItsListenerRuns() throws Exception {
		Zeze.Util.Task.tryInitThreadPool();
		try (var netty = new FixtureNetty(); var http = new HttpServer();
				var occupied = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
			var first = http.start(netty, "127.0.0.1", occupied.getLocalPort());
			var cleaned = new CountDownLatch(1);
			first.addListener(ignored -> cleaned.countDown());
			Assertions.assertTrue(cleaned.await(10, TimeUnit.SECONDS));
			Assertions.assertFalse(first.isSuccess());
			Assertions.assertNull(http.getChannelFuture());
			Assertions.assertNull(http.scheduler);

			var release = new CountDownLatch(1);
			var loop = netty.getEventLoopGroup().next();
			loop.submit(() -> release.await(10, TimeUnit.SECONDS));
			ChannelFuture retry;
			http.lock();
			try {
				var failed = http.start(netty, "127.0.0.1", occupied.getLocalPort());
				var original = http.scheduler;
				Assertions.assertNotNull(original);
				release.countDown();
				Assertions.assertTrue(failed.await(10, TimeUnit.SECONDS));
				Assertions.assertFalse(failed.isSuccess());
				retry = http.start(netty, "127.0.0.1", 0);
				Assertions.assertTrue(original.isCancelled());
			} finally {
				release.countDown();
				http.unlock();
			}
			retry.get(10, TimeUnit.SECONDS);
			loop.submit(() -> { }).get(10, TimeUnit.SECONDS);
			Assertions.assertSame(retry, http.getChannelFuture());
			Assertions.assertNotNull(http.scheduler);
			Assertions.assertFalse(http.scheduler.isDone());
			Assertions.assertThrows(IllegalStateException.class, () -> http.start(netty, 0));
		}
	}

	@Test
	public void testBindSyncFailNotHalfStarted() throws Exception {
		Zeze.Util.Task.tryInitThreadPool();
		try (var netty = new FixtureNetty(); var http = new HttpServer(null)) {
			// 非法端口：AbstractBootstrap.bind(int)构造new InetSocketAddress(65536)时
			// 同步抛IllegalArgumentException（不依赖host解析——本Netty版本的
			// bind(String,int)不做同步DNS解析）。
			Assertions.assertThrows(IllegalArgumentException.class, () -> http.start(netty, null, 65536),
					"非法端口必须同步失败");

			http.addHandler("/ready", 0, Zeze.Transaction.TransactionLevel.None, Zeze.Transaction.DispatchMode.Direct,
					x -> x.sendPlainText(io.netty.handler.codec.http.HttpResponseStatus.OK, "ready"));
			http.start(netty, 0).sync();
			try (var client = java.net.http.HttpClient.newHttpClient()) {
				var uri = java.net.URI.create("http://127.0.0.1:" + http.getPort() + "/ready");
				var request = java.net.http.HttpRequest.newBuilder(uri).timeout(java.time.Duration.ofSeconds(10)).build();
				var response = client.send(request, java.net.http.HttpResponse.BodyHandlers.ofString());
				Assertions.assertEquals(200, response.statusCode());
				Assertions.assertEquals("ready", response.body());
			}
		}
	}
}
