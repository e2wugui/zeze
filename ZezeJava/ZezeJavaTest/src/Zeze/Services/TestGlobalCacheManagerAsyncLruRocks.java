package Zeze.Services;

import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import Zeze.Config;
import Zeze.Net.AsyncSocket;
import Zeze.Net.Binary;
import Zeze.Net.Connector;
import Zeze.Net.Service;
import Zeze.Services.GlobalCacheManager.Acquire;
import Zeze.Services.GlobalCacheManager.Login;
import Zeze.Services.GlobalCacheManager.NormalClose;
import Zeze.Services.GlobalCacheManager.Reduce;
import Zeze.Transaction.DispatchMode;
import Zeze.Transaction.TransactionLevel;
import Zeze.Util.LongConcurrentHashMap;
import Zeze.Util.Task;
import harness.Fast;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import static Zeze.Services.GlobalCacheManagerConst.*;

/**
 * 异步 GCM LRU + RocksDB 本地溢写与 O(1) 逻辑释放专项测试。
 */
@Fast
public class TestGlobalCacheManagerAsyncLruRocks {

	@BeforeAll
	public static void initPool() {
		Task.tryInitThreadPool();
	}

	private static Config isolatedMemoryDbConfig(String tag) {
		var config = new Config();
		config.getDatabaseConfMap().clear();
		var dbConf = new Config.DatabaseConf();
		dbConf.setName("");
		dbConf.setDatabaseType(Config.DbType.Memory);
		dbConf.setDatabaseUrl("mem_gcm_lru_" + tag + "_" + UUID.randomUUID());
		config.getDatabaseConfMap().put("", dbConf);
		return config;
	}

	private static int portOf(GlobalCacheManagerAsyncServer gcm) throws Exception {
		var f = GlobalCacheManagerAsyncServer.class.getDeclaredField("serverSocket");
		f.setAccessible(true);
		var so = (Zeze.Net.TcpSocket)f.get(gcm);
		Assertions.assertNotNull(so);
		var inet = so.getLocalInet();
		Assertions.assertNotNull(inet);
		return inet.getPort();
	}

	private static GlobalCacheManagerAsyncServer.CacheHolder holderOf(
			GlobalCacheManagerAsyncServer gcm, int serverId) throws Exception {
		var f = GlobalCacheManagerAsyncServer.class.getDeclaredField("sessions");
		f.setAccessible(true);
		@SuppressWarnings("unchecked")
		var sessions = (LongConcurrentHashMap<GlobalCacheManagerAsyncServer.CacheHolder>)f.get(gcm);
		var holder = sessions.get(serverId);
		Assertions.assertNotNull(holder, "session missing for serverId=" + serverId);
		return holder;
	}

	private static Binary keyOf(String prefix, int index) {
		return new Binary((prefix + ":" + index).getBytes(StandardCharsets.UTF_8));
	}

	private static final class TestClient extends Service implements AutoCloseable {
		private final int port;
		private final boolean autoAnswerReduce;
		private final BlockingQueue<Reduce> reduces = new LinkedBlockingQueue<>();
		private @Nullable AsyncSocket socket;

		TestClient(String name, int port, boolean autoAnswerReduce) {
			super(name, new Config());
			this.port = port;
			this.autoAnswerReduce = autoAnswerReduce;
			AddFactoryHandle(Login.TypeId_, new ProtocolFactoryHandle<>(
					Login::new, null, TransactionLevel.None, DispatchMode.Direct));
			AddFactoryHandle(Acquire.TypeId_, new ProtocolFactoryHandle<>(
					Acquire::new, null, TransactionLevel.None, DispatchMode.Direct));
			AddFactoryHandle(NormalClose.TypeId_, new ProtocolFactoryHandle<>(
					NormalClose::new, null, TransactionLevel.None, DispatchMode.Direct));
			AddFactoryHandle(Reduce.TypeId_, new ProtocolFactoryHandle<>(
					Reduce::new, this::onReduce, TransactionLevel.None, DispatchMode.Direct));
		}

		private long onReduce(Reduce rpc) {
			if (autoAnswerReduce) {
				rpc.Result.globalKey = rpc.Argument.globalKey;
				rpc.Result.state = rpc.Argument.state;
				rpc.SendResult();
				return 0;
			}
			reduces.add(rpc);
			return 0;
		}

		AsyncSocket connectAndLogin(int serverId) throws Exception {
			var connector = new Connector("127.0.0.1", port, false);
			getConfig().addConnector(connector);
			start();
			socket = connector.WaitReady();
			var login = new Login();
			login.Argument.serverId = serverId;
			login.Argument.instanceId = serverId * 1000L + 1L;
			login.Argument.globalCacheManagerHashIndex = 0;
			Assertions.assertTrue(login.SendForWait(socket, 10_000).await(10_000));
			Assertions.assertEquals(0, login.getResultCode(), "login must succeed");
			return socket;
		}

		Acquire acquire(Binary key, int state) throws Exception {
			Assertions.assertNotNull(socket);
			var rpc = new Acquire(key, state);
			Assertions.assertTrue(rpc.SendForWait(socket, 10_000).await(10_000), "acquire await timeout");
			Assertions.assertFalse(rpc.isTimeout(), "acquire rpc timeout");
			return rpc;
		}

		long normalClose() throws Exception {
			Assertions.assertNotNull(socket);
			var rpc = new NormalClose();
			Assertions.assertTrue(rpc.SendForWait(socket, 10_000).await(10_000), "normalClose await timeout");
			Assertions.assertFalse(rpc.isTimeout(), "normalClose rpc timeout");
			return rpc.getResultCode();
		}

		@Override
		public void close() throws Exception {
			stop();
		}
	}

	@Test
	@Timeout(30)
	public void testDefaultEnablesRocksDbSpillAndCleansTempDirOnStop(@TempDir Path tempDir) throws Exception {
		var gcm = new GlobalCacheManagerAsyncServer();
		gcm.setSpillRocksDbPath(tempDir.toString());
		gcm.start(InetAddress.getLoopbackAddress(), 0, isolatedMemoryDbConfig("default_spill"));
		Path instanceDir;
		try {
			var store = gcm.getGlobalStoreForTest();
			Assertions.assertTrue(store.isSpillEnabled(), "RocksDB spill must be enabled by default");
			Assertions.assertInstanceOf(LruRocksGlobalStateStore.class, store);
			instanceDir = ((LruRocksGlobalStateStore)store).getInstanceDir();
			Assertions.assertTrue(Files.isDirectory(instanceDir), "instance spill dir must exist while running");
		} finally {
			gcm.stop();
		}
		Assertions.assertFalse(Files.exists(instanceDir), "instance spill dir must be cleaned up on stop");

		// CacheCapacity <= 0 回退纯内存模式
		var memGcm = new GlobalCacheManagerAsyncServer();
		memGcm.setCacheCapacity(0);
		memGcm.start(InetAddress.getLoopbackAddress(), 0, isolatedMemoryDbConfig("memory_fallback"));
		try {
			var store = memGcm.getGlobalStoreForTest();
			Assertions.assertFalse(store.isSpillEnabled());
			Assertions.assertInstanceOf(MemoryGlobalStateStore.class, store);
		} finally {
			memGcm.stop();
		}
	}

	@Test
	@Timeout(60)
	public void testLruEvictToRocksDbAndColdLoadTriggersReduce(@TempDir Path tempDir) throws Exception {
		var gcm = new GlobalCacheManagerAsyncServer();
		gcm.setCacheCapacity(16);
		gcm.setSpillRocksDbPath(tempDir.toString());
		gcm.start(InetAddress.getLoopbackAddress(), 0, isolatedMemoryDbConfig("evict_reduce"));
		try {
			int port = portOf(gcm);
			var store = gcm.getGlobalStoreForTest();
			try (var clientA = new TestClient("LruRocks.EvictA", port, false);
				 var clientB = new TestClient("LruRocks.EvictB", port, true)) {
				clientA.connectAndLogin(21001);
				clientB.connectAndLogin(21002);

				int totalKeys = 200;
				for (int i = 0; i < totalKeys; i++) {
					var r = clientA.acquire(keyOf("k", i), StateModify);
					Assertions.assertEquals(0, r.getResultCode());
				}
				store.triggerEvictNowForTest();
				Assertions.assertTrue(store.hasSpilledToDb(), "overflow must spill keys to RocksDB");
				Assertions.assertTrue(store.getEvictedToDbCount() > 0, "evictedToDbCount must > 0");
				Assertions.assertTrue(store.memorySize() < totalKeys, "memorySize must shrink below total keys");

				// 找两个已经被驱逐到 RocksDB（不在内存 LRU 中）的冷 key
				Binary coldKey1 = null;
				Binary coldKey2 = null;
				for (int i = 0; i < totalKeys; i++) {
					var k = keyOf("k", i);
					if (store.getIfPresent(k) == null) {
						if (coldKey1 == null)
							coldKey1 = k;
						else {
							coldKey2 = k;
							break;
						}
					}
				}
				Assertions.assertNotNull(coldKey1, "must find coldKey1 evicted to RocksDB");
				Assertions.assertNotNull(coldKey2, "must find coldKey2 evicted to RocksDB");

				// B 请求 coldKey1 的 Share -> 必须冷加载并向 A 发 Reduce
				long loadsBefore = store.getColdLoadCount();
				var acqShare = new Acquire(coldKey1, StateShare);
				var futShare = acqShare.SendForWait(clientB.socket, 10_000);
				var reduce1 = clientA.reduces.poll(10, TimeUnit.SECONDS);
				Assertions.assertNotNull(reduce1, "A must receive Reduce for evicted coldKey1");
				Assertions.assertEquals(coldKey1, reduce1.Argument.globalKey);
				reduce1.Result.globalKey = reduce1.Argument.globalKey;
				reduce1.Result.state = StateShare;
				reduce1.SendResult();
				Assertions.assertTrue(futShare.await(10_000));
				Assertions.assertEquals(0, acqShare.getResultCode());
				Assertions.assertEquals(StateShare, acqShare.Result.state);
				Assertions.assertTrue(store.getColdLoadCount() > loadsBefore, "cold load counter must increment");

				// B 请求 coldKey2 的 Modify -> 必须冷加载并向 A 发 Reduce(Invalid)
				var acqModify = new Acquire(coldKey2, StateModify);
				var futModify = acqModify.SendForWait(clientB.socket, 10_000);
				var reduce2 = clientA.reduces.poll(10, TimeUnit.SECONDS);
				Assertions.assertNotNull(reduce2, "A must receive Reduce for evicted coldKey2");
				Assertions.assertEquals(coldKey2, reduce2.Argument.globalKey);
				reduce2.Result.globalKey = reduce2.Argument.globalKey;
				reduce2.Result.state = StateInvalid;
				reduce2.SendResult();
				Assertions.assertTrue(futModify.await(10_000));
				Assertions.assertEquals(0, acqModify.getResultCode());
				Assertions.assertEquals(StateModify, acqModify.Result.state);
			}
		} finally {
			gcm.stop();
		}
	}

	@Test
	@Timeout(60)
	public void testConcurrentColdLoadSingleflight(@TempDir Path tempDir) throws Exception {
		var gcm = new GlobalCacheManagerAsyncServer();
		gcm.setCacheCapacity(16);
		gcm.setSpillRocksDbPath(tempDir.toString());
		gcm.start(InetAddress.getLoopbackAddress(), 0, isolatedMemoryDbConfig("singleflight"));
		try {
			int port = portOf(gcm);
			var store = gcm.getGlobalStoreForTest();
			int readerCount = 6;
			var readers = new ArrayList<TestClient>(readerCount);
			try (var seed = new TestClient("LruRocks.Seed", port, true)) {
				seed.connectAndLogin(22000);
				for (int i = 0; i < 160; i++) {
					var r = seed.acquire(keyOf("sf", i), StateShare);
					Assertions.assertEquals(0, r.getResultCode());
				}
				store.triggerEvictNowForTest();
				Binary coldKey = null;
				for (int i = 0; i < 160; i++) {
					var k = keyOf("sf", i);
					if (store.getIfPresent(k) == null) {
						coldKey = k;
						break;
					}
				}
				Assertions.assertNotNull(coldKey, "must have an evicted cold key");

				for (int i = 0; i < readerCount; i++) {
					var c = new TestClient("LruRocks.Reader" + i, port, true);
					c.connectAndLogin(22001 + i);
					readers.add(c);
				}

				long loadsBefore = store.getColdLoadCount();
				var ready = new CountDownLatch(readerCount);
				var go = new CountDownLatch(1);
				var done = new CountDownLatch(readerCount);
				var error = new AtomicReference<Throwable>();
				var targetKey = coldKey;
				var pool = Executors.newFixedThreadPool(readerCount);
				try {
					for (var reader : readers) {
						pool.execute(() -> {
							ready.countDown();
							try {
								go.await(10, TimeUnit.SECONDS);
								var r = reader.acquire(targetKey, StateShare);
								Assertions.assertEquals(0, r.getResultCode());
								Assertions.assertEquals(StateShare, r.Result.state);
							} catch (Throwable ex) {
								error.compareAndSet(null, ex);
							} finally {
								done.countDown();
							}
						});
					}
					Assertions.assertTrue(ready.await(10, TimeUnit.SECONDS));
					go.countDown();
					Assertions.assertTrue(done.await(20, TimeUnit.SECONDS));
				} finally {
					pool.shutdownNow();
				}
				Assertions.assertNull(error.get(), () -> "concurrent cold load failed: " + error.get());
				Assertions.assertEquals(loadsBefore + 1, store.getColdLoadCount(),
						"singleflight must coalesce concurrent misses into exactly 1 RocksDB load");
			} finally {
				for (var c : readers)
					c.close();
			}
		} finally {
			gcm.stop();
		}
	}

	@Test
	@Timeout(60)
	public void testReleasePersistedKeyPreventsGhostResurrection(@TempDir Path tempDir) throws Exception {
		var gcm = new GlobalCacheManagerAsyncServer();
		gcm.setCacheCapacity(16);
		gcm.setSpillRocksDbPath(tempDir.toString());
		gcm.start(InetAddress.getLoopbackAddress(), 0, isolatedMemoryDbConfig("ghost_prevent"));
		try {
			int port = portOf(gcm);
			var store = gcm.getGlobalStoreForTest();
			try (var clientA = new TestClient("LruRocks.GhostA", port, false);
				 var clientB = new TestClient("LruRocks.GhostB", port, true)) {
				clientA.connectAndLogin(23001);
				clientB.connectAndLogin(23002);

				for (int i = 0; i < 160; i++)
					Assertions.assertEquals(0, clientA.acquire(keyOf("gh", i), StateModify).getResultCode());
				store.triggerEvictNowForTest();

				Binary evictedKey = null;
				for (int i = 0; i < 160; i++) {
					var k = keyOf("gh", i);
					if (store.getIfPresent(k) == null) {
						evictedKey = k;
						break;
					}
				}
				Assertions.assertNotNull(evictedKey);

				// A 主动释放已经落盘的冷 key
				var rel = clientA.acquire(evictedKey, StateInvalid);
				Assertions.assertEquals(0, rel.getResultCode());

				// 再写入更多 key 并驱逐，迫使已置空且 persistedInDb 的 evictedKey 批量 delete 出 RocksDB
				for (int i = 0; i < 200; i++)
					Assertions.assertEquals(0, clientA.acquire(keyOf("fill", i), StateModify).getResultCode());
				for (int round = 0; round < 10 && store.getIfPresent(evictedKey) != null; round++)
					store.triggerEvictNowForTest();
				Assertions.assertNull(store.getIfPresent(evictedKey), "deleted key should be evicted from memory");

				// B 申请 evictedKey：绝不能从 RocksDB 复活 A 的旧 Modify 锁，A 不应收到任何 Reduce！
				var acqB = clientB.acquire(evictedKey, StateModify);
				Assertions.assertEquals(0, acqB.getResultCode());
				Assertions.assertEquals(StateModify, acqB.Result.state);
				Assertions.assertNull(clientA.reduces.poll(200, TimeUnit.MILLISECONDS),
						"released & evicted key must NOT resurrect ghost Modify holder");
			}
		} finally {
			gcm.stop();
		}
	}

	@Test
	@Timeout(60)
	public void testRevokingSessionSpilledToRocksDbStillBlocksUntilRevoked(@TempDir Path tempDir) throws Exception {
		var gcm = new GlobalCacheManagerAsyncServer();
		gcm.setCacheCapacity(16);
		gcm.setSpillRocksDbPath(tempDir.toString());
		gcm.start(InetAddress.getLoopbackAddress(), 0, isolatedMemoryDbConfig("revoking_fence"));
		try {
			int port = portOf(gcm);
			var store = gcm.getGlobalStoreForTest();
			try (var clientA = new TestClient("LruRocks.RevokeA", port, false);
				 var clientB = new TestClient("LruRocks.RevokeB", port, true)) {
				clientA.connectAndLogin(24001);
				clientB.connectAndLogin(24002);

				for (int i = 0; i < 160; i++)
					Assertions.assertEquals(0, clientA.acquire(keyOf("rv", i), StateModify).getResultCode());

				var holderA = holderOf(gcm, 24001);
				// 模拟 A 进入 REVOKING（墓碑尚未落库/未过安全窗）：保留在 sessionsByEpoch 中
				holderA.lock();
				try {
					holderA.markRevokingLocked();
				} finally {
					holderA.unlock();
				}

				// 驱逐冷 key 到 RocksDB
				store.triggerEvictNowForTest();
				Binary evictedKey = null;
				for (int i = 0; i < 160; i++) {
					var k = keyOf("rv", i);
					if (store.getIfPresent(k) == null) {
						evictedKey = k;
						break;
					}
				}
				Assertions.assertNotNull(evictedKey);

				// B 冷读 evictedKey：尽管已从内存驱逐再从 RocksDB 加载，仍须识别 REVOKING 并严格拒绝放权！
				var blocked = clientB.acquire(evictedKey, StateModify);
				Assertions.assertEquals(AcquireModifyFailed, blocked.getResultCode(),
						"spilled key owned by REVOKING session must remain blocked (fail-closed)");

				// 墓碑落库且过安全窗：O(1) 置 REVOKED 并从 sessionsByEpoch 注销
				holderA.lock();
				try {
					holderA.markRevokedLocked();
				} finally {
					holderA.unlock();
				}

				// B 再次申请：无需遍历释放，立即获权！
				var granted = clientB.acquire(evictedKey, StateModify);
				Assertions.assertEquals(0, granted.getResultCode(),
						"after REVOKED, O(1) logical release must allow B to acquire immediately");
				Assertions.assertEquals(StateModify, granted.Result.state);
			}
		} finally {
			gcm.stop();
		}
	}

	@Test
	@Timeout(60)
	public void testNormalCloseO1LogicalReleaseAndDeadKeySweep(@TempDir Path tempDir) throws Exception {
		var gcm = new GlobalCacheManagerAsyncServer();
		gcm.setCacheCapacity(16);
		gcm.setSpillRocksDbPath(tempDir.toString());
		gcm.start(InetAddress.getLoopbackAddress(), 0, isolatedMemoryDbConfig("normal_close_sweep"));
		try {
			int port = portOf(gcm);
			var store = gcm.getGlobalStoreForTest();
			try (var clientA = new TestClient("LruRocks.CloseA", port, false);
				 var clientB = new TestClient("LruRocks.CloseB", port, true)) {
				clientA.connectAndLogin(25001);
				clientB.connectAndLogin(25002);

				for (int i = 0; i < 160; i++)
					Assertions.assertEquals(0, clientA.acquire(keyOf("nc", i), StateModify).getResultCode());
				store.triggerEvictNowForTest();
				Assertions.assertTrue(store.hasSpilledToDb());

				Binary coldKey = null;
				for (int i = 0; i < 160; i++) {
					var k = keyOf("nc", i);
					if (store.getIfPresent(k) == null) {
						coldKey = k;
						break;
					}
				}
				Assertions.assertNotNull(coldKey);

				// A 正常关服：O(1) 逻辑释放
				Assertions.assertEquals(0, clientA.normalClose(), "NormalClose must succeed in O(1)");

				// B 直接拿 coldKey 的 Modify（无 Reduce、立即成功），验证活 key 绝不被后续清扫误删
				var acqB = clientB.acquire(coldKey, StateModify);
				Assertions.assertEquals(0, acqB.getResultCode());
				Assertions.assertEquals(StateModify, acqB.Result.state);
				var holderB = holderOf(gcm, 25002);

				// 触发后台死会话冷库清扫
				store.triggerSweepNowForTest();
				Assertions.assertTrue(store.getSweptDeadDbKeysCount() > 0,
						"background sweep must reclaim dead session keys from RocksDB");
				Assertions.assertEquals(StateModify, gcm.getKeyStateForTest(holderB, coldKey),
						"sweep must NOT delete active key acquired by B");
			}
		} finally {
			gcm.stop();
		}
	}

	@Test
	@Timeout(60)
	public void testConcurrentMixedWorkloadUnderHeavyEviction(@TempDir Path tempDir) throws Exception {
		var gcm = new GlobalCacheManagerAsyncServer();
		gcm.setCacheCapacity(32);
		gcm.setSpillRocksDbPath(tempDir.toString());
		gcm.start(InetAddress.getLoopbackAddress(), 0, isolatedMemoryDbConfig("concurrent_heavy"));
		try {
			int port = portOf(gcm);
			var store = gcm.getGlobalStoreForTest();
			int clientCount = 4;
			int keySpace = 240;
			int opsPerClient = 400;
			var clients = new ArrayList<TestClient>(clientCount);
			for (int i = 0; i < clientCount; i++) {
				var c = new TestClient("LruRocks.Mix" + i, port, true);
				c.connectAndLogin(26000 + i);
				clients.add(c);
			}
			var failures = new AtomicReference<Throwable>();
			var successOps = new AtomicInteger();
			var pool = Executors.newFixedThreadPool(clientCount);
			var done = new CountDownLatch(clientCount);
			try {
				for (int idx = 0; idx < clientCount; idx++) {
					final int cid = idx;
					final var client = clients.get(idx);
					pool.execute(() -> {
						var rnd = new java.util.Random(1000L + cid);
						try {
							for (int op = 0; op < opsPerClient; op++) {
								var key = keyOf("mix", rnd.nextInt(keySpace));
								int action = rnd.nextInt(3);
								int state = action == 0 ? StateShare : (action == 1 ? StateModify : StateInvalid);
								var r = client.acquire(key, state);
								long rc = r.getResultCode();
								if (rc != 0
										&& rc != AcquireShareAlreadyIsModify
										&& rc != AcquireModifyAlreadyIsModify
										&& rc != AcquireShareDeadLockFound
										&& rc != AcquireModifyDeadLockFound
										&& rc != AcquireShareFailed
										&& rc != AcquireModifyFailed
										&& rc != StateReduceErrorFreshAcquire) {
									throw new AssertionError("unexpected rc=" + rc + " for state=" + state);
								}
								successOps.incrementAndGet();
							}
						} catch (Throwable ex) {
							failures.compareAndSet(null, ex);
						} finally {
							done.countDown();
						}
					});
				}
				Assertions.assertTrue(done.await(45, TimeUnit.SECONDS), "mixed workload timed out");
			} finally {
				pool.shutdownNow();
				for (var c : clients)
					c.close();
			}
			Assertions.assertNull(failures.get(), () -> "mixed workload failed: " + failures.get());
			Assertions.assertEquals(clientCount * opsPerClient, successOps.get());
			Assertions.assertTrue(store.hasSpilledToDb(), "heavy workload should have spilled to RocksDB");
			for (int k = 0; k < keySpace; k++) {
				Assertions.assertEquals(StateInvalid, gcm.getPendingStateForTest(keyOf("mix", k)),
						"pending state must reset cleanly for key " + k);
			}
		} finally {
			gcm.stop();
		}
	}
}
