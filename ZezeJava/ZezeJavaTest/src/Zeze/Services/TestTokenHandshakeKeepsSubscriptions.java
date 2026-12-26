package Zeze.Services;

import java.net.SocketAddress;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import Zeze.Builtin.Token.BNewTokenArg;
import Zeze.Builtin.Token.NewToken;
import Zeze.Builtin.Token.SubTopic;
import Zeze.Builtin.Token.UnsubTopic;
import Zeze.Config;
import Zeze.Net.AsyncSocket;
import Zeze.Net.Connector;
import Zeze.Net.Protocol;
import Zeze.Net.Service;
import Zeze.Util.Task;
import Zeze.Util.TimeThrottle;
import harness.Fast;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertEquals;

@Fast
public class TestTokenHandshakeKeepsSubscriptions {
	@Test
	void ttlStartsAfterRandomGenerationAndOverflowDoesNotInsertAToken() throws Exception {
		var token = new Token();
		var randomFinished = new AtomicLong();
		var random = Token.class.getDeclaredField("tokenRandom");
		random.setAccessible(true);
		random.set(token, new Random() {
			@Override
			public void nextBytes(byte[] bytes) {
				// 必须跨过至少一个可见毫秒刻度，避免创建时间与随机生成前的时刻碰巧相同。
				var entered = System.currentTimeMillis();
				var deadline = System.nanoTime() + 1_000_000_000L;
				while (System.currentTimeMillis() <= entered) {
					assertTrue(System.nanoTime() < deadline, "系统时钟未推进");
					java.util.concurrent.locks.LockSupport.parkNanos(100_000);
				}
				super.nextBytes(bytes);
				randomFinished.set(System.currentTimeMillis());
			}
		});
		var issue = Token.class.getDeclaredMethod("newTokenLocked", NewToken.class);
		issue.setAccessible(true);
		var socket = new Socket(new Token.TokenServer(new Config()));
		var request = new NewToken(new BNewTokenArg.Data(null, 1));
		request.setSender(socket);
		issue.invoke(token, request);
		assertEquals(0, request.getResultCode());
		var table = Token.class.getDeclaredField("tokenMap");
		table.setAccessible(true);
		var tokens = (Map<?, ?>)table.get(token);
		var state = tokens.get(request.Result.getToken());
		var created = state.getClass().getDeclaredField("createTime");
		var expires = state.getClass().getDeclaredField("endTime");
		created.setAccessible(true);
		expires.setAccessible(true);
		assertTrue(randomFinished.get() > 0);
		assertTrue(created.getLong(state) >= randomFinished.get());
		assertEquals(1, expires.getLong(state) - created.getLong(state));

		var overflow = new NewToken(new BNewTokenArg.Data(null, Long.MAX_VALUE));
		overflow.setSender(socket);
		issue.invoke(token, overflow);
		assertEquals(-1, overflow.getResultCode());
		assertEquals(1, tokens.size());
	}

	@Test
	void repeatedCompletionKeepsSessionAndDisposalRemovesItsTopics() throws Exception {
		var server = new Token.TokenServer(new Config());
		var socket = new Socket(server);
		server.OnHandshakeDone(socket);
		var session = socket.getUserState();
		var subscribe = Token.TokenServer.class.getDeclaredMethod("subTopic", session.getClass(), String.class);
		subscribe.setAccessible(true);
		assertTrue((boolean)subscribe.invoke(server, session, "retained-topic"));
		server.OnHandshakeDone(socket);
		assertSame(session, socket.getUserState(), "重复完成握手不能遗失持有订阅的会话");
		assertTrue(socket.isHandshakeDone());
		server.OnSocketDisposed(socket);
		var topics = Token.TokenServer.class.getDeclaredField("topicMap");
		topics.setAccessible(true);
		assertTrue(((Map<?, ?>)topics.get(server)).isEmpty(), "销毁连接后必须移除全部订阅");
	}

	@Test
	void replayAndUnsubscribeReachTheConnectionInOrder() throws Exception {
		Task.tryInitThreadPool();
		var client = new Token.TokenClient(new Config());
		var connector = new Connector("127.0.0.1", 0, false);
		var owner = Token.TokenClient.class.getDeclaredField("connector");
		owner.setAccessible(true);
		owner.set(client, connector);
		var socket = Connector.class.getDeclaredField("socket");
		socket.setAccessible(true);
		socket.set(connector, new Socket(client));
		var captured = new CompletableFuture<Void>();
		var resume = new CompletableFuture<Void>();
		var operations = new CopyOnWriteArrayList<String>();
		var reconnect = new Socket(client) {
			@Override
			public boolean Send(Protocol<?> p) {
				if (p instanceof SubTopic sub) {
					captured.complete(null);
					resume.orTimeout(10, TimeUnit.SECONDS).join();
					operations.add("+" + sub.Argument.getTopic());
				} else if (p instanceof UnsubTopic unsub)
					operations.add("-" + unsub.Argument.getTopic());
				return true;
			}
		};
		try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
			client.subTopic("topic");
			socket.set(connector, reconnect);
			var handshake = executor.submit(() -> {
				client.OnHandshakeDone(reconnect);
				return null;
			});
			captured.get(5, TimeUnit.SECONDS);
			var remove = new FutureTask<>(() -> client.unsubTopic("topic", rpc -> 0L));
			var thread = Thread.ofPlatform().start(remove);
			try {
				var deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
				while (!remove.isDone() && thread.getState() != Thread.State.BLOCKED) {
					assertTrue(System.nanoTime() < deadline);
					Thread.yield();
				}
			} finally {
				resume.complete(null);
			}
			handshake.get(5, TimeUnit.SECONDS);
			assertTrue(remove.get(5, TimeUnit.SECONDS));
			client.OnHandshakeDone(reconnect);
			assertEquals(List.of("+topic", "-topic"), operations);
		} finally {
			client.stop();
		}
	}

	private static class Socket extends AsyncSocket {
		Socket(Service service) {
			super(service);
		}

		@Override
		public Type getType() {
			return Type.eServer;
		}

		@Override
		protected void doClose(@Nullable Throwable error, boolean gracefully) {
		}

		@Override
		public boolean Send(byte[] bytes, int offset, int length) {
			return true;
		}

		@Override
		public @Nullable TimeThrottle getTimeThrottle() {
			return null;
		}

		@Override
		public @Nullable SocketAddress getRemoteAddress() {
			return null;
		}
	}
}
