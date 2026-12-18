package Zeze.Util;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import Zeze.Util.TaskOneByOneQueue;
import harness.Fast;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

/**
 * FND5-13 回归：TaskOneByOneQueue.submit在锁内校验executor非空、入队并认领
 * （size==1），返回的lambda在锁外execute——与停机（Task.shutdownPools先置
 * null再shutdownNow）或自定义池拒绝并发时抛RejectedExecutionException，
 * 队列非空且已认领、再无runNext派发点：后续submit全走size!=1分支返回null，
 * 该桶永久卡死，waitComplete永等（FND3-14修复的残余窗口）。
 * 修复：execute被拒时回滚认领（整队回收补偿+唤醒等待者），队列回到未派发
 * 状态，后续submit可重新认领派发。
 * FND6-07 补充回归：①ISE形态的派发失败同样回滚+原类型重抛、桶可复用；
 * ②回滚/shutdown-cancel补偿在锁外执行期间（含慢cancel）必须挡住waitComplete。
 */
@Fast
public class TestTaskOneByOneRejectRecover {

	private static final class FlagTask extends TaskOneByOneQueue.Task {
		final AtomicBoolean ran;

		FlagTask(String name, AtomicBoolean ran) {
			super(name, null, null);
			this.ran = ran;
		}

		@Override
		public boolean isBarrier() {
			return false;
		}

		@Override
		public boolean process(TaskOneByOneQueue.BatchTask batch) {
			ran.set(true);
			return true;
		}
	}

	@Test
	public void testRejectThenRecover() throws Exception {
		verifyRecovery(new RejectedExecutionException("poison"));
	}

	@Test
	public void testIllegalStateDispatchThenRecover() throws Exception {
		verifyRecovery(new IllegalStateException("pool is null"));
	}

	private static void verifyRecovery(RuntimeException failure) throws Exception {
		var rejecting = new AtomicBoolean(true);
		var rejected = new AtomicBoolean();
		var recovered = new AtomicBoolean();
		var queue = new TaskOneByOneQueue(r -> {
			if (rejecting.get())
				throw failure;
			r.run();
		});
		var first = queue.submit(new FlagTask("first", rejected));
		Assertions.assertNotNull(first);
		Assertions.assertSame(failure, Assertions.assertThrows(RuntimeException.class, first::run));
		rejecting.set(false);
		var second = queue.submit(new FlagTask("second", recovered));
		Assertions.assertNotNull(second);
		second.run();
		Assertions.assertTrue(recovered.get());
		Assertions.assertFalse(rejected.get());
		queue.shutdown(false);
		var drained = new FutureTask<Void>(() -> {
			queue.waitComplete();
			return null;
		});
		Thread.ofPlatform().daemon().start(drained);
		drained.get(5, TimeUnit.SECONDS);
	}

	/** FND6-07回归②：shutdown(true)后runNext收尾补偿在锁外执行（含慢cancel阻塞），
	 * 期间pendingCancelCount必须挡住waitComplete——补偿完成前等待者不得放行。 */
	@Test
	public void testSlowCancelBlocksWaitComplete() throws Exception {
		var cancelEntered = new CountDownLatch(1);
		var cancelRelease = new CountDownLatch(1);
		var t3Ran = new AtomicBoolean();
		var t3Cancelled = new AtomicBoolean();

		// 每次派发新起线程：补偿线程阻塞在latch上时，主线程得以并发探测waitComplete。
		var queue = new TaskOneByOneQueue(r -> Thread.ofPlatform().daemon().name("slow-cancel-dispatch").start(r));

		// t3：留在认领区内未执行，shutdown(true)后由runNext的shutdown-cancel路径补偿，
		// 其cancel阻塞在latch上，撑开pendingCancelCount置位窗口。
		var t3 = new TaskOneByOneQueue.Task("t3", () -> {
			cancelEntered.countDown();
			t3Cancelled.set(cancelRelease.await(10, TimeUnit.SECONDS));
		}, null) {
			@Override
			public boolean isBarrier() {
				return false;
			}

			@Override
			public boolean process(TaskOneByOneQueue.BatchTask batch) {
				t3Ran.set(true);
				return true;
			}
		};
		// t2：批量执行中触发shutdown(true)——批量中断，t3留在认领区未执行，
		// 转入runNext的shutdown-cancel路径（与rollbackRejectedDispatch共用pendingCancelCount）。
		var t2 = new TaskOneByOneQueue.Task("t2", null, null) {
			@Override
			public boolean isBarrier() {
				return false;
			}

			@Override
			public boolean process(TaskOneByOneQueue.BatchTask batch) {
				queue.shutdown(true);
				return true;
			}
		};
		// t1：执行期间补交t2/t3（同mode），使后续批量一次认领两个任务。
		var t1 = new TaskOneByOneQueue.Task("t1", null, null) {
			@Override
			public boolean isBarrier() {
				return false;
			}

			@Override
			public boolean process(TaskOneByOneQueue.BatchTask batch) {
				Assertions.assertNull(queue.submit(t2));
				Assertions.assertNull(queue.submit(t3));
				return true;
			}
		};

		var dispatch = queue.submit(t1);
		Assertions.assertNotNull(dispatch);
		var done = new FutureTask<Void>(() -> {
			queue.waitComplete();
			return null;
		});
		try {
			dispatch.run();
			Assertions.assertTrue(cancelEntered.await(5, TimeUnit.SECONDS));
			var waiter = Thread.ofPlatform().daemon().start(done);
			long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
			while (waiter.getState() != Thread.State.WAITING && !done.isDone() && System.nanoTime() < deadline)
				Thread.sleep(1);
			Assertions.assertEquals(Thread.State.WAITING, waiter.getState());
			Assertions.assertFalse(done.isDone(), "waitComplete returned before cancel finished");
		} finally {
			cancelRelease.countDown();
		}
		done.get(5, TimeUnit.SECONDS);
		Assertions.assertFalse(t3Ran.get());
		Assertions.assertTrue(t3Cancelled.get());
	}
}
