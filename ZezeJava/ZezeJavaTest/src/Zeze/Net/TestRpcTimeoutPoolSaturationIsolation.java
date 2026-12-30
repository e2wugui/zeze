package Zeze.Net;

import java.util.concurrent.CompletionException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import Zeze.Transaction.DispatchMode;
import Zeze.Transaction.Procedure;
import Zeze.Transaction.TransactionLevel;
import Zeze.Util.Task;
import Zeze.Util.TaskCompletionSource;
import Zeze.Util.TaskSpec;
import Zeze.Util.ThreadFactoryWithName;
import harness.Fast;
import harness.Regression;
import harness.ForkedJvm;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

/**
 * 独立子 JVM 下端到端验证：当默认业务池（ZezeTaskPool）100% 满载且 systemOneByOne 全部 Normal 桶队头被阻塞时，
 * 1. criticalSystemOneByOne 队列任务不受阻塞，仍在 ZezeCriticalPool 立即完成；
 * 2. Rpc.SendForWait 超时经 Direct 内联唤醒 Future，不饿死；
 * 3. 异步 Rpc.Send 超时触发与 dispatchRpcResponse 入口经 Critical 独立系统队列派发，
 *    对内联派发型系统服务（如 GlobalClient/Raft.Agent/GlobalCoordinator，本用例以 AsyncCallbackClient 模拟）端到端不饿死
 *    （默认 Service.dispatchRpcResponse 仍按 factoryHandle.Mode 决定最终业务回调落池）。
 */
@Fast
@Regression
@ForkedJvm(timeoutSeconds = 120) // 计入并发测试时子 JVM 的启动耗时，队列和 RPC 的响应时限由用例单独校验。
@NullMarked
public class TestRpcTimeoutPoolSaturationIsolation {

	@AfterEach
	void cleanup() throws Exception {
		Task.shutdownNow(5_000);
	}

	@Test
	public void testRpcTimeoutsAndCriticalQueueSurviveDefaultPoolSaturation() throws Exception {
		int buckets = 4;
		Task.setSystemOneByOneConcurrency(buckets);
		// 固定池线程数等于 systemOneByOne 桶数：占满全部 Normal 桶队头的同时 100% 占满默认业务池
		Task.initThreadPool(
				Executors.newFixedThreadPool(buckets, new ThreadFactoryWithName("TestSaturatedTaskPool")),
				new ScheduledThreadPoolExecutor(1));

		var normalExited = new CountDownLatch(1);
		var normalEntered = new CountDownLatch(buckets);
		var releaseNormal = new CountDownLatch(1);
		var connected = new TaskCompletionSource<AsyncSocket>();
		var server = new Service("TestRpcTimeoutSaturation.Server");
		var probe = new TestRpcTimeoutDispatchIsolation.SilentRpc();
		server.AddFactoryHandle(probe.getTypeId(),
				new Service.ProtocolFactoryHandle<>(TestRpcTimeoutDispatchIsolation.SilentRpc::new,
						p -> Procedure.Success, TransactionLevel.None, DispatchMode.Direct));
		var listener = (TcpSocket)server.newServerSocket("127.0.0.1", 0, null);
		TestRpcTimeoutDispatchIsolation.AsyncCallbackClient client = null;
		try {
			var local = listener.getLocalInet();
			Assertions.assertNotNull(local);
			client = new TestRpcTimeoutDispatchIsolation.AsyncCallbackClient(connected);
			client.AddFactoryHandle(probe.getTypeId(),
					new Service.ProtocolFactoryHandle<>(TestRpcTimeoutDispatchIsolation.SilentRpc::new));
			AsyncSocket socket = client.newClientSocket("127.0.0.1", local.getPort(), null, null);
			Assertions.assertNotNull(connected.get(5, TimeUnit.SECONDS), "连接应建立");

			// 独立子 JVM 内无并行干扰，连续提交 buckets 个 Normal 系统任务精确占满全部桶队头与默认池线程
			for (int i = 0; i < buckets; i++) {
				TaskSpec.ofAction(() -> {
					normalEntered.countDown();
					try {
						releaseNormal.await(15, TimeUnit.SECONDS);
					} finally {
						normalExited.countDown();
					}
				}).dispatchMode(DispatchMode.Normal).executeSystemOneByOne();
			}
			Assertions.assertTrue(normalEntered.await(5, TimeUnit.SECONDS),
					"Normal 占位任务应进入全部桶并占满默认池");

			// 1. Critical 系统队列完全不受 Normal 队头阻塞与默认池满载影响
			int criticalCount = buckets * 2;
			var criticalDone = new CountDownLatch(criticalCount);
			var criticalThread = new AtomicReference<@Nullable String>();
			for (int i = 0; i < criticalCount; i++) {
				TaskSpec.ofAction(() -> {
					criticalThread.compareAndSet(null, Thread.currentThread().getName());
					criticalDone.countDown();
				}).dispatchMode(DispatchMode.Critical).executeSystemOneByOne();
			}
			Assertions.assertTrue(criticalDone.await(3, TimeUnit.SECONDS),
					"默认池满载且 Normal 桶队头全阻塞时，Critical 系统队列仍须立即完成");
			Assertions.assertNotNull(criticalThread.get());
			Assertions.assertTrue(criticalThread.get().startsWith("ZezeCriticalPool-"),
					"Critical 系统队列应由 ZezeCriticalPool 驱动，实际=" + criticalThread.get());

			// 2. SendForWait 在默认池 100% 满载下仍能经 Direct 超时唤醒
			var syncRpc = new TestRpcTimeoutDispatchIsolation.SilentRpc();
			var future = syncRpc.SendForWait(socket, 200);
			var ex = Assertions.assertThrows(CompletionException.class, () -> future.get(5, TimeUnit.SECONDS));
			Assertions.assertInstanceOf(RpcTimeoutException.class, ex.getCause());
			Assertions.assertTrue(syncRpc.isTimeout());

			// 3. 异步 Rpc.Send 在默认池满载 + Normal 桶全阻塞下仍能经 Critical 队列按时触发
			var asyncRpc = new TestRpcTimeoutDispatchIsolation.SilentRpc();
			var asyncDone = new java.util.concurrent.CompletableFuture<Long>();
			var dispatchThread = new AtomicReference<@Nullable String>();
			client.lastDispatchThread = dispatchThread;
			Assertions.assertTrue(asyncRpc.Send(socket, r -> {
				asyncDone.complete(r.getResultCode());
				return 0;
			}, 200));
			Assertions.assertEquals(Procedure.Timeout, asyncDone.get(5, TimeUnit.SECONDS));
			Assertions.assertTrue(asyncRpc.isTimeout());
			Assertions.assertEquals(1, normalExited.getCount(), "全部 Normal 占位必须保持到异步回调");
			Assertions.assertNotNull(dispatchThread.get());
			Assertions.assertTrue(dispatchThread.get().startsWith("ZezeCriticalPool-"),
					"异步 Rpc 超时应执行在 ZezeCriticalPool，实际=" + dispatchThread.get());
		} finally {
			releaseNormal.countDown();
			if (client != null)
				client.stop();
			server.stop();
		}
	}
}
