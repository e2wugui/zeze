package Zeze.Services;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.Function;
import Zeze.Net.Binary;
import Zeze.Util.BootClock;
import Zeze.Util.DaemonTimer;
import Zeze.Util.Task;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.jspecify.annotations.Nullable;

import static Zeze.Services.GlobalCacheManagerAsyncServer.IO_READY;
import static Zeze.Services.GlobalCacheManagerAsyncServer.IO_REMOVED;
import static Zeze.Services.GlobalCacheManagerConst.StateInvalid;
import static Zeze.Services.GlobalCacheManagerConst.StateRemoved;

/**
 * 纯内存全局锁表存储（{@code CacheCapacity <= 0} 时使用，保持零外部存储开销），
 * 同时支持基于退场会话计数的低优先级后台慢速扫描，回收已逻辑释放（CLOSED/REVOKED）的冷死条目防内存泄漏。
 */
final class MemoryGlobalStateStore implements GlobalStateStore {
	private static final Logger logger = LogManager.getLogger(MemoryGlobalStateStore.class);
	private static final long SWEEP_TIME_FALLBACK_NANOS = TimeUnit.SECONDS.toNanos(60);

	private final ConcurrentHashMap<Binary, GlobalCacheManagerAsyncServer.CacheState> map;
	private final Function<Binary, GlobalCacheManagerAsyncServer.CacheState> factory;
	private final DaemonTimer sweepTimer;
	private final AtomicBoolean closed = new AtomicBoolean();
	private final AtomicBoolean sweeping = new AtomicBoolean();
	private final ConcurrentHashMap.KeySetView<GlobalCacheManagerAsyncServer.CacheState, Boolean> retryKeys =
			ConcurrentHashMap.newKeySet();
	private final AtomicLong retiredSinceLastSweep = new AtomicLong();
	private final AtomicLong lastSweepOrRetireNanos = new AtomicLong();
	private final LongAdder sweptDeadKeysCount = new LongAdder();

	MemoryGlobalStateStore(int initialCapacity, Function<Binary, GlobalCacheManagerAsyncServer.CacheState> factory) {
		this.map = new ConcurrentHashMap<>(Math.max(initialCapacity, 31));
		this.factory = factory;
		this.sweepTimer = new DaemonTimer("GcmMemoryDeadKeySweep", 1_000, this::maintenanceTick);
		this.sweepTimer.start();
	}

	@Override
	public GlobalCacheManagerAsyncServer.CacheState getOrCreate(Binary key) {
		return map.computeIfAbsent(key, factory);
	}

	@Override
	public GlobalCacheManagerAsyncServer.@Nullable CacheState getIfPresent(Binary key) {
		return map.get(key);
	}

	@Override
	public boolean remove(Binary key, GlobalCacheManagerAsyncServer.CacheState expected) {
		return map.remove(key, expected);
	}

	@Override
	public boolean isSpillEnabled() {
		return false;
	}

	@Override
	public boolean hasSpilledToDb() {
		return false;
	}

	@Override
	public int memorySize() {
		return map.size();
	}

	@Override
	public void loadAsync(GlobalCacheManagerAsyncServer.CacheState cs) {
		cs.lock.enter(() -> {
			if (cs.ioState == GlobalCacheManagerAsyncServer.IO_LOADING) {
				cs.ioState = IO_READY;
				cs.lock.notifyAllWait();
			}
		});
	}

	@Override
	public void onSessionRetired() {
		if (retiredSinceLastSweep.getAndIncrement() == 0L)
			lastSweepOrRetireNanos.set(BootClock.bootTimeNanos());
	}

	@Override
	public long getSweptDeadDbKeysCount() {
		return sweptDeadKeysCount.sum();
	}

	private void maintenanceTick() {
		if (closed.get())
			return;
		long retired = retiredSinceLastSweep.get();
		boolean byCount = retired >= 16L;
		boolean byTime = retired > 0L
				&& BootClock.bootTimeNanos() - lastSweepOrRetireNanos.get() >= SWEEP_TIME_FALLBACK_NANOS;
		boolean fullSweep = byCount || byTime;
		if (!fullSweep && retryKeys.isEmpty())
			return;
		if (!sweeping.compareAndSet(false, true))
			return;
		try {
			Task.getCriticalThreadPool().execute(() -> {
				try {
					sweepDeadMemoryKeys(fullSweep);
				} finally {
					sweeping.set(false);
				}
			});
		} catch (Throwable ex) {
			sweeping.set(false);
			logger.warn("MemoryGlobalStateStore schedule sweep failed", ex);
		}
	}

	private void sweepDeadMemoryKeys(boolean fullSweep) {
		if (closed.get())
			return;
		long retiredBefore = retiredSinceLastSweep.get();
		if (fullSweep)
			retryKeys.clear(); // 全表扫描会重新收集仍然忙碌的键。
		int inspected = 0;
		for (var cs : fullSweep ? map.values() : retryKeys) {
			if (closed.get())
				return;
			// 忙键留给下一次定时任务单独重试，无需等待其他会话退场或重复全表扫描。
			if (!fullSweep && map.get(cs.globalKey) != cs) {
				retryKeys.remove(cs);
				continue;
			}
			if (cs.ioState != IO_READY || cs.acquireStatePending != StateInvalid || !cs.lock.tryEnter(() -> {
				if (cs.ioState != IO_READY || cs.acquireStatePending != StateInvalid || cs.lock.hasWaiters()) {
					retryKeys.add(cs);
					return;
				}
				if (!fullSweep)
					retryKeys.remove(cs);
				GlobalCacheManagerAsyncServer.pruneReleasedHolders(cs);
				if (cs.modify == null && cs.share.isEmpty()) {
					cs.ioState = IO_REMOVED;
					cs.acquireStatePending = StateRemoved;
					if (map.remove(cs.globalKey, cs))
						sweptDeadKeysCount.increment();
				}
			}))
				retryKeys.add(cs);
			if ((++inspected & 0xFFF) == 0)
				Thread.yield();
		}
		if (fullSweep && !closed.get()) {
			long remain = retiredSinceLastSweep.addAndGet(-retiredBefore);
			if (remain < 0L)
				retiredSinceLastSweep.set(0L);
			lastSweepOrRetireNanos.set(BootClock.bootTimeNanos());
		}
	}

	@Override
	public void triggerSweepNowForTest() {
		sweepDeadMemoryKeys(true);
	}

	@Override
	public int inspectKeyStateForTest(GlobalCacheManagerAsyncServer.CacheHolder holder, Binary key) {
		if (holder.isLogicallyReleased())
			return StateInvalid;
		var cs = map.get(key);
		if (cs == null)
			return StateInvalid;
		var observed = new CompletableFuture<Integer>();
		cs.lock.enter(() -> observed.complete(
				cs.ioState == IO_REMOVED ? StateInvalid : cs.getSenderCacheState(holder)));
		return observed.join();
	}

	@Override
	public void close() {
		if (!closed.compareAndSet(false, true))
			return;
		sweepTimer.stop();
	}
}
