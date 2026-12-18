package Zeze.Component;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CompletionException;
import Zeze.Builtin.Threading.MutexTryLock;
import Zeze.Net.AsyncSocket;
import Zeze.Net.Protocol;
import Zeze.Net.Service;
import Zeze.Util.PalTestFiles;
import Zeze.Util.Task;
import harness.Fast;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

/**
 * FND5-22 回归：Threading客户端rpc超时上限 Math.max(timeoutMs + 1000, 5000)
 * 在timeoutMs接近Integer.MAX_VALUE时int回绕为负，max取下限5000——客户端
 * 5秒即抛RpcTimeout，服务端仍会最终获锁并占用（KeepAlive断链30分钟才强制
 * 释放），期间同名锁对其他用户不可得。修复：long运算+钳制int上限
 * （SendForWait超时参数为int）。
 */
@Fast
public class TestThreadingRpcTimeout {

	private static final class Probe extends Service {
		MutexTryLock sent;
		final AsyncSocket socket = new AsyncSocket(this) {
			@Override
			public boolean Send(Protocol<?> p) {
				if (p instanceof MutexTryLock request) {
					sent = request;
					return false; // 截获真实RPC后立即报告发送失败，避免等待超长超时。
				}
				return true;
			}

			@Override
			public boolean Send(byte[] bytes, int offset, int length) {
				throw new AssertionError("unexpected raw send");
			}

			@Override
			public Type getType() {
				return Type.eClient;
			}

			@Override
			protected void doClose(Throwable ex, boolean gracefully) {
			}

			@Override
			public Zeze.Util.TimeThrottle getTimeThrottle() {
				return null;
			}

			@Override
			public java.net.SocketAddress getRemoteAddress() {
				return null;
			}
		};

		Probe(String name) {
			super(name);
		}

		@Override
		public AsyncSocket GetSocket() {
			return socket;
		}

		void check(Threading client, int input, int expected) {
			sent = null;
			var failure = Assertions.assertThrows(CompletionException.class, () -> client.openMutex("probe").tryLock(input));
			Assertions.assertInstanceOf(IllegalStateException.class, failure.getCause());
			Assertions.assertNotNull(sent);
			Assertions.assertEquals(input, sent.Argument.getTimeoutMs());
			Assertions.assertEquals(expected, sent.getTimeout(), "client timeout for " + input);
		}
	}

	private static void checkTimeouts(int... pairs) throws Exception {
		Task.tryInitThreadPool();
		var dir = Files.createTempDirectory(Path.of("."), "threading-");
		var service = new Probe(dir.resolve("rpc").toString());
		var name = service.getName() + ".1";
		try {
			var client = new Threading(service, 1);
			try {
				for (int i = 0; i < pairs.length; i += 2)
					service.check(client, pairs[i], pairs[i + 1]);
			} finally {
				client.close();
			}
		} finally {
			service.stop();
			PalTestFiles.closePal(name);
			Files.deleteIfExists(Path.of(name + ".zeze.pal"));
			Files.delete(dir);
		}
	}

	@Test
	public void testRpcTimeoutNoOverflow() throws Exception {
		checkTimeouts(Integer.MAX_VALUE, Integer.MAX_VALUE);
	}

	@Test
	public void testRpcTimeoutNormalValues() throws Exception {
		checkTimeouts(0, 5000, Integer.MIN_VALUE / 2, 5000, 5000, 6000, Integer.MAX_VALUE - 1, Integer.MAX_VALUE);
	}
}
