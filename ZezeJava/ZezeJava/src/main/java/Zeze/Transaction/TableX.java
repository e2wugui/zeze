package Zeze.Transaction;

import java.util.Objects;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.function.Supplier;

import Zeze.Application;
import Zeze.Component.AutoKey;
import Zeze.Net.Binary;
import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.SQLStatement;
import Zeze.Services.GlobalCacheManager.Reduce;
import Zeze.Services.GlobalCacheManagerConst;
import Zeze.Util.KVNotNull;
import Zeze.Util.OutObject;
import Zeze.Util.Random;
import Zeze.Util.ZezeCounter;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.jspecify.annotations.Nullable;

import static Zeze.Services.GlobalCacheManagerConst.StateInvalid;
import static Zeze.Services.GlobalCacheManagerConst.StateModify;
import static Zeze.Services.GlobalCacheManagerConst.StateRemoved;
import static Zeze.Services.GlobalCacheManagerConst.StateShare;

import Zeze.Schemas.RelationalTable;

/**
 * 强类型泛型表：管理记录缓存（TableCache）与后台 Storage，
 * 提供事务内 CRUD、GCM 降级处理与各类遍历接口。
 */
public abstract class TableX<K extends Comparable<K>, V extends Bean> extends Table {
	private static final Logger logger = LogManager.getLogger(TableX.class);
	private static final boolean isTraceEnabled = logger.isTraceEnabled();

	private @Nullable AutoKey autoKey;
	private volatile @Nullable TableCache<K, V> cache;
	private volatile @Nullable Storage<K, V> storage;
	private Database.@Nullable Table oldTable;

	public TableX(int id, String name) {
		super(id, name);
	}

	public TableX(int id, String name, @Nullable String suffix) {
		super(id, name, suffix);
	}

	public @Nullable TableCache<K, V> getCache() {
		return cache;
	}

	final TableCache<K, V> requireCache() {
		var c = cache;
		if (c == null)
			throw new IllegalStateException("table cache not opened: " + getName());
		return c;
	}

	public final AutoKey getAutoKey() {
		var autoKey = this.autoKey;
		if (autoKey == null)
			throw new IllegalStateException("no autokey for table: " + getName());
		return autoKey;
	}

	public final @Nullable Storage<K, V> internalGetStorageForTestOnly(String IAmSure) {
		if (!IAmSure.equals("IKnownWhatIAmDoing"))
			throw new IllegalArgumentException();
		return storage;
	}

	@Override
	final @Nullable Storage<K, V> getStorage() {
		return storage;
	}

	@Override
	final Database.@Nullable Table getOldTable() {
		return oldTable;
	}

	public int keyOffsetInRawKey() {
		var s = storage;
		return s != null ? s.getDatabaseTable().keyOffsetInRawKey() : 0;
	}

	public final int getCacheSize() {
		var c = cache;
		return c != null ? (int)c.size() : 0;
	}

	private Database.Table requireDatabaseTable() {
		var s = storage;
		if (s == null)
			throw new IllegalStateException("storage is not open");
		return s.getDatabaseTable();
	}

	final @Nullable V findInStorage(K key) {
		ZezeCounter.instance.tableCounter(getId(), ZezeCounter.TableMetric.STORAGE_GET).increment();
		return requireDatabaseTable().find(this, key);
	}

	private void migrateOldRecord(Storage<K, V> destination, K key, V value) {
		var target = destination.getDatabaseTable();
		try (var transaction = target.getDatabase().beginTransaction()) {
			try {
				if (isRelationalMapping() && target.getDatabase() instanceof DatabaseRelationalMapping) {
					var sqlValue = encodeSqlValue(value);
					assert sqlValue != null;
					target.replace(transaction, encodeSqlKey(key), sqlValue);
				} else
					target.replace(transaction, encodeKey(key), ByteBuffer.encode(value));
				transaction.commit();
			} catch (Throwable failure) {
				try {
					transaction.rollback();
				} catch (Throwable rollbackFailure) {
					if (failure != rollbackFailure)
						failure.addSuppressed(rollbackFailure);
				}
				throw failure;
			}
		} catch (Exception e) {
			throw new RuntimeException("migrate old record failed: " + this + " " + key, e);
		}
	}

	public @Nullable Supplier<ArrayList<TableX<K, V>>> getSimulateTables; // only for temp debug

	private void verifyGlobalRecordState(K key, boolean isModify) { // only for temp debug
		var getSimulateTables = this.getSimulateTables;
		if (getSimulateTables == null)
			return;

		var checkState = isModify ? StateInvalid : StateShare;
		for (var table : getSimulateTables.get()) {
			var c = table.cache;
			if (table == this || c == null)
				continue; // skip self
			var r = c.get(key);
			int rs;
			if (r != null && (rs = r.getState()) > checkState && rs != StateRemoved) {
				logger.error("VerifyGlobalRecordState failed: serverId={}/{}, table={}, key={}, state={}, isModify={}",
					getZeze().getConfig().getServerId(), table.getZeze().getConfig().getServerId(),
					getName(), key, rs, isModify, new AssertionError());
				LogManager.shutdown();
				Runtime.getRuntime().halt(-1);
			}
		}
	}

	/**
	 * 无竞争时直接拿 fairLock（热路径零额外开销）；若发生竞争，对端可能正持 fairLock 等 Acquire(tkey)，
	 * 先释放当前事务中违规的后缀锁再阻塞，避免跨进程三方死锁。
	 */
	private void enterFairLockInOrder(Record r, TableKey tkey) {
		if (r.tryEnterFairLock())
			return;
		if (hasGlobalAgent()) {
			var txn = Transaction.getCurrent();
			if (txn != null && txn.isRunning())
				txn.unlockHoldLocksAfter(tkey, r.getState() == StateInvalid);
		}
		r.enterFairLock(); // 对同一个记录，不允许重入。
	}

	private AtomicTupleRecord<K, V> load(K key) {
		var tkey = new TableKey(getId(), key);
		while (true) {
			var r = requireCache().getOrAdd(key, () -> new Record1<>(this, key, null));
			enterFairLockInOrder(r, tkey);
			V strongRef = null;
			try {
				if (r.getState() == StateRemoved)
					continue; // 正在被删除，重新 GetOrAdd 一次。以后 _lock_check_ 里面会再次检查这个状态。

				if (r.getState() == StateShare
					|| r.getState() == StateModify) {
					var beforeTimestamp = r.getTimestamp(); // read timestamp before read value。see Record1.Commit
					strongRef = r.loadValue();
					if (storage != null)
						ZezeCounter.instance.tableCounter(getId(), ZezeCounter.TableMetric.CACHE_GET).increment();
					return new AtomicTupleRecord<>(r, strongRef, beforeTimestamp);
				}

				if (hasGlobalAgent()) {
					var txn = Transaction.getCurrent();
					if (txn != null && txn.isRunning() && txn.unlockHoldLocksAfter(tkey, true)) {
						// 即将向 GCM 发起 Acquire(tkey)，已释放 >= tkey 的本地锁，退出 fairLock 后重入，
						// 维持跨进程 TableKey 全局锁序，同时让可能等待本记录的 Reduce(tkey) 立即完成。
						continue;
					}
				}

				var acquire = r.acquire(StateShare, false, false);
				//noinspection DataFlowIssue
				var acquiredState = acquire.resultState();
				if (!acquire.isSuccess() || (acquiredState != StateShare && acquiredState != StateModify)) {
					r.setState(StateInvalid);
					var msg = "Acquire Failed (Redo): " + r + ", code=" + acquire.resultCode()
							+ ", state=" + acquiredState;
					var txn = Transaction.getCurrent();
					if (txn == null || txn.isCompleted())
						throw new GoBackZeze(msg);
					txn.throwRedoAndReleaseLock(getId(), msg, null);
				}
				r.setState(acquiredState);
				try {
					verifyGlobalRecordState(key, r.getState() == StateModify);

					r.setTimestamp(Record.getNextTimestamp());
					r.setFreshAcquire();
					var beforeTimestamp = r.getTimestamp();

					var storage = this.storage;
					if (storage != null) {
						// 先读脏值快照再判脏（防无锁清脏交错丢数据）；Invalid+dirty 记录也不得被旧 storage 覆盖。
						//noinspection unchecked
						var dirtyValue = (V)r.getDirtyValue();
						if (dirtyValue != null) {
							strongRef = dirtyValue;
						} else if (!r.getDirty()) {
							strongRef = findInStorage(key);
							// 删除记录时须同步删除 oldTable（见 Checkpoint.FlushBatch.writeTo），否则会再次读出。
							if (strongRef == null && oldTable != null) {
								var old = oldTable.find(this, key);
								if (old != null) {
									// 读路径同步迁移至新主库且不标脏，避免孤立脏记录滞留。
									migrateOldRecord(storage, key, old);
									strongRef = old;
								}
							}
							if (strongRef != null)
								strongRef.initRootInfo(r.createRootInfoIfNeed(tkey), null);
							r.setSoftValue(strongRef);
						}
					}
					if (isTraceEnabled)
						logger.trace("Load {}", r);
					return new AtomicTupleRecord<>(r, strongRef, beforeTimestamp);
				} catch (Throwable e) { // rethrow
					if (!r.getDirty())
						requireCache().remove(key, r);
					throw e;
				}
			} finally {
				r.exitFairLock();
			}
		}
	}

	@Override
	public final void reduceShare(Reduce rpc, ByteBuffer bbKey) {
		var fresh = rpc.getResultCode();
		rpc.setResultCode(0);
		rpc.Result.globalKey = rpc.Argument.globalKey;
		rpc.Result.state = rpc.Argument.state;
		if (isTraceEnabled)
			logger.trace("reduceShare NewState={}", rpc);

		K key = decodeKey(bbKey);
		var lockey = getZeze().getLocks().get(new TableKey(getId(), key));
		lockey.enterWriteLock();
		try {
			var r = requireCache().get(key);
			if (isTraceEnabled)
				logger.trace("reduceShare NewState={} {}", rpc.Argument.state, r);
			if (r == null) {
				if (isTraceEnabled)
					logger.trace("reduceShare SendResult 1 r=null");
				rpc.Result.state = StateInvalid;
				rpc.SendResultCode(GlobalCacheManagerConst.ReduceShareAlreadyIsInvalid);
				return;
			}
			r.enterFairLock();
			rpc.Result.state = GlobalCacheManagerConst.StateReduceException; // default error state
			try {
				if (fresh != GlobalCacheManagerConst.AcquireFreshSource && r.isFreshAcquire()) {
					if (isTraceEnabled)
						logger.trace("reduceShare SendResult fresh {}", r);
					rpc.Result.state = GlobalCacheManagerConst.StateReduceErrorFreshAcquire;
					return;
				}
				r.setNotFresh(); // 被降级不再新鲜。
				switch (r.getState()) {
				case StateRemoved: // impossible! safe only.
				case StateInvalid:
					rpc.Result.reducedTid = r.getTid();
					r.setTid(null);
					rpc.setResultCode(GlobalCacheManagerConst.ReduceShareAlreadyIsInvalid);
					if (!r.getDirty()) {
						if (isTraceEnabled)
							logger.trace("reduceShare SendResult 2 {}", r);
						rpc.Result.state = StateInvalid; // 必须最后修改结果状态，因为send in finally
						return;
					}
					break;
				case StateShare:
					rpc.Result.reducedTid = r.getTid();
					r.setTid(null);
					rpc.setResultCode(GlobalCacheManagerConst.ReduceShareAlreadyIsShare);
					if (!r.getDirty()) {
						if (isTraceEnabled)
							logger.trace("reduceShare SendResult 3 {}", r);
						rpc.Result.state = StateShare; // 必须最后修改结果状态，因为send in finally
						return;
					}
					break;
				case StateModify:
					r.setState(StateShare); // 马上修改状态。事务如果要写会再次请求提升(Acquire)。
					rpc.Result.reducedTid = r.getTid();
					r.setTid(null);
					if (!r.getDirty()) {
						if (isTraceEnabled)
							logger.trace("reduceShare SendResult * {}", r);
						rpc.Result.state = StateShare; // 必须最后修改结果状态，因为send in finally
						return;
					}
					break;
				}
				flushWhenReduce(r);
				if (isTraceEnabled)
					logger.trace("reduceShare SendResult 4 {}", r);
				rpc.Result.state = StateShare; // 必须最后修改结果状态，因为send in finally
			} finally {
				try {
					rpc.SendResult(); // send in finally
				} finally {
					r.exitFairLock();
				}
			}
		} finally {
			lockey.exitWriteLock();
		}
	}

	private void flushWhenReduce(Record r) {
		switch (getZeze().getConfig().getCheckpointMode()) {
		case Immediately:
			break;

		case Table: {
			var checkpoint = getZeze().getCheckpoint();
			if (checkpoint == null)
				// 检查点已停时无法保证降级前落库，抛错使 Reduce 返回 StateReduceException 避免跨进程丢更新。
				throw new IllegalStateException("flushWhenReduce: checkpoint stopped. table="
					+ getName() + ", record=" + r);
			RelativeRecordSet.flushWhenReduce(r, checkpoint);
			break;
		}
		}
	}

	@Override
	public final void reduceInvalid(Reduce rpc, ByteBuffer bbKey) {
		var fresh = rpc.getResultCode();
		rpc.setResultCode(0);
		rpc.Result.globalKey = rpc.Argument.globalKey;
		rpc.Result.state = rpc.Argument.state;

		K key = decodeKey(bbKey);
		var lockey = getZeze().getLocks().get(new TableKey(getId(), key));
		var timeBegin = System.nanoTime();
		lockey.enterWriteLock();
		var timeNs = System.nanoTime() - timeBegin;
		if (timeNs >= 3_000_000_000L) {
			logger.warn("reduceInvalid wait lockey write lock too long! table={}, key={}, time={}ms",
				getName(), key, timeNs / 1_000_000);
		}
		try {
			var r = requireCache().get(key);
			if (isTraceEnabled)
				logger.trace("reduceInvalid NewState={} {}", rpc.Argument.state, r);
			if (r == null) {
				rpc.Result.state = StateInvalid;
				if (isTraceEnabled)
					logger.trace("reduceInvalid SendResult 1 r=null");
				rpc.SendResultCode(GlobalCacheManagerConst.ReduceInvalidAlreadyIsInvalid);
				return;
			}
			timeBegin = System.nanoTime();
			r.enterFairLock();
			timeNs = System.nanoTime() - timeBegin;
			if (timeNs >= 3_000_000_000L) {
				logger.warn("reduceInvalid wait record lock too long! table={}, key={}, time={}ms",
					getName(), key, timeNs / 1_000_000);
			}
			rpc.Result.state = GlobalCacheManagerConst.StateReduceException; // default error state
			try {
				if (fresh != GlobalCacheManagerConst.AcquireFreshSource && r.isFreshAcquire()) {
					if (isTraceEnabled)
						logger.trace("reduceInvalid SendResult fresh {}", r);
					rpc.Result.state = GlobalCacheManagerConst.StateReduceErrorFreshAcquire;
					return;
				}
				r.setNotFresh(); // 被降级不再新鲜。
				switch (r.getState()) {
				case StateRemoved: // impossible! safe only.
				case StateInvalid:
					rpc.Result.reducedTid = r.getTid();
					r.setTid(null);
					rpc.setResultCode(GlobalCacheManagerConst.ReduceInvalidAlreadyIsInvalid);
					if (!r.getDirty()) {
						if (isTraceEnabled)
							logger.trace("reduceInvalid SendResult 2 {}", r);
						rpc.Result.state = StateInvalid; // 必须最后修改结果状态，因为send in finally
						return;
					}
					break;
				case StateShare:
					r.setState(StateInvalid);
					rpc.Result.reducedTid = r.getTid();
					r.setTid(null);
					ZezeCounter.instance.tableCounter(getId(), ZezeCounter.TableMetric.REDUCE_INVALID).increment();
					// 不删除记录，让TableCache.CleanNow处理。
					if (!r.getDirty()) {
						if (isTraceEnabled)
							logger.trace("reduceInvalid SendResult 3 {}", r);
						rpc.Result.state = StateInvalid; // 必须最后修改结果状态，因为send in finally
						return;
					}
					break;
				case StateModify:
					r.setState(StateInvalid);
					rpc.Result.reducedTid = r.getTid();
					r.setTid(null);
					ZezeCounter.instance.tableCounter(getId(), ZezeCounter.TableMetric.REDUCE_INVALID).increment();
					if (!r.getDirty()) {
						if (isTraceEnabled)
							logger.trace("reduceInvalid SendResult * {}", r);
						rpc.Result.state = StateInvalid; // 必须最后修改结果状态，因为send in finally
						return;
					}
					break;
				}
				flushWhenReduce(r);
				if (isTraceEnabled)
					logger.trace("reduceInvalid SendResult 4 {}", r);
				rpc.Result.state = StateInvalid; // 必须最后修改结果状态，因为send in finally
			} finally {
				try {
					rpc.SendResult(); // send in finally
				} finally {
					r.exitFairLock();
				}
			}
		} finally {
			lockey.exitWriteLock();
		}
	}

	public final Binary encodeGlobalKey(K key) {
		var bbKey = encodeKey(key);
		var bb = ByteBuffer.Allocate(4 + bbKey.size());
		bb.WriteInt4(getId());
		bb.Append(bbKey.Bytes, bbKey.ReadIndex, bbKey.size());
		return new Binary(bb);
	}

	@Override
	final void reduceInvalidAllLocalOnly(int GlobalCacheManagerHashIndex) {
		var globalAgent = getZeze().getGlobalAgent();
		var locks = getZeze().getLocks();
		// 第一轮parallelStream的多个worker会并发add拿锁失败的记录，必须线程安全。
		var remain = Collections.synchronizedList(new ArrayList<KVNotNull<Lockey, Record1<K, V>>>(requireCache().getDataMap().size()));
		logger.info("ReduceInvalidAllLocalOnly Table={} CacheSize={}", getName(), requireCache().getDataMap().size());
		// 专用 dbIo 池执行阻塞 reduce/flush，避免占用 commonPool。
		Zeze.Util.Task.runInDbIoPool(() -> requireCache().getDataMap().entrySet().parallelStream().forEach((e) -> {
			var k = e.getKey();
			var v = e.getValue();
			if (Objects.requireNonNull(globalAgent).getGlobalCacheManagerHashIndex(encodeGlobalKey(k)) == GlobalCacheManagerHashIndex) {
				var lockey = locks.get(new TableKey(getId(), k));
				if (lockey.tryEnterWriteLock(0)) {
					try {
						if (v.tryEnterFairLock()) {
							try {
								// 遍历快照取得记录后，驱逐可能已将其从缓存摘除。
								if (v.getState() == StateRemoved)
									return;
								v.setState(StateInvalid);
								// 脏记录须先落库再降级，避免 GCM 放权后本进程后续 checkpoint 覆盖其他进程的写入。
								if (v.getDirty())
									flushWhenReduce(v);
							} finally {
								v.exitFairLock();
							}
						} else {
							remain.add(KVNotNull.create(lockey, v));
						}
					} finally {
						lockey.exitWriteLock();
					}
				} else {
					remain.add(KVNotNull.create(lockey, v));
				}
			}
		}));

		if (!remain.isEmpty()) {
			logger.info("ReduceInvalidAllLocalOnly Table={} Remain={}", getName(), remain.size());
			Zeze.Util.Task.runInDbIoPool(() -> remain.parallelStream().forEach((e) -> {
				var k = e.getKey();
				k.enterWriteLock();
				try {
					var v = e.getValue();
					v.enterFairLock();
					try {
						if (v.getState() == StateRemoved)
							return;
						v.setState(StateInvalid);
						// 同上：脏记录先落库再降级。
						if (v.getDirty())
							flushWhenReduce(v);
					} finally {
						v.exitFairLock();
					}
				} finally {
					k.exitWriteLock();
				}
			}));
		}
	}

	// 读入口在冷路径检查键长，写入口在顶部检查（防 remove 后同事务写回）；remove/walk 不检查以支持清理存量超长键。
	final void checkKeyLength(K key) {
		Database.checkKvKeyLength(getName(), encodeKey(key));
	}

	public final @Nullable V get(K key) {
		var currentT = Transaction.getCurrent();
		if (currentT == null)
			throw new IllegalStateException("no current transaction. table=" + getName());
		//noinspection ConstantValue
		if (key == null)
			throw new IllegalArgumentException("key is null");

		var tkey = new TableKey(getId(), key);
		var cr = currentT.getRecordAccessed(tkey);
		if (cr != null) {
			@SuppressWarnings("unchecked")
			var r = (V)cr.newestValue();
			return r;
		}

		checkKeyLength(key);
		var r = load(key);
		var v = r.strongRef();
		currentT.addRecordAccessed(r.record().createRootInfoIfNeed(tkey),
			new RecordAccessed(r),
			v == null && isMemory());
		return v;
	}

	public final boolean contains(K key) {
		return get(key) != null;
	}

	public final V getOrAdd(K key) {
		return getOrAdd(key, null);
	}

	public final V getOrAdd(K key, @Nullable OutObject<Boolean> isAdd) {
		var currentT = Transaction.getCurrent();
		if (currentT == null)
			throw new IllegalStateException("no current transaction. table=" + getName());
		//noinspection ConstantValue
		if (key == null)
			throw new IllegalArgumentException("key is null");

		checkKeyLength(key);
		var tkey = new TableKey(getId(), key);
		var cr = currentT.getRecordAccessed(tkey);
		if (cr != null) {
			@SuppressWarnings("unchecked")
			V crv = (V)cr.newestValue();
			if (crv != null) {
				if (isAdd != null)
					isAdd.value = false;
				return crv;
			}
			// add
		} else {
			var r = load(key);
			cr = new RecordAccessed(r);
			var v = r.strongRef();
			currentT.addRecordAccessed(r.record().createRootInfoIfNeed(tkey), cr, v == null && isMemory());
			if (v != null) {
				if (isAdd != null)
					isAdd.value = false;
				return v;
			}
			// add
		}
		if (isAdd != null)
			isAdd.value = true;
		V add = newValue();
		add.initRootInfoWithRedo(cr.atomicTupleRecord.record().createRootInfoIfNeed(tkey), null);
		cr.put(currentT, add);
		return add;
	}

	public final boolean tryAdd(K key, V value) {
		//noinspection ConstantValue
		if (value == null)
			throw new IllegalArgumentException("value is null");
		checkKeyLength(key);
		if (get(key) != null)
			return false;

		var currentT = Transaction.getCurrent();
		if (currentT == null)
			throw new IllegalStateException("no current transaction. table=" + getName());

		var tkey = new TableKey(getId(), key);
		var cr = currentT.getRecordAccessed(tkey);
		//noinspection DataFlowIssue
		value.initRootInfoWithRedo(cr.atomicTupleRecord.record().createRootInfoIfNeed(tkey), null);
		cr.put(currentT, value);
		return true;
	}

	public final void insert(K key, V value) {
		if (!tryAdd(key, value)) {
			throw new IllegalArgumentException(String.format("table:%s insert key:%s exists",
				getClass().getName(), key));
		}
	}

	public final void put(K key, V value) {
		var currentT = Transaction.getCurrent();
		if (currentT == null)
			throw new IllegalStateException("no current transaction. table=" + getName());
		//noinspection ConstantValue
		if (key == null)
			throw new IllegalArgumentException("key is null");
		//noinspection ConstantValue
		if (value == null)
			throw new IllegalArgumentException("value is null");

		checkKeyLength(key);
		var tkey = new TableKey(getId(), key);
		var cr = currentT.getRecordAccessed(tkey);
		if (cr == null) {
			var r = load(key);
			cr = new RecordAccessed(r);
			currentT.addRecordAccessed(r.record().createRootInfoIfNeed(tkey), cr, r.strongRef() == null && isMemory());
		}
		value.initRootInfoWithRedo(cr.atomicTupleRecord.record().createRootInfoIfNeed(tkey), null);
		cr.put(currentT, value);
	}

	@Override
	public void removeEncodedKey(Binary encodedKey) {
		var key = decodeKey(ByteBuffer.Wrap(encodedKey));
		remove(key);
	}

	// 逻辑几乎和Put一样，故意保持独立实现。
	public final void remove(K key) {
		var currentT = Transaction.getCurrent();
		if (currentT == null)
			throw new IllegalStateException("no current transaction. table=" + getName());
		//noinspection ConstantValue
		if (key == null)
			throw new IllegalArgumentException("key is null");

		var tkey = new TableKey(getId(), key);
		var cr = currentT.getRecordAccessed(tkey);
		if (cr != null) {
			cr.put(currentT, null);
			return;
		}

		var r = load(key);
		cr = new RecordAccessed(r);
		currentT.addRecordAccessed(r.record().createRootInfoIfNeed(tkey), cr, r.strongRef() == null && isMemory());
		cr.put(currentT, null);
	}

	@Override
	public final Storage<?, ?> open(Application app, Database database) {
		if (cache != null)
			throw new IllegalStateException("table has opened: " + getName());

		setZeze(app);
		setDatabase(database);

		if (isAutoKey())
			autoKey = app.getAutoKey(getName());

		setTableConf(app.getConfig().getTableConf(getConfigName()));
		cache = new TableCache<>(app, this);
		//noinspection DataFlowIssue
		relationalTable = isRelationalMapping() ? getZeze().getSchemas().newRelationalTable(getZeze(), this) : null;
		var openedStorage = new Storage<>(this, database, getName());
		storage = openedStorage;
		oldTable = !isMemory() && getTableConf().getDatabaseOldMode() == 1
			? app.getDatabase(getTableConf().getDatabaseOldName()).openTable(getName(), getId()) : null;
		return openedStorage;
	}

	/** 动态表可使用模板配置；数据库选择与表运行配置须来自同一配置名。 */
	protected String getConfigName() {
		return getName();
	}

	@Override
	final void close() {
		var s = storage;
		if (s != null) {
			s.close();
			storage = null;
		}
		var c = cache;
		if (c != null) {
			c.close();
			cache = null;
		}
	}

	/** SQL key 编码；格式选择和批次组合由 Checkpoint 负责。 */
	final SQLStatement encodeSqlKey(Object key) {
		var sqlKey = new SQLStatement();
		encodeKeySQLStatement(sqlKey, key);
		return sqlKey;
	}

	/** SQL value 的实际编码操作；不查询表配置，不经过通用 value 分发。 */
	static @Nullable SQLStatement encodeSqlValue(@Nullable Bean value) {
		if (value == null)
			return null;
		var sqlValue = new SQLStatement();
		value.encodeSQLStatement(new ArrayList<>(), sqlValue);
		return sqlValue;
	}

	/** KV 存储使用的二进制 value 编码；null 表示删除。 */
	static @Nullable ByteBuffer encodeValue(@Nullable Bean value) {
		return value != null ? ByteBuffer.encode(value) : null;
	}

	// Key 都是简单变量，系列化方法都不一样，需要生成。
	public abstract ByteBuffer encodeKey(K key);

	@Override
	public ByteBuffer encodeKey(Object key) {
		//noinspection unchecked
		return encodeKey((K)key);
	}

	public K decodeKey(byte[] bytes) {
		int keyOffset = keyOffsetInRawKey();
		return decodeKey(ByteBuffer.Wrap(bytes, keyOffset, bytes.length - keyOffset));
	}

	@Override
	public abstract K decodeKey(ByteBuffer bb);

	public abstract K decodeKeyResultSet(ResultSet rs) throws SQLException;

	public abstract void encodeKeySQLStatement(SQLStatement st, K _v_);

	private @Nullable RelationalTable relationalTable;

	@Override
	public @Nullable RelationalTable getRelationalTable() {
		return relationalTable;
	}

	public void encodeKeySQLStatement(SQLStatement st, Object _v_) {
		//noinspection unchecked
		encodeKeySQLStatement(st, (K)_v_);
	}

	public final void delayRemove(K key) {
		getZeze().getDelayRemove().remove(this, key);
	}

	@Override
	public abstract V newValue();

	/**
	 * 解码系列化的数据到对象。
	 *
	 * @param bb bean encoded data
	 * @return Value
	 */
	public final V decodeValue(ByteBuffer bb) {
		V value = newValue();
		value.decode(bb);
		return value;
	}

	public final V decodeValue(byte[] bytes) {
		return decodeValue(ByteBuffer.Wrap(bytes));
	}

	public long getDatabaseSize() {
		var storage = this.storage;
		if (storage == null)
			throw new IllegalStateException("storage is not open");
		return storage.getDatabaseTable().getSize();
	}

	public long getDatabaseSizeApproximation() {
		var storage = this.storage;
		if (storage == null)
			throw new IllegalStateException("storage is not open");
		return storage.getDatabaseTable().getSizeApproximation();
	}

	public final @Nullable K walk(@Nullable K exclusiveStartKey, int proposeLimit,
								  TableWalkHandle<K, V> callback) throws Exception {
		if (Transaction.getCurrent() != null)
			throw new IllegalStateException("must be called without transaction");
		var storage = this.storage;
		if (storage == null)
			throw new IllegalStateException("storage is not open");
		return storage.getDatabaseTable().walk(this, exclusiveStartKey, proposeLimit, callback);
	}

	public final @Nullable K walkDesc(@Nullable K exclusiveStartKey, int proposeLimit,
									  TableWalkHandle<K, V> callback) throws Exception {
		if (Transaction.getCurrent() != null)
			throw new IllegalStateException("must be called without transaction");
		var storage = this.storage;
		if (storage == null)
			throw new IllegalStateException("storage is not open");
		return storage.getDatabaseTable().walkDesc(this, exclusiveStartKey, proposeLimit, callback);
	}

	public final @Nullable K walkKey(@Nullable K exclusiveStartKey, int proposeLimit,
									 TableWalkKey<K> callback) throws Exception {
		if (Transaction.getCurrent() != null)
			throw new IllegalStateException("must be called without transaction");
		var storage = this.storage;
		if (storage == null)
			throw new IllegalStateException("storage is not open");
		return storage.getDatabaseTable().walkKey(this, exclusiveStartKey, proposeLimit, callback);
	}

	public final @Nullable K walkKeyDesc(@Nullable K exclusiveStartKey, int proposeLimit,
										 TableWalkKey<K> callback) throws Exception {
		if (Transaction.getCurrent() != null)
			throw new IllegalStateException("must be called without transaction");
		var storage = this.storage;
		if (storage == null)
			throw new IllegalStateException("storage is not open");
		return storage.getDatabaseTable().walkKeyDesc(this, exclusiveStartKey, proposeLimit, callback);
	}

	/**
	 * 事务外调用
	 * 从后端枚举已落库的键，按本地缓存状态补充值和过滤尚未落库的删除。
	 * 缓存写锁繁忙时可读取最近一次落库的完整值。锁只保护取值和拷贝，回调在锁外执行。
	 * 尚未落库的新增记录不在枚举范围。
	 *
	 * @param callback walk callback
	 * @return count
	 */
	public final long walk(TableWalkHandle<K, V> callback) throws Exception {
		if (Transaction.getCurrent() != null)
			throw new IllegalStateException("must be called without transaction");
		var storage = this.storage;
		if (storage == null)
			throw new IllegalStateException("storage is not open");
		return storage.getDatabaseTable().walk(this, callback);
	}

	public final long walkDesc(TableWalkHandle<K, V> callback) throws Exception {
		if (Transaction.getCurrent() != null)
			throw new IllegalStateException("must be called without transaction");
		var storage = this.storage;
		if (storage == null)
			throw new IllegalStateException("storage is not open");
		return storage.getDatabaseTable().walkDesc(this, callback);
	}

	public final long walkKey(TableWalkKey<K> callback) throws Exception {
		if (Transaction.getCurrent() != null)
			throw new IllegalStateException("must be called without transaction");
		var storage = this.storage;
		if (storage == null)
			throw new IllegalStateException("storage is not open");
		return storage.getDatabaseTable().walkKey(this, callback);
	}

	public final long walkKeyDesc(TableWalkKey<K> callback) throws Exception {
		if (Transaction.getCurrent() != null)
			throw new IllegalStateException("must be called without transaction");
		var storage = this.storage;
		if (storage == null)
			throw new IllegalStateException("storage is not open");
		return storage.getDatabaseTable().walkKeyDesc(this, callback);
	}

	public final long walkCacheKey(TableWalkKey<K> callback) throws Exception {
		return requireCache().walkKey(callback);
	}

	/**
	 * 遍历数据库中的表。看不到本地缓存中的数据。
	 * 【并发】后台数据库处理并发。
	 *
	 * @param callback walk callback
	 * @return count
	 */
	public final long walkDatabaseRaw(TableWalkHandleRaw callback) throws Exception {
		var storage = this.storage;
		if (storage == null)
			throw new IllegalStateException("storage is not open");
		if (storage.getDatabaseTable() instanceof Database.AbstractKVTable)
			return ((Database.AbstractKVTable)storage.getDatabaseTable()).walk(callback);
		throw new UnsupportedOperationException("Not A KV Table.");
	}

	public final long walkDatabaseRawDesc(TableWalkHandleRaw callback) throws Exception {
		var storage = this.storage;
		if (storage == null)
			throw new IllegalStateException("storage is not open");
		if (storage.getDatabaseTable() instanceof Database.AbstractKVTable)
			return ((Database.AbstractKVTable)storage.getDatabaseTable()).walkDesc(callback);
		throw new UnsupportedOperationException("Not A KV Table.");
	}

	public final long walkDatabaseRawKey(TableWalkKeyRaw callback) throws Exception {
		var storage = this.storage;
		if (storage == null)
			throw new IllegalStateException("storage is not open");
		if (storage.getDatabaseTable() instanceof Database.AbstractKVTable)
			return ((Database.AbstractKVTable)storage.getDatabaseTable()).walkKey(callback);
		throw new UnsupportedOperationException("Not A KV Table.");
	}

	public final long walkDatabaseRawKeyDesc(TableWalkKeyRaw callback) throws Exception {
		var storage = this.storage;
		if (storage == null)
			throw new IllegalStateException("storage is not open");
		if (storage.getDatabaseTable() instanceof Database.AbstractKVTable)
			return ((Database.AbstractKVTable)storage.getDatabaseTable()).walkKeyDesc(callback);
		throw new UnsupportedOperationException("Not A KV Table.");
	}

	public final @Nullable ByteBuffer walkDatabaseRaw(@Nullable ByteBuffer exclusiveStartKey, int proposeLimit,
													  TableWalkHandleRaw callback) throws Exception {
		if (exclusiveStartKey != null)
			Database.checkKvKeyLengthForLegacyAccess(getName(), exclusiveStartKey);
		var storage = this.storage;
		if (storage == null)
			throw new IllegalStateException("storage is not open");
		if (storage.getDatabaseTable() instanceof Database.AbstractKVTable)
			return ((Database.AbstractKVTable)storage.getDatabaseTable()).walk(
				exclusiveStartKey, proposeLimit, callback);
		throw new UnsupportedOperationException("Not A KV Table.");
	}

	public final @Nullable ByteBuffer walkDatabaseRawDesc(@Nullable ByteBuffer exclusiveStartKey, int proposeLimit,
														  TableWalkHandleRaw callback) throws Exception {
		if (exclusiveStartKey != null)
			Database.checkKvKeyLengthForLegacyAccess(getName(), exclusiveStartKey);
		var storage = this.storage;
		if (storage == null)
			throw new IllegalStateException("storage is not open");
		if (storage.getDatabaseTable() instanceof Database.AbstractKVTable)
			return ((Database.AbstractKVTable)storage.getDatabaseTable()).walkDesc(
				exclusiveStartKey, proposeLimit, callback);
		throw new UnsupportedOperationException("Not A KV Table.");
	}

	public final @Nullable ByteBuffer walkDatabaseRawKey(@Nullable ByteBuffer exclusiveStartKey, int proposeLimit,
														 TableWalkKeyRaw callback) throws Exception {
		if (exclusiveStartKey != null)
			Database.checkKvKeyLengthForLegacyAccess(getName(), exclusiveStartKey);
		var storage = this.storage;
		if (storage == null)
			throw new IllegalStateException("storage is not open");
		if (storage.getDatabaseTable() instanceof Database.AbstractKVTable)
			return ((Database.AbstractKVTable)storage.getDatabaseTable()).walkKey(
				exclusiveStartKey, proposeLimit, callback);
		throw new UnsupportedOperationException("Not A KV Table.");
	}

	public final @Nullable ByteBuffer walkDatabaseRawKeyDesc(@Nullable ByteBuffer exclusiveStartKey, int proposeLimit,
															 TableWalkKeyRaw callback) throws Exception {
		if (exclusiveStartKey != null)
			Database.checkKvKeyLengthForLegacyAccess(getName(), exclusiveStartKey);
		var storage = this.storage;
		if (storage == null)
			throw new IllegalStateException("storage is not open");
		if (storage.getDatabaseTable() instanceof Database.AbstractKVTable)
			return ((Database.AbstractKVTable)storage.getDatabaseTable()).walkKeyDesc(
				exclusiveStartKey, proposeLimit, callback);
		throw new UnsupportedOperationException("Not A KV Table.");
	}

	/**
	 * 遍历数据库中的表。看不到本地缓存中的数据。
	 * 【并发】后台数据库处理并发。
	 *
	 * @param callback walk callback
	 * @return count
	 */
	public final long walkDatabase(TableWalkHandle<K, V> callback) throws Exception {
		var storage = this.storage;
		if (storage == null)
			throw new IllegalStateException("storage is not open");
		return storage.getDatabaseTable().walkDatabase(this, callback);
	}

	public final long walkDatabaseDesc(TableWalkHandle<K, V> callback) throws Exception {
		var storage = this.storage;
		if (storage == null)
			throw new IllegalStateException("storage is not open");
		return storage.getDatabaseTable().walkDatabaseDesc(this, callback);
	}

	public final long walkDatabaseKey(TableWalkKey<K> callback) throws Exception {
		var storage = this.storage;
		if (storage == null)
			throw new IllegalStateException("storage is not open");
		return storage.getDatabaseTable().walkDatabaseKey(this, callback);
	}

	public final long walkDatabaseKeyDesc(TableWalkKey<K> callback) throws Exception {
		var storage = this.storage;
		if (storage == null)
			throw new IllegalStateException("storage is not open");
		return storage.getDatabaseTable().walkDatabaseKeyDesc(this, callback);
	}

	public final @Nullable K walkDatabase(@Nullable K exclusiveStartKey, int proposeLimit,
										  TableWalkHandle<K, V> callback) throws Exception {
		var storage = this.storage;
		if (storage == null)
			throw new IllegalStateException("storage is not open");
		return storage.getDatabaseTable().walkDatabase(this, exclusiveStartKey, proposeLimit, callback);
	}

	public final @Nullable K walkDatabaseDesc(@Nullable K exclusiveStartKey, int proposeLimit,
											  TableWalkHandle<K, V> callback) throws Exception {
		var storage = this.storage;
		if (storage == null)
			throw new IllegalStateException("storage is not open");
		return storage.getDatabaseTable().walkDatabaseDesc(this, exclusiveStartKey, proposeLimit, callback);
	}

	public final @Nullable K walkDatabaseKey(@Nullable K exclusiveStartKey, int proposeLimit,
											 TableWalkKey<K> callback) throws Exception {
		var storage = this.storage;
		if (storage == null)
			throw new IllegalStateException("storage is not open");
		return storage.getDatabaseTable().walkDatabaseKey(this, exclusiveStartKey, proposeLimit, callback);
	}

	public final @Nullable K walkDatabaseKeyDesc(@Nullable K exclusiveStartKey, int proposeLimit,
												 TableWalkKey<K> callback) throws Exception {
		var storage = this.storage;
		if (storage == null)
			throw new IllegalStateException("storage is not open");
		return storage.getDatabaseTable().walkDatabaseKeyDesc(this, exclusiveStartKey, proposeLimit, callback);
	}

	@Override
	public long walkMemoryAny(TableWalkHandle<Object, Bean> handle) throws Exception {
		return walkMemory(new TableWalkHandle<>() {
			@Override
			public boolean handle(K key, V value) throws Exception {
				return handle.handle(key, value);
			}

			@Override
			public long endWalk(long count) throws Exception {
				return handle.endWalk(count);
			}
		});
	}

	private static final int WALK_MEMORY_BATCH_SIZE = 1024;

	/**
	 * 事务外调用
	 * 遍历缓存
	 *
	 * @return count
	 */
	public final long walkMemory(TableWalkHandle<K, V> callback) throws Exception {
		if (Transaction.getCurrent() != null)
			throw new IllegalStateException("must be called without transaction");
		var cache = requireCache();
		// 有容量限制的 Memory 表也要遍历 Storage 中已驱逐的键，按页拉取避免整表物化进堆。
		if (isMemory() && getTableConf().getRealCacheCapacity() >= 0)
			return walkMemoryWithEvicted(cache, callback);

		var pending = new ArrayList<K>();
		long count = 0;
		for (var entry : cache.getDataMap().entrySet()) {
			var r = entry.getValue();
			V value;
			r.enterFairLock();
			try {
				if (!canReadCachedValue(r) || r.isValueMissing())
					continue;
				value = r.tryCopyValue();
				if (value == null)
					pending.add(entry.getKey());
			} finally {
				r.exitFairLock();
			}
			if (value != null) {
				++count;
				if (!callback.handle(entry.getKey(), value))
					return callback.endWalk(count);
			}
		}

		// 仅对软引用已回收或读锁繁忙的缓存键按 key 点查 Storage，避免触发后端全表扫描。
		for (var key : pending) {
			var r = cache.get(key);
			if (r == null)
				continue;
			V value;
			long snapshotTimestamp;
			boolean softCleared;
			r.enterFairLock();
			try {
				if (!canReadCachedValue(r) || r.isValueMissing())
					continue;
				value = r.tryCopyValue();
				snapshotTimestamp = r.getTimestamp();
				softCleared = value == null && !r.getDirty() && r.getSoftValue() == null;
			} finally {
				r.exitFairLock();
			}
			if (value == null) {
				var storedValue = findInStorage(key);
				if (storedValue == null)
					continue;
				var current = cache.get(key);
				if (current == null)
					continue;
				current.enterFairLock();
				try {
					if (!canReadCachedValue(current) || current.isValueMissing())
						continue;
					var copy = current.tryCopyValue();
					if (copy != null) {
						value = copy;
					} else if (softCleared && current == r && !current.getDirty()
							&& current.getSoftValue() == null && current.getTimestamp() == snapshotTimestamp) {
						// 同一干净记录在点查期间未发生状态或版本变更：安全回填软引用，避免连续 walkMemory 重复点查。
						@SuppressWarnings("unchecked")
						V restoredCopy = (V)storedValue.copy();
						storedValue.initRootInfo(current.createRootInfoIfNeed(new TableKey(getId(), key)), null);
						current.setSoftValue(storedValue);
						value = restoredCopy;
					} else {
						value = storedValue;
					}
				} finally {
					current.exitFairLock();
				}
			}
			++count;
			if (!callback.handle(key, value))
				return callback.endWalk(count);
		}
		return callback.endWalk(count);
	}

	private long walkMemoryWithEvicted(TableCache<K, V> cache, TableWalkHandle<K, V> callback) throws Exception {
		// 先遍历内存缓存，保证未落盘的新增/更新记录可见，并记录已回调与脏删除键。
		// visited 规模受缓存容量上界约束，不随本地 Storage 全量记录增长。
		var visited = HashSet.<K>newHashSet(cache.getDataMap().size());
		long count = 0;
		for (var entry : cache.getDataMap().entrySet()) {
			var key = entry.getKey();
			var r = entry.getValue();
			V value = null;
			r.enterFairLock();
			try {
				if (!canReadCachedValue(r))
					continue;
				if (r.isValueMissing()) {
					visited.add(key);
					continue;
				}
				value = r.tryCopyValue();
				if (value != null)
					visited.add(key);
			} finally {
				r.exitFairLock();
			}
			if (value != null) {
				++count;
				if (!callback.handle(key, value))
					return callback.endWalk(count);
			}
		}

		var databaseTable = requireDatabaseTable();
		var page = new ArrayList<KVNotNull<K, V>>(WALK_MEMORY_BATCH_SIZE);
		K exclusiveStartKey = null;
		while (true) {
			page.clear();
			// 每页游标关闭后再拿记录锁或调用业务回调，既避免长持游标，也保证堆占用有界且支持提前终止。
			exclusiveStartKey = databaseTable.walkDatabase(this, exclusiveStartKey, WALK_MEMORY_BATCH_SIZE,
				(key, value) -> {
					if (!visited.contains(key))
						page.add(new KVNotNull<>(key, value));
					return true;
				});
			for (var entry : page) {
				var key = entry.getKey();
				var r = cache.get(key);
				V value = entry.getValue();
				if (r != null) {
					r.enterFairLock();
					try {
						if (canReadCachedValue(r)) {
							value = null;
							if (!r.isValueMissing()) {
								var copy = r.tryCopyValue();
								value = copy != null ? copy : entry.getValue();
							}
						}
					} finally {
						r.exitFairLock();
					}
				}
				if (value != null) {
					++count;
					if (!callback.handle(key, value))
						return callback.endWalk(count);
				}
			}
			if (exclusiveStartKey == null)
				return callback.endWalk(count);
		}
	}

	private static boolean canReadCachedValue(Record record) {
		var state = record.getState();
		return state == StateShare || state == StateModify;
	}

	/**
	 * 获得记录的拷贝。
	 * 1. 一般在事务外使用，不能在WhileCommit中访问事务中没访问过的记录，以防死锁。
	 * 2. 如果在事务内使用：
	 * a)已经访问过的记录，得到最新值的拷贝。不建议这种用法。
	 * b)没有访问过的记录，从后台查询并拷贝，但不会加入RecordAccessed。
	 * 3. 得到的结果一般不用于修改，应用传递时可以使用ReadOnly接口修饰保护一下。
	 * 4. 无法立即取得记录读锁时，可能返回 Storage 中的已落盘值。
	 *
	 * @param key record key
	 * @return record value
	 */
	@SuppressWarnings("unchecked")
	public final @Nullable V selectCopy(K key) {
		//noinspection ConstantValue
		if (key == null)
			throw new IllegalArgumentException("key is null");
		checkKeyLength(key);
		var tkey = new TableKey(getId(), key);
		var currentT = Transaction.getCurrent();
		if (currentT != null) {
			var cr = currentT.getRecordAccessed(tkey);
			if (cr != null) {
				var v = cr.newestValue();
				return v != null ? (V)v.copy() : null;
			}
			currentT.setAlwaysReleaseLockWhenRedo(getId());
		}

		Lockey lockey = null;
		for (int tryCount = 0; ; tryCount++) {
			try {
				V v;
				if (isMemory()) {
					var r = requireCache().get(key);
					if (r == null)
						return findInStorage(key);
					r.enterFairLock();
					try {
						if (r.isValueMissing())
							return null;
						var copy = r.tryCopyValue();
						return copy != null ? copy : findInStorage(key);
					} finally {
						r.exitFairLock();
					}
				}
				v = load(key).strongRef();
				if (v == null)
					return null;
				if (lockey == null)
					lockey = getZeze().getLocks().get(tkey);
				if (lockey.tryEnterReadLock(0)) {
					try {
						return (V)v.copy();
					} finally {
						lockey.exitReadLock();
					}
				}
				return findInStorage(key);
			} catch (GoBackZeze e) {
				if (currentT != null && !currentT.isCompleted() || tryCount >= 256)
					throw e;
			}
			try {
				//noinspection BusyWait
				Thread.sleep(Random.getInstance().nextInt(10) + 5);
			} catch (InterruptedException e) {
				// 恢复中断标记并退出：吞中断继续自旋会丢失关停信号，调用方可感知
				Thread.currentThread().interrupt();
				throw new RuntimeException("selectCopy interrupted", e);
			}
		}
	}

	/**
	 * @see #selectDirty(Comparable, int)
	 */
	public final @Nullable V selectDirty(K key) {
		return selectDirty(key, 3_000);
	}

	/**
	 * 通常用于事务外(包括whileCommit)访问记录,不需要从global服务获取权限,得到的值不保证一致性,有本地缓存但可控制其有效时间
	 *
	 * @param cacheTTL 无本地缓存权限且记录干净时，允许复用最近一次后台读取的时长（毫秒）。
	 *                 0 表示该状态下每次重新读取，默认 3 秒。内存表、事务已访问的记录及
	 *                 本地持有读写权限或脏数据的记录仍从相应缓存路径读取。
	 */
	@SuppressWarnings("unchecked")
	public final @Nullable V selectDirty(K key, int cacheTTL) {
		//noinspection ConstantValue
		if (key == null)
			throw new IllegalArgumentException("key is null");
		checkKeyLength(key);
		var tkey = new TableKey(getId(), key);
		var currentT = Transaction.getCurrent();
		if (currentT != null) {
			var cr = currentT.getRecordAccessed(tkey);
			if (cr != null)
				return (V)cr.newestValue();
		}

		if (isMemory()) {
			var r = requireCache().get(key);
			if (r == null)
				return findInStorage(key);
			r.enterFairLock();
			try {
				return r.loadValue();
			} finally {
				r.exitFairLock();
			}
		}

		while (true) {
			var r = requireCache().getOrAdd(key, () -> new Record1<>(this, key, null));
			enterFairLockInOrder(r, tkey);
			try {
				if (r.getState() == StateRemoved)
					continue; // 正在被删除，重新 GetOrAdd 一次。以后 _lock_check_ 里面会再次检查这个状态。
				var storage = this.storage;
				if (storage != null) {
					if (r.getState() == StateInvalid) {
						var now = System.currentTimeMillis();
						var ts = r.getTimestamp();
						// Invalid+dirty 记录不得用后台旧值覆盖内存未落库修改。
						if (!r.getDirty() && (ts >= 0 || now + ts >= cacheTTL)) { // 距上次selectDirty超过cacheTTL则从数据库里加载最新值
							var strongRef = findInStorage(key);
							// 【注意】这个变量不管 OldTable 中是否存在的情况。
							if (strongRef != null)
								strongRef.initRootInfo(r.createRootInfoIfNeed(tkey), null);
							r.setSoftValue(strongRef);
							r.setTimestamp(-now); // 用负值表示dirty方式读取的时间戳
							if (isTraceEnabled)
								logger.trace("LoadDirty {}", r);
							return strongRef;
						}
					}
					ZezeCounter.instance.tableCounter(getId(), ZezeCounter.TableMetric.CACHE_GET).increment();
				}
				return r.loadValue();
			} finally {
				r.exitFairLock();
			}
		}
	}

	/**
	 * 直接从后端数据库中查询记录，不经过cache，也不影响cache。
	 * @param key key
	 * @return value
	 */
	public @Nullable V selectFromDatabase(K key) {
		var st = storage;
		if (st == null)
			throw new IllegalStateException("no database");
		checkKeyLength(key);
		return st.getDatabaseTable().find(this, key);
	}

	@Override
	public final boolean isNew() {
		var storage = this.storage;
		return storage == null || storage.getDatabaseTable().isNew();
	}

	/**
	 * 这个方法用来编码服务器的ChangeListener，
	 * 客户端解码参见 c# Zeze.Transaction.ChangesRecord。
	 *
	 * @param specialName special name, use table.Name if null.
	 * @param key         Object Key From ChangeListener
	 * @param r           Changes.Record From ChangeListener
	 * @return ByteBuffer Encoded Change Log
	 */
	public ByteBuffer encodeChangeListenerWithSpecialName(@Nullable String specialName, Object key,
														  Changes.Record r) {
		var bb = ByteBuffer.Allocate();
		bb.WriteString(specialName != null ? specialName : getName());
		bb.WriteByteBuffer(encodeKey(key));
		r.encode(bb);
		return bb;
	}

	@Override
	public void tryAlter() {
		var storage = this.storage;
		if (storage != null)
			storage.getDatabaseTable().tryAlter();
	}

	/**
	 * 内部方法，必须在checkpoint之后并且没有正在执行的事务才是安全的。
	 */
	public void __ClearTableCacheUnsafe__() {
		// 直接new一个更加干净。
		var oldCache = cache;
		cache = new TableCache<>(getZeze(), this);
		if (oldCache != null)
			oldCache.close(); // 关闭旧 cache 定时器，避免定时任务与旧 dataMap 泄漏
	}

}
