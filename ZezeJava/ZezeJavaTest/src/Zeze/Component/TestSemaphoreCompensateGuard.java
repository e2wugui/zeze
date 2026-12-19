package Zeze.Component;

import java.net.InetSocketAddress;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.FutureTask;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import Zeze.Builtin.Threading.BLockName;
import Zeze.Builtin.Threading.KeepAlive;
import Zeze.Builtin.Threading.SemaphoreRelease;
import Zeze.Builtin.Threading.SemaphoreTryAcquire;
import Zeze.Component.Threading;
import Zeze.Component.ThreadingServer;
import Zeze.Net.Service;
import Zeze.Net.TcpSocket;
import Zeze.Services.ServiceManagerServer;
import Zeze.Transaction.DispatchMode;
import Zeze.Util.Task;
import Zeze.Transaction.TransactionLevel;

import harness.Fast;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

/**
 * FND8-73回归：tryAcquire超时补偿曾无条件发送SemaphoreRelease——信号量持有者无获取
 * 优先权，"持有中再获取"会真实失败（应答2），其迟到应答触发客户端rpc超时后，补偿误释放
 * 先前持有的许可：服务端记账归零、真实余量虚增，容量1的信号量被双持有，互斥契约破坏。
 * 修复（不动协议的热修形态）：本地按(serverId,threadId,name)集中持有计数门控——
 * 成功应答加、显式release成功减；计数==0（服务端条目至多来自本次未知获取）才补发，
 * 计数>0放弃补偿并告警（宁漏勿误：悬挂许可交给timeoutRelease清算）。
 * 护栏：release归零后超时仍补发（FND7-64主场景不回归）、真实ThreadingServer常规
 * 往返语义不变。
 */
@Fast
public class TestSemaphoreCompensateGuard {

	/**
	 * 场景服务端：第N次acquire的应答模式可编程（立即/迟到），release记录并幂等应答0。
	 * 测试线程在第二次调用返回后才应答，确保走真实超时分支。
	 */
	private static final class ScriptedSemaphoreServer extends Service {
		record Release(BLockName lock, int permits) {}
		final ConcurrentLinkedQueue<Release> releases = new ConcurrentLinkedQueue<>();
		final CompletableFuture<SemaphoreTryAcquire> delayed = new CompletableFuture<>();

		ScriptedSemaphoreServer(String name, Service client) {
			super(name);
			var acquireCount = new AtomicInteger();
			AddFactoryHandle(SemaphoreTryAcquire.TypeId_, new ProtocolFactoryHandle<>(SemaphoreTryAcquire::new, r -> {
				if (acquireCount.incrementAndGet() == 1)
					r.SendResultCode(0);
				else
					Zeze.Net.RpcExpiry.expire(client, r, delayed);
				return 0L;
			}, TransactionLevel.None, DispatchMode.Direct));
			AddFactoryHandle(SemaphoreRelease.TypeId_, new ProtocolFactoryHandle<>(SemaphoreRelease::new, r -> {
				releases.add(new Release(r.Argument.getLockName(), r.Argument.getPermits()));
				r.SendResultCode(0);
				return 0L;
			}, TransactionLevel.None, DispatchMode.Direct));
			AddFactoryHandle(KeepAlive.TypeId_, new ProtocolFactoryHandle<>(KeepAlive::new, r -> 0L,
					TransactionLevel.None, DispatchMode.Direct));
		}
	}

	private static int listenPort(Service service) throws Exception {
		var listener = (TcpSocket)service.newServerSocket(new InetSocketAddress("127.0.0.1", 0), null);
		var local = listener.getLocalInet();
		Assertions.assertNotNull(local);
		return local.getPort();
	}

	private static void await(String what, long timeoutMillis, java.util.function.BooleanSupplier cond)
			throws InterruptedException {
		long deadline = System.currentTimeMillis() + timeoutMillis;
		while (!cond.getAsBoolean()) {
			if (System.currentTimeMillis() > deadline)
				Assertions.fail("timeout waiting: " + what);
			//noinspection BusyWait
			Thread.sleep(10);
		}
	}

	/**
	 * 主回归：同线程持有1个许可后再次tryAcquire超时（服务端未发放、应答2迟到），
	 * 不得补发release——否则误释放先前持有的许可（容量虚增）。
	 */
	@Test
	public void testHeldPermitsNotReleasedByCompensation() throws Exception {
		Task.tryInitThreadPool();
		var client = new Service("SemGuardCliA");
		var server = new ScriptedSemaphoreServer("SemGuardSrvA", client);
		int port = listenPort(server);
		try {
			client.newClientSocket("127.0.0.1", port, null, null);
			await("client connected", 10_000, () -> client.GetSocket() != null);

			var threading = new Threading(client, 61);
			threading.RegisterProtocols(client);
			var semaphore = threading.openSemaphore("semaphore.hold");
			try {
				Assertions.assertTrue(semaphore.tryAcquire(1, 0), "首次获取（立即成功应答）必须成功");
				Assertions.assertFalse(semaphore.tryAcquire(1, 0), "迟到未发放应答下客户端按未获取处理");
				var request = server.delayed.get(5, TimeUnit.SECONDS);
				var name = request.Argument.getLockName();
				Assertions.assertEquals("semaphore.hold", name.getName());
				Assertions.assertTrue(request.trySendResultCode(2));
				// 显式 release 同连接同步等待回复，服务端 Direct 处理此前的所有释放。
				semaphore.release(1);
				Assertions.assertEquals(List.of(new ScriptedSemaphoreServer.Release(name, 1)), List.copyOf(server.releases));
			} finally {
				threading.close();
			}
		} finally {
			client.stop();
			server.stop();
		}
	}

	/**
	 * 护栏：release成功后本地计数归零，此后超时（服务端可能已发放、应答0迟到）仍必须补发
	 * ——FND7-64主场景（已发放未应答的悬挂）不被门控误伤。
	 */
	@Test
	public void testZeroHoldStillCompensatesAfterRelease() throws Exception {
		Task.tryInitThreadPool();
		var client = new Service("SemGuardCliB");
		var server = new ScriptedSemaphoreServer("SemGuardSrvB", client);
		int port = listenPort(server);
		try {
			client.newClientSocket("127.0.0.1", port, null, null);
			await("client connected", 10_000, () -> client.GetSocket() != null);

			var threading = new Threading(client, 62);
			threading.RegisterProtocols(client);
			var semaphore = threading.openSemaphore("semaphore.zero");
			try {
				Assertions.assertTrue(semaphore.tryAcquire(1, 0), "首次获取（立即成功应答）必须成功");
				semaphore.release(1); // 本地计数归零
				Assertions.assertFalse(semaphore.tryAcquire(2, 0), "迟到应答下客户端按未获取处理");
				var request = server.delayed.get(5, TimeUnit.SECONDS);
				var name = request.Argument.getLockName();
				Assertions.assertEquals("semaphore.zero", name.getName());
				Assertions.assertTrue(request.trySendResultCode(0));
				await("compensating release", 6_500, () -> server.releases.size() >= 2);
				Assertions.assertEquals(List.of(new ScriptedSemaphoreServer.Release(name, 1),
						new ScriptedSemaphoreServer.Release(name, 2)), List.copyOf(server.releases));
			} finally {
				threading.close();
			}
		} finally {
			client.stop();
			server.stop();
		}
	}

	/**
	 * 护栏：真实ThreadingServer下常规获取/释放/跨线程互斥语义不受本地计数影响——
	 * 他人（不同SimulateThread）在持有满时正常失败（未超时、无补偿），释放后可再取。
	 */
	@Test
	public void testRealServerAcquireReleaseSemanticsUnchanged() throws Exception {
		Task.tryInitThreadPool();
		var serverService = new Service("SemRealSrv");
		var threadingServer = new ThreadingServer(serverService, new ServiceManagerServer.Conf());
		threadingServer.RegisterProtocols(serverService);
		int port = listenPort(serverService);
		var client = new Service("SemRealCli");
		try {
			client.newClientSocket("127.0.0.1", port, null, null);
			await("client connected", 10_000, () -> client.GetSocket() != null);

			var threading = new Threading(client, 63);
			threading.RegisterProtocols(client);
			try {
				var semaphore = threading.createSemaphore("semaphore.real", 1);
				Assertions.assertTrue(semaphore.tryAcquire(1, 0), "空闲信号量tryAcquire必须成功");

				var attempt = new FutureTask<Boolean>(() -> semaphore.tryAcquire(1, 100));
				Thread.ofPlatform().daemon().start(attempt);
				Assertions.assertFalse(attempt.get(10, TimeUnit.SECONDS), "容量耗尽时他人tryAcquire必须失败");
				semaphore.release(1);
				var retry = new FutureTask<Boolean>(() -> {
					if (!semaphore.tryAcquire(1, 0))
						return false;
					semaphore.release(1);
					return true;
				});
				Thread.ofPlatform().daemon().start(retry);
				Assertions.assertTrue(retry.get(10, TimeUnit.SECONDS), "显式释放后他人必须可再获取");
			} finally {
				threading.close();
			}
		} finally {
			client.stop();
			serverService.stop();
			threadingServer.close();
		}
	}
}
