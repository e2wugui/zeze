package Zeze.Netty;

import static java.util.Objects.requireNonNull;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import demo.App;
import Zeze.Netty.HttpExchange;
import Zeze.Transaction.DispatchMode;
import Zeze.Transaction.Transaction;
import Zeze.Transaction.TransactionLevel;
import Zeze.Util.Task;
import io.netty.handler.codec.http.HttpResponseStatus;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * FND-N2-7回归:HttpSession.getCookieSession原由channelRead在EventLoop线程同步执行DB事务
 * (表缓存miss时读盘/乐观锁redo循环都发生在IO线程,DB抖动期间该EventLoop上所有连接停摆)。
 * 修复后session初始化延迟到用户handler首次调用HttpExchange.getCookieSession()时执行:
 * Normal派发的handler运行在池线程的事务里,session表访问同事务完成,不再触碰EventLoop。
 * 本测试依赖demo.App的数据库环境,耗时较长,不标@Fast(integrationTest)。
 */
public class TestHttpSessionLazyInit {
	private static final String Path = "/testLazyCookieSession";

	@BeforeAll
	public static void setUp() throws Exception {
		Task.tryInitThreadPool();
		var app = App.getInstance();
		app.Start();
		// Normal派发(默认):handler在oneByOne队列的池线程事务里执行
		requireNonNull(app.HttpServer).addHandler(Path, 8192, TransactionLevel.Serializable, DispatchMode.Normal,
				TestHttpSessionLazyInit::onRequest);
		app.getHttpServer().addHandler(Path + "/unused", 8192, TransactionLevel.Serializable, DispatchMode.Normal,
				TestHttpSessionLazyInit::onRequest);
	}

	@org.junit.jupiter.api.AfterAll
	public static void removeRoutes() {
		var server = App.getInstance().getHttpServer();
		server.removeHandler(Path);
		server.removeHandler(Path + "/unused");
	}

	private static void onRequest(HttpExchange x) throws Exception {
		if (x.path().equals(Path + "/unused")) {
			x.sendPlainText(HttpResponseStatus.OK, "unused");
			return;
		}
		Assertions.assertFalse(x.channel().eventLoop().inEventLoop());
		var transaction = Transaction.getCurrent();
		Assertions.assertNotNull(transaction);
		var cs = x.getCookieSession(); // lazy初始化:应发生在当前(池)线程的当前事务内
		Assertions.assertFalse(x.channel().eventLoop().inEventLoop(),
				"session init must not run on the channel EventLoop");
		Assertions.assertSame(transaction, Transaction.getCurrent(), "session init should join the caller transaction");
		var old = requireNonNull(cs).getProperty("count");
		var count = old == null ? 0 : Integer.parseInt(old);
		cs.setProperty("count", String.valueOf(count + 1));
		x.sendPlainText(HttpResponseStatus.OK, String.valueOf(count));
	}

	@Test
	public void testLazyCookieSession() throws Exception {
		var server = App.getInstance().getHttpServer();
		var uri = URI.create("http://127.0.0.1:" + server.getPort() + Path + "/unused");
		try (var client = HttpClient.newHttpClient()) {
			var request = HttpRequest.newBuilder(uri).timeout(java.time.Duration.ofSeconds(10)).build();
			var unused = client.send(request, HttpResponse.BodyHandlers.ofString());
			Assertions.assertEquals(200, unused.statusCode());
			Assertions.assertEquals("unused", unused.body());
			Assertions.assertTrue(unused.headers().allValues("set-cookie").isEmpty());
		}
		TestHttpSessionCookie.assertSessionRoundTrip(Path);
	}
}
