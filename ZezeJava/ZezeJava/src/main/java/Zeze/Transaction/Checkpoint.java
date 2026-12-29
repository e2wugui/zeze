package Zeze.Transaction;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.Condition;

import Zeze.Application;
import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.SQLStatement;
import Zeze.Util.ConcurrentHashSet;
import Zeze.Util.FastLock;
import Zeze.Util.Task;
import Zeze.Util.ZezeCounter;
import Zeze.Util.TaskSpec;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.jspecify.annotations.Nullable;

/**
 * 检查点：按模式（Immediately/Table）把脏记录集（RelativeRecordSet）成批落库，
 * 协调多数据库事务的持久化，并管理检查点线程的启停与终检点。
 */
public final class Checkpoint {
	static final Logger logger = LogManager.getLogger(Checkpoint.class);

	/** 独占记录列表及同下标编码列；列表和编码数组随批次一起复用。 */
	private static final class FlushBatch {
		private final ArrayList<Record> records;
		private @Nullable ByteBuffer[] keys;
		private @Nullable ByteBuffer[] values;
		private @Nullable SQLStatement[] sqlKeys;
		private @Nullable SQLStatement[] sqlValues;

		FlushBatch(int capacity) {
			records = new ArrayList<>(capacity);
			keys = new ByteBuffer[capacity];
			values = new ByteBuffer[capacity];
			sqlKeys = new SQLStatement[capacity];
			sqlValues = new SQLStatement[capacity];
		}

		// 仅在准备阶段收集记录；编码开始后不再添加。
		void add(Record record) {
			int size = records.size();
			if (size == keys.length) {
				int capacity = Math.max(size + 1, size + size / 2);
				// 上批已清空，本批尚未编码；新编码列不需要复制。
				var newKeys = new ByteBuffer[capacity];
				var newValues = new ByteBuffer[capacity];
				var newSqlKeys = new SQLStatement[capacity];
				var newSqlValues = new SQLStatement[capacity];
				// 扩容全部成功后再发布编码列。
				records.ensureCapacity(capacity);
				keys = newKeys;
				values = newValues;
				sqlKeys = newSqlKeys;
				sqlValues = newSqlValues;
			}
			records.add(record);
		}

		void encode() {
			long dirtyCount = 0;
			long flushBytes = 0;
			boolean observe = ZezeCounter.ENABLE;
			for (int index = 0, size = records.size(); index < size; index++) {
				var record = records.get(index);
				if (record.getDirty()) {
					var table = (TableX<?, ?>)record.getTable();
					var key = record.getObjectKey();
					var value = record.getDirtyValue();
					try (var ignored = table.codecScope()) {
						var relational = table.isRelationalMapping() && table.getDatabase() instanceof DatabaseRelationalMapping;
						if (relational) {
							if (value != null)
								table.checkObjectKeyLength(key);
							var sqlKey = table.encodeSqlKey(key);
							var sqlVal = TableX.encodeSqlValue(value);
							sqlKeys[index] = sqlKey;
							sqlValues[index] = sqlVal;
							if (observe) {
								++dirtyCount;
								flushBytes += sqlKey.getSql().length() + (sqlVal != null ? sqlVal.getSql().length() : 0);
							}
						} else {
							var binaryKey = table.encodeKey(key);
							// 写入时校验二进制键长度。删除时允许清理存量超长键。
							if (value != null)
								Database.checkKvKeyLength(table.getName(), binaryKey);
							var encodedVal = TableX.encodeValue(value);
							keys[index] = binaryKey;
							values[index] = encodedVal;
							if (observe) {
								++dirtyCount;
								flushBytes += binaryKey.size() + (encodedVal != null ? encodedVal.size() : 0);
							}
						}
					}
				}
			}
			if (observe && dirtyCount > 0) {
				FlushRecordsCounter.inc(dirtyCount);
				FlushBytesCounter.inc(flushBytes);
			}
		}

		void writeTo(IdentityHashMap<Database, Database.Transaction> transactions) {
			for (int index = 0, size = records.size(); index < size; index++) {
				var record = records.get(index);
				if (!record.getDirty())
					continue;
				var table = record.getTable();
				var storage = table.getStorage();
				if (storage == null)
					throw new IllegalStateException("flush storage not open: " + table.getName());
				var databaseTable = storage.getDatabaseTable();
				var transaction = transactions.get(databaseTable.getDatabase());
				if (transaction == null)
					throw new IllegalStateException("unprepared snapshot transaction: " + databaseTable.getDatabase().getDatabaseUrl());
				var sqlKey = sqlKeys[index];
				Object key;
				if (sqlKey != null) {
					key = sqlKey;
				} else {
					var binaryKey = keys[index];
					if (binaryKey == null)
						throw new IllegalStateException("flush key not encoded: " + table.getName());
					key = binaryKey;
				}
				Object value = sqlKey != null ? sqlValues[index] : values[index];
				if (value != null)
					databaseTable.replace(transaction, key, value);
				else
					databaseTable.remove(transaction, key);
			}
		}

		void markClean() {
			//noinspection ForLoopReplaceableByForEach
			for (int index = 0, size = records.size(); index < size; index++)
				records.get(index).setDirty(false);
		}

		void clear() {
			int size = records.size();
			records.clear();
			Arrays.fill(keys, 0, size, null);
			Arrays.fill(values, 0, size, null);
			Arrays.fill(sqlKeys, 0, size, null);
			Arrays.fill(sqlValues, 0, size, null);
		}
	}

	final Application zeze;
	private final CheckpointMode mode;
	private final Thread checkpointThread;
	private final FastLock lock = new FastLock();
	private final Condition cond = lock.newCondition();
	private int period;
	private volatile boolean isRunning;
	final ConcurrentHashSet<RelativeRecordSet> relativeRecordSetMap = new ConcurrentHashSet<>();
	// 仅缓存已清空的缓冲区；取出后归当前批次独占，并发/重入不会共享。
	private static final int MAX_RETAINED_FLUSH_BATCHES = Math.max(1, Runtime.getRuntime().availableProcessors());
	// 仅限制闲置数组容量；超限批次归还时丢弃，不限制单次 flush 条数。
	private static final int MAX_RETAINED_FLUSH_RECORDS = 16_384;
	// 预分配到缓存上限，借还不分配节点；monitor 只保护 deque，不覆盖编码或 I/O。
	private final ArrayDeque<FlushBatch> flushBatches = new ArrayDeque<>(MAX_RETAINED_FLUSH_BATCHES);

	private FlushBatch acquireFlushBatch(Iterable<Record> rs) {
		FlushBatch batch;
		synchronized (flushBatches) {
			batch = flushBatches.pollLast();
		}
		return batch != null ? batch : new FlushBatch(rs instanceof Collection<?> collection ? collection.size() : 10);
	}

	private void releaseFlushBatch(FlushBatch batch) {
		batch.clear(); // 成功或失败都先清引用，再放回缓存。
		if (batch.keys.length > MAX_RETAINED_FLUSH_RECORDS)
			return;
		synchronized (flushBatches) {
			if (flushBatches.size() < MAX_RETAINED_FLUSH_BATCHES)
				flushBatches.addLast(batch);
		}
	}

	// 关库前等待已开始的 flush，避免关闭仍被事务使用的 RocksDB。
	// monitor 仅保护计数、停收与等待；持有它时不执行 flush，也不获取 RRS/Application 锁。
	private final Object activeFlushMonitor = new Object();
	private int activeFlush; // guarded by activeFlushMonitor
	private boolean acceptingFlushes = true; // guarded by activeFlushMonitor

	// 符号位表示仍接收提交，低 31 位为在途计数；热路径仅做原子增减。
	// 停收与计数共用一个原子状态：关门前退出的计数由停机线程直接检查，关门后归零的退出负责唤醒。
	// commitMonitor 仅用于停机等待及归零通知；持 RRS 锁的退出路径只通知、不等待。
	private final AtomicInteger commitState = new AtomicInteger(Integer.MIN_VALUE);
	private final Object commitMonitor = new Object();

	boolean tryBeginCommit() {
		// 先增计数再验门；停收后回退计数，归零时同样需要唤醒等待者。
		int prev = commitState.getAndIncrement();
		if (prev < 0)
			return true;
		if (commitState.getAndDecrement() == 1) {
			synchronized (commitMonitor) {
				commitMonitor.notifyAll();
			}
		}
		return false;
	}

	void endCommit() {
		int prev = commitState.getAndDecrement();
		if (prev < 0)
			return; // 停机线程先关门再等待。
		if ((prev & Integer.MAX_VALUE) == 1) { // 门已关且本次退出使计数归零
			synchronized (commitMonitor) {
				commitMonitor.notifyAll();
			}
		}
	}

	private void stopAcceptingCommitsAndWait() {
		boolean interrupted = false;
		for (; ; ) { // 清符号位关门，允许并发重复调用。
			int s = commitState.get();
			if (s < 0) {
				if (commitState.compareAndSet(s, s & Integer.MAX_VALUE))
					break;
			} else {
				break;
			}
		}
		// 使用权覆盖日志应用至脏集登记/同步落库。终检点不能越过仍可能登记的提交。
		synchronized (commitMonitor) {
			while (commitState.get() != 0) {
				try {
					commitMonitor.wait();
				} catch (InterruptedException e) {
					interrupted = true;
				}
			}
		}
		if (interrupted)
			Thread.currentThread().interrupt();
	}

	public Checkpoint(Application zeze, CheckpointMode mode, int serverId) {
		this(zeze, mode, null, serverId);
	}

	public Checkpoint(Application zeze, CheckpointMode mode, @Nullable Iterable<Database> dbs,
					  int serverId) {
		this.zeze = zeze;
		this.mode = mode;
		if (dbs != null)
			add(dbs);
		checkpointThread = new Thread(() -> TaskSpec.ofAction(this::run).name("Checkpoint.Run").call(), "Checkpoint-" + serverId);
		checkpointThread.setDaemon(true);
		checkpointThread.setPriority(Thread.NORM_PRIORITY + 2);
		checkpointThread.setUncaughtExceptionHandler((__, e) -> logger.error("uncaught exception", e));
	}

	public Application getZeze() {
		return zeze;
	}

	public CheckpointMode getCheckpointMode() {
		return mode;
	}

	public Checkpoint add(Iterable<Database> databases) {
		// 兼容旧调用入口；flush 按 relativeRecordSetMap 分组，不保存 databases。
		return this;
	}

	public void start(int period) {
		lock.lock();
		try {
			if (isRunning)
				return;

			isRunning = true;
			this.period = period;
			checkpointThread.start();
		} finally {
			lock.unlock();
		}
	}

	public void stopAndJoin() {
		stopAcceptingCommitsAndWait();
		lock.lock();
		try {
			isRunning = false;
			cond.signal();
		} finally {
			lock.unlock();
		}
		try {
			checkpointThread.join();
		} catch (InterruptedException e) {
			throw Task.forceThrow(e);
		}
	}

	/**
	 * 有界等待检查点线程退出，避免关库与最终 flush 并发；中断不提前返回，退出时恢复标志。
	 *
	 * @param timeoutMillis 最长等待毫秒数，超时记录错误并返回
	 */
	public void joinIgnoreInterrupt(long timeoutMillis) {
		var deadline = System.nanoTime() + timeoutMillis * 1_000_000L;
		boolean interrupted = false;
		try {
			while (checkpointThread.isAlive()) {
				var remaining = deadline - System.nanoTime();
				if (remaining <= 0) {
					logger.error("join checkpoint thread timeout ({}ms), continue", timeoutMillis);
					return;
				}
				try {
					checkpointThread.join(remaining / 1_000_000L + 1);
				} catch (InterruptedException e) {
					interrupted = true;
				}
			}
		} finally {
			if (interrupted)
				Thread.currentThread().interrupt();
		}
	}

	/**
	 * 关库前有界等待在途 flush 归零，超时返回 false。
	 * 中断不提前返回，退出时恢复标志。
	 *
	 * @apiNote 框架内部停机专用入口，业务代码禁止直接调用；调用后会不可逆关闭 flush 入口（{@code acceptingFlushes = false}），
	 * 导致后续所有 flush 永久抛异常。
	 */
	public boolean waitNoActiveFlush(long timeoutMillis) {
		var deadline = System.nanoTime() + timeoutMillis * 1_000_000L;
		boolean interrupted = false;
		try {
			synchronized (activeFlushMonitor) {
				acceptingFlushes = false;
				while (activeFlush > 0) {
					var remaining = deadline - System.nanoTime();
					if (remaining <= 0)
						return false;
					try {
						TimeUnit.NANOSECONDS.timedWait(activeFlushMonitor, remaining);
					} catch (InterruptedException e) {
						interrupted = true;
					}
				}
				return true;
			}
		} finally {
			if (interrupted)
				Thread.currentThread().interrupt();
		}
	}

	/**
	 * 致命退出前停止接收提交，等待已获准提交完成，再重试刷脏。
	 * 调用方必须先启动独立 halt watchdog，为锁等待和保存重试提供截止时间。
	 *
	 * @apiNote 框架内部致命退出专用入口，业务代码禁止直接调用；调用后不可逆停止提交并进入无限重试刷脏循环，
	 * 必须由外部独立 halt watchdog 兜底终止。
	 */
	public void saveBeforeFatalExit() {
		stopAcceptingCommitsAndWait();
		while (true) {
			if (zeze.isHalted())
				return;
			try {
				runOnce();
			} catch (Application.LeaseHaltedError halted) {
				throw halted;
			} catch (Throwable ex) {
				logger.error("fatal checkpoint failed, retry within protected window", ex);
			}
			if (relativeRecordSetMap.isEmpty()) {
				if (waitNoActiveFlush(Application.HALT_DEADLINE_MS))
					return;
			}
			try {
				//noinspection BusyWait
				Thread.sleep(10);
			} catch (InterruptedException ignored) {
				// 保存时限由独立 halt watchdog 保证，中断不提前结束保存。
			}
		}
	}

	public void runOnce() {
		var timeBegin = ZezeCounter.ENABLE ? System.nanoTime() : 0;
		switch (getCheckpointMode()) {
		case Immediately:
			break;

		case Table:
			RelativeRecordSet.flushWhenCheckpoint(this);
			break;
		}
		if (timeBegin != 0)
			RunOnceObserver.observe(System.nanoTime() - timeBegin);
	}

	// 复用统计句柄，代际重绑由观察者内部处理。
	private static final ZezeCounter.LongObserver RunOnceObserver =
		ZezeCounter.instance.getRunTimeObserver("Checkpoint.runOnce");
	private static final ZezeCounter.LongObserver PeriodicObserver =
		ZezeCounter.instance.getRunTimeObserver("Checkpoint.periodic");
	private static final ZezeCounter.LongCounter FlushRecordsCounter =
		ZezeCounter.instance.allocCounter("Checkpoint.flushRecords");
	private static final ZezeCounter.LongCounter FlushBytesCounter =
		ZezeCounter.instance.allocCounter("Checkpoint.flushBytes");

	private void run() {
		while (isRunning) {
			try {
				// 首轮也等待 period，避免线程延迟启动时立即补刷。
				lock.lock();
				try {
					if (!isRunning)
						break;
					//noinspection ResultOfMethodCallIgnored
					cond.await(period, TimeUnit.MILLISECONDS);
				} finally {
					lock.unlock();
				}
				if (!isRunning)
					break; // stopAndJoin的signal唤醒：flush交给循环外的final checkpoint。
				//noinspection SwitchStatementWithTooFewBranches
				switch (mode) {
				case Table:
					var timeBegin = ZezeCounter.ENABLE ? System.nanoTime() : 0;
					RelativeRecordSet.flushWhenCheckpoint(this);
					if (timeBegin != 0)
						PeriodicObserver.observe(System.nanoTime() - timeBegin);
					break;

				default:
					break;
				}
			} catch (Application.LeaseHaltedError halted) {
				logger.warn("Checkpoint thread stopping after lease halt: {}", halted.getMessage());
				return;
			} catch (Throwable ex) {
				logger.error("Run Exception", ex);
			}
		}
		if (zeze.isHalted())
			return;
		logger.info("final checkpoint start.");
		//noinspection SwitchStatementWithTooFewBranches
		switch (mode) {
		case Table:
			// 终检点有界补刷残留脏集；失败单元留在 map，不能无限重试。
			for (int round = 0; round < 3; ++round) {
				RelativeRecordSet.flushWhenCheckpoint(this);
				if (relativeRecordSetMap.isEmpty())
					break;
			}
			// 残留脏集会随进程退出丢失，记录详细诊断后继续停机。
			if (!relativeRecordSetMap.isEmpty())
				logger.fatal("final checkpoint end with {} dirty record set(s) unresolved: {}",
					relativeRecordSetMap.size(), relativeRecordSetMap);
			break;
		}
		logger.info("final checkpoint end.");
	}

	/** 停机终检点排空后是否仍有未落盘的残留脏集。 */
	public boolean hasUnresolvedDirtySets() {
		return !relativeRecordSetMap.isEmpty();
	}

	public void flush(Transaction trans) {
		var records = new ArrayList<Record>(trans.getAccessedRecords().size());
		for (var ar : trans.getAccessedRecords().values()) {
			if (ar.dirty)
				records.add(ar.atomicTupleRecord.record());
		}
		flush(records);
	}

	private String extractTableNames(Iterable<Record> rs) {
		var tables = new HashSet<String>();
		for (var r : rs)
			tables.add(r.getTable().getName());
		return tables.toString();
	}

	public void flush(Iterable<Record> rs) {
		// 必须在创建数据库事务前登记在途 flush，供关库前等待。
		synchronized (activeFlushMonitor) {
			if (!acceptingFlushes)
				throw new IllegalStateException("checkpoint flush rejected after drain started");
			++activeFlush;
		}
		try {
			flushInternal(rs);
		} finally {
			synchronized (activeFlushMonitor) {
				--activeFlush;
				activeFlushMonitor.notifyAll();
			}
		}
	}

	private static final int MAX_TRANSIENT_FLUSH_ATTEMPTS = 4;
	private static final int MAX_FENCE_COMMIT_RETRIES = 6;

	private void flushInternal(Iterable<Record> rs) {
		FlushBatch batch = null;
		GlobalAgentBase[] fencedAgents = null;
		LeaseFence.SlotToken[] borrowedTokens = null;
		int borrowedCount = 0;
		try {
			// 快照只编码一次，每次落库重试使用新事务重放整批；仅收集实际脏记录对应的库，避免干净记录污染库集合。
			var databases = new LinkedHashSet<Database>();
			var fenceDatabases = new ArrayList<Database>();
			var ga = zeze.getGlobalAgent();
			if (ga != null && ga.getAgentCount() == 0)
				ga = null;
			boolean singleShardFast = ga != null && ga.getAgentCount() == 1;
			boolean singleShardInvolved = false;
			HashSet<Integer> involvedShardSet = null;
			batch = acquireFlushBatch(rs);
			for (var r : rs) {
				if (r.getDirty()) {
					var storage = r.getTable().getStorage();
					if (storage != null) {
						var db = storage.getDatabaseTable().getDatabase();
						if (databases.add(db) && db.supportsLeaseFence())
							fenceDatabases.add(db);
						if (ga != null && !r.getTable().isMemory()) {
							if (!db.isLocalSingleProcess() && !db.supportsLeaseFence()) {
								ga.markAllTaintedAndHalt("Non-fenced shared database in lease-enabled checkpoint flush: "
										+ db.getDatabaseUrl());
							}
							if (singleShardFast) {
								singleShardInvolved = true;
							} else {
								var tableX = (TableX<?, ?>)r.getTable();
								int shardIdx = ga.getGlobalCacheManagerHashIndex(tableX.encodeGlobalKeyFromObject(r.getObjectKey()));
								if (involvedShardSet == null)
									involvedShardSet = new HashSet<>(4);
								involvedShardSet.add(shardIdx);
							}
						}
					}
				}
				batch.add(r);
			}
			if (databases.isEmpty())
				return;
			batch.encode();
			// 多库批次可能以相反的表序进入，统一借连接顺序，写入和提交仍沿用原顺序。
			Collection<Database> borrowOrder = databases;
			if (databases.size() > 1) {
				var sorted = new ArrayList<>(databases);
				sorted.sort(Comparator.comparing(db -> db.getConf().getName()));
				borrowOrder = sorted;
			}

			boolean hasInvolvedShards = singleShardInvolved || (involvedShardSet != null && !involvedShardSet.isEmpty());
			if (ga != null && !fenceDatabases.isEmpty() && hasInvolvedShards) {
				// 确定性按库名排序 fenceDatabases，与 borrowOrder 保持一致提交顺序
				if (fenceDatabases.size() > 1)
					fenceDatabases.sort(Comparator.comparing(db -> db.getConf().getName()));
				ga.assertAllLeasesValidOrHalt();
				if (singleShardFast) {
					fencedAgents = new GlobalAgentBase[]{ga.getAgent(0)};
					borrowedTokens = new LeaseFence.SlotToken[]{fencedAgents[0].requireSlotTokenPool().acquire()};
					borrowedCount = 1;
				} else {
					List<Integer> sortedShards = new ArrayList<>(involvedShardSet);
					Collections.sort(sortedShards);
					int n = sortedShards.size();
					fencedAgents = new GlobalAgentBase[n];
					borrowedTokens = new LeaseFence.SlotToken[n];
					for (int i = 0; i < n; i++) {
						var agent = ga.getAgent(sortedShards.get(i));
						fencedAgents[i] = agent;
						borrowedTokens[i] = agent.requireSlotTokenPool().acquire();
						borrowedCount = i + 1;
					}
				}
				// 在刷盘事务外懒激活每个 (db, slotId)，消除 MySQL RR Gap Lock 死锁。
				for (var db : fenceDatabases) {
					for (int i = 0; i < borrowedCount; i++) {
						var token = borrowedTokens[i];
						if (!token.isActivated(db)) {
							try {
								db.activateFenceSlot(fencedAgents[i].getDeploymentId(),
										fencedAgents[i].getPermissionEpoch(), token.slotId);
							} catch (Throwable activateEx) {
								if (activateEx instanceof LeaseFence.FenceRejectedException
										|| Task.getRootCause(activateEx) instanceof LeaseFence.FenceRejectedException) {
									ga.markAllTaintedAndHalt("Database lease fence rejected slot activation: "
											+ activateEx.getMessage());
								}
								throw activateEx;
							}
							token.markActivated(db);
						}
					}
				}
				flushWithLeaseFence(ga, batch, databases, borrowOrder, fenceDatabases, fencedAgents, borrowedTokens);
				return;
			}

			// 未启用范式 D 租约栅栏（单机无 GCM 或纯本地库）：保持既有刷盘逻辑。
			for (int attempt = 1; ; attempt++) {
				var dts = new IdentityHashMap<Database, Database.Transaction>();
				try {
					for (var database : borrowOrder)
						dts.put(database, database.beginTransaction());
					batch.writeTo(dts);
					for (var database : databases)
						dts.get(database).commit();
					batch.markClean();
					return;
				} catch (Application.LeaseHaltedError halted) {
					rollbackAllQuietly(dts);
					throw halted;
				} catch (Throwable e) {
					if (rollbackAllQuietly(dts)
							&& attempt < MAX_TRANSIENT_FLUSH_ATTEMPTS
							&& isTransientWriteConflict(databases, e)) {
						logger.warn("checkpoint flush attempt {} transient write conflict, retrying", attempt, e);
						sleepBeforeRetry(attempt);
						continue;
					}
					throw e;
				} finally {
					for (var t : dts.values()) {
						try {
							t.close();
						} catch (Throwable e) {
							logger.error("Flush close Exception transaction={}", t, e);
						}
					}
				}
			}
		} catch (Application.LeaseHaltedError halted) {
			throw halted;
		} catch (Throwable e) {
			// 诊断信息组装失败不能覆盖原始 flush 异常。
			String tableNames;
			try {
				tableNames = extractTableNames(rs);
			} catch (Throwable diagEx) {
				logger.error("extract table names for flush failure diagnostics failed", diagEx);
				tableNames = "[table names unavailable]";
			}
			throw new RuntimeException(tableNames, e);
		} finally {
			for (int i = borrowedCount - 1; i >= 0; i--) {
				if (fencedAgents != null && borrowedTokens != null)
					fencedAgents[i].requireSlotTokenPool().release(borrowedTokens[i]);
			}
			if (batch != null)
				releaseFlushBatch(batch);
		}
	}

	/**
	 * 范式 D（gcm-direct）带动态槽位栅栏的刷盘：
	 * <ul>
	 *     <li>每个支持栅栏的库在同一业务事务中先执行 {@code UPDATE _ZezeLeaseFence_ SET seq=? WHERE ... AND state=1 AND seq<?}；</li>
	 *     <li>遇到 {@link LeaseFence.FenceRejectedException} 立即 {@code TAINTED_HALT} 终结僵尸进程；</li>
	 *     <li>单库提交进入 {@code commitEntered} 后若发生不确定异常，持有 {@code rrs.lock/lockey} 与同一 {@code slotId} 原位递增 {@code seq+1} 重试；</li>
	 *     <li>多库提交进入 {@code commitEntered} 后发生异常直接 {@code TAINTED_HALT}，严禁重放已提交库。</li>
	 * </ul>
	 */
	private void flushWithLeaseFence(IGlobalAgent ga,
									 FlushBatch batch,
									 LinkedHashSet<Database> databases,
									 Collection<Database> borrowOrder,
									 ArrayList<Database> fenceDatabases,
									 GlobalAgentBase[] fencedAgents,
									 LeaseFence.SlotToken[] tokens) {
		int shardCount = fencedAgents.length;
		long[] seqs = new long[shardCount];
		for (int i = 0; i < shardCount; i++)
			seqs[i] = tokens[i].nextSeq();

		int preCommitRetries = 0;
		int uncertainCommitRetries = 0;
		// 仅当提交阶段出现非明确回滚冲突（结果不确定，可能仍在途落盘）时置 true；
		// 一旦置 true，绝不可未推进栅栏就放弃放锁，必须原地重试至成功或 TAINTED_HALT。
		boolean uncertainCommitOutstanding = false;
		boolean singleFencedDb = databases.size() == 1 && fenceDatabases.size() == 1;
		for (; ; ) {
			ga.assertAllLeasesValidOrHalt();
			boolean commitEntered = false;
			var dts = new IdentityHashMap<Database, Database.Transaction>();
			try {
				for (var database : borrowOrder)
					dts.put(database, database.beginTransaction());
				for (var db : fenceDatabases) {
					var dt = dts.get(db);
					if (dt == null)
						throw new IllegalStateException("missing transaction for fence database: " + db.getDatabaseUrl());
					for (int i = 0; i < shardCount; i++) {
						db.checkAndAdvanceFence(dt,
								fencedAgents[i].getDeploymentId(),
								fencedAgents[i].getPermissionEpoch(),
								tokens[i].slotId,
								seqs[i]);
					}
				}
				batch.writeTo(dts);
				commitEntered = true;
				// 确定性提交顺序：先提交带栅栏库，再提交其余库
				for (var db : fenceDatabases)
					dts.get(db).commit();
				if (fenceDatabases.size() < databases.size()) {
					for (var db : databases) {
						if (!db.supportsLeaseFence())
							dts.get(db).commit();
					}
				}
				batch.markClean();
				return;
			} catch (Application.LeaseHaltedError halted) {
				rollbackAllQuietly(dts);
				throw halted;
			} catch (Throwable e) {
				if (e instanceof LeaseFence.FenceRejectedException
						|| Task.getRootCause(e) instanceof LeaseFence.FenceRejectedException) {
					rollbackAllQuietly(dts);
					ga.markAllTaintedAndHalt("Database lease fence rejected checkpoint flush: " + e.getMessage());
					throw e;
				}
				boolean definiteTransientConflict = isTransientWriteConflict(databases, e);
				// 多库进入提交阶段一律视为部分提交风险，直接熔断；单库仅在明确回滚冲突且回滚成功时留在 pre-commit 态
				if (commitEntered && (!singleFencedDb || !definiteTransientConflict))
					uncertainCommitOutstanding = true;

				boolean rollbackClean = rollbackAllQuietly(dts);
				if (commitEntered && !rollbackClean)
					uncertainCommitOutstanding = true;

				if (!uncertainCommitOutstanding) {
					if (rollbackClean
							&& preCommitRetries < MAX_TRANSIENT_FLUSH_ATTEMPTS - 1
							&& definiteTransientConflict) {
						preCommitRetries++;
						for (int i = 0; i < shardCount; i++)
							seqs[i] = tokens[i].nextSeq();
						logger.warn("checkpoint fenced flush attempt {} transient write conflict, retrying",
								preCommitRetries, e);
						sleepBeforeRetry(preCommitRetries);
						continue;
					}
					throw e;
				}
				// uncertainCommitOutstanding == true：存在在途不确定提交，必须原位推进 seq+1 重试或 TAINTED_HALT
				if (singleFencedDb) {
					if (uncertainCommitRetries < MAX_FENCE_COMMIT_RETRIES) {
						uncertainCommitRetries++;
						ga.assertAllLeasesValidOrHalt();
						// 持原 rrs.lock/lockey 与同一 slotId 推进 seq+1 原位重试，压制迟到旧包并自愈瞬态断链。
						for (int i = 0; i < shardCount; i++)
							seqs[i] = tokens[i].nextSeq();
						logger.warn("single-DB uncertain commit on fence slot, retrying in-place with seq+1 ({}/{})",
								uncertainCommitRetries, MAX_FENCE_COMMIT_RETRIES, e);
						sleepBeforeUncertainCommitRetry(uncertainCommitRetries, ga);
						ga.assertAllLeasesValidOrHalt();
						continue;
					}
					ga.markAllTaintedAndHalt("single-DB uncertain commit exhausted fence retries: " + e);
					throw e;
				}
				// 跨多库已进入提交阶段：绝不重放已提交库，立即熔断。
				ga.markAllTaintedAndHalt("multi-DB commit failed after commitEntered: " + e);
				throw e;
			} finally {
				for (var t : dts.values()) {
					try {
						t.close();
					} catch (Throwable e) {
						logger.error("Flush close Exception transaction={}", t, e);
					}
				}
			}
		}
	}

	/** 任一事务回滚失败则返回 false，状态未知时禁止重放。 */
	private static boolean rollbackAllQuietly(IdentityHashMap<Database, Database.Transaction> dts) {
		boolean clean = true;
		for (var t : dts.values()) {
			try {
				t.rollback();
			} catch (Throwable ex) {
				clean = false;
				logger.error("Flush Rollback Exception", ex);
			}
		}
		return clean;
	}

	private static boolean isTransientWriteConflict(Collection<Database> databases, Throwable e) {
		for (var database : databases)
			if (database.isTransientWriteConflict(e))
				return true;
		return false;
	}

	private static void sleepBeforeRetry(int attempt) {
		try {
			TimeUnit.MILLISECONDS.sleep(1L << attempt);
		} catch (InterruptedException ie) {
			Thread.currentThread().interrupt(); // 重放照常进行，中断状态交由外层处置
		}
	}

	/** 单库模糊提交原地重试退避（50→100→200→400→800→1600ms，受剩余租约预算约束），能覆盖瞬态断链与主库切换。 */
	private static void sleepBeforeUncertainCommitRetry(int attempt, IGlobalAgent ga) {
		long delayMs = Math.min(1600L, 25L << Math.min(attempt, 6));
		long minDeadline = ga.getMinLeaseDeadlineBootNanos();
		if (minDeadline != Long.MAX_VALUE && minDeadline != Long.MIN_VALUE) {
			long remainMs = TimeUnit.NANOSECONDS.toMillis(minDeadline - Zeze.Util.BootClock.bootTimeNanos());
			if (remainMs <= 0L)
				return;
			delayMs = Math.min(delayMs, Math.max(1L, remainMs / 4L));
		}
		try {
			TimeUnit.MILLISECONDS.sleep(delayMs);
		} catch (InterruptedException ie) {
			Thread.currentThread().interrupt();
		}
	}

	// 调用方须持有 rs 锁，并在外部确认 rs 未被合并。
	public void flush(RelativeRecordSet rs) {
		if (rs.getRecordSet() != null)
			flush(rs.getRecordSet());
	}
}
