package Zeze.Net;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import Zeze.Transaction.DispatchMode;
import Zeze.Util.TaskSpec;
import static org.junit.jupiter.api.Assertions.*;

/** 从真实对端收到的请求定位客户端已登记的超时任务。限用于应答受控的 RPC。 */
public final class RpcExpiry {
	private RpcExpiry() {
	}

	/** 对端确认不应答后，由测试线程推进原始任务，保留 TimeoutManager 的 Critical 队列派发。 */
	public static void expireCallback(AsyncSocket sender, Rpc<?, ?> rpc) throws Exception {
		var service = sender.getService();
		assertSame(sender, rpc.getSender());
		assertSame(rpc, service.getRpcContext(rpc.getSessionId()));
		assertEquals(5000, rpc.getTimeout());
		var task = rpc.getTimeoutTask();
		assertNotNull(task);
		assertEquals(DispatchMode.Critical, task.getDispatchMode());
		var done = new CompletableFuture<Void>();
		TaskSpec.ofAction(() -> {
			try {
				task.run();
				done.complete(null);
			} catch (Throwable e) {
				done.completeExceptionally(e);
			}
		}).dispatchMode(task.getDispatchMode()).executeSystemOneByOne();
		done.get(10, TimeUnit.SECONDS);
		assertTrue(rpc.isTimeout());
		assertNull(service.getRpcContext(rpc.getSessionId()));
		assertNull(rpc.getTimeoutTask());
	}

	public static <R extends Rpc<?, ?>> void expire(Service client, R request, CompletableFuture<R> expired) {
		try {
			var sid = request.getSessionId();
			var rpc = client.getRpcContext(sid);
			assertNotNull(rpc);
			assertSame(request.getClass(), rpc.getClass());
			assertEquals(5000, rpc.getTimeout());
			var task = rpc.getTimeoutTask();
			assertNotNull(task);
			assertEquals(DispatchMode.Direct, task.getDispatchMode());
			task.run(); // 由生产回调摘除上下文、取消时间轮任务并唤醒等待者。
			assertTrue(rpc.isTimeout());
			assertEquals(Zeze.Transaction.Procedure.Timeout, rpc.getResultCode());
			assertNull(client.getRpcContext(sid));
			assertNull(rpc.getTimeoutTask());
			expired.complete(request);
		} catch (Throwable e) {
			expired.completeExceptionally(e);
		}
	}
}
