package Zeze.Services;

import java.net.InetAddress;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import Zeze.Config;
import Zeze.Net.AsyncSocket;
import Zeze.Net.Binary;
import Zeze.Net.Connector;
import Zeze.Net.Service;
import Zeze.Services.GlobalCoordinator.Acquire;
import Zeze.Services.GlobalCoordinator.Login;
import Zeze.Services.GlobalCoordinator.NormalClose;
import Zeze.Services.GlobalCoordinator.Reduce;
import Zeze.Services.GlobalCoordinator.Reclaim;
import Zeze.Services.GlobalCoordinator.ReLogin;
import Zeze.Services.GlobalSessionManager.ReclaimResult;
import Zeze.Transaction.DispatchMode;
import Zeze.Transaction.TransactionLevel;
import Zeze.Util.LongConcurrentHashMap;
import Zeze.Util.Task;
import harness.Fast;
import harness.ForkedJvmExtension;
import harness.Regression;
import harness.proc.Procs;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import static Zeze.Services.GlobalCoordinatorConst.*;

/**
 * 异步 GlobalCoordinator LRU + RocksDB 本地溢写与 O(1) 逻辑释放专项测试。
 */
@Fast
public class TestGlobalCoordinatorLruRocks {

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
		dbConf.setDatabaseUrl("mem_global_lru_" + tag + "_" + UUID.randomUUID());
		config.getDatabaseConfMap().put("", dbConf);
		return config;
	}

	private static int portOf(GlobalCoordinatorServer global) throws Exception {
		var f = GlobalCoordinatorServer.class.getDeclaredField("serverSocket");
		f.setAccessible(true);
		var so = (Zeze.Net.TcpSocket)f.get(global);
		Assertions.assertNotNull(so);
		var inet = so.getLocalInet();
		Assertions.assertNotNull(inet);
		return inet.getPort();
	}

	private static GlobalCoordinatorServer.CacheHolder holderOf(
			GlobalCoordinatorServer global, int serverId) throws Exception {
		var f = GlobalCoordinatorServer.class.getDeclaredField("sessions");
		f.setAccessible(true);
		@SuppressWarnings("unchecked")
		var sessions = (LongConcurrentHashMap<GlobalCoordinatorServer.CacheHolder>)f.get(global);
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
			AddFactoryHandle(ReLogin.TypeId_, new ProtocolFactoryHandle<>(
					ReLogin::new, null, TransactionLevel.None, DispatchMode.Direct));
			AddFactoryHandle(Reclaim.TypeId_, new ProtocolFactoryHandle<>(
					Reclaim::new, null, TransactionLevel.None, DispatchMode.Direct));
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
			login.Argument.globalCoordinatorHashIndex = 0;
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
	public void testReclaimReconnectDiscardsOldBatchCompletion() {
		var progress = new GlobalSessionManager.ReclaimProgress();
		var first = new Reclaim();
		var keys = java.util.List.of(keyOf("first", 1), keyOf("second", 2));
		int end = first.Argument.fillBatch(keys, 0, 106);
		Assertions.assertEquals(1, end);
		var last = new Reclaim();
		last.Argument.fillBatch(keys, end, 106);
		Assertions.assertTrue(progress.begin(1, first));
		Assertions.assertFalse(progress.begin(1, last));
		Assertions.assertFalse(progress.begin(2, last));
		var retry = new Reclaim();
		retry.Argument.fillBatch(keys, 0, 106);
		Assertions.assertTrue(progress.begin(2, retry));
		Assertions.assertFalse(progress.finish(2, first, ReclaimResult.INSTALLED));
		Assertions.assertFalse(progress.finish(1, first, ReclaimResult.LOAD_FAILED));
		Assertions.assertTrue(progress.finish(2, retry, ReclaimResult.INSTALLED));
		Assertions.assertFalse(progress.complete());
		Assertions.assertTrue(progress.begin(2, last));
		Assertions.assertTrue(progress.finish(2, last, ReclaimResult.INSTALLED));
		Assertions.assertTrue(progress.complete());
	}

	@Test
	public void testReclaimBatchesRespectEncodedPacketLimit() {
		var keys = new ArrayList<Binary>();
		for (int i = 0; i < 130_000; i++) {
			var bytes = new byte[16];
			java.nio.ByteBuffer.wrap(bytes).putInt(i);
			keys.add(new Binary(bytes));
		}
		int limit = new Zeze.Net.SocketOptions().getInputBufferMaxProtocolSize();
		int batches = 0;
		for (int offset = 0; offset < keys.size(); batches++) {
			var rpc = new Reclaim();
			int end = rpc.Argument.fillBatch(keys, offset, limit);
			rpc.setSessionId(Long.MAX_VALUE);
			var bb = rpc.encode();
			Assertions.assertTrue(bb.size() <= limit);
			bb.ReadIndex += Zeze.Net.Protocol.HEADER_SIZE;
			var received = new Reclaim();
			received.decode(bb);
			var decoded = received.Argument;
			Assertions.assertEquals(offset, decoded.offset);
			Assertions.assertEquals(keys.size(), decoded.totalKeys);
			Assertions.assertEquals(keys.subList(offset, end), decoded.modifyKeys);
			offset = end;
		}
		Assertions.assertTrue(batches > 1);
		Assertions.assertThrows(IllegalArgumentException.class, () ->
				new Reclaim().Argument.fillBatch(java.util.List.of(new Binary(new byte[256])), 0, 256));
	}

	@Test
	@Timeout(45)
	public void testReclaimKeepsGateClosedUntilContiguousFinalBatch() throws Exception {
		var config = isolatedMemoryDbConfig("batches");
		config.getDefaultServiceConf().getSocketOptions().setInputBufferMaxProtocolSize(128);
		String dep = "reclaim_" + UUID.randomUUID();
		var seed = GlobalLeaseCoordinator.open(config, null, null, dep, 0, 1, "local", 30000, 35000, 4);
		long epoch;
		try {
			epoch = seed.allocateEpochAndRegister(27201, 123L);
		} finally {
			seed.close();
		}
		var global = new GlobalCoordinatorServer();
		global.setShardMeta(dep, 0, 1, "local");
		global.setLeaseTimeouts(30000, 35000);
		global.setCacheCapacity(0);
		global.start(InetAddress.getLoopbackAddress(), 0, config);
		try (var client = new TestClient("Reclaim.Batches", portOf(global), true)) {
			var coord = java.util.Objects.requireNonNull(global.getLeaseCoordinatorOrNull());
			var connector = new Connector("127.0.0.1", portOf(global), false);
			client.getConfig().addConnector(connector);
			client.start();
			var so = connector.WaitReady();
			client.socket = so;
			var login = new ReLogin();
			login.Argument.serverId = 27201;
			login.Argument.instanceId = 123L;
			login.Argument.permissionEpoch = epoch;
			Assertions.assertTrue(login.SendForWait(so, 5000).await(5000));
			Assertions.assertEquals(0, login.getResultCode());
			Assertions.assertTrue(login.Result.needReclaim);
			Assertions.assertEquals(128, login.Result.reclaimMaxBytes);
			var keys = java.util.List.of(keyOf("one-long-batch-key", 1), keyOf("one-long-batch-key", 2),
					keyOf("one-long-batch-key", 3));
			int installed = 0;
			for (int offset : new int[]{0, 2, 0, 1, 2}) {
				var rpc = new Reclaim();
				rpc.Argument.serverId = 27201;
				rpc.Argument.instanceId = 123L;
				rpc.Argument.permissionEpoch = epoch;
				rpc.Argument.globalTerm = login.Result.globalTerm;
				rpc.Argument.fillBatch(keys, offset, login.Result.reclaimMaxBytes);
				Assertions.assertTrue(rpc.SendForWait(so, 5000).await(5000));
				Assertions.assertFalse(rpc.isTimeout());
				if (offset != installed) {
					Assertions.assertEquals(BindConflict, rpc.getResultCode());
					Assertions.assertTrue(coord.isReclaiming());
					continue;
				}
				Assertions.assertEquals(0, rpc.getResultCode());
				installed++;
				if (offset < 2) {
					Assertions.assertTrue(coord.isReclaiming());
					Assertions.assertEquals(GlobalReclaiming, client.acquire(keys.get(0), StateModify).getResultCode());
				}
			}
			Assertions.assertFalse(coord.isReclaiming());
			for (var key : keys)
				Assertions.assertEquals(StateModify, global.getKeyStateForTest(holderOf(global, 27201), key));
		} finally {
			global.stop();
		}
	}

	@Test
	public void testMalformedSpillCannotLoadOrSweep() {
		var cs = new GlobalCoordinatorServer.CacheState(keyOf("bad", 1), new Zeze.Util.AsyncLock(Runnable::run));
		var bb = Zeze.Serialize.ByteBuffer.Allocate(24);
		bb.WriteByte(1);
		bb.WriteLong8(256L);
		bb.WriteLong8(1L);
		var valid = bb.Copy();
		Assertions.assertTrue(LruRocksGlobalStateStore.isAllHoldersReleased(valid, ep -> null));
		var wrongFlag = valid.clone();
		wrongFlag[0] = 0;
		var unknown = valid.clone();
		unknown[0] = 2;
		var negSeq = valid.clone();
		negSeq[negSeq.length - 1] = (byte)0x80; // negative grantSeq in little-endian long
		var missingSeq = java.util.Arrays.copyOf(valid, 9);
		for (var raw : new byte[][]{wrongFlag, unknown, negSeq, missingSeq, {}, {0, 0}, {0, 1}, {1, 1},
				{1, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0},
				java.util.Arrays.copyOf(valid, valid.length + 1)}) {
			Assertions.assertThrows(IllegalStateException.class,
					() -> LruRocksGlobalStateStore.decodeInto(cs, raw, ep -> null));
			Assertions.assertThrows(IllegalStateException.class,
					() -> LruRocksGlobalStateStore.isAllHoldersReleased(raw, ep -> null));
		}
	}

	private static GlobalCoordinatorServer startSpill(Path root) throws Exception {
		var global = new GlobalCoordinatorServer();
		global.setSpillRocksDbPath(root.toString());
		global.start(InetAddress.getLoopbackAddress(), 0, isolatedMemoryDbConfig("spill_lifecycle"));
		return global;
	}

	public static final class SpillChild {
		public static void main(String[] args) throws Exception {
			Task.tryInitThreadPool();
			if (args[0].equals("reuse")) {
				Files.createFile(Path.of("starting"));
				try (var scan = GlobalSpillDirectory.open(Path.of("spill"), 0, 0)) {
					Files.writeString(Path.of("reuse"), scan.path().getFileName().toString());
				}
				System.exit(0);
			}
			var global = startSpill(Path.of("spill"));
			var store = (LruRocksGlobalStateStore)global.getGlobalStoreForTest();
			Files.writeString(Path.of(args[0]), store.getInstanceDir().getFileName().toString());
			if (args[0].equals("crash"))
				Runtime.getRuntime().halt(17);
			System.exit(0); // 不显式 stop，验证 JVM 停机回调。
		}
	}

	private static Path runSpillChild(Path work, String mode) throws Exception {
		var args = Procs.shortLivedJavaArgs("-Dzeze.test.env=off", "-cp",
				ForkedJvmExtension.frameworkClasspath(SpillChild.class), SpillChild.class.getName(), mode);
		var file = work.resolve("java.args");
		Files.write(file, args.stream().map(a -> "\"" + a.replace("\\", "\\\\") + "\"").toList(),
				java.nio.charset.Charset.forName(System.getProperty("native.encoding", "UTF-8")));
		var log = work.resolve(mode + ".log");
		var child = new ProcessBuilder(Procs.JAVAW, "@" + file).directory(work.toFile())
				.redirectErrorStream(true).redirectOutput(log.toFile()).start();
		try {
			Assertions.assertTrue(child.waitFor(30, TimeUnit.SECONDS), "child timed out");
			var transcript = new String(Files.readAllBytes(log), StandardCharsets.UTF_8);
			ForkedJvmExtension.checkLinkage(transcript);
			Assertions.assertEquals(mode.equals("crash") ? 17 : 0, child.exitValue(), transcript);
			return work.resolve("spill").resolve(Files.readString(work.resolve(mode)));
		} finally {
			if (child.isAlive())
				child.destroyForcibly().waitFor();
		}
	}

	@Test
	@Timeout(30)
	public void testStartupSkipsUnownedDirectories(@TempDir Path root) throws Exception {
		var legacy = Files.createDirectory(root.resolve("global-s0-p0-123-1-abcdef01"));
		var sentinel = Files.writeString(legacy.resolve("CURRENT"), "legacy");
		var other = Files.createDirectory(root.resolve("global-shared"));
		var marker = Files.createFile(root.resolve("global-shared.owner"));
		var global = startSpill(root);
		try {
			Assertions.assertEquals("legacy", Files.readString(sentinel));
			Assertions.assertTrue(Files.isDirectory(other));
			Assertions.assertTrue(Files.isRegularFile(marker));
		} finally {
			global.stop();
		}
	}

	@Test
	@Regression
	@Timeout(90)
	public void testShutdownAndCrashRecoveryPreserveLiveStores(@TempDir Path work) throws Exception {
		var root = work.resolve("spill");
		var live = startSpill(root);
		try {
			var store = (LruRocksGlobalStateStore)live.getGlobalStoreForTest();
			var current = store.getInstanceDir().resolve("CURRENT");
			var normal = runSpillChild(work, "normal");
			Assertions.assertFalse(Files.exists(normal));
			Assertions.assertTrue(Files.isRegularFile(current));
			var stale = runSpillChild(work, "crash");
			Assertions.assertTrue(Files.isRegularFile(stale.resolve("CURRENT")));
			var restarted = startSpill(root);
			try {
				Assertions.assertFalse(Files.exists(stale));
				Assertions.assertTrue(Files.isRegularFile(current));
				var table = store.getRocksTableForTest();
				byte[] key = {1}, value = {2};
				table.put(key, value);
				Assertions.assertArrayEquals(value, table.get(key));
				table.delete(key);
			} finally {
				restarted.stop();
			}
		} finally {
			live.stop();
		}
		try (var entries = Files.list(root)) {
			Assertions.assertEquals(java.util.List.of(root.resolve(GlobalSpillDirectory.ROOT_LOCK)), entries.toList());
		}
	}

	@Test
	@Regression
	@Timeout(60)
	public void testScanWaitsForSameNameReplacement(@TempDir Path work) throws Exception {
		var root = Files.createDirectory(work.resolve("spill"));
		var dir = Files.createDirectory(root.resolve("global-s0-p0-123-1-0123456789abcdef0123456789abcdef"));
		var marker = Files.createFile(root.resolve(dir.getFileName() + ".owner"));
		var lockPath = root.resolve(GlobalSpillDirectory.ROOT_LOCK);
		try (var pool = Executors.newSingleThreadExecutor();
			 var channel = FileChannel.open(lockPath, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
			var rootLock = channel.lock();
			var scanner = pool.submit(() -> runSpillChild(work, "reuse"));
			try {
				while (!Files.exists(work.resolve("starting"))) {
					if (scanner.isDone())
						Assertions.fail("child exited before startup: " + scanner.get());
					Thread.sleep(10);
				}
				// 模拟删除旧 owner 后、同名目录重新发布前的窗口。扫描必须在打开旧 owner 前等待。
				Assertions.assertThrows(TimeoutException.class, () -> scanner.get(500, TimeUnit.MILLISECONDS));
				Assertions.assertTrue(Files.isDirectory(dir));
				Files.delete(dir);
				Files.delete(marker);
				try (var owner = FileChannel.open(marker, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
					 var ignored = owner.lock()) {
					Files.createDirectory(dir);
					var sentinel = Files.writeString(dir.resolve("CURRENT"), "new generation");
					rootLock.release();
					Assertions.assertFalse(Files.exists(scanner.get(30, TimeUnit.SECONDS)));
					Assertions.assertEquals("new generation", Files.readString(sentinel));
					Assertions.assertTrue(Files.isRegularFile(marker));
				}
			} finally {
				if (rootLock.isValid())
					rootLock.release();
			}
		}
		try (var next = GlobalSpillDirectory.open(root, 0, 0)) {
			Assertions.assertFalse(Files.exists(dir), "unlocked replacement must be reclaimable");
			Assertions.assertFalse(Files.exists(marker));
		}
	}

	// 只隔离目录管理类及其匿名 FileVisitor，避免重复加载 RocksDB native 库。
	private static URLClassLoader isolatedDirectoryLoader() {
		var type = GlobalSpillDirectory.class;
		return new URLClassLoader(new URL[]{type.getProtectionDomain().getCodeSource().getLocation()},
				type.getClassLoader()) {
			@Override
			protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
				if (!name.equals(type.getName()) && !name.startsWith(type.getName() + "$"))
					return super.loadClass(name, resolve);
				synchronized (getClassLoadingLock(name)) {
					var loaded = findLoadedClass(name);
					if (loaded == null)
						loaded = findClass(name);
					if (resolve)
						resolveClass(loaded);
					return loaded;
				}
			}
		};
	}

	@Test
	@Regression
	@Timeout(60)
	public void testConcurrentClassLoadersPreserveProcessLock(@TempDir Path work) throws Exception {
		var root = work.resolve("spill");
		var live = startSpill(root);
		try (var loader = isolatedDirectoryLoader(); var pool = Executors.newFixedThreadPool(2)) {
			var store = (LruRocksGlobalStateStore)live.getGlobalStoreForTest();
			var dir = store.getInstanceDir();
			var isolated = loader.loadClass(GlobalSpillDirectory.class.getName());
			Assertions.assertNotSame(GlobalSpillDirectory.class, isolated);
			var foreign = isolated.getDeclaredMethod("isForeignInstance", String.class);
			foreign.setAccessible(true);
			Assertions.assertEquals(false, foreign.invoke(null, dir.getFileName().toString()));
			var open = isolated.getDeclaredMethod("open", Path.class, int.class, int.class);
			open.setAccessible(true);
			var start = new CountDownLatch(1);
			var other = pool.submit(() -> {
				start.await();
				for (int i = 0; i < 30; i++) {
					try (var ignored = (AutoCloseable)open.invoke(null, root, 0, 0)) {
						Assertions.assertTrue(Files.isRegularFile(dir.resolve("CURRENT")));
					}
				}
				return null;
			});
			var local = pool.submit(() -> {
				start.await();
				for (int i = 0; i < 30; i++) {
					try (var temp = GlobalSpillDirectory.open(root, 0, 0)) {
						Assertions.assertTrue(Files.isDirectory(temp.path()));
					}
				}
				return null;
			});
			start.countDown();
			other.get(20, TimeUnit.SECONDS);
			local.get(20, TimeUnit.SECONDS);
			// 由另一进程验证 OS 锁仍然有效，不能只依赖本 JVM 的 OverlappingFileLockException。
			runSpillChild(work, "normal");
			Assertions.assertTrue(Files.isRegularFile(dir.resolve("CURRENT")));
			var table = store.getRocksTableForTest();
			byte[] key = {3}, value = {4};
			table.put(key, value);
			Assertions.assertArrayEquals(value, table.get(key));
			table.delete(key);
		} finally {
			live.stop();
		}
	}

	@Test
	@Timeout(30)
	public void testDefaultEnablesRocksDbSpillAndCleansTempDirOnStop(@TempDir Path tempDir) throws Exception {
		var global = new GlobalCoordinatorServer();
		global.setSpillRocksDbPath(tempDir.toString());
		global.start(InetAddress.getLoopbackAddress(), 0, isolatedMemoryDbConfig("default_spill"));
		Path instanceDir;
		try {
			var store = global.getGlobalStoreForTest();
			Assertions.assertTrue(store.isSpillEnabled(), "RocksDB spill must be enabled by default");
			Assertions.assertInstanceOf(LruRocksGlobalStateStore.class, store);
			instanceDir = ((LruRocksGlobalStateStore)store).getInstanceDir();
			Assertions.assertTrue(Files.isDirectory(instanceDir), "instance spill dir must exist while running");
		} finally {
			global.stop();
		}
		Assertions.assertFalse(Files.exists(instanceDir), "instance spill dir must be cleaned up on stop");

		// CacheCapacity <= 0 回退纯内存模式
		var memGlobal = new GlobalCoordinatorServer();
		memGlobal.setCacheCapacity(0);
		memGlobal.start(InetAddress.getLoopbackAddress(), 0, isolatedMemoryDbConfig("memory_fallback"));
		try {
			var store = memGlobal.getGlobalStoreForTest();
			Assertions.assertFalse(store.isSpillEnabled());
			Assertions.assertInstanceOf(MemoryGlobalStateStore.class, store);
		} finally {
			memGlobal.stop();
		}
	}

	@Test
	@Timeout(60)
	public void testLruEvictToRocksDbAndColdLoadTriggersReduce(@TempDir Path tempDir) throws Exception {
		var global = new GlobalCoordinatorServer();
		global.setCacheCapacity(16);
		global.setSpillRocksDbPath(tempDir.toString());
		global.start(InetAddress.getLoopbackAddress(), 0, isolatedMemoryDbConfig("evict_reduce"));
		try {
			int port = portOf(global);
			var store = global.getGlobalStoreForTest();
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
			global.stop();
		}
	}

	@Test
	@Timeout(60)
	public void testConcurrentColdLoadSingleflight(@TempDir Path tempDir) throws Exception {
		var global = new GlobalCoordinatorServer();
		global.setCacheCapacity(16);
		global.setSpillRocksDbPath(tempDir.toString());
		global.start(InetAddress.getLoopbackAddress(), 0, isolatedMemoryDbConfig("singleflight"));
		try {
			int port = portOf(global);
			var store = global.getGlobalStoreForTest();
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
			global.stop();
		}
	}

	@Test
	@Timeout(60)
	public void testReleasePersistedKeyPreventsGhostResurrection(@TempDir Path tempDir) throws Exception {
		var global = new GlobalCoordinatorServer();
		global.setCacheCapacity(16);
		global.setSpillRocksDbPath(tempDir.toString());
		global.start(InetAddress.getLoopbackAddress(), 0, isolatedMemoryDbConfig("ghost_prevent"));
		try {
			int port = portOf(global);
			var store = global.getGlobalStoreForTest();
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
			global.stop();
		}
	}

	@Test
	@Timeout(60)
	public void testRevokingSessionSpilledToRocksDbStillBlocksUntilRevoked(@TempDir Path tempDir) throws Exception {
		var global = new GlobalCoordinatorServer();
		global.setCacheCapacity(16);
		global.setSpillRocksDbPath(tempDir.toString());
		global.start(InetAddress.getLoopbackAddress(), 0, isolatedMemoryDbConfig("revoking_fence"));
		try {
			int port = portOf(global);
			var store = global.getGlobalStoreForTest();
			try (var clientA = new TestClient("LruRocks.RevokeA", port, false);
				 var clientB = new TestClient("LruRocks.RevokeB", port, true)) {
				clientA.connectAndLogin(24001);
				clientB.connectAndLogin(24002);

				for (int i = 0; i < 160; i++)
					Assertions.assertEquals(0, clientA.acquire(keyOf("rv", i), StateModify).getResultCode());

				var holderA = holderOf(global, 24001);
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
			global.stop();
		}
	}

	@Test
	@Timeout(60)
	public void testNormalCloseO1LogicalReleaseAndDeadKeySweep(@TempDir Path tempDir) throws Exception {
		var global = new GlobalCoordinatorServer();
		global.setCacheCapacity(16);
		global.setSpillRocksDbPath(tempDir.toString());
		global.start(InetAddress.getLoopbackAddress(), 0, isolatedMemoryDbConfig("normal_close_sweep"));
		try {
			int port = portOf(global);
			var store = global.getGlobalStoreForTest();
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
				var holderB = holderOf(global, 25002);

				// 触发后台死会话冷库清扫
				store.triggerSweepNowForTest();
				Assertions.assertTrue(store.getSweptDeadDbKeysCount() > 0,
						"background sweep must reclaim dead session keys from RocksDB");
				Assertions.assertEquals(StateModify, global.getKeyStateForTest(holderB, coldKey),
						"sweep must NOT delete active key acquired by B");
			}
		} finally {
			global.stop();
		}
	}

	@Test
	@Timeout(60)
	public void testConcurrentMixedWorkloadUnderHeavyEviction(@TempDir Path tempDir) throws Exception {
		var global = new GlobalCoordinatorServer();
		global.setCacheCapacity(32);
		global.setSpillRocksDbPath(tempDir.toString());
		global.start(InetAddress.getLoopbackAddress(), 0, isolatedMemoryDbConfig("concurrent_heavy"));
		try {
			int port = portOf(global);
			var store = global.getGlobalStoreForTest();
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
				Assertions.assertEquals(StateInvalid, global.getPendingStateForTest(keyOf("mix", k)),
						"pending state must reset cleanly for key " + k);
			}
		} finally {
			global.stop();
		}
	}

	@Test
	@Timeout(60)
	public void testSweepPartialExceptionPreservesRevivedKeyAndNeverHangsPlaceholders(@TempDir Path tempDir) throws Exception {
		var global = new GlobalCoordinatorServer();
		global.setCacheCapacity(8);
		global.setSpillRocksDbPath(tempDir.toString());
		global.start(InetAddress.getLoopbackAddress(), 0, isolatedMemoryDbConfig("sweep_fault_p0"));
		try {
			int port = portOf(global);
			var store = (LruRocksGlobalStateStore)global.getGlobalStoreForTest();
			try (var clientA = new TestClient("LruRocks.P0A", port, false);
				 var clientB = new TestClient("LruRocks.P0B", port, false);
				 var clientC = new TestClient("LruRocks.P0C", port, true)) {
				clientA.connectAndLogin(27001);
				clientB.connectAndLogin(27002);
				clientC.connectAndLogin(27003);

				for (int i = 0; i < 60; i++)
					Assertions.assertEquals(0, clientA.acquire(keyOf("swp", i), StateModify).getResultCode());
				store.triggerEvictNowForTest();
				Assertions.assertTrue(store.hasSpilledToDb());

				var evictedKeys = new ArrayList<Binary>();
				for (int i = 0; i < 60 && evictedKeys.size() < 3; i++) {
					var k = keyOf("swp", i);
					if (store.getIfPresent(k) == null)
						evictedKeys.add(k);
				}
				Assertions.assertEquals(3, evictedKeys.size(), "must have at least 3 evicted keys");
				var kRevived = evictedKeys.get(0);
				var kThrow = evictedKeys.get(1);
				var kUnprocessed = evictedKeys.get(2);

				// A 正常关闭，使盘上这批键均成为死记录
				Assertions.assertEquals(0, clientA.normalClose());

				// 构造属于活跃会话 B 的 Modify 编码字节，并在盘上写入 kRevived -> Modify(B) 模拟快照后复活并溢写回盘
				var holderB = holderOf(global, 27002);
				var bb = Zeze.Serialize.ByteBuffer.Allocate(24);
				bb.WriteByte((byte)1);
				bb.WriteLong8(holderB.permissionEpoch);
				bb.WriteLong8(1L);
				byte[] revivedBytes = bb.CopyIf();

				var seenCount = new AtomicInteger();
				var injectedRevived = new AtomicReference<Binary>();
				var injectedThrow = new AtomicReference<Binary>();
				store.sweepLatestReaderOverrideForTest = k -> {
					int idx = seenCount.getAndIncrement();
					if (idx == 0) {
						// 第 1 条检出复活，同时将真值写入 RocksDB 模拟快照后并发复活并驱逐
						store.getRocksTableForTest().put(k.bytesUnsafe(), k.getOffset(), k.size(),
								revivedBytes, 0, revivedBytes.length);
						injectedRevived.set(k);
						return revivedBytes;
					}
					if (idx == 1) {
						injectedThrow.set(k);
						throw new org.rocksdb.RocksDBException("injected sweep read failure");
					}
					return store.getRocksTableForTest().get(k.bytesUnsafe(), k.getOffset(), k.size());
				};
				try {
					store.triggerSweepNowForTest();
				} finally {
					store.sweepLatestReaderOverrideForTest = null;
				}
				var actualRevived = injectedRevived.get();
				var actualThrow = injectedThrow.get();
				Assertions.assertNotNull(actualRevived, "must have triggered revived branch");
				Assertions.assertNotNull(actualThrow, "must have triggered mid-loop exception branch");

				// 断言 1（防 A-P0-1 双 Modify 脑裂）：C 申请 actualRevived 的 Modify 时，必须向活跃持有者 B 发 Reduce！
				var acqRevived = new Acquire(actualRevived, StateModify);
				var futRevived = acqRevived.SendForWait(clientC.socket, 10_000);
				var reduceToB = clientB.reduces.poll(10, TimeUnit.SECONDS);
				Assertions.assertNotNull(reduceToB, "revived key must NOT be overwritten by empty IO_READY placeholder");
				Assertions.assertEquals(actualRevived, reduceToB.Argument.globalKey);
				reduceToB.Result.globalKey = reduceToB.Argument.globalKey;
				reduceToB.Result.state = StateInvalid;
				reduceToB.SendResult();
				Assertions.assertTrue(futRevived.await(10_000));
				Assertions.assertEquals(0, acqRevived.getResultCode());

				// 断言 2（防 A-P0-2 永久 IO_EVICTING 挂死）：抛异常键与未处理到的剩余键均必须被摘除占位、可立即获权！
				var acqThrow = clientC.acquire(actualThrow, StateModify);
				Assertions.assertEquals(0, acqThrow.getResultCode(), "key that threw during sweep must not hang");
				for (var k : new Binary[]{kRevived, kThrow, kUnprocessed}) {
					if (k.equals(actualRevived) || k.equals(actualThrow))
						continue;
					var acqRest = clientC.acquire(k, StateModify);
					Assertions.assertEquals(0, acqRest.getResultCode(), "unprocessed sweep key must not hang in IO_EVICTING");
				}
			}
		} finally {
			global.stop();
		}
	}

	@Test
	@Timeout(60)
	public void testCorruptedRocksDbRecordDecodeFailureDoesNotHangKey(@TempDir Path tempDir) throws Exception {
		var global = new GlobalCoordinatorServer();
		global.setCacheCapacity(8);
		global.setSpillRocksDbPath(tempDir.toString());
		global.start(InetAddress.getLoopbackAddress(), 0, isolatedMemoryDbConfig("decode_corrupt_p1"));
		try {
			int port = portOf(global);
			var store = (LruRocksGlobalStateStore)global.getGlobalStoreForTest();
			try (var clientA = new TestClient("LruRocks.CorruptA", port, true)) {
				clientA.connectAndLogin(27101);
				for (int i = 0; i < 40; i++)
					Assertions.assertEquals(0, clientA.acquire(keyOf("seed", i), StateModify).getResultCode());
				store.triggerEvictNowForTest();
				Assertions.assertTrue(store.hasSpilledToDb());

				// 直接往 RocksDB 注入一条截断损坏的记录（FLAG_MODIFY=1 但缺少 8 字节 epoch）
				var corruptKey = new Binary("corrupted-record-key".getBytes(StandardCharsets.UTF_8));
				byte[] truncated = new byte[]{1};
				store.getRocksTableForTest().put(corruptKey.bytesUnsafe(), corruptKey.getOffset(), corruptKey.size(),
						truncated, 0, truncated.length);

				// 冷加载解码异常后必须唤醒并返回 AcquireException，绝不可永久挂死在 IO_LOADING
				var res = clientA.acquire(corruptKey, StateModify);
				Assertions.assertEquals(AcquireException, res.getResultCode(),
						"corrupted record decode failure must return AcquireException instead of hanging");
				Assertions.assertNull(store.getIfPresent(corruptKey),
						"failed decode placeholder must be cleaned up from LRU");
			}
		} finally {
			global.stop();
		}
	}

	@Test
	@Timeout(60)
	public void testMemoryModeSlowDeadKeySweepReclaimsClosedSessionKeys() throws Exception {
		var global = new GlobalCoordinatorServer();
		global.setCacheCapacity(0);
		global.start(InetAddress.getLoopbackAddress(), 0, isolatedMemoryDbConfig("mem_sweep_p1"));
		try {
			int port = portOf(global);
			var store = global.getGlobalStoreForTest();
			Assertions.assertFalse(store.isSpillEnabled());
			try (var clientA = new TestClient("MemSweep.A", port, true);
				 var clientB = new TestClient("MemSweep.B", port, true)) {
				clientA.connectAndLogin(27201);
				clientB.connectAndLogin(27202);
				for (int i = 0; i < 100; i++)
					Assertions.assertEquals(0, clientA.acquire(keyOf("mk", i), StateModify).getResultCode());
				Assertions.assertEquals(100, store.memorySize());

				Assertions.assertEquals(0, clientA.normalClose());
				var keepKey = keyOf("mk", 0);
				Assertions.assertEquals(0, clientB.acquire(keepKey, StateModify).getResultCode());

				var busy = java.util.Objects.requireNonNull(store.getIfPresent(keyOf("mk", 1)));
				var sizeDuringSweep = new AtomicInteger();
				Assertions.assertTrue(busy.lock.tryEnter(() -> {
					store.triggerSweepNowForTest();
					sizeDuringSweep.set(store.memorySize());
				}));
				Assertions.assertEquals(2, sizeDuringSweep.get());
				long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
				while (store.getSweptDeadDbKeysCount() < 99L && System.nanoTime() < deadline)
					Thread.sleep(20);
				Assertions.assertEquals(1, store.memorySize(), "memory mode sweep must reclaim all 99 dead keys");
				Assertions.assertEquals(99L, store.getSweptDeadDbKeysCount());
				Assertions.assertEquals(StateModify, global.getKeyStateForTest(holderOf(global, 27202), keepKey));
			}
		} finally {
			global.stop();
		}
	}

	@Test
	@Timeout(60)
	public void testEvictionSkipsBusyPendingKeysAndDoesNotStarve(@TempDir Path tempDir) throws Exception {
		var global = new GlobalCoordinatorServer();
		global.setCacheCapacity(8);
		global.setSpillRocksDbPath(tempDir.toString());
		global.start(InetAddress.getLoopbackAddress(), 0, isolatedMemoryDbConfig("evict_starve_p1"));
		try {
			int port = portOf(global);
			var store = global.getGlobalStoreForTest();
			try (var clientA = new TestClient("EvictStarve.A", port, false);
				 var clientB = new TestClient("EvictStarve.B", port, true)) {
				clientA.connectAndLogin(27301);
				clientB.connectAndLogin(27302);

				// 1. 先创建 8 个最老的 key，并用 B 发起 Modify 让它们处于 pending 等待 A 的 Reduce（不立即回包）
				var pendingRpcs = new ArrayList<Acquire>();
				for (int i = 0; i < 8; i++)
					Assertions.assertEquals(0, clientA.acquire(keyOf("busy", i), StateModify).getResultCode());
				for (int i = 0; i < 8; i++) {
					var req = new Acquire(keyOf("busy", i), StateModify);
					req.SendForWait(clientB.socket, 30_000);
					pendingRpcs.add(req);
				}
				var parkedReduces = new ArrayList<Reduce>();
				for (int i = 0; i < 8; i++) {
					var r = clientA.reduces.poll(10, TimeUnit.SECONDS);
					Assertions.assertNotNull(r);
					parkedReduces.add(r);
				}

				// 2. 再创建 48 个可驱逐的冷 key，触发驱逐：不能被 8 个最老的 busy key 霸占堆而饿死！
				for (int i = 0; i < 48; i++)
					Assertions.assertEquals(0, clientA.acquire(keyOf("cold", i), StateModify).getResultCode());
				store.triggerEvictNowForTest();
				Assertions.assertTrue(store.hasSpilledToDb(), "eviction must bypass busy pending keys and spill cold keys");
				Assertions.assertTrue(store.memorySize() < 40, "memorySize must drop below total keys, got " + store.memorySize());

				// 收尾应答 Reduce，避免停机等待
				for (var r : parkedReduces) {
					r.Result.globalKey = r.Argument.globalKey;
					r.Result.state = StateInvalid;
					r.SendResult();
				}
				for (var req : pendingRpcs) {
					var fut = req.getFuture();
					if (fut != null)
						fut.await(10_000);
				}
			}
		} finally {
			global.stop();
		}
	}

	@Test
	@Timeout(60)
	public void testEncodeStateShareSinglePassImmuneToConcurrentRelease() throws Exception {
		var global = new GlobalCoordinatorServer();
		global.setCacheCapacity(0);
		global.start(InetAddress.getLoopbackAddress(), 0, isolatedMemoryDbConfig("encode_share_single_pass"));
		try {
			int port = portOf(global);
			int holderCount = 8;
			var clients = new ArrayList<TestClient>(holderCount);
			var holders = new ArrayList<GlobalCoordinatorServer.CacheHolder>(holderCount);
			try {
				for (int i = 0; i < holderCount; i++) {
					var c = new TestClient("EncShare." + i, port, true);
					c.connectAndLogin(27400 + i);
					clients.add(c);
					holders.add(holderOf(global, 27400 + i));
				}

				var state = new GlobalCoordinatorServer.CacheState(keyOf("enc", 1), new Zeze.Util.AsyncLock(Runnable::run));
				for (var h : holders)
					state.putShare(h, 1L);

				var leaseStateField = GlobalCoordinatorServer.CacheHolder.class.getDeclaredField("leaseState");
				leaseStateField.setAccessible(true);
				@SuppressWarnings({"unchecked", "rawtypes"})
				var activeEnum = Enum.valueOf((Class<Enum>)leaseStateField.getType(), "ACTIVE");
				@SuppressWarnings({"unchecked", "rawtypes"})
				var closedEnum = Enum.valueOf((Class<Enum>)leaseStateField.getType(), "CLOSED");

				var stop = new java.util.concurrent.atomic.AtomicBoolean(false);
				var flipper = new Thread(() -> {
					int step = 0;
					while (!stop.get()) {
						try {
							var target = holders.get(step++ % holderCount);
							leaseStateField.set(target, (step & 1) == 0 ? closedEnum : activeEnum);
						} catch (IllegalAccessException e) {
							throw new RuntimeException(e);
						}
					}
				}, "share-lease-flipper");
				flipper.start();
				try {
					var bb = Zeze.Serialize.ByteBuffer.Allocate(256);
					for (int i = 0; i < 20_000; i++) {
						bb.Reset();
						if (LruRocksGlobalStateStore.encodeState(state, bb)) {
							byte[] raw = bb.CopyIf();
							var decoded = new GlobalCoordinatorServer.CacheState(keyOf("enc", 1), new Zeze.Util.AsyncLock(Runnable::run));
							// 严禁因两遍 TOCTOU 产生截断记录抛出 IllegalStateException
							LruRocksGlobalStateStore.decodeInto(decoded, raw, ep -> {
								for (var h : holders) {
									if (h.permissionEpoch == ep)
										return h;
								}
								return null;
							});
						}
					}
				} finally {
					stop.set(true);
					flipper.join(5_000);
					for (var h : holders)
						leaseStateField.set(h, activeEnum);
				}
			} finally {
				for (var c : clients)
					c.close();
			}
		} finally {
			global.stop();
		}
	}

	@Test
	@Timeout(60)
	public void testTransientLoadFailureDetachesPoisonedEntryAndRecoversUnderHotRetries(@TempDir Path tempDir) throws Exception {
		var global = new GlobalCoordinatorServer();
		global.setCacheCapacity(4);
		global.setSpillRocksDbPath(tempDir.toString());
		global.start(InetAddress.getLoopbackAddress(), 0, isolatedMemoryDbConfig("transient_load_fail"));
		try {
			int port = portOf(global);
			var store = (LruRocksGlobalStateStore)global.getGlobalStoreForTest();
			try (var clientA = new TestClient("LoadFail.A", port, true);
				 var clientB = new TestClient("LoadFail.B", port, true)) {
				clientA.connectAndLogin(27501);
				clientB.connectAndLogin(27502);

				var hotKey = keyOf("hot-load-fail", 0);
				Assertions.assertEquals(0, clientA.acquire(hotKey, StateModify).getResultCode());
				for (int i = 0; i < 32; i++)
					Assertions.assertEquals(0, clientA.acquire(keyOf("pad-load", i), StateModify).getResultCode());
				store.triggerEvictNowForTest();
				Assertions.assertTrue(store.hasSpilledToDb());

				// 确保 hotKey 已驱逐到磁盘，再次访问必定触发冷加载 doLoad
				var table = store.getRocksTableForTest();
				Assertions.assertNotNull(table.get(hotKey.bytesUnsafe(), hotKey.getOffset(), hotKey.size()));

				// 注入一次性瞬态读盘异常，同时两个并发请求命中同一热键（保证 hasWaiters() == true）
				var failGate = new java.util.concurrent.CountDownLatch(1);
				var entered = new java.util.concurrent.CountDownLatch(1);
				var failedOnce = new java.util.concurrent.atomic.AtomicBoolean(false);
				store.loadReaderOverrideForTest = k -> {
					if (k.equals(hotKey) && failedOnce.compareAndSet(false, true)) {
						entered.countDown();
						try {
							failGate.await(5, TimeUnit.SECONDS);
						} catch (InterruptedException ignored) {
						}
						throw new RuntimeException("injected transient rocksdb read error");
					}
					try {
						return table.get(k.bytesUnsafe(), k.getOffset(), k.size());
					} catch (Exception e) {
						throw new RuntimeException(e);
					}
				};
				try {
					var req1 = new Acquire(hotKey, StateShare);
					var req2 = new Acquire(hotKey, StateShare);
					req1.SendForWait(clientB.socket, 15_000);
					Assertions.assertTrue(entered.await(5, TimeUnit.SECONDS), "first request must enter doLoad");
					req2.SendForWait(clientB.socket, 15_000);
					Thread.sleep(50); // 让 req2 排队在同一个中毒 CacheState 上
					failGate.countDown();

					req1.getFuture().await(15_000);
					req2.getFuture().await(15_000);
					Assertions.assertEquals(AcquireException, req1.getResultCode());
					Assertions.assertEquals(AcquireException, req2.getResultCode());

					// 紧接着发起热键重试：中毒条目必须已从 LRU 摘除，重试立刻成功而非永久活锁
					var retry = clientB.acquire(hotKey, StateShare);
					Assertions.assertEquals(0, retry.getResultCode(),
							"subsequent hot-key retry must succeed immediately after transient doLoad failure");
					Assertions.assertEquals(StateShare, retry.Result.state);
				} finally {
					store.loadReaderOverrideForTest = null;
				}
			}
		} finally {
			global.stop();
		}
	}

	@Test
	@Timeout(60)
	public void testColdReleaseDoesNotRevokeNewerModifyOnSameConnection(@TempDir Path tempDir) throws Exception {
		var global = new GlobalCoordinatorServer();
		global.setCacheCapacity(4);
		global.setSpillRocksDbPath(tempDir.toString());
		global.start(InetAddress.getLoopbackAddress(), 0, isolatedMemoryDbConfig("cold_release_order"));
		try {
			int port = portOf(global);
			var store = (LruRocksGlobalStateStore)global.getGlobalStoreForTest();
			try (var clientA = new TestClient("ColdRel.A", port, false);
				 var clientB = new TestClient("ColdRel.B", port, false)) {
				clientA.connectAndLogin(27601);
				clientB.connectAndLogin(27602);

				var targetKey = keyOf("cold-rel-target", 0);
				var probeKey = keyOf("cold-rel-probe", 0);
				Assertions.assertEquals(0, clientA.acquire(targetKey, StateModify).getResultCode());
				for (int i = 0; i < 32; i++)
					Assertions.assertEquals(0, clientA.acquire(keyOf("cold-rel-pad", i), StateModify).getResultCode());
				store.triggerEvictNowForTest();
				Assertions.assertTrue(store.hasSpilledToDb());
				var table = store.getRocksTableForTest();
				Assertions.assertNotNull(table.get(targetKey.bytesUnsafe(), targetKey.getOffset(), targetKey.size()));
				Assertions.assertNull(store.getIfPresent(targetKey), "targetKey must be cold in RocksDB");

				var loadEntered = new CountDownLatch(1);
				var releaseLoad = new CountDownLatch(1);
				store.loadReaderOverrideForTest = k -> {
					if (k.equals(targetKey)) {
						loadEntered.countDown();
						try {
							releaseLoad.await(10, TimeUnit.SECONDS);
						} catch (InterruptedException ignored) {
						}
					}
					try {
						return table.get(k.bytesUnsafe(), k.getOffset(), k.size());
					} catch (Exception e) {
						throw new RuntimeException(e);
					}
				};
				try {
					// 1. A 先发 StateInvalid 释放，挂起在冷加载 IO_LOADING 上
					var oldRelease = new Acquire(targetKey, StateInvalid);
					var oldRelFut = oldRelease.SendForWait(clientA.socket, 15_000);
					Assertions.assertTrue(loadEntered.await(5, TimeUnit.SECONDS), "old release must enter cold load");

					// 2. A 未换连接，对同一键重新申请 Modify，并用另一键确认服务端已处理同一连接上的后续流量
					var newModify = new Acquire(targetKey, StateModify);
					var newModFut = newModify.SendForWait(clientA.socket, 15_000);
					Assertions.assertEquals(0, clientA.acquire(probeKey, StateModify).getResultCode());

					// 3. 放行读盘，等待 A 的新 Modify 完成
					releaseLoad.countDown();
					Assertions.assertTrue(newModFut.await(10_000), "new modify must finish");
					Assertions.assertTrue(oldRelFut.await(10_000), "old release must finish");
					var acqRes = new Zeze.Transaction.IGlobalAgent.AcquireResult(
							newModify.getResultCode(), newModify.Result.state, null);
					Assertions.assertTrue(acqRes.isSuccess(),
							"new Modify must succeed: rc=" + newModify.getResultCode() + " state=" + newModify.Result.state);
					Assertions.assertEquals(StateModify, newModify.Result.state);

					// 4. B 申请同一键 Modify 时，必须向 A 发起 Reduce 并等待 A 确认，绝不可直接成功
					var bAcquire = new Acquire(targetKey, StateModify);
					var bFut = bAcquire.SendForWait(clientB.socket, 10_000);
					var reduceToA = clientA.reduces.poll(5, TimeUnit.SECONDS);
					Assertions.assertNotNull(reduceToA, "B Modify must trigger Reduce to A (old release must not revoke new Modify)");
					Assertions.assertEquals(targetKey, reduceToA.Argument.globalKey);
					Assertions.assertFalse(bFut.isDone(), "B must wait for A Reduce response");

					reduceToA.Result.globalKey = reduceToA.Argument.globalKey;
					reduceToA.Result.state = StateInvalid;
					reduceToA.SendResult();
					Assertions.assertTrue(bFut.await(10_000));
					Assertions.assertEquals(0, bAcquire.getResultCode());
					Assertions.assertEquals(StateModify, bAcquire.Result.state);
				} finally {
					releaseLoad.countDown();
					store.loadReaderOverrideForTest = null;
				}
			}
		} finally {
			global.stop();
		}
	}

	@Test
	@Timeout(60)
	public void testStaleReleaseSeqCannotRevokeGrantAfterSpillReloadOrDemote(@TempDir Path tempDir) throws Exception {
		var global = new GlobalCoordinatorServer();
		global.setCacheCapacity(4);
		global.setSpillRocksDbPath(tempDir.toString());
		global.start(InetAddress.getLoopbackAddress(), 0, isolatedMemoryDbConfig("stale_release_seq"));
		try {
			int port = portOf(global);
			var store = (LruRocksGlobalStateStore)global.getGlobalStoreForTest();
			var releaseAsyncMethod = GlobalCoordinatorServer.class.getDeclaredMethod(
					"releaseAsync", Acquire.class, GlobalCoordinatorServer.CacheHolder.class,
					long.class, long.class, GlobalStateStore.class);
			releaseAsyncMethod.setAccessible(true);

			try (var clientA = new TestClient("SeqCheck.A", port, false);
				 var clientB = new TestClient("SeqCheck.B", port, false)) {
				clientA.connectAndLogin(27611);
				clientB.connectAndLogin(27612);
				var holderA = holderOf(global, 27611);

				// 场景 1：Share -> 升级 Modify -> AlreadyIsModify -> 溢写 RocksDB 并重载 -> 乱序旧 seq 释放不可撤销 Modify
				var key1 = keyOf("seq-mod-spill", 1);
				Assertions.assertEquals(0, clientA.acquire(key1, StateShare).getResultCode());
				Assertions.assertEquals(0, clientA.acquire(key1, StateModify).getResultCode());
				var dupMod = clientA.acquire(key1, StateModify);
				Assertions.assertEquals(AcquireModifyAlreadyIsModify, dupMod.getResultCode());
				Assertions.assertEquals(StateModify, dupMod.Result.state);

				for (int i = 0; i < 32; i++)
					Assertions.assertEquals(0, clientA.acquire(keyOf("seq-pad", i), StateModify).getResultCode());
				store.triggerEvictNowForTest();
				Assertions.assertTrue(store.hasSpilledToDb());
				Assertions.assertNull(store.getIfPresent(key1));

				// 模拟跨队列/IO_REMOVED 重试导致更早序号（seq=1，小于最近一次 AlreadyIsModify seq=3）在落盘重载后执行
				var relDone1 = new CountDownLatch(1);
				var staleRelWrapper = new Acquire(key1, StateInvalid) {
					@Override
					protected boolean sendResultCode(long code, @Nullable Binary result) {
						setResultCode(code);
						relDone1.countDown();
						return true;
					}
				};
				var getServerMethod = GlobalCoordinatorServer.class.getDeclaredMethod("getServer");
				getServerMethod.setAccessible(true);
				var serverService = (Zeze.Net.Service)getServerMethod.invoke(global);
				var serverSocketA = serverService.GetSocket(holderA.sessionId());
				Assertions.assertNotNull(serverSocketA);
				staleRelWrapper.setSender(serverSocketA);
				releaseAsyncMethod.invoke(global, staleRelWrapper, holderA, holderA.generation(), 1L, store);
				Assertions.assertTrue(relDone1.await(5, TimeUnit.SECONDS));
				Assertions.assertEquals(0, staleRelWrapper.getResultCode());
				Assertions.assertEquals(StateModify, staleRelWrapper.Result.state,
						"stale release seq must preserve Modify even after RocksDB spill & reload");
				Assertions.assertEquals(StateModify, global.getKeyStateForTest(holderA, key1));

				// 场景 2：Modify 被 B 申请 Share 降级为 Share 后，A 继承原 grantSeq，旧 seq 释放不可撤销降级后的 Share
				var bShare = new Acquire(key1, StateShare);
				var bShareFut = bShare.SendForWait(clientB.socket, 10_000);
				var reduceToShare = clientA.reduces.poll(5, TimeUnit.SECONDS);
				Assertions.assertNotNull(reduceToShare);
				reduceToShare.Result.globalKey = reduceToShare.Argument.globalKey;
				reduceToShare.Result.state = StateShare;
				reduceToShare.SendResult();
				Assertions.assertTrue(bShareFut.await(10_000));
				Assertions.assertEquals(0, bShare.getResultCode());
				Assertions.assertEquals(StateShare, global.getKeyStateForTest(holderA, key1));

				var relDone2 = new CountDownLatch(1);
				var staleRelShare = new Acquire(key1, StateInvalid) {
					@Override
					protected boolean sendResultCode(long code, @Nullable Binary result) {
						setResultCode(code);
						relDone2.countDown();
						return true;
					}
				};
				staleRelShare.setSender(serverSocketA);
				releaseAsyncMethod.invoke(global, staleRelShare, holderA, holderA.generation(), 2L, store);
				Assertions.assertTrue(relDone2.await(5, TimeUnit.SECONDS));
				Assertions.assertEquals(0, staleRelShare.getResultCode());
				Assertions.assertEquals(StateShare, staleRelShare.Result.state,
						"stale release seq must not revoke demoted Share");
				Assertions.assertEquals(StateShare, global.getKeyStateForTest(holderA, key1));

				// 场景 3：正常高序号释放仍然生效
				Assertions.assertEquals(0, clientA.acquire(key1, StateInvalid).getResultCode());
				Assertions.assertEquals(StateInvalid, global.getKeyStateForTest(holderA, key1));
			}
		} finally {
			global.stop();
		}
	}

	@Test
	@Timeout(45)
	public void testOldReclaimFailureOrSuccessCallbackDoesNotFreezeOrRefreshRecoveredSession() throws Exception {
		var config = isolatedMemoryDbConfig("old_reclaim_cb");
		String dep = "reclaim_cb_" + UUID.randomUUID();
		var seed = GlobalLeaseCoordinator.open(config, null, null, dep, 0, 1, "local", 30000, 35000, 4);
		long epoch;
		try {
			epoch = seed.allocateEpochAndRegister(27621, 9001L);
		} finally {
			seed.close();
		}
		var global = new GlobalCoordinatorServer();
		global.setShardMeta(dep, 0, 1, "local");
		global.setLeaseTimeouts(30000, 35000);
		global.setCacheCapacity(0);
		global.start(InetAddress.getLoopbackAddress(), 0, config);
		try (var client1 = new TestClient("ReclaimOld.S1", portOf(global), true);
			 var client2 = new TestClient("ReclaimOld.S2", portOf(global), true)) {
			var sessionMgrField = GlobalCoordinatorServer.class.getDeclaredField("sessionManager");
			sessionMgrField.setAccessible(true);
			@SuppressWarnings("unchecked")
			var sessionManager = (GlobalSessionManager<GlobalCoordinatorServer.CacheHolder>)sessionMgrField.get(global);

			// 1. 连接 S1 ReLogin 绑定旧会话
			var conn1 = new Connector("127.0.0.1", portOf(global), false);
			client1.getConfig().addConnector(conn1);
			client1.start();
			var so1 = conn1.WaitReady();
			client1.socket = so1;
			var relogin1 = new ReLogin();
			relogin1.Argument.serverId = 27621;
			relogin1.Argument.instanceId = 9001L;
			relogin1.Argument.permissionEpoch = epoch;
			Assertions.assertTrue(relogin1.SendForWait(so1, 5000).await(5000));
			Assertions.assertEquals(0, relogin1.getResultCode());
			Assertions.assertTrue(relogin1.Result.needReclaim);

			var holder = holderOf(global, 27621);
			var serverField = GlobalCoordinatorServer.class.getDeclaredField("server");
			serverField.setAccessible(true);
			var globalServer = (Service)serverField.get(global);
			Assertions.assertNotNull(globalServer);
			var serverSo1 = globalServer.GetSocket(holder.sessionId());
			Assertions.assertNotNull(serverSo1);

			// 构造挂在旧连接 S1 上的旧 Reclaim 批次
			var oldFailRpc = new Reclaim() {
				@Override
				protected boolean sendResultCode(long code, @Nullable Binary result) {
					setResultCode(code);
					return true;
				}
			};
			oldFailRpc.setSender(serverSo1);
			oldFailRpc.Argument.serverId = 27621;
			oldFailRpc.Argument.instanceId = 9001L;
			oldFailRpc.Argument.permissionEpoch = epoch;
			oldFailRpc.Argument.globalTerm = relogin1.Result.globalTerm;
			oldFailRpc.Argument.fillBatch(java.util.List.of(keyOf("old-reclaim", 1)), 0, 4096);
			Assertions.assertTrue(holder.reclaimProgress().begin(serverSo1.getSessionId(), oldFailRpc));

			// 2. 连接 S2 通过真实 ReLogin 替换连接，并以同一 epoch 完成新一轮 Reclaim
			var conn2 = new Connector("127.0.0.1", portOf(global), false);
			client2.getConfig().addConnector(conn2);
			client2.start();
			var so2 = conn2.WaitReady();
			client2.socket = so2;
			var relogin2 = new ReLogin();
			relogin2.Argument.serverId = 27621;
			relogin2.Argument.instanceId = 9001L;
			relogin2.Argument.permissionEpoch = epoch;
			Assertions.assertTrue(relogin2.SendForWait(so2, 5000).await(5000));
			Assertions.assertEquals(0, relogin2.getResultCode());
			Assertions.assertTrue(relogin2.Result.needReclaim);

			// 2a. 在 S2 尚未完成 Reclaim 前，注入旧批次 installReclaimKey，不应为旧批次安装键状态
			var installMethod = GlobalCoordinatorServer.class.getDeclaredMethod(
					"installReclaimKey", GlobalStateStore.class, GlobalCoordinatorServer.CacheHolder.class,
					Reclaim.class, long.class, GlobalLeaseCoordinator.class, Binary.class,
					AtomicReference.class, GlobalCoordinatorServer.CountDownFuture.class);
			installMethod.setAccessible(true);
			var staleKey = keyOf("old-reclaim-stale-install", 1);
			var staleResult = new AtomicReference<>(ReclaimResult.INSTALLED);
			var staleFuture = new GlobalCoordinatorServer.CountDownFuture().createOne();
			installMethod.invoke(global, global.getGlobalStoreForTest(), holder, oldFailRpc, serverSo1.getSessionId(),
					global.getLeaseCoordinatorOrNull(), staleKey, staleResult, staleFuture);
			var installDone = new CountDownLatch(1);
			staleFuture.then(__ -> installDone.countDown());
			Assertions.assertTrue(installDone.await(5, TimeUnit.SECONDS));
			Assertions.assertEquals(ReclaimResult.INSTALLED, staleResult.get());
			Assertions.assertEquals(StateInvalid, global.getKeyStateForTest(holder, staleKey),
					"old batch installReclaimKey must not install keys after ReLogin replaced socket");

			// 2b. S2 完成空批次 Reclaim，会话恢复为 ACTIVE 且 reclaimPending == false
			var s2Reclaim = new Reclaim();
			s2Reclaim.Argument.serverId = 27621;
			s2Reclaim.Argument.instanceId = 9001L;
			s2Reclaim.Argument.permissionEpoch = epoch;
			s2Reclaim.Argument.globalTerm = relogin2.Result.globalTerm;
			s2Reclaim.Argument.totalKeys = 0;
			Assertions.assertTrue(s2Reclaim.SendForWait(so2, 5000).await(5000));
			Assertions.assertEquals(0, s2Reclaim.getResultCode());
			Assertions.assertTrue(holder.isActive());
			Assertions.assertFalse(holder.reclaimPending());

			// 3. 注入旧批次冲突完成回调：不得冻结已恢复的新会话，返回 BindConflict
			long activeBefore = holder.activeBootNanos();
			Thread.sleep(5);
			var coord = java.util.Objects.requireNonNull(global.getLeaseCoordinatorOrNull());
			sessionManager.finishReclaim(coord, holder, oldFailRpc, ReclaimResult.CONFLICT);
			Assertions.assertEquals(BindConflict, oldFailRpc.getResultCode(),
					"old batch conflict callback must return BindConflict");
			Assertions.assertTrue(holder.isActive(), "recovered session must stay ACTIVE after old batch conflict");
			Assertions.assertEquals(holder, holderOf(global, 27621), "recovered session must stay registered");
			Assertions.assertEquals(activeBefore, holder.activeBootNanos(),
					"old batch conflict callback must not refresh activeBootNanos");

			// 4. 注入旧批次成功完成回调：同样不得刷新活跃时间，返回 BindConflict
			var oldOkRpc = new Reclaim() {
				@Override
				protected boolean sendResultCode(long code, @Nullable Binary result) {
					setResultCode(code);
					return true;
				}
			};
			oldOkRpc.setSender(serverSo1);
			sessionManager.finishReclaim(coord, holder, oldOkRpc, ReclaimResult.INSTALLED);
			Assertions.assertEquals(BindConflict, oldOkRpc.getResultCode(),
					"old batch success callback must return BindConflict");
			Assertions.assertEquals(activeBefore, holder.activeBootNanos(),
					"old batch success callback must not refresh activeBootNanos");

			// 确认 S2 仍可正常申请权限
			Assertions.assertEquals(0, client2.acquire(keyOf("after-old-reclaim", 1), StateModify).getResultCode());
		} finally {
			global.stop();
		}
	}

	@Test
	@Regression
	@Timeout(45)
	public void expiredReclaimCallbackCannotRevokeSameEpochAfterRestart() throws Exception {
		var config = isolatedMemoryDbConfig("reclaim_restart");
		var global = new GlobalCoordinatorServer();
		global.setShardMeta("restart_" + UUID.randomUUID(), 0, 1, "local");
		global.setLeaseTimeouts(30000, 35000);
		global.setCacheCapacity(0);
		var managerField = GlobalCoordinatorServer.class.getDeclaredField("sessionManager");
		managerField.setAccessible(true);
		@SuppressWarnings("unchecked")
		var manager = (GlobalSessionManager<GlobalCoordinatorServer.CacheHolder>)managerField.get(global);
		var delayed = new Reclaim() {
			@Override
			protected boolean sendResultCode(long code, @Nullable Binary result) {
				setResultCode(code);
				return true;
			}
		};
		int sid = 27621;
		long epoch;
		global.start(InetAddress.getLoopbackAddress(), 0, config);
		try {
			epoch = java.util.Objects.requireNonNull(global.getLeaseCoordinatorOrNull()).allocateEpochAndRegister(sid, 9001L);
		} finally {
			global.stop();
		}
		GlobalLeaseCoordinator oldCoord = null;
		GlobalCoordinatorServer.CacheHolder oldHolder = null;
		for (int attempt = 0; attempt < 2; attempt++) {
			global.start(InetAddress.getLoopbackAddress(), 0, config);
			try (var client = new TestClient("Reclaim.Restart", portOf(global), true)) {
				var connector = new Connector("127.0.0.1", portOf(global), false);
				client.getConfig().addConnector(connector);
				client.start();
				client.socket = connector.WaitReady();
				var login = new ReLogin();
				login.Argument.serverId = sid;
				login.Argument.instanceId = 9001L;
				login.Argument.permissionEpoch = epoch;
				login.SendForWait(client.socket, 5000).get();
				Assertions.assertEquals(0, login.getResultCode());
				Assertions.assertTrue(login.Result.needReclaim);
				var holder = holderOf(global, sid);
				var coord = java.util.Objects.requireNonNull(global.getLeaseCoordinatorOrNull());
				if (attempt == 0) {
					oldCoord = coord;
					oldHolder = holder;
					Assertions.assertTrue(holder.reclaimProgress().begin(holder.sessionId(), delayed));
					continue;
				}
				var rpc = new Reclaim();
				rpc.Argument.serverId = sid;
				rpc.Argument.instanceId = 9001L;
				rpc.Argument.permissionEpoch = epoch;
				rpc.Argument.globalTerm = login.Result.globalTerm;
				rpc.SendForWait(client.socket, 5000).get();
				Assertions.assertEquals(0, rpc.getResultCode());
				Assertions.assertFalse(coord.isReclaiming());
				// 只让旧 holder 过期，避免测试真实等待 35s。
				var active = GlobalCoordinatorServer.CacheHolder.class.getDeclaredField("activeBootNanos");
				active.setAccessible(true);
				active.setLong(oldHolder, holder.activeBootNanos() - TimeUnit.MINUTES.toNanos(1));
				manager.finishReclaim(oldCoord, oldHolder, delayed, ReclaimResult.INSTALLED);
				Assertions.assertEquals(GlobalNotLeader, delayed.getResultCode());
				Assertions.assertFalse(coord.isEpochRevokedLocal(epoch));
				Assertions.assertSame(holder, holderOf(global, sid));
				Assertions.assertEquals(0, client.acquire(keyOf("restarted", 1), StateModify).getResultCode());
			} finally {
				global.stop();
			}
		}
	}

	@Test
	@Regression
	@Timeout(45)
	public void transientColdReadKeepsReclaimOffsetAndLocks(@TempDir Path tempDir) throws Exception {
		var config = isolatedMemoryDbConfig("reclaim_retry");
		String dep = "reclaim_retry_" + UUID.randomUUID();
		long epoch;
		var seed = GlobalLeaseCoordinator.open(config, null, null, dep, 0, 1, "local", 30000, 35000, 4);
		try {
			epoch = seed.allocateEpochAndRegister(14631, 9101L);
		} finally {
			seed.close();
		}
		var global = new GlobalCoordinatorServer();
		global.setShardMeta(dep, 0, 1, "local");
		global.setLeaseTimeouts(30000, 35000);
		global.setCacheCapacity(4);
		global.setSpillRocksDbPath(tempDir.toString());
		global.start(InetAddress.getLoopbackAddress(), 0, config);
		try (var client = new TestClient("Reclaim.Retry", portOf(global), true)) {
			var connector = new Connector("127.0.0.1", portOf(global), false);
			client.getConfig().addConnector(connector);
			client.start();
			var so = connector.WaitReady();
			client.socket = so;
			var login = new ReLogin();
			login.Argument.serverId = 14631;
			login.Argument.instanceId = 9101L;
			login.Argument.permissionEpoch = epoch;
			Assertions.assertTrue(login.SendForWait(so, 5000).await(5000));
			Assertions.assertEquals(0, login.getResultCode());
			Assertions.assertTrue(login.Result.needReclaim);
			var holder = holderOf(global, 14631);
			var coord = java.util.Objects.requireNonNull(global.getLeaseCoordinatorOrNull());
			var store = (LruRocksGlobalStateStore)global.getGlobalStoreForTest();
			var keys = new ArrayList<Binary>();
			for (int i = 0; i < 65; i++)
				keys.add(keyOf("cold-reclaim", i));
			// 第一批触发真实溢写。最后一批首次加载失败，再从相同偏移重试。
			for (int attempt = 0; attempt < 3; attempt++) {
				var rpc = new Reclaim();
				rpc.Argument.serverId = login.Argument.serverId;
				rpc.Argument.instanceId = login.Argument.instanceId;
				rpc.Argument.permissionEpoch = epoch;
				rpc.Argument.globalTerm = login.Result.globalTerm;
				rpc.Argument.offset = attempt == 0 ? 0 : 64;
				rpc.Argument.totalKeys = keys.size();
				rpc.Argument.modifyKeys.addAll(keys.subList(rpc.Argument.offset, attempt == 0 ? 64 : 65));
				if (attempt == 1) {
					store.triggerEvictNowForTest();
					Assertions.assertTrue(store.hasSpilledToDb());
					store.loadReaderOverrideForTest = k -> {
						throw new IllegalStateException("transient cold read");
					};
				}
				try {
					Assertions.assertTrue(rpc.SendForWait(so, 5000).await(5000));
					Assertions.assertEquals(attempt == 1 ? GlobalReclaiming : 0, rpc.getResultCode());
				} finally {
					store.loadReaderOverrideForTest = null;
				}
				Assertions.assertTrue(holder.isActive());
				Assertions.assertFalse(coord.isEpochRevokedLocal(epoch));
				Assertions.assertEquals(attempt < 2, holder.reclaimPending());
				Assertions.assertEquals(attempt < 2, coord.isReclaiming());
				if (attempt < 2)
					Assertions.assertEquals(GlobalReclaiming, client.acquire(keys.getLast(), StateModify).getResultCode());
			}
			for (var key : keys)
				Assertions.assertEquals(AcquireModifyAlreadyIsModify, client.acquire(key, StateModify).getResultCode());
		} finally {
			global.stop();
		}
	}

	@Test
	@Timeout(45)
	public void testCurrentReclaimBatchConflictStillFreezesSession() throws Exception {
		var config = isolatedMemoryDbConfig("curr_reclaim_conflict");
		String dep = "reclaim_conflict_" + UUID.randomUUID();
		var seed = GlobalLeaseCoordinator.open(config, null, null, dep, 0, 1, "local", 30000, 35000, 4);
		long epoch1;
		long epoch2;
		try {
			epoch1 = seed.allocateEpochAndRegister(27631, 9101L);
			epoch2 = seed.allocateEpochAndRegister(27632, 9102L);
		} finally {
			seed.close();
		}
		var global = new GlobalCoordinatorServer();
		global.setShardMeta(dep, 0, 1, "local");
		global.setLeaseTimeouts(30000, 35000);
		global.setCacheCapacity(0);
		global.start(InetAddress.getLoopbackAddress(), 0, config);
		try (var client1 = new TestClient("ReclaimConf.1", portOf(global), true);
			 var client2 = new TestClient("ReclaimConf.2", portOf(global), true)) {
			var sharedKey = keyOf("conflict-key", 1);

			// 客户端 1 先 ReLogin 并上报 sharedKey
			var conn1 = new Connector("127.0.0.1", portOf(global), false);
			client1.getConfig().addConnector(conn1);
			client1.start();
			var so1 = conn1.WaitReady();
			var rl1 = new ReLogin();
			rl1.Argument.serverId = 27631;
			rl1.Argument.instanceId = 9101L;
			rl1.Argument.permissionEpoch = epoch1;
			Assertions.assertTrue(rl1.SendForWait(so1, 5000).await(5000));
			Assertions.assertEquals(0, rl1.getResultCode());

			var rc1 = new Reclaim();
			rc1.Argument.serverId = 27631;
			rc1.Argument.instanceId = 9101L;
			rc1.Argument.permissionEpoch = epoch1;
			rc1.Argument.globalTerm = rl1.Result.globalTerm;
			rc1.Argument.fillBatch(java.util.List.of(sharedKey), 0, 4096);
			Assertions.assertTrue(rc1.SendForWait(so1, 5000).await(5000));
			Assertions.assertEquals(0, rc1.getResultCode());

			// 客户端 2 以当前有效连接上报同一个 Modify key，必须命中真实冲突并冻结吊销
			var conn2 = new Connector("127.0.0.1", portOf(global), false);
			client2.getConfig().addConnector(conn2);
			client2.start();
			var so2 = conn2.WaitReady();
			var rl2 = new ReLogin();
			rl2.Argument.serverId = 27632;
			rl2.Argument.instanceId = 9102L;
			rl2.Argument.permissionEpoch = epoch2;
			Assertions.assertTrue(rl2.SendForWait(so2, 5000).await(5000));
			Assertions.assertEquals(0, rl2.getResultCode());
			var holder2 = holderOf(global, 27632);

			var rc2 = new Reclaim();
			rc2.Argument.serverId = 27632;
			rc2.Argument.instanceId = 9102L;
			rc2.Argument.permissionEpoch = epoch2;
			rc2.Argument.globalTerm = rl2.Result.globalTerm;
			rc2.Argument.fillBatch(java.util.List.of(sharedKey), 0, 4096);
			try {
				Assertions.assertTrue(rc2.SendForWait(so2, 5000).await(5000));
				Assertions.assertEquals(SessionRevoked, rc2.getResultCode(),
						"real conflict on current Reclaim batch must revoke session");
			} catch (java.util.concurrent.CompletionException ex) {
				// 冻结时会先踢出连接再回包，客户端可能观测到连接断开异常
				Assertions.assertInstanceOf(Zeze.Net.RpcSocketDisposedException.class, ex.getCause());
			}
			Assertions.assertFalse(holder2.isActive(), "conflicted session must be frozen");
			// 冻结先关闭连接，再登记本地吊销。客户端收到断连时，服务端可能还在两步之间。
			var coord = java.util.Objects.requireNonNull(global.getLeaseCoordinatorOrNull());
			long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
			while (!coord.isEpochRevokedLocal(epoch2) && System.nanoTime() < deadline)
				Thread.sleep(1);
			Assertions.assertTrue(coord.isEpochRevokedLocal(epoch2), "conflicted epoch must be locally revoked");
		} finally {
			global.stop();
		}
	}

	@Test
	@Timeout(60)
	public void testCloseUnderInterruptDrainsActiveIoWithoutNativeCrash(@TempDir Path tempDir) throws Exception {
		var global = new GlobalCoordinatorServer();
		global.setCacheCapacity(4);
		global.setSpillRocksDbPath(tempDir.toString());
		global.start(InetAddress.getLoopbackAddress(), 0, isolatedMemoryDbConfig("close_under_interrupt"));
		var store = (LruRocksGlobalStateStore)global.getGlobalStoreForTest();
		try (var clientA = new TestClient("CloseInt.A", portOf(global), true)) {
			clientA.connectAndLogin(27701);
			var targetKey = keyOf("close-int-target", 0);
			Assertions.assertEquals(0, clientA.acquire(targetKey, StateModify).getResultCode());
			for (int i = 0; i < 32; i++)
				Assertions.assertEquals(0, clientA.acquire(keyOf("close-int-pad", i), StateModify).getResultCode());
			store.triggerEvictNowForTest();
			Assertions.assertTrue(store.hasSpilledToDb());
			Assertions.assertNull(store.getIfPresent(targetKey));

			var ioEntered = new CountDownLatch(1);
			var ioFinished = new java.util.concurrent.atomic.AtomicBoolean(false);
			var table = store.getRocksTableForTest();
			store.loadReaderOverrideForTest = k -> {
				if (k.equals(targetKey)) {
					ioEntered.countDown();
					try {
						Thread.sleep(200);
					} catch (InterruptedException ignored) {
					}
					byte[] raw;
					try {
						raw = table.get(k.bytesUnsafe(), k.getOffset(), k.size());
					} catch (Exception e) {
						throw new RuntimeException(e);
					}
					ioFinished.set(true);
					return raw;
				}
				try {
					return table.get(k.bytesUnsafe(), k.getOffset(), k.size());
				} catch (Exception e) {
					throw new RuntimeException(e);
				}
			};
			try {
				var req = new Acquire(targetKey, StateShare);
				req.SendForWait(clientA.socket, 10_000);
				Assertions.assertTrue(ioEntered.await(5, TimeUnit.SECONDS), "doLoad must enter storeIoPool");

				// 模拟调用线程已带中断标志关闭 store：必须等待在飞 RocksDB 读取完成再关库，最后恢复中断标志
				Thread.currentThread().interrupt();
				try {
					store.close();
					Assertions.assertTrue(ioFinished.get(),
							"close() under interrupt must wait for in-flight RocksDB worker before closing DB");
					Assertions.assertTrue(Thread.interrupted(),
							"close() must restore caller thread interrupt status after safe close");
				} finally {
					Thread.interrupted();
				}
			} finally {
				store.loadReaderOverrideForTest = null;
			}
		} finally {
			global.stop();
		}
	}

	@Test
	@Timeout(60)
	public void testStaleSocketReduceErrorDoesNotPoisonReboundSocket() throws Exception {
		var global = new GlobalCoordinatorServer();
		global.setCacheCapacity(0);
		global.start(InetAddress.getLoopbackAddress(), 0, isolatedMemoryDbConfig("stale_reduce_error"));
		try {
			int port = portOf(global);
			var serverField = GlobalCoordinatorServer.class.getDeclaredField("server");
			serverField.setAccessible(true);
			var globalServer = (Service)serverField.get(global);
			Assertions.assertNotNull(globalServer);

			try (var clientA1 = new TestClient("StaleErr.A1", port, false);
				 var clientA2 = new TestClient("StaleErr.A2", port, false);
				 var clientB = new TestClient("StaleErr.B", port, false)) {
				clientA1.connectAndLogin(27711);
				clientB.connectAndLogin(27712);

				var key = keyOf("stale-err-key", 1);
				Assertions.assertEquals(0, clientA1.acquire(key, StateModify).getResultCode());

				var holderA = holderOf(global, 27711);
				var oldServerSocket = globalServer.GetSocket(holderA.sessionId());
				Assertions.assertNotNull(oldServerSocket);

				// 模拟旧连接 S1 上已有在途单 Modify Reduce（挂在 stage=2），随后 A 通过 ReLogin 换绑健康新连接 S2
				// 关闭 S1 触发真实 OnSocketDisposed -> stage=2 唤醒走 default 分支，绝不可再无参置错禁言 S2！
				var bFirst = new Acquire(key, StateModify);
				var bFirstFut = bFirst.SendForWait(clientB.socket, 5000);
				var reduceOnS1 = clientA1.reduces.poll(3, TimeUnit.SECONDS);
				Assertions.assertNotNull(reduceOnS1, "first B Modify must send Reduce on S1");

				var conn2 = new Connector("127.0.0.1", port, false);
				clientA2.getConfig().addConnector(conn2);
				clientA2.start();
				var so2 = conn2.WaitReady();
				clientA2.socket = so2;
				var relogin = new ReLogin();
				relogin.Argument.serverId = 27711;
				relogin.Argument.instanceId = 27711 * 1000L + 1L;
				relogin.Argument.permissionEpoch = holderA.permissionEpoch;
				Assertions.assertTrue(relogin.SendForWait(so2, 5000).await(5000));
				Assertions.assertEquals(0, relogin.getResultCode());

				// S1 被 tryRebindSocketLocked 关闭，bFirst 因旧连接断开返回 AcquireModifyFailed
				Assertions.assertTrue(bFirstFut.await(5000));
				Assertions.assertEquals(AcquireModifyFailed, bFirst.getResultCode());

				// 额外验证直接调 holderA.setError(oldServerSocket) 同样不污染 S2
				holderA.setError(oldServerSocket);

				// B 立即再次申请同一键 Modify，必须直接向健康新连接 S2 发 Reduce，不得被旧连接误禁言 4 秒
				var bAcq = new Acquire(key, StateModify);
				var bFut = bAcq.SendForWait(clientB.socket, 5000);
				var reduceOnS2 = clientA2.reduces.poll(3, TimeUnit.SECONDS);
				Assertions.assertNotNull(reduceOnS2,
						"stale socket Reduce disposal/stage=2 wake must NOT poison rebound healthy socket S2");
				reduceOnS2.Result.globalKey = reduceOnS2.Argument.globalKey;
				reduceOnS2.Result.state = StateInvalid;
				reduceOnS2.SendResult();
				Assertions.assertTrue(bFut.await(5000));
				Assertions.assertEquals(0, bAcq.getResultCode());
			}
		} finally {
			global.stop();
		}
	}

	@Test
	@Timeout(45)
	public void testGlobalReclaimRejectsStateInvalidUntilAllPendingComplete() throws Exception {
		var config = isolatedMemoryDbConfig("reclaim_reject_invalid");
		String dep = "reclaim_rej_inv_" + UUID.randomUUID();
		var seed = GlobalLeaseCoordinator.open(config, null, null, dep, 0, 1, "local", 30000, 35000, 4);
		long epoch1;
		long epoch2;
		try {
			epoch1 = seed.allocateEpochAndRegister(27721, 9201L);
			epoch2 = seed.allocateEpochAndRegister(27722, 9202L);
		} finally {
			seed.close();
		}
		var global = new GlobalCoordinatorServer();
		global.setShardMeta(dep, 0, 1, "local");
		global.setLeaseTimeouts(30000, 35000);
		global.setCacheCapacity(0);
		global.start(InetAddress.getLoopbackAddress(), 0, config);
		try (var client1 = new TestClient("ReclaimInv.1", portOf(global), true)) {
			var sharedKey = keyOf("reclaim-inv-key", 1);
			var conn1 = new Connector("127.0.0.1", portOf(global), false);
			client1.getConfig().addConnector(conn1);
			client1.start();
			var so1 = conn1.WaitReady();
			client1.socket = so1;
			var rl1 = new ReLogin();
			rl1.Argument.serverId = 27721;
			rl1.Argument.instanceId = 9201L;
			rl1.Argument.permissionEpoch = epoch1;
			Assertions.assertTrue(rl1.SendForWait(so1, 5000).await(5000));
			Assertions.assertEquals(0, rl1.getResultCode());

			var rc1 = new Reclaim();
			rc1.Argument.serverId = 27721;
			rc1.Argument.instanceId = 9201L;
			rc1.Argument.permissionEpoch = epoch1;
			rc1.Argument.globalTerm = rl1.Result.globalTerm;
			rc1.Argument.fillBatch(java.util.List.of(sharedKey), 0, 4096);
			Assertions.assertTrue(rc1.SendForWait(so1, 5000).await(5000));
			Assertions.assertEquals(0, rc1.getResultCode());

			// 此时 epoch2 仍处于 RECLAIM_PENDING（全局 coord.isReclaiming() == true），
			// 客户端 1 发起 Acquire(StateInvalid) 与 NormalClose 均必须返回 GlobalReclaiming，保留 sharedKey 以便后续冲突检测。
			var coord = java.util.Objects.requireNonNull(global.getLeaseCoordinatorOrNull());
			Assertions.assertTrue(coord.isReclaiming());
			var rel = client1.acquire(sharedKey, StateInvalid);
			Assertions.assertEquals(GlobalReclaiming, rel.getResultCode(),
					"Acquire(StateInvalid) must be rejected while global RECLAIM is still active");
			Assertions.assertEquals(GlobalReclaiming, client1.normalClose(),
					"NormalClose must be rejected while global RECLAIM is still active");
			Assertions.assertEquals(StateModify, global.getKeyStateForTest(holderOf(global, 27721), sharedKey));
			Assertions.assertTrue(epoch2 > 0);
		} finally {
			global.stop();
		}
	}

	@Test
	@Timeout(60)
	public void testEvictCommittingReleasedHolderRepublishesRetireSignal(@TempDir Path tempDir) throws Exception {
		var global = new GlobalCoordinatorServer();
		global.setCacheCapacity(64);
		global.setSpillRocksDbPath(tempDir.toString());
		global.start(InetAddress.getLoopbackAddress(), 0, isolatedMemoryDbConfig("evict_republish_retire"));
		try {
			int port = portOf(global);
			var store = (LruRocksGlobalStateStore)global.getGlobalStoreForTest();
			var retiredField = LruRocksGlobalStateStore.class.getDeclaredField("retiredSinceLastSweep");
			retiredField.setAccessible(true);
			var retiredSinceLastSweep = (java.util.concurrent.atomic.AtomicLong)retiredField.get(store);
			var commitBatchMethod = LruRocksGlobalStateStore.class.getDeclaredMethod("commitEvictBatch", ArrayList.class);
			commitBatchMethod.setAccessible(true);
			var evictOpClass = Class.forName("Zeze.Services.LruRocksGlobalStateStore$EvictOp");
			var evictOpCtor = evictOpClass.getDeclaredConstructor(GlobalCoordinatorServer.CacheState.class, byte[].class);
			evictOpCtor.setAccessible(true);

			try (var clientA = new TestClient("EvictRet.A", port, true)) {
				clientA.connectAndLogin(27731);
				var key = keyOf("evict-ret-key", 1);
				Assertions.assertEquals(0, clientA.acquire(key, StateModify).getResultCode());

				var cs = java.util.Objects.requireNonNull(store.getIfPresent(key));
				var bb = Zeze.Serialize.ByteBuffer.Allocate(32);
				Assertions.assertTrue(LruRocksGlobalStateStore.encodeState(cs, bb));
				byte[] payload = bb.CopyIf();

				// 模拟 evictStep 已在内存编码并置 IO_EVICTING 后，会话 A 关闭且并发清扫把 retiredSinceLastSweep 归零
				cs.ioState = GlobalCoordinatorServer.IO_EVICTING;
				Assertions.assertEquals(0, clientA.normalClose());
				retiredSinceLastSweep.set(0L);

				// 随后 commitEvictBatch 将已关闭会话 A 的旧快照落盘：必须补发退休信号，防止死键永不回收
				var ops = new ArrayList<>();
				ops.add(evictOpCtor.newInstance(cs, payload));
				commitBatchMethod.invoke(store, ops);

				Assertions.assertTrue(retiredSinceLastSweep.get() > 0L,
						"commitEvictBatch writing a logically released holder must republish retire signal");
				store.triggerSweepNowForTest();
				Assertions.assertNull(store.getRocksTableForTest().get(key.bytesUnsafe(), key.getOffset(), key.size()),
						"subsequent sweep must delete the dead key written during close");
			}
		} finally {
			global.stop();
		}
	}

	@Test
	public void testCanCoalesceLeaseRenewDoesNotSkipClearFastFail() {
		var probe = new Zeze.Transaction.GlobalAgentBase(null) {
			@Override
			public void keepAlive() {
			}

			void init(long sendBoot) {
				lock();
				try {
					initBoundLeaseLocked(1L, "dep", 30_000, 4, sendBoot);
				} finally {
					unlock();
				}
			}

			boolean canCoalesce(long sendBoot) {
				return canCoalesceLeaseRenew(sendBoot);
			}

			void renew(long sendBoot) {
				lock();
				try {
					renewLeaseLocked(sendBoot);
				} finally {
					unlock();
				}
			}

			void markSoftProtect() {
				softProtectTriggered.set(true);
			}
		};
		long t0 = Zeze.Util.BootClock.bootTimeNanos();
		probe.init(t0);
		Assertions.assertTrue(probe.canCoalesce(t0 + TimeUnit.MILLISECONDS.toNanos(20)),
				"healthy lease within coalesce window should coalesce");

		// 触发 fastFail 后，即便处于 250ms 合并窗内也必须返回 false，确保成功回包立即执行 clearFastFail()
		probe.setFastFail();
		Assertions.assertFalse(probe.canCoalesce(t0 + TimeUnit.MILLISECONDS.toNanos(30)),
				"canCoalesceLeaseRenew must NOT skip clearFastFail when lastErrorTime != 0");
		probe.renew(t0 + TimeUnit.MILLISECONDS.toNanos(30));
		Assertions.assertTrue(probe.canCoalesce(t0 + TimeUnit.MILLISECONDS.toNanos(40)),
				"after renew clears fastFail, coalesce should resume");

		probe.markSoftProtect();
		Assertions.assertFalse(probe.canCoalesce(t0 + TimeUnit.MILLISECONDS.toNanos(50)),
				"canCoalesceLeaseRenew must NOT skip softProtectTriggered reset");
	}
}
