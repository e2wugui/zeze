package Zeze.Util;

import java.util.List;
import harness.Fast;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * FND3-14 回归：one-by-one 引擎（锁版经 TaskOneByOneQueue、无锁版 ByKey2）走全局线程池时，
 * 池未初始化/已停机（三静态池字段为 null，等价于"Application 构造前提交"与"停机窗口"）
 * 的提交必须在【入队前】抛带初始化指引的 IllegalStateException——修复前任务先入队、
 * 派发时 NPE：锁版队列非空且再无派发点（后续 submit 全走 size!=1 分支）、无锁版 submitted
 * 恒 true，桶永久卡死，shutdown 的 waitComplete 在 cond 上永等。
 * 本类会真实关闭全局池，两种引擎共用独立 JVM，避免污染其他类。
 */
@Fast
@harness.ForkedJvm(timeoutSeconds = 30)
public class TestOneByOnePoolInit {

	@AfterEach
	public void after() throws Exception {
		Task.shutdownNow(5_000);
	}

	@Test
	public void bothEnginesRejectBeforeEnqueueAndResumeAfterRestart() throws Exception {
		Assertions.assertTrue(Task.tryInitThreadPool());
		Task.shutdown(200);
		var engine = new TaskOneByOneByKey();
		var rejected = new AtomicInteger();
		Assertions.assertThrows(IllegalStateException.class,
				() -> TaskSpec.ofAction(rejected::incrementAndGet).executeOneByOne(1, engine));
		var lockFree = new TaskOneByOneByKey2();
		var batchRejected = new AtomicInteger();
		Assertions.assertThrows(IllegalStateException.class,
				() -> lockFree.executeBatch(List.of(1), k -> batchRejected.incrementAndGet(), () -> {}, null));
		Assertions.assertTrue(Task.tryInitThreadPool());
		var resumed = new CountDownLatch(1);
		var batchResumed = new CountDownLatch(1);
		TaskSpec.ofAction(resumed::countDown).executeOneByOne(1, engine);
		lockFree.executeBatch(List.of(1), k -> batchResumed.countDown(), () -> {}, null);
		Assertions.assertTrue(resumed.await(5, TimeUnit.SECONDS));
		Assertions.assertTrue(batchResumed.await(5, TimeUnit.SECONDS));
		Assertions.assertTimeoutPreemptively(java.time.Duration.ofSeconds(5), () -> engine.shutdown(true));
		Assertions.assertEquals(0, rejected.get());
		Assertions.assertEquals(0, batchRejected.get());
	}
}
