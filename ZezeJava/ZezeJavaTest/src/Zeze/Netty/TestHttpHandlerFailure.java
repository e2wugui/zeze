package Zeze.Netty;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import Zeze.Transaction.DispatchMode;
import Zeze.Transaction.TransactionLevel;
import Zeze.Util.Task;
import Zeze.Util.TaskSpec;
import harness.Fast;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.handler.codec.http.DefaultFullHttpRequest;
import io.netty.handler.codec.http.DefaultHttpHeaders;
import io.netty.handler.codec.http.HttpMethod;
import io.netty.handler.codec.http.HttpResponse;
import io.netty.handler.codec.http.HttpResponseStatus;
import io.netty.handler.codec.http.HttpVersion;
import io.netty.util.ReferenceCountUtil;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

@Fast
public class TestHttpHandlerFailure {
	private static void request(EmbeddedChannel channel, String path) {
		channel.writeInbound(new DefaultFullHttpRequest(HttpVersion.HTTP_1_1, HttpMethod.GET, path));
	}

	private static List<Integer> statuses(EmbeddedChannel channel) {
		var result = new ArrayList<Integer>();
		for (Object msg; (msg = channel.readOutbound()) != null; ) {
			if (msg instanceof HttpResponse response)
				result.add(response.status().code());
			ReferenceCountUtil.release(msg);
		}
		return result;
	}

	@Test
	public void failedRequestKeepsResponseSlot() throws Exception {
		for (var mode : List.of(DispatchMode.Direct, DispatchMode.Normal)) {
			Task.tryInitThreadPool();
			var server = new HttpServer();
			server.addHandler("/fail", 0, TransactionLevel.None, mode, x -> {
				throw new IllegalStateException("expected");
			});
			server.addHandler("/sent", 0, TransactionLevel.None, mode, x -> {
				x.sendPlainText(HttpResponseStatus.ACCEPTED, "sent");
				throw new IllegalStateException("expected");
			});
			server.addHandler("/ok", 0, TransactionLevel.None, mode, x -> x.sendPlainText(HttpResponseStatus.OK, "ok"));
			var channel = new EmbeddedChannel(server);
			try {
				var ready = new CountDownLatch(1);
				if (mode == DispatchMode.Normal)
					TaskSpec.ofAction(() -> Assertions.assertTrue(ready.await(5, TimeUnit.SECONDS)))
							.executeOneByOne(channel.id(), server.task11Executor);
				request(channel, "/fail");
				request(channel, "/sent");
				request(channel, "/ok");
				ready.countDown();
				var done = new CountDownLatch(1);
				TaskSpec.ofAction(done::countDown).executeOneByOne(channel.id(), server.task11Executor);
				Assertions.assertTrue(done.await(5, TimeUnit.SECONDS));
				channel.runPendingTasks();
				Assertions.assertEquals(List.of(500, 202, 200), statuses(channel), mode.name());
			} finally {
				channel.finishAndReleaseAll();
				server.close();
			}
		}
	}

	@Test
	public void failureAfterQueuedStreamHeadersClosesConnection() {
		Task.tryInitThreadPool();
		var server = new HttpServer();
		server.addHandler("/pending", 0, TransactionLevel.None, DispatchMode.Direct, HttpExchange::detach);
		server.addHandler("/partial", 0, TransactionLevel.None, DispatchMode.Direct, x -> {
			x.beginStream(HttpResponseStatus.OK, new DefaultHttpHeaders());
			throw new IllegalStateException("expected");
		});
		var channel = new EmbeddedChannel(server);
		try {
			request(channel, "/pending");
			request(channel, "/partial");
			channel.runPendingTasks();
			Assertions.assertFalse(channel.isActive());
			Assertions.assertTrue(statuses(channel).isEmpty());
		} finally {
			channel.finishAndReleaseAll();
			server.close();
		}
	}
}
