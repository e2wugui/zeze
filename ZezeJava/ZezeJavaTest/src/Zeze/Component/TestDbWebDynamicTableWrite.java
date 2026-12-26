package Zeze.Component;

import static java.util.Objects.requireNonNull;

import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.Set;
import Zeze.Application;
import Zeze.Net.Binary;
import Zeze.Netty.HttpExchange;
import Zeze.Netty.HttpServer;
import Zeze.Transaction.Procedure;
import Zeze.Transaction.TableDynamic;
import Zeze.Transaction.TableX;
import Zeze.Util.Json;
import Zeze.Util.Task;
import demo.Module1.tAutoKeyRandom;
import demo.Module1.BValue;
import demo.Module1.tCollectionWorkload;
import harness.Fast;
import io.netty.buffer.Unpooled;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.handler.codec.http.DefaultHttpRequest;
import io.netty.handler.codec.http.FullHttpResponse;
import io.netty.handler.codec.http.HttpMethod;
import io.netty.handler.codec.http.HttpResponseStatus;
import io.netty.handler.codec.http.HttpVersion;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

/** 真实 PutRecord servlet、Memory 事务和 Netty 响应；每个 Application 独立发号及库 URL。 */
@Fast
public class TestDbWebDynamicTableWrite {
	private static final String TOKEN = "dynamic-table-write-token";

	private static final class Env implements AutoCloseable {
		final Application app;
		final DbWeb web = new DbWeb(TOKEN);
		final tCollectionWorkload generated = new tCollectionWorkload();
		final tAutoKeyRandom binary = new tAutoKeyRandom();
		final HttpServer server;

		Env() throws Exception {
			Task.tryInitThreadPool();
			var conf = TakeoverTestEnv.newConf("off", 600_000, 600_000);
			app = new Application("DbWebDynamicTableWrite." + conf.getServerId(), conf);
			app.addTable("", generated);
			app.addTable("", binary);
			app.start();
			web.Initialize(new TakeoverTestEnv.TestAppBase(app));
			server = new HttpServer(app);
		}

		@Override
		public void close() throws Exception {
			server.close();
			app.stop();
		}
	}

	private static final class Exchange extends HttpExchange {
		Exchange(HttpServer server, EmbeddedChannel channel, String tableName) {
			this(server, channel, "PutRecord?t=" + tableName + "&k=17", "{int_1:42,string3:\"from-web\"}");
		}

		Exchange(HttpServer server, EmbeddedChannel channel, String query, String body) {
			super(server, channel.pipeline().firstContext());
			var req = new DefaultHttpRequest(HttpVersion.HTTP_1_1, HttpMethod.POST, "/Zeze/Builtin/DbWeb/" + query);
			req.headers().set("X-Zeze-Token", TOKEN);
			request = req;
			addContent(Unpooled.copiedBuffer(body, StandardCharsets.UTF_8));
		}
	}

	private static String request(Env env, String action, String query) {
		var channel = new EmbeddedChannel(new ChannelInboundHandlerAdapter());
		var exchange = new Exchange(env.server, channel, action + "?t=" + env.binary.getName() + "&" + query, "{V1:42}");
		try {
			switch (action) {
			case "WalkTable" -> env.web.OnServletWalkTable(exchange);
			case "GetValue" -> env.web.OnServletGetValue(exchange);
			case "PutRecord", "DeleteRecord" -> Assertions.assertEquals(0, env.app.newProcedure(() -> {
				if (action.equals("PutRecord"))
					env.web.OnServletPutRecord(exchange);
				else
					env.web.OnServletDeleteRecord(exchange);
				return 0;
			}, action).call());
			default -> throw new AssertionError(action);
			}
			channel.runPendingTasks();
			FullHttpResponse response = requireNonNull(channel.readOutbound());
			try {
				var body = response.content().toString(StandardCharsets.UTF_8);
				Assertions.assertEquals(HttpResponseStatus.OK, response.status(), body);
				return body;
			} finally {
				response.release();
			}
		} finally {
			exchange.closeConnectionNow();
			channel.finishAndReleaseAll();
		}
	}

	@Test
	void binaryKeysRoundTripAcrossPagesAndWrites() throws Exception {
		try (var env = new Env()) {
			var a = new byte[128];
			var b = a.clone();
			b[64] = -1;
			Assertions.assertEquals(0, env.app.newProcedure(() -> {
				for (var key : Set.of(Binary.Empty, new Binary("A"), new Binary("41"), new Binary("hex:41"),
						new Binary(a), new Binary(b)))
					env.binary.put(key, new demo.Bean1(7));
				return 0;
			}, "seed").call());
			env.app.checkpointRun();
			var seen = new HashSet<String>();
			var cursor = "";
			while (true) {
				var body = request(env, "WalkTable", "binaryKey=hex&n=1&k=" + cursor);
				var page = requireNonNull(Json.parse(body, DbWeb.WalkTableResult.class));
				cursor = requireNonNull(page.keys).getFirst();
				Assertions.assertTrue(seen.add(cursor));
				if (!page.hasMore)
					break;
			}
			Assertions.assertEquals(Set.of("hex:", "hex:41", "hex:3431", "hex:6865783a3431", "hex:" + HexFormat.of().formatHex(a),
					"hex:" + HexFormat.of().formatHex(b)), seen);
			var key = "binaryKey=hex&k=hex%3A41";
			request(env, "PutRecord", key);
			Assertions.assertEquals(42, requireNonNull(Json.parse(request(env, "GetValue", key), demo.Bean1.class)).getV1());
			Assertions.assertEquals(42, requireNonNull(env.binary.selectDirty(new Binary("A"))).getV1());
			request(env, "DeleteRecord", key);
			Assertions.assertEquals("null", request(env, "GetValue", key));
			Assertions.assertNull(env.binary.selectDirty(new Binary("A")));
			for (var legacy : Set.of("k=41", "k=hex%3A41"))
				Assertions.assertEquals(7, requireNonNull(Json.parse(request(env, "GetValue", legacy), demo.Bean1.class)).getV1());
		}
	}

	private static void assertPutRecord(Env env, TableX<Long, BValue> table) {
		var channel = new EmbeddedChannel(new ChannelInboundHandlerAdapter());
		var exchange = new Exchange(env.server, channel, table.getName());
		try {
			// 与生成 servlet 的 TransactionLevel.Serializable 分发使用相同的真实事务边界。
			Assertions.assertEquals(Procedure.Success, env.app.newProcedure(() -> {
				env.web.OnServletPutRecord(exchange);
				return Procedure.Success;
			}, "DbWebDynamicTableWrite.put").call());
			channel.runPendingTasks();
			FullHttpResponse response = channel.readOutbound();
			Assertions.assertNotNull(response);
			try {
				Assertions.assertEquals(HttpResponseStatus.OK, response.status(),
						response.content().toString(StandardCharsets.UTF_8));
				Assertions.assertEquals("PutRecord done!", response.content().toString(StandardCharsets.UTF_8));
			} finally {
				response.release();
			}
			// HTTP 成功必须对应已提交记录，不能仅检查解析类型或响应状态。
			Assertions.assertEquals(Procedure.Success, env.app.newProcedure(() -> {
				var value = requireNonNull(table.get(17L));
				Assertions.assertEquals(42, value.getInt_1());
				Assertions.assertEquals("from-web", value.getString3());
				return Procedure.Success;
			}, "DbWebDynamicTableWrite.read").call());
		} finally {
			exchange.closeConnectionNow();
			channel.finishAndReleaseAll();
		}
	}

	@Test
	public void testWritesDynamicTableThroughServlet() throws Exception {
		try (var env = new Env()) {
			var dynamic = new TableDynamic<>(env.app, "DbWebDynamicTableWrite_dynamic", env.generated);
			assertPutRecord(env, dynamic);
		}
	}

	@Test
	public void testWritesGeneratedTableThroughServlet() throws Exception {
		try (var env = new Env()) {
			assertPutRecord(env, env.generated);
		}
	}
}
