package Zeze.Services;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumMap;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.ServiceLoader;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BiConsumer;
import java.util.function.LongConsumer;
import Zeze.Config;
import Zeze.Services.LeaseControlPlane.ActiveLeaseRecord;
import Zeze.Services.LeaseControlPlane.LeaderSnapshot;
import Zeze.Services.LeaseControlPlane.TermPreemptedException;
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
 * 范式 D（gcm-direct）GCM 控制面协调器：供 {@link GlobalCacheManagerAsyncServer}、
 * {@link GlobalCacheManagerServer} 与 {@link GlobalCacheManagerWithRaft} 共用。
 * <p>
 * 职责：
 * <ol>
 *     <li>管理 {@link LeaseControlPlane} 生命周期（有业务库配置时自动使用 {@link DatabaseLeaseControlPlane}，
 *     无库纯协议单测退化为 {@link InMemoryLeaseControlPlane}）；</li>
 *     <li>管理非 Raft GCM 的主节点任期租约自检（防双主脑裂下旧主反向吊销或无限续租僵尸 GS）；</li>
 *     <li>管理热备切主后的 {@code Modify}-Only {@code RECLAIM} 门禁状态与失联旧会话自动 D-Direct 吊销；</li>
 *     <li>将数据库吊销 I/O 卸载至专用阻塞 I/O 池，严禁阻塞 NIO Selector IO 线程，并对短暂 DB 故障做后台续重试。</li>
 * </ol>
 */
public final class GcmLeaseCoordinator {
	private static final Logger logger = LogManager.getLogger(GcmLeaseCoordinator.class);
	private static final int MAX_REVOKE_RETRIES = 16;
	private static final int MAX_LOCAL_REVOKED_CACHE = 8192;

	/** 显式本地单步调试开关（仅允许单机调试时豁免租约，生产默认 false 忽略 -agentlib:jdwp）。 */
	public static boolean isUnsafeDebugLeaseDisabled() {
		return "true".equalsIgnoreCase(System.getProperty("zeze.unsafeDisableLeaseForLocalDebug"));
	}

	private record PendingRevokeTask(
			long permissionEpoch,
			boolean hasDeathProof,
			long safeReleaseBootNanos,
			boolean keepQuarantine,
			Runnable onSafeToRelease) {
	}

	private enum ReclaimEntryState {
		PENDING,
		REVOKING,
		REVOKE_FAILED,
		AWAITING_RELEASE
	}

	private static final class PendingReclaimEntry {
		final ActiveLeaseRecord record;
		volatile ReclaimEntryState state = ReclaimEntryState.PENDING;

		PendingReclaimEntry(ActiveLeaseRecord record) {
			this.record = record;
		}
	}

	private final String deploymentId;
	private final int shardIndex;
	private final int shardCount;
	private final String topologyHash;
	private final int leaseDurationMs;
	private final int gcmReclaimTimeoutMs;
	private final int fenceSlotCount;
	private final boolean raftMode;
	private final long leaderLeaseWindowNanos;

	private final LeaseControlPlane controlPlane;
	private final List<Database> ownedDatabases;
	private final List<DatabaseProvider> ownedProviders;

	private volatile long gcmTerm;
	private volatile long localRevokedWatermark;
	private volatile boolean reclaiming;
	private volatile long reclaimDeadlineBootNanos;
	private final AtomicLong leaderLeaseDeadlineBootNanos = new AtomicLong(Long.MAX_VALUE);
	private volatile long nextLeaderCheckBootNanos;
	private volatile long nextFenceGcBootNanos = BootClock.bootTimeNanos() + TimeUnit.MINUTES.toNanos(1);
	private volatile long nextFailedRevokeRetryBootNanos;
	private volatile long nextQuarantineClearRetryBootNanos;
	private volatile long nextCleanCloseRetryBootNanos;
	private volatile @Nullable BiConsumer<Integer, Long> onReclaimRevoked;
	private volatile @Nullable LongConsumer onReclaimFenceCommitted;
	private volatile @Nullable Runnable onDeposed;
	private final ConcurrentHashMap<Long, PendingReclaimEntry> pendingReclaimByEpoch = new ConcurrentHashMap<>();
	private final Set<Long> pendingQuarantineEpochs = ConcurrentHashMap.newKeySet();
	private final Set<Long> pendingQuarantineClears = ConcurrentHashMap.newKeySet();
	private final Set<Long> pendingCleanCloses = ConcurrentHashMap.newKeySet();
	private final ConcurrentHashMap<Long, PendingRevokeTask> failedRevokes = new ConcurrentHashMap<>();
	private final ConcurrentHashMap<Long, PendingRevokeTask> pendingDelayedReleases = new ConcurrentHashMap<>();
	// 本地已吊销缓存按单调插入序号追踪，满缓存时淘汰最老插入项而非数值最小代次，避免并发误踢刚吊销的长寿旧代次
	private final ConcurrentHashMap<Long, Long> localRevokedEpochs = new ConcurrentHashMap<>();
	private final AtomicLong localRevokedSeq = new AtomicLong();
	private final AtomicBoolean closed = new AtomicBoolean();
	private final AtomicBoolean deposed = new AtomicBoolean();
	private final AtomicBoolean finishingReclaim = new AtomicBoolean();
	private final AtomicBoolean runningFenceGc = new AtomicBoolean();
	private final AtomicBoolean checkingLeaderTerm = new AtomicBoolean();
	private final AtomicBoolean retryingFailedRevokes = new AtomicBoolean();
	private final AtomicBoolean retryingQuarantineClears = new AtomicBoolean();
	private final AtomicBoolean retryingCleanCloses = new AtomicBoolean();
	private final AtomicBoolean trimmingLocalRevoked = new AtomicBoolean();

	private GcmLeaseCoordinator(
			String deploymentId,
			int shardIndex,
			int shardCount,
			String topologyHash,
			int leaseDurationMs,
			int gcmReclaimTimeoutMs,
			int fenceSlotCount,
			boolean raftMode,
			LeaseControlPlane controlPlane,
			List<Database> ownedDatabases,
			List<DatabaseProvider> ownedProviders) {
		if (!isUnsafeDebugLeaseDisabled() && gcmReclaimTimeoutMs <= leaseDurationMs) {
			throw new IllegalArgumentException(
					"GCM gcmReclaimTimeoutMs (" + gcmReclaimTimeoutMs
							+ ") must be strictly greater than leaseDurationMs (" + leaseDurationMs + ")");
		}
		this.deploymentId = deploymentId;
		this.shardIndex = shardIndex;
		this.shardCount = shardCount;
		this.topologyHash = topologyHash;
		this.leaseDurationMs = leaseDurationMs;
		this.gcmReclaimTimeoutMs = gcmReclaimTimeoutMs;
		this.fenceSlotCount = fenceSlotCount;
		this.raftMode = raftMode;
		long marginNanos = TimeUnit.MILLISECONDS.toNanos((long)gcmReclaimTimeoutMs - leaseDurationMs);
		// 为跨机时钟漂移、BootClock 休眠检测阈值及调度抖动预留 50% 安全余量（且严格小于 marginNanos）
		this.leaderLeaseWindowNanos = marginNanos > 0L
				? Math.max(1L, marginNanos / 2)
				: Math.max(TimeUnit.MILLISECONDS.toNanos(500), TimeUnit.MILLISECONDS.toNanos(leaseDurationMs) / 6);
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
		int effLeaseMs = leaseDurationMs > 0 ? leaseDurationMs : AchillesHeelConfig.DEFAULT_LEASE_DURATION_MS;
		int effReclaimMs = gcmReclaimTimeoutMs > 0 ? gcmReclaimTimeoutMs : AchillesHeelConfig.DEFAULT_GCM_LEASE_RECLAIM_MS;
		validateLeaseTimeouts(effLeaseMs, effReclaimMs);

		var owned = new ArrayList<Database>();
		var ownedProviders = new ArrayList<DatabaseProvider>();
		LeaseControlPlane cp = openControlPlane(
				config, injectedControlPlane, injectedDatabases, deploymentId, owned, ownedProviders);

		var topoHash = sha256Hex(topologySpec.isEmpty() ? ("shardCount=" + shardCount) : topologySpec);
		GcmLeaseCoordinator coord;
		try {
			coord = new GcmLeaseCoordinator(
					deploymentId.isEmpty() ? "default" : deploymentId,
					shardIndex,
					Math.max(1, shardCount),
					topoHash,
					effLeaseMs,
					effReclaimMs,
					fenceSlotCount > 0 ? fenceSlotCount : LeaseFence.DEFAULT_SLOT_COUNT,
					false,
					cp,
					owned,
					ownedProviders);
		} catch (Throwable ex) {
			closeQuietly(owned);
			stopProvidersQuietly(ownedProviders);
			throw ex;
		}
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
		int effLeaseMs = leaseDurationMs > 0 ? leaseDurationMs : AchillesHeelConfig.DEFAULT_LEASE_DURATION_MS;
		int effReclaimMs = gcmReclaimTimeoutMs > 0 ? gcmReclaimTimeoutMs : AchillesHeelConfig.DEFAULT_GCM_LEASE_RECLAIM_MS;
		validateLeaseTimeouts(effLeaseMs, effReclaimMs);

		var owned = new ArrayList<Database>();
		var ownedProviders = new ArrayList<DatabaseProvider>();
		LeaseControlPlane cp = openControlPlane(
				config, injectedControlPlane, injectedDatabases, deploymentId, owned, ownedProviders);

		try {
			return new GcmLeaseCoordinator(
					deploymentId.isEmpty() ? "default" : deploymentId,
					shardIndex,
					Math.max(1, shardCount),
					"",
					effLeaseMs,
					effReclaimMs,
					fenceSlotCount > 0 ? fenceSlotCount : LeaseFence.DEFAULT_SLOT_COUNT,
					true,
					cp,
					owned,
					ownedProviders);
		} catch (Throwable ex) {
			closeQuietly(owned);
			stopProvidersQuietly(ownedProviders);
			throw ex;
		}
	}

	private static final int MIN_LEASE_MARGIN_MS = 50;

	private static final class CoordinatorClosedException extends RuntimeException {
		CoordinatorClosedException(String message) {
			super(message);
		}
	}

	private static void validateLeaseTimeouts(int leaseDurationMs, int gcmReclaimTimeoutMs) {
		if (!isUnsafeDebugLeaseDisabled()
				&& (gcmReclaimTimeoutMs <= leaseDurationMs
				|| gcmReclaimTimeoutMs - leaseDurationMs < MIN_LEASE_MARGIN_MS)) {
			throw new IllegalArgumentException(
					"GCM gcmReclaimTimeoutMs (" + gcmReclaimTimeoutMs
							+ ") must exceed leaseDurationMs (" + leaseDurationMs
							+ ") by at least " + MIN_LEASE_MARGIN_MS + "ms");
		}
	}

	private static void requireNoFailOpenPersistentDisableOperates(Collection<Database> dbs) {
		for (var db : dbs) {
			if (!db.isLocalSingleProcess()
					&& db.getConf().getDatabaseType() != Config.DbType.Memory
					&& db.getConf().isDisableOperates()) {
				throw new IllegalStateException(
						"All persistent databases have DisableOperates=true; Paradigm-D LeaseControlPlane refuses "
								+ "fail-open fallback to InMemoryLeaseControlPlane: "
								+ db.getClass().getSimpleName() + " url=" + db.getDatabaseUrl());
			}
		}
	}

	private static LeaseControlPlane openControlPlane(
			@Nullable Config config,
			@Nullable LeaseControlPlane injectedControlPlane,
			@Nullable Collection<Database> injectedDatabases,
			String deploymentId,
			List<Database> owned,
			List<DatabaseProvider> ownedProviders) {
		String preferredDbName = config != null && config.getDefaultTableConf() != null
				? config.getDefaultTableConf().getDatabaseName() : null;
		if (injectedControlPlane != null)
			return injectedControlPlane;
		if (injectedDatabases != null && !injectedDatabases.isEmpty()) {
			var primary = pickPrimaryDatabase(injectedDatabases, preferredDbName);
			if (primary == null)
				requireNoFailOpenPersistentDisableOperates(injectedDatabases);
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

			var primary = pickPrimaryDatabase(opened, preferredDbName);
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
			if (primary == null)
				requireNoFailOpenPersistentDisableOperates(opened);
			return new InMemoryLeaseControlPlane(opened);
		} catch (Throwable ex) {
			closeQuietly(owned);
			stopProvidersQuietly(ownedProviders);
			throw Task.forceThrow(ex);
		}
	}

	/**
	 * 确定性选择控制面主库：若配置中存在持久化共享库，仅允许从持久化库中选择（绝不静默降级到 Memory 导致跨进程脑裂）；
	 * 否则在剩余库中优先 defaultTableConf 指定库，其次默认 "" 库，再按库名字典序取最小。
	 */
	private static @Nullable Database pickPrimaryDatabase(Collection<Database> dbs, @Nullable String preferredName) {
		boolean hasPersistent = false;
		for (var db : dbs) {
			if (!db.isLocalSingleProcess() && db.getConf().getDatabaseType() != Config.DbType.Memory) {
				hasPersistent = true;
				break;
			}
		}
		Database preferred = null;
		Database defaultEmpty = null;
		Database smallest = null;
		for (var db : dbs) {
			if (db.isLocalSingleProcess() || db.getConf().isDisableOperates())
				continue;
			if (hasPersistent && db.getConf().getDatabaseType() == Config.DbType.Memory)
				continue;
			var name = db.getConf().getName();
			if (preferredName != null && !preferredName.isEmpty() && preferredName.equals(name))
				preferred = db;
			if (name.isEmpty())
				defaultEmpty = db;
			if (smallest == null || name.compareTo(smallest.getConf().getName()) < 0)
				smallest = db;
		}
		if (preferred != null)
			return preferred;
		if (defaultEmpty != null)
			return defaultEmpty;
		return smallest;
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

	private long leaderCheckIntervalNanos() {
		return Math.min(TimeUnit.SECONDS.toNanos(1),
				Math.max(TimeUnit.MILLISECONDS.toNanos(10), leaderLeaseWindowNanos / 3));
	}

	private void electAndInitializeReclaim() {
		long electStartBoot = BootClock.bootTimeNanos();
		LeaderSnapshot snap = controlPlane.electLeaderAndBumpTerm(
				deploymentId, shardIndex, topologyHash, shardCount, fenceSlotCount);
		gcmTerm = snap.gcmTerm();
		leaderLeaseDeadlineBootNanos.set(electStartBoot + leaderLeaseWindowNanos);
		nextLeaderCheckBootNanos = electStartBoot + leaderCheckIntervalNanos();
		localRevokedWatermark = snap.revokedWatermark();
		for (long ep : snap.revokedEpochs()) {
			if (ep > localRevokedWatermark)
				localRevokedEpochs.put(ep, localRevokedSeq.incrementAndGet());
		}
		localRevokedEpochs.keySet().removeIf(ep -> ep <= localRevokedWatermark);
		if (snap.shardActiveLeases().isEmpty() && snap.shardQuarantineEpochs().isEmpty()) {
			reclaiming = false;
			return;
		}
		for (var rec : snap.shardActiveLeases())
			pendingReclaimByEpoch.put(rec.permissionEpoch(), new PendingReclaimEntry(rec));
		pendingQuarantineEpochs.addAll(snap.shardQuarantineEpochs());
		reclaiming = true;
		reclaimDeadlineBootNanos = BootClock.bootTimeNanos() + TimeUnit.MILLISECONDS.toNanos(gcmReclaimTimeoutMs);
		logger.info("GCM shard={} term={} entered Modify-Only RECLAIM for {} active lease(s), {} quarantine epoch(s), deadline={}ms",
				shardIndex, gcmTerm, pendingReclaimByEpoch.size(), pendingQuarantineEpochs.size(), gcmReclaimTimeoutMs);
	}

	/** 注册 RECLAIM 超时/退出吊销回调：freezeBeforeFence(serverId, epoch) 在写库前持 slotLock 冻结会话，releaseAfterFence 在墓碑落盘后释放残留键。 */
	public void setOnReclaimRevoked(@Nullable BiConsumer<Integer, Long> freezeBeforeFence,
									@Nullable LongConsumer releaseAfterFence) {
		this.onReclaimRevoked = freezeBeforeFence;
		this.onReclaimFenceCommitted = releaseAfterFence;
	}

	/** 兼容旧单参数 LongConsumer 重载。 */
	public void setOnReclaimRevoked(@Nullable LongConsumer freezeBeforeFence,
									@Nullable LongConsumer releaseAfterFence) {
		this.onReclaimRevoked = freezeBeforeFence != null ? (serverId, ep) -> freezeBeforeFence.accept(ep) : null;
		this.onReclaimFenceCommitted = releaseAfterFence;
	}

	/** 兼容单回调重载：仅冻结不额外触发释放。 */
	public void setOnReclaimRevoked(@Nullable LongConsumer callback) {
		this.onReclaimRevoked = callback != null ? (serverId, ep) -> callback.accept(ep) : null;
		this.onReclaimFenceCommitted = null;
	}

	/** 注册任期被抢占（双主退位）回调，供 GCM 立即踢出全部本地旧连接并拒绝续租。 */
	public void setOnDeposed(@Nullable Runnable callback) {
		this.onDeposed = callback;
	}

	public boolean isDeposed() {
		return deposed.get();
	}

	/**
	 * 非 Raft GCM 主节点任期权威是否仍在有效租期内：
	 * <ul>
	 *     <li>若已确认被新主抢占（{@code deposed}）永久返回 {@code false}；</li>
	 *     <li>若因与控制面库失联超过 {@code gcmReclaimTimeoutMs - leaseDurationMs} 安全裕度，临时返回 {@code false}
	 *     暂停续租，确保分区旧 GS 读租约在新主退出 RECLAIM 前必然过期。</li>
	 * </ul>
	 */
	public boolean isLeaderAuthorityValid() {
		if (raftMode)
			return true;
		if (deposed.get())
			return false;
		if (isUnsafeDebugLeaseDisabled())
			return true;
		return BootClock.bootTimeNanos() < leaderLeaseDeadlineBootNanos.get();
	}

	private void advanceLeaderLeaseDeadline(long candidate) {
		if (raftMode || deposed.get())
			return;
		leaderLeaseDeadlineBootNanos.updateAndGet(
				cur -> cur == Long.MIN_VALUE ? Long.MIN_VALUE : Math.max(cur, candidate));
	}

	private void markDeposed(String reason) {
		leaderLeaseDeadlineBootNanos.set(Long.MIN_VALUE);
		if (deposed.compareAndSet(false, true)) {
			leaderLeaseDeadlineBootNanos.set(Long.MIN_VALUE);
			logger.error("GCM shard={} term={} deposed (step down): {}", shardIndex, gcmTerm, reason);
			reclaiming = false;
			pendingReclaimByEpoch.clear();
			pendingQuarantineEpochs.clear();
			pendingQuarantineClears.clear();
			pendingCleanCloses.clear();
			failedRevokes.clear();
			pendingDelayedReleases.clear();
			var cb = onDeposed;
			if (cb != null) {
				try {
					cb.run();
				} catch (Throwable ex) {
					logger.error("onDeposed callback failed", ex);
				}
			}
		}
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

	/** 在 slotLock 内同步登记本地已吊销标记，阻断解锁后与并发 ReLogin 的复活窗口。 */
	public void markLocalRevoked(long permissionEpoch) {
		if (permissionEpoch > 0 && permissionEpoch > localRevokedWatermark) {
			localRevokedEpochs.put(permissionEpoch, localRevokedSeq.incrementAndGet());
			trimLocalRevokedCacheIfNeeded(permissionEpoch);
		}
	}

	private void trimLocalRevokedCacheIfNeeded(long protectEpoch) {
		if (localRevokedEpochs.size() <= MAX_LOCAL_REVOKED_CACHE)
			return;
		if (!trimmingLocalRevoked.compareAndSet(false, true))
			return;
		try {
			long wm = localRevokedWatermark;
			localRevokedEpochs.keySet().removeIf(ep -> ep <= wm);
			if (localRevokedEpochs.size() <= MAX_LOCAL_REVOKED_CACHE)
				return;
			// 若超长寿 GS 钉死水位导致本地已吊销缓存仍超上限，按插入序批量淘汰 25% 最早插入项（避免误踢刚吊销的长寿旧代次）；
			// 严禁淘汰刚刚标记的 protectEpoch 以及仍在 RECLAIM/在途重试/延迟释放/隔离中的代次！
			int targetSize = MAX_LOCAL_REVOKED_CACHE - (MAX_LOCAL_REVOKED_CACHE >>> 2);
			int excess = localRevokedEpochs.size() - targetSize;
			if (excess > 0) {
				var entries = new ArrayList<>(localRevokedEpochs.entrySet());
				entries.sort(Comparator.comparingLong(Map.Entry::getValue));
				int dropped = 0;
				for (int i = 0; i < entries.size() && dropped < excess; i++) {
					var entry = entries.get(i);
					long ep = entry.getKey();
					if (ep == protectEpoch || pendingReclaimByEpoch.containsKey(ep)
							|| failedRevokes.containsKey(ep) || pendingDelayedReleases.containsKey(ep)
							|| pendingQuarantineEpochs.contains(ep)) {
						continue;
					}
					if (localRevokedEpochs.remove(ep, entry.getValue()))
						dropped++;
				}
			}
		} finally {
			trimmingLocalRevoked.set(false);
		}
	}

	/** 纯本地 O(1) 判定是否已吊销（不触发 DB I/O，可安全在 NIO Selector 线程调用）。 */
	public boolean isEpochRevokedLocal(long permissionEpoch) {
		if (permissionEpoch <= 0)
			return true;
		return permissionEpoch <= localRevokedWatermark || localRevokedEpochs.containsKey(permissionEpoch);
	}

	public boolean isEpochRevoked(long permissionEpoch) {
		if (isEpochRevokedLocal(permissionEpoch))
			return true;
		if (controlPlane.isEpochRevoked(deploymentId, permissionEpoch)) {
			markLocalRevoked(permissionEpoch);
			return true;
		}
		return false;
	}

	/** 分配全局单调新 epoch 并向控制面登记活跃租约（同步证明当前 gcmTerm 仍权威，顺带推进任期租约）。 */
	public long allocateEpochAndRegister(int serverId, long instanceId) {
		long sendBoot = BootClock.bootTimeNanos();
		try {
			long epoch = controlPlane.allocateEpochAndRegisterLease(deploymentId, shardIndex, gcmTerm, serverId, instanceId);
			advanceLeaderLeaseDeadline(sendBoot + leaderLeaseWindowNanos);
			return epoch;
		} catch (TermPreemptedException preempted) {
			markDeposed(preempted.getMessage());
			throw preempted;
		}
	}

	/** Raft GCM 专用全局单调发号（不检查外部 gcmTerm，由 Raft 任期保障主节点唯一性）。 */
	public long allocateEpochForRaft(int serverId, long instanceId) {
		return controlPlane.allocateEpochWithoutTermCheck(deploymentId, shardIndex, serverId, instanceId);
	}

	/** 同步执行 D-Direct 吊销落库（带重试，失败抛异常 fail-closed）；仅落库成功后登记本地已吊销标记。 */
	public void revokeSync(long permissionEpoch) {
		if (permissionEpoch <= 0)
			return;
		revokeWithRetry(permissionEpoch);
		markLocalRevoked(permissionEpoch);
		pendingReclaimByEpoch.remove(permissionEpoch);
	}

	/** Raft Leader 选主就绪后异步排空控制面残留的未完成待补写墓碑（绝不阻塞 raft.lock()）。 */
	public void drainPendingRevokesAsync() {
		if (closed.get())
			return;
		try {
			Task.executeInDbIoPool(() -> {
				if (closed.get())
					return;
				try {
					controlPlane.drainPendingRevokes(deploymentId, fenceSlotCount);
				} catch (Throwable ex) {
					logger.warn("drainPendingRevokesAsync failed for deployment={}", deploymentId, ex);
				}
			});
		} catch (Throwable ex) {
			logger.warn("submit drainPendingRevokesAsync failed for deployment={}", deploymentId, ex);
		}
	}

	/** Raft Leader 守护周期调用：后台低频（60s）执行历史已吊销墓碑 GC 并补清挂起的干净注销。 */
	public void tickFenceGcForRaft() {
		if (closed.get())
			return;
		long nowBoot = BootClock.bootTimeNanos();
		retryPendingCleanCloses(nowBoot);
		if (nowBoot >= nextFenceGcBootNanos && runningFenceGc.compareAndSet(false, true)) {
			nextFenceGcBootNanos = nowBoot + TimeUnit.MINUTES.toNanos(1);
			try {
				Task.executeInDbIoPool(() -> {
					try {
						if (closed.get())
							return;
						long wm = controlPlane.gcRevokedFencesAndGetWatermark(deploymentId, fenceSlotCount);
						if (wm > localRevokedWatermark) {
							localRevokedWatermark = wm;
							localRevokedEpochs.keySet().removeIf(ep -> ep <= wm);
						}
					} catch (Throwable ex) {
						logger.warn("raft periodic gcRevokedFences failed for deployment={}", deploymentId, ex);
					} finally {
						runningFenceGc.set(false);
					}
				});
			} catch (Throwable ex) {
				runningFenceGc.set(false);
				logger.warn("submit raft gcRevokedFences failed", ex);
			}
		}
	}

	/** 检查一个旧会话是否在当前 RECLAIM 门禁的待重建活跃列表中（且处于 PENDING 状态未被吊销）。 */
	public @Nullable ActiveLeaseRecord matchPendingReclaim(int serverId, long instanceId, long permissionEpoch) {
		if (permissionEpoch <= 0 || isEpochRevokedLocal(permissionEpoch))
			return null;
		var entry = pendingReclaimByEpoch.get(permissionEpoch);
		if (entry == null || entry.state != ReclaimEntryState.PENDING)
			return null;
		var rec = entry.record;
		if (rec.serverId() != serverId)
			return null;
		if (instanceId != 0 && rec.instanceId() != 0 && rec.instanceId() != instanceId)
			return null;
		return rec;
	}

	/**
	 * 供 {@code processReclaim} 在持 {@code sender.lock()} 内原子抢占完成 RECLAIM：
	 * 仅当当前主权威有效且该 epoch 明确处于 {@code PENDING}（未被超时/死亡证明抢占且未退位清空）时返回 {@code true}。
	 */
	public boolean tryCompleteReclaim(long permissionEpoch) {
		if (permissionEpoch <= 0 || closed.get() || !isLeaderAuthorityValid() || isEpochRevokedLocal(permissionEpoch))
			return false;
		var won = new boolean[]{false};
		pendingReclaimByEpoch.computeIfPresent(permissionEpoch, (ep, entry) -> {
			if (entry.state == ReclaimEntryState.PENDING) {
				won[0] = true;
				return null; // 原子摘除，阻止并发超时/死亡证明再次发起吊销
			}
			return entry;
		});
		if (won[0])
			tryExitReclaimIfDrained();
		return won[0];
	}

	/** 供 NormalClose / RECLAIM 超时或安全释放到期后核销；仅当待等表与读租约隔离集均为空时退出 RECLAIM 进入 SERVING。 */
	public void completeReclaim(long permissionEpoch) {
		pendingReclaimByEpoch.remove(permissionEpoch);
		tryExitReclaimIfDrained();
	}

	private void tryExitReclaimIfDrained() {
		if (reclaiming && pendingReclaimByEpoch.isEmpty() && pendingQuarantineEpochs.isEmpty()) {
			reclaiming = false;
			logger.info("GCM shard={} term={} completed Modify-Only RECLAIM, entering SERVING", shardIndex, gcmTerm);
		}
	}

	/** 原子抢占 PENDING/REVOKE_FAILED 条目进入 REVOKING；已有其他线程在途吊销或已被 RECLAIMED 时返回 null。 */
	private @Nullable ActiveLeaseRecord claimReclaimEntryForRevoke(long permissionEpoch) {
		var claimed = new ActiveLeaseRecord[1];
		pendingReclaimByEpoch.computeIfPresent(permissionEpoch, (ep, entry) -> {
			if (entry.state == ReclaimEntryState.PENDING || entry.state == ReclaimEntryState.REVOKE_FAILED) {
				entry.state = ReclaimEntryState.REVOKING;
				claimed[0] = entry.record;
			}
			return entry;
		});
		return claimed[0];
	}

	/** 判断该 epoch 是否已被 RECLAIM 超时/死亡证明流程原子抢占并接管（避免 processReclaim 重复走 +35s 延迟路径）。 */
	public boolean isReclaimRevoking(long permissionEpoch) {
		var entry = pendingReclaimByEpoch.get(permissionEpoch);
		return entry != null && entry.state == ReclaimEntryState.REVOKING;
	}

	private void executeClaimedReclaimRevoke(ActiveLeaseRecord rec) {
		long ep = rec.permissionEpoch();
		try {
			if (closed.get() || deposed.get())
				return;
			// 先回调 onReclaimRevoked（在 slotLock 下冻结、移入 frozenReclaimSessions 并同步 markLocalRevoked），
			// 杜绝提前暴露 localRevoked 触发并发 processReclaim 抢先摘除 sessions 并走多余 +35s 延迟释放。
			var cb = onReclaimRevoked;
			if (cb != null)
				cb.accept(rec.serverId(), ep);
			markLocalRevoked(ep);
			revokeWithRetry(ep);
			var afterCb = onReclaimFenceCommitted;
			if (afterCb != null)
				afterCb.accept(ep);
			completeReclaim(ep);
		} catch (CoordinatorClosedException ignored) {
			// 正常关闭中止，绝不误触发 markDeposed
		} catch (TermPreemptedException preempted) {
			if (!closed.get())
				markDeposed(preempted.getMessage());
		} catch (Throwable ex) {
			// 失败保留 REVOKING->REVOKE_FAILED 状态，由下一轮 tickReclaimTimeout 重试，绝不泄漏 frozenReclaimSessions
			pendingReclaimByEpoch.computeIfPresent(ep, (k, entry) -> {
				if (entry.state == ReclaimEntryState.REVOKING)
					entry.state = ReclaimEntryState.REVOKE_FAILED;
				return entry;
			});
			logger.error("RECLAIM revoke failed for epoch={}, marked REVOKE_FAILED for retry (fail-closed)", ep, ex);
		}
	}

	/**
	 * 收到外部死亡证明（exitedInstanceId）时，若该已退出实例仍在 RECLAIM 待等表中，原子抢占后异步吊销并核销。
	 * 吊销失败绝不核销（fail-closed），由 RECLAIM 超时重试路径兜底。
	 */
	public void notifyExitedInstance(long exitedInstanceId) {
		if (exitedInstanceId == 0 || pendingReclaimByEpoch.isEmpty() || closed.get() || deposed.get())
			return;
		for (var entry : pendingReclaimByEpoch.values()) {
			var rec = entry.record;
			if (rec.instanceId() == exitedInstanceId) {
				var claimed = claimReclaimEntryForRevoke(rec.permissionEpoch());
				if (claimed == null)
					continue;
				try {
					Task.executeInDbIoPool(() -> executeClaimedReclaimRevoke(claimed));
				} catch (Throwable submitEx) {
					pendingReclaimByEpoch.computeIfPresent(claimed.permissionEpoch(), (k, e) -> {
						if (e.state == ReclaimEntryState.REVOKING)
							e.state = ReclaimEntryState.REVOKE_FAILED;
						return e;
					});
					logger.error("submit notifyExitedInstance revoke failed for epoch={}", claimed.permissionEpoch(), submitEx);
				}
			}
		}
	}

	/**
	 * 由 GCM 守护定时调用：
	 * <ol>
	 *     <li>非 Raft GCM 周期校验控制面 {@code getCurrentTerm == gcmTerm}，推进主节点任期租约或立即退位；</li>
	 *     <li>重试因短暂 DB 故障挂起的在途吊销任务，恢复后自动放权自愈；</li>
	 *     <li>后台低频（60s）触发历史已吊销栅栏墓碑 GC 并推进本地水位清理缓存；</li>
	 *     <li>检查 RECLAIM 门禁是否超过上限，超时则对仍未上报的失联旧会话执行 D-Direct 吊销后退出 RECLAIM。</li>
	 * </ol>
	 */
	public void tickReclaimTimeout() {
		if (closed.get() || deposed.get())
			return;
		long nowBoot = BootClock.bootTimeNanos();

		// 1. 非 Raft 主节点任期权威租约自检（隔离到关键线程池，防止副库抖动塞满 dbIoPool 饿死任期续租）
		if (!raftMode && nowBoot >= nextLeaderCheckBootNanos && checkingLeaderTerm.compareAndSet(false, true)) {
			nextLeaderCheckBootNanos = nowBoot + leaderCheckIntervalNanos();
			try {
				Task.getCriticalThreadPool().execute(() -> {
					try {
						if (closed.get() || deposed.get())
							return;
						long sendBoot = BootClock.bootTimeNanos();
						long curTerm = controlPlane.getCurrentTerm(deploymentId, shardIndex);
						if (curTerm != gcmTerm) {
							markDeposed("controlPlane term=" + curTerm + " != local gcmTerm=" + gcmTerm);
							return;
						}
						advanceLeaderLeaseDeadline(sendBoot + leaderLeaseWindowNanos);
					} catch (Throwable ex) {
						logger.warn("GCM leader term check failed: shard={} term={}", shardIndex, gcmTerm, ex);
					} finally {
						checkingLeaderTerm.set(false);
					}
				});
			} catch (Throwable submitEx) {
				checkingLeaderTerm.set(false);
				logger.warn("submit leader term check failed", submitEx);
			}
		}

		// 2. 重试因短暂 DB 故障挂起的 D-Direct 吊销（每轮每条单次探测、遇非抢占 DB 异常立即熔断交 2s 退避，避免 O(N) 超时风暴）
		if (!failedRevokes.isEmpty() && nowBoot >= nextFailedRevokeRetryBootNanos
				&& retryingFailedRevokes.compareAndSet(false, true)) {
			nextFailedRevokeRetryBootNanos = nowBoot + TimeUnit.SECONDS.toNanos(2);
			var pendingTasks = new ArrayList<>(failedRevokes.values());
			try {
				Task.executeInDbIoPool(() -> {
					try {
						for (var task : pendingTasks) {
							if (closed.get() || deposed.get())
								return;
							try {
								revokeOnce(task.permissionEpoch(), task.keepQuarantine());
							} catch (CoordinatorClosedException ignored) {
								return;
							} catch (TermPreemptedException preempted) {
								if (!closed.get())
									markDeposed(preempted.getMessage());
								return;
							} catch (Throwable ex) {
								logger.warn("Retry D-Direct revoke still failing for epoch={}, aborting pass until next tick",
										task.permissionEpoch(), ex);
								break;
							}
							failedRevokes.remove(task.permissionEpoch(), task);
							scheduleReleaseCallback(task.permissionEpoch(), task.hasDeathProof(),
									task.safeReleaseBootNanos(), task.keepQuarantine(), task.onSafeToRelease());
						}
					} finally {
						retryingFailedRevokes.set(false);
					}
				});
			} catch (Throwable submitEx) {
				retryingFailedRevokes.set(false);
				logger.warn("submit failedRevokes retry failed", submitEx);
			}
		}

		// 2b. 兜底排空调度失败而挂起的延迟放权任务（先快照再遍历，且分别追踪 dbIo/scheduler 失败防止饿死已到期任务）
		if (!pendingDelayedReleases.isEmpty()) {
			var snapshot = new ArrayList<>(pendingDelayedReleases.entrySet());
			boolean dbIoFailed = false;
			boolean schedulerFailed = false;
			for (var entry : snapshot) {
				if (closed.get() || deposed.get() || (dbIoFailed && schedulerFailed))
					break;
				var task = entry.getValue();
				if (task.hasDeathProof() || nowBoot >= task.safeReleaseBootNanos()) {
					if (dbIoFailed)
						continue;
					if (pendingDelayedReleases.remove(entry.getKey(), task)) {
						try {
							Task.executeInDbIoPool(() -> runReleaseFinish(
									task.permissionEpoch(), task.keepQuarantine(), task.onSafeToRelease()));
						} catch (Throwable submitEx) {
							if (!closed.get() && !deposed.get())
								pendingDelayedReleases.putIfAbsent(task.permissionEpoch(), task);
							logger.warn("retry pendingDelayedReleases submit failed for epoch={}",
									task.permissionEpoch(), submitEx);
							dbIoFailed = true;
						}
					}
				} else if (!schedulerFailed && pendingDelayedReleases.remove(entry.getKey(), task)) {
					if (!scheduleReleaseCallback(task.permissionEpoch(), task.hasDeathProof(),
							task.safeReleaseBootNanos(), task.keepQuarantine(), task.onSafeToRelease())) {
						schedulerFailed = true;
					}
				}
			}
		}

		// 2c. 重试因瞬时 DB/池故障未能清理的控制面读租约隔离标记，防止陈旧条目无限累积
		if (!raftMode && !pendingQuarantineClears.isEmpty() && nowBoot >= nextQuarantineClearRetryBootNanos
				&& retryingQuarantineClears.compareAndSet(false, true)) {
			nextQuarantineClearRetryBootNanos = nowBoot + TimeUnit.SECONDS.toNanos(5);
			var toClear = new ArrayList<>(pendingQuarantineClears);
			try {
				Task.executeInDbIoPool(() -> {
					try {
						if (closed.get() || deposed.get() || toClear.isEmpty())
							return;
						controlPlane.clearQuarantineEpochs(deploymentId, shardIndex, gcmTerm, toClear);
						pendingQuarantineClears.removeAll(toClear);
					} catch (TermPreemptedException preempted) {
						markDeposed(preempted.getMessage());
					} catch (Throwable ex) {
						logger.warn("retry clearQuarantineEpochs failed: shard={} epochs={}", shardIndex, toClear, ex);
					} finally {
						retryingQuarantineClears.set(false);
					}
				});
			} catch (Throwable submitEx) {
				retryingQuarantineClears.set(false);
				logger.warn("submit retry clearQuarantineEpochs failed", submitEx);
			}
		}

		// 2d. 重试因瞬时 DB/池故障未能注销的干净关闭 epoch，防泄漏 activeLeases 导致切主误吊销或钉死 GC 水位
		retryPendingCleanCloses(nowBoot);

		// 3. 后台低频（60s）触发历史已吊销栅栏墓碑 GC 并清理本地已吊销缓存
		if (nowBoot >= nextFenceGcBootNanos && runningFenceGc.compareAndSet(false, true)) {
			nextFenceGcBootNanos = nowBoot + TimeUnit.MINUTES.toNanos(1);
			try {
				Task.executeInDbIoPool(() -> {
					try {
						if (closed.get() || deposed.get())
							return;
						long wm = raftMode
								? controlPlane.gcRevokedFencesAndGetWatermark(deploymentId, fenceSlotCount)
								: controlPlane.gcRevokedFences(deploymentId, shardIndex, gcmTerm, fenceSlotCount);
						if (wm > localRevokedWatermark) {
							localRevokedWatermark = wm;
							localRevokedEpochs.keySet().removeIf(ep -> ep <= wm);
						}
					} catch (TermPreemptedException preempted) {
						markDeposed(preempted.getMessage());
					} catch (Throwable ex) {
						logger.warn("periodic gcRevokedFences failed for deployment={}", deploymentId, ex);
					} finally {
						runningFenceGc.set(false);
					}
				});
			} catch (Throwable submitEx) {
				runningFenceGc.set(false);
				logger.warn("submit gcRevokedFences failed", submitEx);
			}
		}

		// 4. RECLAIM 门禁超时吊销与读租约隔离期排空
		if (!reclaiming)
			return;
		if (pendingReclaimByEpoch.isEmpty() && pendingQuarantineEpochs.isEmpty()) {
			reclaiming = false;
			return;
		}
		if (nowBoot < reclaimDeadlineBootNanos)
			return;
		if (!finishingReclaim.compareAndSet(false, true))
			return;
		var expiredKeys = new ArrayList<>(pendingReclaimByEpoch.keySet());
		var expiredQuarantine = new ArrayList<>(pendingQuarantineEpochs);
		try {
			Task.executeInDbIoPool(() -> {
				try {
					int revokedCount = 0;
					for (long ep : expiredKeys) {
						if (closed.get() || deposed.get())
							return;
						var claimed = claimReclaimEntryForRevoke(ep);
						if (claimed == null)
							continue;
						executeClaimedReclaimRevoke(claimed);
						revokedCount++;
					}
					if (!expiredQuarantine.isEmpty() && !closed.get() && !deposed.get()) {
						if (!raftMode) {
							try {
								controlPlane.clearQuarantineEpochs(deploymentId, shardIndex, gcmTerm, expiredQuarantine);
							} catch (TermPreemptedException preempted) {
								if (!closed.get())
									markDeposed(preempted.getMessage());
								return;
							} catch (Throwable ex) {
								if (!closed.get() && !deposed.get())
									pendingQuarantineClears.addAll(expiredQuarantine);
								logger.warn("clearQuarantineEpochs after RECLAIM deadline failed, queued for retry: shard={} epochs={}",
										shardIndex, expiredQuarantine, ex);
							}
						}
						pendingQuarantineEpochs.removeAll(expiredQuarantine);
					}
					if (reclaiming && pendingReclaimByEpoch.isEmpty() && pendingQuarantineEpochs.isEmpty()) {
						reclaiming = false;
						logger.info("GCM shard={} term={} RECLAIM timeout finished after revoking {} missing lease(s), clearing {} quarantine epoch(s)",
								shardIndex, gcmTerm, revokedCount, expiredQuarantine.size());
					}
				} finally {
					finishingReclaim.set(false);
				}
			});
		} catch (Throwable submitEx) {
			finishingReclaim.set(false);
			logger.error("submit RECLAIM timeout revoke failed", submitEx);
		}
	}

	private void retryPendingCleanCloses(long nowBoot) {
		if (pendingCleanCloses.isEmpty() || nowBoot < nextCleanCloseRetryBootNanos
				|| !retryingCleanCloses.compareAndSet(false, true)) {
			return;
		}
		nextCleanCloseRetryBootNanos = nowBoot + TimeUnit.SECONDS.toNanos(5);
		var toClose = new ArrayList<>(pendingCleanCloses);
		try {
			Task.executeInDbIoPool(() -> {
				try {
					if (closed.get() || deposed.get() || toClose.isEmpty())
						return;
					try {
						if (toClose.size() == 1) {
							long ep = toClose.get(0);
							if (raftMode)
								controlPlane.markLeaseClosedCleanly(deploymentId, ep);
							else
								controlPlane.markLeaseClosedCleanly(deploymentId, shardIndex, gcmTerm, ep);
						} else if (raftMode) {
							controlPlane.markLeasesClosedCleanly(deploymentId, toClose);
						} else {
							controlPlane.markLeasesClosedCleanly(deploymentId, shardIndex, gcmTerm, toClose);
						}
						for (long ep : toClose) {
							pendingCleanCloses.remove(ep);
							completeReclaim(ep);
						}
					} catch (TermPreemptedException preempted) {
						if (!closed.get())
							markDeposed(preempted.getMessage());
					} catch (Throwable ex) {
						logger.warn("retry markLeasesClosedCleanly still failing: count={}", toClose.size(), ex);
					}
				} finally {
					retryingCleanCloses.set(false);
				}
			});
		} catch (Throwable submitEx) {
			retryingCleanCloses.set(false);
			logger.warn("submit retryPendingCleanCloses failed", submitEx);
		}
	}

	/**
	 * 已处于 {@code dbIoPool} 的拒绝路径（如并发 Login 冲突/socket 关闭）在释放内存锁后同步注销多余 epoch，
	 * 避免异步未落盘前 GCM 崩溃导致新主误按更高未绑定 epoch 覆盖健康旧会话；瞬态 DB 失败挂入周期重试队列。
	 */
	public void markClosedCleanlySync(long permissionEpoch) {
		if (permissionEpoch <= 0 || closed.get() || deposed.get())
			return;
		try {
			if (raftMode)
				controlPlane.markLeaseClosedCleanly(deploymentId, permissionEpoch);
			else
				controlPlane.markLeaseClosedCleanly(deploymentId, shardIndex, gcmTerm, permissionEpoch);
			pendingCleanCloses.remove(permissionEpoch);
			completeReclaim(permissionEpoch);
		} catch (TermPreemptedException preempted) {
			if (!closed.get())
				markDeposed(preempted.getMessage());
		} catch (Throwable ex) {
			if (!closed.get() && !deposed.get())
				pendingCleanCloses.add(permissionEpoch);
			logger.error("markClosedCleanlySync failed, queued for retry: epoch={}", permissionEpoch, ex);
		}
	}

	/**
	 * 正常停机 {@code NormalClose} 干净释放后从控制面注销活跃租约（不写 REVOKED 墓碑，零停机开销）。
	 * 仅在控制面注销成功后才从 {@code pendingReclaimByEpoch} 移除；提交或落库失败时挂入重试队列。
	 */
	public void markClosedCleanlyAsync(long permissionEpoch) {
		if (permissionEpoch <= 0 || closed.get() || deposed.get())
			return;
		try {
			Task.executeInDbIoPool(() -> markClosedCleanlySync(permissionEpoch));
		} catch (Throwable submitEx) {
			if (!closed.get() && !deposed.get())
				pendingCleanCloses.add(permissionEpoch);
			logger.error("submit markLeaseClosedCleanly failed, queued for retry: epoch={}", permissionEpoch, submitEx);
		}
	}

	/**
	 * 范式 D 核心 D-Direct 吊销路径（卸载到阻塞 I/O 池，绝不阻塞 IO 线程）：
	 * <ol>
	 *     <li>先在控制面持久化 {@code REVOKED}（非 Raft 校验 {@code gcmTerm}），再逐库向 {@code _ZezeLeaseFence_} 写入全槽位墓碑；</li>
	 *     <li>落库成功后才核销 {@code pendingReclaimByEpoch} 并执行 {@code onSafeToRelease}（有死亡证明或已过回收线 0s 释放，否则等待至 {@code safeReleaseBootNanos}）；</li>
	 *     <li>若遇短暂 DB 故障全部重试耗尽，挂入 {@code failedRevokes} 由守护线程周期续重试（fail-closed 且可自愈）。</li>
	 * </ol>
	 */
	public void revokeAndScheduleRelease(long permissionEpoch,
										 boolean hasDeathProof,
										 long safeReleaseBootNanos,
										 Runnable onSafeToRelease) {
		markLocalRevoked(permissionEpoch);
		if (closed.get() || deposed.get())
			return;
		// 若该 epoch 仍在 RECLAIM 待等表中，立即置为 AWAITING_RELEASE，既防止 tickReclaimTimeout 并发重复吊销，
		// 又阻止在 safeReleaseBootNanos 读租约隔离期届满前提前退出 RECLAIM。
		pendingReclaimByEpoch.computeIfPresent(permissionEpoch, (ep, entry) -> {
			if (entry.state == ReclaimEntryState.PENDING || entry.state == ReclaimEntryState.REVOKE_FAILED)
				entry.state = ReclaimEntryState.AWAITING_RELEASE;
			return entry;
		});
		boolean keepQuarantine = !raftMode && !hasDeathProof && safeReleaseBootNanos > BootClock.bootTimeNanos();
		var pendingTask = new PendingRevokeTask(
				permissionEpoch, hasDeathProof, safeReleaseBootNanos, keepQuarantine, onSafeToRelease);
		try {
			Task.executeInDbIoPool(() -> {
				if (closed.get() || deposed.get())
					return;
				try {
					revokeWithRetry(permissionEpoch, keepQuarantine);
				} catch (CoordinatorClosedException ignored) {
					return;
				} catch (TermPreemptedException preempted) {
					if (!closed.get())
						markDeposed(preempted.getMessage());
					return;
				} catch (Throwable ex) {
					// 吊销未落库成功绝不放权（fail-closed）！挂入后台队列等待 DB 恢复后自动续重试。
					if (!closed.get() && !deposed.get())
						failedRevokes.put(permissionEpoch, pendingTask);
					logger.fatal("D-Direct revokeFenceEpoch FAILED for epoch={}, keep keys frozen and queued for retry",
							permissionEpoch, ex);
					return;
				}
				if (closed.get() || deposed.get())
					return;
				scheduleReleaseCallback(permissionEpoch, hasDeathProof, safeReleaseBootNanos,
						keepQuarantine, onSafeToRelease);
			});
		} catch (Throwable submitEx) {
			if (!closed.get() && !deposed.get())
				failedRevokes.put(permissionEpoch, pendingTask);
			logger.fatal("submit revokeAndScheduleRelease FAILED for epoch={}, queued for retry",
					permissionEpoch, submitEx);
		}
	}

	private void runReleaseFinish(long permissionEpoch, boolean keepQuarantine, Runnable onSafeToRelease) {
		if (closed.get() || deposed.get())
			return;
		try {
			onSafeToRelease.run();
		} finally {
			completeReclaim(permissionEpoch);
			if (keepQuarantine)
				clearQuarantineEpochAsync(permissionEpoch);
		}
	}

	private boolean scheduleReleaseCallback(long permissionEpoch, boolean hasDeathProof,
											long safeReleaseBootNanos, boolean keepQuarantine,
											Runnable onSafeToRelease) {
		if (closed.get() || deposed.get())
			return true;
		Runnable finishAction = () -> runReleaseFinish(permissionEpoch, keepQuarantine, onSafeToRelease);
		long diffNanos = safeReleaseBootNanos - BootClock.bootTimeNanos();
		long remainingMs = hasDeathProof || diffNanos <= 0L ? 0L : (diffNanos + 999_999L) / 1_000_000L;
		if (remainingMs <= 0L) {
			finishAction.run();
			return true;
		}
		try {
			TaskSpec.ofAction(finishAction::run).name("GcmLeaseReleaseDelay-" + permissionEpoch).scheduleNow(remainingMs);
			return true;
		} catch (Throwable ex) {
			// 调度失败挂入 pendingDelayedReleases 由 tickReclaimTimeout 兜底执行，严禁永久卡死 RECLAIM 或丢锁释放
			if (!closed.get() && !deposed.get()) {
				pendingDelayedReleases.put(permissionEpoch, new PendingRevokeTask(
						permissionEpoch, hasDeathProof, safeReleaseBootNanos, keepQuarantine, onSafeToRelease));
			}
			logger.error("scheduleReleaseCallback failed for epoch={}, queued for daemon fallback",
					permissionEpoch, ex);
			return false;
		}
	}

	private void clearQuarantineEpochAsync(long permissionEpoch) {
		if (raftMode || permissionEpoch <= 0 || closed.get() || deposed.get())
			return;
		try {
			Task.executeInDbIoPool(() -> {
				if (closed.get() || deposed.get())
					return;
				try {
					controlPlane.clearQuarantineEpochs(deploymentId, shardIndex, gcmTerm, List.of(permissionEpoch));
				} catch (TermPreemptedException preempted) {
					if (!closed.get())
						markDeposed(preempted.getMessage());
				} catch (Throwable ex) {
					if (!closed.get() && !deposed.get())
						pendingQuarantineClears.add(permissionEpoch);
					logger.warn("clearQuarantineEpochAsync failed, queued for retry: shard={} epoch={}",
							shardIndex, permissionEpoch, ex);
				}
			});
		} catch (Throwable ex) {
			if (!closed.get() && !deposed.get())
				pendingQuarantineClears.add(permissionEpoch);
			logger.warn("submit clearQuarantineEpochAsync failed, queued for retry: shard={} epoch={}",
					shardIndex, permissionEpoch, ex);
		}
	}

	private void revokeOnce(long permissionEpoch, boolean keepQuarantine) {
		if (closed.get())
			throw new CoordinatorClosedException("GCM closed during revoke: epoch=" + permissionEpoch);
		if (deposed.get())
			throw new TermPreemptedException("GCM deposed during revoke: epoch=" + permissionEpoch);
		if (raftMode)
			controlPlane.markLeaseRevokedAndFence(deploymentId, permissionEpoch, fenceSlotCount);
		else
			controlPlane.markLeaseRevokedAndFence(deploymentId, shardIndex, gcmTerm,
					permissionEpoch, fenceSlotCount, keepQuarantine);
	}

	private void revokeWithRetry(long permissionEpoch) {
		revokeWithRetry(permissionEpoch, false);
	}

	private void revokeWithRetry(long permissionEpoch, boolean keepQuarantine) {
		Throwable last = null;
		for (int attempt = 1; attempt <= MAX_REVOKE_RETRIES; attempt++) {
			try {
				revokeOnce(permissionEpoch, keepQuarantine);
				return;
			} catch (CoordinatorClosedException | TermPreemptedException stop) {
				throw stop;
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
		failedRevokes.clear();
		pendingDelayedReleases.clear();
		pendingQuarantineClears.clear();
		pendingCleanCloses.clear();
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
