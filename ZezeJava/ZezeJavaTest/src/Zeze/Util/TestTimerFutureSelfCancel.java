package Zeze.Util;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import Zeze.Util.Task;
import Zeze.Util.TaskSpec;
import Zeze.Util.TimerFuture;
import harness.Fast;

/**
 * TimerFuture body内自调cancel钉板：body在TimerFuture锁内执行，同线程cancel走ReentrantLock
 * 重入——"自调不死锁"目前靠该实现细节偶然成立，此处固化：将来若给cancel叠加非重入的等待
 * （如join在飞轮的新机制），本测试立即转红。
 */
@Fast
public class TestTimerFutureSelfCancel {

	@BeforeAll
	public static void setUp() {
		Task.tryInitThreadPool();
	}

	@Test
	@Timeout(30)
	public void testSelfCancelReturnsAndStopsRounds() throws Exception {
		var ref = new CompletableFuture<TimerFuture<Long>>();
		var runs = new AtomicInteger();
		var bodyReturned = new CompletableFuture<Boolean>();
		var future = TaskSpec.ofAction(() -> {
					try {
						runs.incrementAndGet();
						bodyReturned.complete(ref.get(5, TimeUnit.SECONDS).cancel(false));
					} catch (Throwable failure) {
						bodyReturned.completeExceptionally(failure);
					}
				}).name("UnitTest.TimerFuture.selfCancel")
				.schedulePeriodNow(100, 100);
		ref.complete(future);
		try {
			Assertions.assertTrue(bodyReturned.get(5, TimeUnit.SECONDS), "首轮自调cancel必须成功");
			Assertions.assertTrue(future.isCancelled());
			Thread.sleep(400); // 100ms周期下若未取消将多跑约3轮
			Assertions.assertEquals(1, runs.get(), "自cancel后不得再触发新一轮");
		} finally {
			future.cancel(false);
		}
	}
}
