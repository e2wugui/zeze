package Zeze.Component;

import static java.util.Objects.requireNonNull;

import org.jspecify.annotations.Nullable;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import Zeze.Net.Binary;
import Zeze.Serialize.ByteBuffer;
import Zeze.Transaction.Transaction;
import Zeze.Transaction.TransactionLevel;
import Zeze.Util.TaskSpec;
import harness.Fast;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Isolated;

@Fast
@Isolated
public class TestTimerNamedReplacement {
	private static final AtomicInteger replacementCalls = new AtomicInteger();
	private static final AtomicInteger OldCalls = new AtomicInteger();
	private static volatile @Nullable CountDownLatch replacementFired;

	public static class OldHandle implements TimerHandle {
		@Override
		public void onTimer(TimerContext context) {
			Transaction.whileCommit(OldCalls::incrementAndGet);
		}
	}

	public static class ReplacementHandle implements TimerHandle {
		@Override
		public void onTimer(TimerContext context) {
			Transaction.whileCommit(() -> {
				replacementCalls.incrementAndGet();
				requireNonNull(replacementFired).countDown();
			});
		}
	}

	private static void deliverCancel(TimerTestEnv env, String id) throws Exception {
		var handle = requireNonNull(requireNonNull(env.app.redirect).handles.get("Zeze.Component.Timer:redirectCancel"));
		Assertions.assertEquals(TransactionLevel.None, handle.requestTransactionLevel);
		var params = ByteBuffer.Allocate();
		params.WriteULong(0);
		params.WriteString(id);
		handle.requestHandle.call(env.app.getConfig().getServerId(), new Binary(params));
	}

	@Test
	void lateRemoteCancelPreservesLocalReplacement() throws Exception {
		replacementFired = new CountDownLatch(1);
		try (var env = new TimerTestEnv("RemoteCancelReplacement")) {
			var id = "replacement";
			env.transaction(() -> {
				Assertions.assertTrue(env.timer.scheduleNamed(id, TimerSpec.ofDelay(60_000).times(1), ReplacementHandle.class));
				Assertions.assertTrue(env.timer.scheduleNamed("cron", TimerTestEnv.pendingCron(), OldHandle.class));
				return 0;
			});
			var simple = requireNonNull(env.timer.timerFutures.get(id));
			var cron = requireNonNull(env.timer.timerFutures.get("cron"));
			deliverCancel(env, id);
			deliverCancel(env, "cron");
			Assertions.assertSame(simple, env.timer.timerFutures.get(id));
			Assertions.assertSame(cron, env.timer.timerFutures.get("cron"));
			Assertions.assertFalse(cron.isCancelled());
			Assertions.assertFalse(simple.isCancelled());
			TimerTestEnv.firePending(simple);
			Assertions.assertNull(env.timer.timerFutures.get(id));
			Assertions.assertTrue(requireNonNull(replacementFired).await(5, TimeUnit.SECONDS));
		}
	}

	@Test
	void remoteCancelChecksOwnershipAndOnlyRemovesTheCapturedFutureOnCommit() throws Exception {
		try (var env = new TimerTestEnv("RemoteCancelOwnership", true)) {
			var provider = requireNonNull(env.app.getProviderApp());
			var impl = Zeze.Arch.ProviderApp.class.getDeclaredField("providerImplement");
			impl.setAccessible(true);
			impl.set(provider, new Zeze.Game.ProviderWithOnline() {
				{
					online = requireNonNull(env.online);
					onlineSetMap.put("", online);
				}
			});
			env.timer.initializeOnlineTimer(provider);
			var futures = env.timer.timerFutures;
			var online = new CompletableFuture<Void>();
			var role = new CompletableFuture<Void>();
			var remote = new CompletableFuture<Void>();
			var orphan = new CompletableFuture<Void>();
			var replacement = new CompletableFuture<Void>();
			env.transaction(() -> {
				env.timer.tAccountTimers().getOrAdd("online");
				requireNonNull(env.online)._tRoleTimers().getOrAdd("role");
				env.timer.tIndexs().getOrAdd("remote").setServerId(env.app.getConfig().getServerId() + 1);
				return 0;
			});
			futures.put("online", online);
			futures.put("role", role);
			futures.put("remote", remote);
			futures.put("orphan", orphan);
			deliverCancel(env, "online");
			Assertions.assertSame(online, futures.get("online"));
			Assertions.assertFalse(online.isCancelled());
			deliverCancel(env, "role");
			Assertions.assertSame(role, futures.get("role"));
			Assertions.assertFalse(role.isCancelled());
			deliverCancel(env, "remote");
			Assertions.assertTrue(remote.isCancelled());
			Assertions.assertNull(futures.get("remote"));
			Assertions.assertEquals(1, env.app.newProcedure(() -> {
				deliverCancel(env, "orphan");
				return 1;
			}, "rollbackCancel").call());
			Assertions.assertSame(orphan, futures.get("orphan"));
			Assertions.assertFalse(orphan.isCancelled());
			env.transaction(() -> {
				Transaction.whileCommit(() -> futures.put("orphan", replacement));
				deliverCancel(env, "orphan");
				return 0;
			});
			Assertions.assertSame(replacement, futures.get("orphan"));
			Assertions.assertFalse(replacement.isCancelled());
			deliverCancel(env, "orphan");
			Assertions.assertTrue(replacement.isCancelled());
			Assertions.assertNull(futures.get("orphan"));
		}
	}

	@Test
	void replacementDispatchMustEnqueueEvenWhenItsFutureCompletesNormally() throws Exception {
		try (var env = new TimerTestEnv("MissingReplacementDispatch");
			 var queue = new TimerTestEnv.QueueBlock("missing-dispatch-" + env.app.getConfig().getServerId())) {
			var timerId = "missing-dispatch";
			// 模拟派发任务正常返回却没有把回调送入同键队列。
			env.timer.installFuture(timerId, 60_000, false, TaskSpec.ofAction(() -> {}));
			var task = requireNonNull(env.timer.timerFutures.get(timerId));
			Assertions.assertThrows(AssertionError.class, () -> queue.drainAndFireReplacement(env.timer, timerId));
			Assertions.assertEquals(Future.State.SUCCESS, task.state());
			queue.drain(); // 断言失败也必须释放同键队列。
		}
	}

	@Test
	public void replacingNamedTimerPreservesReplacementAfterQueuedSimpleFire() throws Exception {
		assertReplacementFires(false);
	}

	@Test
	public void replacingNamedTimerPreservesReplacementAfterQueuedCronFire() throws Exception {
		assertReplacementFires(true);
	}

	private static void assertReplacementFires(boolean cron) throws Exception {
		OldCalls.set(0);
		replacementCalls.set(0);
		replacementFired = new CountDownLatch(1);
		try (var env = new TimerTestEnv("TestTimerNamedReplacement");
			 var queue = new TimerTestEnv.QueueBlock("named-replacement-" + env.app.getConfig().getServerId())) {
			var timerId = "named-replacement";
			TimerSpec original = cron
					? TimerTestEnv.pendingCron().times(1).oneByOneKey(queue.key)
					: TimerSpec.ofDelay(0).times(1).oneByOneKey(queue.key);
			env.transaction(() -> {
				Assertions.assertTrue(env.timer.scheduleNamed(timerId, original, OldHandle.class));
				return 0L;
			});
			if (cron)
				TimerTestEnv.firePending(env.timer.timerFutures.get(timerId));
			queue.awaitDispatch(env.timer.timerFutures.get(timerId));

			env.transaction(() -> {
				Assertions.assertTrue(env.timer.scheduleNamed(timerId,
						TimerSpec.ofDelay(60_000).times(1).oneByOneKey(queue.key), ReplacementHandle.class));
				return 0L;
			});
			queue.drainAndFireReplacement(env.timer, timerId);

			Assertions.assertTrue(requireNonNull(replacementFired).await(5, TimeUnit.SECONDS),
					"replacement must fire even after the old queued fire is discarded");
			queue.drain();
			Assertions.assertEquals(1, replacementCalls.get());
			Assertions.assertEquals(0, OldCalls.get());
		}
	}
}
