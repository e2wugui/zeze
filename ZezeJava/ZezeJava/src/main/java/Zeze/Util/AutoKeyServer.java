package Zeze.Util;

import java.nio.charset.StandardCharsets;
import java.util.concurrent.ConcurrentHashMap;
import Zeze.Net.Service;
import Zeze.Serialize.ByteBuffer;
import Zeze.Transaction.DispatchMode;
import Zeze.Transaction.Procedure;
import Zeze.Transaction.TransactionLevel;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.rocksdb.RocksDBException;
import org.rocksdb.WriteOptions;

/**
 * 将持久化号段分配嵌入已有网络服务。在监听前调用 {@code new AutoKeyServer(db).register(service)}。
 * 同一张表只能由一个实例分配号段，多个服务可注册同一实例。宿主负责先停服务，再关闭数据库。
 */
public final class AutoKeyServer {
	private static final Logger logger = LogManager.getLogger(AutoKeyServer.class);
	public static final int MAX_UNIQUE_NAMES = 1024;

	private final RocksDatabase.Table table;
	private final WriteOptions writeOptions;
	private final ConcurrentHashMap<String, Counter> counters = new ConcurrentHashMap<>();
	private volatile long lastRejectLogMs;

	public AutoKeyServer(RocksDatabase db) throws RocksDBException {
		this(db.getOrAddTable("autokey"));
	}

	public AutoKeyServer(RocksDatabase.Table table) {
		this(table, RocksDatabase.getDefaultWriteOptions());
	}

	/** 写选项由宿主持有，生命周期须覆盖所有号段分配。 */
	public AutoKeyServer(RocksDatabase.Table table, WriteOptions writeOptions) {
		this.table = table;
		this.writeOptions = writeOptions;
	}

	public void register(Service service) {
		service.AddFactoryHandle(AllocateId.TypeId_, new Service.ProtocolFactoryHandle<>(
				AllocateId::new, this::processAllocateId, TransactionLevel.None, DispatchMode.Direct));
	}

	private final class Counter extends FastLock {
		private final byte[] key;
		private long current;
		private long max; // 已持久化的预留上限（不含）

		Counter(String name) {
			var bytes = name.getBytes(StandardCharsets.UTF_8);
			var bb = ByteBuffer.Allocate(ByteBuffer.WriteUIntSize(bytes.length) + bytes.length);
			bb.WriteBytes(bytes);
			key = bb.Bytes;
			try {
				var value = table.get(key);
				current = max = value != null ? ByteBuffer.Wrap(value).ReadLong() : 1;
			} catch (RocksDBException e) {
				throw Task.forceThrow(e);
			}
		}

		// 调用方持锁并确认本条目仍在缓存中。重建时从持久化上限开始，跳过未用完的预留号段。
		long allocateLocked(int count) throws RocksDBException {
			var start = current;
			if (start + count > max) {
				var nextMax = max + count * 10L;
				var bb = ByteBuffer.Allocate(ByteBuffer.WriteLongSize(nextMax));
				bb.WriteLong(nextMax);
				table.put(writeOptions, key, bb.Bytes);
				max = nextMax;
			}
			current = start + count;
			return start;
		}
	}

	private long processAllocateId(AllocateId rpc) throws RocksDBException {
		var name = rpc.Argument.getName();
		var count = rpc.Argument.getCount();
		if (count < 1 || count > AutoKey.ALLOCATE_COUNT_MAX)
			return reject(rpc, "invalid count=" + count);
		if (name == null || name.getBytes(StandardCharsets.UTF_8).length > 128)
			return reject(rpc, "invalid name");
		if (!counters.containsKey(name) && counters.size() >= MAX_UNIQUE_NAMES && !evictIdleCounter())
			return reject(rpc, "unique names exceeded " + MAX_UNIQUE_NAMES);

		for (;;) {
			var counter = counters.computeIfAbsent(name, Counter::new);
			counter.lock();
			try {
				if (counters.get(name) != counter)
					continue; // 等锁期间被逐出，必须重新读取持久化上限。
				rpc.Result.setStartId(counter.allocateLocked(count));
				rpc.Result.setCount(count);
				break;
			} finally {
				counter.unlock();
			}
		}
		rpc.SendResult();
		return Procedure.Success;
	}

	private boolean evictIdleCounter() {
		for (var entry : counters.entrySet()) {
			var counter = entry.getValue();
			if (counter.tryLock()) {
				try {
					if (counters.remove(entry.getKey(), counter))
						return true;
				} finally {
					counter.unlock();
				}
			}
		}
		return false;
	}

	private long reject(AllocateId rpc, String reason) {
		var now = System.currentTimeMillis();
		if (now - lastRejectLogMs >= 60_000) {
			lastRejectLogMs = now;
			logger.error("AllocateId rejected, cached names={}: {}", counters.size(), reason);
		}
		rpc.SendResultCode(Procedure.ErrorRequestId);
		return Procedure.Success;
	}
}
