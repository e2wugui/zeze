package Zeze.Component;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import Zeze.Transaction.Procedure;
import harness.Fast;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

/**
 * FND7-30回归：oneByOneKey是SimpleTimerSpec/CronTimerSpec的公开契约参数（随bean持久化），
 * 全局族Timer.scheduleSimple尊重（fire包executeOneByOne），online族安装路径原先从不读取
 * ——共用key的online定时器到期并发跑回调，用户按串行假设写的回调产生竞态。
 * 修复：online族安装（首发+周期重装）非空oneByOneKey时经Timer.dispatchFire包executeOneByOne。
 * <p>
 * 时序受控复现：两个共用key的定时器先后到期，A回调阻塞占住串行队列，断言B不得进入回调
 * （修复前B并发直跑）；释放A后B执行。未设key的online定时器行为不变作护栏。
 */
@Fast
public class TestOnlineOneByOneKey {

	/** A的回调：进入即发信号，然后阻塞占住oneByOne队列。 */
	public static class BlockingHandle implements TimerHandle {
		static volatile boolean released;
		static volatile CountDownLatch entered = new CountDownLatch(1);
		static volatile CountDownLatch release = new CountDownLatch(1);

		@Override
		public void onTimer(TimerContext context) throws Exception {
			entered.countDown();
			released = release.await(10, TimeUnit.SECONDS);
		}
	}

	/** B的回调：仅计数（times(1)语义下至多一次）。 */
	public static class CountingHandle implements TimerHandle {
		static volatile CountDownLatch fired;
		static final AtomicInteger RUNS = new AtomicInteger();

		@Override
		public void onTimer(TimerContext context) {
			RUNS.incrementAndGet();
			fired.countDown();
		}
	}

	@Test
	public void testSharedKeySerializesOnlineTimers() throws Exception {
		try (var env = new TestCrossFamilyCancel.TestEnv("OnlineOneByOneKeyEnvA")) {
			var stub = new TestCrossFamilyCancel.StubOnlineTimers(env.timer);
			BlockingHandle.entered = new CountDownLatch(1);
			BlockingHandle.release = new CountDownLatch(1);
			CountingHandle.RUNS.set(0);
			CountingHandle.fired = new CountDownLatch(1);

			BlockingHandle.released = false;
			var specA = (SimpleTimerSpec)TimerSpec.ofDelay(1).oneByOneKey("onebyone_key");
			Assertions.assertEquals(Procedure.Success, env.app.newProcedure(() -> {
				stub.scheduleOnline("u1", "@onebyoneA", specA.build(), BlockingHandle.class, null, false);
				return Procedure.Success;
			}, "OnlineOneByOneKey.scheduleOnlineA").call());

			// 分事务安装，A已占住串行队列时才调度B。等待实际派发，避免B尚未到期时误绿。
			try {
				Assertions.assertTrue(BlockingHandle.entered.await(10, TimeUnit.SECONDS), "timerA必须触发");
				var specB = (SimpleTimerSpec)TimerSpec.ofDelay(1).oneByOneKey("onebyone_key");
				Assertions.assertEquals(Procedure.Success, env.app.newProcedure(() -> {
					stub.scheduleOnline("u1", "@onebyoneB", specB.build(), CountingHandle.class, null, false);
					return Procedure.Success;
				}, "OnlineOneByOneKey.scheduleOnlineB").call());
				var dispatched = env.timer.timerFutures.get("@onebyoneB");
				Assertions.assertNotNull(dispatched);
				dispatched.get(10, TimeUnit.SECONDS);
				Assertions.assertEquals(0, CountingHandle.RUNS.get(), "A占用同键队列时B不得进入");
			} finally {
				BlockingHandle.release.countDown();
			}
			Assertions.assertTrue(CountingHandle.fired.await(10, TimeUnit.SECONDS));
			Assertions.assertTrue(BlockingHandle.released, "A等待释放超时");
			Assertions.assertEquals(1, CountingHandle.RUNS.get(), "释放A后B必须按串行队列执行");
		}
	}

	/** 护栏：未设oneByOneKey的online定时器照常触发（不进串行队列、不改变行为）。 */
	@Test
	public void testNoKeyStillFires() throws Exception {
		try (var env = new TestCrossFamilyCancel.TestEnv("OnlineOneByOneKeyEnvB")) {
			var stub = new TestCrossFamilyCancel.StubOnlineTimers(env.timer);
			CountingHandle.RUNS.set(0);
			CountingHandle.fired = new CountDownLatch(1);

			var spec = (SimpleTimerSpec)TimerSpec.ofDelay(50);
			Assertions.assertEquals(Procedure.Success, env.app.newProcedure(() -> {
				stub.scheduleOnline("u1", "@onebyoneC", spec.build(), CountingHandle.class, null, false);
				return Procedure.Success;
			}, "OnlineOneByOneKey.scheduleOnlineNoKey").call());

			Assertions.assertTrue(CountingHandle.fired.await(10, TimeUnit.SECONDS), "无key的online定时器必须照常触发一次");
			Assertions.assertEquals(1, CountingHandle.RUNS.get());
		}
	}
}
