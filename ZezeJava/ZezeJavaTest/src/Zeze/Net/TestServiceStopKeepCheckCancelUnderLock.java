package Zeze.Net;

import java.net.InetSocketAddress;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Future;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import Zeze.Config;
import Zeze.Util.Task;
import harness.Fast;
import org.jspecify.annotations.Nullable;

/**
 * 复审R3回归（FND7-S1①/C③，判例 d2d7cf2bb 同型）：Service.stop 在持 Service 锁时调用
 * keepCheckTimer.cancel(true)。checkKeepAlive 的 tick 体在 TimerFuture 锁内执行
 * （Task.schedulePeriodCore 持 future.lock 跑 body），其中 onKeepAliveTimeout→socket.close
 * 会在 tick 线程【同步】回调 OnSocketClose——若子类覆写在回调中取本 Service 锁（现实实例：
 * RedoQueue.OnSocketClose），则 stop 持 Service 锁等 TimerFuture 锁（cancel 天然 join 在飞
 * tick）、tick 持 TimerFuture 锁在 OnSocketClose 里等 Service 锁，互喂永久挂起。
 * 修复后：stop 锁内只捕获句柄并置 null，cancel 在锁外调用（对齐 LoginQueue.stop 等三处
 * d2d7cf2bb 形态）。
 * 停住 tick 回调，在 cancel 调用入口直接记录持锁状态，避免靠固定等待猜测死锁。
 * 自包含（本机随机端口），标 @Fast。
 */
@Fast
public class TestServiceStopKeepCheckCancelUnderLock {
	/** OnSocketClose 覆写取 Service 锁（RedoQueue 形态）；并在取锁前设可控停点。 */
	private static final class ServiceEx extends Service {
		final CountDownLatch inCloseCallback = new CountDownLatch(1);
		final CountDownLatch proceedToLock = new CountDownLatch(1);
		final CompletableFuture<Boolean> cancelUnderLock = new CompletableFuture<>();
		@Nullable Future<?> originalTimer;

		void observeCancellation() {
			var timer = java.util.Objects.requireNonNull(keepCheckTimer);
			originalTimer = timer;
			// 保留真实定时器，只在取消入口采样 Service 锁归属。
			keepCheckTimer = new FutureTask<Void>(() -> null) {
				@Override
				public boolean cancel(boolean interrupt) {
					boolean held = ServiceEx.this.isHeldByCurrentThread();
					cancelUnderLock.complete(held);
					// 若恢复旧实现，不能在持锁时再等回调取此锁。
					return !held && timer.cancel(interrupt);
				}
			};
		}

		ServiceEx() {
			super("StopCancelServer", new Config());
			// keepCheck：period=1s，KeepRecvTimeout=1s（活跃时间1秒即超时触发onKeepAliveTimeout）
			var opt = getConfig().getHandshakeOptions();
			opt.setKeepCheckPeriod(1);
			opt.setKeepRecvTimeout(1);
		}

		@Override
		public void OnSocketAccept(AsyncSocket so) throws Exception {
			super.OnSocketAccept(so);
			so.setActiveRecvTime(); // FND7-63判据要求活跃时间曾被更新才参与检查
		}

		@Override
		public void OnSocketClose(AsyncSocket so, @Nullable Throwable e) throws Exception {
			inCloseCallback.countDown();
			if (!proceedToLock.await(15, TimeUnit.SECONDS))
				throw new IllegalStateException("close gate timeout"); // 停在"已进入回调（tick线程已赢得close的CAS）、未取Service锁"
			lock(); // 子类覆写取本Service锁（RedoQueue.OnSocketClose形态）
			try {
				super.OnSocketClose(so, e);
			} finally {
				unlock();
			}
		}
	}

	@Test
	@Timeout(60)
	public void testStopMustNotCancelKeepCheckTimerUnderServiceLock() throws Exception {
		Task.tryInitThreadPool();
		var server = new ServiceEx();
		var client = new Service("StopCancelClient", new Config());
		var stop = new FutureTask<Void>(() -> { server.stop(); return null; });
		try {
			var listener = (TcpSocket)server.newServerSocket(new InetSocketAddress("127.0.0.1", 0), null);
			int port = java.util.Objects.requireNonNull(listener.getLocalInet()).getPort();
			server.start(); // 启动keepCheck定时器（KeepCheckPeriod=1s）
			client.newClientSocket("127.0.0.1", port, null, null);

			// 等待tick触发：连接建立1秒后KeepRecvTimeout超时，tick线程close→OnSocketAccept侧
			// socket进入本类OnSocketClose停点（持TimerFuture锁、已赢close的CAS、未取Service锁）。
			Assertions.assertTrue(server.inCloseCallback.await(15, TimeUnit.SECONDS),
					"keepCheck tick必须在15s内进入OnSocketClose停点");

			server.observeCancellation();
			new Thread(stop, "UnitTest.StopKeepCancel.stop").start();
			try {
				Assertions.assertFalse(server.cancelUnderLock.get(10, TimeUnit.SECONDS),
						"stop 必须在 Service 锁外取消定时器");
			} finally {
				server.proceedToLock.countDown();
			}
			stop.get(10, TimeUnit.SECONDS);
		} finally {
			server.proceedToLock.countDown();
			Assertions.assertAll(server::stop, client::stop, () -> {
				if (server.originalTimer != null)
					server.originalTimer.cancel(true);
			});
		}
	}
}
