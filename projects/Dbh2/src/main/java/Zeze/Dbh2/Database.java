package Zeze.Dbh2;

import java.net.URI;
import java.util.ArrayList;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import Zeze.Application;
import Zeze.Builtin.Dbh2.BPrepareBatch;
import Zeze.Builtin.Dbh2.Commit.BPrepareBatches;
import Zeze.Builtin.Dbh2.Master.BGetDataWithVersion;
import Zeze.Builtin.Dbh2.Master.BSaveDataWithSameVersion;
import Zeze.Builtin.Dbh2.Master.ClearInUse;
import Zeze.Builtin.Dbh2.Master.GetDataWithVersion;
import Zeze.Builtin.Dbh2.Master.SaveDataWithSameVersion;
import Zeze.Builtin.Dbh2.Master.SetInUse;
import Zeze.Builtin.Dbh2.Master.TryLock;
import Zeze.Builtin.Dbh2.Master.UnLock;
import Zeze.Config;
import Zeze.Dbh2.Master.MasterAgent;
import Zeze.IModule;
import Zeze.Net.Binary;
import Zeze.Serialize.ByteBuffer;
import Zeze.Transaction.LeaseFence;
import Zeze.Transaction.Procedure;
import Zeze.Transaction.TableWalkHandleRaw;
import Zeze.Transaction.TableWalkKeyRaw;
import Zeze.Util.KV;
import Zeze.Util.Task;
import Zeze.Util.TaskCompletionSource;
import Zeze.Util.TaskSpec;
import org.jspecify.annotations.Nullable;
import Zeze.Builtin.Dbh2.Master.BSetInUse;

/**
 * 适配zeze-Database
 */
public class Database extends Zeze.Transaction.Database {
	private final String masterName;
	private final String databaseName;
	private final MasterAgent masterAgent;
	private final Dbh2AgentManager dbh2AgentManager;

	public Database(@Nullable Application zeze, Dbh2AgentManager dbh2AgentManager, Config.DatabaseConf conf) {
		super(zeze, conf);

		this.dbh2AgentManager = dbh2AgentManager;
		// dbh2://ip:port/databaseName?user=xxx&passwd=xxx
		try {
			var url = new URI(getDatabaseUrl());
			masterName = url.getHost() + "_" + url.getPort();
			databaseName = new java.io.File(url.getPath()).getName();
			if (databaseName.contains("@"))
				throw new RuntimeException("databaseName: '@' is reserve.");
		} catch (Exception e) {
			throw new RuntimeException(e);
		}
		setDirectOperates(conf.isDisableOperates() ? new NullOperates() : new OperatesDbh2());

		masterAgent = dbh2AgentManager.openDatabase(masterName, databaseName);
	}

	public Dbh2AgentManager getAgentManager() {
		return dbh2AgentManager;
	}

	private final class OperatesDbh2 implements Operates {
		@Override
		public void setInUse(int localId, String global) {
			var r = new SetInUse();
			r.Argument.setLocalId(localId);
			r.Argument.setGlobal(global);

			r.SendForWait(masterAgent.getService().GetSocket()).await();

			switch (IModule.getErrorCode(r.getResultCode())) {
			case BSetInUse.eSuccess:
				return; // success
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
			r.SendForWait(masterAgent.getService().GetSocket()).await();

			// clear: 不检查结果，直接返回
			return IModule.getErrorCode(r.getResultCode());
		}

		@Override
		public KV<Long, Boolean> saveDataWithSameVersion(ByteBuffer key, ByteBuffer data, long version) {
			var r = new SaveDataWithSameVersion();
			r.Argument.setKey(new Binary(key));
			r.Argument.setData(new Binary(data));
			r.Argument.setVersion(version);
			r.SendForWait(masterAgent.getService().GetSocket()).await();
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
			r.SendForWait(masterAgent.getService().GetSocket()).await();
			var error = IModule.getErrorCode(r.getResultCode());
			if (error == BGetDataWithVersion.eDataNotExists)
				return null;
			// 瞬时错误必须抛异常，不得当作“无数据”返回 null 以免覆盖存量全局数据
			if (r.getResultCode() != 0)
				throw new RuntimeException("GetDataWithVersion error=" + error);
			var result = new DataWithVersion();
			result.data = ByteBuffer.Wrap(r.Result.getData());
			result.version = r.Result.getVersion();
			return result;
		}

		@Override
		public boolean tryLock() {
			var r = new TryLock();
			r.SendForWait(masterAgent.getService().GetSocket()).await();
			if (r.getResultCode() != 0)
				logger.info("TryLock error={}", IModule.getErrorCode(r.getResultCode()));
			return r.getResultCode() == 0;
		}

		@Override
		public void unlock() {
			var r = new UnLock();
			r.SendForWait(masterAgent.getService().GetSocket()).await();
			if (r.getResultCode() != 0)
				logger.warn("UnLock error={}", IModule.getErrorCode(r.getResultCode()));
		}
	}

	private final ConcurrentHashMap<String, Dbh2Table> tables = new ConcurrentHashMap<>();
	private volatile @Nullable Dbh2Table fenceTable;
	private final AtomicBoolean localCommitFenceWarned = new AtomicBoolean();

	@Override
	public boolean supportsLeaseFence() {
		// 多服范式 D 要求独立 CommitServer（LocalCommit=false），否则 GS 崩溃带走进程内 CommitRocks 将致 2PC 栅栏键永久死锁
		var cfg = dbh2AgentManager.getDbh2Config();
		return cfg != null && !cfg.isLocalCommit();
	}

	private Dbh2Table getOrCreateFenceTable() {
		var t = fenceTable;
		if (t != null)
			return t;
		// 避免持有 Database.lock() 等待远程建表 waitReady()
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
		var cfg = dbh2AgentManager.getDbh2Config();
		if (cfg != null && cfg.isLocalCommit() && localCommitFenceWarned.compareAndSet(false, true)) {
			logger.warn("Dbh2 LeaseFence enabled with LocalCommit=true (in-process coordinator). "
					+ "Multi-GS production deployments should use a dedicated CommitServer (LocalCommit=false) "
					+ "so 2PC commitPoint/redo survives GS crash.");
		}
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
				// 同 2PC 事务校验单调底线哨兵（跨分裂桶亦持 Lockey 串行）并按缺失才激活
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
				if (System.nanoTime() >= deadlineNanos)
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
					if (System.nanoTime() >= deadlineNanos)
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
			// 先原子推进单调底线哨兵（与并发 activateFenceSlot 经 Lockey 串行），再分块删除旧墓碑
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
			dbh2AgentManager.reload(masterAgent, masterName, databaseName, LeaseFence.TABLE_NAME);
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
	public void close() {
		var ft = fenceTable;
		fenceTable = null;
		if (ft != null)
			ft.close();
		super.close();
	}

	@Override
	public Table openTable(String name, int id) {
		if (name.contains("@"))
			throw new RuntimeException("'@' is reserve.");

		var special = "___"; // prefix table 使用这个最后
		var idx = name.indexOf(special);
		if (idx >= 0) {
			var tableName = name.substring(idx + special.length());
			var table = tables.compute(tableName, (key, current) -> {
				var shared = current != null ? current : new Dbh2Table(key, true, false);
				shared.addRef();
				return shared;
			});
			// 在 ConcurrentHashMap.compute 桶锁外发起异步建表 RPC，避免阻塞其他前缀表 open/close
			table.startCreateIfNeeded();
			return new Dbh2PrefixTable(table, id, false);
		}
		// 这里不使用tables。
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
		private static final int TABLE_PREFIX = 4; // sizeof(int)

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

		@Override
		public void replace(Transaction t, ByteBuffer key, ByteBuffer value) {
			var txn = (Dbh2Transaction)t;
			txn.replace(table.getName(), addPrefix(key), value);
		}

		@Override
		public void remove(Transaction t, ByteBuffer key) {
			var txn = (Dbh2Transaction)t;
			txn.remove(table.getName(), addPrefix(key));
		}

		@Override
		public long walk(TableWalkHandleRaw callback) throws Exception {
			return dbh2AgentManager.walk(masterAgent, masterName, databaseName,
					table.getName(), callback, false, prefix);
		}

		@Override
		public long walkKey(TableWalkKeyRaw callback) throws Exception {
			return dbh2AgentManager.walkKey(masterAgent, masterName, databaseName,
					table.getName(), callback, false, prefix);
		}

		@Override
		public long walkDesc(TableWalkHandleRaw callback) throws Exception {
			return dbh2AgentManager.walk(masterAgent, masterName, databaseName,
					table.getName(), callback, true, prefix);
		}

		@Override
		public long walkKeyDesc(TableWalkKeyRaw callback) throws Exception {
			return dbh2AgentManager.walkKey(masterAgent, masterName, databaseName,
					table.getName(), callback, true, prefix);
		}

		// 【注意】
		// 由于prefix使用了exclusiveStartKey的api实现，
		// 所以如果Dbh2PrefixTable的key是空的，那么遍历的时候，这条记录会被忽略。
		// 目前zeze不会使用空的key，所以没问题。

		@Override
		public @Nullable ByteBuffer walk(@Nullable ByteBuffer exclusiveStartKey,
										 int proposeLimit, TableWalkHandleRaw callback) throws Exception {
			return removePrefix(dbh2AgentManager.walk(masterAgent, masterName, databaseName, table.getName(),
					addPrefix(exclusiveStartKey), proposeLimit, callback, false, prefix));
		}

		@Override
		public @Nullable ByteBuffer walkKey(@Nullable ByteBuffer exclusiveStartKey,
											int proposeLimit, TableWalkKeyRaw callback) throws Exception {
			return removePrefix(dbh2AgentManager.walkKey(masterAgent, masterName, databaseName, table.getName(),
					addPrefix(exclusiveStartKey), proposeLimit, callback, false, prefix));
		}

		@Override
		public @Nullable ByteBuffer walkDesc(@Nullable ByteBuffer exclusiveStartKey,
											 int proposeLimit, TableWalkHandleRaw callback) throws Exception {
			// desc 空起点游标传 null（避免 addPrefix(null) 产生裸前缀定位到错误区间），非空游标加前缀
			return removePrefix(dbh2AgentManager.walk(masterAgent, masterName, databaseName, table.getName(),
					exclusiveStartKey != null ? addPrefix(exclusiveStartKey) : null, proposeLimit, callback, true, prefix));
		}

		@Override
		public @Nullable ByteBuffer walkKeyDesc(@Nullable ByteBuffer exclusiveStartKey,
												int proposeLimit, TableWalkKeyRaw callback) throws Exception {
			return removePrefix(dbh2AgentManager.walkKey(masterAgent, masterName, databaseName, table.getName(),
					exclusiveStartKey != null ? addPrefix(exclusiveStartKey) : null, proposeLimit, callback, true, prefix));
		}
	}

	public class Dbh2Transaction implements Zeze.Transaction.Database.Transaction {
		private final BPrepareBatches.Data batches = new BPrepareBatches.Data();
		// 每表在事务内固定一次路由快照，避免同事务内逐键查路由撞上并发 reload 把分裂前后键同时发往新旧两桶
		private final java.util.HashMap<String, Zeze.Dbh2.Master.MasterTable.Data> tableRouteSnapshots =
				new java.util.HashMap<>(4);
		private boolean fenced;

		@Override
		public void commit() {
			if (fenced) {
				for (var pb : batches.getDatas().values())
					pb.getBatch().setFenced(true);
			}
			dbh2AgentManager.commit(batches);
		}

		private String locateBucketConsistent(String tableName, Binary key) {
			if (masterAgent == null)
				return dbh2AgentManager.locateBucket(null, masterName, databaseName, tableName, key);
			var snapshot = tableRouteSnapshots.computeIfAbsent(tableName,
					t -> dbh2AgentManager.getTableBucketsSnapshot(masterAgent, masterName, databaseName, t));
			if (snapshot == null)
				return dbh2AgentManager.locateBucket(masterAgent, masterName, databaseName, tableName, key);
			var bucket = snapshot.locate(key);
			if (bucket == null)
				return dbh2AgentManager.locateBucket(masterAgent, masterName, databaseName, tableName, key);
			return bucket.getRaftConfig();
		}

		// 传入的 key/value 由内部直接引用直至提交，调用返回后不得再修改其底层数组
		public void replace(String tableName, ByteBuffer key, ByteBuffer value) {
			putInternal(tableName, key, value, 0);
		}

		/** 带服务端原子栅栏前提校验的写入（在桶持 Lockey 阶段校验）。 */
		public void replaceGuarded(String tableName, ByteBuffer key, ByteBuffer value, int guardMode) {
			putInternal(tableName, key, value, guardMode);
		}

		private void putInternal(String tableName, ByteBuffer key, ByteBuffer value, int guardMode) {
			if (key.size() <= 0)
				throw new IllegalArgumentException("key.size <= 0.");
			if (value.size() <= 0)
				throw new RuntimeException("value.size <= 0.");
			if (guardMode != 0 || LeaseFence.TABLE_NAME.equals(tableName))
				fenced = true;
			var bKey = new Binary(key.Bytes, key.ReadIndex, key.size());
			var bValue = new Binary(value.Bytes, value.ReadIndex, value.size());
			var agent = locateBucketConsistent(tableName, bKey);
			var batch = batches.getDatas().computeIfAbsent(agent,
					_agent_ -> new BPrepareBatch.Data(masterName, databaseName, tableName, null));
			if (guardMode == AbstractDbh2.eFenceAdvanceActive) {
				var existing = batch.getBatch().getPuts().get(bKey);
				if (existing != null) {
					var nextBb = ByteBuffer.Wrap(bValue);
					long nextSeq = LeaseFence.decodeKvFenceSeq(nextBb);
					// 单笔 2PC 批对同一槽位仅携带一条最终值，严禁同事务二次覆盖跳过首次 nextSeq 的服务端校验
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

		public void remove(String tableName, ByteBuffer key) {
			if (key.size() <= 0)
				throw new IllegalArgumentException("key.size <= 0.");
			if (LeaseFence.TABLE_NAME.equals(tableName))
				fenced = true;
			var bKey = new Binary(key.Bytes, key.ReadIndex, key.size());
			var agent = locateBucketConsistent(tableName, bKey);
			var batch = batches.getDatas().computeIfAbsent(agent,
					_agent_ -> new BPrepareBatch.Data(masterName, databaseName, tableName, null));
			batch.getBatch().getPuts().remove(bKey);
			batch.getBatch().getFenceGuards().remove(bKey);
			batch.getBatch().getDeletes().add(bKey);
		}

		@Override
		public void rollback() {
		}

		@Override
		public void close() throws Exception {
		}
	}

	public class Dbh2Table extends Zeze.Transaction.Database.AbstractKVTable {
		private final String name;
		// 仅通过 prefix 路径登记到 tables 共享映射的实例为 true，decRef 时才可移除条目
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

		// 建表重试总预算（覆盖 master/manager 重启与扩容空窗）
		static volatile long createTableRetryBudgetMs = 5 * 60_000L;

		public Dbh2Table(String tableName, boolean registered) {
			this(tableName, registered, true);
		}

		private Dbh2Table(String tableName, boolean registered, boolean startImmediately) {
			this.name = tableName;
			this.registered = registered;
			if (startImmediately)
				startCreateIfNeeded();
		}

		void startCreateIfNeeded() {
			if (createStarted.compareAndSet(false, true)) {
				// 第一次立即发起，重试才有延迟。
				createTableWithRetry(1_000, System.currentTimeMillis() + createTableRetryBudgetMs);
			}
		}

		// 建表异步指数退避重试（上限 30s，总预算内）：仅对幂等可重试的暂时性失败码重试，其余错误立即失败；close() 立即终止重试
		private void createTableWithRetry(long retryDelayMs, long deadlineMs) {
			if (closed)
				return;
			dbh2AgentManager.createTableAsync(
					Database.this.masterAgent, Database.this.masterName,
					Database.this.databaseName, name,
					(rc, _isNew) -> {
						if (closed)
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
						if (System.currentTimeMillis() >= deadlineMs) {
							ready.setException(new RuntimeException("createTable retry budget exhausted: rc=" + rc));
							return;
						}
						var f = TaskSpec.ofAction(() -> createTableWithRetry(
								Math.min(retryDelayMs * 2, 30_000L), deadlineMs))
								.name("Dbh2Table.CreateRetry")
								.scheduleNow(retryDelayMs);
						retryFuture = f;
						if (closed)
							f.cancel(false);
					});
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

		@Override
		public @Nullable ByteBuffer find(ByteBuffer key) {
			var bKey = new Binary(key.Bytes, key.ReadIndex, key.size());
			String redirectRaft = null;
			long deadline = System.nanoTime() + Dbh2Agent.NotReadyRetryMaxMs * 1_000_000L;
			for (int attempt = 0; attempt < 32; ++attempt) {
				var raft = redirectRaft != null ? redirectRaft : dbh2AgentManager.locateBucket(
						Database.this.masterAgent, Database.this.masterName,
						Database.this.databaseName, name,
						bKey);
				redirectRaft = null;
				var agent = dbh2AgentManager.openBucket(raft);
				var kv = agent.get(Database.this.databaseName, name, bKey);
				if (kv.getKey())
					return kv.getValue();

				var redirect = agent.consumeLastRedirectRaftConfig();
				if (redirect != null && !redirect.equals(raft)) {
					redirectRaft = redirect;
					dbh2AgentManager.startRefreshMasterTable(
							Database.this.masterName, Database.this.databaseName, name);
					continue;
				}
				// 桶不匹配且未带重定向目标：刷新 Master 路由，在异步 settle 窗口内限时退避重试
				if (attempt > 0 && System.nanoTime() >= deadline)
					break;
				if (attempt > 0) {
					try {
						Thread.sleep(Math.min(200L, 20L * attempt));
					} catch (InterruptedException ex) {
						Thread.currentThread().interrupt();
						throw new RuntimeException("find interrupted during bucket mismatch retry", ex);
					}
				}
				dbh2AgentManager.reload(
						Database.this.masterAgent, Database.this.masterName,
						Database.this.databaseName, name);
			}
			throw new RuntimeException("fail too many try.");
		}

		@Override
		public void replace(Transaction t, ByteBuffer key, ByteBuffer value) {
			var txn = (Dbh2Transaction)t;
			try {
				txn.replace(name, key, value);
			} catch (Exception e) {
				throw new RuntimeException(e);
			}
		}

		@Override
		public void remove(Transaction t, ByteBuffer key) {
			var txn = (Dbh2Transaction)t;
			try {
				txn.remove(name, key);
			} catch (Exception e) {
				throw new RuntimeException(e);
			}
		}

		@Override
		public long walk(TableWalkHandleRaw callback) throws Exception {
			return dbh2AgentManager.walk(masterAgent, masterName, databaseName, name, callback, false, null);
		}

		@Override
		public long walkKey(TableWalkKeyRaw callback) throws Exception {
			return dbh2AgentManager.walkKey(masterAgent, masterName, databaseName, name, callback, false, null);
		}

		@Override
		public long walkDesc(TableWalkHandleRaw callback) throws Exception {
			return dbh2AgentManager.walk(masterAgent, masterName, databaseName, name, callback, true, null);
		}

		@Override
		public long walkKeyDesc(TableWalkKeyRaw callback) throws Exception {
			return dbh2AgentManager.walkKey(masterAgent, masterName, databaseName, name, callback, true, null);
		}

		@Override
		public @Nullable ByteBuffer walk(@Nullable ByteBuffer exclusiveStartKey, int proposeLimit, TableWalkHandleRaw callback) throws Exception {
			return dbh2AgentManager.walk(masterAgent, masterName, databaseName, name,
					exclusiveStartKey, proposeLimit, callback, false, null);
		}

		@Override
		public @Nullable ByteBuffer walkKey(@Nullable ByteBuffer exclusiveStartKey, int proposeLimit, TableWalkKeyRaw callback) throws Exception {
			return dbh2AgentManager.walkKey(masterAgent, masterName, databaseName, name,
					exclusiveStartKey, proposeLimit, callback, false, null);
		}

		@Override
		public @Nullable ByteBuffer walkDesc(@Nullable ByteBuffer exclusiveStartKey, int proposeLimit, TableWalkHandleRaw callback) throws Exception {
			return dbh2AgentManager.walk(masterAgent, masterName, databaseName, name,
					exclusiveStartKey, proposeLimit, callback, true, null);
		}

		@Override
		public @Nullable ByteBuffer walkKeyDesc(@Nullable ByteBuffer exclusiveStartKey, int proposeLimit, TableWalkKeyRaw callback) throws Exception {
			return dbh2AgentManager.walkKey(masterAgent, masterName, databaseName, name,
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

	public static class Dbh2Operates implements Zeze.Transaction.Database.Operates {
		@Override
		public void setInUse(int localId, String global) {
		}

		@Override
		public int clearInUse(int localId, String global) {
			return 0;
		}

		@Override
		public @Nullable KV<Long, Boolean> saveDataWithSameVersion(ByteBuffer key, ByteBuffer data, long version) {
			return null;
		}

		@Override
		public @Nullable DataWithVersion getDataWithVersion(ByteBuffer key) {
			return null;
		}
	}
}
