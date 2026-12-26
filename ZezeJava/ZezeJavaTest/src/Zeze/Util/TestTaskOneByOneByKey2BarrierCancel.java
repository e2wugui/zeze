package Zeze.Util;
import harness.Fast;
import harness.FastServerIds;
import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import Zeze.Application;
import Zeze.Config;
import Zeze.Transaction.DispatchMode;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.Logger;
import org.apache.logging.log4j.core.appender.AbstractAppender;
import org.apache.logging.log4j.core.config.Property;
import org.junit.jupiter.api.parallel.Isolated;

/**
 * FND12 util-03回归：TaskOneByOneByKey2.executeCyclicBarrier 桶派发失败无补偿清理。
 * 任一桶提交失败（池未初始化ISE/自定义executor拒绝REE）时异常裸传：barrier 计数永不归零，
 * 已入队并已 reach 的桶 submitted 认领永久为 true——该桶（及其哈希映射的全部 key）永久
 * 停摆并无界增长。base 家族有完善失败清理+cancel，Key2 移植遗漏。
 * 修复：Barrier 补内部 canceled 语义——reach 见 canceled 返回 true（任务照常消费），
 * cancel 解冻已 reach 的桶；executeCyclicBarrier 失败即 cancel 后重抛首个异常。
 * <p>
 * 复现：自定义 executor 首次 execute 抛 REE（此后内联直跑，单线程确定序）。多 key 跨桶
 * 屏障（concurrencyLevel=4）首桶派发被拒：断言 REE 重抛、屏障回调不执行；随后向同批 key
 * 提交普通任务，修复前被毒桶队列头的屏障任务 reach 返回 false 押死认领，后续任务永不执行
 * （计数器短缺，断言失败）；修复后屏障任务变为 no-op 继续消费，全部任务完成。
 */
@Fast
@Isolated // 同步观察派发回滚日志。
public final class TestTaskOneByOneByKey2BarrierCancel {
	@Test
	public void inlineBacklogCannotReverseBarrierOrderAcrossBuckets() {
		var rejected = new AtomicBoolean(true);
		var queue = new TaskOneByOneByKey2(2, command -> {
			if (rejected.get())
				throw new RejectedExecutionException();
			command.run();
		});
		var keys = List.of(0, 1);
		var order = new ArrayList<String>();
		var first = new AtomicBoolean(true);
		// 两桶均保留积压任务，无论哪桶先派发，首个旧任务都会重入提交同一组键。
		for (var key : keys) {
			assertThrows(RejectedExecutionException.class, () -> TaskSpec.ofAction(() -> {
				if (first.getAndSet(false))
					queue.executeCyclicBarrier(keys, "inner", () -> order.add("inner"), DispatchMode.Normal);
			}).dispatchMode(DispatchMode.Normal).executeOneByOne(key, queue));
		}
		rejected.set(false);
		queue.executeCyclicBarrier(keys, "outer", () -> order.add("outer"), DispatchMode.Normal);
		for (var key : keys)
			TaskSpec.ofAction(() -> order.add("after" + key)).executeOneByOne(key, queue);
		assertEquals(List.of("outer", "inner", "after0", "after1"), order);
	}

	@Test
	public void shutdownDuringDispatchPreservesOnlyAcceptedBarrier() {
		for (boolean reject : List.of(true, false)) {
			var calls = new AtomicInteger();
			class Executor implements java.util.concurrent.Executor {
				final TaskOneByOneByKey2 queue = new TaskOneByOneByKey2(1, this);
				int attempts;

				@Override
				public void execute(Runnable command) {
					if (++attempts == 1) {
						TaskOneByOneByKey2.cancelPendingDispatches(this);
						TaskSpec.ofAction(() -> {}).executeOneByOne(0, queue);
						if (reject)
							throw new RejectedExecutionException();
					} else
						command.run();
				}
			}
			var queue = new Executor().queue;
			Runnable submit = () -> queue.executeCyclicBarrier(List.of(0), "shutdown", calls::incrementAndGet, null);
			if (reject)
				assertThrows(RejectedExecutionException.class, submit::run);
			else
				submit.run();
			TaskSpec.ofAction(() -> {}).executeOneByOne(0, queue);
			assertEquals(reject ? 0 : 1, calls.get());
			assertEquals(0, queue.getQueueSize(0));
		}
	}

	@Test
	public void rejectedLastBucketCannotRunActionDuringRecovery() {
		verifyLastBucketRejection((queue, calls) -> queue.executeCyclicBarrier(List.of(0, 1),
				"action", calls::incrementAndGet, null), false);
	}

	@Test
	public void rejectedModeSwitchCannotRunBarrierDuringRecovery() {
		verifyLastBucketRejection((queue, calls) -> queue.executeCyclicBarrier(List.of(0, 1),
				"switch", calls::incrementAndGet, DispatchMode.Critical), true);
	}

	@Test
	public void rejectedLastBucketCannotRunProcedureDuringRecovery() throws Exception {
		var config = new Config();
		config.setServerId(FastServerIds.TEST_KEY2_BARRIER_CANCEL);
		config.setDefaultTableConf(new Config.TableConf());
		var db = new Config.DatabaseConf();
		db.setDatabaseUrl("key2_barrier_" + config.getServerId());
		config.getDatabaseConfMap().put("", db);
		config.setServiceManager("disable");
		var app = new Application("Key2BarrierCancel", config);
		try {
			app.start();
			verifyLastBucketRejection((queue, calls) -> queue.executeCyclicBarrier(List.of(0, 1),
					app.newProcedure(() -> {
						calls.incrementAndGet();
						return 0;
					}, "procedure"), null), false);
		} finally {
			app.stop();
		}
	}

	private static void verifyLastBucketRejection(java.util.function.BiConsumer<TaskOneByOneByKey2, AtomicInteger> submit,
												 boolean switchMode) {
		var failure = new RejectedExecutionException("last bucket");
		var attempts = new AtomicInteger();
		var queue = new TaskOneByOneByKey2(2, task -> {
			int attempt = attempts.incrementAndGet();
			if (switchMode && attempt <= 2)
				throw new RejectedExecutionException("old task");
			if (attempt == (switchMode ? 6 : 2))
				throw failure;
			task.run();
		});
		var backlog = new AtomicInteger();
		if (switchMode) {
			for (var key : List.of(0, 1))
				assertThrows(RejectedExecutionException.class, () -> TaskSpec.ofAction(backlog::incrementAndGet)
						.dispatchMode(DispatchMode.Normal).executeOneByOne(key, queue));
		}
		var calls = new AtomicInteger();
		var ordinary = new int[2];
		var logger = (Logger)LogManager.getLogger(TaskOneByOneByKey2.class);
		var observer = new AbstractAppender("Key2Recovery", null, null, false, Property.EMPTY_ARRAY) {
			@Override
			public void append(LogEvent event) {
				if (event.getThrown() == failure) {
					// 派发票据已回滚，外层提交还未捕获异常。此时新任务可以重新认领桶。
					TaskSpec.ofAction(() -> ordinary[0]++).executeOneByOne(0, queue);
					TaskSpec.ofAction(() -> ordinary[1]++).executeOneByOne(1, queue);
				}
			}
		};
		observer.start();
		logger.addAppender(observer);
		try {
			assertSame(failure, assertThrows(RejectedExecutionException.class, () -> submit.accept(queue, calls)));
		} finally {
			logger.removeAppender(observer);
			observer.stop();
		}
		assertArrayEquals(new int[]{1, 1}, ordinary);
		assertEquals(switchMode ? 2 : 0, backlog.get());
		assertEquals(0, calls.get());
		submit.accept(queue, calls);
		assertEquals(1, calls.get());
	}

	// 首次派发拒绝、此后内联直跑：保证失败窗口确定且后续驱动单线程确定序。
	private static final class RejectOnceExecutor implements java.util.concurrent.Executor {
		boolean rejected;

		@Override
		public void execute(Runnable command) {
			if (!rejected) {
				rejected = true;
				throw new RejectedExecutionException("reject once (FND12 util-03)");
			}
			command.run();
		}
	}

	@Test
	public void testDispatchFailureCancelsBarrierAndUnfreezesBuckets() {
		var executor = new RejectOnceExecutor();
		var key2 = new TaskOneByOneByKey2(4, executor);
		var barrierRan = new AtomicBoolean();
		var ranCount = new int[64];

		// 多 key 跨桶：首个提交桶的派发被拒，屏障失败并重抛首个异常。
		List<Integer> keys = new ArrayList<>();
		for (int k = 0; k < 64; k++)
			keys.add(k);
		assertThrows(RejectedExecutionException.class, () -> key2.executeCyclicBarrier(keys,
				"ByKey2Barrier", () -> barrierRan.set(true), null));
		assertFalse(barrierRan.get(), "派发失败的屏障回调不得执行");

		// 同批 key 提交普通任务：全部同步完成（内联 executor），被毒桶不被冻结。
		// 修复前：毒桶队列头的屏障任务押死认领，该桶映射的 key 计数短缺。
		for (int k = 0; k < 64; k++) {
			final var kk = k;
			TaskSpec.ofFunc0(() -> {
				ranCount[kk]++;
				return null;
			}).executeOneByOne(kk, key2);
		}
		for (int k = 0; k < ranCount.length; k++)
			assertEquals(1, ranCount[k], "key " + k);
		assertFalse(barrierRan.get(), "取消屏障不得在恢复后执行");
	}
}
