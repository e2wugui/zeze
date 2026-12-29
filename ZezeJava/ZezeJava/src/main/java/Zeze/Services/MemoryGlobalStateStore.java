package Zeze.Services;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import Zeze.Net.Binary;
import org.jspecify.annotations.Nullable;

import static Zeze.Services.GlobalCacheManagerConst.StateInvalid;

/**
 * 纯内存全局锁表存储（{@code CacheCapacity <= 0} 时使用，保持零外部存储开销）。
 */
final class MemoryGlobalStateStore implements GlobalStateStore {
	private final ConcurrentHashMap<Binary, GlobalCacheManagerAsyncServer.CacheState> map;
	private final Function<Binary, GlobalCacheManagerAsyncServer.CacheState> factory;

	MemoryGlobalStateStore(int initialCapacity, Function<Binary, GlobalCacheManagerAsyncServer.CacheState> factory) {
		this.map = new ConcurrentHashMap<>(Math.max(initialCapacity, 31));
		this.factory = factory;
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
				cs.ioState = GlobalCacheManagerAsyncServer.IO_READY;
				cs.lock.notifyAllWait();
			}
		});
	}

	@Override
	public int inspectKeyStateForTest(GlobalCacheManagerAsyncServer.CacheHolder holder, Binary key) {
		if (holder.isLogicallyReleased())
			return StateInvalid;
		var cs = map.get(key);
		if (cs == null)
			return StateInvalid;
		var observed = new CompletableFuture<Integer>();
		cs.lock.enter(() -> {
			GlobalCacheManagerAsyncServer.pruneReleasedHolders(cs);
			observed.complete(cs.getSenderCacheState(holder));
		});
		return observed.join();
	}

	@Override
	public void close() {
	}
}
