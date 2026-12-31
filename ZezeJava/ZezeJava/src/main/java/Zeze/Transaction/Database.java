package Zeze.Transaction;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.Collection;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;

import Zeze.Application;
import Zeze.Config.DatabaseConf;
import Zeze.Net.Binary;
import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import Zeze.Serialize.Serializable;
import Zeze.Util.Action1;
import Zeze.Util.KV;
import Zeze.Util.OutInt;
import Zeze.Util.Cleanup;
import Zeze.Util.Task;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.jspecify.annotations.Nullable;

/**
 * 数据库后端抽象基类：管理表集合与事务生命周期，提供 KV 表公共遍历封装与 Operates 契约。
 */
public abstract class Database extends ReentrantLock implements AutoCloseable {
	protected static final Logger logger = LogManager.getLogger(Database.class);

	// KV 表统一 key 长度上限（取 SqlServer 聚集索引键限制 900 字节），便于表跨后端迁移。
	public static final int eMaxKeyLength = 900;

	// 由 eMaxKeyLength 推导的快速放行阈值：String 每 UTF-16 char 最多 3 UTF-8 字节。
	private static final int eMaxFastStringKeyChars = (eMaxKeyLength - ByteBuffer.WriteUIntSize(eMaxKeyLength)) / 3;
	private static final int eMaxFastBinaryKeyBytes = eMaxKeyLength - ByteBuffer.WriteUIntSize(eMaxKeyLength);

	// 遍历游标（exclusiveStartKey）的长度上限，放行存量超长键并拦截异常游标。
	public static final int eMaxLegacyKeyLength = 2712;

	// 在 TableX 读写入口及后端 replace 兜底检查，超限在事务提交前拒绝。
	protected static void checkKvKeyLength(String tableName, ByteBuffer key) {
		checkKvKeyLength(tableName, key.size());
	}

	static void checkKvKeyLength(String tableName, long keyLength) {
		if (keyLength > eMaxKeyLength)
			throw new IllegalArgumentException(
				"key too large for kv table '" + tableName + "': " + keyLength + " > " + eMaxKeyLength);
	}

	static void checkKvStringKeyLength(String tableName, String key) {
		if (key.length() <= eMaxFastStringKeyChars)
			return;
		int utf8Len = ByteBuffer.utf8Size(key);
		checkKvKeyLength(tableName, ByteBuffer.WriteUIntSize(utf8Len) + (long)utf8Len);
	}

	static void checkKvBinaryKeyLength(String tableName, Binary key) {
		int size = key.size();
		if (size <= eMaxFastBinaryKeyBytes)
			return;
		checkKvKeyLength(tableName, ByteBuffer.WriteUIntSize(size) + (long)size);
	}

	// 游标长度护栏，放行存量上限内的键。
	protected static void checkKvKeyLengthForLegacyAccess(String tableName, ByteBuffer key) {
		if (key.size() > eMaxLegacyKeyLength)
			throw new IllegalArgumentException("key too large for kv table legacy access '" + tableName
				+ "': " + key.size() + " > " + eMaxLegacyKeyLength);
	}

	/** 注册表后、使用物理库前显式启动。启动失败也必须关闭已取得的资源。 */
	public final void start() {
		lock();
		try {
			if (closed)
				throw new IllegalStateException("database already closed: " + databaseUrl);
			if (started)
				throw new IllegalStateException("database already started: " + databaseUrl);
			started = true;
			try {
				startDatabase();
			} catch (Throwable failure) {
				closeLocked(new Cleanup(failure));
				throw failure;
			}
		} finally {
			unlock();
		}
	}

	private boolean started;
	private boolean closed;

	protected void startDatabase() {
	}

	/** 释放后端持有的物理资源，由 {@link #close()} 在持锁状态下至多调用一次。允许尚未启动或部分启动。 */
	protected void closeDatabase(Cleanup errors) {
	}

	private final ConcurrentHashMap<String, Zeze.Transaction.Table> tables = new ConcurrentHashMap<>();
	// CopyOnWriteArrayList：启动 open 与运行期动态表 openDynamicTable 可并发注册，遍历免锁快照。
	private final CopyOnWriteArrayList<Storage<?, ?>> storages = new CopyOnWriteArrayList<>();
	private final DatabaseConf conf;
	private final String databaseUrl;
	private @Nullable Operates directOperates;
	private final @Nullable Application zeze;

	public Database(@Nullable Application zeze, DatabaseConf conf) {
		this.zeze = zeze;
		this.conf = conf;
		databaseUrl = conf.getDatabaseUrl();
	}

	public void __add_storage__(@Nullable Storage<?, ?> storage) {
		if (storage != null)
			storages.add(storage);
	}

	public @Nullable Application getZeze() {
		return zeze;
	}

	/** 范式 D 读/DDL 门禁：非单机本地库且挂载了 GlobalAgent 时，在直连 SQL/DDL 前后强制校验全局读租约。 */
	protected final void assertGlobalLeaseValid() {
		if (isLocalSingleProcess())
			return;
		var app = zeze;
		if (app == null)
			return;
		var ga = app.getGlobalAgent();
		if (ga != null)
			ga.assertAllLeasesValidOrHalt();
	}

	public final Collection<Zeze.Transaction.Table> getTables() {
		return tables.values();
	}

	public final Zeze.Transaction.@Nullable Table getTable(String name) {
		return tables.get(name);
	}

	public final void addTable(Zeze.Transaction.Table table) {
		if (tables.putIfAbsent(table.getName(), table) != null)
			throw new IllegalStateException("duplicate table=" + table.getName());
	}

	/** 仅供 Application 摘除注册索引后调用，包括动态开表失败的回滚。 */
	public final void removeTable(Zeze.Transaction.Table table) {
		if (tables.get(table.getName()) != table)
			return;
		if (zeze != null && zeze.getTable(table.getId()) == table)
			throw new IllegalStateException("Use Application.removeTable for registered table " + table.getName());
		var storage = table.getStorage();
		if (storage != null)
			storages.remove(storage);
		try {
			table.close();
		} finally {
			tables.remove(table.getName(), table);
		}
	}

	public final DatabaseConf getConf() {
		return conf;
	}

	public final String getDatabaseUrl() {
		return databaseUrl;
	}

	public final @Nullable Operates getDirectOperates() {
		return directOperates;
	}

	public final Operates requireDirectOperates() {
		var ops = directOperates;
		if (ops == null)
			throw new IllegalStateException("Database directOperates is not initialized: " + databaseUrl);
		return ops;
	}

	protected final void setDirectOperates(Operates value) {
		directOperates = value;
	}

	public final void open(Application app) {
		var ts = tables.values().toArray(new Zeze.Transaction.Table[0]);
		for (var table : ts) {
			var storage = table.open(app, this);
			if (storage != null)
				storages.add(storage);
		}
		for (var storage : storages) {
			storage.getDatabaseTable().waitReady();
		}
	}

	public final void openDynamicTable(Application app, Zeze.Transaction.Table table) {
		openDynamicTable(app, table, app.getSchemaSnapshot(), app.getStoredSchema());
	}

	public final void openDynamicTable(Application app, Zeze.Transaction.Table table,
									   Zeze.Metadata.@Nullable SchemaSnapshot schemas) {
		openDynamicTable(app, table, schemas, app.getStoredSchema());
	}

	public final void openDynamicTable(Application app, Zeze.Transaction.Table table,
									   Zeze.Metadata.@Nullable SchemaSnapshot schemas,
									   Zeze.Metadata.@Nullable SchemaSnapshot previous) {
		var storage = table instanceof TableX<?, ?> typed ? typed.open(app, this, schemas, previous) : table.open(app, this);
		if (storage != null) {
			storage.getDatabaseTable().waitReady();
			storages.add(storage);
		}
	}

	@Override
	public final void close() {
		lock();
		try {
			if (closed)
				return;
			var errors = new Cleanup();
			closeLocked(errors);
			errors.throwIfFailed();
		} finally {
			unlock();
		}
	}

	private void closeLocked(Cleanup errors) {
		if (closed)
			return;
		closed = true;
		for (Zeze.Transaction.Table table : tables.values())
			errors.run(table::close);
		tables.clear();
		storages.clear();
		errors.run(() -> closeDatabase(errors));
	}

	public abstract Table openTable(String name, int id);

	public Table[] openTables(String[] names, int[] ids) {
		if (names.length != ids.length)
			throw new RuntimeException("tables name & id count mismatch.");
		var tables = new Table[names.length];
		for (int i = 0, n = names.length; i < n; i++)
			tables[i] = openTable(names[i], ids[i]);
		return tables;
	}

	/** 返回nio缓冲的remaining区间；仅窗口覆盖完整可访问数组时共享，否则复制且不改游标。 */
	public static byte[] copyIf(java.nio.ByteBuffer bb) {
		// slice可以从数组开头开始却只有较小capacity，必须与实际数组长度比较。
		if (bb.hasArray() && bb.position() == 0 && bb.arrayOffset() == 0 && bb.remaining() == bb.array().length)
			return bb.array();
		var bytes = new byte[bb.remaining()];
		bb.get(bb.position(), bytes);
		return bytes;
	}

	public static byte[] copyIf(byte[] bytes, int offset, int len) {
		if (offset == 0 && bytes.length == len)
			return bytes;
		return Arrays.copyOfRange(bytes, offset, offset + len);
	}

	public void relationalSql(String sql, Action1<ResultSet> handle) throws Exception {
		throw new UnsupportedOperationException();
	}

	public void renameTable(String tableOldName, String tableNewName) throws Exception {
		throw new UnsupportedOperationException();
	}

	public void dropTable(String tableName) {
		throw new UnsupportedOperationException();
	}

	public enum WalkMode {
		ROWS(false, false), ROWS_DESC(false, true), KEYS(true, false), KEYS_DESC(true, true);

		public final boolean keyOnly;
		public final boolean desc;

		WalkMode(boolean keyOnly, boolean desc) {
			this.keyOnly = keyOnly;
			this.desc = desc;
		}
	}

	/**
	 * KV 表原样返回后端续扫键（null 表示结束）。关系表的续扫键由 Storage 从当前行解码，kvNextKey 留空。
	 * limit 为本次分页请求的上限，关系表已删除或请求上限非正时为 0。
	 */
	public record WalkPage(@Nullable ByteBuffer kvNextKey, int limit) {
	}

	public interface Table {
		boolean isNew();

		/** 允许调用方提前跳过已删除表的键编码，后端执行操作时仍须自行检查。 */
		default boolean isDropped() {
			return false;
		}

		default void waitReady() {
		}

		Database getDatabase();

		default int keyOffsetInRawKey() {
			return 0;
		}

		/**
		 * KV 表的键为 ByteBuffer，关系表的键为 SQLStatement。
		 * 命中时同步调用一次 callback 并返回 true，未命中时不回调并返回 false。
		 * 后端负责释放查询资源，查询或回调异常原样抛出。
		 */
		boolean find(Object key, TableFindHandle callback);

		/** key 的编码与 find 相同，不解码值。 */
		boolean containsKey(Object key);

		// 这里的key，value具体含义由Table实现解释。
		// 对于KV表，key,value都是ByteBuffer类型。
		// 对于关系表，key,value是SQLStatement类型。
		void replace(Transaction t, Object key, Object value);

		void remove(Transaction t, Object key);

		/** 全表扫描。返回读到的记录数，包括回调返回 false 的那一条。 */
		long walkDatabase(WalkMode mode, TableWalkDatabaseHandle callback) throws Exception;

		/**
		 * 分页扫描。startKey.get() 由 Storage 编码排他起始键，首页返回 null。
		 * KV 表取 ByteBuffer 并保留游标长度检查，关系表在排除已删除表和非正上限后再取 SQLStatement。
		 */
		WalkPage walkDatabase(WalkMode mode, Supplier<@Nullable Object> startKey, int proposeLimit,
							  TableWalkDatabaseHandle callback) throws Exception;

		void close();

		default void clear() {
			throw new UnsupportedOperationException();
		}

		default long getSize() {
			throw new UnsupportedOperationException();
		}

		default long getSizeApproximation() {
			throw new UnsupportedOperationException();
		}

		default void drop() {
			throw new UnsupportedOperationException();
		}

		default void tryAlter() {
			throw new UnsupportedOperationException();
		}
	}

	// KV 表辅助类，按扫描模式调用各后端的原始字节接口。
	public static abstract class AbstractKVTable implements Table {
		/// /////////////////////////////////////////////////////////
		// KV表操作接口。
		public abstract @Nullable ByteBuffer find(ByteBuffer key);

		public abstract void replace(Transaction t, ByteBuffer key, ByteBuffer value);

		public abstract void remove(Transaction t, ByteBuffer key);

		/**
		 * 每一条记录回调。回调返回true继续遍历，false中断遍历。
		 * 被回调且返回 false 的中断记录也计入返回值（各后端统一契约）。
		 *
		 * @return 返回已经遍历的数量
		 */
		public abstract long walk(TableWalkHandleRaw callback) throws Exception;

		public abstract long walkKey(TableWalkKeyRaw callback) throws Exception;

		public abstract long walkDesc(TableWalkHandleRaw callback) throws Exception;

		public abstract long walkKeyDesc(TableWalkKeyRaw callback) throws Exception;

		public abstract @Nullable ByteBuffer walk(@Nullable ByteBuffer exclusiveStartKey, int proposeLimit,
												  TableWalkHandleRaw callback) throws Exception;

		public abstract @Nullable ByteBuffer walkKey(@Nullable ByteBuffer exclusiveStartKey, int proposeLimit,
													 TableWalkKeyRaw callback) throws Exception;

		public abstract @Nullable ByteBuffer walkDesc(@Nullable ByteBuffer exclusiveStartKey, int proposeLimit,
													  TableWalkHandleRaw callback) throws Exception;

		public abstract @Nullable ByteBuffer walkKeyDesc(@Nullable ByteBuffer exclusiveStartKey, int proposeLimit,
														 TableWalkKeyRaw callback) throws Exception;

		@Override
		public boolean find(Object key, TableFindHandle callback) {
			var value = find((ByteBuffer)key);
			if (value == null)
				return false;
			try {
				callback.handle(value);
			} catch (SQLException e) {
				throw Task.forceThrow(e);
			}
			return true;
		}

		@Override
		public boolean containsKey(Object key) {
			return find((ByteBuffer)key) != null;
		}

		@Override
		public void replace(Transaction t, Object key, Object value) {
			replace(t, (ByteBuffer)key, (ByteBuffer)value);
		}

		@Override
		public void remove(Transaction t, Object key) {
			remove(t, (ByteBuffer)key);
		}

		@Override
		public long walkDatabase(WalkMode mode, TableWalkDatabaseHandle callback) throws Exception {
			return switch (mode) {
			case ROWS -> walk(callback::handleKV);
			case ROWS_DESC -> walkDesc(callback::handleKV);
			case KEYS -> walkKey(key -> callback.handleKV(key, null));
			case KEYS_DESC -> walkKeyDesc(key -> callback.handleKV(key, null));
			};
		}

		@Override
		public WalkPage walkDatabase(WalkMode mode, Supplier<@Nullable Object> startKey, int proposeLimit,
									 TableWalkDatabaseHandle callback) throws Exception {
			var start = (ByteBuffer)startKey.get();
			var next = switch (mode) {
			case ROWS -> walk(start, proposeLimit, callback::handleKV);
			case ROWS_DESC -> walkDesc(start, proposeLimit, callback::handleKV);
			case KEYS -> walkKey(start, proposeLimit, key -> callback.handleKV(key, null));
			case KEYS_DESC -> walkKeyDesc(start, proposeLimit, key -> callback.handleKV(key, null));
			};
			return new WalkPage(next, proposeLimit);
		}
	}

	public abstract Transaction beginTransaction();

	/**
	 * 判定写失败是否为可重放的暂时性写冲突（如 Mongo WriteConflict），默认 false。
	 */
	public boolean isTransientWriteConflict(Throwable e) {
		return false;
	}

	/** 是否支持范式 D 同事务框架级租约栅栏（_ZezeLeaseFence_）。 */
	public boolean supportsLeaseFence() {
		return false;
	}

	/** 是否为单进程独占本地存储（如 RocksDB），不参与多 GS 跨节点旧写竞争。 */
	public boolean isLocalSingleProcess() {
		return false;
	}

	/** 幂等初始化框架级租约栅栏表（_ZezeLeaseFence_）。 */
	public void ensureLeaseFenceTable() {
	}

	/** 幂等激活指定槽位（仅在行不存在时写入 ACTIVE；绝不覆盖已有 REVOKED 墓碑）。 */
	public void activateFenceSlot(String deploymentId, long permissionEpoch, int slotId) {
		throw new UnsupportedOperationException("Lease fence not supported by " + getClass().getSimpleName());
	}

	/**
	 * 在业务落盘事务 {@code tx} 内原子校验 {@code state == ACTIVE && seq < nextSeq} 并推进 {@code seq = nextSeq}；
	 * 已被吊销或被更大 seq 覆盖时抛出 {@link LeaseFence.FenceRejectedException}。
	 */
	public void checkAndAdvanceFence(Transaction tx, String deploymentId, long permissionEpoch, int slotId, long nextSeq) {
		throw new UnsupportedOperationException("Lease fence not supported by " + getClass().getSimpleName());
	}

	/**
	 * D-Direct 吊销：幂等将 {@code permissionEpoch} 的全部槽位（0 .. maxSlots-1）置为 {@code REVOKED} 墓碑，
	 * 阻塞等待在途旧写释放槽位锁并永久阻断后续滞留写与懒激活复活。
	 */
	public void revokeFenceEpoch(String deploymentId, long permissionEpoch, int maxSlots) {
		throw new UnsupportedOperationException("Lease fence not supported by " + getClass().getSimpleName());
	}

	/** 后台按水位清理小于 {@code minActiveEpoch} 的历史已吊销栅栏行。 */
	public void gcRevokedFences(String deploymentId, long minActiveEpoch) {
	}

	public interface Transaction extends AutoCloseable {
		void commit();

		void rollback();
	}

	public static class DataWithVersion implements Serializable {
		public @Nullable ByteBuffer data;
		public long version;

		@Override
		public void encode(ByteBuffer bb) {
			var d = data;
			if (d == null)
				throw new IllegalStateException("DataWithVersion.data is null");
			bb.WriteByteBuffer(d);
			bb.WriteLong(version);
		}

		@Override
		public void decode(IByteBuffer bb) {
			data = ByteBuffer.Wrap(bb.ReadBytes());
			version = bb.ReadLong();
		}

		public static DataWithVersion decode(byte @Nullable [] bytes) {
			var dv = new DataWithVersion();
			if (bytes != null)
				dv.decode(ByteBuffer.Wrap(bytes));
			return dv;
		}
	}

	/**
	 * 由后台数据库直接支持的存储过程。
	 * 直接操作后台数据库，不经过cache。
	 */
	public interface Operates {
		/*
		  table zeze_global {string global} 一条记录
		  table zeze_instances {int localId} 每个启动的gs一条记录
		  SetInUse(localId, global) // 没有启用cache-sync时，global是""
		    if (false == zeze_instances.insert(localId)) {
		      rollback;
		      return false; // 同一个localId只能启动一个。
		    }
		    globalNow = zeze_global.getOrAdd(global); // sql 应该是没有这样的方法的
		    if (globalNow != global) {
		      // 不管是否启用cache-sync，global都必须一致
		      rollback;
		      return false;
		    }
		    if (zeze_instances.count == 1)
		      return true; // 只有一个实例，肯定成功。
		    if (global.Count == 0) {
		      // 没有启用global，但是实例超过1。
		      rollback;
		      return false;
		    }
		    commit;
		    return true;
		*/
		void setInUse(int localId, String global);

		int clearInUse(int localId, String global);

		/*
		  if (Exist(key)) {
		    if (CurrentVersion != version)
		      return false;
		    UpdateData(data);
		    return (++CurrentVersion, true);
		  }
		  InsertData(data);
		  return (CurrentVersion = version, true);
		*/

		/**
		 * 按版本条件保存数据，返回 &lt;版本, 是否成功&gt;（true 含插入与更新，false 表示版本冲突）。
		 * 失败时须重新读取；注意首次插入时 JDBC 存储过程返回入参 version，其余后端返回 version + 1。
		 */
		@Nullable KV<Long, Boolean> saveDataWithSameVersion(ByteBuffer key, ByteBuffer data,
															long version);

		@Nullable DataWithVersion getDataWithVersion(ByteBuffer key);

		// 只有mysql,postgres,sqlserver,dbh2实现这个。
		default boolean tryLock() {
			return true;
		}

		default void unlock() {
		}
	}

	public static class NullOperates implements Operates {
		@Override
		public void setInUse(int localId, String global) {
		}

		@Override
		public int clearInUse(int localId, String global) {
			return 0;
		}

		@Override
		public @Nullable KV<Long, Boolean> saveDataWithSameVersion(ByteBuffer key, ByteBuffer data,
																   long version) {
			return KV.create(version, true);
		}

		@Override
		public @Nullable DataWithVersion getDataWithVersion(ByteBuffer key) {
			return null;
		}
	}

	public static final class ReentrantLockHelper {
		private final ThreadLocal<@Nullable OutInt> count = new ThreadLocal<>();

		/**
		 * @return false 表示第一次调用，此时需要执行真正的lock实现。
		 */
		public boolean tryLock() {
			var c = count.get();
			if (c != null && c.value > 0) {
				c.value++;
				return true;
			}
			return false;
		}

		public void lockSuccess() {
			count.set(new OutInt(1));
		}

		/**
		 * @return true 计数达到0，可以执行真正的unlock实现。
		 */
		public boolean tryUnlock() {
			var c = count.get();
			if (c == null)
				throw new IllegalStateException("tryUnlock without lock held");
			return --c.value == 0;
		}

		public void unlockSuccess() {
			count.remove();
		}
	}
}
