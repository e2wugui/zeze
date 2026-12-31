package Zeze.Transaction;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ThreadLocalRandom;
import Zeze.Application;
import Zeze.Config;
import Zeze.Serialize.ByteBuffer;
import Zeze.Util.Cleanup;
import Zeze.Util.KV;
import Zeze.Util.Task;
import org.jspecify.annotations.Nullable;
import org.tikv.common.BytePairWrapper;
import org.tikv.common.ByteWrapper;
import org.tikv.common.TiConfiguration;
import org.tikv.common.TiSession;
import org.tikv.common.exception.KeyException;
import org.tikv.common.exception.RawCASConflictException;
import org.tikv.common.key.Key;
import org.tikv.common.operation.iterator.ConcreteScanIterator;
import org.tikv.common.util.ConcreteBackOffer;
import org.tikv.kvproto.Kvrpcpb;
import org.tikv.kvproto.TikvGrpc;
import org.tikv.raw.RawKVClient;
import org.tikv.shade.com.google.protobuf.ByteString;
import org.tikv.txn.KVClient;
import org.tikv.txn.TwoPhaseCommitter;

/**
 * TiKV 数据库后端：raw 模式（atomic-for-CAS 条件写）与 distTxn 两阶段提交模式两种形态，
 * 提供前缀隔离的 KV 表与 Operates 实现；两种模式的数据不能互通。
 */
public class DatabaseTikv extends Database {
	private volatile @Nullable TiConfiguration config;
	private volatile @Nullable TiSession session;
	private volatile @Nullable RawKVClient client;
	private volatile @Nullable KVClient txnClient;
	private final boolean distTxn; // 是否启用分布式事务. 注意两种模式的数据不能互通
	private volatile @Nullable TikvTable fenceTable;

	public DatabaseTikv(@Nullable Application zeze, Config.DatabaseConf conf) {
		super(zeze, conf);
		distTxn = conf.isDistTxn();
	}

	@Override
	protected void startDatabase() {
		var cfg = distTxn ? TiConfiguration.createDefault(getDatabaseUrl())
				: TiConfiguration.createRawDefault(getDatabaseUrl());
		if (!distTxn)
			cfg.setEnableAtomicForCAS(true);
		config = cfg;
		var s = session = TiSession.create(cfg);
		if (distTxn)
			txnClient = s.createKVClient();
		else
			client = s.createRawClient();
		setDirectOperates(getConf().isDisableOperates() ? new NullOperates() : new OperatesTikv());
	}

	private TiConfiguration requireConfig() {
		var cfg = config;
		if (cfg == null)
			throw new IllegalStateException("DatabaseTikv not started: " + getDatabaseUrl());
		return cfg;
	}

	private TiSession requireSession() {
		var s = session;
		if (s == null)
			throw new IllegalStateException("DatabaseTikv not started: " + getDatabaseUrl());
		return s;
	}

	@Override
	public AbstractKVTable openTable(String name, int id) {
		return new TikvTable(name);
	}

	@Override
	public Transaction beginTransaction() {
		return distTxn ? new TikvDistTrans() : new TikvTrans();
	}

	@Override
	public boolean supportsLeaseFence() {
		return distTxn;
	}

	/** TiKV 2PC 进入 commitPrimaryKey 后的不确定异常，绝不可归类为确定性可重试写冲突。 */
	private static final class UncertainCommitException extends RuntimeException {
		UncertainCommitException(Throwable cause) {
			super("TiKV primary key commit outcome uncertain", cause);
		}
	}

	private static boolean isUncertainCommit(Throwable e) {
		for (Throwable t = e; t != null; t = t.getCause()) {
			if (t instanceof UncertainCommitException)
				return true;
		}
		return false;
	}

	/**
	 * 识别 commitPrimaryKey 返回的确定性未提交失败（如主锁已被回滚导致 TxnLockNotFound / TxnNotFound、
	 * CommitTsExpired、WriteConflict 等）：TiKV 已明确拒绝提交，不属于结果不明的 UncertainCommitException。
	 */
	private static boolean isDeterministicPrimaryCommitAborted(Throwable e) {
		for (Throwable t = e; t != null; t = t.getCause()) {
			if (t instanceof KeyException ke) {
				var err = ke.getKeyErr();
				if (err != null) {
					if (err.hasTxnNotFound() || err.hasConflict() || err.hasAlreadyExist()
							|| err.hasDeadlock() || err.hasCommitTsExpired()
							|| err.hasCommitTsTooLarge() || err.hasAssertionFailed()
							|| !err.getAbort().isEmpty()) {
						return true;
					}
					var retryable = err.getRetryable();
					if (retryable != null && (retryable.contains("TxnLockNotFound")
							|| retryable.contains("TxnNotFound")
							|| retryable.contains("txn lock not found"))) {
						return true;
					}
				}
			}
			var msg = t.getMessage();
			if (msg != null && (msg.contains("TxnLockNotFound") || msg.contains("TxnNotFound")
					|| msg.contains("txn lock not found"))) {
				return true;
			}
		}
		return false;
	}

	/** prewriteSecondaryKeys 失败后尽力立即发送 KvBatchRollback 清理主锁，避免主锁残留 10s 阻塞后续重试。 */
	private void rollbackPrimaryKeyBestEffort(byte[] pKey, long startTs) {
		try {
			var keyBs = ByteString.copyFrom(pKey);
			var s = requireSession();
			var pair = s.getRegionManager().getRegionStorePairByKey(keyBs);
			if (pair == null || pair.first == null || pair.second == null)
				return;
			var channel = s.getChannelFactory().getChannel(
					pair.second.getAddress(), s.getPDClient().getHostMapping());
			var req = Kvrpcpb.BatchRollbackRequest.newBuilder()
					.setContext(pair.first.getLeaderContext())
					.setStartVersion(startTs)
					.addKeys(keyBs)
					.build();
			TikvGrpc.newBlockingStub(channel)
					.withDeadlineAfter(2, java.util.concurrent.TimeUnit.SECONDS)
					.kvBatchRollback(req);
		} catch (Throwable ex) {
			logger.debug("tikv best-effort rollbackPrimaryKey failed (will expire via lock TTL): startTs={}", startTs, ex);
		}
	}

	@Override
	public boolean isTransientWriteConflict(Throwable e) {
		if (!distTxn || isUncertainCommit(e))
			return false;
		for (Throwable t = e; t != null; t = t.getCause()) {
			var name = t.getClass().getSimpleName();
			if (name.contains("KeyException") || name.contains("LockException")
					|| name.contains("WriteConflict")) {
				return true;
			}
			var msg = t.getMessage();
			if (msg != null && (msg.contains("WriteConflict") || msg.contains("write conflict")
					|| msg.contains("Key is locked") || msg.contains("Deadlock"))) {
				return true;
			}
		}
		return false;
	}

	private static void sleepBeforeTikvRetry(int attempt, Throwable cause) {
		try {
			long base = Math.min(200L, 10L << Math.min(attempt, 4));
			long jitter = ThreadLocalRandom.current().nextLong(Math.max(1L, base / 2));
			Thread.sleep(base + jitter);
		} catch (InterruptedException ie) {
			Thread.currentThread().interrupt();
			throw Task.forceThrow(cause);
		}
	}

	private TikvTable getOrCreateFenceTable() {
		var t = fenceTable;
		if (t != null)
			return t;
		lock();
		try {
			t = fenceTable;
			if (t == null) {
				t = new TikvTable(LeaseFence.TABLE_NAME);
				fenceTable = t;
			}
			return t;
		} finally {
			unlock();
		}
	}

	@Override
	public void ensureLeaseFenceTable() {
		if (!distTxn)
			throw new UnsupportedOperationException("TiKV Raw mode does not support transactional lease fence");
		getOrCreateFenceTable();
	}

	@Override
	public void activateFenceSlot(String deploymentId, long permissionEpoch, int slotId) {
		if (!distTxn)
			throw new UnsupportedOperationException("TiKV Raw mode does not support transactional lease fence");
		var table = getOrCreateFenceTable();
		var floorKey = LeaseFence.encodeKvFloorKey(deploymentId);
		var floorKeyBs = table.prefixedKey(floorKey);
		var key = LeaseFence.encodeKvFenceKey(deploymentId, permissionEpoch, slotId);
		var keyBs = table.prefixedKey(key);
		var kvClient = requireTxnClient();
		long deadlineNanos = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(20);
		int attempt = 0;
		while (true) {
			attempt++;
			long startTs = requireSession().getTimestamp().getVersion();
			var floorRaw = kvClient.get(floorKeyBs, startTs);
			long curFloor = 0L;
			if (floorRaw != null && floorRaw.size() >= 9) {
				var fbb = ByteBuffer.Wrap(floorRaw.toByteArray());
				curFloor = LeaseFence.decodeKvFenceSeq(fbb);
				if (permissionEpoch < curFloor) {
					throw new LeaseFence.FenceRejectedException(permissionEpoch, slotId, 0L,
							"tikv lease fence activate rejected below GC floor: deployment=" + deploymentId
									+ ", epoch=" + permissionEpoch + ", floor=" + curFloor);
				}
			}
			var existing = kvClient.get(keyBs, startTs);
			if (existing != null && !existing.isEmpty())
				return; // 已存在（ACTIVE 或 REVOKED 墓碑均保留，绝不覆盖）
			try (var txn = new TikvDistTrans(startTs)) {
				// 同事务重写底线哨兵触发 Percolator WriteConflict，消除 SI 写偏斜（与 gcRevokedFences 严格串行）
				table.replace(txn, floorKey, LeaseFence.encodeKvFenceValue(LeaseFence.STATE_FLOOR, curFloor));
				table.replace(txn, key, LeaseFence.encodeKvFenceValue(LeaseFence.STATE_ACTIVE, 0L));
				txn.commit();
				return;
			} catch (Exception e) {
				// 并发写冲突在时间预算内退避重读确认
				if (System.nanoTime() >= deadlineNanos)
					throw Task.forceThrow(e);
				sleepBeforeTikvRetry(attempt, e);
			}
		}
	}

	@Override
	public void checkAndAdvanceFence(Transaction tx, String deploymentId, long permissionEpoch, int slotId, long nextSeq) {
		if (!distTxn)
			throw new UnsupportedOperationException("TiKV Raw mode does not support transactional lease fence");
		var dist = (TikvDistTrans)tx;
		var table = getOrCreateFenceTable();
		var key = LeaseFence.encodeKvFenceKey(deploymentId, permissionEpoch, slotId);
		var staged = dist.getStaged(table.prefixedKeyBB(key));
		final byte[] curBytes;
		if (staged != null) {
			curBytes = staged;
		} else {
			var keyBs = table.prefixedKey(key);
			// 复用当前 TikvDistTrans 的 startTs 读取栅栏快照，并将推进后的 seq 写入同一 2PC 写集触发 Percolator WriteConflict。
			var raw = requireTxnClient().get(keyBs, dist.startTs);
			curBytes = raw != null ? raw.toByteArray() : null;
		}
		if (curBytes == null || curBytes.length < 9) {
			throw new LeaseFence.FenceRejectedException(permissionEpoch, slotId, nextSeq,
					"tikv lease fence missing/corrupt: deployment=" + deploymentId + ", epoch=" + permissionEpoch + ", slot=" + slotId);
		}
		var valBb = ByteBuffer.Wrap(curBytes);
		int state = LeaseFence.decodeKvFenceState(valBb);
		long curSeq = LeaseFence.decodeKvFenceSeq(valBb);
		if (state != LeaseFence.STATE_ACTIVE || curSeq >= nextSeq) {
			throw new LeaseFence.FenceRejectedException(permissionEpoch, slotId, nextSeq,
					"tikv lease fence rejected: state=" + state + ", curSeq=" + curSeq + ", nextSeq=" + nextSeq);
		}
		table.replace(dist, key, LeaseFence.encodeKvFenceValue(LeaseFence.STATE_ACTIVE, nextSeq));
	}

	@Override
	public void revokeFenceEpoch(String deploymentId, long permissionEpoch, int maxSlots) {
		if (!distTxn)
			throw new UnsupportedOperationException("TiKV Raw mode does not support transactional lease fence");
		var table = getOrCreateFenceTable();
		var tombstone = LeaseFence.encodeKvFenceValue(LeaseFence.STATE_REVOKED, Long.MAX_VALUE);
		// 对齐显式 OLTP Percolator Lock TTL（10s）：使用 60s 墙钟截止预算，防止僵尸 prewrite 锁未过期前提前耗尽重试
		long deadlineNanos = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(60);
		int attempt = 0;
		while (true) {
			attempt++;
			try (var txn = new TikvDistTrans()) {
				for (int slot = 0; slot < maxSlots; slot++) {
					var key = LeaseFence.encodeKvFenceKey(deploymentId, permissionEpoch, slot);
					table.replace(txn, key, tombstone);
				}
				txn.commit();
				return;
			} catch (Exception e) {
				if (attempt < 16 && System.nanoTime() < deadlineNanos) {
					sleepBeforeTikvRetry(attempt, e);
					continue;
				}
				// 批量事务高并发冲突时降级为逐槽位独立 2PC，并在剩余 60s 预算内重试覆盖 Percolator Lock TTL
				for (int slot = 0; slot < maxSlots; slot++) {
					var key = LeaseFence.encodeKvFenceKey(deploymentId, permissionEpoch, slot);
					int sa = 0;
					while (true) {
						sa++;
						try (var stxn = new TikvDistTrans()) {
							table.replace(stxn, key, tombstone);
							stxn.commit();
							break;
						} catch (Exception se) {
							if (System.nanoTime() >= deadlineNanos)
								throw Task.forceThrow(se);
							sleepBeforeTikvRetry(sa, se);
						}
					}
				}
				return;
			}
		}
	}

	@Override
	public void gcRevokedFences(String deploymentId, long minActiveEpoch) {
		if (!distTxn)
			return;
		try {
			var table = getOrCreateFenceTable();
			// 先原子推进单调底线哨兵（与并发 activateFenceSlot 经 Percolator WriteConflict 串行），再分块删除旧墓碑
			var floorKey = LeaseFence.encodeKvFloorKey(deploymentId);
			var floorKeyBs = table.prefixedKey(floorKey);
			var kvClient = requireTxnClient();
			for (int attempt = 0; attempt < 16; attempt++) {
				long startTs = requireSession().getTimestamp().getVersion();
				var floorRaw = kvClient.get(floorKeyBs, startTs);
				long curFloor = floorRaw != null && floorRaw.size() >= 9
						? LeaseFence.decodeKvFenceSeq(ByteBuffer.Wrap(floorRaw.toByteArray()))
						: 0L;
				if (curFloor >= minActiveEpoch)
					break;
				try (var txn = new TikvDistTrans(startTs)) {
					table.replace(txn, floorKey, LeaseFence.encodeKvFenceValue(LeaseFence.STATE_FLOOR, minActiveEpoch));
					txn.commit();
					break;
				} catch (Exception e) {
					if (attempt == 15)
						throw e;
					sleepBeforeTikvRetry(attempt, e);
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
				try (var txn = new TikvDistTrans()) {
					for (int j = i; j < end; j++)
						table.remove(txn, toDelete.get(j));
					txn.commit();
				}
			}
		} catch (Exception e) {
			logger.warn("tikv gcRevokedFences failed: deployment={}, minActiveEpoch={}", deploymentId, minActiveEpoch, e);
		}
	}

	private RawKVClient requireClient() {
		var c = client;
		if (c == null)
			throw new IllegalStateException("TiKV raw client not initialized (distTxn=true): " + getDatabaseUrl());
		return c;
	}

	private KVClient requireTxnClient() {
		var c = txnClient;
		if (c == null)
			throw new IllegalStateException("TiKV txn client not initialized (distTxn=false): " + getDatabaseUrl());
		return c;
	}

	@Override
	protected void closeDatabase(Cleanup errors) {
		var tc = txnClient;
		var c = client;
		var s = session;
		txnClient = null;
		client = null;
		session = null;
		config = null;
		if (tc != null)
			errors.run(tc::close);
		if (c != null)
			errors.run(c::close);
		if (s != null)
			errors.run(s::close);
	}

	private final class OperatesTikv implements Operates {
		private final TikvTable table;

		public OperatesTikv() {
			var schemaTableName = "Zeze_OperatesTikv_Schemas";
			table = new TikvTable(schemaTableName);
		}

		@Override
		public KV<Long, Boolean> saveDataWithSameVersion(ByteBuffer key, ByteBuffer data, long version) {
			lock();
			try {
				return distTxn ? saveDataWithSameVersionDistTxn(key, data, version)
						: saveDataWithSameVersionRaw(key, data, version);
			} finally {
				unlock();
			}
		}

		// raw 模式：以完整旧值做服务端原子 compareAndSet，冲突返回 false 供上层重试。
		private KV<Long, Boolean> saveDataWithSameVersionRaw(
				ByteBuffer key, ByteBuffer data, long version) {
			var keyBs = table.prefixedKey(key);
			var rawClient = requireClient();
			var oldValue = rawClient.get(keyBs);
			var oldRaw = oldValue.isEmpty() || oldValue.get().isEmpty() ? null : oldValue.get();
			if (oldRaw != null) {
				var oldDv = new DataWithVersion();
				oldDv.decode(ByteBuffer.Wrap(oldRaw.toByteArray()));
				if (oldDv.version != version)
					return KV.create(version, false);
			}

			var dv = new DataWithVersion();
			dv.version = version + 1;
			dv.data = data;
			var bb = ByteBuffer.Allocate(5 + 9 + dv.data.size());
			dv.encode(bb);
			var newBs = ByteString.copyFrom(bb.Bytes, bb.ReadIndex, bb.size());
			try {
				rawClient.compareAndSet(keyBs, Optional.ofNullable(oldRaw), newBs);
			} catch (RawCASConflictException e) {
				return KV.create(version, false);
			}
			return KV.create(dv.version, true);
		}

		// distTxn 模式：快照读与 2PC 提交共用同一 start_ts 实现乐观并发控制（OCC）。
		private KV<Long, Boolean> saveDataWithSameVersionDistTxn(
				ByteBuffer key, ByteBuffer data, long version) {
			var keyBs = table.prefixedKey(key);
			var startTs = requireSession().getTimestamp().getVersion();
			var kvClient = requireTxnClient();
			var oldRead = kvClient.get(keyBs, startTs);
			var oldRaw = oldRead == null || oldRead.isEmpty() ? null : oldRead;
			if (oldRaw != null) {
				var oldDv = new DataWithVersion();
				oldDv.decode(ByteBuffer.Wrap(oldRaw.toByteArray()));
				if (oldDv.version != version)
					return KV.create(version, false);
			}

			var dv = new DataWithVersion();
			dv.version = version + 1;
			dv.data = data;
			var bb = ByteBuffer.Allocate(5 + 9 + dv.data.size());
			dv.encode(bb);
			try (var txn = (TikvDistTrans)beginTransaction()) {
				table.replace(txn, key, bb);
				txn.commit(startTs);
			} catch (Exception e) {
				// 若 commitPrimaryKey 回包不确定（UncertainCommitException）：严禁按字节内容相等反推成功！
				// 控制面 electLeader 等载荷无调用方唯一 nonce，两个竞态节点可能写入完全相同字节导致双主脑裂；
				// 必须将不确定异常直接抛出，由上层控制面基于 allocNonce 或重读任期做语义恢复。
				if (isUncertainCommit(e))
					throw Task.forceThrow(e);
				// 确认预提交或主锁已回滚冲突（KeyLocked/LockException/WriteConflict/TxnLockNotFound）：返回 false 供上层 CAS 重试
				if (isTransientWriteConflict(e))
					return KV.create(version, false);
				// 其余未进入 commitPrimaryKey 的异常：仅当重读确认版本已被他方推进时按 CAS 输家返回 false，
				// 绝不凭载荷相等臆断“是自己提交成功”；版本未变则重抛原始异常。
				try {
					var current = kvClient.get(keyBs, requireSession().getTimestamp().getVersion());
					if (current != null && !current.isEmpty()) {
						var curDv = new DataWithVersion();
						curDv.decode(ByteBuffer.Wrap(current.toByteArray()));
						if (curDv.version != version)
							return KV.create(version, false);
					}
				} catch (Exception diag) {
					e.addSuppressed(diag);
				}
				throw Task.forceThrow(e);
			}
			return KV.create(dv.version, true);
		}

		@Override
		public DataWithVersion getDataWithVersion(ByteBuffer key) {
			lock();
			try {
				var dv = new DataWithVersion();
				var value = table.find(key);
				if (value != null)
					dv.decode(value);
				return dv;
			} finally {
				unlock();
			}
		}

		@Override
		public void setInUse(int localId, String global) {
		}

		@Override
		public int clearInUse(int localId, String global) {
			return 0;
		}
	}

	private final class TikvTable extends AbstractKVTable {
		private final byte[] keyPrefix;
		private final String name;

		@Override
		public DatabaseTikv getDatabase() {
			return DatabaseTikv.this;
		}

		// 这个属性用来忽略Schemas兼容判断的，而 tikv 不会在测试环境下使用，而且不能直接支持删表操作，所以总是返回false。
		// 即Schemas兼容总是不会被忽略。
		@Override
		public boolean isNew() {
			return false;
		}

		public TikvTable(String name) {
			this.name = name;
			var nameUtf8 = name.getBytes(StandardCharsets.UTF_8);
			keyPrefix = new byte[nameUtf8.length + 1];
			System.arraycopy(nameUtf8, 0, keyPrefix, 0, nameUtf8.length);
		}

		@Override
		public void close() {
		}

		@Override
		public @Nullable ByteBuffer find(ByteBuffer key) {
			if (distTxn) {
				// 现取 TSO 快照以读取其他进程最新已提交数据；distTxn 空值表示删除标记。
				ByteString value = requireTxnClient().get(addKeyPrefixBS(key), requireSession().getTimestamp().getVersion());
				if (value == null)
					return null;
				return value.isEmpty() ? null : ByteBuffer.Wrap(value.toByteArray());
			}
			// raw 模式 0 字节值是合法数据，仅键不存在时返回 null。
			var result = requireClient().get(addKeyPrefixBS(key));
			return result.isEmpty() ? null : ByteBuffer.Wrap(result.get().toByteArray());
		}

		@Override
		public void remove(Transaction t, ByteBuffer key) {
			if (distTxn)
				((TikvDistTrans)t).delete(addKeyPrefixBB(key));
			else
				((TikvTrans)t).delete(addKeyPrefixBS(key));
		}

		@Override
		public void replace(Transaction t, ByteBuffer key, ByteBuffer value) {
			checkKvKeyLength(name, key);
			if (distTxn) {
				// TwoPhaseCommitter 将空值按 Op.Del 提交，显式拒绝 0 字节写入避免静默删除。
				if (value.size() == 0)
					throw new IllegalStateException("tikv distTxn cannot write empty value. table=" + name);
				((TikvDistTrans)t).put(addKeyPrefixBB(key), value);
			} else
				((TikvTrans)t).put(addKeyPrefixBS(key), ByteString.copyFrom(value.Bytes, value.ReadIndex, value.size()));
		}

		@Override
		public long walk(TableWalkHandleRaw callback) throws Exception {
			long countWalked = 0;
			int keyPrefixSize = keyPrefix.length;
			var startKey = ByteString.copyFrom(keyPrefix);
			var endKey = Key.toRawKey(keyPrefix).nextPrefix().toByteString();
			Iterator<Kvrpcpb.KvPair> it;
			if (distTxn) // 与 find 相同：现取 TSO 快照，保证看到其他进程已提交的数据
				it = new ConcreteScanIterator(requireConfig(), requireSession().getRegionStoreClientBuilder(), startKey, endKey,
						requireSession().getTimestamp().getVersion());
			else
				it = requireClient().scan0(startKey, endKey);
			while (it.hasNext()) {
				var kv = it.next();
				var value = kv.getValue();
				if (distTxn && value.isEmpty()) // distTxn空值=删除标记；raw的0字节值是合法数据
					continue;
				countWalked++;
				if (!callback.handle(kv.getKey().substring(keyPrefixSize).toByteArray(), value.toByteArray()))
					break;
			}
			return countWalked;
		}

		@Override
		public long walkKey(TableWalkKeyRaw callback) throws Exception {
			long countWalked = 0;
			int keyPrefixSize = keyPrefix.length;
			var startKey = ByteString.copyFrom(keyPrefix);
			var endKey = Key.toRawKey(keyPrefix).nextPrefix().toByteString();
			Iterator<Kvrpcpb.KvPair> it;
			if (distTxn) // 与 find 相同：现取 TSO 快照，保证看到其他进程已提交的数据
				it = new ConcreteScanIterator(requireConfig(), requireSession().getRegionStoreClientBuilder(), startKey, endKey,
						requireSession().getTimestamp().getVersion());
			else
				it = requireClient().scan0(startKey, endKey);
			while (it.hasNext()) {
				var kv = it.next();
				if (distTxn && kv.getValue().isEmpty()) // distTxn空值=删除标记；raw的0字节值是合法数据
					continue;
				countWalked++;
				if (!callback.handle(kv.getKey().substring(keyPrefixSize).toByteArray()))
					break;
			}
			return countWalked;
		}

		@Override
		public long walkDesc(TableWalkHandleRaw callback) {
			throw new UnsupportedOperationException();
		}

		@Override
		public long walkKeyDesc(TableWalkKeyRaw callback) {
			throw new UnsupportedOperationException();
		}

		@Override
		public @Nullable ByteBuffer walkDesc(@Nullable ByteBuffer exclusiveStartKey, int proposeLimit, TableWalkHandleRaw callback) {
			throw new UnsupportedOperationException();
		}

		@Override
		public @Nullable ByteBuffer walkKeyDesc(@Nullable ByteBuffer exclusiveStartKey, int proposeLimit, TableWalkKeyRaw callback) {
			throw new UnsupportedOperationException();
		}

		@Override
		public @Nullable ByteBuffer walk(@Nullable ByteBuffer exclusiveStartKey, int proposeLimit, TableWalkHandleRaw callback) {
			throw new UnsupportedOperationException();
		}

		@Override
		public @Nullable ByteBuffer walkKey(@Nullable ByteBuffer exclusiveStartKey, int proposeLimit, TableWalkKeyRaw callback) {
			throw new UnsupportedOperationException();
		}

		// OperatesTikv 条件写用：带长度校验的完整 key。
		ByteString prefixedKey(ByteBuffer key) {
			checkKvKeyLength(name, key);
			return addKeyPrefixBS(key);
		}

		ByteBuffer prefixedKeyBB(ByteBuffer key) {
			checkKvKeyLength(name, key);
			return addKeyPrefixBB(key);
		}

		private ByteString addKeyPrefixBS(ByteBuffer key) {
			int keyPrefixSize = keyPrefix.length;
			int keySize = key.size();
			var tikvKey = new byte[keyPrefixSize + keySize];
			System.arraycopy(keyPrefix, 0, tikvKey, 0, keyPrefixSize);
			System.arraycopy(key.Bytes, key.ReadIndex, tikvKey, keyPrefixSize, keySize);
			return ByteString.copyFrom(tikvKey);
		}

		private ByteBuffer addKeyPrefixBB(ByteBuffer key) {
			int keyPrefixSize = keyPrefix.length;
			int keySize = key.size();
			var tikvKey = new byte[keyPrefixSize + keySize];
			System.arraycopy(keyPrefix, 0, tikvKey, 0, keyPrefixSize);
			System.arraycopy(key.Bytes, key.ReadIndex, tikvKey, keyPrefixSize, keySize);
			return ByteBuffer.Wrap(tikvKey);
		}
	}

	private final class TikvTrans implements Transaction {
		private @Nullable Map<ByteString, ByteString> datas;
		private @Nullable List<ByteString> deleteKeys;

		private Map<ByteString, ByteString> getDatas() {
			var d = datas;
			if (d == null)
				datas = d = new HashMap<>();
			return d;
		}

		private List<ByteString> getDeleteKeys() {
			var d = deleteKeys;
			if (d == null)
				deleteKeys = d = new ArrayList<>();
			return d;
		}

		public void put(ByteString key, ByteString value) {
			getDatas().put(key, value);
			if (deleteKeys != null)
				deleteKeys.removeIf(key::equals);
		}

		public void delete(ByteString key) {
			// raw 模式 0 字节值是合法数据，不能用空值占位，直接 batchDelete 并清除同 key 的待写项。
			getDeleteKeys().add(key);
			if (datas != null)
				datas.remove(key);
		}

		@Override
		public void commit() {
			if (datas != null && !datas.isEmpty()) {
				requireClient().batchPut(datas);
				datas.clear();
			}
			if (deleteKeys != null && !deleteKeys.isEmpty()) {
				// raw 模式 batchPut 与 batchDelete 为两次独立 RPC（无跨操作原子性），强原子需求应使用 distTxn。
				requireClient().batchDelete(deleteKeys);
				deleteKeys.clear();
			}
		}

		@Override
		public void rollback() {
			if (datas != null)
				datas.clear();
			if (deleteKeys != null)
				deleteKeys.clear();
		}

		@Override
		public void close() {
		}
	}

	private final class TikvDistTrans implements Transaction {
		final long startTs;
		private @Nullable Map<ByteBuffer, byte[]> datas;

		TikvDistTrans() {
			this(requireSession().getTimestamp().getVersion());
		}

		TikvDistTrans(long startTs) {
			this.startTs = startTs;
		}

		private Map<ByteBuffer, byte[]> getDatas() {
			var d = datas;
			if (d == null)
				datas = d = new LinkedHashMap<>();
			return d;
		}

		public void put(ByteBuffer key, ByteBuffer value) {
			getDatas().put(key, value.Copy());
		}

		public void delete(ByteBuffer key) {
			getDatas().put(key, ByteBuffer.Empty);
		}

		byte @Nullable [] getStaged(ByteBuffer prefixedKey) {
			return datas != null ? datas.get(prefixedKey) : null;
		}

		@Override
		public void commit() {
			commit(startTs);
		}

		// startTs 必须为当前事务独占的刚取 TSO（供 OperatesTikv 复用读快照 start_ts）。
		// 显式指定 OLTP Percolator Lock TTL（10s），严禁使用两参构造默认的 1 小时（3,600,000ms）批处理 TTL，
		// 避免 GS/GlobalCoordinator 崩溃或次键 prewrite 瞬态失败将故障交接/Floor 哨兵/控制面冻结 1 小时。
		private static final long TIKV_LOCK_TTL_MS = 10_000L;

		void commit(long startTs) {
			if (datas == null || datas.isEmpty())
				return;
			var es = datas.entrySet(); // 两次遍历顺序须一致
			var it = es.iterator();
			if (!it.hasNext())
				return;
			long ver = startTs;
			try (var tpc = new TwoPhaseCommitter(requireSession(), ver, TIKV_LOCK_TTL_MS)) {
				var prewriteBo = ConcreteBackOffer.newCustomBackOff(1000);
				var e = it.next();
				var pKey = e.getKey().Copy();
				tpc.prewritePrimaryKey(prewriteBo, pKey, e.getValue());
				try {
					tpc.prewriteSecondaryKeys(pKey, new Iterator<>() {
						@Override
						public boolean hasNext() {
							return it.hasNext();
						}

						@Override
						public BytePairWrapper next() {
							var e = it.next();
							return new BytePairWrapper(e.getKey().Copy(), e.getValue());
						}
					}, 1000);
					ver = requireSession().getTimestamp().getVersion();
				} catch (Exception preEx) {
					// 次键 prewrite 或取 commitTs 失败时尽力立即回滚主锁，避免泄漏 10s 锁阻塞后续同键/哨兵重试
					rollbackPrimaryKeyBestEffort(pKey, startTs);
					throw preEx;
				}

				// commitPrimaryKey 使用独立 5s BackOffer，覆盖常规 TiKV Region 切主窗口，降低假性 UncertainCommit 概率
				var commitBo = ConcreteBackOffer.newCustomBackOff(5000);
				try {
					tpc.commitPrimaryKey(commitBo, pKey, ver);
				} catch (Exception pce) {
					if (isDeterministicPrimaryCommitAborted(pce))
						throw pce;
					throw new UncertainCommitException(pce);
				}
				// Percolator 主锁已提交即代表事务已耐久生效；次键提交若遇瞬时异常仅记日志，由后续读侧 resolveLock 自动补全
				try {
					var it2 = es.iterator();
					if (it2.hasNext()) {
						it2.next(); // skip pKey
						tpc.commitSecondaryKeys(new Iterator<>() {
							@Override
							public boolean hasNext() {
								return it2.hasNext();
							}

							@Override
							public ByteWrapper next() {
								return new ByteWrapper(it2.next().getKey().Copy());
							}
						}, ver, 1000);
					}
				} catch (Exception secEx) {
					logger.warn("tikv commitSecondaryKeys failed after primary committed (will be resolved lazily)", secEx);
				}
				datas.clear();
			} catch (UncertainCommitException uce) {
				throw uce;
			} catch (Exception e) {
				throw Task.forceThrow(e);
			}
		}

		@Override
		public void rollback() {
			if (datas != null)
				datas.clear();
		}

		@Override
		public void close() {
		}
	}
}
