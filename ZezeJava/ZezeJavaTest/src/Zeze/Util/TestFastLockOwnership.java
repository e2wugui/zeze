package Zeze.Util;


import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import Zeze.Util.FastLock;
import harness.Fast;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

/**
 * FND8-06回归：FastLock.isHeldExclusively恒true且tryRelease无持有校验——未持锁线程
 * cond.await()静默走AQS释放路径把真正持有者的锁释放掉（互斥破坏），signal/unlock
 * 同样可被非持有者调用且静默通过。修复：isHeldExclusively改owner判断（await/signal
 * 入口即抛IMSE），tryRelease非持有者抛IMSE（对齐ReentrantLock，先校验后变更状态）。
 */
@Fast
public class TestFastLockOwnership {

	/** 非持有者unlock必须失败可见且不释放持有者的锁。 */
	@Test
	public void testNonHolderUnlockThrowsAndKeepsLock() throws Exception {
		var lock = new FastLock();
		lock.lock();
		try {
			Assertions.assertTrue(lock.isHeldByCurrentThread());
			assertRejected(lock::unlock);
			Assertions.assertTrue(lock.isHeldByCurrentThread(), "非持有者unlock不得释放持有者的锁");
		} finally {
			lock.unlock();
		}
		Assertions.assertFalse(lock.isHeldByCurrentThread());
		Assertions.assertTrue(lock.tryLock());
		lock.unlock();
	}

	/** 非持有者await/signal必须入口即抛IMSE，不触碰他人锁状态。 */
	@Test
	public void testNonHolderConditionThrows() throws Exception {
		var lock = new FastLock();
		var cond = lock.newCondition();
		lock.lock();
		try {
			assertRejected(cond::await);
			Assertions.assertTrue(lock.isHeldByCurrentThread());
			assertRejected(cond::signal);
			Assertions.assertTrue(lock.isHeldByCurrentThread());
		} finally {
			lock.unlock();
		}
		Assertions.assertTrue(lock.tryLock(), "释放后必须可重新获取");
		lock.unlock();
	}

	/** 持有者await/signal照常工作：等待者持锁await原子释放，signal唤醒后重新获取。 */
	@Test
	public void testHolderAwaitSignalStillWorks() throws Exception {
		var lock = new FastLock();
		var cond = lock.newCondition();
		var waiterReady = new CountDownLatch(1); // 等待者已持锁即将await
		var waiterDone = new CountDownLatch(1);

		var waiter = new Thread(() -> {
			lock.lock();
			try {
				waiterReady.countDown();
				cond.await(); // 持锁等待：进入await才释放锁，主线程lock()必在其后
				waiterDone.countDown();
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
			} finally {
				lock.unlock();
			}
		}, "fastlock-waiter");
		waiter.setDaemon(true);
		waiter.start();
		Assertions.assertTrue(waiterReady.await(5, TimeUnit.SECONDS));

		// waiter持锁countDown后进入await才放锁——这里lock()返回即证明await已入队并释放
		lock.lock();
		try {
			Assertions.assertTrue(lock.isHeldByCurrentThread());
			cond.signal();
		} finally {
			lock.unlock();
		}
		Assertions.assertTrue(waiterDone.await(5, TimeUnit.SECONDS), "signal必须唤醒持锁等待者");
		waiter.join(5000);
		Assertions.assertFalse(lock.isHeldByCurrentThread());
	}

	private static void assertRejected(org.junit.jupiter.api.function.Executable operation) throws Exception {
		var task = new java.util.concurrent.FutureTask<Void>(() -> {
			Assertions.assertThrows(IllegalMonitorStateException.class, operation);
			return null;
		});
		var other = Thread.ofPlatform().daemon().start(task);
		try {
			task.get(5, TimeUnit.SECONDS);
		} finally {
			task.cancel(true);
			other.join(5000);
			Assertions.assertFalse(other.isAlive());
		}
	}
}
