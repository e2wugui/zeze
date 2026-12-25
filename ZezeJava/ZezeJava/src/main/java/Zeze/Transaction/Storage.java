package Zeze.Transaction;

import java.sql.ResultSet;
import java.util.ArrayList;
import Zeze.Serialize.ByteBuffer;
import Zeze.Transaction.Database.WalkMode;
import Zeze.Util.OutObject;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.jspecify.annotations.Nullable;

/** 表的存储封装：把 TableX 绑定到后台 Database.Table（关系表或 KV 表），负责类型化点查和遍历。 */
public final class Storage<K extends Comparable<K>, V extends Bean> {
	private static final Logger logger = LogManager.getLogger(Storage.class);
	private final TableX<K, V> table;
	private final boolean relational;
	private final Database.Table databaseTable;

	public Storage(TableX<K, V> table, Database database, String tableName) {
		this.table = table;
		if (table.isRelationalMapping() && database instanceof DatabaseRelationalMapping mapping) {
			relational = true;
			databaseTable = mapping.openRelationalTable(tableName);
		} else {
			relational = false;
			databaseTable = database.openTable(tableName, table.getId());
		}
	}

	public Table getTable() {
		return table;
	}

	public Database.Table getDatabaseTable() {
		return databaseTable;
	}

	public void close() {
		try {
			databaseTable.close();
		} catch (Throwable e) { // logger.error
			logger.error("Database.Table.close exception:", e);
		}
	}

	private Object encodeKey(K key) {
		return relational ? table.encodeSqlKey(key) : table.encodeKey(key);
	}

	/** 直接查询已落库的记录，不访问缓存。 */
	public @Nullable V find(K key) {
		if (relational && databaseTable.isDropped())
			return null;
		var result = new OutObject<V>();
		databaseTable.find(encodeKey(key), raw -> {
			if (relational) {
				var value = table.newValue();
				value.decodeResultSet(new ArrayList<>(), (ResultSet)raw);
				result.value = value;
			} else
				result.value = table.decodeValue((ByteBuffer)raw);
		});
		return result.value;
	}

	/** 只判断后端是否存在该键，不创建 Bean。 */
	public boolean containsKey(K key) {
		if (relational && databaseTable.isDropped())
			return false;
		return databaseTable.containsKey(encodeKey(key));
	}

	private @Nullable Object encodeStartKey(@Nullable K key) {
		if (key == null)
			return null;
		if (relational)
			return table.encodeSqlKey(key);
		var encoded = table.encodeKey(key);
		Database.checkKvKeyLengthForLegacyAccess(table.getName(), encoded);
		return encoded;
	}

	// 一个实例只服务一次遍历，游标和解码状态不在并发或嵌套遍历之间共享。
	private final class Walk implements TableWalkDatabaseHandle {
		private final @Nullable TableWalkHandle<K, V> rows;
		private final @Nullable TableWalkKey<K> keys;
		private final boolean mergeCache;
		private @Nullable K lastRelationKey;
		private @Nullable ArrayList<String> parents;

		Walk(TableWalkHandle<K, V> callback, boolean mergeCache) {
			rows = callback;
			keys = null;
			this.mergeCache = mergeCache;
		}

		Walk(TableWalkKey<K> callback, boolean mergeCache) {
			rows = null;
			keys = callback;
			this.mergeCache = mergeCache;
		}

		@Override
		public boolean handleKV(byte[] key, byte @Nullable [] value) throws Exception {
			return invokeCallback(table.decodeKey(key), value, null);
		}

		@Override
		public boolean handleRelationRS(ResultSet rs) throws Exception {
			var key = table.decodeKeyResultSet(rs);
			// 在缓存过滤之前推进游标，即使整页都已删除也能继续扫描。
			lastRelationKey = key;
			return invokeCallback(key, null, rs);
		}

		private boolean invokeCallback(K key, byte @Nullable [] bytes, @Nullable ResultSet rs) throws Exception {
			V value = null;
			if (mergeCache) {
				table.assertGlobalLeaseValid();
				var r = table.requireCache().get(key);
				if (r != null) {
					r.enterFairLock();
					try {
						if (TableX.canReadCachedValue(r)) {
							if (r.isValueMissing())
								return true; // 已删除但尚未落盘。
							if (rows != null)
								value = r.tryCopyValue();
						}
					} finally {
						r.exitFairLock();
					}
				}
				table.assertGlobalLeaseValid();
			}

			// 解码与业务回调都在记录锁外。缓存值不可用时复用游标行，避免再次点查。
			if (keys != null)
				return keys.handle(key);
			assert rows != null;
			if (value == null) {
				if (rs == null) {
					assert bytes != null;
					value = table.decodeValue(bytes);
				} else {
					if (parents == null)
						parents = new ArrayList<>();
					value = table.newValue();
					value.decodeResultSet(parents, rs);
					parents.clear();
				}
			}
			return rows.handle(key, value);
		}

		private long endWalk(long count) throws Exception {
			if (keys != null)
				return keys.endWalk(count);
			assert rows != null;
			return rows.endWalk(count);
		}

		long all(WalkMode mode) throws Exception {
			table.assertGlobalLeaseValid();
			long count = databaseTable.walkDatabase(mode, this);
			table.assertGlobalLeaseValid();
			return endWalk(count);
		}

		@Nullable K page(WalkMode mode, @Nullable K exclusiveStartKey, int proposeLimit) throws Exception {
			table.assertGlobalLeaseValid();
			var page = databaseTable.walkDatabase(mode, () -> encodeStartKey(exclusiveStartKey), proposeLimit, this);
			table.assertGlobalLeaseValid();
			endWalk(page.limit());
			if (relational)
				return lastRelationKey;
			// KV 后端可能读到末行就返回 null，不能从最后一次回调推断续扫键。
			var next = page.kvNextKey();
			return next != null ? table.decodeKey(next) : null;
		}
	}

	long walk(TableWalkHandle<K, V> callback) throws Exception {
		return new Walk(callback, true).all(WalkMode.ROWS);
	}

	long walkDesc(TableWalkHandle<K, V> callback) throws Exception {
		return new Walk(callback, true).all(WalkMode.ROWS_DESC);
	}

	long walkKey(TableWalkKey<K> callback) throws Exception {
		return new Walk(callback, true).all(WalkMode.KEYS);
	}

	long walkKeyDesc(TableWalkKey<K> callback) throws Exception {
		return new Walk(callback, true).all(WalkMode.KEYS_DESC);
	}

	@Nullable K walk(@Nullable K exclusiveStartKey, int proposeLimit,
					 TableWalkHandle<K, V> callback) throws Exception {
		return new Walk(callback, true).page(WalkMode.ROWS, exclusiveStartKey, proposeLimit);
	}

	@Nullable K walkDesc(@Nullable K exclusiveStartKey, int proposeLimit,
						 TableWalkHandle<K, V> callback) throws Exception {
		return new Walk(callback, true).page(WalkMode.ROWS_DESC, exclusiveStartKey, proposeLimit);
	}

	@Nullable K walkKey(@Nullable K exclusiveStartKey, int proposeLimit,
						TableWalkKey<K> callback) throws Exception {
		return new Walk(callback, true).page(WalkMode.KEYS, exclusiveStartKey, proposeLimit);
	}

	@Nullable K walkKeyDesc(@Nullable K exclusiveStartKey, int proposeLimit,
							TableWalkKey<K> callback) throws Exception {
		return new Walk(callback, true).page(WalkMode.KEYS_DESC, exclusiveStartKey, proposeLimit);
	}

	long walkDatabase(TableWalkHandle<K, V> callback) throws Exception {
		return new Walk(callback, false).all(WalkMode.ROWS);
	}

	long walkDatabaseDesc(TableWalkHandle<K, V> callback) throws Exception {
		return new Walk(callback, false).all(WalkMode.ROWS_DESC);
	}

	long walkDatabaseKey(TableWalkKey<K> callback) throws Exception {
		return new Walk(callback, false).all(WalkMode.KEYS);
	}

	long walkDatabaseKeyDesc(TableWalkKey<K> callback) throws Exception {
		return new Walk(callback, false).all(WalkMode.KEYS_DESC);
	}

	@Nullable K walkDatabase(@Nullable K exclusiveStartKey, int proposeLimit,
							 TableWalkHandle<K, V> callback) throws Exception {
		return new Walk(callback, false).page(WalkMode.ROWS, exclusiveStartKey, proposeLimit);
	}

	@Nullable K walkDatabaseDesc(@Nullable K exclusiveStartKey, int proposeLimit,
								 TableWalkHandle<K, V> callback) throws Exception {
		return new Walk(callback, false).page(WalkMode.ROWS_DESC, exclusiveStartKey, proposeLimit);
	}

	@Nullable K walkDatabaseKey(@Nullable K exclusiveStartKey, int proposeLimit,
								TableWalkKey<K> callback) throws Exception {
		return new Walk(callback, false).page(WalkMode.KEYS, exclusiveStartKey, proposeLimit);
	}

	@Nullable K walkDatabaseKeyDesc(@Nullable K exclusiveStartKey, int proposeLimit,
									TableWalkKey<K> callback) throws Exception {
		return new Walk(callback, false).page(WalkMode.KEYS_DESC, exclusiveStartKey, proposeLimit);
	}
}
