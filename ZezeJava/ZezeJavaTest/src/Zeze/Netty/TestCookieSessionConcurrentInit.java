package Zeze.Netty;

import org.jspecify.annotations.Nullable;


import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.atomic.AtomicReferenceArray;
import java.util.concurrent.CountDownLatch;
import demo.App;
import Zeze.Netty.HttpExchange;
import Zeze.Netty.HttpSession;
import Zeze.Transaction.DispatchMode;
import Zeze.Transaction.TransactionLevel;
import Zeze.Util.Task;
import io.netty.handler.codec.http.HttpResponseStatus;
import org.junit.jupiter.api.Assertions;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

/**
 * FND11 net-06回归：getCookieSession的cookieSession字段为无同步check-then-act——
 * handler内detach后（文档明示"任意线程、任意时机"合法）多线程并发首调，双双观察到null
 * 各自建会话：DB多出一行冗余会话、响应携带两条互异Set-Cookie、字段后写覆盖先写
 * （线程A写的properties与客户端最终持有的cookie不一致）。
 * 修复后volatile+锁双检：会话只建一次、Set-Cookie只发一条、并发调用拿到同一实例。
 * 依赖demo.App的数据库环境（integrationTest，不标@Fast）。
 */
public class TestCookieSessionConcurrentInit {
	private static final String Path = "/concurrentCookieSession";

	private static void onRequest(HttpExchange x) throws Exception {
		var workers = new Thread[2];
		var barrier = new CyclicBarrier(2);
		var done = new CountDownLatch(2);
		var results = new AtomicReferenceArray<HttpSession.@Nullable CookieSession>(2);
		var failure = new AtomicReferenceArray<@Nullable Throwable>(2);
		for (int i = 0; i < 2; i++) {
			var idx = i;
			workers[i] = new Thread(() -> {
				try {
					//noinspection ResultOfMethodCallIgnored
					barrier.await(10, java.util.concurrent.TimeUnit.SECONDS);
					results.set(idx, x.getCookieSession());
				} catch (Throwable e) {
					failure.set(idx, e);
				} finally {
					done.countDown();
				}
			}, "cookie-session-" + idx);
			workers[i].setDaemon(true);
			workers[i].start();
		}
		try {
			Assertions.assertTrue(done.await(15, TimeUnit.SECONDS), "并发首调必须完成");
		} finally {
			if (done.getCount() != 0)
				for (var worker : workers)
					worker.interrupt();
			for (var worker : workers) {
				worker.join(1000);
				Assertions.assertFalse(worker.isAlive(), worker.getName());
			}
		}
		for (int i = 0; i < 2; i++)
			if (failure.get(i) != null)
				throw new AssertionError("并发首调线程" + i + "异常", failure.get(i));
		Assertions.assertSame(results.get(0), results.get(1), "并发首调必须拿到同一CookieSession实例");
		Assertions.assertNotNull(results.get(0));
		x.close(x.sendPlainText(HttpResponseStatus.OK, "done"));
	}

	@Test
	public void testConcurrentFirstInitSingleSession() throws Exception {
		Task.tryInitThreadPool();
		var app = App.getInstance();
		app.Start();
		var server = app.getHttpServer();
		var handled = new CompletableFuture<Void>();
		server.addHandler(Path, 8192, TransactionLevel.Serializable, DispatchMode.Normal, x -> {
			x.detach();
			try {
				onRequest(x);
				handled.complete(null);
			} catch (Throwable error) {
				handled.completeExceptionally(error);
				x.closeConnectionNow();
			}
		});
		try (var client = HttpClient.newHttpClient()) {
			var uri = URI.create("http://127.0.0.1:" + server.getPort() + Path);
			var request = HttpRequest.newBuilder(uri).timeout(java.time.Duration.ofSeconds(20)).build();
			var response = client.sendAsync(request, HttpResponse.BodyHandlers.ofString());
			handled.get(20, TimeUnit.SECONDS);
			var res = response.get(20, TimeUnit.SECONDS);
			Assertions.assertEquals(200, res.statusCode(), "body=" + res.body());
			Assertions.assertEquals("done", res.body());
			Assertions.assertEquals(1, res.headers().allValues("set-cookie").size());
		} finally {
			server.removeHandler(Path);
		}
	}
}
