package Zeze.Services;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import Zeze.Config;
import Zeze.Util.Task;
import harness.Fast;

/** LoginQueue.stop 关闭 DaemonTimer 后等待在飞的 drainQueue；等待期间必须释放业务锁。 */
@Fast。
 */
@Fast
public class TestTimerCancelUnderLockDeadlock {
	/** 把 tick 体停在尚未取 allocateLock 的确定位置。 */
	private static final class StallingLoginQueue extends LoginQueue {
		final CountDownLatch bodyEntered = new CountDownLatch(1);
		final CountDownLatch finished = new CountDownLatch(1);
		final CountDownLatch releaseBody = new CountDownLatch(1);

		StallingLoginQueue() {
			super(new Config(), 2, false);
		}

		@Override
		void drainQueue() throws Exception {
			bodyEntered.countDown();
			if (!releaseBody.await(15, TimeUnit.SECONDS))
				throw new IllegalStateException("未放行分配任务");
			super.drainQueue();
			finished.countDown();
		}
	}

	@Test
	@Timeout(60)
	public void testStopMustNotCancelPeriodTimerUnderBusinessLock() throws Exception {
		Task.tryInitThreadPool();
		var lq = new StallingLoginQueue();
		var field = LoginQueue.class.getDeclaredField("allocateDaemon");
		field.setAccessible(true);
		var timer = (Zeze.Util.DaemonTimer)field.get(lq);
		var lockField = LoginQueue.class.getDeclaredField("allocateLock");
		lockField.setAccessible(true);
		var lock = (java.util.concurrent.locks.Lock)lockField.get(lq);
		var stop = new java.util.concurrent.FutureTask<Void>(() -> {
			lq.stop();
			Assertions.assertEquals(0, lq.finished.getCount(), "stop 返回时在飞任务尚未完成");
			return null;
		});
		Thread worker = null;
		try {
			lq.start();
			Assertions.assertTrue(lq.bodyEntered.await(10, TimeUnit.SECONDS));
			worker = Thread.ofVirtual().start(stop);
			var deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
			while (!timer.isShutdown()) {
				Assertions.assertTrue(System.nanoTime() < deadline, "stop 未进入定时器关闭");
				Thread.sleep(5);
			}
			Assertions.assertFalse(stop.isDone());
			Assertions.assertTrue(lock.tryLock(), "等待期间不得持有分配锁");
			lock.unlock();
		} finally {
			lq.releaseBody.countDown();
			if (worker != null)
				stop.get(10, TimeUnit.SECONDS);
			else
				lq.stop();
		}
	}
}
