package Zeze.Net;

import java.net.InetAddress;
import java.net.ServerSocket;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import Zeze.Serialize.ByteBuffer;
import Zeze.Util.Task;
import harness.Fast;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

@Fast
public class TestAsyncSocket {
	@Test
	public void testConnect() throws Exception {
		Task.tryInitThreadPool();
		byte[] request = {1, 2, 3};
		byte[] response = {4, 5, 6, 7, 8};
		var sent = new CompletableFuture<Boolean>();
		var prefix = new CompletableFuture<Void>();
		var received = new CompletableFuture<byte[]>();
		var client = new Service("TestAsyncSocket.Client") {
			@Override
			public void OnSocketConnected(AsyncSocket so) throws Exception {
				try {
					super.OnSocketConnected(so);
					sent.complete(so.Send(request));
				} catch (Exception | Error e) {
					sent.completeExceptionally(e);
					throw e;
				}
			}

			@Override
			public boolean OnSocketProcessInputBuffer(AsyncSocket so, ByteBuffer input) {
				// 等待服务端收到此信号后再发余下字节，保证测试到保留半包的路径。
				if (input.size() < response.length) {
					prefix.complete(null);
					return false;
				}
				received.complete(input.CopyIf());
				input.ReadIndex = input.WriteIndex;
				return false;
			}
		};
		try (var server = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
			server.setSoTimeout(5000);
			var socket = client.newClientSocket("127.0.0.1", server.getLocalPort(), null, null);
			try (var peer = server.accept()) {
				peer.setSoTimeout(5000);
				Assertions.assertTrue(sent.get(5, TimeUnit.SECONDS), "连接回调必须发出请求");
				Assertions.assertArrayEquals(request, peer.getInputStream().readNBytes(request.length));
				peer.getOutputStream().write(response, 0, 2);
				prefix.get(5, TimeUnit.SECONDS);
				Assertions.assertFalse(received.isDone());
				peer.getOutputStream().write(response, 2, response.length - 2);
				Assertions.assertArrayEquals(response, received.get(5, TimeUnit.SECONDS));
			} finally {
				socket.close(null);
			}
		} finally {
			client.stop();
		}
	}
}
