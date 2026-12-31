package Zeze.Dbh2;

import java.net.URI;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import Zeze.Application;
import Zeze.Builtin.Dbh2.BBucketMeta;
import Zeze.Builtin.Dbh2.BPrepareBatch;
import Zeze.Builtin.Dbh2.Commit.BPrepareBatches;
import Zeze.Builtin.Dbh2.Master.BGetDataWithVersion;
import Zeze.Builtin.Dbh2.Master.BSaveDataWithSameVersion;
import Zeze.Builtin.Dbh2.Master.BSetInUse;
import Zeze.Builtin.Dbh2.Master.ClearInUse;
import Zeze.Builtin.Dbh2.Master.GetDataWithVersion;
import Zeze.Builtin.Dbh2.Master.SaveDataWithSameVersion;
import Zeze.Builtin.Dbh2.Master.SetInUse;
import Zeze.Builtin.Dbh2.Master.TryLock;
import Zeze.Builtin.Dbh2.Master.UnLock;
import Zeze.Config;
import Zeze.Dbh2.Master.Master;
import Zeze.Dbh2.Master.MasterAgent;
import Zeze.Dbh2.Master.MasterTable;
import Zeze.IModule;
import Zeze.Net.Binary;
import Zeze.Serialize.ByteBuffer;
import Zeze.Transaction.LeaseFence;
import Zeze.Transaction.Procedure;
import Zeze.Transaction.TableWalkHandleRaw;
import Zeze.Transaction.TableWalkKeyRaw;
import Zeze.Util.Cleanup;
import Zeze.Util.KV;
import Zeze.Util.Task;
import Zeze.Util.Action2;
import Zeze.Util.TaskCompletionSource;
import Zeze.Util.TaskSpec;
import org.jspecify.annotations.Nullable;

/**
 * 适配 Zeze {@link Zeze.Transaction.Database} SPI：
 * 统一基于 {@code (bucketId, epoch)} 路由与多实例 {@link CommitServer} 2PC 提交。
 */
public class Database extends Zeze.Transaction.Database {
	private final String masterName;
	private final String databaseName;
	private volatile @Nullable MasterAgent masterAgent;
	private final Dbh2AgentManager dbh2AgentManager;
	private final ConcurrentHashMap<String, Dbh2Table> tables = new ConcurrentHashMap<>();
	private volatile @Nullable Dbh2Table fenceTable;

	public Database(@Nullable Application zeze, Dbh2AgentManager dbh2AgentManager, Config.DatabaseConf conf) {
		super(zeze, conf);
		this.dbh2AgentManager = dbh2AgentManager;
		try {
			var url = new URI(getDatabaseUrl());
			masterName = url.getHost() + "_" + url.getPort();
			databaseName = new java.io.File(url.getPath()).getName();
			if (databaseName.contains("@"))
				throw new RuntimeException("databaseName: '@' is reserve.");
		} catch (Exception e) {
			throw new RuntimeException(e);
		}
	}

	@Override
	protected void startDatabase() {
		masterAgent = dbh2AgentManager.openDatabase(masterName, databaseName);
		setDirectOperates(getConf().isDisableOperates() ? new NullOperates() : new OperatesDbh2());
	}

	private MasterAgent requireMasterAgent() {
		var agent = masterAgent;
		if (agent == null)
			throw new IllegalStateException("Dbh2 Database not started: " + getDatabaseUrl());
		return agent;
	}

	public Dbh2AgentManager getAgentManager() {
		return dbh2AgentManager;
	}

	private final class OperatesDbh2 implements Operates {
		// 应用启动锁不可重入，加锁和解锁由同一线程配对。
		private final ThreadLocal<Long> heldLockId = new ThreadLocal<>();

		@Override
		public void setInUse(int localId, String global) {
			var r = new SetInUse();
			r.Argument.setLocalId(localId);
			r.Argument.setGlobal(global);
			r.SendForWait(requireMasterAgent().getService().GetSocket()).await();
			switch (IModule.getErrorCode(r.getResultCode())) {
			case BSetInUse.eSuccess:
				return;
			case BSetInUse.eDefaultError:
				throw new IllegalStateException("Unknown Error");
			case BSetInUse.eInstanceAlreadyExists:
				throw new IllegalStateException("Instance Exist.");
			case BSetInUse.eInsertInstanceError:
				throw new IllegalStateException("Insert LocalId Failed");
			case BSetInUse.eGlobalNotSame:
				throw new IllegalStateException("Global Not Equals");
			case BSetInUse.eInsertGlobalError:
				throw new IllegalStateException("Insert Global Failed");
			case BSetInUse.eTooManyInstanceWithoutGlobal:
				throw new IllegalStateException("Instance Greater Than One But No Global");
			default:
				throw new IllegalStateException("Unknown ReturnValue");
			}
		}

		@Override
		public int clearInUse(int localId, String global) {
			var r = new ClearInUse();
			r.Argument.setLocalId(localId);
			r.Argument.setGlobal(global);
			r.SendForWait(requireMasterAgent().getService().GetSocket()).await();
			return IModule.getErrorCode(r.getResultCode());
		}

		@Override
		public KV<Long, Boolean> saveDataWithSameVersion(ByteBuffer key, ByteBuffer data, long version) {
			var r = new SaveDataWithSameVersion();
			r.Argument.setKey(new Binary(key));
			r.Argument.setData(new Binary(data));
			r.Argument.setVersion(version);
			r.SendForWait(requireMasterAgent().getService().GetSocket()).await();
			var error = IModule.getErrorCode(r.getResultCode());
			return switch (error) {
				case BSaveDataWithSameVersion.eSuccess -> KV.create(r.Result.getVersion(), true);
				case BSaveDataWithSameVersion.eVersionMismatch -> KV.create(0L, false);
				default -> throw new RuntimeException("SaveDataWithSameVersion error=" + error);
			};
		}

		@Override
		public @Nullable DataWithVersion getDataWithVersion(ByteBuffer key) {
			var r = new GetDataWithVersion();
			r.Argument.setKey(new Binary(key));
			r.SendForWait(requireMasterAgent().getService().GetSocket()).await();
			var error = IModule.getErrorCode(r.getResultCode());
			if (error == BGetDataWithVersion.eDataNotExists)
				return null;
			if (r.getResultCode() != 0)
				throw new RuntimeException("GetDataWithVersion error=" + error);
			var result = new DataWithVersion();
			result.data = ByteBuffer.Wrap(r.Result.getData());
			result.version = r.Result.getVersion();
			return result;
		}

		@Override
		public boolean tryLock() {
			if (heldLockId.get() != null)
				return false;
			var r = new TryLock();
			r.SendForWait(requireMasterAgent().getService().GetSocket()).await();
			if (r.getResultCode() != 0) {
				logger.info("TryLock error={}", IModule.getErrorCode(r.getResultCode()));
				return false;
			}
			long lockId = r.Result.getLockId();
			if (lockId <= 0)
				throw new IllegalStateException("Invalid Dbh2 TryLock result: " + lockId);
			heldLockId.set(lockId);
			return true;
		}

		@Override
		public void unlock() {
			var lockId = heldLockId.get();
			if (lockId == null)
				return;
			try {
				var r = new UnLock();
				r.Argument.setLockId(lockId);
				r.SendForWait(requireMasterAgent().getService().GetSocket()).await();
				if (r.getResultCode() != 0)
					logger.warn("UnLock rejected lockId={} error={}", lockId, IModule.getErrorCode(r.getResultCode()));
			} finally {
				heldLockId.remove();
			}
		}
	}

	@Override
	public boolean supportsLeaseFence() {
		// 统一使用独立多实例 CommitServer，始终支持多服范式 D 租约栅栏
		return true;
	}

	private Dbh2Table getOrCreateFenceTable() {
		var t = fenceTable;
		if (t != null)
			return t;
		var candidate = new Dbh2Table(LeaseFence.TABLE_NAME, false);
		try {
			candidate.waitReady();
		} catch (Throwable ex) {
			candidate.close();
			throw ex;
		}
		lock();
		try {
			t = fenceTable;
			if (t == null) {
				fenceTable = candidate;
				return candidate;
			}
		} finally {
			unlock();
		}
		candidate.close();
		return t;
	}

	@Override
	public boolean isTransientWriteConflict(Throwable e) {
		for (Throwable t = e; t != null; t = t.getCause()) {
			if (t instanceof CommitRocks.PreCommitConflictException)
				return true;
		}
		return false;
	}

	@Override
	public void ensureLeaseFenceTable() {
		getOrCreateFenceTable();
	}

	@Override
	public void activateFenceSlot(String deploymentId, long permissionEpoch, int slotId) {
		getOrCreateFenceTable();
		var floorKey = LeaseFence.encodeKvFloorKey(deploymentId);
		var floorCheckVal = LeaseFence.encodeKvFenceValue(LeaseFence.STATE_FLOOR, permissionEpoch);
		var key = LeaseFence.encodeKvFenceKey(deploymentId, permissionEpoch, slotId);
		var val = LeaseFence.encodeKvFenceValue(LeaseFence.STATE_ACTIVE, 0L);
		for (int attempt = 1; attempt <= 32; attempt++) {
			try (var txn = new Dbh2Transaction()) {
				txn.replaceGuarded(LeaseFence.TABLE_NAME, floorKey, floorCheckVal, AbstractDbh2.eFenceCheckFloor);
				txn.replaceGuarded(LeaseFence.TABLE_NAME, key, val, AbstractDbh2.eFenceActivateIfAbsent);
				txn.commit();
				return;
			} catch (LeaseFence.FenceRejectedException fre) {
				throw fre;
			} catch (Exception e) {
				if (Task.getRootCause(e) instanceof LeaseFence.FenceRejectedException fre)
					throw fre;
				if (attempt == 32)
					throw Task.forceThrow(e);
				reloadFenceRoutesQuietly();
				sleepFenceRetry(attempt, e);
			}
		}
	}

	@Override
	public void checkAndAdvanceFence(Transaction tx, String deploymentId, long permissionEpoch, int slotId, long nextSeq) {
		getOrCreateFenceTable();
		var key = LeaseFence.encodeKvFenceKey(deploymentId, permissionEpoch, slotId);
		var val = LeaseFence.encodeKvFenceValue(LeaseFence.STATE_ACTIVE, nextSeq);
		((Dbh2Transaction)tx).replaceGuarded(LeaseFence.TABLE_NAME, key, val, AbstractDbh2.eFenceAdvanceActive);
	}

	@Override
	public void revokeFenceEpoch(String deploymentId, long permissionEpoch, int maxSlots) {
		getOrCreateFenceTable();
		var tombstone = LeaseFence.encodeKvFenceValue(LeaseFence.STATE_REVOKED, Long.MAX_VALUE);
		var cfg = dbh2AgentManager.getDbh2Config();
		long budgetMs = cfg != null ? Math.max(150_000L, cfg.getBucketMaxTime() + 15_000L) : 150_000L;
		long deadlineNanos = System.nanoTime() + java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(budgetMs);
		int attempt = 0;
		while (true) {
			attempt++;
			try (var txn = new Dbh2Transaction()) {
				for (int slot = 0; slot < maxSlots; slot++) {
					var key = LeaseFence.encodeKvFenceKey(deploymentId, permissionEpoch, slot);
					txn.replace(LeaseFence.TABLE_NAME, key, tombstone);
				}
				txn.commit();
				return;
			} catch (Exception e) {
				if (attempt >= 16) {
					revokeFenceEpochPerSlot(deploymentId, permissionEpoch, maxSlots, tombstone, deadlineNanos);
					return;
				}
				if ((deadlineNanos - System.nanoTime()) <= 0)
					throw Task.forceThrow(e);
				reloadFenceRoutesQuietly();
				sleepFenceRetry(attempt, e);
			}
		}
	}

	private void revokeFenceEpochPerSlot(String deploymentId, long permissionEpoch, int maxSlots,
										 ByteBuffer tombstone, long deadlineNanos) {
		for (int slot = 0; slot < maxSlots; slot++) {
			var key = LeaseFence.encodeKvFenceKey(deploymentId, permissionEpoch, slot);
			int attempt = 0;
			while (true) {
				attempt++;
				try (var txn = new Dbh2Transaction()) {
					txn.replace(LeaseFence.TABLE_NAME, key, tombstone);
					txn.commit();
					break;
				} catch (Exception e) {
					if ((deadlineNanos - System.nanoTime()) <= 0)
						throw Task.forceThrow(e);
					reloadFenceRoutesQuietly();
					sleepFenceRetry(attempt, e);
				}
			}
		}
	}

	@Override
	public void gcRevokedFences(String deploymentId, long minActiveEpoch) {
		try {
			var table = getOrCreateFenceTable();
			var floorKey = LeaseFence.encodeKvFloorKey(deploymentId);
			var floorVal = LeaseFence.encodeKvFenceValue(LeaseFence.STATE_FLOOR, minActiveEpoch);
			for (int attempt = 1; attempt <= 16; attempt++) {
				try (var txn = new Dbh2Transaction()) {
					txn.replaceGuarded(LeaseFence.TABLE_NAME, floorKey, floorVal, AbstractDbh2.eFenceAdvanceFloor);
					txn.commit();
					break;
				} catch (Exception e) {
					if (attempt == 16)
						throw e;
					reloadFenceRoutesQuietly();
					sleepFenceRetry(attempt, e);
				}
			}
			var toDelete = new ArrayList<ByteBuffer>();
			table.walk((rawKey, rawVal) -> {
				if (rawVal.length < 9)
					return true;
				var valBb = ByteBuffer.Wrap(rawVal);
				if (LeaseFence.decodeKvFenceState(valBb) == LeaseFence.STATE_FLOOR)
					return true;
				var keyBb = ByteBuffer.Wrap(rawKey);
				var dep = keyBb.ReadString();
				var epoch = keyBb.ReadLong8();
				if (deploymentId.equals(dep) && epoch > LeaseFence.FLOOR_SENTINEL_EPOCH && epoch < minActiveEpoch)
					toDelete.add(ByteBuffer.Wrap(rawKey));
				return true;
			});
			final int chunkSize = 256;
			for (int i = 0; i < toDelete.size(); i += chunkSize) {
				int end = Math.min(i + chunkSize, toDelete.size());
				for (int attempt = 1; attempt <= 8; attempt++) {
					try (var txn = new Dbh2Transaction()) {
						for (int j = i; j < end; j++)
							txn.remove(LeaseFence.TABLE_NAME, toDelete.get(j));
						txn.commit();
						break;
					} catch (CommitRocks.PreCommitConflictException ex) {
						if (attempt == 8)
							throw ex;
						reloadFenceRoutesQuietly();
						sleepFenceRetry(attempt, ex);
					}
				}
			}
		} catch (Exception e) {
			logger.warn("dbh2 gcRevokedFences failed: deployment={}, minActiveEpoch={}", deploymentId, minActiveEpoch, e);
		}
	}

	private void reloadFenceRoutesQuietly() {
		try {
			dbh2AgentManager.reload(requireMasterAgent(), masterName, databaseName, LeaseFence.TABLE_NAME);
		} catch (Throwable ignored) {
		}
	}

	private static void sleepFenceRetry(int attempt, Throwable cause) {
		try {
			Thread.sleep(Math.min(200L, 15L * attempt));
		} catch (InterruptedException ie) {
			Thread.currentThread().interrupt();
			throw Task.forceThrow(cause);
		}
	}

	@Override
	protected void closeDatabase(Cleanup errors) {
		masterAgent = null;
		var ft = fenceTable;
		fenceTable = null;
		if (ft != null)
			errors.run(ft::close);
	}

	@Override
	public Table openTable(String name, int id) {
		if (name.contains("@"))
			throw new RuntimeException("'@' is reserve.");
		var special = "___";
		var idx = name.indexOf(special);
		if (idx >= 0) {
			var tableName = name.substring(idx + special.length());
			var table = tables.compute(tableName, (key, current) -> {
				var shared = current != null ? current : new Dbh2Table(key, true, false);
				shared.addRef();
				return shared;
			});
			try {
				table.startCreateIfNeeded();
				return new Dbh2PrefixTable(table, id, false);
			} catch (Throwable ex) {
				table.decRef(); // 没有返回句柄，调用方无法归还本次引用。
				throw ex;
			}
		}
		return new Dbh2Table(name, false);
	}

	@Override
	public Transaction beginTransaction() {
		return new Dbh2Transaction();
	}

	private static @Nullable ByteBuffer removePrefix(@Nullable ByteBuffer key) {
		if (null == key)
			return null;
		key.ReadIndex += Dbh2PrefixTable.TABLE_PREFIX;
		return key;
	}

	public class Dbh2PrefixTable extends AbstractKVTable {
		private static final int TABLE_PREFIX = 4;

		private final Dbh2Table table;
		private final byte[] prefix = new byte[TABLE_PREFIX];
		private final AtomicBoolean closed = new AtomicBoolean();

		public Dbh2PrefixTable(Dbh2Table table, int id) {
			this(table, id, true);
		}

		private Dbh2PrefixTable(Dbh2Table table, int id, boolean addRef) {
			this.table = table;
			if (addRef)
				table.addRef();
			ByteBuffer.intLeHandler.set(this.prefix, 0, id);
		}

		@Override
		public int keyOffsetInRawKey() {
			return TABLE_PREFIX;
		}

		@Override
		public boolean isNew() {
			return false;
		}

		@Override
		public void waitReady() {
			table.waitReady();
		}

		@Override
		public Zeze.Transaction.Database getDatabase() {
			return Database.this;
		}

		@Override
		public void close() {
			if (closed.compareAndSet(false, true))
				table.decRef();
		}

		private ByteBuffer addPrefix(@Nullable ByteBuffer key) {
			if (null == key)
				return ByteBuffer.Wrap(prefix);
			var prefixKey = ByteBuffer.Allocate(TABLE_PREFIX + key.size());
			prefixKey.Append(prefix);
			prefixKey.Append(key.Bytes, key.ReadIndex, key.size());
			return prefixKey;
		}

		@Override
		public @Nullable ByteBuffer find(ByteBuffer key) {
			return table.find(addPrefix(key));
		}

		/** 事务结束前不得修改或覆盖传入的键值字节，详见 {@link Dbh2Transaction}。 */
		@Override
		public void replace(Transaction t, ByteBuffer key, ByteBuffer value) {
			((Dbh2Transaction)t).replace(table.getName(), addPrefix(key), value);
		}

		/** 事务结束前不得修改或覆盖传入的键字节，详见 {@link Dbh2Transaction}。 */
		@Override
		public void remove(Transaction t, ByteBuffer key) {
			((Dbh2Transaction)t).remove(table.getName(), addPrefix(key));
		}

		@Override
		public long walk(TableWalkHandleRaw callback) throws Exception {
			return dbh2AgentManager.walk(requireMasterAgent(), masterName, databaseName,
					table.getName(), callback, false, prefix);
		}

		@Override
		public long walkKey(TableWalkKeyRaw callback) throws Exception {
			return dbh2AgentManager.walkKey(requireMasterAgent(), masterName, databaseName,
					table.getName(), callback, false, prefix);
		}

		@Override
		public long walkDesc(TableWalkHandleRaw callback) throws Exception {
			return dbh2AgentManager.walk(requireMasterAgent(), masterName, databaseName,
					table.getName(), callback, true, prefix);
		}

		@Override
		public long walkKeyDesc(TableWalkKeyRaw callback) throws Exception {
			return dbh2AgentManager.walkKey(requireMasterAgent(), masterName, databaseName,
					table.getName(), callback, true, prefix);
		}

		@Override
		public @Nullable ByteBuffer walk(@Nullable ByteBuffer exclusiveStartKey,
										 int proposeLimit, TableWalkHandleRaw callback) throws Exception {
			return removePrefix(dbh2AgentManager.walk(requireMasterAgent(), masterName, databaseName, table.getName(),
					exclusiveStartKey != null ? addPrefix(exclusiveStartKey) : null, proposeLimit, callback, false, prefix));
		}

		@Override
		public @Nullable ByteBuffer walkKey(@Nullable ByteBuffer exclusiveStartKey,
											int proposeLimit, TableWalkKeyRaw callback) throws Exception {
			return removePrefix(dbh2AgentManager.walkKey(requireMasterAgent(), masterName, databaseName, table.getName(),
					exclusiveStartKey != null ? addPrefix(exclusiveStartKey) : null, proposeLimit, callback, false, prefix));
		}

		@Override
		public @Nullable ByteBuffer walkDesc(@Nullable ByteBuffer exclusiveStartKey,
											 int proposeLimit, TableWalkHandleRaw callback) throws Exception {
			return removePrefix(dbh2AgentManager.walk(requireMasterAgent(), masterName, databaseName, table.getName(),
					exclusiveStartKey != null ? addPrefix(exclusiveStartKey) : null, proposeLimit, callback, true, prefix));
		}

		@Override
		public @Nullable ByteBuffer walkKeyDesc(@Nullable ByteBuffer exclusiveStartKey,
												int proposeLimit, TableWalkKeyRaw callback) throws Exception {
			return removePrefix(dbh2AgentManager.walkKey(requireMasterAgent(), masterName, databaseName, table.getName(),
					exclusiveStartKey != null ? addPrefix(exclusiveStartKey) : null, proposeLimit, callback, true, prefix));
		}
	}

	/**
	 * DBH2 事务以零复制方式暂存写入数据。{@code replace}、{@code replaceGuarded} 和 {@code remove}
	 * 直接引用调用时键、值缓冲区底层数组中 {@code [ReadIndex, WriteIndex)} 范围内的字节。
	 * 调用后直至事务结束，这些字节必须保持只读。可以调整缓冲区索引，但不得重写这段内容。
	 * 如需在事务结束前复用缓冲区，请在调用时传入独立副本，例如 {@code ByteBuffer.Wrap(value.Copy())}。
	 */
	public class Dbh2Transaction implements Zeze.Transaction.Database.Transaction {
		private final BPrepareBatches.Data batches = new BPrepareBatches.Data();
		private final HashMap<String, MasterTable.Data> tableRouteSnapshots = new HashMap<>(4);
		private boolean fenced;

		@Override
		public void commit() {
			if (fenced) {
				for (var pb : batches.getDatas().values())
					pb.getBatch().setFenced(true);
			}
			dbh2AgentManager.commit(batches);
		}

		private BBucketMeta.Data locateBucketConsistent(String tableName, Binary key) {
			var agent = masterAgent;
			if (agent == null)
				return dbh2AgentManager.locateBucketMeta(null, masterName, databaseName, tableName, key);
			var snapshot = tableRouteSnapshots.computeIfAbsent(tableName,
					t -> dbh2AgentManager.getTableBucketsSnapshot(agent, masterName, databaseName, t));
			var bucket = snapshot != null ? snapshot.locate(key) : null;
			return bucket != null
					? bucket
					: dbh2AgentManager.locateBucketMeta(agent, masterName, databaseName, tableName, key);
		}

		/** 暂存写入，事务结束前不得修改或覆盖 {@code key} 和 {@code value} 的有效字节。 */
		public void replace(String tableName, ByteBuffer key, ByteBuffer value) {
			putInternal(tableName, key, value, 0);
		}

		/** 暂存带守卫的写入，事务结束前不得修改或覆盖 {@code key} 和 {@code value} 的有效字节。 */
		public void replaceGuarded(String tableName, ByteBuffer key, ByteBuffer value, int guardMode) {
			putInternal(tableName, key, value, guardMode);
		}

		private void putInternal(String tableName, ByteBuffer key, ByteBuffer value, int guardMode) {
			if (guardMode != 0 || LeaseFence.TABLE_NAME.equals(tableName))
				fenced = true;
			var bKey = new Binary(key.Bytes, key.ReadIndex, key.size());
			var bValue = new Binary(value.Bytes, value.ReadIndex, value.size());
			var bucketMeta = locateBucketConsistent(tableName, bKey);
			var batch = batches.getDatas().computeIfAbsent(bucketMeta.getRaftConfig(),
					__ -> new BPrepareBatch.Data(masterName, databaseName, tableName,
							bucketMeta.getBucketId(), bucketMeta.getEpoch(), null));
			if (guardMode == AbstractDbh2.eFenceAdvanceActive) {
				var existing = batch.getBatch().getPuts().get(bKey);
				if (existing != null) {
					long nextSeq = LeaseFence.decodeKvFenceSeq(ByteBuffer.Wrap(bValue));
					throw new LeaseFence.FenceRejectedException(0L, -1, nextSeq,
							"dbh2 duplicate same-tx checkAndAdvanceFence on same slot: nextSeq=" + nextSeq);
				}
			}
			batch.getBatch().getDeletes().remove(bKey);
			batch.getBatch().getPuts().put(bKey, bValue);
			if (guardMode != 0)
				batch.getBatch().getFenceGuards().put(bKey, guardMode);
			else
				batch.getBatch().getFenceGuards().remove(bKey);
		}

		/** 暂存删除，事务结束前不得修改或覆盖 {@code key} 的有效字节。 */
		public void remove(String tableName, ByteBuffer key) {
			if (LeaseFence.TABLE_NAME.equals(tableName))
				fenced = true;
			var bKey = new Binary(key.Bytes, key.ReadIndex, key.size());
			var bucketMeta = locateBucketConsistent(tableName, bKey);
			var batch = batches.getDatas().computeIfAbsent(bucketMeta.getRaftConfig(),
					__ -> new BPrepareBatch.Data(masterName, databaseName, tableName,
							bucketMeta.getBucketId(), bucketMeta.getEpoch(), null));
			batch.getBatch().getPuts().remove(bKey);
			batch.getBatch().getFenceGuards().remove(bKey);
			batch.getBatch().getDeletes().add(bKey);
		}

		@Override
		public void rollback() {
		}

		@Override
		public void close() {
		}
	}

	public class Dbh2Table extends Zeze.Transaction.Database.AbstractKVTable {
		private final String name;
		private final boolean registered;
		private boolean isNew;
		private final TaskCompletionSource<Integer> ready = new TaskCompletionSource<>();
		private final AtomicInteger ref = new AtomicInteger();
		private final AtomicBoolean createStarted = new AtomicBoolean();
		private volatile boolean closed;
		private volatile @Nullable Future<?> retryFuture;

		public void addRef() {
			ref.incrementAndGet();
		}

		public void decRef() {
			if (registered) {
				var removed = new boolean[1];
				tables.compute(name, (__, current) -> {
					if (ref.decrementAndGet() == 0 && current == this) {
						removed[0] = true;
						return null;
					}
					return current;
				});
				if (removed[0])
					close();
			} else if (ref.decrementAndGet() == 0)
				close();
		}

		static volatile long createTableRetryBudgetMs = 5 * 60_000L;

		public Dbh2Table(String tableName, boolean registered) {
			this(tableName, registered, true);
		}

		private Dbh2Table(String tableName, boolean registered, boolean startImmediately) {
			// 表名前缀已拆分。共享表在 compute 内构造，此处失败不会留下映射、引用或重试任务。
			if (!Master.isValidTableName(tableName))
				throw new IllegalArgumentException("Invalid Dbh2 table name: " + tableName);
			this.name = tableName;
			this.registered = registered;
			if (startImmediately)
				startCreateIfNeeded();
		}

		void startCreateIfNeeded() {
			if (createStarted.compareAndSet(false, true))
				createTableWithRetry(1_000, System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(createTableRetryBudgetMs));
		}

		private void createTableWithRetry(long retryDelayMs, long deadlineNanos) {
			if (closed || ready.isDone())
				return;
			try {
				dispatchCreate(retryDelayMs, deadlineNanos);
			} catch (Throwable ex) {
				// 首次派发和定时重试都可能在注册回调前同步失败。
				if (ready.setException(ex) && registered)
					tables.remove(name, this);
				throw ex;
			}
		}

		private void dispatchCreate(long retryDelayMs, long deadlineNanos) {
			Action2<Integer, Boolean> callback = (rc, _isNew) -> {
				if (closed || ready.isDone())
					return;
				if (rc == 0) {
					isNew = _isNew;
					ready.setResult(0);
					return;
				}
				if (rc != MasterAgent.eTableNotFound && rc != MasterAgent.eTooFewManager
						&& rc != (int)Procedure.Exception
						&& rc != (int)Procedure.Timeout
						&& rc != (int)Procedure.ErrorSendFail
						&& rc != (int)Procedure.FailSend) {
					ready.setException(new RuntimeException("rc=" + rc));
					return;
				}
				if (deadlineNanos - System.nanoTime() <= TimeUnit.MILLISECONDS.toNanos(retryDelayMs)) {
					ready.setException(new RuntimeException("createTable retry budget exhausted: rc=" + rc));
					return;
				}
				var f = TaskSpec.ofAction(() -> createTableWithRetry(
						Math.min(retryDelayMs * 2, 30_000L), deadlineNanos))
						.name("Dbh2Table.CreateRetry")
						.scheduleNow(retryDelayMs);
				retryFuture = f;
				if (closed)
					f.cancel(false);
			};
			long remainingMs = TimeUnit.NANOSECONDS.toMillis(deadlineNanos - System.nanoTime());
			if (remainingMs <= 0) {
				ready.setException(new RuntimeException("createTable retry budget exhausted: " + name));
				return;
			}
			if (remainingMs >= MasterAgent.CREATE_TABLE_TIMEOUT_MS)
				dbh2AgentManager.createTableAsync(requireMasterAgent(), masterName, databaseName, name, callback);
			else
				dbh2AgentManager.createTableAsync(requireMasterAgent(), masterName, databaseName, name, callback, (int)remainingMs);
		}

		@Override
		public void waitReady() {
			ready.await();
		}

		public String getName() {
			return name;
		}

		@Override
		public boolean isNew() {
			return isNew;
		}

		@Override
		public Zeze.Transaction.Database getDatabase() {
			return Database.this;
		}

		private static boolean sameBucketRoute(BBucketMeta.Data a, BBucketMeta.Data b) {
			return a.getBucketId() == b.getBucketId()
					&& a.getEpoch() == b.getEpoch()
					&& a.getRaftConfig().equals(b.getRaftConfig());
		}

		@Override
		public @Nullable ByteBuffer find(ByteBuffer key) {
			var bKey = new Binary(key.Bytes, key.ReadIndex, key.size());
			long deadline = System.nanoTime() + Dbh2Agent.NotReadyRetryMaxMs * 1_000_000L;
			int attempt = 0;
			int exceptionReloads = 0;
			final int maxExceptionReloads = 4;
			while (true) {
				var bucketMeta = dbh2AgentManager.locateBucketMeta(
						Database.this.requireMasterAgent(), Database.this.masterName,
						Database.this.databaseName, name, bKey);
				var agent = dbh2AgentManager.openBucket(bucketMeta.getRaftConfig());
				Dbh2Agent.GetResult res;
				try {
					res = agent.get(Database.this.databaseName, name, bKey,
							bucketMeta.getBucketId(), bucketMeta.getEpoch());
				} catch (Exception ex) {
					// 中断异常立即透传，绝不徒劳 reload
					if (ex instanceof InterruptedException || Thread.currentThread().isInterrupted()
							|| Task.getRootCause(ex) instanceof InterruptedException) {
						if (ex instanceof InterruptedException)
							Thread.currentThread().interrupt();
						throw Task.forceThrow(ex);
					}
					// 冷桶 Move 后经 30 分钟宽限被回收摘除时，ProxyServer 回 ProviderNotExist 致 RpcTimeoutException/TimeoutException；
					// 重载路由并仅当新桶路由确已变更时无缝切至新桶并刷新 10s 瞬态预算，拓扑未变则立即原样重抛避免空等
					if (exceptionReloads >= maxExceptionReloads)
						throw Task.forceThrow(ex);
					try {
						dbh2AgentManager.reload(
								Database.this.requireMasterAgent(), Database.this.masterName,
								Database.this.databaseName, name);
						var nextMeta = dbh2AgentManager.locateBucketMeta(
								Database.this.requireMasterAgent(), Database.this.masterName,
								Database.this.databaseName, name, bKey);
						if (!sameBucketRoute(bucketMeta, nextMeta)) {
							exceptionReloads++;
							attempt = 0;
							deadline = System.nanoTime() + Dbh2Agent.NotReadyRetryMaxMs * 1_000_000L;
							continue;
						}
					} catch (Throwable reloadEx) {
						if (reloadEx instanceof InterruptedException
								|| Task.getRootCause(reloadEx) instanceof InterruptedException) {
							Thread.currentThread().interrupt();
						}
						ex.addSuppressed(reloadEx);
					}
					throw Task.forceThrow(ex);
				}
				if (res.status() == Dbh2Agent.GetStatus.OK)
					return res.value();

				if (attempt > 0 && (deadline - System.nanoTime()) <= 0)
					break;
				if (res.status() == Dbh2Agent.GetStatus.MIGRATING || attempt > 0) {
					// 指数退避（25 -> 50 -> 100 -> 200ms），覆盖秒级 FROZEN 冻结窗口而不高频空转打爆 Master
					long sleepMs = Math.min(200L, 25L << Math.min(attempt, 3));
					try {
						Thread.sleep(sleepMs);
					} catch (InterruptedException ex) {
						Thread.currentThread().interrupt();
						throw new RuntimeException("find interrupted during retry", ex);
					}
				}
				dbh2AgentManager.reload(
						Database.this.requireMasterAgent(), Database.this.masterName,
						Database.this.databaseName, name);
				attempt++;
			}
			throw new RuntimeException("find failed after retries: " + databaseName + '.' + name);
		}

		/** 事务结束前不得修改或覆盖传入的键值字节，详见 {@link Dbh2Transaction}。 */
		@Override
		public void replace(Transaction t, ByteBuffer key, ByteBuffer value) {
			((Dbh2Transaction)t).replace(name, key, value);
		}

		/** 事务结束前不得修改或覆盖传入的键字节，详见 {@link Dbh2Transaction}。 */
		@Override
		public void remove(Transaction t, ByteBuffer key) {
			((Dbh2Transaction)t).remove(name, key);
		}

		@Override
		public long walk(TableWalkHandleRaw callback) throws Exception {
			return dbh2AgentManager.walk(requireMasterAgent(), masterName, databaseName, name, callback, false, null);
		}

		@Override
		public long walkKey(TableWalkKeyRaw callback) throws Exception {
			return dbh2AgentManager.walkKey(requireMasterAgent(), masterName, databaseName, name, callback, false, null);
		}

		@Override
		public long walkDesc(TableWalkHandleRaw callback) throws Exception {
			return dbh2AgentManager.walk(requireMasterAgent(), masterName, databaseName, name, callback, true, null);
		}

		@Override
		public long walkKeyDesc(TableWalkKeyRaw callback) throws Exception {
			return dbh2AgentManager.walkKey(requireMasterAgent(), masterName, databaseName, name, callback, true, null);
		}

		@Override
		public @Nullable ByteBuffer walk(@Nullable ByteBuffer exclusiveStartKey, int proposeLimit, TableWalkHandleRaw callback) throws Exception {
			return dbh2AgentManager.walk(requireMasterAgent(), masterName, databaseName, name,
					exclusiveStartKey, proposeLimit, callback, false, null);
		}

		@Override
		public @Nullable ByteBuffer walkKey(@Nullable ByteBuffer exclusiveStartKey, int proposeLimit, TableWalkKeyRaw callback) throws Exception {
			return dbh2AgentManager.walkKey(requireMasterAgent(), masterName, databaseName, name,
					exclusiveStartKey, proposeLimit, callback, false, null);
		}

		@Override
		public @Nullable ByteBuffer walkDesc(@Nullable ByteBuffer exclusiveStartKey, int proposeLimit, TableWalkHandleRaw callback) throws Exception {
			return dbh2AgentManager.walk(requireMasterAgent(), masterName, databaseName, name,
					exclusiveStartKey, proposeLimit, callback, true, null);
		}

		@Override
		public @Nullable ByteBuffer walkKeyDesc(@Nullable ByteBuffer exclusiveStartKey, int proposeLimit, TableWalkKeyRaw callback) throws Exception {
			return dbh2AgentManager.walkKey(requireMasterAgent(), masterName, databaseName, name,
					exclusiveStartKey, proposeLimit, callback, true, null);
		}

		@Override
		public void close() {
			closed = true;
			var f = retryFuture;
			retryFuture = null;
			if (f != null)
				f.cancel(false);
			if (!ready.isDone())
				ready.setException(new IllegalStateException("Dbh2Table closed: " + name));
			if (registered)
				tables.remove(name, this);
		}
	}
}
