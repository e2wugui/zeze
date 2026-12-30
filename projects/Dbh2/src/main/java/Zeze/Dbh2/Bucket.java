package Zeze.Dbh2;

import java.nio.file.Path;
import java.util.Arrays;
import java.util.Objects;
import Zeze.Builtin.Dbh2.BBucketMeta;
import Zeze.Builtin.Dbh2.Master.BMigrationPlan;
import Zeze.Net.Binary;
import Zeze.Raft.RaftConfig;
import Zeze.Serialize.ByteBuffer;
import Zeze.Util.RocksDatabase;
import Zeze.Util.Task;
import org.jspecify.annotations.Nullable;
import org.rocksdb.RocksDBException;
import org.rocksdb.RocksIterator;
import org.rocksdb.WriteOptions;

/**
 * Dbh2 单桶存储封装：
 * <ul>
 *   <li>{@code data} 列族：权威 KV 数据（无任何空值墓碑污染）；</li>
 *   <li>{@code transaction} 列族：在途 2PC 事务 blob（无墓碑复活中间态）；</li>
 *   <li>{@code meta} 列族：单一持久化 {@link Descriptor}（含桶生命周期枚举）+ 迁移期间脏键集合。</li>
 * </ul>
 */
public class Bucket {
	public enum State {
		UNINITIALIZED,
		IMPORTING,
		SERVING,
		MIGRATING,
		FROZEN,
		DEAD
	}

	/** 桶生命周期与拓扑的单一原子描述符（整体不可变替换，无多字段撕裂窗口）。 */
	public static final class Descriptor {
		public final State state;
		public final BBucketMeta.@Nullable Data meta;
		// IMPORTING 状态专用：目标迁移 ID 与单调源桶任期围栏
		public final long importMigrationId;
		public final long maxSourceTerm;
		// MIGRATING / FROZEN 状态专用：当前在途迁移计划
		public final BMigrationPlan.@Nullable Data activePlan;

		public static final Descriptor UNINITIALIZED = new Descriptor(State.UNINITIALIZED, null, 0L, 0L, null);

		public Descriptor(State state, BBucketMeta.@Nullable Data meta,
						  long importMigrationId, long maxSourceTerm,
						  BMigrationPlan.@Nullable Data activePlan) {
			this.state = state;
			this.meta = meta;
			this.importMigrationId = importMigrationId;
			this.maxSourceTerm = maxSourceTerm;
			this.activePlan = activePlan;
		}
	}

	private static final byte[] DESCRIPTOR_KEY = new byte[]{1};
	static final byte DIRTY_KEY_PREFIX = 2;
	static final byte ABORTED_ORDER_PREFIX = 3;

	private final RocksDatabase db;
	private final RocksDatabase.Table data;
	private final RocksDatabase.Table trans;
	private final RocksDatabase.Table meta;
	private final RocksDatabase.Batch batch;
	private volatile @Nullable Thread applyingThread;
	private volatile WriteOptions writeOptions = RocksDatabase.getDefaultWriteOptions();
	private volatile Descriptor descriptor = Descriptor.UNINITIALIZED;
	// apply 期间暂存待发布描述符：仅在 RocksDB WriteBatch 提交成功后对外可见，消除并发读提前看到未落盘新态
	private @Nullable Descriptor pendingDescriptor;

	public Bucket(RaftConfig raftConfig) {
		RocksDatabase opening = null;
		RocksDatabase.Batch openingBatch = null;
		try {
			var path = Path.of(Objects.requireNonNull(raftConfig.getDbHome()), "statemachine").toAbsolutePath().toString();
			db = opening = new RocksDatabase(path, RocksDatabase.DbType.eRocksDb);
			data = db.getOrAddTable("data");
			trans = db.getOrAddTable("transaction");
			meta = db.getOrAddTable("meta");
			batch = openingBatch = db.newBatch();

			var raw = meta.get(DESCRIPTOR_KEY);
			if (raw != null)
				this.descriptor = decodeDescriptor(ByteBuffer.Wrap(raw));
		} catch (Throwable ex) {
			if (openingBatch != null) {
				try {
					openingBatch.close();
				} catch (Throwable cleanup) {
					ex.addSuppressed(cleanup);
				}
			}
			if (opening != null) {
				try {
					opening.close();
				} catch (Throwable cleanup) {
					ex.addSuppressed(cleanup);
				}
			}
			throw Task.forceThrow(ex);
		}
	}

	private static ByteBuffer encodeDescriptor(Descriptor d) {
		var bb = ByteBuffer.Allocate(64);
		bb.WriteInt(d.state.ordinal());
		bb.WriteBool(d.meta != null);
		if (d.meta != null)
			d.meta.encode(bb);
		bb.WriteLong(d.importMigrationId);
		bb.WriteLong(d.maxSourceTerm);
		bb.WriteBool(d.activePlan != null);
		if (d.activePlan != null)
			d.activePlan.encode(bb);
		return bb;
	}

	private static Descriptor decodeDescriptor(ByteBuffer bb) {
		var state = State.values()[bb.ReadInt()];
		BBucketMeta.Data bucketMeta = null;
		if (bb.ReadBool()) {
			bucketMeta = new BBucketMeta.Data();
			bucketMeta.decode(bb);
		}
		long importMigrationId = bb.ReadLong();
		long maxSourceTerm = bb.ReadLong();
		BMigrationPlan.Data activePlan = null;
		if (bb.ReadBool()) {
			activePlan = new BMigrationPlan.Data();
			activePlan.decode(bb);
		}
		return new Descriptor(state, bucketMeta, importMigrationId, maxSourceTerm, activePlan);
	}

	public Descriptor getDescriptor() {
		return isApplying() && pendingDescriptor != null ? pendingDescriptor : descriptor;
	}

	public State getState() {
		return getDescriptor().state;
	}

	public BBucketMeta.@Nullable Data getBucketMeta() {
		return getDescriptor().meta;
	}

	public void saveDescriptor(Descriptor next) throws RocksDBException {
		var bb = encodeDescriptor(next);
		put(meta, DESCRIPTOR_KEY, 0, DESCRIPTOR_KEY.length, bb.Bytes, 0, bb.WriteIndex);
		if (isApplying())
			pendingDescriptor = next;
		else
			this.descriptor = next;
	}

	void publishPendingDescriptor() {
		if (pendingDescriptor != null) {
			this.descriptor = pendingDescriptor;
			pendingDescriptor = null;
		}
	}

	public WriteOptions getWriteOptions() {
		return writeOptions;
	}

	public void setWriteOptions(WriteOptions options) {
		writeOptions = options;
	}

	public RocksDatabase getDb() {
		return db;
	}

	public RocksDatabase.Table getData() {
		return data;
	}

	public RocksDatabase.Table getTrans() {
		return trans;
	}

	public RocksDatabase.Table getMeta() {
		return meta;
	}

	public RocksDatabase.Batch getBatch() {
		return batch;
	}

	void beginApply() {
		if (applyingThread != null)
			throw new IllegalStateException("nested bucket apply");
		pendingDescriptor = null;
		batch.clear();
		applyingThread = Thread.currentThread();
	}

	boolean isApplying() {
		return applyingThread == Thread.currentThread();
	}

	void endApply() {
		pendingDescriptor = null;
		applyingThread = null;
		batch.clear();
	}

	void put(RocksDatabase.Table table, byte[] key, int keyOffset, int keyLength,
			 byte[] value, int valueOffset, int valueLength) throws RocksDBException {
		if (isApplying())
			table.put(batch, key, keyOffset, keyLength, value, valueOffset, valueLength);
		else
			table.put(writeOptions, key, keyOffset, keyLength, value, valueOffset, valueLength);
	}

	void delete(RocksDatabase.Table table, byte[] key) throws RocksDBException {
		if (isApplying())
			table.delete(batch, key);
		else
			table.delete(writeOptions, key);
	}

	// --- 终局回滚 tid 持久化屏障（按单调 seq 保序存储在 meta CF，跨重启与快照确定性一致） ---

	static byte[] abortedOrderKey(long seq) {
		var out = new byte[9];
		out[0] = ABORTED_ORDER_PREFIX;
		ByteBuffer.longBeHandler.set(out, 1, seq);
		return out;
	}

	void putAbortedTidOrder(long seq, long tid) throws RocksDBException {
		var k = abortedOrderKey(seq);
		var v = new byte[8];
		ByteBuffer.longBeHandler.set(v, 0, tid);
		put(meta, k, 0, k.length, v, 0, v.length);
	}

	void deleteAbortedTidOrder(long seq) throws RocksDBException {
		delete(meta, abortedOrderKey(seq));
	}

	// --- 迁移期间脏键追踪（仅存 key，无 value、无 seq/watermark/generation） ---

	static byte[] dirtyKeyBytes(Binary key) {
		var out = new byte[1 + key.size()];
		out[0] = DIRTY_KEY_PREFIX;
		System.arraycopy(key.bytesUnsafe(), key.getOffset(), out, 1, key.size());
		return out;
	}

	static @Nullable Binary decodeDirtyKey(byte[] raw) {
		if (raw.length < 1 || raw[0] != DIRTY_KEY_PREFIX)
			return null;
		return new Binary(raw, 1, raw.length - 1);
	}

	void markDirtyKey(Binary key) throws RocksDBException {
		var dk = dirtyKeyBytes(key);
		put(meta, dk, 0, dk.length, ByteBuffer.Empty, 0, 0);
	}

	void clearDirtyKeys() throws RocksDBException {
		// 半开区间覆盖空业务键和任意二进制后缀，保留相邻的描述符和回滚记录。
		var first = new byte[]{DIRTY_KEY_PREFIX};
		var last = new byte[]{(byte)(DIRTY_KEY_PREFIX + 1)};
		if (isApplying())
			batch.getWriteBatch().deleteRange(meta.getCfHandle(), first, last);
		else
			meta.deleteRange(writeOptions, first, last);
	}

	/** 清空 data 列族全部记录（用于 IMPORTING 遇到更高 sourceTerm 重导，或 Move 收尾清源桶）。 */
	void clearAllData() throws RocksDBException {
		try (var it = data.iterator()) {
			it.seekToFirst();
			deleteToEnd(it);
		}
	}

	void deleteFromKey(Binary startKey) throws RocksDBException {
		try (var it = data.iterator()) {
			it.seek(startKey.copyIf());
			deleteToEnd(it);
		}
	}

	void deleteToEnd(RocksIterator it) throws RocksDBException {
		if (!RocksDatabase.isValidOrThrow(it))
			return;
		var first = it.key();
		it.seekToLast();
		if (!RocksDatabase.isValidOrThrow(it))
			return;
		var last = it.key();
		last = Arrays.copyOf(last, last.length + 1);
		if (isApplying())
			batch.getWriteBatch().deleteRange(data.getCfHandle(), first, last);
		else
			data.deleteRange(writeOptions, first, last);
	}

	public @Nullable Binary get(Binary key) throws RocksDBException {
		var value = data.get(key.bytesUnsafe(), key.getOffset(), key.size());
		return null == value ? null : new Binary(value);
	}

	public boolean inBucket(BBucketMeta.Data bucketMeta, Binary key) {
		return key.compareTo(bucketMeta.getKeyFirst()) >= 0
				&& (bucketMeta.getKeyLast().size() == 0 || key.compareTo(bucketMeta.getKeyLast()) < 0);
	}

	public boolean inBucket(BBucketMeta.Data bucketMeta, String databaseName, String tableName, Binary key) {
		return databaseName.equals(bucketMeta.getDatabaseName())
				&& tableName.equals(bucketMeta.getTableName())
				&& inBucket(bucketMeta, key);
	}

	public void close() {
		try (db; batch) {
			// 逆序关闭，Batch 失败时仍关闭数据库并保留两者的异常。
		}
	}
}
