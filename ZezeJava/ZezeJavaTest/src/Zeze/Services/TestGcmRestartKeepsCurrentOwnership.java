package Zeze.Services;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import Zeze.Config;
import Zeze.Net.AsyncSocket;
import Zeze.Net.Binary;
import Zeze.Net.Connector;
import Zeze.Net.Service;
import Zeze.Net.TcpSocket;
import Zeze.Services.GlobalCacheManager.Acquire;
import Zeze.Services.GlobalCacheManager.Login;
import Zeze.Services.GlobalCacheManager.Reduce;
import Zeze.Transaction.DispatchMode;
import Zeze.Transaction.TransactionLevel;
import Zeze.Util.AbstractAsyncLock;
import Zeze.Util.LongConcurrentHashMap;
import Zeze.Util.Task;
import harness.Fast;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import static java.util.Objects.requireNonNull;
import static org.junit.jupiter.api.Assertions.*;

/** Uses real GCM start/stop, sockets and AsyncLock; no Application or database is needed. */
@Fast
public class TestGcmRestartKeepsCurrentOwnership {
	private static final Binary KEY = new Binary("restart-owned-key");

	private static final class Client extends Service {
		Client() {
			super("TestGcmRestartKeepsCurrentOwnership.Client", new Config());
			AddFactoryHandle(Login.TypeId_, new ProtocolFactoryHandle<>(
					Login::new, null, TransactionLevel.None, DispatchMode.Direct));
			AddFactoryHandle(Acquire.TypeId_, new ProtocolFactoryHandle<>(
					Acquire::new, null, TransactionLevel.None, DispatchMode.Direct));
			AddFactoryHandle(Reduce.TypeId_, new ProtocolFactoryHandle<>(
					Reduce::new, rpc -> {
						rpc.Result.globalKey = rpc.Argument.globalKey;
						rpc.Result.state = GlobalCacheManagerConst.StateModify;
						rpc.SendResult();
						return 0;
					}, TransactionLevel.None, DispatchMode.Direct));
		}

		AsyncSocket connect(int port, int serverId) throws Exception {
			var connector = new Connector("127.0.0.1", port, false);
			getConfig().addConnector(connector);
			start();
			var socket = connector.WaitReady();
			var login = new Login();
			login.Argument.serverId = serverId;
			login.SendForWait(socket, 5000).get();
			assertEquals(0, login.getResultCode());
			return socket;
		}
	}

	private static Object field(Object target, String name) throws Exception {
		var field = target.getClass().getDeclaredField(name);
		field.setAccessible(true);
		return requireNonNull(field.get(target));
	}

	private static int start(GlobalCacheManagerAsyncServer gcm) throws Exception {
		gcm.start(InetAddress.getLoopbackAddress(), 0, new Config());
		return ((InetSocketAddress)requireNonNull(((TcpSocket)field(gcm, "serverSocket")).getLocalAddress())).getPort();
	}

	@SuppressWarnings("unchecked")
	private static ConcurrentHashMap<Binary, Object> global(GlobalCacheManagerAsyncServer gcm) throws Exception {
		return (ConcurrentHashMap<Binary, Object>)field(gcm, "global");
	}

	private static Acquire acquire(AsyncSocket socket) {
		var acquire = new Acquire(KEY, GlobalCacheManagerConst.StateModify);
		acquire.SendForWait(socket, 5000).get();
		return acquire;
	}

	@Test
	@Timeout(30)
	public void oldReleaseMustNotEraseTheNewGenerationCacheState() throws Exception {
		Task.tryInitThreadPool();
		var gcm = new GlobalCacheManagerAsyncServer();
		var config = gcm.getGcmConfig();
		int originalCapacity = config.initialCapacity;
		var oldClient = new Client();
		var currentClient = new Client();
		var contender = new Client();
		var holding = new CountDownLatch(1);
		var releaseLock = new CountDownLatch(1);
		var finished = new CountDownLatch(1);
		try (var executor = Executors.newFixedThreadPool(2)) {
			try {
				config.initialCapacity = 31;
				var oldSocket = oldClient.connect(start(gcm), 1);
				assertEquals(0, acquire(oldSocket).getResultCode());
				var oldState = requireNonNull(global(gcm).get(KEY));
				var oldLock = (AbstractAsyncLock)field(oldState, "lock");
				var holdingTask = executor.submit(() -> {
					oldLock.enter(() -> {
						holding.countDown();
						assertTrue(releaseLock.await(15, TimeUnit.SECONDS));
					});
					return null;
				});
				assertTrue(holding.await(5, TimeUnit.SECONDS));

				var holder = requireNonNull(((LongConcurrentHashMap<?>)field(gcm, "sessions")).get(1));
				var future = new GlobalCacheManagerAsyncServer.CountDownFuture();
				future.createOne();
				future.then(__ -> finished.countDown());
				//noinspection JavaReflectionMemberAccess - holder is the private runtime CacheHolder type.
				var release = GlobalCacheManagerAsyncServer.class.getDeclaredMethod(
						"releaseAsync", holder.getClass(), Binary.class,
						GlobalCacheManagerAsyncServer.CountDownFuture.class);
				release.setAccessible(true);
				release.invoke(gcm, holder, KEY, future);

				gcm.stop();
				var newPort = start(gcm);
				var currentSocket = currentClient.connect(newPort, 2);
				assertEquals(0, acquire(currentSocket).getResultCode());
				var currentState = requireNonNull(global(gcm).get(KEY));
				assertNotSame(oldState, currentState);

				releaseLock.countDown();
				holdingTask.get(5, TimeUnit.SECONDS);
				assertTrue(finished.await(5, TimeUnit.SECONDS));
				assertAll(
						() -> assertSame(currentState, global(gcm).get(KEY),
								"old release must keep the new generation key and its Modify owner"),
						() -> {
							var contenderSocket = contender.connect(newPort, 3);
							assertEquals(GlobalCacheManagerConst.AcquireModifyFailed,
									acquire(contenderSocket).getResultCode(), "a second writer must be denied");
						});
			} finally {
				releaseLock.countDown();
				oldClient.stop();
				currentClient.stop();
				contender.stop();
				gcm.stop();
			}
		} finally {
			config.initialCapacity = originalCapacity;
		}
	}
}
