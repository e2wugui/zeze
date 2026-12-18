package Zeze.Arch;

import static java.util.Objects.requireNonNull;

import java.net.SocketAddress;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import Zeze.Builtin.ProviderDirect.AnnounceProviderInfo;
import Zeze.Config;
import Zeze.Net.AsyncSocket;
import Zeze.Util.TimeThrottle;
import harness.Fast;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

@Fast
public class TestRedirectServerReconnect {
	private static final int REMOTE_SERVER_ID = 99;

	@Test
	public void staleRegistrationDoesNotReportADeadConnectionReady() throws Exception {
		var config = new Config();
		config.setServiceManager("disable");
		config.setNoDatabase(true);
		var app = ProviderDirectTestSupport.newAppWithFakeAgent("RedirectServerReady", config);
		var service = new DirectService(app);
		service.providerApp = new ProviderApp(app);
		setField(service.providerApp, "providerDirectService", service);
		var direct = new ProviderDirect();
		direct.providerApp = service.providerApp;
		var oldSession = service.newSession(REMOTE_SERVER_ID);
		service.providerByServerId.put(REMOTE_SERVER_ID, oldSession); // socket已消失，OnSocketClose清理尚未执行。
		var readyCalls = new AtomicInteger();
		var liveSocket = new LocalSocket(service);
		var newSession = service.newSession(REMOTE_SERVER_ID);
		newSession.sessionId = liveSocket.getSessionId();
		liveSocket.setUserState(newSession);
		try {
			service.waitDirectServerReady(REMOTE_SERVER_ID, readyCalls::incrementAndGet);
			assertEquals(0, readyCalls.get(), "旧会话登记存在，但socket不存在，不能误判就绪");
			assertTrue(service.register(liveSocket));
			var announce = new AnnounceProviderInfo();
			announce.setSender(liveSocket);
			announce.Argument.setServerId(REMOTE_SERVER_ID);
			announce.Argument.setIp("127.0.0.1");
			announce.Argument.setPort(1);
			assertEquals(0L, direct.ProcessAnnounceProviderInfoRequest(announce));
			assertTrue(announce.isSendResultDone(), "直连公告请求成功登记后必须应答");
			assertEquals(1, readyCalls.get(), "活连接重新登记后才应通知就绪");
		} finally {
			liveSocket.close();
			oldSession.timeCounter.close();
			newSession.timeCounter.close();
			app.stop();
		}
	}

	@Test
	public void choiceServerUsesTheReplacementSessionAfterWaiting() throws Exception {
		var config = new Config();
		config.setServiceManager("disable");
		config.setNoDatabase(true);
		var app = ProviderDirectTestSupport.newAppWithFakeAgent("RedirectServerReconnect", config);
		var providerApp = new ProviderApp(app) {
			@Override
			public boolean isStartLast() {
				return true; // 模拟已完成 SM 注册，允许 Redirect 等待直连重建。
			}
		};
		var service = new DirectService(app);
		service.providerApp = providerApp;
		setField(providerApp, "providerDirectService", service);
		var oldSession = service.newSession(REMOTE_SERVER_ID);
		service.providerByServerId.put(REMOTE_SERVER_ID, oldSession);
		var liveSocket = new LocalSocket(service);
		var newSession = service.newSession(REMOTE_SERVER_ID);
		newSession.sessionId = liveSocket.getSessionId();
		liveSocket.setUserState(newSession);
		var chosenSocket = new AtomicReference<@Nullable AsyncSocket>();
		var routingFailure = new AtomicReference<@Nullable Throwable>();
		var chooser = new Thread(() -> {
			try {
				chosenSocket.set(requireNonNull(app.redirect).choiceServer(new ProviderDirect(), REMOTE_SERVER_ID));
			} catch (Throwable e) {
				routingFailure.set(e);
			}
		}, "redirect-await-reconnect");
		chooser.start();
		try {
			long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
			Thread.State state;
			do {
				state = chooser.getState();
				if (state == Thread.State.WAITING || state == Thread.State.TIMED_WAITING)
					break;
				Thread.sleep(1);
			} while (chooser.isAlive() && System.nanoTime() < deadline);
			assertTrue(state == Thread.State.WAITING || state == Thread.State.TIMED_WAITING,
					"替换前必须观测到路由线程等待，实际 " + state);
			assertTrue(chooser.isAlive(), "旧socket消失后应等待重连，不应立即报SERVER_NOT_FOUND");
			assertTrue(service.register(liveSocket));
			service.setRelativeServiceReady(newSession, "127.0.0.1", 1);
			chooser.join(5_000);
			assertFalse(chooser.isAlive(), "新会话就绪后必须结束等待");
			assertNull(routingFailure.get(), "重连成功后不能继续使用旧会话查socket并误报失败");
			assertSame(liveSocket, chosenSocket.get());
		} finally {
			chooser.interrupt();
			chooser.join(5_000);
			assertFalse(chooser.isAlive(), "测试结束不得留下路由等待线程");
			liveSocket.close();
			oldSession.timeCounter.close();
			newSession.timeCounter.close();
			app.stop();
		}
	}

	private static void setField(Object owner, String name, Object value) throws Exception {
		var field = ProviderApp.class.getDeclaredField(name);
		field.setAccessible(true);
		field.set(owner, value);
	}

	private static final class DirectService extends ProviderDirectService {
		DirectService(Zeze.Application app) {
			super("RedirectServerReconnect.direct", app);
		}

		boolean register(AsyncSocket socket) {
			return addSocket(socket);
		}
	}

	// 仅替代网络传输；会话登记、就绪通知和路由查找均调用真实实现。
	private static final class LocalSocket extends AsyncSocket {
		LocalSocket(DirectService service) {
			super(service);
		}

		@Override
		public Type getType() {
			return Type.eClient;
		}

		@Override
		protected void doClose(@Nullable Throwable ex, boolean gracefully) {
			try {
				requireNonNull(getService()).OnSocketClose(this, ex);
			} catch (Exception e) {
				throw new AssertionError(e);
			}
		}

		@Override
		public boolean Send(byte [] bytes, int offset, int length) {
			return !isClosed();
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
