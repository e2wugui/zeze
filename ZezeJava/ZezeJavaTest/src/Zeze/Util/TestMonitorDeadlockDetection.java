package Zeze.Util;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import harness.Fast;
import harness.Regression;
import harness.ForkedJvm;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

// 互等的 synchronized 无法中断，交给子进程退出回收，避免污染其他全局扫描。
@Fast
@ForkedJvm(timeoutSeconds = 30)
public class TestMonitorDeadlockDetection {
	/** 平台线程 synchronized 死锁回归：findDeadlockedThreads 原路径不受修复影响。 */
	@Regression
	@Test
	public void testPlatformSynchronizedDeadlockStillDetected() throws Exception {
		var o1 = new Object();
		var o2 = new Object();
		var bothHoldFirst = new CountDownLatch(2);
		var p1 = Thread.ofPlatform().daemon().name("deadlock-p1").start(() -> {
			synchronized (o1) {
				bothHoldFirst.countDown();
				try {
					bothHoldFirst.await();
				} catch (InterruptedException ignored) {
				}
				synchronized (o2) {
				}
			}
		});
		var p2 = Thread.ofPlatform().daemon().name("deadlock-p2").start(() -> {
			synchronized (o2) {
				bothHoldFirst.countDown();
				try {
					bothHoldFirst.await();
				} catch (InterruptedException ignored) {
				}
				synchronized (o1) {
				}
			}
		});
		assertTrue(bothHoldFirst.await(5, TimeUnit.SECONDS));
		waitState(p1, Thread.State.BLOCKED);
		waitState(p2, Thread.State.BLOCKED);
		assertTrue(TestDeadlockBreaker.invokeDetect(), "平台线程synchronized死锁仍必须被检测");
	}

	private static void waitState(Thread t, Thread.State state) throws InterruptedException {
		for (int i = 0; i < 500 && t.getState() != state; i++)
			Thread.sleep(10);
		assertEquals(state, t.getState(), "线程应到达指定状态");
	}
}
