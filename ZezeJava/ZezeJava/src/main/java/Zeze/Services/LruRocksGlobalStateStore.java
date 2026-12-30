package Zeze.Services;

import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.Function;
import java.util.function.LongFunction;
import Zeze.Net.Binary;
import Zeze.Serialize.ByteBuffer;
import Zeze.Util.BootClock;
import Zeze.Util.DaemonTimer;
import Zeze.Util.RocksDatabase;
import Zeze.Util.ThreadFactoryWithName;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.jspecify.annotations.Nullable;
import org.rocksdb.BlockBasedTableConfig;
import org.rocksdb.BloomFilter;
import org.rocksdb.ColumnFamilyOptions;
import org.rocksdb.CompressionType;
import org.rocksdb.DBOptions;
import org.rocksdb.LRUCache;
import org.rocksdb.ReadOptions;
import org.rocksdb.RocksDB;
import org.rocksdb.RocksDBException;

import static Zeze.Services.GlobalCacheManagerAsyncServer.CacheHolder;
import static Zeze.Services.GlobalCacheManagerAsyncServer.CacheState;
import static Zeze.Services.GlobalCacheManagerAsyncServer.IO_EVICTING;
import static Zeze.Services.GlobalCacheManagerAsyncServer.IO_LOADING;
import static Zeze.Services.GlobalCacheManagerAsyncServer.IO_READY;
import static Zeze.Services.GlobalCacheManagerAsyncServer.IO_REMOVED;
import static Zeze.Services.GlobalCacheManagerConst.StateInvalid;
import static Zeze.Services.GlobalCacheManagerConst.StateModify;
import static Zeze.Services.GlobalCacheManagerConst.StateRemoved;
import static Zeze.Services.GlobalCacheManagerConst.StateShare;

/**
 * 基于分片近似 LRU + {@link RocksDatabase} 的异步 GCM 本地溢写存储：
 * <ul>
 *     <li>热路径命中纯内存零 I/O，冷 miss 通过专用 {@code gcmStoreIoPool} 异步单飞加载；</li>
 *     <li>采用 Write-Back 批量 {@link RocksDatabase.Batch2}（关闭 WAL）异步驱逐冷条目，刷盘期间原位保留杜绝双 Modify 脑裂；</li>
 *     <li>仅作为本任期内存扩展（非跨重启真源），每次启动使用隔离临时目录，停服自动排空并清理；</li>
 *     <li>通过 {@code permissionEpoch} 映射实现 O(1) 逻辑释放与无竞态后台冷库死会话清扫。</li>
 * </ul>
 */
final class LruRocksGlobalStateStore implements GlobalStateStore {
	static {
		RocksDB.loadLibrary();
	}

	private static final Logger logger = LogManager.getLogger(LruRocksGlobalStateStore.class);
	private static final AtomicLong instanceSeq = new AtomicLong();
	private static final byte FLAG_SHARE = 0;
	private static final byte FLAG_MODIFY = 1;
	private static final long SWEEP_TIME_FALLBACK_NANOS = TimeUnit.SECONDS.toNanos(60);

	@FunctionalInterface
	interface SweepLatestReader {
		byte @Nullable [] readLatest(Binary key) throws RocksDBException;
	}

	private final StripedLruMap<Binary, CacheState> lru;
	private final Function<Binary, CacheState> stateFactory;
	private final LongFunction<@Nullable CacheHolder> epochLookup;
	private final int cacheCapacity;
	private final int evictBatchSize;
	private final int maxInFlightEvictBatches;
	private final Path instanceDir;
	private final RocksDatabase rocksDb;
	private final RocksDatabase.Table rocksTable;
	private final ReadOptions sweepReadOptions;
	private final ExecutorService storeIoPool;
	private final DaemonTimer maintenanceTimer;

	private volatile boolean hasSpilledToDb;
	private final AtomicBoolean closed = new AtomicBoolean();
	private final AtomicInteger inFlightEvictBatches = new AtomicInteger();
	private final AtomicBoolean evictScheduling = new AtomicBoolean();
	private final AtomicBoolean sweeping = new AtomicBoolean();
	private final AtomicInteger evictStripeCursor = new AtomicInteger();
	private final AtomicLong retiredSinceLastSweep = new AtomicLong();
	private final AtomicLong lastSweepOrRetireNanos = new AtomicLong();
	private final LongAdder coldLoadCount = new LongAdder();
	private final LongAdder evictedToDbCount = new LongAdder();
	private final LongAdder evictedNoIoCount = new LongAdder();
	private final LongAdder sweptDeadDbKeysCount = new LongAdder();

	// 仅用于对抗单测精确注入 flushSweepDeleteBatch 二次点查异常/复活时序
	volatile @Nullable SweepLatestReader sweepLatestReaderOverrideForTest;

	private record EvictOp(CacheState cs, byte @Nullable [] payload) {
	}

	LruRocksGlobalStateStore(
			GCMConfig config,
			int shardIndex,
			int port,
			Function<Binary, CacheState> stateFactory,
			LongFunction<@Nullable CacheHolder> epochLookup) throws RocksDBException, IOException {
		this.stateFactory = stateFactory;
		this.epochLookup = epochLookup;
		this.cacheCapacity = Math.max(1, config.cacheCapacity);
		this.evictBatchSize = Math.max(16, config.evictBatchSize);
		this.maxInFlightEvictBatches = Math.max(1, config.maxInFlightEvictBatches);
		int initialCap = Math.min(Math.max(config.initialCapacity, 64), Math.max(64, this.cacheCapacity));
		this.lru = new StripedLruMap<>(initialCap);

		Path rootDir = resolveRootDir(config.spillRocksDbPath);
		Files.createDirectories(rootDir);
		long pid = ProcessHandle.current().pid();
		String dirName = "gcm-s" + shardIndex + "-p" + port + "-" + pid + "-"
				+ instanceSeq.incrementAndGet() + "-" + UUID.randomUUID().toString().substring(0, 8);
		this.instanceDir = rootDir.resolve(dirName);
		Files.createDirectories(this.instanceDir);

		LRUCache blockCache = null;
		BloomFilter bloomFilter = null;
		DBOptions dbOptions = null;
		ColumnFamilyOptions cfOptions = null;
		RocksDatabase openedDb = null;
		ReadOptions readOpts = null;
		ExecutorService ioPool = null;
		DaemonTimer timer = null;
		boolean ownershipTransferredToDb = false;
		try {
			long blockCacheBytes = Math.max(8L, config.rocksDbBlockCacheMb) << 20;
			long writeBufferBytes = Math.max(8L, config.rocksDbWriteBufferMb) << 20;
			blockCache = new LRUCache(blockCacheBytes);
			bloomFilter = new BloomFilter(10, false);
			var tableConfig = new BlockBasedTableConfig()
					.setBlockCache(blockCache)
					.setFilterPolicy(bloomFilter)
					.setCacheIndexAndFilterBlocks(true)
					.setPinL0FilterAndIndexBlocksInCache(true);
			dbOptions = new DBOptions()
					.setCreateIfMissing(true)
					.setDbWriteBufferSize(writeBufferBytes)
					.setKeepLogFileNum(2)
					.setMaxBackgroundJobs(Math.min(4, Math.max(2, Runtime.getRuntime().availableProcessors() / 2)));
			cfOptions = new ColumnFamilyOptions()
					.setTableFormatConfig(tableConfig)
					.setCompressionType(CompressionType.LZ4_COMPRESSION);

			ownershipTransferredToDb = true;
			openedDb = new RocksDatabase(
					this.instanceDir.toString(),
					RocksDatabase.DbType.eRocksDb,
					dbOptions,
					cfOptions,
					true,
					bloomFilter,
					blockCache);
			var defaultTable = openedDb.getOrAddTable("default");
			readOpts = new ReadOptions().setFillCache(false);

			int ioThreads = config.storeIoThreads > 0
					? config.storeIoThreads
					: Math.min(8, Math.max(2, Runtime.getRuntime().availableProcessors() / 2));
			ioPool = Executors.newFixedThreadPool(ioThreads,
					new ThreadFactoryWithName("GcmStoreIo-s" + shardIndex));
			timer = new DaemonTimer("GcmLruRocksMaintenance-s" + shardIndex, 100, this::maintenanceTick);
			timer.start();

			this.rocksDb = openedDb;
			this.rocksTable = defaultTable;
			this.sweepReadOptions = readOpts;
			this.storeIoPool = ioPool;
			this.maintenanceTimer = timer;
			logger.info("LruRocksGlobalStateStore opened: dir={}, capacity={}, ioThreads={}, blockCacheMb={}, writeBufferMb={}",
					this.instanceDir, this.cacheCapacity, ioThreads, config.rocksDbBlockCacheMb, config.rocksDbWriteBufferMb);
		} catch (Throwable ex) {
			if (timer != null) {
				try {
					timer.stop();
				} catch (Throwable sup) {
					ex.addSuppressed(sup);
				}
			}
			if (ioPool != null) {
				try {
					ioPool.shutdownNow();
				} catch (Throwable sup) {
					ex.addSuppressed(sup);
				}
			}
			if (openedDb != null) {
				try {
					openedDb.close();
				} catch (Throwable sup) {
					ex.addSuppressed(sup);
				}
			} else if (!ownershipTransferredToDb) {
				// RocksDatabase 构造失败时会自行关闭已移交的 options；仅在移交前失败时手动逆序释放。
				closeQuietly(cfOptions, ex);
				closeQuietly(dbOptions, ex);
				closeQuietly(bloomFilter, ex);
				closeQuietly(blockCache, ex);
			}
			closeQuietly(readOpts, ex);
			deleteDirectoryQuietly(this.instanceDir);
			throw ex;
		}
	}

	private static void closeQuietly(@Nullable AutoCloseable resource, Throwable primary) {
		if (resource == null)
			return;
		try {
			resource.close();
		} catch (Throwable sup) {
			primary.addSuppressed(sup);
		}
	}

	private static Path resolveRootDir(String configuredPath) {
		if (configuredPath != null && !configuredPath.isBlank())
			return Path.of(configuredPath).toAbsolutePath().normalize();
		return Path.of(System.getProperty("java.io.tmpdir"), "zeze-gcm-spill").toAbsolutePath().normalize();
	}

	Path getInstanceDir() {
		return instanceDir;
	}

	RocksDatabase.Table getRocksTableForTest() {
		return rocksTable;
	}

	private boolean isClosed() {
		return closed.get();
	}

	@Override
	public CacheState getOrCreate(Binary key) {
		var cs = lru.getOrCreate(key, k -> {
			var created = stateFactory.apply(k);
			// 若尚未向 RocksDB 落过盘，冷 miss 无需查盘直接 IO_READY；已落盘则置 IO_LOADING 等待异步单飞加载。
			created.ioState = hasSpilledToDb ? IO_LOADING : IO_READY;
			created.lastAccessTick = lru.currentTick();
			return created;
		});
		cs.lastAccessTick = lru.currentTick();
		if (lru.size() > cacheCapacity)
			notifyPossibleOverflow();
		return cs;
	}

	@Override
	public @Nullable CacheState getIfPresent(Binary key) {
		return lru.get(key);
	}

	@Override
	public boolean remove(Binary key, CacheState expected) {
		return lru.remove(key, expected);
	}

	@Override
	public boolean isSpillEnabled() {
		return true;
	}

	@Override
	public boolean hasSpilledToDb() {
		return hasSpilledToDb;
	}

	@Override
	public int memorySize() {
		return lru.size();
	}

	@Override
	public long getColdLoadCount() {
		return coldLoadCount.sum();
	}

	@Override
	public long getEvictedToDbCount() {
		return evictedToDbCount.sum();
	}

	@Override
	public long getEvictedNoIoCount() {
		return evictedNoIoCount.sum();
	}

	@Override
	public long getSweptDeadDbKeysCount() {
		return sweptDeadDbKeysCount.sum();
	}

	@Override
	public void loadAsync(CacheState cs) {
		if (isClosed()) {
			completeLoadFailure(cs, new IllegalStateException("LruRocksGlobalStateStore is closed"));
			return;
		}
		try {
			storeIoPool.execute(() -> doLoad(cs));
		} catch (Throwable submitEx) {
			completeLoadFailure(cs, submitEx);
		}
	}

	/** 仅测试用：注入一次自定义读盘行为，用于确定性复现 doLoad 瞬态失败与热键重试。 */
	volatile java.util.function.@Nullable Function<Binary, byte @Nullable []> loadReaderOverrideForTest;

	private void doLoad(CacheState cs) {
		if (isClosed()) {
			completeLoadFailure(cs, new IllegalStateException("LruRocksGlobalStateStore is closed"));
			return;
		}
		byte @Nullable [] raw;
		try {
			var k = cs.globalKey;
			var reader = loadReaderOverrideForTest;
			raw = reader != null ? reader.apply(k) : rocksTable.get(k.bytesUnsafe(), k.getOffset(), k.size());
			coldLoadCount.increment();
		} catch (Throwable ex) {
			logger.error("LruRocksGlobalStateStore load failed for key={}", cs.globalKey, ex);
			completeLoadFailure(cs, ex);
			return;
		}
		cs.lock.enter(() -> {
			if (cs.ioState != IO_LOADING)
				return;
			try {
				if (raw != null) {
					boolean pruned = decodeInto(cs, raw, epochLookup);
					cs.persistedInDb = true;
					cs.dirty = pruned;
				} else {
					cs.persistedInDb = false;
					cs.dirty = false;
				}
				cs.loadError = null;
			} catch (Throwable decodeEx) {
				logger.error("LruRocksGlobalStateStore decode failed for key={}", cs.globalKey, decodeEx);
				// 立即从 LRU 摘除中毒条目，避免热点并发重试下 hasWaiters() 恒为 true 造成永久活锁
				lru.remove(cs.globalKey, cs);
				cs.clearModify();
				cs.share.clear();
				cs.persistedInDb = false;
				cs.dirty = false;
				cs.loadError = decodeEx;
			} finally {
				cs.ioState = IO_READY;
				cs.lastAccessTick = lru.currentTick();
				cs.lock.notifyAllWait();
			}
		});
	}

	private void completeLoadFailure(CacheState cs, Throwable error) {
		cs.lock.enter(() -> {
			if (cs.ioState != IO_LOADING)
				return;
			// 立即从 LRU 摘除中毒条目，使已排队等待者收到一次失败后，新到达请求立即新建条目重新读盘
			lru.remove(cs.globalKey, cs);
			cs.loadError = error;
			cs.ioState = IO_READY;
			cs.lock.notifyAllWait();
		});
	}

	@Override
	public void notifyPossibleOverflow() {
		if (isClosed() || lru.size() <= cacheCapacity || inFlightEvictBatches.get() >= maxInFlightEvictBatches)
			return;
		if (!evictScheduling.compareAndSet(false, true))
			return;
		try {
			storeIoPool.execute(() -> {
				try {
					evictStep();
				} finally {
					evictScheduling.set(false);
				}
			});
		} catch (Throwable ignored) {
			evictScheduling.set(false);
		}
	}

	@Override
	public void onSessionRetired() {
		if (retiredSinceLastSweep.getAndIncrement() == 0L)
			lastSweepOrRetireNanos.set(BootClock.bootTimeNanos());
	}

	private void maintenanceTick() {
		if (isClosed())
			return;
		lru.advanceTick();
		if (lru.size() > cacheCapacity)
			notifyPossibleOverflow();
		if (hasSpilledToDb) {
			long retired = retiredSinceLastSweep.get();
			boolean byCount = retired >= 16L;
			boolean byTime = retired > 0L
					&& BootClock.bootTimeNanos() - lastSweepOrRetireNanos.get() >= SWEEP_TIME_FALLBACK_NANOS;
			if (byCount || byTime)
				triggerSweepAsync();
		}
	}

	private void evictStep() {
		if (isClosed())
			return;
		int maxRounds = 4;
		for (int round = 0; round < maxRounds && !isClosed(); round++) {
			int excess = lru.size() - cacheCapacity;
			if (excess <= 0 || inFlightEvictBatches.get() >= maxInFlightEvictBatches)
				return;
			int target = Math.min(evictBatchSize, Math.max(excess, Math.min(evictBatchSize, 64)));
			int scanLimit = Math.max(target * 4, 256);
			var candidates = new ArrayList<CacheState>(target);
			int start = evictStripeCursor.get();
			// 无锁预过滤掉正在 I/O 或正在 Reduce 的条目，防止不可驱逐的旧条目霸占冷堆造成饿死。
			int next = lru.collectColdestCandidates(
					start, target, scanLimit,
					cs -> cs.ioState == IO_READY && cs.acquireStatePending == StateInvalid,
					cs -> cs.lastAccessTick,
					candidates);
			evictStripeCursor.set(next);
			if (candidates.isEmpty())
				return;

			var ops = new ArrayList<EvictOp>(candidates.size());
			var noIoEvicted = new int[1];
			var encodeBuf = ByteBuffer.Allocate(64);
			for (var cs : candidates) {
				if (isClosed())
					break;
				cs.lock.tryEnter(() -> {
					if (cs.ioState != IO_READY || cs.acquireStatePending != StateInvalid || cs.lock.hasWaiters())
						return;
					if (cs.loadError != null) {
						cs.ioState = IO_REMOVED;
						cs.acquireStatePending = StateRemoved;
						lru.remove(cs.globalKey, cs);
						evictedNoIoCount.increment();
						noIoEvicted[0]++;
						return;
					}
					if (GlobalCacheManagerAsyncServer.pruneReleasedHolders(cs) && cs.persistedInDb)
						cs.dirty = true;
					boolean empty = cs.modify == null && cs.share.isEmpty();
					if (empty && !cs.persistedInDb) {
						cs.ioState = IO_REMOVED;
						cs.acquireStatePending = StateRemoved;
						lru.remove(cs.globalKey, cs);
						evictedNoIoCount.increment();
						noIoEvicted[0]++;
						return;
					}
					if (!empty && !cs.dirty && cs.persistedInDb) {
						cs.ioState = IO_REMOVED;
						cs.acquireStatePending = StateRemoved;
						lru.remove(cs.globalKey, cs);
						evictedNoIoCount.increment();
						noIoEvicted[0]++;
						return;
					}
					byte @Nullable [] payload = null;
					if (!empty) {
						encodeBuf.Reset();
						if (encodeState(cs, encodeBuf))
							payload = encodeBuf.CopyIf();
					}
					// 先分配并入列再置 IO_EVICTING，避免 OOM 导致条目永久卡在 IO_EVICTING。
					var evictOp = new EvictOp(cs, payload);
					ops.add(evictOp);
					cs.ioState = IO_EVICTING;
				});
			}

			if (!ops.isEmpty())
				submitEvictBatch(ops);
			else if (noIoEvicted[0] == 0)
				return;
		}
	}

	private void submitEvictBatch(ArrayList<EvictOp> ops) {
		inFlightEvictBatches.incrementAndGet();
		try {
			storeIoPool.execute(() -> commitEvictBatch(ops));
		} catch (Throwable submitEx) {
			inFlightEvictBatches.decrementAndGet();
			logger.warn("submitEvictBatch rejected, rollback {} ops to IO_READY", ops.size(), submitEx);
			completeEvictBatch(ops, false);
		}
	}

	private void commitEvictBatch(ArrayList<EvictOp> ops) {
		boolean ok = false;
		try {
			if (!isClosed()) {
				var batch = rocksDb.newBatch2(Math.max(4096, ops.size() * 48));
				boolean hasPut = false;
				for (var op : ops) {
					var k = op.cs.globalKey;
					if (op.payload == null) {
						rocksTable.delete(batch, k.bytesUnsafe(), k.getOffset(), k.size());
					} else {
						rocksTable.put(batch, k.bytesUnsafe(), k.getOffset(), k.size(), op.payload, 0, op.payload.length);
						hasPut = true;
					}
				}
				batch.commit(RocksDatabase.getNoWalWriteOptions());
				if (hasPut) {
					hasSpilledToDb = true;
					// 若批次落盘期间有持有者已逻辑释放（且并发清扫可能已先扫旧快照并清零退休计数），
					// 补发一次退休信号，防止刚落盘的死记录滞留至下次无关会话退休。
					for (var op : ops) {
						if (op.payload != null && isAllHoldersReleased(op.payload, epochLookup)) {
							onSessionRetired();
							break;
						}
					}
				}
				evictedToDbCount.add(ops.size());
				ok = true;
			}
		} catch (Throwable ex) {
			logger.error("LruRocksGlobalStateStore commitEvictBatch failed, ops={}", ops.size(), ex);
		} finally {
			try {
				completeEvictBatch(ops, ok);
			} finally {
				inFlightEvictBatches.decrementAndGet();
			}
		}
	}

	private void completeEvictBatch(ArrayList<EvictOp> ops, boolean success) {
		for (var op : ops) {
			var cs = op.cs;
			cs.lock.enter(() -> {
				if (cs.ioState != IO_EVICTING)
					return;
				if (success) {
					cs.persistedInDb = op.payload != null;
					cs.dirty = false;
					if (!cs.lock.hasWaiters() && cs.acquireStatePending == StateInvalid) {
						cs.ioState = IO_REMOVED;
						cs.acquireStatePending = StateRemoved;
						lru.remove(cs.globalKey, cs);
						cs.lock.notifyAllWait();
					} else {
						// 刷盘期间已有新请求排队等待，直接留在内存并唤醒继续处理。
						cs.ioState = IO_READY;
						cs.lastAccessTick = lru.currentTick();
						cs.lock.notifyAllWait();
					}
				} else {
					// 普通 Write-Back 驱逐写盘失败宁可暂超容也不丢内存锁态，保留原 dirty/persistedInDb。
					cs.ioState = IO_READY;
					cs.lock.notifyAllWait();
				}
			});
		}
	}

	/**
	 * 终止并摘除未完成删除的 Sweep 空占位：
	 * Sweep 占位从未承载有效内存锁态，绝不可回退为 IO_READY（否则会覆盖已复活键造成双 Modify 脑裂），
	 * 必须一律置 IO_REMOVED 并移出 LRU，迫使并发等待请求重试 getOrCreate 走正常 IO_LOADING 从盘加载真值。
	 */
	private void abortSweepPlaceholders(ArrayList<EvictOp> ops) {
		for (var op : ops) {
			var cs = op.cs;
			cs.lock.enter(() -> {
				if (cs.ioState != IO_EVICTING)
					return;
				cs.ioState = IO_REMOVED;
				cs.acquireStatePending = StateRemoved;
				lru.remove(cs.globalKey, cs);
				cs.lock.notifyAllWait();
			});
		}
	}

	private void triggerSweepAsync() {
		if (isClosed() || !hasSpilledToDb || !sweeping.compareAndSet(false, true))
			return;
		try {
			storeIoPool.execute(() -> {
				try {
					sweepDeadDbKeys();
				} finally {
					sweeping.set(false);
				}
			});
		} catch (Throwable ignored) {
			sweeping.set(false);
		}
	}

	/**
	 * 无竞态清扫 RocksDB 中全部持有者已逻辑释放（CLOSED/REVOKED）的死条目：
	 * 仅对当前未驻留内存的 key 原子插入 IO_EVICTING 占位并二次点查复核后再批量 delete，
	 * 彻底杜绝 Delete-vs-Load 与快照后并发复活的 Delete-vs-Evict 竞态。
	 */
	private void sweepDeadDbKeys() {
		if (isClosed() || !hasSpilledToDb)
			return;
		long retiredBefore = retiredSinceLastSweep.get();
		boolean completedAll = true;
		var deadOps = new ArrayList<EvictOp>(128);
		try (var it = rocksTable.iterator(sweepReadOptions)) {
			for (it.seekToFirst(); !isClosed() && RocksDatabase.isValidOrThrow(it); it.next()) {
				byte[] rawVal = it.value();
				try {
					if (!isAllHoldersReleased(rawVal, epochLookup))
						continue;
				} catch (IllegalStateException ex) {
					logger.error("Invalid spill record during sweep for key={}", new Binary(it.key()), ex);
					continue;
				}
				var key = new Binary(it.key());
				if (lru.get(key) != null)
					continue;
				var placeholder = stateFactory.apply(key);
				placeholder.ioState = IO_EVICTING;
				placeholder.persistedInDb = true;
				placeholder.dirty = true;
				placeholder.lastAccessTick = lru.currentTick();
				var sweepOp = new EvictOp(placeholder, null);
				deadOps.ensureCapacity(deadOps.size() + 1);
				if (!lru.putIfAbsent(key, placeholder))
					continue;
				deadOps.add(sweepOp);
				if (deadOps.size() >= 128) {
					if (!flushSweepDeleteBatch(deadOps))
						completedAll = false;
					deadOps.clear();
				}
			}
			if (isClosed())
				completedAll = false;
		} catch (Throwable ex) {
			completedAll = false;
			if (!isClosed())
				logger.warn("LruRocksGlobalStateStore sweepDeadDbKeys failed", ex);
		}
		if (!deadOps.isEmpty() && !flushSweepDeleteBatch(deadOps))
			completedAll = false;
		if (completedAll && !isClosed()) {
			long remain = retiredSinceLastSweep.addAndGet(-retiredBefore);
			if (remain < 0L)
				retiredSinceLastSweep.set(0L);
			lastSweepOrRetireNanos.set(BootClock.bootTimeNanos());
		}
	}

	private byte @Nullable [] readLatestForSweep(Binary key) throws RocksDBException {
		var override = sweepLatestReaderOverrideForTest;
		if (override != null)
			return override.readLatest(key);
		return rocksTable.get(key.bytesUnsafe(), key.getOffset(), key.size());
	}

	private boolean flushSweepDeleteBatch(ArrayList<EvictOp> deadOps) {
		var opsCopy = new ArrayList<>(deadOps);
		var toDelete = new ArrayList<EvictOp>(opsCopy.size());
		var alreadyGone = new ArrayList<EvictOp>();
		var revived = new ArrayList<EvictOp>();
		Set<CacheState> handled = Collections.newSetFromMap(new IdentityHashMap<>(opsCopy.size() * 2));
		boolean commitOk = false;
		try {
			if (!isClosed()) {
				var batch = rocksDb.newBatch2(Math.max(1024, opsCopy.size() * 32));
				for (var op : opsCopy) {
					var k = op.cs.globalKey;
					// 占位已阻断并发加载/驱逐，复查当前最新盘值，彻底消除快照后并发新写+驱逐的 Delete-vs-Evict 竞态。
					byte[] latest = readLatestForSweep(k);
					if (latest == null) {
						alreadyGone.add(op);
						handled.add(op.cs);
					} else if (canDeleteLatest(k, latest)) {
						rocksTable.delete(batch, k.bytesUnsafe(), k.getOffset(), k.size());
						toDelete.add(op);
						handled.add(op.cs);
					} else {
						revived.add(new EvictOp(op.cs, latest));
						handled.add(op.cs);
					}
				}
				if (!toDelete.isEmpty()) {
					batch.commit(RocksDatabase.getNoWalWriteOptions());
					sweptDeadDbKeysCount.add(toDelete.size());
				}
				commitOk = true;
			}
		} catch (Throwable ex) {
			if (!isClosed())
				logger.warn("LruRocksGlobalStateStore flushSweepDeleteBatch failed", ex);
		} finally {
			// 1. 盘上已不存在的条目：安全按 delete 成功收口（无等待者即摘除，有等待者以干净空态唤醒）
			if (!alreadyGone.isEmpty())
				completeEvictBatch(alreadyGone, true);

			// 2. 已提交删除的条目：仅 commitOk==true 时按成功收口；失败则一律摘除占位，绝不回退为 IO_READY！
			if (!toDelete.isEmpty()) {
				if (commitOk)
					completeEvictBatch(toDelete, true);
				else
					abortSweepPlaceholders(toDelete);
			}

			// 3. 检出复活的条目：解码最新盘值恢复（关停或解码异常则直接摘除占位）
			for (var op : revived) {
				var cs = op.cs;
				byte[] latest = op.payload;
				cs.lock.enter(() -> {
					if (cs.ioState != IO_EVICTING)
						return;
					if (isClosed() || latest == null) {
						cs.ioState = IO_REMOVED;
						cs.acquireStatePending = StateRemoved;
						lru.remove(cs.globalKey, cs);
						cs.lock.notifyAllWait();
						return;
					}
					try {
						boolean pruned = decodeInto(cs, latest, epochLookup);
						cs.persistedInDb = true;
						cs.dirty = pruned;
						if (!cs.lock.hasWaiters() && cs.acquireStatePending == StateInvalid && !cs.dirty) {
							cs.ioState = IO_REMOVED;
							cs.acquireStatePending = StateRemoved;
							lru.remove(cs.globalKey, cs);
							cs.lock.notifyAllWait();
						} else {
							cs.ioState = IO_READY;
							cs.lastAccessTick = lru.currentTick();
							cs.lock.notifyAllWait();
						}
					} catch (Throwable decodeEx) {
						logger.error("LruRocksGlobalStateStore sweep revived decode failed for key={}", cs.globalKey, decodeEx);
						cs.clearModify();
						cs.share.clear();
						cs.ioState = IO_REMOVED;
						cs.acquireStatePending = StateRemoved;
						lru.remove(cs.globalKey, cs);
						cs.lock.notifyAllWait();
					}
				});
			}

			// 4. 循环中途异常或 closed==true 未被检查到的所有剩余占位：一律强制摘除唤醒，杜绝永久 IO_EVICTING 挂死与空占位脑裂！
			ArrayList<EvictOp> unhandled = null;
			for (var op : opsCopy) {
				if (!handled.contains(op.cs)) {
					if (unhandled == null)
						unhandled = new ArrayList<>();
					unhandled.add(op);
				}
			}
			if (unhandled != null)
				abortSweepPlaceholders(unhandled);
		}
		return commitOk;
	}

	@Override
	public void triggerEvictNowForTest() {
		if (isClosed())
			return;
		lru.advanceTick();
		evictStep();
		awaitInFlightEvicts();
	}

	@Override
	public void triggerSweepNowForTest() {
		if (isClosed() || !hasSpilledToDb)
			return;
		awaitInFlightEvicts();
		try {
			storeIoPool.submit(this::sweepDeadDbKeys).get(10, TimeUnit.SECONDS);
		} catch (Exception e) {
			throw new RuntimeException(e);
		}
	}

	private void awaitInFlightEvicts() {
		long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
		while (inFlightEvictBatches.get() > 0 && System.nanoTime() < deadline) {
			try {
				Thread.sleep(5);
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
				return;
			}
		}
	}

	@Override
	public int inspectKeyStateForTest(CacheHolder holder, Binary key) {
		if (holder.isLogicallyReleased())
			return StateInvalid;
		var cs = lru.get(key);
		if (cs != null) {
			var observed = new CompletableFuture<Integer>();
			cs.lock.enter(() -> {
				// 保持测试观测严格只读无副作用；处于加载/驱逐/已摘除态时回退查 RocksDB。
				if (cs.ioState != IO_READY) {
					observed.complete(-1);
					return;
				}
				observed.complete(cs.getSenderCacheState(holder));
			});
			int res = observed.join();
			if (res >= 0)
				return res;
		}
		if (!hasSpilledToDb || isClosed())
			return StateInvalid;
		try {
			byte[] raw = rocksTable.get(key.bytesUnsafe(), key.getOffset(), key.size());
			if (raw == null)
				return StateInvalid;
			return inspectEncodedState(raw, holder.permissionEpoch, epochLookup);
		} catch (RocksDBException e) {
			throw new RuntimeException(e);
		}
	}

	static boolean encodeState(CacheState cs, ByteBuffer bb) {
		var mod = cs.modify;
		if (mod != null && !mod.isLogicallyReleased()) {
			bb.WriteByte(FLAG_MODIFY);
			bb.WriteLong8(mod.permissionEpoch);
			bb.WriteLong8(cs.modifyGrantSeq);
			return true;
		}
		if (!cs.share.isEmpty()) {
			// 单遍快照活跃 (epoch, grantSeq)，彻底杜绝并发 NormalClose/Revoke 在两遍扫描间修改 volatile leaseState 导致写入截断损坏记录
			int cap = cs.share.size();
			long[] liveEpochs = new long[cap];
			long[] liveSeqs = new long[cap];
			int validCount = 0;
			for (var entry : cs.share.entrySet()) {
				var h = entry.getKey();
				if (!h.isLogicallyReleased()) {
					if (validCount == liveEpochs.length) {
						liveEpochs = Arrays.copyOf(liveEpochs, liveEpochs.length * 2);
						liveSeqs = Arrays.copyOf(liveSeqs, liveSeqs.length * 2);
					}
					liveEpochs[validCount] = h.permissionEpoch;
					liveSeqs[validCount] = entry.getValue() != null ? entry.getValue() : 0L;
					validCount++;
				}
			}
			if (validCount == 0)
				return false;
			bb.WriteByte(FLAG_SHARE);
			bb.WriteUInt(validCount);
			for (int i = 0; i < validCount; i++) {
				bb.WriteLong8(liveEpochs[i]);
				bb.WriteLong8(liveSeqs[i]);
			}
			return true;
		}
		return false;
	}

	// 先校验整条记录，再查询会话。清扫不能因首个活跃持有者而跳过尾部校验。
	private static ByteBuffer checkedRecord(byte[] raw) {
		var bb = ByteBuffer.Wrap(raw);
		byte flag = bb.ReadByte();
		int count;
		if (flag == FLAG_MODIFY)
			count = 1;
		else if (flag == FLAG_SHARE) {
			count = bb.ReadUIntPositive();
			if (count == 0 || bb.ReadIndex != 1 + ByteBuffer.WriteUIntSize(count))
				throw new IllegalStateException("invalid spill share count: " + count);
		} else
			throw new IllegalStateException("unknown spill flag: " + flag);
		if (bb.size() != (long)count * (2L * Long.BYTES))
			throw new IllegalStateException("spill holder count " + count + " mismatches payload bytes " + bb.size());
		int start = bb.ReadIndex;
		while (!bb.isEmpty()) {
			if (bb.ReadLong8() <= 0)
				throw new IllegalStateException("non-positive spill epoch");
			if (bb.ReadLong8() < 0)
				throw new IllegalStateException("negative spill grantSeq");
		}
		bb.ReadIndex = start;
		return bb;
	}

	static boolean decodeInto(CacheState cs, byte[] raw, LongFunction<@Nullable CacheHolder> epochLookup) {
		var bb = checkedRecord(raw);
		boolean pruned = false;
		while (!bb.isEmpty()) {
			long ep = bb.ReadLong8();
			long grantSeq = bb.ReadLong8();
			var h = epochLookup.apply(ep);
			if (h == null || h.isLogicallyReleased())
				pruned = true;
			else if (raw[0] == FLAG_MODIFY)
				cs.setModify(h, grantSeq);
			else
				cs.putShare(h, grantSeq);
		}
		return pruned;
	}

	static boolean isAllHoldersReleased(byte[] raw, LongFunction<@Nullable CacheHolder> epochLookup) {
		var bb = checkedRecord(raw);
		while (!bb.isEmpty()) {
			long ep = bb.ReadLong8();
			bb.ReadLong8();
			var h = epochLookup.apply(ep);
			if (h != null && !h.isLogicallyReleased())
				return false;
		}
		return true;
	}

	private boolean canDeleteLatest(Binary key, byte[] latest) {
		try {
			return isAllHoldersReleased(latest, epochLookup);
		} catch (IllegalStateException ex) {
			throw new IllegalStateException("Invalid spill record during sweep recheck for key=" + key, ex);
		}
	}

	private static int inspectEncodedState(byte[] raw, long targetEpoch, LongFunction<@Nullable CacheHolder> epochLookup) {
		var bb = checkedRecord(raw);
		while (!bb.isEmpty()) {
			long ep = bb.ReadLong8();
			bb.ReadLong8();
			if (ep == targetEpoch) {
				var h = epochLookup.apply(targetEpoch);
				if (h != null && !h.isLogicallyReleased())
					return raw[0] == FLAG_MODIFY ? StateModify : StateShare;
				break;
			}
		}
		return StateInvalid;
	}

	@Override
	public void close() {
		if (!closed.compareAndSet(false, true))
			return;
		maintenanceTimer.stop();
		storeIoPool.shutdown();
		// 先清除并保存调用线程中断标志，延迟至 rocksDb.close() 与 sweepReadOptions.close() 完成后再恢复，
		// 防止 RocksDatabase.close() 的排空循环在 Thread.sleep(1) 立即被中断跳出引发原生 C++ UAF/SIGSEGV。
		boolean interrupted = Thread.interrupted();
		List<Runnable> dropped = Collections.emptyList();
		try {
			long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
			boolean terminated = false;
			while (!terminated) {
				long remainNanos = deadline - System.nanoTime();
				if (remainNanos <= 0L)
					break;
				try {
					terminated = storeIoPool.awaitTermination(remainNanos, TimeUnit.NANOSECONDS);
				} catch (InterruptedException e) {
					interrupted = true;
				}
			}
			if (!terminated) {
				logger.warn("LruRocksGlobalStateStore storeIoPool shutdown timeout, forcing shutdownNow");
				dropped = storeIoPool.shutdownNow();
				long forceDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
				while (true) {
					long remainNanos = forceDeadline - System.nanoTime();
					if (remainNanos <= 0L)
						break;
					try {
						if (storeIoPool.awaitTermination(remainNanos, TimeUnit.NANOSECONDS))
							break;
					} catch (InterruptedException e) {
						interrupted = true;
					}
				}
			}
			// 必须先 close rocksDb（内部排空所有 openIterators），再关闭 sweepReadOptions，防排空超时/中断下 native UAF。
			try {
				rocksDb.close();
			} finally {
				try {
					sweepReadOptions.close();
				} catch (Throwable e) {
					logger.warn("close sweepReadOptions failed", e);
				}
				deleteDirectoryQuietly(instanceDir);
			}
			// 执行被 shutdownNow() 丢弃的排队任务：此时 closed==true 不会访问 RocksDB，仅走失败收口唤醒 IO_LOADING/IO_EVICTING 等待者。
			for (var task : dropped) {
				try {
					task.run();
				} catch (Throwable e) {
					logger.warn("LruRocksGlobalStateStore drain dropped task failed", e);
				}
			}
		} finally {
			if (interrupted)
				Thread.currentThread().interrupt();
		}
	}

	private static void deleteDirectoryQuietly(Path dir) {
		if (!Files.exists(dir))
			return;
		try {
			Files.walkFileTree(dir, new SimpleFileVisitor<>() {
				@Override
				public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
					Files.deleteIfExists(file);
					return FileVisitResult.CONTINUE;
				}

				@Override
				public FileVisitResult postVisitDirectory(Path d, @Nullable IOException exc) throws IOException {
					Files.deleteIfExists(d);
					return FileVisitResult.CONTINUE;
				}
			});
		} catch (Throwable e) {
			logger.warn("cleanup temporary GCM RocksDB spill directory failed: {}", dir, e);
		}
	}
}
