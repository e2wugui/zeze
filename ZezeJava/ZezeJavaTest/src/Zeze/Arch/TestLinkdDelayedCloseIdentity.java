package Zeze.Arch;

import java.net.SocketAddress;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import Zeze.Application;
import Zeze.Builtin.LinkdBase.BReportError;
import Zeze.Config;
import Zeze.Net.AsyncSocket;
import Zeze.Util.Task;
import Zeze.Util.TimeThrottle;
import harness.Fast;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

@Fast
public class TestLinkdDelayedCloseIdentity {
	@Test
	void delayedErrorClosureBelongsToTheSocketThatReceivedTheError() throws Exception {
		Task.tryInitThreadPool();
		var config = new Config();
		config.setNoDatabase(true);
		config.setServiceManager("disable");
		var app = new Application("DelayedLinkError", config);
		var closed = new CountDownLatch(1);
		var original = new SinkSocket(closed);
		var replacement = new SinkSocket(closed);
		var registered = new AtomicReference<AsyncSocket>(original);
		var service = new LinkdService("DelayedLinkError", app) {
			@Override
			public AsyncSocket GetSocket(long sessionId) {
				return registered.get();
			}
		};
		try {
			service.reportError(17, BReportError.FromProvider, 1, "close this connection");
			registered.set(replacement); // The numeric lookup now belongs to another socket.
			assertTrue(closed.await(10, TimeUnit.SECONDS));
			assertTrue(original.isClosed(), "the scheduled action belongs to the reported socket");
			assertFalse(replacement.isClosed(), "a replacement must not inherit an old close action");
		} finally {
			service.stop();
			app.stop();
		}
	}

	@Test
	void closeDuringSampleDoesNotDoubleSendRate() throws Exception {
		Task.tryInitThreadPool();
		var config = new Config();
		config.setNoDatabase(true);
		config.setServiceManager("disable");
		var app = new Application("LinkBandwidth", config);
		var service = new LinkdService("LinkBandwidth", app) {
			void register(AsyncSocket socket) {
				assertTrue(addSocket(socket));
			}

			void sample() {
				var last = getSendSize();
				updateRecvSendSize();
				curSendSpeed = getSendSize() - last;
			}
		};
		var entered = new CountDownLatch(1);
		var release = new CountDownLatch(1);
		var caller = Thread.currentThread();
		var closing = new SinkSocket(new CountDownLatch(1)) {
			@Override
			public long getSendSize() {
				if (Thread.currentThread() != caller) {
					entered.countDown();
					try {
						assertTrue(release.await(10, TimeUnit.SECONDS));
					} catch (InterruptedException e) {
						throw new AssertionError(e);
					}
				}
				return 1000;
			}
		};
		var other = new SinkSocket(new CountDownLatch(1));
		try {
			service.getSocketOptions().setOverBandwidth(500L);
			service.register(closing);
			service.register(other);
			service.sample();
			assertTrue(service.discard(other, 0, 0, 0));
			var sample = new java.util.concurrent.FutureTask<Void>(service::sample, null);
			Thread.startVirtualThread(sample);
			assertTrue(entered.await(10, TimeUnit.SECONDS));
			closing.close();
			service.OnSocketClose(closing, null);
			release.countDown();
			sample.get(10, TimeUnit.SECONDS);
			assertEquals(0, service.curSendSpeed);
			assertFalse(service.discard(other, 0, 0, 0));
			service.sample();
			assertEquals(0, service.curSendSpeed);

			var broken = new SinkSocket(new CountDownLatch(1)) {
				@Override
				public long getSendSize() {
					throw new IllegalStateException("counter failed");
				}
			};
			service.register(broken);
			broken.close();
			assertThrows(IllegalStateException.class, () -> service.OnSocketClose(broken, null));
			assertNull(service.GetSocket(broken.getSessionId()));
		} finally {
			release.countDown();
			service.stop();
			app.stop();
		}
	}

	private static class SinkSocket extends AsyncSocket {
		private final CountDownLatch closed;

		SinkSocket(CountDownLatch closed) {
			super(null);
			this.closed = closed;
		}

		@Override
		public Type getType() { return Type.eClient; }
		@Override
		public boolean Send(byte[] bytes, int offset, int length) { return true; }
		@Override
		public @Nullable SocketAddress getRemoteAddress() { return null; }
		@Override
		public @Nullable TimeThrottle getTimeThrottle() { return null; }
		@Override
		protected void doClose(@Nullable Throwable error, boolean gracefully) { closed.countDown(); }
	}
}
