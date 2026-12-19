package Zeze.Net;

import java.util.concurrent.CompletableFuture;
import static org.junit.jupiter.api.Assertions.*;

/** 从真实对端收到的请求定位客户端已登记的超时任务。限用于应答受控的同步 RPC。 */
public final class RpcExpiry {
	private RpcExpiry() {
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
			task.run(); // 由生产回调摘除上下文、取消时间轮任务并唤醒等待者。
			assertTrue(rpc.isTimeout());
			assertNull(client.getRpcContext(sid));
			assertNull(rpc.getTimeoutTask());
			expired.complete(request);
		} catch (Throwable e) {
			expired.completeExceptionally(e);
		}
	}
}
