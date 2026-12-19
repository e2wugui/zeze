package Zeze.Net;

import java.util.concurrent.CompletionException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import Zeze.Transaction.DispatchMode;
import Zeze.Transaction.Procedure;
import Zeze.Transaction.TransactionLevel;
import Zeze.Util.Task;
import Zeze.Util.TaskCompletionSource;
import Zeze.Util.TimeoutManager;
import demo.Module1.BValue;
import harness.Fast;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout.ThreadMode;

/**
 * 验证 Rpc 超时兜底派发策略（类级并行安全）：
 * 1. TimeoutManager.schedule(..., DispatchMode.Direct) 在 TimeoutManager.Worker 内联执行；
 * 2. TimeoutManager.schedule(..., DispatchMode.Critical) 跑在 ZezeCriticalPool 并计入 criticalSystemExecuteCount；
 * 3. Rpc 超时仅对标准 TaskCompletionSource 的 SendForWait 及无回调单向 Send 走 Direct，
 *    自定义 TaskCompletionSource 子类与异步 responseHandle 走 Critical 队列；
 * 4. Rpc.schedule 在注册时冻结回调快照，后续修改 responseHandle 不会把外部回调带入时间轮线程。
 */
@Fast
@NullMarked
@org.junit.jupiter.api.Timeout(value = 30, threadMode = ThreadMode.SAME_THREAD)
public class TestRpcTimeoutDispatchIsolation {

	@Test
	public void testTimeoutManagerDirectAndCriticalDispatch() throws Exception {
		Task.tryInitThreadPool();
		var manager = new TimeoutManager();
		manager.start();
		try {
			var directThread = new AtomicReference<@Nullable String>();
			var directDone = new CountDownLatch(1);
			manager.schedule(50, () -> {
				directThread.set(Thread.currentThread().getName());
				directDone.countDown();
			}, DispatchMode.Direct);

			long criticalBefore = Task.getCriticalSystemExecuteCount();
			var criticalThread = new AtomicReference<@Nullable String>();
			var criticalDone = new CountDownLatch(1);
			manager.schedule(50, () -> {
				criticalThread.set(Thread.currentThread().getName());
				criticalDone.countDown();
			}, DispatchMode.Critical);

			Assertions.assertTrue(directDone.await(5, TimeUnit.SECONDS), "Direct 超时必须在 5s 内触发");
			Assertions.assertTrue(criticalDone.await(5, TimeUnit.SECONDS), "Critical 超时必须在 5s 内触发");
			Assertions.assertEquals("TimeoutManager.Worker", directThread.get(),
					"Direct 超时应在时间轮线程内联执行");
			Assertions.assertNotNull(criticalThread.get());
			Assertions.assertTrue(criticalThread.get().startsWith("ZezeCriticalPool-"),
					"Critical 超时应执行在 ZezeCriticalPool，实际=" + criticalThread.get());
			Assertions.assertTrue(Task.getCriticalSystemExecuteCount() > criticalBefore,
					"Critical 超时应递增 criticalSystemExecuteCount");
		} finally {
			manager.stop();
		}
	}

	@Test
	public void testRpcTimeoutDispatchModesAndExecutionThreads() throws Exception {
		Task.tryInitThreadPool();
		var connected = new TaskCompletionSource<AsyncSocket>();
		var server = new Service("TestRpcTimeoutIsolation.Server");
		var probe = new SilentRpc();
		server.AddFactoryHandle(probe.getTypeId(),
				new Service.ProtocolFactoryHandle<>(SilentRpc::new, p -> Procedure.Success,
						TransactionLevel.None, DispatchMode.Direct)); // 故意不回包
		var listener = (TcpSocket)server.newServerSocket("127.0.0.1", 0, null);
		AsyncCallbackClient client = null;
		try {
			var local = listener.getLocalInet();
			Assertions.assertNotNull(local);
			client = new AsyncCallbackClient(connected);
			client.AddFactoryHandle(probe.getTypeId(), new Service.ProtocolFactoryHandle<>(SilentRpc::new));
			AsyncSocket socket = client.newClientSocket("127.0.0.1", local.getPort(), null, null);
			Assertions.assertNotNull(connected.get(5, TimeUnit.SECONDS), "连接应建立");

			// 1. 静态模式检查（长超时避免读句柄与到期竞态，检查完立即取消）
			var longSync = new SilentRpc();
			longSync.SendForWait(socket, 60_000);
			assertTimeoutMode(longSync, DispatchMode.Direct, "SendForWait 应走 Direct");
			client.removeRpcContext(longSync.getSessionId(), longSync);

			var longFireAndForget = new SilentRpc();
			Assertions.assertTrue(longFireAndForget.Send(socket, null, 60_000));
			assertTimeoutMode(longFireAndForget, DispatchMode.Direct,
					"无 future/responseHandle 的单向 Rpc 超时应走 Direct");
			client.removeRpcContext(longFireAndForget.getSessionId(), longFireAndForget);

			var longAsync = new SilentRpc();
			Assertions.assertTrue(longAsync.Send(socket, r -> 0, 60_000));
			assertTimeoutMode(longAsync, DispatchMode.Critical, "异步 Send 应走 Critical");
			client.removeRpcContext(longAsync.getSessionId(), longAsync);

			// 2. 自定义 TaskCompletionSource 子类（模拟 RedirectFuture 等在 setException 内执行回调的场景）：
			//    必须走 Critical，严禁在 TimeoutManager.Worker 内联执行
			var customFutureThread = new AtomicReference<@Nullable String>();
			var customFutureDone = new CountDownLatch(1);
			var customFuture = new TaskCompletionSource<BValue>() {
				@Override
				public boolean setException(Throwable e) {
					customFutureThread.set(Thread.currentThread().getName());
					boolean ok = super.setException(e);
					customFutureDone.countDown();
					return ok;
				}
			};
			var customRpc = new SilentRpc();
			customRpc.setFuture(customFuture);
			Assertions.assertTrue(customRpc.Send(socket, null, 200));
			// 3. SendForWait 实际超时行为
			var syncRpc = new SilentRpc();
			var future = syncRpc.SendForWait(socket, 200);
			// 4. 单向 Send 注册为 Direct 后再后补 responseHandle，超时快照保护不会把外部回调带入时间轮线程
			var lateHandleCalled = new AtomicBoolean();
			var fireAndForget = new SilentRpc();
			Assertions.assertTrue(fireAndForget.Send(socket, null, 100));
			fireAndForget.setResponseHandle(r -> {
				lateHandleCalled.set(true);
				return 0;
			});
			// 5. 异步 Send(responseHandle) 实际超时派发入口线程（内联型 Service 如 GlobalClient 直接执行在 CriticalPool）
			var asyncRpc = new SilentRpc();
			var asyncDone = new java.util.concurrent.CompletableFuture<Long>();
			var dispatchThread = new AtomicReference<@Nullable String>();
			client.lastDispatchThread = dispatchThread;
			Assertions.assertTrue(asyncRpc.Send(socket, r -> {
				asyncDone.complete(r.getResultCode());
				return 0;
			}, 200));

			// 四个独立上下文共用自然时间轮，各自核对完成线程、异常和清理结果。
			Assertions.assertTrue(customFutureDone.await(5, TimeUnit.SECONDS), "自定义 Future 超时必须在 5s 内触发");
			Assertions.assertNotNull(customFutureThread.get());
			Assertions.assertTrue(customFutureThread.get().startsWith("ZezeCriticalPool-"),
					"自定义 TaskCompletionSource 子类超时必须走 ZezeCriticalPool，实际=" + customFutureThread.get());

			var ex = Assertions.assertThrows(CompletionException.class, () -> future.get(5, TimeUnit.SECONDS));
			Assertions.assertInstanceOf(RpcTimeoutException.class, ex.getCause());
			Assertions.assertTrue(syncRpc.isTimeout());

			long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
			while (client.getRpcContext(fireAndForget.getSessionId()) != null && System.nanoTime() < deadline)
				Thread.sleep(20);
			Assertions.assertNull(client.getRpcContext(fireAndForget.getSessionId()),
					"单向 Rpc 超时后必须清理 rpcContext");
			Assertions.assertFalse(lateHandleCalled.get(),
					"Direct 超时快照生效，后补的 responseHandle 不得在时间轮线程执行");

			Assertions.assertEquals(Procedure.Timeout, asyncDone.get(5, TimeUnit.SECONDS));
			Assertions.assertTrue(asyncRpc.isTimeout());
			Assertions.assertNotNull(dispatchThread.get());
			Assertions.assertTrue(dispatchThread.get().startsWith("ZezeCriticalPool-"),
					"异步 Rpc 超时派发入口应执行在 ZezeCriticalPool，实际=" + dispatchThread.get());
		} finally {
			if (client != null)
				client.stop();
			server.stop();
		}
	}

	private static void assertTimeoutMode(Rpc<?, ?> rpc, DispatchMode expected, String message) {
		var timeout = rpc.getTimeoutTask();
		Assertions.assertNotNull(timeout, message + "（未注册超时句柄）");
		Assertions.assertEquals(expected, timeout.getDispatchMode(), message);
	}

	static final class SilentRpc extends Rpc<BValue, BValue> {
		SilentRpc() {
			Argument = new BValue();
			Result = new BValue();
		}

		@Override
		public int getModuleId() {
			return 1;
		}

		@Override
		public int getProtocolId() {
			return -109;
		}
	}

	static final class AsyncCallbackClient extends Service {
		private final TaskCompletionSource<AsyncSocket> connected;
		volatile AtomicReference<@Nullable String> lastDispatchThread = new AtomicReference<>();

		AsyncCallbackClient(TaskCompletionSource<AsyncSocket> connected) {
			super("TestRpcTimeoutIsolation.Client");
			this.connected = connected;
		}

		@Override
		public void OnSocketConnected(AsyncSocket so) throws Exception {
			super.OnSocketConnected(so);
			connected.setResult(so);
		}

		@Override
		public <P extends Protocol<?>> void dispatchRpcResponse(P rpc, ProtocolHandle<P> responseHandle,
																ProtocolFactoryHandle<?> factoryHandle) {
			lastDispatchThread.set(Thread.currentThread().getName());
			try {
				responseHandle.handle(rpc);
			} catch (Throwable e) {
				throw Task.forceThrow(e);
			}
		}
	}
}
