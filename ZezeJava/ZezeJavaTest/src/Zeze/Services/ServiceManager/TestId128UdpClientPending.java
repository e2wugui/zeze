package Zeze.Services.ServiceManager;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.util.concurrent.CompletionException;
import java.util.concurrent.atomic.AtomicInteger;
import harness.Fast;
import org.junit.jupiter.api.Test;

@Fast
public class TestId128UdpClientPending {
	@Test
	public void testSendFailClearsPending() throws Exception {
		// 关闭客户端会在入队前直接失败。用会话供应器在入队后触发发送流程的异常清理。
		var failure = new IOException("session unavailable");
		var client = new Id128UdpClient(null, "127.0.0.1", 1, () -> {
			throw failure;
		});
		try {
			var future = client.allocateFuture("udpPendingGlobal", 128);
			assertSame(failure, assertThrows(CompletionException.class, future::getNow).getCause());

			// 清理标志只供内部超时扫描使用，须在 stop 的兜底清理之前检查。
			var pendingField = Id128UdpClient.FutureNode.class.getDeclaredField("pending");
			pendingField.setAccessible(true);
			assertEquals(0, ((AtomicInteger)pendingField.get(future)).get(), "发送异常路径必须清零pending");
		} finally {
			client.stop();
		}
	}
}
