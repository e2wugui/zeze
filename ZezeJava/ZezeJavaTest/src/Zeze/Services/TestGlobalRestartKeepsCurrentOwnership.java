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
import Zeze.Services.GlobalCoordinator.Acquire;
import Zeze.Services.GlobalCoordinator.Login;
import Zeze.Services.GlobalCoordinator.Reduce;
import Zeze.Transaction.DispatchMode;
import Zeze.Transaction.TransactionLevel;
import Zeze.Util.AbstractAsyncLock;
import Zeze.Util.LongConcurrentHashMap;
import Zeze.Util.Task;
import harness.Fast;
import harness.Regression;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import static java.util.Objects.requireNonNull;
import static org.junit.jupiter.api.Assertions.*;

/** Uses real GlobalCoordinator start/stop, sockets and AsyncLock; no Application or database is needed. */
@Fast
public class TestGlobalRestartKeepsCurrentOwnership {
	private static final Binary KEY = new Binary("restart-owned-key");

	private static final class Client extends Service {
		Client() {
			super("TestGlobalRestartKeepsCurrentOwnership.Client", new Config());
			AddFactoryHandle(Login.TypeId_, new ProtocolFactoryHandle<>(
					Login::new, null, TransactionLevel.None, DispatchMode.Direct));
			AddFactoryHandle(Acquire.TypeId_, new ProtocolFactoryHandle<>(
					Acquire::new, null, TransactionLevel.None, DispatchMode.Direct));
			AddFactoryHandle(Reduce.TypeId_, new ProtocolFactoryHandle<>(
					Reduce::new, rpc -> {
						rpc.Result.globalKey = rpc.Argument.globalKey;
						rpc.Result.state = GlobalCoordinatorConst.StateModify;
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

	private static int start(GlobalCoordinatorServer global) throws Exception {
		global.start(InetAddress.getLoopbackAddress(), 0, new Config());
		return ((InetSocketAddress)requireNonNull(((TcpSocket)field(global, "serverSocket")).getLocalAddress())).getPort();
	}

	private static GlobalStateStore global(GlobalCoordinatorServer global) {
		return global.getGlobalStoreForTest();
	}

	private static Acquire acquire(AsyncSocket socket) {
		var acquire = new Acquire(KEY, GlobalCoordinatorConst.StateModify);
		acquire.SendForWait(socket, 5000).get();
		return acquire;
	}

	@Test
	@Regression
	@Timeout(30)
	public void delayedDepositionMustNotKickRestartedSessions() throws Exception {
		Task.tryInitThreadPool();
		var global = new GlobalCoordinatorServer();
		global.getGlobalConfig().initialCapacity = 31;
		global.setCacheCapacity(0);
		global.setLeaseControlPlane(new InMemoryLeaseControlPlane());
		var client = new Client();
		try {
			start(global);
			var old = requireNonNull(global.getLeaseCoordinatorOrNull());
			// 模拟旧任期自检已取出退位回调，在 callback.run() 前被挂起。
			var deposed = (Runnable)field(old, "onDeposed");
			global.stop();
			var socket = client.connect(start(global), 42);
			var current = requireNonNull(global.getLeaseCoordinatorOrNull());
			assertTrue(current.getGlobalTerm() > old.getGlobalTerm());
			assertEquals(0, acquire(socket).getResultCode());
			var sessions = (LongConcurrentHashMap<?>)field(global, "sessions");
			var holder = (GlobalCoordinatorServer.CacheHolder)requireNonNull(sessions.get(42));

			deposed.run();
			assertSame(holder, sessions.get(42));
			assertTrue(holder.isActive());
			assertEquals(GlobalCoordinatorConst.AcquireModifyAlreadyIsModify, acquire(socket).getResultCode());
			// 当前代次自己的退位回调仍须正常冻结会话。
			((Runnable)field(current, "onDeposed")).run();
			assertFalse(holder.isActive());
			assertNull(sessions.get(42));
		} finally {
			client.stop();
			global.stop();
		}
	}

	@Test
	@Timeout(30)
	public void oldReleaseMustNotEraseTheNewGenerationCacheState() throws Exception {
		Task.tryInitThreadPool();
		var global = new GlobalCoordinatorServer();
		var config = global.getGlobalConfig();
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
				var oldSocket = oldClient.connect(start(global), 1);
				assertEquals(0, acquire(oldSocket).getResultCode());
				var oldState = requireNonNull(global(global).getIfPresent(KEY));
				var oldLock = (AbstractAsyncLock)field(oldState, "lock");
				var holdingTask = executor.submit(() -> {
					oldLock.enter(() -> {
						holding.countDown();
						assertTrue(releaseLock.await(15, TimeUnit.SECONDS));
					});
					return null;
				});
				assertTrue(holding.await(5, TimeUnit.SECONDS));

				var holder = requireNonNull(((LongConcurrentHashMap<?>)field(global, "sessions")).get(1));
				var future = new GlobalCoordinatorServer.CountDownFuture();
				future.createOne();
				future.then(__ -> finished.countDown());
				//noinspection JavaReflectionMemberAccess - holder is the private runtime CacheHolder type.
				var release = GlobalCoordinatorServer.class.getDeclaredMethod(
						"releaseAsync", holder.getClass(), Binary.class,
						GlobalCoordinatorServer.CountDownFuture.class);
				release.setAccessible(true);
				release.invoke(global, holder, KEY, future);

				global.stop();
				var newPort = start(global);
				var currentSocket = currentClient.connect(newPort, 2);
				assertEquals(0, acquire(currentSocket).getResultCode());
				var currentState = requireNonNull(global(global).getIfPresent(KEY));
				assertNotSame(oldState, currentState);

				releaseLock.countDown();
				holdingTask.get(5, TimeUnit.SECONDS);
				assertTrue(finished.await(5, TimeUnit.SECONDS));
				assertAll(
						() -> assertSame(currentState, global(global).getIfPresent(KEY),
								"old release must keep the new generation key and its Modify owner"),
						() -> {
							var contenderSocket = contender.connect(newPort, 3);
							assertEquals(GlobalCoordinatorConst.AcquireModifyFailed,
									acquire(contenderSocket).getResultCode(), "a second writer must be denied");
						});
			} finally {
				releaseLock.countDown();
				oldClient.stop();
				currentClient.stop();
				contender.stop();
				global.stop();
			}
		} finally {
			config.initialCapacity = originalCapacity;
		}
	}
}
