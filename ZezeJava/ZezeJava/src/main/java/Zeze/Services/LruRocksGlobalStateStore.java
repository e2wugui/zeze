package Zeze.Services;

import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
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
	private volatile boolean closed;
	private final AtomicInteger inFlightEvictBatches = new AtomicInteger();
	private final AtomicBoolean evictScheduling = new AtomicBoolean();
	private final AtomicBoolean sweeping = new AtomicBoolean();
	private final AtomicInteger evictStripeCursor = new AtomicInteger();
	private final AtomicLong retiredSinceLastSweep = new AtomicLong();
	private final LongAdder coldLoadCount = new LongAdder();
	private final LongAdder evictedToDbCount = new LongAdder();
	private final LongAdder evictedNoIoCount = new LongAdder();
	private final LongAdder sweptDeadDbKeysCount = new LongAdder();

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

		long blockCacheBytes = Math.max(8L, config.rocksDbBlockCacheMb) << 20;
		long writeBufferBytes = Math.max(8L, config.rocksDbWriteBufferMb) << 20;
		var blockCache = new LRUCache(blockCacheBytes);
		var bloomFilter = new BloomFilter(10, false);
		var tableConfig = new BlockBasedTableConfig()
				.setBlockCache(blockCache)
				.setFilterPolicy(bloomFilter)
				.setCacheIndexAndFilterBlocks(true)
				.setPinL0FilterAndIndexBlocksInCache(true);
		var dbOptions = new DBOptions()
				.setCreateIfMissing(true)
				.setDbWriteBufferSize(writeBufferBytes)
				.setKeepLogFileNum(2)
				.setMaxBackgroundJobs(Math.min(4, Math.max(2, Runtime.getRuntime().availableProcessors() / 2)));
		var cfOptions = new ColumnFamilyOptions()
				.setTableFormatConfig(tableConfig)
				.setCompressionType(CompressionType.LZ4_COMPRESSION);

		RocksDatabase openedDb;
		try {
			openedDb = new RocksDatabase(
					this.instanceDir.toString(),
					RocksDatabase.DbType.eRocksDb,
					dbOptions,
					cfOptions,
					true,
					bloomFilter,
					blockCache);
		} catch (Throwable ex) {
			deleteDirectoryQuietly(this.instanceDir);
			throw ex;
		}
		this.rocksDb = openedDb;
		this.rocksTable = openedDb.getOrAddTable("default");
		this.sweepReadOptions = new ReadOptions().setFillCache(false);

		int ioThreads = config.storeIoThreads > 0
				? config.storeIoThreads
				: Math.min(8, Math.max(2, Runtime.getRuntime().availableProcessors() / 2));
		this.storeIoPool = Executors.newFixedThreadPool(ioThreads,
				new ThreadFactoryWithName("GcmStoreIo-s" + shardIndex));
		this.maintenanceTimer = new DaemonTimer("GcmLruRocksMaintenance-s" + shardIndex, 100, this::maintenanceTick);
		this.maintenanceTimer.start();
		logger.info("LruRocksGlobalStateStore opened: dir={}, capacity={}, ioThreads={}, blockCacheMb={}, writeBufferMb={}",
				this.instanceDir, this.cacheCapacity, ioThreads, config.rocksDbBlockCacheMb, config.rocksDbWriteBufferMb);
	}

	private static Path resolveRootDir(String configuredPath) {
		if (configuredPath != null && !configuredPath.isBlank())
			return Path.of(configuredPath).toAbsolutePath().normalize();
		return Path.of(System.getProperty("java.io.tmpdir"), "zeze-gcm-spill").toAbsolutePath().normalize();
	}

	Path getInstanceDir() {
		return instanceDir;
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
		if (closed) {
			completeLoadFailure(cs, new IllegalStateException("LruRocksGlobalStateStore is closed"));
			return;
		}
		try {
			storeIoPool.execute(() -> doLoad(cs));
		} catch (Throwable submitEx) {
			completeLoadFailure(cs, submitEx);
		}
	}

	private void doLoad(CacheState cs) {
		if (closed) {
			completeLoadFailure(cs, new IllegalStateException("LruRocksGlobalStateStore is closed"));
			return;
		}
		byte @Nullable [] raw;
		try {
			var k = cs.globalKey;
			raw = rocksTable.get(k.bytesUnsafe(), k.getOffset(), k.size());
			coldLoadCount.increment();
		} catch (Throwable ex) {
			logger.error("LruRocksGlobalStateStore load failed for key={}", cs.globalKey, ex);
			completeLoadFailure(cs, ex);
			return;
		}
		cs.lock.enter(() -> {
			if (cs.ioState != IO_LOADING)
				return;
			if (raw != null) {
				boolean pruned = decodeInto(cs, raw, epochLookup);
				cs.persistedInDb = true;
				cs.dirty = pruned;
			} else {
				cs.persistedInDb = false;
				cs.dirty = false;
			}
			cs.loadError = null;
			cs.ioState = IO_READY;
			cs.lastAccessTick = lru.currentTick();
			cs.lock.notifyAllWait();
		});
	}

	private static void completeLoadFailure(CacheState cs, Throwable error) {
		cs.lock.enter(() -> {
			if (cs.ioState != IO_LOADING)
				return;
			cs.loadError = error;
			cs.ioState = IO_READY;
			cs.lock.notifyAllWait();
		});
	}

	@Override
	public void notifyPossibleOverflow() {
		if (closed || lru.size() <= cacheCapacity || inFlightEvictBatches.get() >= maxInFlightEvictBatches)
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
		retiredSinceLastSweep.incrementAndGet();
	}

	private void maintenanceTick() {
		if (closed)
			return;
		lru.advanceTick();
		if (lru.size() > cacheCapacity)
			evictStep();
		if (hasSpilledToDb && retiredSinceLastSweep.get() >= 16)
			triggerSweepAsync();
	}

	private void evictStep() {
		if (closed)
			return;
		int maxRounds = 4;
		for (int round = 0; round < maxRounds && !closed; round++) {
			int excess = lru.size() - cacheCapacity;
			if (excess <= 0 || inFlightEvictBatches.get() >= maxInFlightEvictBatches)
				return;
			int target = Math.min(evictBatchSize, Math.max(excess, Math.min(evictBatchSize, 64)));
			int scanLimit = Math.max(target * 4, 256);
			var candidates = new ArrayList<CacheState>(target);
			int start = evictStripeCursor.get();
			int next = lru.collectColdestCandidates(start, target, scanLimit, cs -> cs.lastAccessTick, candidates);
			evictStripeCursor.set(next);
			if (candidates.isEmpty())
				return;

			var ops = new ArrayList<EvictOp>(candidates.size());
			var encodeBuf = ByteBuffer.Allocate(64);
			for (var cs : candidates) {
				if (closed)
					break;
				cs.lock.tryEnter(() -> {
					if (cs.ioState != IO_READY || cs.acquireStatePending != StateInvalid || cs.lock.hasWaiters())
						return;
					if (GlobalCacheManagerAsyncServer.pruneReleasedHolders(cs) && cs.persistedInDb)
						cs.dirty = true;
					boolean empty = cs.modify == null && cs.share.isEmpty();
					if (empty && !cs.persistedInDb) {
						cs.ioState = IO_REMOVED;
						cs.acquireStatePending = StateRemoved;
						lru.remove(cs.globalKey, cs);
						evictedNoIoCount.increment();
						return;
					}
					if (!empty && !cs.dirty && cs.persistedInDb) {
						cs.ioState = IO_REMOVED;
						cs.acquireStatePending = StateRemoved;
						lru.remove(cs.globalKey, cs);
						evictedNoIoCount.increment();
						return;
					}
					byte @Nullable [] payload = null;
					if (!empty) {
						encodeBuf.Reset();
						if (encodeState(cs, encodeBuf))
							payload = encodeBuf.CopyIf();
					}
					cs.ioState = IO_EVICTING;
					ops.add(new EvictOp(cs, payload));
				});
			}

			if (ops.isEmpty())
				return;
			submitEvictBatch(ops);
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
			if (closed) {
				completeEvictBatch(ops, false);
				return;
			}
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
			if (hasPut)
				hasSpilledToDb = true;
			evictedToDbCount.add(ops.size());
			ok = true;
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
					// 写盘失败宁可暂超容也不丢锁态，保留原 dirty/persistedInDb。
					cs.ioState = IO_READY;
					cs.lock.notifyAllWait();
				}
			});
		}
	}

	private void triggerSweepAsync() {
		if (closed || !hasSpilledToDb || !sweeping.compareAndSet(false, true))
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
	 * 仅对当前未驻留内存的 key 原子插入 IO_EVICTING 占位后再批量 delete，并发新请求会自动在 cs.lock 排队，
	 * 彻底杜绝 Delete-vs-Load 竞态。
	 */
	private void sweepDeadDbKeys() {
		if (closed || !hasSpilledToDb)
			return;
		retiredSinceLastSweep.set(0L);
		var deadOps = new ArrayList<EvictOp>(128);
		try (var it = rocksTable.iterator(sweepReadOptions)) {
			for (it.seekToFirst(); !closed && RocksDatabase.isValidOrThrow(it); it.next()) {
				byte[] rawVal = it.value();
				if (!isAllHoldersReleased(rawVal, epochLookup))
					continue;
				var key = new Binary(it.key());
				if (lru.get(key) != null)
					continue;
				var placeholder = stateFactory.apply(key);
				placeholder.ioState = IO_EVICTING;
				placeholder.persistedInDb = true;
				placeholder.dirty = true;
				placeholder.lastAccessTick = lru.currentTick();
				if (!lru.putIfAbsent(key, placeholder))
					continue;
				deadOps.add(new EvictOp(placeholder, null));
				if (deadOps.size() >= 128) {
					flushSweepDeleteBatch(deadOps);
					deadOps.clear();
				}
			}
		} catch (Throwable ex) {
			if (!closed)
				logger.warn("LruRocksGlobalStateStore sweepDeadDbKeys failed", ex);
		}
		if (!deadOps.isEmpty())
			flushSweepDeleteBatch(deadOps);
	}

	private void flushSweepDeleteBatch(ArrayList<EvictOp> deadOps) {
		var opsCopy = new ArrayList<>(deadOps);
		var toDelete = new ArrayList<EvictOp>(opsCopy.size());
		var revived = new ArrayList<EvictOp>();
		boolean ok = false;
		try {
			if (!closed) {
				var batch = rocksDb.newBatch2(Math.max(1024, opsCopy.size() * 32));
				for (var op : opsCopy) {
					var k = op.cs.globalKey;
					// 占位已阻断并发加载/驱逐，复查当前最新盘值，彻底消除快照后并发新写+驱逐的 Delete-vs-Evict 竞态。
					byte[] latest = rocksTable.get(k.bytesUnsafe(), k.getOffset(), k.size());
					if (latest == null || isAllHoldersReleased(latest, epochLookup)) {
						if (latest != null)
							rocksTable.delete(batch, k.bytesUnsafe(), k.getOffset(), k.size());
						toDelete.add(op);
					} else {
						revived.add(new EvictOp(op.cs, latest));
					}
				}
				if (!toDelete.isEmpty()) {
					batch.commit(RocksDatabase.getNoWalWriteOptions());
					sweptDeadDbKeysCount.add(toDelete.size());
				}
				ok = true;
			}
		} catch (Throwable ex) {
			if (!closed)
				logger.warn("LruRocksGlobalStateStore flushSweepDeleteBatch failed", ex);
		} finally {
			if (!toDelete.isEmpty())
				completeEvictBatch(toDelete, ok);
			else if (!ok)
				completeEvictBatch(opsCopy, false);
			for (var op : revived) {
				var cs = op.cs;
				byte[] latest = op.payload;
				cs.lock.enter(() -> {
					if (cs.ioState != IO_EVICTING)
						return;
					if (latest != null) {
						boolean pruned = decodeInto(cs, latest, epochLookup);
						cs.persistedInDb = true;
						cs.dirty = pruned;
					}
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
				});
			}
		}
	}

	@Override
	public void triggerEvictNowForTest() {
		if (closed)
			return;
		lru.advanceTick();
		evictStep();
		awaitInFlightEvicts();
	}

	@Override
	public void triggerSweepNowForTest() {
		if (closed || !hasSpilledToDb)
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
				if (cs.ioState == IO_REMOVED) {
					observed.complete(-1);
					return;
				}
				GlobalCacheManagerAsyncServer.pruneReleasedHolders(cs);
				observed.complete(cs.getSenderCacheState(holder));
			});
			int res = observed.join();
			if (res >= 0)
				return res;
		}
		if (!hasSpilledToDb || closed)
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
		if (cs.modify != null && !cs.modify.isLogicallyReleased()) {
			bb.WriteByte(FLAG_MODIFY);
			bb.WriteLong8(cs.modify.permissionEpoch);
			return true;
		}
		if (!cs.share.isEmpty()) {
			int validCount = 0;
			for (var it = cs.share.iterator(); it.moveToNext(); ) {
				if (!it.value().isLogicallyReleased())
					validCount++;
			}
			if (validCount == 0)
				return false;
			bb.WriteByte(FLAG_SHARE);
			bb.WriteUInt(validCount);
			for (var it = cs.share.iterator(); it.moveToNext(); ) {
				var h = it.value();
				if (!h.isLogicallyReleased())
					bb.WriteLong8(h.permissionEpoch);
			}
			return true;
		}
		return false;
	}

	static boolean decodeInto(CacheState cs, byte[] raw, LongFunction<@Nullable CacheHolder> epochLookup) {
		var bb = ByteBuffer.Wrap(raw);
		byte flags = bb.ReadByte();
		boolean pruned = false;
		if (flags == FLAG_MODIFY) {
			long ep = bb.ReadLong8();
			var h = epochLookup.apply(ep);
			if (h != null && !h.isLogicallyReleased())
				cs.modify = h;
			else
				pruned = true;
		} else {
			int count = bb.ReadUInt();
			for (int i = 0; i < count; i++) {
				long ep = bb.ReadLong8();
				var h = epochLookup.apply(ep);
				if (h != null && !h.isLogicallyReleased())
					cs.share.add(h);
				else
					pruned = true;
			}
		}
		return pruned;
	}

	private static boolean isAllHoldersReleased(byte[] raw, LongFunction<@Nullable CacheHolder> epochLookup) {
		var bb = ByteBuffer.Wrap(raw);
		byte flags = bb.ReadByte();
		if (flags == FLAG_MODIFY) {
			long ep = bb.ReadLong8();
			var h = epochLookup.apply(ep);
			return h == null || h.isLogicallyReleased();
		}
		int count = bb.ReadUInt();
		for (int i = 0; i < count; i++) {
			long ep = bb.ReadLong8();
			var h = epochLookup.apply(ep);
			if (h != null && !h.isLogicallyReleased())
				return false;
		}
		return true;
	}

	private static int inspectEncodedState(byte[] raw, long targetEpoch, LongFunction<@Nullable CacheHolder> epochLookup) {
		var bb = ByteBuffer.Wrap(raw);
		byte flags = bb.ReadByte();
		if (flags == FLAG_MODIFY) {
			long ep = bb.ReadLong8();
			if (ep != targetEpoch)
				return StateInvalid;
			var h = epochLookup.apply(ep);
			return (h != null && !h.isLogicallyReleased()) ? StateModify : StateInvalid;
		}
		int count = bb.ReadUInt();
		for (int i = 0; i < count; i++) {
			long ep = bb.ReadLong8();
			if (ep == targetEpoch) {
				var h = epochLookup.apply(ep);
				return (h != null && !h.isLogicallyReleased()) ? StateShare : StateInvalid;
			}
		}
		return StateInvalid;
	}

	@Override
	public void close() {
		if (closed)
			return;
		closed = true;
		maintenanceTimer.stop();
		storeIoPool.shutdown();
		try {
			if (!storeIoPool.awaitTermination(15, TimeUnit.SECONDS)) {
				logger.warn("LruRocksGlobalStateStore storeIoPool shutdown timeout, forcing shutdownNow");
				storeIoPool.shutdownNow();
				storeIoPool.awaitTermination(5, TimeUnit.SECONDS);
			}
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			storeIoPool.shutdownNow();
		}
		try {
			sweepReadOptions.close();
		} catch (Throwable e) {
			logger.warn("close sweepReadOptions failed", e);
		}
		try {
			rocksDb.close();
		} finally {
			deleteDirectoryQuietly(instanceDir);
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
