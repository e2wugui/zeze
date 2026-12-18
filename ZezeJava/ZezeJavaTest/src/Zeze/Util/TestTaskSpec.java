package Zeze.Util;

import static java.util.Objects.requireNonNull;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import Zeze.Net.Protocol;
import Zeze.Transaction.DispatchMode;
import Zeze.Transaction.Procedure;
import Zeze.Transaction.Transaction;
import demo.App;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

public class TestTaskSpec {
	@org.junit.jupiter.api.BeforeEach
	public void before() {
		Task.tryInitThreadPool();
	}

	@Test
	public void testOfActionCall() {
		var count = new AtomicInteger();
		TaskSpec.ofAction(count::incrementAndGet).name("testOfActionCall").call();
		Assertions.assertEquals(1, count.get());
		// call 吞掉异常
		var result = TaskSpec.ofAction(() -> {
			count.incrementAndGet();
			throw new IllegalStateException("testOfActionCall");
		}).call();
		Assertions.assertEquals(2, count.get());
		Assertions.assertEquals(0L, result);
	}

	@Test
	public void testOfActionSubmitNowDirect() throws Exception {
		var threadId = new AtomicLong();
		var future = TaskSpec.ofAction(() -> threadId.set(Thread.currentThread().threadId()))
				.dispatchMode(DispatchMode.Direct).submitNow();
		Assertions.assertTrue(future.isDone());
		Assertions.assertEquals(Thread.currentThread().threadId(), threadId.get());

		// Direct 分支异常通过 Future 传播（TaskCompletionSource.get 抛 CompletionException）
		var futureEx = TaskSpec.ofAction(() -> {
			throw new IllegalStateException("direct");
		}).dispatchMode(DispatchMode.Direct).submitNow();
		try {
			futureEx.get(1, TimeUnit.SECONDS);
			Assertions.fail();
		} catch (java.util.concurrent.CompletionException e) {
			Assertions.assertInstanceOf(IllegalStateException.class, e.getCause());
		}
	}

	@Test
	public void testOfActionRunNowDirect() {
		var count = new AtomicInteger();
		var observed = new AtomicReference<Thread>();
		TaskSpec.ofAction(() -> {
			observed.set(Thread.currentThread());
			count.incrementAndGet();
		}).dispatchMode(DispatchMode.Direct).runNow();
		Assertions.assertSame(Thread.currentThread(), observed.get());
		Assertions.assertEquals(1, count.get()); // Direct 立即在当前线程执行
	}

	@Test
	public void testOfActionSubmitNowCritical() throws Exception {
		var threadName = new AtomicReference<@Nullable String>();
		var future = TaskSpec.ofAction(() -> threadName.set(Thread.currentThread().getName()))
				.name("testOfActionSubmitNowCritical").dispatchMode(DispatchMode.Critical).submitNow();
		future.get(10, TimeUnit.SECONDS);
		Assertions.assertNotNull(threadName.get());
		Assertions.assertTrue(requireNonNull(threadName.get()).startsWith("ZezeCriticalPool"), threadName.get());
	}

	@Test
	public void testOfActionRunNow() {
		var done = new TaskCompletionSource<Long>();
		TaskSpec.ofAction(() -> done.setResult(Thread.currentThread().threadId()))
				.name("testOfActionRunNow").runNow();
		long poolThreadId = done.get(10, TimeUnit.SECONDS);
		Assertions.assertNotEquals(Thread.currentThread().threadId(), poolThreadId);
	}

	@Test
	public void testOfActionScheduleNow() throws Exception {
		long start = System.nanoTime();
		var elapsed = new CompletableFuture<Long>();
		ScheduledFuture<?> future = TaskSpec.ofAction(() -> elapsed.complete(System.nanoTime() - start))
				.name("testOfActionScheduleNow")
				.scheduleNow(50);
		future.get(10, TimeUnit.SECONDS);
		Assertions.assertTrue(elapsed.get(10, TimeUnit.SECONDS) >= TimeUnit.MILLISECONDS.toNanos(50));
	}

	@Test
	public void testOfActionSchedule() throws Exception {
		// 事务外：与 scheduleNow 等价
		var done = new TaskCompletionSource<Boolean>();
		TaskSpec.ofAction(() -> done.setResult(true)).name("testOfActionSchedule").schedule(10);
		Assertions.assertTrue(done.get(10, TimeUnit.SECONDS));
	}

	@Test
	public void testOfActionScheduleNowPeriodCancel() throws Exception {
		var count = new AtomicInteger();
		var rounds = new CountDownLatch(3);
		var future = TaskSpec.ofAction(() -> {
			count.incrementAndGet();
			rounds.countDown();
		}).name("testOfActionScheduleNowPeriodCancel").schedulePeriodNow(10, 50);
		try {
			Assertions.assertTrue(rounds.await(10, TimeUnit.SECONDS));
		} finally {
			future.cancel(false);
		}
		Assertions.assertTrue(future.isCancelled());
		var countAfterCancel = count.get();
		Thread.sleep(200);
		Assertions.assertEquals(countAfterCancel, count.get()); // cancel 之后不再执行
	}

	@Test
	public void testOfActionScheduleAtNow() {
		var now = java.util.Calendar.getInstance();
		now.add(java.util.Calendar.MINUTE, 2);
		var calls = new AtomicInteger();
		var future = TaskSpec.ofAction(calls::incrementAndGet)
				.name("testOfActionScheduleAtNow")
				.scheduleAtPeriodNow(now.get(java.util.Calendar.HOUR_OF_DAY), now.get(java.util.Calendar.MINUTE), 60_000);
		try {
			Assertions.assertFalse(future.isDone());
			Assertions.assertTrue(future.getDelay(TimeUnit.SECONDS) <= 120);
		} finally {
			Assertions.assertTrue(future.cancel(false));
		}
		Assertions.assertTrue(future.isCancelled());
		Assertions.assertEquals(0, calls.get());
	}

	@Test
	public void testOfFuncCall() {
		Assertions.assertEquals(123L, (long)TaskSpec.ofFunc(() -> 123L).name("testOfFuncCall").call());
		// 异常返回 Procedure.Exception
		Assertions.assertEquals(Procedure.Exception, (long)TaskSpec.ofFunc(() -> {
			throw new IllegalStateException("testOfFuncCall");
		}).call());
	}

	@Test
	public void testOfFuncErrorHandle() {
		var handled = new AtomicLong(-1);
		// p == null => isRequestSaved，结果非0时回调 errorHandle
		long r = TaskSpec.ofFunc(() -> 1L, null, (p, code) -> handled.set(code)).call();
		Assertions.assertEquals(1L, r);
		Assertions.assertEquals(1L, handled.get());
		// 结果为 0 不回调
		handled.set(-1);
		Assertions.assertEquals(0L, (long)TaskSpec.ofFunc(() -> 0L, null, (p, code) -> handled.set(code)).call());
		Assertions.assertEquals(-1L, handled.get());
		// p 非 null 且是请求：onError 收到的就是传入的 p
		var stub = new StubProtocol();
		var got = new AtomicReference<@Nullable Protocol<?>>();
		Assertions.assertEquals(2L, TaskSpec.ofFunc(() -> 2L, stub, (p, code) -> {
			got.set(p);
			handled.set(code);
		}).call());
		Assertions.assertSame(stub, got.get());
		Assertions.assertEquals(2L, handled.get());
	}

	/**
	 * 协议版 ofFunc 直接提交 OneByOne（拍平后不再套内层 call()）：
	 * 队列执行走 callRaw，错误回发必须照常触发。
	 */
	@Test
	public void testOfFuncProtocolOneByOne() throws Exception {
		var oo = new TaskOneByOneByKey();
		var handled = new CompletableFuture<Long>();
		TaskSpec.ofFunc(() -> 1L, null, (p, code) -> handled.complete(code))
				.name("testOfFuncProtocolOneByOne")
				.executeOneByOne("protoKey", oo);
		Assertions.assertEquals(1L, handled.get(10, TimeUnit.SECONDS));
	}

	/**
	 * 协议版载荷的默认任务名 = 协议类名（无协议时回退载荷类名），name 显式覆盖。
	 */
	@Test
	public void testOfFuncProtocolLogName() {
		var noop = new TaskOneByOneByKey(64, r -> {
		}); // no-op executor：任务入队后不执行
		var stub = new StubProtocol();
		TaskSpec.ofFunc(() -> 0L, stub).executeOneByOne("k1", noop);
		TaskSpec.ofFunc(() -> 0L, null).name("TestTaskSpec.NoProtoNamedFunc").executeOneByOne("k2", noop);
		TaskSpec.ofFunc(() -> 0L, stub).name("TestTaskSpec.NamedProtocolFunc").executeOneByOne("k3", noop);
		FuncLong unnamed = () -> 0L;
		TaskSpec.ofFunc(unnamed).executeOneByOne("k4", noop); // 无协议无名字：默认 lambda 类名
		var dump = noop.toString();
		Assertions.assertTrue(dump.contains(StubProtocol.class.getName()), dump);
		Assertions.assertTrue(dump.contains(unnamed.getClass().getName()), dump);
		Assertions.assertTrue(dump.contains("TestTaskSpec.NoProtoNamedFunc"), dump);
		Assertions.assertTrue(dump.contains("TestTaskSpec.NamedProtocolFunc"), dump);
	}

	@Test
	public void testOfFuncSubmitNowDirect() throws Exception {
		var future = TaskSpec.ofFunc(() -> 456L).dispatchMode(DispatchMode.Direct).submitNow();
		Assertions.assertEquals(456L, (long)future.get(1, TimeUnit.SECONDS));
	}

	@Test
	public void testOfFuncRunNow() throws Exception {
		var done = new TaskCompletionSource<Boolean>();
		TaskSpec.ofFunc(() -> {
			done.setResult(true);
			return 0L;
		}).name("testOfFuncRunNow").runNow();
		Assertions.assertTrue(done.get(10, TimeUnit.SECONDS));
	}

	@Test
	public void testOfFunc0ScheduleNow() throws Exception {
		Future<String> future = TaskSpec.ofFunc0(() -> "ok").scheduleNow(10);
		Assertions.assertEquals("ok", future.get(10, TimeUnit.SECONDS));

		// 异常经 Future 传播
		Future<Long> futureEx = TaskSpec.<Long>ofFunc0(() -> {
			throw new IllegalStateException("ofFunc0");
		}).scheduleNow(10);
		try {
			futureEx.get(10, TimeUnit.SECONDS);
			Assertions.fail();
		} catch (ExecutionException e) {
			Assertions.assertInstanceOf(IllegalStateException.class, e.getCause());
		}
	}

	@Test
	public void testOfFunc0SubmitNow() throws Exception {
		// ofFunc0 获得池调度动词（新增能力）：返回值与异常经 Future 传播
		Future<String> future = TaskSpec.ofFunc0(() -> "ok").submitNow();
		Assertions.assertEquals("ok", future.get(10, TimeUnit.SECONDS));

		Future<Long> futureEx = TaskSpec.<Long>ofFunc0(() -> {
			throw new IllegalStateException("ofFunc0.submitNow");
		}).submitNow();
		try {
			futureEx.get(10, TimeUnit.SECONDS);
			Assertions.fail();
		} catch (ExecutionException e) {
			Assertions.assertInstanceOf(IllegalStateException.class, e.getCause());
		}
	}

	@Test
	@SuppressWarnings("DataFlowIssue") // 故意违反非空契约，验证错误在工厂入口报告。
	public void testFactoriesRejectNullPayloads() {
		Assertions.assertThrows(NullPointerException.class, () -> TaskSpec.ofAction(null));
		Assertions.assertThrows(NullPointerException.class, () -> TaskSpec.ofFunc(null));
		Assertions.assertThrows(NullPointerException.class, () -> TaskSpec.ofFunc(null, null));
		Assertions.assertThrows(NullPointerException.class, () -> TaskSpec.ofFunc(null, null, null));
		Assertions.assertThrows(NullPointerException.class, () -> TaskSpec.ofFunc0(null));
		Assertions.assertThrows(NullPointerException.class, () -> TaskSpec.ofProcedure(null));
		Assertions.assertThrows(NullPointerException.class, () -> TaskSpec.ofProcedure(null, null));
		Assertions.assertThrows(NullPointerException.class, () -> TaskSpec.ofProcedure(null, null, null));
		Assertions.assertThrows(NullPointerException.class,
				() -> TaskSpec.ofProcedureOut(null, new OutObject<>(), null));
	}

	@Test
	@SuppressWarnings("DataFlowIssue")
	public void testProcedureOutRejectsNullHolder() throws Exception {
		App.Instance.Start();
		var procedure = requireNonNull(App.Instance.Zeze).newProcedure(() -> 0L, "TestTaskSpec.nullOutProtocol");
		Assertions.assertThrows(NullPointerException.class, () -> TaskSpec.ofProcedureOut(procedure, null, null));
	}

	@Test
	public void testOfProcedure() throws Exception {
		App.Instance.Start();
		var calls = new ArrayList<String>();
		Assertions.assertEquals(0L, (long)TaskSpec.ofProcedure(
				requireNonNull(App.Instance.Zeze).newProcedure(() -> {
					calls.add("call");
					return 0L;
				}, "TestTaskSpec.ofProcedure.call")).call());

		var future = TaskSpec.ofProcedure(
				App.Instance.Zeze.newProcedure(() -> {
					calls.add("submitNow");
					return 0L;
				}, "TestTaskSpec.ofProcedure.submitNow")).submitNow();
		Assertions.assertEquals(0L, (long)future.get(10, TimeUnit.SECONDS));

		// from 版（from 为 null 等价无协议）
		Assertions.assertEquals(0L, (long)TaskSpec.ofProcedure(
				App.Instance.Zeze.newProcedure(() -> {
					calls.add("from");
					return 0L;
				}, "TestTaskSpec.ofProcedure.from"), null).call());
		// outProtocol 分支（value 未被过程设置时 from 为 null）
		var out = new OutObject<Protocol<?>>();
		Assertions.assertEquals(0L, (long)TaskSpec.ofProcedureOut(
				App.Instance.Zeze.newProcedure(() -> {
					calls.add("outProtocol");
					return 0L;
				}, "TestTaskSpec.ofProcedure.outProtocol"), out, null).call());
		Assertions.assertNull(out.value);
		Assertions.assertEquals(java.util.List.of("call", "submitNow", "from", "outProtocol"), calls);
	}

	/**
	 * 协议版 Procedure 载荷同受"事务内 Direct 拒绝"保护（isProcedurePayload）。
	 */
	@Test
	public void testOfProcedureProtocolDirectInTxnRejected() throws Exception {
		App.Instance.Start();
		var result = requireNonNull(App.Instance.Zeze).newProcedure(() -> {
			try {
				TaskSpec.ofProcedure(requireNonNull(App.Instance.Zeze).newProcedure(() -> 0L, "TestTaskSpec.protoProc"), null)
						.dispatchMode(DispatchMode.Direct).run();
				Assertions.fail();
			} catch (IllegalArgumentException expected) {
				// 预期拒绝
			}
			try {
				TaskSpec.ofProcedureOut(requireNonNull(App.Instance.Zeze).newProcedure(() -> 0L, "TestTaskSpec.protoProcOut"),
						new OutObject<>(), null).dispatchMode(DispatchMode.Direct).run();
				Assertions.fail();
			} catch (IllegalArgumentException expected) {
				// 预期拒绝
			}
			return 0L;
		}, "testOfProcedureProtocolDirectInTxnRejected").call();
		Assertions.assertEquals(0L, result);
	}

	@Test
	public void testRunDeferInTransaction() throws Exception {
		App.Instance.Start();
		var order = new ArrayList<String>();
		var txnThread = new AtomicLong();
		var deferredThread = new CompletableFuture<Long>();
		var result = requireNonNull(App.Instance.Zeze).newProcedure(() -> {
			// 运行中的事务内 run：应延迟到事务提交后异步执行
			txnThread.set(Thread.currentThread().threadId());
			TaskSpec.ofAction(() -> {
				synchronized (order) {
					order.add("deferred");
				}
				deferredThread.complete(Thread.currentThread().threadId());
			}).name("testRunDeferInTransaction.deferred").run();
			requireNonNull(Transaction.getCurrent()).verifyRunning();
			synchronized (order) {
				order.add("inTxn");
			}
			return 0L;
		}, "testRunDeferInTransaction").call();
		Assertions.assertEquals(0L, result);
		// 提交后 deferred 被异步执行
		long thread = deferredThread.get(10, TimeUnit.SECONDS);
		synchronized (order) {
			Assertions.assertEquals(java.util.List.of("inTxn", "deferred"), order);
		}
		Assertions.assertNotEquals(txnThread.get(), thread);
	}

	@Test
	public void testOfProcedureRunDeferInTransaction() throws Exception {
		App.Instance.Start();
		var called = new TaskCompletionSource<Boolean>();
		var result = requireNonNull(App.Instance.Zeze).newProcedure(() -> {
			// 运行中的事务内 ofProcedure().run()：延迟到提交后执行
			TaskSpec.ofProcedure(requireNonNull(App.Instance.Zeze).newProcedure(() -> {
				called.setResult(true);
				return 0L;
			}, "TestTaskSpec.deferredProc")).run();
			Assertions.assertFalse(called.isDone());
			return 0L;
		}, "testOfProcedureRunDeferInTransaction").call();
		Assertions.assertEquals(0L, result);
		Assertions.assertTrue(called.get(10, TimeUnit.SECONDS));
	}

	@Test
	public void testRunDirectDeferInTransaction() throws Exception {
		App.Instance.Start();
		var order = new ArrayList<String>();
		var txnThread = new AtomicLong();
		var deferredThread = new AtomicLong();
		var result = requireNonNull(App.Instance.Zeze).newProcedure(() -> {
			// Direct 不再跳过事务：运行中的事务内 run() 同样延迟到事务提交后执行
			txnThread.set(Thread.currentThread().threadId());
			TaskSpec.ofAction(() -> {
				deferredThread.set(Thread.currentThread().threadId());
				synchronized (order) {
					order.add("deferred");
				}
			}).name("testRunDirectDeferInTransaction.deferred").dispatchMode(DispatchMode.Direct).run();
			synchronized (order) {
				order.add("inTxn");
			}
			return 0L;
		}, "testRunDirectDeferInTransaction").call();
		Assertions.assertEquals(0L, result);
		// Direct 延迟时在 commit 回调中于提交线程同步执行，call() 返回时已执行完，无需等待
		synchronized (order) {
			Assertions.assertEquals(java.util.List.of("inTxn", "deferred"), order);
		}
		Assertions.assertEquals(txnThread.get(), deferredThread.get());
	}

	@Test
	public void testRunDirectProcedureInTxnRejected() throws Exception {
		App.Instance.Start();
		var result = requireNonNull(App.Instance.Zeze).newProcedure(() -> {
			// ofProcedure + Direct 在事务内 run()：commit 回调中无法再开事务，fail-fast 拒绝
			try {
				TaskSpec.ofProcedure(requireNonNull(App.Instance.Zeze).newProcedure(() -> 0L, "TestTaskSpec.guardProc"))
						.dispatchMode(DispatchMode.Direct).run();
				Assertions.fail();
			} catch (IllegalArgumentException expected) {
				// 预期拒绝
			}
			return 0L;
		}, "testRunDirectProcedureInTxnRejected").call();
		Assertions.assertEquals(0L, result);
	}

	// ========== fail-fast 校验 ==========

	@Test
	public void testConsumedSingleUse() {
		var spec = TaskSpec.ofAction(() -> {
		});
		spec.call();
		Assertions.assertThrows(IllegalStateException.class, () -> spec.name("x"));
		Assertions.assertThrows(IllegalStateException.class, () -> spec.run());
	}

	@Test
	public void testCallRejectsAsyncOptions() {
		Assertions.assertThrows(IllegalArgumentException.class,
				() -> TaskSpec.ofAction(() -> {}).dispatchMode(DispatchMode.Critical).call());
		Assertions.assertThrows(IllegalArgumentException.class,
				() -> TaskSpec.ofAction(() -> {}).timeout(1000).call());
		Assertions.assertThrows(IllegalArgumentException.class,
				() -> TaskSpec.ofAction(() -> {}).onCancel(() -> {}).call());
	}

	@Test
	public void testScheduleRejectsDispatchMode() {
		Assertions.assertThrows(IllegalArgumentException.class,
				() -> TaskSpec.ofAction(() -> {}).dispatchMode(DispatchMode.Critical).scheduleNow(10));
		Assertions.assertThrows(IllegalArgumentException.class,
				() -> TaskSpec.ofAction(() -> {}).onCancel(() -> {}).schedule(10));
	}

	@Test
	public void testScheduleOfFuncAndProcedure() throws Exception {
		// FuncLong 载荷：单次触发的结果码经 Future 传播
		Assertions.assertEquals(7L, (long)TaskSpec.ofFunc(() -> 7L).name("testScheduleFunc").scheduleNow(10).get(10, TimeUnit.SECONDS));
		// 周期形态结果丢弃，仅验证不抛异常、确实触发
		var count = new AtomicLong();
		var period = TaskSpec.ofFunc(() -> {
			count.incrementAndGet();
			return 0L;
		}).schedulePeriodNow(10, 30);
		try {
			for (int i = 0; i < 100 && count.get() < 2; i++)
				Thread.sleep(20);
			Assertions.assertTrue(count.get() >= 2);
		} finally {
			period.cancel(true);
		}
		// Procedure 载荷
		App.Instance.Start();
		var procCount = new AtomicLong();
		TaskSpec.ofProcedure(requireNonNull(App.Instance.Zeze).newProcedure(procCount::incrementAndGet,
				"TestTaskSpec.scheduleProc")).scheduleNow(10).get(10, TimeUnit.SECONDS);
		Assertions.assertEquals(1L, procCount.get());
	}

	@Test
	public void testOneByOneValidation() {
		var oo = new TaskOneByOneByKey();
		Assertions.assertThrows(IllegalArgumentException.class,
				() -> TaskSpec.ofAction(() -> {}).timeout(1000).executeOneByOne(1, oo));
	}

	// ========== executeOneByOne（原 TestOneByOneSpec） ==========

	/**
	 * 3 种 key 型的 ofAction 在 ByKey（base 家族）上提交并全部执行完。
	 */
	@Test
	public void testOneByOne3KeyTypes() throws Exception {
		var oo = new TaskOneByOneByKey();
		var objectKey = new Sequence(100);
		var intKey = new Sequence(100);
		var longKey = new Sequence(100);
		for (int i = 0; i < 100; i++) {
			TaskSpec.ofAction(objectKey.next()).executeOneByOne("objectKey", oo);
			TaskSpec.ofAction(intKey.next()).executeOneByOne(1, oo);
			TaskSpec.ofAction(longKey.next()).executeOneByOne(2L, oo);
		}
		objectKey.verify();
		intKey.verify();
		longKey.verify();
	}

	/**
	 * 同 key 严格串行：非原子 int 自增不丢失。
	 */
	@Test
	public void testOneByOneSerialBySameKey() throws Exception {
		var oo = new TaskOneByOneByKey();
		var count = new int[1];
		var sequence = new Sequence(1000);
		var done = new TaskCompletionSource<Boolean>();
		for (int i = 0; i < 1000; i++) {
			var entry = sequence.next();
			TaskSpec.ofAction(() -> {
				count[0]++;
				entry.run();
			}).executeOneByOne(1, oo);
		}
		TaskSpec.ofAction(() -> done.setResult(true)).executeOneByOne(1, oo);
		sequence.verify();
		Assertions.assertTrue(done.get(10, TimeUnit.SECONDS));
		Assertions.assertEquals(1000, count[0]);
	}

	/**
	 * Lru 实例（base 家族，Object key 装箱路径），多个 key 队列最终全部执行完。
	 */
	@Test
	public void testOneByOneByLru() throws Exception {
		var lru = new TaskOneByOneByKeyLru();
		var keys = new Sequence[7];
		for (int i = 0; i < keys.length; i++)
			keys[i] = new Sequence(i < 2 ? 15 : 14);
		try {
			for (int i = 0; i < 100; i++)
				TaskSpec.ofAction(keys[i % 7].next()).executeOneByOne(Integer.toString(i % 7), lru);
			for (var key : keys)
				key.verify();
		} finally {
			// ByKeyLru 没有公开关闭接口，必须取消内部轮转和驱逐。
			var field = TaskOneByOneByKeyLru.class.getDeclaredField("queues");
			field.setAccessible(true);
			((ConcurrentLruLike<?, ?>)field.get(lru)).close();
		}
	}

	@Test
	public void testOneByOneOfFunc() throws Exception {
		var oo = new TaskOneByOneByKey();
		var longKey = new Sequence(100);
		var intKey = new Sequence(100);
		var objectKey = new Sequence(1);
		for (int i = 0; i < 100; i++) {
			var longKeyTask = longKey.next();
			TaskSpec.ofFunc(() -> {
				longKeyTask.run();
				return 0L;
			}).executeOneByOne(1L, oo);
			var intKeyTask = intKey.next();
			TaskSpec.<@Nullable Object>ofFunc0(() -> {
				intKeyTask.run();
				return null;
			}).executeOneByOne(2, oo);
		}
		var objectKeyTask = objectKey.next();
		TaskSpec.ofFunc(() -> {
			objectKeyTask.run();
			return 0L;
		}).executeOneByOne("objectKey", oo);
		longKey.verify();
		intKey.verify();
		objectKey.verify();
	}

	/**
	 * dispatchMode(Critical) 生效：任务在 critical 线程池执行。
	 */
	@Test
	public void testOneByOneModeCritical() throws Exception {
		var oo = new TaskOneByOneByKey();
		var threadName = new TaskCompletionSource<String>();
		TaskSpec.ofAction(() -> threadName.setResult(Thread.currentThread().getName()))
				.name("testOneByOneModeCritical").dispatchMode(DispatchMode.Critical)
				.executeOneByOne("criticalKey", oo);
		var name = threadName.get(10, TimeUnit.SECONDS);
		Assertions.assertTrue(name.startsWith("ZezeCriticalPool"), name);
	}

	/**
	 * 任务名：默认 lambda 类名；显式 name 覆盖；Procedure 固定 getActionName。
	 * 用 no-op executor 的 ByKey 让任务停留在队列里，通过 toString 检查。
	 */
	@Test
	public void testOneByOneNameDefaultExplicitAndProcedure() throws Exception {
		App.Instance.Start();
		var oo = new TaskOneByOneByKey(2048, r -> {
		}); // no-op executor：任务入队后不执行
		var counter = new AtomicInteger();
		Action0 unnamed = counter::incrementAndGet;
		TaskSpec.ofAction(unnamed).executeOneByOne("k1", oo);
		TaskSpec.ofAction(counter::incrementAndGet).name("TestTaskSpec.OneByOneNamedAction").executeOneByOne("k2", oo);
		TaskSpec.ofFunc(() -> 0L).name("TestTaskSpec.OneByOneNamedFunc").executeOneByOne(3, oo);
		TaskSpec.ofProcedure(requireNonNull(App.Instance.Zeze).newProcedure(() -> 0L, "TestTaskSpec.OneByOneProcActionName"))
				.executeOneByOne("k4", oo);
		var dump = oo.toString();
		Assertions.assertTrue(dump.contains(unnamed.getClass().getName()), dump);
		Assertions.assertTrue(dump.contains("TestTaskSpec.OneByOneNamedAction"), dump);
		Assertions.assertTrue(dump.contains("TestTaskSpec.OneByOneNamedFunc"), dump);
		Assertions.assertTrue(dump.contains("TestTaskSpec.OneByOneProcActionName"), dump); // Procedure 固定 getActionName
	}

	/**
	 * onCancel + shutdown(true)：shutdown 之后提交的任务不再执行，onCancel 被同步回调。
	 */
	@Test
	public void testOneByOneOnCancelAndShutdown() {
		var oo = new TaskOneByOneByKey();
		oo.shutdown(true); // 空队列 shutdown，立即完成
		var ran = new AtomicInteger();
		var canceled = new AtomicInteger();
		TaskSpec.ofAction(ran::incrementAndGet)
				.onCancel(canceled::incrementAndGet)
				.executeOneByOne("k", oo); // shutdown 后提交：onCancel 由当前线程同步执行
		Assertions.assertEquals(1, canceled.get());
		Assertions.assertEquals(0, ran.get());
	}

	/**
	 * Key2：ofAction/ofFunc/ofFunc0/ofProcedure 提交执行、onCancel 拒绝、任务名（no-op executor 入队后 toString 检查）。
	 */
	@Test
	public void testOneByOneKey2() throws Exception {
		var oo = new TaskOneByOneByKey2();
		var first = new Sequence(100);
		var second = new Sequence(100);
		var third = new Sequence(100);
		var fourth = new Sequence(100);
		for (int i = 0; i < 100; i++) {
			TaskSpec.ofAction(first.next()).executeOneByOne(1, oo);
			var secondTask = second.next();
			TaskSpec.<@Nullable Object>ofFunc0(() -> {
				secondTask.run();
				return null;
			}).executeOneByOne(2L, oo);
			TaskSpec.ofAction(third.next()).executeOneByOne("k3", oo);
			var fourthTask = fourth.next();
			TaskSpec.ofFunc(() -> {
				fourthTask.run();
				return 0L;
			}).executeOneByOne(4, oo);
		}
		first.verify();
		second.verify();
		third.verify();
		fourth.verify();

		// Key2 不支持 onCancel
		try {
			TaskSpec.ofAction(() -> {
			}).onCancel(() -> {
			}).executeOneByOne(1, oo);
			Assertions.fail();
		} catch (IllegalArgumentException ignored) {
		}

		App.Instance.Start();
		var noop = new TaskOneByOneByKey2(1024, r -> {
		}); // no-op executor：任务入队后不执行
		TaskSpec.ofAction(() -> {}).name("TestTaskSpec.Key2NamedAction").executeOneByOne("k1", noop);
		TaskSpec.ofFunc0(() -> 0).name("TestTaskSpec.Key2NamedFunc0").executeOneByOne(7, noop);
		TaskSpec.ofProcedure(requireNonNull(App.Instance.Zeze).newProcedure(() -> 0L, "TestTaskSpec.Key2ProcActionName"))
				.executeOneByOne("k3", noop);
		var dump = noop.toString();
		Assertions.assertTrue(dump.contains("TestTaskSpec.Key2NamedAction"), dump);
		Assertions.assertTrue(dump.contains("TestTaskSpec.Key2NamedFunc0"), dump);
		Assertions.assertTrue(dump.contains("TestTaskSpec.Key2ProcActionName"), dump);
	}

	/**
	 * 省略 queue：提交到全局静态 Task.getOneByOne()。
	 */
	@Test
	public void testOneByOneGlobal() throws Exception {
		var objectKey = new Sequence(100);
		var intKey = new Sequence(1);
		for (int i = 0; i < 100; i++)
			TaskSpec.ofAction(objectKey.next()).executeOneByOne("globalKey");
		var intKeyTask = intKey.next();
		TaskSpec.ofFunc(() -> {
			intKeyTask.run();
			return 0L;
		}).executeOneByOne(1);
		objectKey.verify();
		intKey.verify();
	}

	/**
	 * int key 与 long key 走不装箱路径（含负数）。
	 */
	@Test
	public void testOneByOneIntLongKeyNegative() throws Exception {
		var oo = new TaskOneByOneByKey();
		var intKey = new Sequence(100);
		var longKey = new Sequence(100);
		for (int i = 0; i < 100; i++) {
			TaskSpec.ofAction(intKey.next()).executeOneByOne(-1, oo);
			TaskSpec.ofAction(longKey.next()).executeOneByOne(0x1234_5678_9abcL, oo);
		}
		intKey.verify();
		longKey.verify();
	}

	// 每个键单独核对提交顺序。失败由测试线程观察，不依赖工作线程抛断言。
	private static final class Sequence {
		private final CountDownLatch completed;
		private final ArrayList<Integer> actual = new ArrayList<>();
		private int submitted;

		Sequence(int count) {
			completed = new CountDownLatch(count);
		}

		Action0 next() {
			int id = submitted++;
			return () -> {
				synchronized (actual) {
					actual.add(id);
				}
				completed.countDown();
			};
		}

		void verify() throws InterruptedException {
			Assertions.assertTrue(completed.await(10, TimeUnit.SECONDS), () -> "missing=" + completed.getCount());
			synchronized (actual) {
				Assertions.assertEquals(java.util.stream.IntStream.range(0, submitted).boxed().toList(), actual);
			}
		}
	}

	private static final class StubBean implements Zeze.Serialize.Serializable {
		@Override
		public void encode(Zeze.Serialize.ByteBuffer bb) {
		}

		@Override
		public void decode(Zeze.Serialize.IByteBuffer bb) {
		}
	}

	/** isRequest 恒为 true 的最小协议实例，仅用于日志名/错误回发目标断言。 */
	private static final class StubProtocol extends Protocol<StubBean> {
		@Override
		public int getModuleId() {
			return 0;
		}

		@Override
		public int getProtocolId() {
			return 1;
		}

		StubProtocol() {
			Argument = new StubBean();
		}
	}
}
