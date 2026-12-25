package Zeze.Services;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumMap;
import java.util.HexFormat;
import java.util.List;
import java.util.ServiceLoader;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.LongConsumer;
import Zeze.Config;
import Zeze.Services.LeaseControlPlane.ActiveLeaseRecord;
import Zeze.Services.LeaseControlPlane.LeaderSnapshot;
import Zeze.Transaction.Database;
import Zeze.Transaction.DatabaseProvider;
import Zeze.Transaction.LeaseFence;
import Zeze.Util.BootClock;
import Zeze.Util.Task;
import Zeze.Util.TaskSpec;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.jspecify.annotations.Nullable;

/**
 * 范式 D（gcm-direct）GCM 控制面协调器：供 {@link GlobalCacheManagerAsyncServer} 与
 * {@link GlobalCacheManagerServer} 共用。
 * <p>
 * 职责：
 * <ol>
 *     <li>管理 {@link LeaseControlPlane} 生命周期（有业务库配置时自动使用 {@link DatabaseLeaseControlPlane}，
 *     无库纯协议单测退化为 {@link InMemoryLeaseControlPlane}）；</li>
 *     <li>管理热备切主后的 {@code Modify}-Only {@code RECLAIM} 门禁状态与失联旧会话自动 D-Direct 吊销；</li>
 *     <li>将数据库吊销 I/O 卸载至专用 {@code dbIoPool}，严禁阻塞 NIO Selector IO 线程。</li>
 * </ol>
 */
public final class GcmLeaseCoordinator {
	private static final Logger logger = LogManager.getLogger(GcmLeaseCoordinator.class);
	private static final int MAX_REVOKE_RETRIES = 16;

	/** 显式本地单步调试开关（仅允许单机调试时豁免租约，生产默认 false 忽略 -agentlib:jdwp）。 */
	public static boolean isUnsafeDebugLeaseDisabled() {
		return "true".equalsIgnoreCase(System.getProperty("zeze.unsafeDisableLeaseForLocalDebug"));
	}

	private final String deploymentId;
	private final int shardIndex;
	private final int shardCount;
	private final String topologyHash;
	private final int leaseDurationMs;
	private final int gcmReclaimTimeoutMs;
	private final int fenceSlotCount;

	private final LeaseControlPlane controlPlane;
	private final List<Database> ownedDatabases;
	private final List<DatabaseProvider> ownedProviders;

	private volatile long gcmTerm;
	private volatile long localRevokedWatermark;
	private volatile boolean reclaiming;
	private volatile long reclaimDeadlineBootNanos;
	private volatile long nextFenceGcBootNanos = BootClock.bootTimeNanos() + TimeUnit.MINUTES.toNanos(1);
	private volatile @Nullable LongConsumer onReclaimRevoked;
	private final ConcurrentHashMap<Long, ActiveLeaseRecord> pendingReclaimByEpoch = new ConcurrentHashMap<>();
	private final Set<Long> localRevokedEpochs = ConcurrentHashMap.newKeySet();
	private final Set<Long> inFlightExitedRevokes = ConcurrentHashMap.newKeySet();
	private final AtomicBoolean closed = new AtomicBoolean();
	private final AtomicBoolean finishingReclaim = new AtomicBoolean();
	private final AtomicBoolean runningFenceGc = new AtomicBoolean();

	private GcmLeaseCoordinator(
			String deploymentId,
			int shardIndex,
			int shardCount,
			String topologyHash,
			int leaseDurationMs,
			int gcmReclaimTimeoutMs,
			int fenceSlotCount,
			LeaseControlPlane controlPlane,
			List<Database> ownedDatabases,
			List<DatabaseProvider> ownedProviders) {
		this.deploymentId = deploymentId;
		this.shardIndex = shardIndex;
		this.shardCount = shardCount;
		this.topologyHash = topologyHash;
		this.leaseDurationMs = leaseDurationMs;
		this.gcmReclaimTimeoutMs = gcmReclaimTimeoutMs;
		this.fenceSlotCount = fenceSlotCount;
		this.controlPlane = controlPlane;
		this.ownedDatabases = ownedDatabases;
		this.ownedProviders = ownedProviders;
	}

	/**
	 * 初始化协调器并向控制面完成任期推进（选举）与 RECLAIM 门禁判定。
	 */
	public static GcmLeaseCoordinator open(
			@Nullable Config config,
			@Nullable LeaseControlPlane injectedControlPlane,
			@Nullable Collection<Database> injectedDatabases,
			String deploymentId,
			int shardIndex,
			int shardCount,
			String topologySpec,
			int leaseDurationMs,
			int gcmReclaimTimeoutMs,
			int fenceSlotCount) {
		var owned = new ArrayList<Database>();
		var ownedProviders = new ArrayList<DatabaseProvider>();
		LeaseControlPlane cp = openControlPlane(
				config, injectedControlPlane, injectedDatabases, deploymentId, owned, ownedProviders);

		var topoHash = sha256Hex(topologySpec.isEmpty() ? ("shardCount=" + shardCount) : topologySpec);
		var coord = new GcmLeaseCoordinator(
				deploymentId.isEmpty() ? "default" : deploymentId,
				shardIndex,
				Math.max(1, shardCount),
				topoHash,
				leaseDurationMs > 0 ? leaseDurationMs : AchillesHeelConfig.DEFAULT_LEASE_DURATION_MS,
				gcmReclaimTimeoutMs > 0 ? gcmReclaimTimeoutMs : AchillesHeelConfig.DEFAULT_GCM_LEASE_RECLAIM_MS,
				fenceSlotCount > 0 ? fenceSlotCount : LeaseFence.DEFAULT_SLOT_COUNT,
				cp,
				owned,
				ownedProviders);
		try {
			coord.electAndInitializeReclaim();
		} catch (Throwable ex) {
			coord.close();
			throw ex;
		}
		return coord;
	}

	/**
	 * 为 Raft GCM 初始化协调器：打开底层控制面与 D-Direct 栅栏数据库，但不抢占 gcmTerm
	 * （主从选举与锁表持久化已由 Raft 共识自身承担）。
	 */
	public static GcmLeaseCoordinator openForRaft(
			@Nullable Config config,
			@Nullable LeaseControlPlane injectedControlPlane,
			@Nullable Collection<Database> injectedDatabases,
			String deploymentId,
			int shardIndex,
			int shardCount,
			int leaseDurationMs,
			int gcmReclaimTimeoutMs,
			int fenceSlotCount) {
		var owned = new ArrayList<Database>();
		var ownedProviders = new ArrayList<DatabaseProvider>();
		LeaseControlPlane cp = openControlPlane(
				config, injectedControlPlane, injectedDatabases, deploymentId, owned, ownedProviders);

		return new GcmLeaseCoordinator(
				deploymentId.isEmpty() ? "default" : deploymentId,
				shardIndex,
				Math.max(1, shardCount),
				"",
				leaseDurationMs > 0 ? leaseDurationMs : AchillesHeelConfig.DEFAULT_LEASE_DURATION_MS,
				gcmReclaimTimeoutMs > 0 ? gcmReclaimTimeoutMs : AchillesHeelConfig.DEFAULT_GCM_LEASE_RECLAIM_MS,
				fenceSlotCount > 0 ? fenceSlotCount : LeaseFence.DEFAULT_SLOT_COUNT,
				cp,
				owned,
				ownedProviders);
	}

	private static LeaseControlPlane openControlPlane(
			@Nullable Config config,
			@Nullable LeaseControlPlane injectedControlPlane,
			@Nullable Collection<Database> injectedDatabases,
			String deploymentId,
			List<Database> owned,
			List<DatabaseProvider> ownedProviders) {
		if (injectedControlPlane != null)
			return injectedControlPlane;
		if (injectedDatabases != null && !injectedDatabases.isEmpty()) {
			var primary = pickPrimaryDatabase(injectedDatabases);
			return primary != null
					? new DatabaseLeaseControlPlane(primary, injectedDatabases)
					: new InMemoryLeaseControlPlane(injectedDatabases);
		}
		if (config == null || config.getDatabaseConfMap().isEmpty())
			return new InMemoryLeaseControlPlane();

		var opened = new ArrayList<Database>();
		var providers = new EnumMap<Config.DbType, DatabaseProvider>(Config.DbType.class);
		try {
			for (var dbConf : config.getDatabaseConfMap().values()) {
				if (dbConf.getDatabaseType() == Config.DbType.RocksDb)
					continue;
				var db = createDatabaseForGcm(config, dbConf, providers, ownedProviders);
				if (db != null) {
					opened.add(db);
					owned.add(db);
				}
			}
			for (var provider : ownedProviders)
				provider.start();

			var primary = pickPrimaryDatabase(opened);
			// 仅当存在持久化库、命名内存库或显式 deploymentId 时共享控制面；
			// 匿名默认 Memory("") 且未显式指定 deploymentId 时使用隔离内存控制面（保留 D-Direct 栅栏吊销），
			// 避免同 JVM 并行测试加载默认 zeze.xml 互相抢占 gcmTerm。
			boolean unnamedDefaultMemoryOnly = deploymentId.isEmpty()
					&& primary != null
					&& primary.getConf().getDatabaseType() == Config.DbType.Memory
					&& primary.getConf().getDatabaseUrl().isEmpty()
					&& opened.stream().allMatch(db ->
							db.getConf().getDatabaseType() == Config.DbType.Memory
									&& db.getConf().getDatabaseUrl().isEmpty());
			if (primary != null && !unnamedDefaultMemoryOnly)
				return new DatabaseLeaseControlPlane(primary, opened);
			return new InMemoryLeaseControlPlane(opened);
		} catch (Throwable ex) {
			closeQuietly(owned);
			stopProvidersQuietly(ownedProviders);
			throw Task.forceThrow(ex);
		}
	}

	private static @Nullable Database pickPrimaryDatabase(Collection<Database> dbs) {
		Database fallback = null;
		for (var db : dbs) {
			if (db.isLocalSingleProcess())
				continue;
			if (db.getConf().getName().isEmpty())
				return db;
			if (fallback == null)
				fallback = db;
		}
		return fallback;
	}

	private static @Nullable Database createDatabaseForGcm(
			Config config,
			Config.DatabaseConf dbConf,
			EnumMap<Config.DbType, DatabaseProvider> providers,
			List<DatabaseProvider> ownedProviders) throws Exception {
		return switch (dbConf.getDatabaseType()) {
			case Memory -> new Zeze.Transaction.DatabaseMemory(null, dbConf);
			case MySql -> new Zeze.Transaction.DatabaseMySql(null, dbConf);
			case PostgreSQL -> new Zeze.Transaction.DatabasePostgreSQL(null, dbConf);
			case SqlServer -> new Zeze.Transaction.DatabaseSqlServer(null, dbConf);
			case MongoDb -> new Zeze.Transaction.DatabaseMongoDb(null, dbConf);
			case Tikv -> {
				if (!dbConf.isDistTxn()) {
					throw new IllegalStateException(
							"TiKV Raw mode is forbidden under Paradigm-D multi-GS lease fence; set distTxn=true: "
									+ dbConf.getDatabaseUrl());
				}
				yield new Zeze.Transaction.DatabaseTikv(null, dbConf);
			}
			case Dbh2 -> {
				var provider = providers.computeIfAbsent(Config.DbType.Dbh2, type -> {
					var loaded = loadDatabaseProvider(type);
					ownedProviders.add(loaded);
					return loaded;
				});
				yield provider.createDatabase(null, config, dbConf);
			}
			case RocksDb -> null;
			case Redis -> throw new IllegalStateException(
					"Redis is forbidden under Paradigm-D multi-GS lease fence (no cross-slot atomic tx): "
							+ dbConf.getDatabaseUrl());
		};
	}

	private static DatabaseProvider loadDatabaseProvider(Config.DbType type) {
		for (var provider : ServiceLoader.load(DatabaseProvider.class)) {
			if (provider.getType() == type)
				return provider;
		}
		throw new IllegalStateException("DatabaseType=" + type + " requires the " + type
				+ " module on the runtime classpath");
	}

	private void electAndInitializeReclaim() {
		LeaderSnapshot snap = controlPlane.electLeaderAndBumpTerm(
				deploymentId, shardIndex, topologyHash, shardCount, fenceSlotCount);
		gcmTerm = snap.gcmTerm();
		localRevokedWatermark = snap.revokedWatermark();
		localRevokedEpochs.addAll(snap.revokedEpochs());
		localRevokedEpochs.removeIf(ep -> ep <= localRevokedWatermark);
		if (snap.shardActiveLeases().isEmpty()) {
			reclaiming = false;
			return;
		}
		for (var rec : snap.shardActiveLeases())
			pendingReclaimByEpoch.put(rec.permissionEpoch(), rec);
		reclaiming = true;
		reclaimDeadlineBootNanos = BootClock.bootTimeNanos() + TimeUnit.MILLISECONDS.toNanos(gcmReclaimTimeoutMs);
		logger.info("GCM shard={} term={} entered Modify-Only RECLAIM for {} active lease(s), deadline={}ms",
				shardIndex, gcmTerm, pendingReclaimByEpoch.size(), gcmReclaimTimeoutMs);
	}

	/** 注册 RECLAIM 超时吊销回调，供 GCM 同步冻结已 ReLogin 但尚未完成 Reclaim 的旧会话。 */
	public void setOnReclaimRevoked(@Nullable LongConsumer callback) {
		this.onReclaimRevoked = callback;
	}

	public String getDeploymentId() {
		return deploymentId;
	}

	public int getShardIndex() {
		return shardIndex;
	}

	public long getGcmTerm() {
		return gcmTerm;
	}

	public int getLeaseDurationMs() {
		return leaseDurationMs;
	}

	public int getGcmReclaimTimeoutMs() {
		return gcmReclaimTimeoutMs;
	}

	public long getGcmReclaimTimeoutNanos() {
		return TimeUnit.MILLISECONDS.toNanos(gcmReclaimTimeoutMs);
	}

	public int getFenceSlotCount() {
		return fenceSlotCount;
	}

	public LeaseControlPlane getControlPlane() {
		return controlPlane;
	}

	public boolean isReclaiming() {
		return reclaiming;
	}

	/** 纯本地 O(1) 判定是否已吊销（不触发 DB I/O，可安全在 NIO Selector 线程调用）。 */
	public boolean isEpochRevokedLocal(long permissionEpoch) {
		if (permissionEpoch <= 0)
			return true;
		return permissionEpoch <= localRevokedWatermark || localRevokedEpochs.contains(permissionEpoch);
	}

	public boolean isEpochRevoked(long permissionEpoch) {
		if (isEpochRevokedLocal(permissionEpoch))
			return true;
		if (controlPlane.isEpochRevoked(deploymentId, permissionEpoch)) {
			localRevokedEpochs.add(permissionEpoch);
			return true;
		}
		return false;
	}

	/** 分配全局单调新 epoch 并向控制面登记活跃租约。 */
	public long allocateEpochAndRegister(int serverId, long instanceId) {
		return controlPlane.allocateEpochAndRegisterLease(deploymentId, shardIndex, gcmTerm, serverId, instanceId);
	}

	/** Raft GCM 专用全局单调发号（不检查外部 gcmTerm，由 Raft 任期保障主节点唯一性）。 */
	public long allocateEpochForRaft(int serverId, long instanceId) {
		return controlPlane.allocateEpochWithoutTermCheck(deploymentId, shardIndex, serverId, instanceId);
	}

	/** 同步执行 D-Direct 吊销落库（带重试，失败抛异常 fail-closed）；供 Raft Leader 在释放锁表前调用。 */
	public void revokeSync(long permissionEpoch) {
		if (permissionEpoch <= 0)
			return;
		localRevokedEpochs.add(permissionEpoch);
		pendingReclaimByEpoch.remove(permissionEpoch);
		revokeWithRetry(permissionEpoch);
	}

	/** 检查一个旧会话是否在当前 RECLAIM 门禁的待重建活跃列表中（且未被吊销）。 */
	public @Nullable ActiveLeaseRecord matchPendingReclaim(int serverId, long instanceId, long permissionEpoch) {
		if (permissionEpoch <= 0 || localRevokedEpochs.contains(permissionEpoch))
			return null;
		var rec = pendingReclaimByEpoch.get(permissionEpoch);
		if (rec == null)
			return null;
		if (rec.serverId() != serverId)
			return null;
		if (instanceId != 0 && rec.instanceId() != 0 && rec.instanceId() != instanceId)
			return null;
		return rec;
	}

	/** 某活跃会话完成 Modify-Only RECLAIM 上报后核销；若全部核销立即退出 RECLAIM 进入 SERVING。 */
	public void completeReclaim(long permissionEpoch) {
		pendingReclaimByEpoch.remove(permissionEpoch);
		if (reclaiming && pendingReclaimByEpoch.isEmpty()) {
			reclaiming = false;
			logger.info("GCM shard={} term={} completed Modify-Only RECLAIM, entering SERVING", shardIndex, gcmTerm);
		}
	}

	/**
	 * 收到外部死亡证明（exitedInstanceId）时，若该已退出实例仍在 RECLAIM 待等表中，立即异步吊销并核销。
	 * 吊销失败绝不核销（fail-closed），由 RECLAIM 超时重试路径兜底。
	 */
	public void notifyExitedInstance(long exitedInstanceId) {
		if (exitedInstanceId == 0 || pendingReclaimByEpoch.isEmpty() || closed.get())
			return;
		for (var rec : pendingReclaimByEpoch.values()) {
			if (rec.instanceId() == exitedInstanceId) {
				long ep = rec.permissionEpoch();
				if (!inFlightExitedRevokes.add(ep))
					continue;
				Task.executeInDbIoPool(() -> {
					try {
						if (closed.get())
							return;
						localRevokedEpochs.add(ep);
						var cb = onReclaimRevoked;
						if (cb != null)
							cb.accept(ep);
						revokeWithRetry(ep);
						completeReclaim(ep);
					} catch (Throwable ex) {
						logger.error("notifyExitedInstance revoke failed for epoch={}, keep RECLAIM pending (fail-closed)",
								ep, ex);
					} finally {
						inFlightExitedRevokes.remove(ep);
					}
				});
			}
		}
	}

	/**
	 * 由 GCM 守护定时调用：
	 * <ol>
	 *     <li>检查 RECLAIM 门禁是否超过 35s 上限，超时则对仍未上报的失联旧会话执行 D-Direct 吊销后退出 RECLAIM；</li>
	 *     <li>后台低频（60s）触发历史已吊销栅栏墓碑 GC，防止 {@code _ZezeLeaseFence_} 无限增长。</li>
	 * </ol>
	 */
	public void tickReclaimTimeout() {
		if (closed.get())
			return;
		long nowBoot = BootClock.bootTimeNanos();
		if (nowBoot >= nextFenceGcBootNanos && runningFenceGc.compareAndSet(false, true)) {
			nextFenceGcBootNanos = nowBoot + TimeUnit.MINUTES.toNanos(1);
			Task.executeInDbIoPool(() -> {
				try {
					if (!closed.get())
						controlPlane.gcRevokedFences(deploymentId);
				} catch (Throwable ex) {
					logger.warn("periodic gcRevokedFences failed for deployment={}", deploymentId, ex);
				} finally {
					runningFenceGc.set(false);
				}
			});
		}
		if (!reclaiming)
			return;
		if (pendingReclaimByEpoch.isEmpty()) {
			reclaiming = false;
			return;
		}
		if (nowBoot < reclaimDeadlineBootNanos)
			return;
		if (!finishingReclaim.compareAndSet(false, true))
			return;
		var expired = new ArrayList<>(pendingReclaimByEpoch.values());
		Task.executeInDbIoPool(() -> {
			try {
				for (var rec : expired) {
					if (closed.get())
						return;
					long ep = rec.permissionEpoch();
					if (!pendingReclaimByEpoch.containsKey(ep))
						continue;
					localRevokedEpochs.add(ep);
					var cb = onReclaimRevoked;
					if (cb != null)
						cb.accept(ep);
					revokeWithRetry(ep);
					pendingReclaimByEpoch.remove(ep);
				}
				if (pendingReclaimByEpoch.isEmpty()) {
					reclaiming = false;
					logger.info("GCM shard={} term={} RECLAIM timeout finished after revoking {} missing lease(s)",
							shardIndex, gcmTerm, expired.size());
				}
			} catch (Throwable ex) {
				logger.error("GCM RECLAIM timeout revoke failed, will retry next tick", ex);
			} finally {
				finishingReclaim.set(false);
			}
		});
	}

	/**
	 * 正常停机 {@code NormalClose} 干净释放后从控制面注销活跃租约（不写 REVOKED 墓碑，零停机开销）。
	 */
	public void markClosedCleanlyAsync(long permissionEpoch) {
		if (permissionEpoch <= 0)
			return;
		pendingReclaimByEpoch.remove(permissionEpoch);
		Task.executeInDbIoPool(() -> {
			try {
				controlPlane.markLeaseClosedCleanly(deploymentId, permissionEpoch);
			} catch (Throwable ex) {
				logger.error("markLeaseClosedCleanly failed: epoch={}", permissionEpoch, ex);
			}
		});
	}

	/**
	 * 范式 D 核心 D-Direct 吊销路径（卸载到 dbIoPool，绝不阻塞 IO 线程）：
	 * <ol>
	 *     <li>先在控制面持久化 {@code REVOKED}，再逐库向 {@code _ZezeLeaseFence_} 写入全槽位墓碑；</li>
	 *     <li>若有死亡证明（如 Daemon 注入的 {@code exitedInstanceId}）或已过 35s 租约回收线，
	 *     落库完成即 <b>0 秒立即执行 {@code onSafeToRelease}</b>；</li>
	 *     <li>否则等待至 {@code safeReleaseBootNanos} 消除分区旧读窗口后再执行 {@code onSafeToRelease}。</li>
	 * </ol>
	 */
	public void revokeAndScheduleRelease(long permissionEpoch,
										 boolean hasDeathProof,
										 long safeReleaseBootNanos,
										 Runnable onSafeToRelease) {
		localRevokedEpochs.add(permissionEpoch);
		pendingReclaimByEpoch.remove(permissionEpoch);
		Task.executeInDbIoPool(() -> {
			if (closed.get())
				return;
			try {
				revokeWithRetry(permissionEpoch);
			} catch (Throwable ex) {
				// 吊销未落库成功绝不放权（fail-closed）！记录严重错误等待后续重试或人工介入。
				logger.fatal("D-Direct revokeFenceEpoch FAILED for epoch={}, keep keys frozen (fail-closed)",
						permissionEpoch, ex);
				return;
			}
			if (closed.get())
				return;
			long remainingMs = hasDeathProof ? 0L
					: Math.max(0L, TimeUnit.NANOSECONDS.toMillis(safeReleaseBootNanos - BootClock.bootTimeNanos()));
			if (remainingMs <= 0L) {
				onSafeToRelease.run();
			} else {
				TaskSpec.ofAction(() -> {
					if (!closed.get())
						onSafeToRelease.run();
				}).name("GcmLeaseReleaseDelay-" + permissionEpoch).scheduleNow(remainingMs);
			}
		});
	}

	private void revokeWithRetry(long permissionEpoch) {
		Throwable last = null;
		for (int attempt = 1; attempt <= MAX_REVOKE_RETRIES; attempt++) {
			try {
				controlPlane.markLeaseRevokedAndFence(deploymentId, permissionEpoch, fenceSlotCount);
				return;
			} catch (Throwable ex) {
				last = ex;
				logger.warn("D-Direct revoke attempt {}/{} failed for epoch={}",
						attempt, MAX_REVOKE_RETRIES, permissionEpoch, ex);
				try {
					Thread.sleep(Math.min(1000L, 50L * attempt));
				} catch (InterruptedException ie) {
					Thread.currentThread().interrupt();
					break;
				}
			}
		}
		throw new IllegalStateException("D-Direct revoke failed after retries for epoch=" + permissionEpoch, last);
	}

	public void close() {
		if (!closed.compareAndSet(false, true))
			return;
		closeQuietly(ownedDatabases);
		stopProvidersQuietly(ownedProviders);
	}

	private static void closeQuietly(List<Database> dbs) {
		for (var db : dbs) {
			try {
				db.close();
			} catch (Throwable ex) {
				logger.error("Close GCM-owned database failed: {}", db.getDatabaseUrl(), ex);
			}
		}
	}

	private static void stopProvidersQuietly(List<DatabaseProvider> providers) {
		for (var provider : providers) {
			try {
				provider.stop();
			} catch (Throwable ex) {
				logger.error("Stop GCM-owned database provider failed: {}", provider.getType(), ex);
			}
		}
	}

	private static String sha256Hex(String text) {
		try {
			var md = MessageDigest.getInstance("SHA-256");
			return HexFormat.of().formatHex(md.digest(text.getBytes(StandardCharsets.UTF_8)));
		} catch (NoSuchAlgorithmException e) {
			throw new IllegalStateException(e);
		}
	}
}
