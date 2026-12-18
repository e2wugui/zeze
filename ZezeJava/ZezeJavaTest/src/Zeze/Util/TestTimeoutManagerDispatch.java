package Zeze.Util;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import harness.Fast;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout.ThreadMode;

/**
 * 确定性验证 TimeoutManager 单桶派发契约（不依赖墙钟/秒桶边界碰运气）：
 * 1. 同桶内某条 Direct 超时抛异常不会中断同桶其余 Direct 与 Critical 条目的执行；
 * 2. Direct 超时在调用线程内联执行，Critical 超时进入 ZezeCriticalPool；
 * 3. 桶执行完毕（polled=true）后再次 cancel/remove 走免锁快路径且幂等安全。
 */
@Fast
@harness.ForkedJvm(timeoutSeconds = 30)
@NullMarked
@org.junit.jupiter.api.Timeout(value = 15, threadMode = ThreadMode.SAME_THREAD)
public class TestTimeoutManagerDispatch {

	@Test
	public void testSameBucketExceptionIsolationAndPostPollCancelFastPath() throws Exception {
		Task.tryInitThreadPool();
		var bucket = new TimeoutManager.TimeoutSet(0, 8);
		var directRuns = new AtomicInteger();
		var secondRuns = new AtomicInteger();
		var throwingRuns = new AtomicInteger();
		var criticalRuns = new AtomicInteger();
		var criticalBefore = Task.getCriticalSystemExecuteCount();
		var directThread = new AtomicReference<@Nullable Thread>();
		var secondThread = new AtomicReference<@Nullable Thread>();
		var criticalThread = new AtomicReference<@Nullable Thread>();
		var criticalDone = new CountDownLatch(1);

		var throwingDirect = Timeout.direct(bucket, () -> {
			throwingRuns.incrementAndGet();
			throw new RuntimeException("expected same-bucket direct timeout exception");
		});
		var okDirect1 = Timeout.direct(bucket, () -> {
			directRuns.incrementAndGet();
			directThread.set(Thread.currentThread());
		});
		var okDirect2 = Timeout.direct(bucket, () -> {
			secondRuns.incrementAndGet();
			secondThread.set(Thread.currentThread());
		});
		var critical = Timeout.critical(bucket, () -> {
			criticalRuns.incrementAndGet();
			criticalThread.set(Thread.currentThread());
			criticalDone.countDown();
		});

		bucket.add(throwingDirect);
		bucket.add(okDirect1);
		bucket.add(okDirect2);
		bucket.add(critical);

		int peak = bucket.run();
		Assertions.assertEquals(4, peak, "桶峰值应记录全部 4 条超时");
		Assertions.assertEquals(1, throwingRuns.get());
		Assertions.assertEquals(1, secondRuns.get());
		Assertions.assertSame(Thread.currentThread(), secondThread.get());
		Assertions.assertEquals(1, directRuns.get(), "同桶单条 Direct 异常不得影响同桶其余 Direct 条目");
		Assertions.assertSame(Thread.currentThread(), directThread.get(), "Direct 超时应在桶运行线程内联执行");
		Assertions.assertTrue(criticalDone.await(5, TimeUnit.SECONDS), "同桶 Critical 超时仍须正常派发执行");
		Assertions.assertNotNull(criticalThread.get());
		Assertions.assertNotSame(Thread.currentThread(), criticalThread.get());
		Assertions.assertEquals(1, criticalRuns.get());
		Assertions.assertEquals(criticalBefore + 1, Task.getCriticalSystemExecuteCount());

		// 桶已 polled=true，后续重复 cancel 走免锁快路径，必须幂等无异常
		throwingDirect.cancel();
		okDirect1.cancel();
		critical.cancel();
	}
}
