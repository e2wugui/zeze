package Zeze.Net;

import static java.util.Objects.requireNonNull;

import java.io.IOException;
import java.net.InetAddress;
import java.net.SocketAddress;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.CompletableFuture;
import Zeze.Net.AsyncSocket;
import Zeze.Net.Connector;
import Zeze.Net.Service;
import Zeze.Net.TcpSocket;
import Zeze.Util.Task;
import Zeze.Util.TimeThrottle;
import harness.Fast;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

/**
 * FND8-52回归（异步建连改造后重写）：属主校验收缩为socket==so——所有权随构造同步发布，
 * socket!=so必为stale回调（stop已置null或已被新一代取代），无力改写连接器状态。
 */
@Fast
public class TestConnectorConnectedOwnerCheck {

	/** 最小AsyncSocket桩：OnSocketConnected只读连接器状态，不触达传输。 */
	private static final class StubSocket extends AsyncSocket {
		StubSocket(Service service) {
			super(service);
		}

		@Override
		public Type getType() {
			return Type.eClient;
		}

		@Override
		public @Nullable SocketAddress getRemoteAddress() {
			return null;
		}

		@Override
		public @Nullable TimeThrottle getTimeThrottle() {
			return null;
		}

		@Override
		protected void doClose(@Nullable Throwable ex, boolean gracefully) {
	}

		@Override
		public boolean Send(byte [] bytes, int offset, int length) {
			return true;
		}
	}

	@Test
	public void failedAttemptsPreserveContinuousBrokenPeriod() throws Exception {
		var service = new Service("broken.period") {
			@Override
			public AsyncSocket newWebsocketClient(String url, @Nullable Object state, @Nullable Connector owner) {
				return new StubSocket(this);
			}
		};
		var connector = new Connector(false, "ws://localhost/");
		connector.SetService(service);
		var brokenTime = Connector.class.getDeclaredField("brokenTime");
		brokenTime.setAccessible(true);
		try {
			brokenTime.setLong(connector, System.currentTimeMillis() - 60_000);
			for (int i = 0; i < 2; i++) {
				connector.start();
				var failed = requireNonNull(connector.getSocket());
				failed.close();
				connector.OnSocketClose(failed, null);
				Assertions.assertTrue(connector.checkBrokenTimeout(30_000));
			}
			for (boolean manual : new boolean[]{false, true}) {
				connector.start();
				var connected = requireNonNull(connector.getSocket());
				connector.OnSocketConnected(connected);
				Assertions.assertTrue(connector.isConnected());
				brokenTime.setLong(connector, System.currentTimeMillis() - 60_000);
				Assertions.assertFalse(connector.checkBrokenTimeout(30_000));
				if (manual)
					connector.stop();
				else {
					connected.close();
					connector.OnSocketClose(connected, null);
				}
				Assertions.assertFalse(connector.isConnected());
				Assertions.assertFalse(connector.checkBrokenTimeout(30_000));
			}
		} finally {
			connector.stop();
			service.stop();
		}
	}

	@Test
	public void synchronousWebsocketFailureRetriesOnce() throws Exception {
		Task.tryInitThreadPool();
		var connector = new Connector(true, "ws://localhost/");
		connector.setInitialReconnectDelay(60_000);
		var service = new Service("synchronous.failure") {
			final StubSocket failed = new StubSocket(this);
			final StubSocket next = new StubSocket(this);

			@Override
			public AsyncSocket newWebsocketClient(String url, @Nullable Object state, @Nullable Connector owner) {
				if (failed.isClosed())
					return next;
				failed.close();
				try {
					requireNonNull(owner).OnSocketClose(failed, new IOException("synchronous failure"));
				} catch (Exception e) {
					throw new AssertionError(e);
				}
				return failed;
			}
		};
		connector.SetService(service);
		try {
			connector.start();
			Assertions.assertNull(connector.getSocket());
			var task = Connector.class.getDeclaredField("reconnectTask");
			task.setAccessible(true);
			var retry = (java.util.concurrent.Future<?>)requireNonNull(task.get(connector));
			connector.OnSocketClose(service.failed, null);
			Assertions.assertSame(retry, task.get(connector));
			harness.ScheduledActions.firePending(retry);
			Assertions.assertSame(service.next, connector.getSocket());
			connector.OnSocketClose(service.failed, null);
			Assertions.assertSame(service.next, connector.getSocket());
			service.next.close();
			connector.OnSocketClose(service.next, null);
			var pending = (java.util.concurrent.Future<?>)requireNonNull(task.get(connector));
			connector.stop();
			Assertions.assertTrue(pending.isCancelled());
		} finally {
			connector.stop();
			service.stop();
		}
	}

	/** resolveAddress接缝设门的Service：门住DNS解析，保持连接器处于pending建连窗口。 */
	private static final class GatedResolveService extends Service {
		final CountDownLatch entered = new CountDownLatch(1);
		final CountDownLatch release = new CountDownLatch(1);
		final CompletableFuture<InetAddress> resolved = new CompletableFuture<>();
		final CompletableFuture<AsyncSocket> disposed = new CompletableFuture<>();

		GatedResolveService(String name) {
			super(name);
		}

		@Override
		protected InetAddress resolveAddress(@Nullable String hostNameOrAddress) throws IOException {
			entered.countDown();
			try {
				if (!release.await(15, TimeUnit.SECONDS))
					throw new IOException("resolver gate timeout");
				var address = super.resolveAddress(hostNameOrAddress);
				resolved.complete(address);
				return address;
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
				resolved.completeExceptionally(e);
				throw new IOException(e);
			} catch (IOException e) {
				resolved.completeExceptionally(e);
				throw e;
			}
		}

		@Override
		public void OnSocketDisposed(AsyncSocket socket) throws Exception {
			super.OnSocketDisposed(socket);
			disposed.complete(socket);
		}
	}

	private static void await(String what, int timeoutMillis, java.util.function.BooleanSupplier cond)
			throws InterruptedException {
		long deadline = System.currentTimeMillis() + timeoutMillis;
		while (!cond.getAsBoolean()) {
			Assertions.assertTrue(System.currentTimeMillis() < deadline, "timeout waiting: " + what);
			//noinspection BusyWait
			Thread.sleep(5);
		}
	}

	// stop废弃pending在途连接后，迟到的OnSocketConnected不得置isConnected（误置后无人纠正）
	@Test
	public void testStaleConnectedAfterStopRejected() throws Exception {
		Task.tryInitThreadPool();
		var server = new Service("owner-check.server");
		var client = new GatedResolveService("owner-check.client");
		Connector connector = null;
		try {
			var listen = (TcpSocket)server.newServerSocket("127.0.0.1", 0, null);
			int port = requireNonNull(listen.getLocalInet()).getPort();
			connector = new Connector("127.0.0.1", port, true);
			connector.SetService(client);

			// start立即返回，socket已发布，解析被门住
			connector.start();
			Assertions.assertTrue(client.entered.await(10, TimeUnit.SECONDS), "resolve not entered");
			AsyncSocket pending = connector.getSocket();
			Assertions.assertNotNull(pending, "所有权须随构造同步发布");
			Assertions.assertFalse(connector.isConnected());

			connector.stop(); // 句柄直接close
			// 废弃连接的迟到回调 + 任意非owner桩：均拒绝
			connector.OnSocketConnected(pending);
			Assertions.assertFalse(connector.isConnected(), "被stop废弃的stale连接不得置isConnected=true");
			connector.OnSocketConnected(new StubSocket(client));
			Assertions.assertFalse(connector.isConnected(), "非owner的stale回调不得置isConnected=true");

			client.release.countDown(); // resolver醒来见isClosed放弃
			client.resolved.get(15, TimeUnit.SECONDS);
			Assertions.assertSame(pending, client.disposed.get(15, TimeUnit.SECONDS));
			Assertions.assertTrue(pending.isClosed());
			Assertions.assertNull(connector.getSocket());
			Assertions.assertFalse(connector.isConnected(), "回收后isConnected仍须为false");
		} finally {
			if (client.release.getCount() > 0)
				client.release.countDown();
			if (connector != null)
				connector.stop();
			client.stop();
			server.stop();
		}
	}

	// owner回调（socket==so）放行；stop置null后同一socket的回调转为拒绝
	@Test
	public void testOwnerSocketConnectedAccepted() throws Exception {
		Task.tryInitThreadPool();
		var server = new Service("owner-check.b.server");
		var client = new Service("owner-check.b.client");
		Connector connector = null;
		try {
			var listen = (TcpSocket)server.newServerSocket("127.0.0.1", 0, null);
			int port = requireNonNull(listen.getLocalInet()).getPort();
			connector = new Connector("127.0.0.1", port, true);
			connector.SetService(client);
			final Connector c = connector;

			connector.start();
			await("connection ready", 15_000, () -> c.TryGetReadySocket() != null);
			Assertions.assertTrue(connector.isConnected(), "真实连接的Connected回调须已置位");

			AsyncSocket so = connector.TryGetReadySocket();
			connector.OnSocketConnected(requireNonNull(so)); // owner重复回调：放行（幂等）
			Assertions.assertTrue(connector.isConnected(), "owner连接的回调必须放行");

			connector.stop();
			connector.OnSocketConnected(so); // 已被stop弃置：拒绝
			Assertions.assertFalse(connector.isConnected(), "stop后的stale回调不得置位");
		} finally {
			if (connector != null)
				connector.stop();
			client.stop();
			server.stop();
		}
	}
}
