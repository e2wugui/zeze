package Zeze.Net;

import java.io.IOException;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import Zeze.Net.Connector;
import Zeze.Net.Service;
import Zeze.Util.Task;
import harness.Fast;
import harness.ScheduledActions;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

/**
 * 回归（意图代数）：已派发的重连任务阻塞在Connector锁上时stop()/setAutoReconnect(false)
 * 完整返回，旧实现中该任务随后照常建连——撤销后连接器复活。修复后旧代数任务醒来即弃；
 * stop→start重启、disable→enable重新启用不受影响。
 */
@Fast
public class TestConnectorStopRevokesScheduledReconnect {

	/** 解析必失败：驱动"构造成功→解析失败→close链→TryReconnect排程"的退避循环。 */
	private static final class FailingResolveService extends Service {
		final AtomicInteger attempts = new AtomicInteger();

		FailingResolveService(String name) {
			super(name);
		}

		@Override
		protected InetAddress resolveAddress(@Nullable String hostNameOrAddress) throws IOException {
			attempts.incrementAndGet();
			throw new UnknownHostException("simulated resolve failure");
		}
	}

	private static void await(String what, long timeoutMs, BooleanSupplier condition) {
		long deadline = System.currentTimeMillis() + timeoutMs;
		while (!condition.getAsBoolean() && System.currentTimeMillis() < deadline) {
			try {
				//noinspection BusyWait
				Thread.sleep(5);
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
				break;
			}
		}
		Assertions.assertTrue(condition.getAsBoolean(), what);
	}

	// 两次拨号失败已处理完后，下一次非测试线程取锁来自排程重连。
	// 在其退出临界区前检查发布结果，避免 DNS 立即失败又清空 socket 掩盖旧任务复活。
	private static final class ObservedConnector extends Connector {
		final CountDownLatch firstClose = new CountDownLatch(1);
		final CountDownLatch closed = new CountDownLatch(2);
		final CountDownLatch dispatched = new CountDownLatch(1);
		final CountDownLatch finished = new CountDownLatch(1);
		final Thread caller = Thread.currentThread();
		volatile boolean observe;
		boolean published;

		ObservedConnector() {
			super("127.0.0.1", 1, true);
			setMaxReconnectDelay(1000);
		}

		@Override
		public void OnSocketClose(AsyncSocket socket, @Nullable Throwable error) throws Exception {
			super.OnSocketClose(socket, error);
			closed.countDown();
			firstClose.countDown();
		}

		void fireRetry() throws Exception {
			var field = Connector.class.getDeclaredField("reconnectTask");
			field.setAccessible(true);
			Future<?> retry;
			lock();
			try {
				retry = (Future<?>)field.get(this);
			} finally {
				unlock();
			}
			Assertions.assertNotNull(retry);
			ScheduledActions.firePending(retry, 1);
		}

		@Override
		public void lock() {
			if (observe && Thread.currentThread() != caller)
				dispatched.countDown();
			super.lock();
		}

		@Override
		public void unlock() {
			if (observe && Thread.currentThread() != caller && getHoldCount() == 1) {
				published = getSocket() != null;
				observe = false;
				finished.countDown();
			}
			super.unlock();
		}
	}

	@Test
	public void testDispatchedReconnectTaskRevokedByStop() throws Exception {
		verifyRevocation(true);
	}

	@Test
	public void testDispatchedReconnectTaskRevokedByDisableAutoReconnect() throws Exception {
		verifyRevocation(false);
	}

	private static void verifyRevocation(boolean stop) throws Exception {
		Task.tryInitThreadPool();
		var client = new FailingResolveService("test.stoprevoke.client." + stop);
		var connector = new ObservedConnector();
		connector.SetService(client);
		try {
			connector.start();
			// 只推进准备阶段。与 stop/disable 竞争的下一轮仍须由调度器自然派发。
			Assertions.assertTrue(connector.firstClose.await(15, TimeUnit.SECONDS));
			connector.fireRetry();
			Assertions.assertTrue(connector.closed.await(15, TimeUnit.SECONDS), "重连链应至少完成一次重试");
			int attempts;
			connector.lock();
			try {
				Assertions.assertNull(connector.getSocket());
				attempts = client.attempts.get();
				connector.observe = true;
				Assertions.assertTrue(connector.dispatched.await(3, TimeUnit.SECONDS), "旧重连任务必须已派发");
				if (stop)
					connector.stop();
				else
					connector.setAutoReconnect(false);
			} finally {
				connector.unlock();
			}
			Assertions.assertTrue(connector.finished.await(3, TimeUnit.SECONDS), "旧任务必须完成");
			Assertions.assertFalse(connector.published, "已撤销的旧任务不能发布连接");
			Assertions.assertNull(connector.getSocket());
			Assertions.assertEquals(attempts, client.attempts.get(), "不得发起额外解析");

			if (stop)
				connector.start();
			else {
				connector.setAutoReconnect(true);
				connector.fireRetry();
			}
			await("新意图须恢复拨号", 15_000, () -> client.attempts.get() > attempts);
		} finally {
			connector.stop();
			client.stop();
		}
	}
}
