package Zeze.Services;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantLock;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.function.BiPredicate;
import java.util.function.LongConsumer;
import java.util.function.Supplier;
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
	private volatile long nextReclaimExpireRetryBootNanos;
	private volatile @Nullable BiPredicate<Integer, Long> onReclaimRevoked;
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
	// 读写锁排空在途控制面 DB 操作：业务/后台 DB 操作持读锁，close() 置 closed=true 后持写锁再关闭 ownedDatabases/ownedProviders
	private final ReentrantReadWriteLock dbOpLock = new ReentrantReadWriteLock();
	// Raft 模式单点不可变任期绑定（单 volatile 发布，杜绝 raftBoundTerm 与 raftControlTerm 撕裂读）
	private record RaftTermBinding(long raftTerm, long controlTerm) {
	}

	private final ReentrantLock raftTermLock = new ReentrantLock();
	private volatile long raftLatestTerm;
	private volatile long raftSteppedDownTerm;
	private volatile @Nullable RaftTermBinding raftBinding;
	// 在途异步吊销引用计数登记（移出 sessions 前登记、落库成功或转入 failedRevokes 后释放），防止 60s 孤儿对账误走 cleanClose 绕过写库墓碑
	private final ConcurrentHashMap<Long, Integer> inFlightRevokeEpochs = new ConcurrentHashMap<>();
	private volatile @Nullable Supplier<@Nullable Set<Long>> liveActiveEpochsSupplier;
	private final AtomicBoolean checkingLeaderTerm = new AtomicBoolean();
	private final AtomicBoolean retryingFailedRevokes = new AtomicBoolean();
	private final AtomicBoolean retryingQuarantineClears = new AtomicBoolean();
	private final AtomicBoolean retryingCleanCloses = new AtomicBoolean();
	private final AtomicBoolean trimmingLocalRevoked = new AtomicBoolean();

	private static void validateShardMeta(int shardIndex, int shardCount) {
		if (shardCount < 1)
			throw new IllegalArgumentException("GCM shardCount (" + shardCount + ") must be >= 1");
		if (shardIndex < 0 || shardIndex >= shardCount)
			throw new IllegalArgumentException(
					"GCM shardIndex (" + shardIndex + ") must be in [0, " + shardCount + ")");
	}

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
		validateShardMeta(shardIndex, shardCount);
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
		if (shardCount < 0)
			throw new IllegalArgumentException("GCM shardCount (" + shardCount + ") must be >= 0");
		int effShardCount = shardCount == 0 ? 1 : shardCount;
		validateShardMeta(shardIndex, effShardCount);

		var owned = new ArrayList<Database>();
		var ownedProviders = new ArrayList<DatabaseProvider>();
		LeaseControlPlane cp = LeaseControlPlaneFactory.openControlPlane(
				config, injectedControlPlane, injectedDatabases, deploymentId, owned, ownedProviders);

		var topoHash = sha256Hex(topologySpec.isEmpty() ? ("shardCount=" + effShardCount) : topologySpec);
		GcmLeaseCoordinator coord;
		try {
			coord = new GcmLeaseCoordinator(
					deploymentId.isEmpty() ? "default" : deploymentId,
					shardIndex,
					effShardCount,
					topoHash,
					effLeaseMs,
					effReclaimMs,
					fenceSlotCount > 0 ? fenceSlotCount : LeaseFence.DEFAULT_SLOT_COUNT,
					false,
					cp,
					owned,
					ownedProviders);
		} catch (Throwable ex) {
			LeaseControlPlaneFactory.closeQuietly(owned);
			LeaseControlPlaneFactory.stopProvidersQuietly(ownedProviders);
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
		if (shardCount < 0)
			throw new IllegalArgumentException("GCM shardCount (" + shardCount + ") must be >= 0");
		int effShardCount = shardCount == 0 ? 1 : shardCount;
		validateShardMeta(shardIndex, effShardCount);

		var owned = new ArrayList<Database>();
		var ownedProviders = new ArrayList<DatabaseProvider>();
		LeaseControlPlane cp = LeaseControlPlaneFactory.openControlPlane(
				config, injectedControlPlane, injectedDatabases, deploymentId, owned, ownedProviders);

		try {
			return new GcmLeaseCoordinator(
					deploymentId.isEmpty() ? "default" : deploymentId,
					shardIndex,
					effShardCount,
					"",
					effLeaseMs,
					effReclaimMs,
					fenceSlotCount > 0 ? fenceSlotCount : LeaseFence.DEFAULT_SLOT_COUNT,
					true,
					cp,
					owned,
					ownedProviders);
		} catch (Throwable ex) {
			LeaseControlPlaneFactory.closeQuietly(owned);
			LeaseControlPlaneFactory.stopProvidersQuietly(ownedProviders);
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

	/** 委托给 {@link LeaseControlPlaneFactory#pickPrimaryDatabase}（保留此入口兼容测试反射）。 */
	private static @Nullable Database pickPrimaryDatabase(Collection<Database> dbs, @Nullable String preferredName) {
		return LeaseControlPlaneFactory.pickPrimaryDatabase(dbs, preferredName);
	}

	private long leaderCheckIntervalNanos() {
		return Math.min(TimeUnit.SECONDS.toNanos(1),
				Math.max(TimeUnit.MILLISECONDS.toNanos(10), leaderLeaseWindowNanos / 3));
	}

	/** 供非 Raft GCM 服务端导出已归一化的守护巡检周期（ms），严格不大于 leaderCheckIntervalNanos，避免低裕度或默认 0 配置饿死主权威。 */
	public long recommendedDaemonPeriodMs() {
		long checkMs = TimeUnit.NANOSECONDS.toMillis(leaderCheckIntervalNanos());
		return Math.min(500L, Math.max(5L, checkMs));
	}

	/** 注册活跃会话代次快照提供者（在途登录为空时返回非 null 集合），供 60s 周期对账清理控制面孤儿活跃代次。 */
	public void setLiveActiveEpochsSupplier(@Nullable Supplier<@Nullable Set<Long>> supplier) {
		this.liveActiveEpochsSupplier = supplier;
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

	/** 注册 RECLAIM 超时/退出吊销回调：freezeBeforeFence(serverId, epoch) 在写库前持 slotLock 冻结会话（失权返回 false），releaseAfterFence 在墓碑落盘后释放残留键。 */
	public void setOnReclaimRevoked(@Nullable BiPredicate<Integer, Long> freezeBeforeFence,
									@Nullable LongConsumer releaseAfterFence) {
		this.onReclaimRevoked = freezeBeforeFence;
		this.onReclaimFenceCommitted = releaseAfterFence;
	}

	/** 兼容旧单参数 LongConsumer 重载。 */
	public void setOnReclaimRevoked(@Nullable LongConsumer freezeBeforeFence,
									@Nullable LongConsumer releaseAfterFence) {
		this.onReclaimRevoked = freezeBeforeFence != null ? (serverId, ep) -> {
			freezeBeforeFence.accept(ep);
			return true;
		} : null;
		this.onReclaimFenceCommitted = releaseAfterFence;
	}

	/** 兼容单回调重载：仅冻结不额外触发释放。 */
	public void setOnReclaimRevoked(@Nullable LongConsumer callback) {
		this.onReclaimRevoked = callback != null ? (serverId, ep) -> {
			callback.accept(ep);
			return true;
		} : null;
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
		if (closed.get())
			return false;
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
			inFlightRevokeEpochs.clear();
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
							|| inFlightRevokeEpochs.containsKey(ep)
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
		if (permissionEpoch <= localRevokedWatermark)
			return true;
		if (localRevokedEpochs.containsKey(permissionEpoch))
			return true;
		// 写方按“先升水位、再删旧缓存”顺序发布；containsKey 未命中后复读水位消除并发水位推进的假阴性
		return permissionEpoch <= localRevokedWatermark;
	}

	/** 登记正在移出 sessions 准备执行 D-Direct 吊销的代次（支持重入引用计数），防止周期孤儿对账在写库落盘前将其干净擦除。 */
	public void markRevokeInFlight(long permissionEpoch) {
		if (permissionEpoch > 0)
			inFlightRevokeEpochs.merge(permissionEpoch, 1, Integer::sum);
	}

	public void clearRevokeInFlight(long permissionEpoch) {
		if (permissionEpoch > 0)
			inFlightRevokeEpochs.computeIfPresent(permissionEpoch, (k, v) -> v <= 1 ? null : v - 1);
	}

	public boolean isEpochRevoked(long permissionEpoch) {
		if (isEpochRevokedLocal(permissionEpoch))
			return true;
		var rl = dbOpLock.readLock();
		rl.lock();
		try {
			if (closed.get())
				throw new CoordinatorClosedException("GCM lease coordinator closed during isEpochRevoked");
			if (controlPlane.isEpochRevoked(deploymentId, permissionEpoch)) {
				markLocalRevoked(permissionEpoch);
				return true;
			}
			return false;
		} finally {
			rl.unlock();
		}
	}

	/** 分配全局单调新 epoch 并向控制面登记活跃租约（同步证明当前 gcmTerm 仍权威，顺带推进任期租约并持久化槽位上限）。 */
	public long allocateEpochAndRegister(int serverId, long instanceId) {
		var rl = dbOpLock.readLock();
		rl.lock();
		try {
			if (closed.get())
				throw new CoordinatorClosedException("GCM lease coordinator closed during allocateEpochAndRegister");
			long sendBoot = BootClock.bootTimeNanos();
			try {
				long epoch = controlPlane.allocateEpochAndRegisterLease(
						deploymentId, shardIndex, gcmTerm, serverId, instanceId, fenceSlotCount);
				advanceLeaderLeaseDeadline(sendBoot + leaderLeaseWindowNanos);
				return epoch;
			} catch (TermPreemptedException preempted) {
				if (!closed.get())
					markDeposed(preempted.getMessage());
				throw preempted;
			}
		} finally {
			rl.unlock();
		}
	}

	/** Raft Leader 选主就绪回调：记录最新 Raft 任期并异步向控制面抢占任期围栏与排空待补写墓碑（绝不阻塞 raft.lock()）。 */
	public void onRaftLeaderReady(long raftTerm) {
		if (!raftMode || raftTerm <= 0 || closed.get())
			return;
		if (raftTerm > raftLatestTerm)
			raftLatestTerm = raftTerm;
		try {
			Task.executeInDbIoPool(() -> {
				var rl = dbOpLock.readLock();
				rl.lock();
				try {
					if (closed.get() || raftTerm < raftLatestTerm || raftTerm <= raftSteppedDownTerm)
						return;
					ensureRaftControlTerm(raftTerm);
				} catch (CoordinatorClosedException | TermPreemptedException ignored) {
					// 正常关闭或已切主
				} catch (Throwable ex) {
					logger.warn("onRaftLeaderReady electRaftLeader failed for deployment={} shard={} raftTerm={}",
							deploymentId, shardIndex, raftTerm, ex);
				} finally {
					rl.unlock();
				}
			});
		} catch (Throwable ex) {
			logger.warn("submit onRaftLeaderReady failed for deployment={}", deploymentId, ex);
		}
	}

	/** Raft Leader 退位通知：立即失效该任期及更早任期的外部控制面写权限与缓存绑定，阻断滞留旧任务写库。 */
	public void onRaftStepDown(long prevRaftTerm) {
		if (!raftMode)
			return;
		if (prevRaftTerm > raftSteppedDownTerm)
			raftSteppedDownTerm = prevRaftTerm;
		var binding = raftBinding;
		if (binding != null && binding.raftTerm() <= prevRaftTerm)
			raftBinding = null;
	}

	private long resolveActiveRaftControlTermForCompat(String op) {
		boolean lifecycleBound = raftLatestTerm > 0L || raftSteppedDownTerm > 0L;
		var binding = raftBinding;
		if (binding != null && binding.controlTerm() > 0L) {
			if (binding.raftTerm() <= raftSteppedDownTerm || binding.raftTerm() < raftLatestTerm) {
				throw new TermPreemptedException("Raft leader term stale on " + op
						+ ": bound=" + binding.raftTerm() + ", latest=" + raftLatestTerm
						+ ", steppedDown=" + raftSteppedDownTerm);
			}
			return binding.controlTerm();
		}
		if (lifecycleBound) {
			throw new TermPreemptedException("Raft control-plane term not bound or stepped down on " + op
					+ ": latest=" + raftLatestTerm + ", steppedDown=" + raftSteppedDownTerm);
		}
		return 0L; // 仅未绑定 Raft 生命周期的独立单元测试回退无任期模式
	}

	private long ensureRaftControlTerm(long expectedRaftTerm) {
		if (closed.get())
			throw new CoordinatorClosedException("GCM lease coordinator closed");
		if (expectedRaftTerm <= 0 || expectedRaftTerm <= raftSteppedDownTerm || expectedRaftTerm < raftLatestTerm) {
			throw new TermPreemptedException("Raft leader term stale before control-plane op: expected="
					+ expectedRaftTerm + ", latest=" + raftLatestTerm + ", steppedDown=" + raftSteppedDownTerm);
		}
		var binding = raftBinding;
		if (binding != null && binding.raftTerm() == expectedRaftTerm && binding.controlTerm() > 0L)
			return binding.controlTerm();
		raftTermLock.lock();
		try {
			if (closed.get())
				throw new CoordinatorClosedException("GCM lease coordinator closed");
			if (expectedRaftTerm <= raftSteppedDownTerm || expectedRaftTerm < raftLatestTerm) {
				throw new TermPreemptedException("Raft leader term stale before control-plane op: expected="
						+ expectedRaftTerm + ", latest=" + raftLatestTerm + ", steppedDown=" + raftSteppedDownTerm);
			}
			binding = raftBinding;
			if (binding != null && binding.raftTerm() == expectedRaftTerm && binding.controlTerm() > 0L)
				return binding.controlTerm();
			var snap = controlPlane.electRaftLeader(deploymentId, shardIndex, expectedRaftTerm, fenceSlotCount);
			// electRaftLeader DB I/O 期间可能已退位或进入更高任期：严禁发布陈旧绑定！
			if (expectedRaftTerm <= raftSteppedDownTerm || expectedRaftTerm < raftLatestTerm) {
				throw new TermPreemptedException("Raft leader term stepped down during electRaftLeader: expected="
						+ expectedRaftTerm + ", latest=" + raftLatestTerm + ", steppedDown=" + raftSteppedDownTerm);
			}
			raftBinding = new RaftTermBinding(expectedRaftTerm, snap.gcmTerm());
			if (snap.revokedWatermark() > localRevokedWatermark) {
				long wm = snap.revokedWatermark();
				localRevokedWatermark = wm;
				localRevokedEpochs.keySet().removeIf(ep -> ep <= wm);
			}
			return snap.gcmTerm();
		} finally {
			raftTermLock.unlock();
		}
	}

	/** Raft GCM 带控制面任期围栏的全局单调发号（阻断失权旧 Raft 主与 Non-Raft 混部写库）。 */
	public long allocateEpochForRaft(long raftTerm, int serverId, long instanceId) {
		var rl = dbOpLock.readLock();
		rl.lock();
		try {
			long ct = ensureRaftControlTerm(raftTerm);
			return controlPlane.allocateEpochAndRegisterLease(
					deploymentId, shardIndex, ct, serverId, instanceId, fenceSlotCount);
		} finally {
			rl.unlock();
		}
	}

	/** Raft GCM 兼容入口（已绑定 Raft 生命周期时强制校验活跃绑定，严禁静默回退无任期写；仅独立单测允许无任期模式）。 */
	public long allocateEpochForRaft(int serverId, long instanceId) {
		var rl = dbOpLock.readLock();
		rl.lock();
		try {
			if (closed.get())
				throw new CoordinatorClosedException("GCM lease coordinator closed");
			long ct = resolveActiveRaftControlTermForCompat("allocateEpochForRaft");
			if (ct > 0) {
				return controlPlane.allocateEpochAndRegisterLease(
						deploymentId, shardIndex, ct, serverId, instanceId, fenceSlotCount);
			}
			return controlPlane.allocateEpochWithoutTermCheck(
					deploymentId, shardIndex, serverId, instanceId, fenceSlotCount);
		} finally {
			rl.unlock();
		}
	}

	/** Raft 路径带控制面任期围栏的同步 D-Direct 吊销：失权旧 Raft 主在写墓碑前即遭 TermPreemptedException 拦截，绝不误杀新主健康 GS！ */
	public void revokeSyncForRaft(long raftTerm, long permissionEpoch) {
		if (permissionEpoch <= 0)
			return;
		markRevokeInFlight(permissionEpoch);
		var rl = dbOpLock.readLock();
		rl.lock();
		try {
			long ct = ensureRaftControlTerm(raftTerm);
			revokeWithRetryForRaftTerm(raftTerm, ct, permissionEpoch);
			markLocalRevoked(permissionEpoch);
			pendingReclaimByEpoch.remove(permissionEpoch);
		} finally {
			rl.unlock();
			clearRevokeInFlight(permissionEpoch);
		}
	}

	/** 同步执行 D-Direct 吊销落库（带重试，失败抛异常 fail-closed）；仅落库成功后登记本地已吊销标记。 */
	public void revokeSync(long permissionEpoch) {
		if (permissionEpoch <= 0)
			return;
		markRevokeInFlight(permissionEpoch);
		var rl = dbOpLock.readLock();
		rl.lock();
		try {
			revokeWithRetry(permissionEpoch);
			markLocalRevoked(permissionEpoch);
			pendingReclaimByEpoch.remove(permissionEpoch);
		} finally {
			rl.unlock();
			clearRevokeInFlight(permissionEpoch);
		}
	}

	/** Raft 路径带控制面任期围栏的同步干净注销（失败挂入重试队列）。 */
	public void markClosedCleanlySyncForRaft(long raftTerm, long permissionEpoch) {
		if (permissionEpoch <= 0 || closed.get())
			return;
		var rl = dbOpLock.readLock();
		rl.lock();
		try {
			if (closed.get())
				return;
			long ct = ensureRaftControlTerm(raftTerm);
			controlPlane.markLeaseClosedCleanly(deploymentId, shardIndex, ct, permissionEpoch);
			pendingCleanCloses.remove(permissionEpoch);
			completeReclaim(permissionEpoch);
		} catch (CoordinatorClosedException | TermPreemptedException ignored) {
			// 已关停或切主：新主周期对账会清理任何未落盘的孤儿代次
		} catch (Throwable ex) {
			if (!closed.get())
				pendingCleanCloses.add(permissionEpoch);
			logger.error("markClosedCleanlySyncForRaft failed, queued for retry: epoch={}", permissionEpoch, ex);
		} finally {
			rl.unlock();
		}
	}

	/** Raft Leader 选主就绪后异步排空控制面残留的未完成待补写墓碑（绝不阻塞 raft.lock()）。 */
	public void drainPendingRevokesAsync() {
		if (closed.get())
			return;
		try {
			Task.executeInDbIoPool(() -> {
				var rl = dbOpLock.readLock();
				rl.lock();
				try {
					if (closed.get())
						return;
					controlPlane.drainPendingRevokes(deploymentId, fenceSlotCount);
				} catch (Throwable ex) {
					logger.warn("drainPendingRevokesAsync failed for deployment={}", deploymentId, ex);
				} finally {
					rl.unlock();
				}
			});
		} catch (Throwable ex) {
			logger.warn("submit drainPendingRevokesAsync failed for deployment={}", deploymentId, ex);
		}
	}

	/** Raft Leader 守护周期调用（带任期围栏与孤儿活跃代次对账）：低频执行历史已吊销墓碑 GC 并补清挂起的干净注销。 */
	public void tickFenceGcForRaft(long raftTerm) {
		if (closed.get())
			return;
		long nowBoot = BootClock.bootTimeNanos();
		retryPendingCleanClosesForRaft(nowBoot, raftTerm);
		tickFenceGc(nowBoot, raftTerm);
	}

	/** Raft Leader 守护周期兼容入口（未传 raftTerm 时沿用当前绑定任期或无任期模式）。 */
	public void tickFenceGcForRaft() {
		var binding = raftBinding;
		tickFenceGcForRaft(binding != null ? binding.raftTerm() : 0L);
	}

	public enum PendingReclaimStatus {
		MATCHED,
		IN_FLIGHT_RETRY,
		NOT_FOUND
	}

	public record PendingReclaimLookup(PendingReclaimStatus status, @Nullable ActiveLeaseRecord record) {
		static final PendingReclaimLookup RETRY = new PendingReclaimLookup(PendingReclaimStatus.IN_FLIGHT_RETRY, null);
		static final PendingReclaimLookup NOT_FOUND = new PendingReclaimLookup(PendingReclaimStatus.NOT_FOUND, null);
	}

	/**
	 * 供 {@code processReLogin} 在单次原子读内判定待重建条目状态，消除 {@code matchPendingReclaim} 与
	 * {@code isReclaimRevoking} 两步分离读之间的 TOCTOU（防 REVOKING->PENDING 回退瞬间误判 EpochMismatch）。
	 */
	public PendingReclaimLookup lookupPendingReclaim(int serverId, long instanceId, long permissionEpoch) {
		if (permissionEpoch <= 0 || isEpochRevokedLocal(permissionEpoch))
			return PendingReclaimLookup.NOT_FOUND;
		var result = new PendingReclaimLookup[]{PendingReclaimLookup.NOT_FOUND};
		pendingReclaimByEpoch.computeIfPresent(permissionEpoch, (ep, entry) -> {
			var rec = entry.record;
			if (rec.serverId() != serverId)
				return entry;
			if (rec.instanceId() != 0 && rec.instanceId() != instanceId)
				return entry;
			if (entry.state == ReclaimEntryState.PENDING)
				result[0] = new PendingReclaimLookup(PendingReclaimStatus.MATCHED, rec);
			else if (entry.state == ReclaimEntryState.REVOKING && !isEpochRevokedLocal(ep))
				result[0] = PendingReclaimLookup.RETRY;
			return entry;
		});
		return result[0];
	}

	/** 检查一个旧会话是否在当前 RECLAIM 门禁的待重建活跃列表中（且处于 PENDING 状态未被吊销）。 */
	public @Nullable ActiveLeaseRecord matchPendingReclaim(int serverId, long instanceId, long permissionEpoch) {
		var lookup = lookupPendingReclaim(serverId, instanceId, permissionEpoch);
		return lookup.status() == PendingReclaimStatus.MATCHED ? lookup.record() : null;
	}

	/**
	 * 供 {@code GcmSessionManager.freezeAndRevoke} 在持 {@code serverSlotLock} 内与在途 {@code REVOKING} 协调：
	 * 若条目已处于 {@code REVOKING} 则返回 {@code false}（调用方应把冻结会话交接给 {@code frozenReclaimSessions}
	 * 由 {@code executeClaimedReclaimRevoke} 统一落库与释锁）；否则原子将 {@code PENDING/REVOKE_FAILED}
	 * 推进至 {@code AWAITING_RELEASE} 并返回 {@code true}，防止后台超时任务并发重复吊销并提前退出 RECLAIM。
	 */
	public boolean tryMarkReclaimAwaitingRelease(long permissionEpoch) {
		if (permissionEpoch <= 0)
			return true;
		var owned = new boolean[]{true};
		pendingReclaimByEpoch.computeIfPresent(permissionEpoch, (ep, entry) -> {
			if (entry.state == ReclaimEntryState.REVOKING)
				owned[0] = false;
			else if (entry.state == ReclaimEntryState.PENDING || entry.state == ReclaimEntryState.REVOKE_FAILED)
				entry.state = ReclaimEntryState.AWAITING_RELEASE;
			return entry;
		});
		return owned[0];
	}

	public enum ReclaimCompleteOutcome {
		COMPLETED,
		IN_FLIGHT_RETRY,
		REJECTED
	}

	/**
	 * 供 {@code processReclaim} 在持 {@code sender.lock()} 内原子抢占完成 RECLAIM：
	 * <ul>
	 *     <li>{@link ReclaimCompleteOutcome#COMPLETED}：当前主权威有效且条目处于 {@code PENDING}，已原子摘除完成；</li>
	 *     <li>{@link ReclaimCompleteOutcome#IN_FLIGHT_RETRY}：主权威短暂失效或条目处于尚未标本地吊销的 {@code REVOKING} 回退窗口，
	 *     调用方必须返可重试码而绝不可误杀或主动冻结健康 GS；</li>
	 *     <li>{@link ReclaimCompleteOutcome#REJECTED}：已关闭、已吊销或条目已核销/失败。</li>
	 * </ul>
	 */
	public ReclaimCompleteOutcome tryCompleteReclaimOutcome(long permissionEpoch) {
		if (permissionEpoch <= 0 || closed.get() || isEpochRevokedLocal(permissionEpoch))
			return ReclaimCompleteOutcome.REJECTED;
		if (!isLeaderAuthorityValid())
			return ReclaimCompleteOutcome.IN_FLIGHT_RETRY;
		var outcome = new ReclaimCompleteOutcome[]{ReclaimCompleteOutcome.REJECTED};
		pendingReclaimByEpoch.computeIfPresent(permissionEpoch, (ep, entry) -> {
			if (entry.state == ReclaimEntryState.PENDING) {
				outcome[0] = ReclaimCompleteOutcome.COMPLETED;
				return null; // 原子摘除，阻止并发超时/死亡证明再次发起吊销
			}
			if (entry.state == ReclaimEntryState.REVOKING && !isEpochRevokedLocal(ep))
				outcome[0] = ReclaimCompleteOutcome.IN_FLIGHT_RETRY;
			return entry;
		});
		if (outcome[0] == ReclaimCompleteOutcome.COMPLETED)
			tryExitReclaimIfDrained();
		return outcome[0];
	}

	/** 兼容简化判断：仅当 {@link #tryCompleteReclaimOutcome(long)} 返回 {@link ReclaimCompleteOutcome#COMPLETED} 时为真。 */
	public boolean tryCompleteReclaim(long permissionEpoch) {
		return tryCompleteReclaimOutcome(permissionEpoch) == ReclaimCompleteOutcome.COMPLETED;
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

	private record ClaimedReclaim(ActiveLeaseRecord record, ReclaimEntryState previousState) {
	}

	/** 原子抢占 PENDING/REVOKE_FAILED 条目进入 REVOKING；已有其他线程在途吊销或已被 RECLAIMED 时返回 null。 */
	private @Nullable ClaimedReclaim claimReclaimEntryForRevoke(long permissionEpoch) {
		var claimed = new ClaimedReclaim[1];
		pendingReclaimByEpoch.computeIfPresent(permissionEpoch, (ep, entry) -> {
			if (entry.state == ReclaimEntryState.PENDING || entry.state == ReclaimEntryState.REVOKE_FAILED) {
				var prev = entry.state;
				entry.state = ReclaimEntryState.REVOKING;
				claimed[0] = new ClaimedReclaim(entry.record, prev);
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

	private boolean executeClaimedReclaimRevoke(ClaimedReclaim claimed) {
		var rec = claimed.record();
		long ep = rec.permissionEpoch();
		markRevokeInFlight(ep);
		try {
			if (closed.get() || deposed.get())
				return false;
			// 抗 GC 停顿/DB 分区：在冻结会话与污染 localRevokedEpochs 前确认领导权仍有效，防失权旧主误杀健康 GS
			if (!isLeaderAuthorityValid()) {
				var fallbackState = isEpochRevokedLocal(ep)
						? ReclaimEntryState.REVOKE_FAILED : claimed.previousState();
				pendingReclaimByEpoch.computeIfPresent(ep, (k, entry) -> {
					if (entry.state == ReclaimEntryState.REVOKING)
						entry.state = fallbackState;
					return entry;
				});
				return false;
			}
			// 先回调 onReclaimRevoked（在 slotLock 下冻结、移入 frozenReclaimSessions 并同步 markLocalRevoked），
			// 杜绝提前暴露 localRevoked 触发并发 processReclaim 抢先摘除 sessions 并走多余 +35s 延迟释放。
			boolean froze = true;
			var cb = onReclaimRevoked;
			if (cb != null)
				froze = cb.test(rec.serverId(), ep);
			if (!froze || !isLeaderAuthorityValid()) {
				// 必须将状态从 REVOKING 回退（若已局部吊销冻结则转 REVOKE_FAILED，否则恢复原态），杜绝短暂失权恢复后永久卡死 RECLAIM！
				var fallbackState = isEpochRevokedLocal(ep)
						? ReclaimEntryState.REVOKE_FAILED : claimed.previousState();
				pendingReclaimByEpoch.computeIfPresent(ep, (k, entry) -> {
					if (entry.state == ReclaimEntryState.REVOKING)
						entry.state = fallbackState;
					return entry;
				});
				return false;
			}
			markLocalRevoked(ep);
			revokeWithRetry(ep);
			var afterCb = onReclaimFenceCommitted;
			if (afterCb != null)
				afterCb.accept(ep);
			completeReclaim(ep);
			return true;
		} catch (CoordinatorClosedException ignored) {
			// 正常关闭中止，绝不误触发 markDeposed
			return false;
		} catch (TermPreemptedException preempted) {
			if (!closed.get())
				markDeposed(preempted.getMessage());
			return false;
		} catch (Throwable ex) {
			// 失败保留 REVOKING->REVOKE_FAILED 状态，由下一轮 tickReclaimTimeout 重试，绝不泄漏 frozenReclaimSessions
			pendingReclaimByEpoch.computeIfPresent(ep, (k, entry) -> {
				if (entry.state == ReclaimEntryState.REVOKING)
					entry.state = ReclaimEntryState.REVOKE_FAILED;
				return entry;
			});
			logger.error("RECLAIM revoke failed for epoch={}, marked REVOKE_FAILED for retry (fail-closed)", ep, ex);
			return false;
		} finally {
			clearRevokeInFlight(ep);
		}
	}

	/**
	 * 收到外部死亡证明（exitedInstanceId）时，若该已退出实例仍在 RECLAIM 待等表中，原子抢占后异步吊销并核销。
	 * 吊销失败绝不核销（fail-closed），由 RECLAIM 超时重试路径兜底。
	 */
	public void notifyExitedInstance(long exitedInstanceId) {
		if (exitedInstanceId == 0 || pendingReclaimByEpoch.isEmpty()
				|| closed.get() || deposed.get() || !isLeaderAuthorityValid()) {
			return;
		}
		for (var entry : pendingReclaimByEpoch.values()) {
			var rec = entry.record;
			if (rec.instanceId() == exitedInstanceId) {
				var claimed = claimReclaimEntryForRevoke(rec.permissionEpoch());
				if (claimed == null)
					continue;
				try {
					Task.executeInDbIoPool(() -> executeClaimedReclaimRevoke(claimed));
				} catch (Throwable submitEx) {
					pendingReclaimByEpoch.computeIfPresent(claimed.record().permissionEpoch(), (k, e) -> {
						if (e.state == ReclaimEntryState.REVOKING)
							e.state = claimed.previousState();
						return e;
					});
					logger.error("submit notifyExitedInstance revoke failed for epoch={}",
							claimed.record().permissionEpoch(), submitEx);
				}
			}
		}
	}

	/**
	 * 由 GCM 守护定时调用：
	 * <ol>
	 *     <li>非 Raft GCM 周期校验控制面 {@code getCurrentTerm == gcmTerm}，推进主节点任期租约或立即退位；</li>
	 *     <li>重试因短暂 DB 故障挂起的在途吊销、延迟放权、隔离清理与干净注销任务；</li>
	 *     <li>后台低频（60s）触发历史已吊销栅栏墓碑 GC 并推进本地水位清理缓存；</li>
	 *     <li>检查 RECLAIM 门禁是否超过上限，超时则对仍未上报的失联旧会话执行 D-Direct 吊销后退出 RECLAIM。</li>
	 * </ol>
	 */
	public void tickReclaimTimeout() {
		if (closed.get() || deposed.get())
			return;
		long nowBoot = BootClock.bootTimeNanos();
		checkLeaderTerm(nowBoot);
		retryFailedRevokes(nowBoot);
		drainDelayedReleases(nowBoot);
		retryPendingQuarantineClears(nowBoot);
		retryPendingCleanCloses(nowBoot);
		tickFenceGc(nowBoot);
		expireReclaims(nowBoot);
	}

	private void checkLeaderTerm(long nowBoot) {
		if (raftMode || nowBoot < nextLeaderCheckBootNanos || !checkingLeaderTerm.compareAndSet(false, true))
			return;
		nextLeaderCheckBootNanos = nowBoot + leaderCheckIntervalNanos();
		try {
			Task.getCriticalThreadPool().execute(() -> {
				var rl = dbOpLock.readLock();
				rl.lock();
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
					rl.unlock();
					checkingLeaderTerm.set(false);
				}
			});
		} catch (Throwable submitEx) {
			checkingLeaderTerm.set(false);
			logger.warn("submit leader term check failed", submitEx);
		}
	}

	private void retryFailedRevokes(long nowBoot) {
		if (failedRevokes.isEmpty() || nowBoot < nextFailedRevokeRetryBootNanos
				|| !retryingFailedRevokes.compareAndSet(false, true)) {
			return;
		}
		nextFailedRevokeRetryBootNanos = nowBoot + TimeUnit.SECONDS.toNanos(2);
		var pendingTasks = new ArrayList<>(failedRevokes.values());
		try {
			Task.executeInDbIoPool(() -> {
				var rl = dbOpLock.readLock();
				rl.lock();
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
						scheduleReleaseCallback(task);
					}
				} finally {
					rl.unlock();
					retryingFailedRevokes.set(false);
				}
			});
		} catch (Throwable submitEx) {
			retryingFailedRevokes.set(false);
			logger.warn("submit failedRevokes retry failed", submitEx);
		}
	}

	private void drainDelayedReleases(long nowBoot) {
		if (pendingDelayedReleases.isEmpty())
			return;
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
						Task.executeInDbIoPool(() -> runReleaseFinish(task));
					} catch (Throwable submitEx) {
						if (!closed.get() && !deposed.get())
							pendingDelayedReleases.putIfAbsent(task.permissionEpoch(), task);
						logger.warn("retry pendingDelayedReleases submit failed for epoch={}",
								task.permissionEpoch(), submitEx);
						dbIoFailed = true;
					}
				}
			} else if (!schedulerFailed && pendingDelayedReleases.remove(entry.getKey(), task)) {
				if (!scheduleReleaseCallback(task))
					schedulerFailed = true;
			}
		}
	}

	private void retryPendingQuarantineClears(long nowBoot) {
		if (raftMode || pendingQuarantineClears.isEmpty() || nowBoot < nextQuarantineClearRetryBootNanos
				|| !retryingQuarantineClears.compareAndSet(false, true)) {
			return;
		}
		nextQuarantineClearRetryBootNanos = nowBoot + TimeUnit.SECONDS.toNanos(5);
		var toClear = new ArrayList<>(pendingQuarantineClears);
		try {
			Task.executeInDbIoPool(() -> {
				var rl = dbOpLock.readLock();
				rl.lock();
				try {
					if (closed.get() || deposed.get() || toClear.isEmpty())
						return;
					controlPlane.clearQuarantineEpochs(deploymentId, shardIndex, gcmTerm, toClear);
					pendingQuarantineClears.removeAll(toClear);
				} catch (TermPreemptedException preempted) {
					if (!closed.get())
						markDeposed(preempted.getMessage());
				} catch (Throwable ex) {
					logger.warn("retry clearQuarantineEpochs failed: shard={} epochs={}", shardIndex, toClear, ex);
				} finally {
					rl.unlock();
					retryingQuarantineClears.set(false);
				}
			});
		} catch (Throwable submitEx) {
			retryingQuarantineClears.set(false);
			logger.warn("submit retry clearQuarantineEpochs failed", submitEx);
		}
	}

	private void tickFenceGc(long nowBoot) {
		tickFenceGc(nowBoot, 0L);
	}

	private void tickFenceGc(long nowBoot, long raftTerm) {
		if (nowBoot < nextFenceGcBootNanos || !runningFenceGc.compareAndSet(false, true))
			return;
		nextFenceGcBootNanos = nowBoot + TimeUnit.MINUTES.toNanos(1);
		try {
			Task.executeInDbIoPool(() -> {
				var rl = dbOpLock.readLock();
				rl.lock();
				try {
					if (closed.get() || deposed.get())
						return;
					long controlTerm = gcmTerm;
					boolean useTermCheck = !raftMode;
					if (raftMode && raftTerm > 0) {
						controlTerm = ensureRaftControlTerm(raftTerm);
						useTermCheck = true;
					}
					reconcileOrphanActiveLeasesLocked(controlTerm, useTermCheck);
					long wm = useTermCheck
							? controlPlane.gcRevokedFences(deploymentId, shardIndex, controlTerm, fenceSlotCount)
							: controlPlane.gcRevokedFencesAndGetWatermark(deploymentId, fenceSlotCount);
					if (wm > localRevokedWatermark) {
						localRevokedWatermark = wm;
						localRevokedEpochs.keySet().removeIf(ep -> ep <= wm);
					}
				} catch (CoordinatorClosedException ignored) {
					// 正常关停
				} catch (TermPreemptedException preempted) {
					if (!raftMode && !closed.get())
						markDeposed(preempted.getMessage());
				} catch (Throwable ex) {
					logger.warn("periodic gcRevokedFences failed for deployment={}", deploymentId, ex);
				} finally {
					rl.unlock();
					runningFenceGc.set(false);
				}
			});
		} catch (Throwable submitEx) {
			runningFenceGc.set(false);
			logger.warn("submit gcRevokedFences failed", submitEx);
		}
	}

	/**
	 * 周期对账控制面本分片 {@code activeLeases}：
	 * <ul>
	 *     <li>RECLAIM 期间严禁对账（消除代次从 {@code pendingReclaimByEpoch} 迁入 {@code sessions} 瞬间的快照倒置误杀）；</li>
	 *     <li>严禁干净擦除任何在途吊销（{@code inFlightRevokeEpochs}）、失败待重试吊销（{@code failedRevokes}）、
	 *     延迟释锁、隔离或已本地标记吊销的代次，杜绝绕过 D-Direct 写库墓碑；</li>
	 *     <li>仅清理确认无在途登录且不在权威活跃集合的真正孤儿代次。</li>
	 * </ul>
	 */
	private void reconcileOrphanActiveLeasesLocked(long controlTerm, boolean useTermCheck) {
		var supplier = liveActiveEpochsSupplier;
		if (supplier == null || reclaiming)
			return;
		var candidates = controlPlane.listShardActiveLeases(deploymentId, shardIndex);
		if (candidates.isEmpty() || reclaiming)
			return;
		var liveEpochs = supplier.get();
		if (liveEpochs == null || reclaiming)
			return;
		var orphans = new ArrayList<Long>();
		for (var rec : candidates) {
			long ep = rec.permissionEpoch();
			if (ep <= 0 || liveEpochs.contains(ep)
					|| pendingReclaimByEpoch.containsKey(ep)
					|| inFlightRevokeEpochs.containsKey(ep)
					|| failedRevokes.containsKey(ep)
					|| pendingDelayedReleases.containsKey(ep)
					|| pendingQuarantineEpochs.contains(ep)
					|| isEpochRevokedLocal(ep)) {
				continue;
			}
			if (!raftMode && rec.gcmTerm() > controlTerm)
				continue;
			orphans.add(ep);
		}
		if (orphans.isEmpty() || reclaiming)
			return;
		if (useTermCheck)
			controlPlane.markLeasesClosedCleanly(deploymentId, shardIndex, controlTerm, orphans);
		else
			controlPlane.markLeasesClosedCleanly(deploymentId, orphans);
		logger.warn("Reconciled {} orphaned active lease(s) in control plane: deployment={} shard={} epochs={}",
				orphans.size(), deploymentId, shardIndex, orphans);
	}

	private void expireReclaims(long nowBoot) {
		if (!reclaiming || !isLeaderAuthorityValid())
			return;
		if (pendingReclaimByEpoch.isEmpty() && pendingQuarantineEpochs.isEmpty()) {
			reclaiming = false;
			return;
		}
		if (nowBoot < reclaimDeadlineBootNanos || nowBoot < nextReclaimExpireRetryBootNanos
				|| !finishingReclaim.compareAndSet(false, true)) {
			return;
		}
		var expiredKeys = new ArrayList<>(pendingReclaimByEpoch.keySet());
		var expiredQuarantine = new ArrayList<>(pendingQuarantineEpochs);
		try {
			Task.executeInDbIoPool(() -> {
				try {
					int revokedCount = 0;
					for (long ep : expiredKeys) {
						if (closed.get() || deposed.get() || !isLeaderAuthorityValid())
							return;
						var claimed = claimReclaimEntryForRevoke(ep);
						if (claimed == null)
							continue;
						if (executeClaimedReclaimRevoke(claimed)) {
							revokedCount++;
						} else {
							// DB 故障熔断：直接结束本轮（不再跌落去撞 clearQuarantineEpochs）并退避 2s，由后续 tick 继续排空
							nextReclaimExpireRetryBootNanos = BootClock.bootTimeNanos() + TimeUnit.SECONDS.toNanos(2);
							return;
						}
					}
					if (!expiredQuarantine.isEmpty() && !closed.get() && !deposed.get() && isLeaderAuthorityValid()) {
						if (!raftMode) {
							var rl = dbOpLock.readLock();
							rl.lock();
							try {
								if (closed.get() || deposed.get())
									return;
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
							} finally {
								rl.unlock();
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
		retryPendingCleanClosesForRaft(nowBoot, 0L);
	}

	private void retryPendingCleanClosesForRaft(long nowBoot, long raftTerm) {
		if (pendingCleanCloses.isEmpty() || nowBoot < nextCleanCloseRetryBootNanos
				|| !retryingCleanCloses.compareAndSet(false, true)) {
			return;
		}
		nextCleanCloseRetryBootNanos = nowBoot + TimeUnit.SECONDS.toNanos(5);
		var toClose = new ArrayList<>(pendingCleanCloses);
		try {
			Task.executeInDbIoPool(() -> {
				var rl = dbOpLock.readLock();
				rl.lock();
				try {
					if (closed.get() || deposed.get() || toClose.isEmpty())
						return;
					try {
						long controlTerm = gcmTerm;
						boolean useTermCheck = !raftMode;
						if (raftMode && raftTerm > 0) {
							controlTerm = ensureRaftControlTerm(raftTerm);
							useTermCheck = true;
						}
						if (toClose.size() == 1) {
							long ep = toClose.get(0);
							if (useTermCheck)
								controlPlane.markLeaseClosedCleanly(deploymentId, shardIndex, controlTerm, ep);
							else
								controlPlane.markLeaseClosedCleanly(deploymentId, ep);
						} else if (useTermCheck) {
							controlPlane.markLeasesClosedCleanly(deploymentId, shardIndex, controlTerm, toClose);
						} else {
							controlPlane.markLeasesClosedCleanly(deploymentId, toClose);
						}
						for (long ep : toClose) {
							pendingCleanCloses.remove(ep);
							completeReclaim(ep);
						}
					} catch (CoordinatorClosedException ignored) {
						// 正常关停
					} catch (TermPreemptedException preempted) {
						if (!raftMode && !closed.get())
							markDeposed(preempted.getMessage());
					} catch (Throwable ex) {
						logger.warn("retry markLeasesClosedCleanly still failing: count={}", toClose.size(), ex);
					}
				} finally {
					rl.unlock();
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
		var rl = dbOpLock.readLock();
		rl.lock();
		try {
			if (closed.get() || deposed.get())
				return;
			if (raftMode) {
				long ct = resolveActiveRaftControlTermForCompat("markClosedCleanlySync");
				if (ct > 0)
					controlPlane.markLeaseClosedCleanly(deploymentId, shardIndex, ct, permissionEpoch);
				else
					controlPlane.markLeaseClosedCleanly(deploymentId, permissionEpoch);
			} else {
				controlPlane.markLeaseClosedCleanly(deploymentId, shardIndex, gcmTerm, permissionEpoch);
			}
			pendingCleanCloses.remove(permissionEpoch);
			completeReclaim(permissionEpoch);
		} catch (TermPreemptedException preempted) {
			if (!raftMode && !closed.get())
				markDeposed(preempted.getMessage());
		} catch (Throwable ex) {
			if (!closed.get() && !deposed.get())
				pendingCleanCloses.add(permissionEpoch);
			logger.error("markClosedCleanlySync failed, queued for retry: epoch={}", permissionEpoch, ex);
		} finally {
			rl.unlock();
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
		markRevokeInFlight(permissionEpoch);
		try {
			Task.executeInDbIoPool(() -> {
				try {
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
					scheduleReleaseCallback(pendingTask);
				} finally {
					clearRevokeInFlight(permissionEpoch);
				}
			});
		} catch (Throwable submitEx) {
			if (!closed.get() && !deposed.get())
				failedRevokes.put(permissionEpoch, pendingTask);
			clearRevokeInFlight(permissionEpoch);
			logger.fatal("submit revokeAndScheduleRelease FAILED for epoch={}, queued for retry",
					permissionEpoch, submitEx);
		}
	}

	private void runReleaseFinish(PendingRevokeTask task) {
		if (closed.get() || deposed.get())
			return;
		// 复核 BootClock，防止定时器早触发导致在 safeReleaseBootNanos 前提前放权
		if (!task.hasDeathProof() && BootClock.bootTimeNanos() < task.safeReleaseBootNanos()) {
			scheduleReleaseCallback(task);
			return;
		}
		try {
			task.onSafeToRelease().run();
		} finally {
			completeReclaim(task.permissionEpoch());
			if (task.keepQuarantine())
				clearQuarantineEpochAsync(task.permissionEpoch());
		}
	}

	private boolean scheduleReleaseCallback(PendingRevokeTask task) {
		if (closed.get() || deposed.get())
			return true;
		long diffNanos = task.safeReleaseBootNanos() - BootClock.bootTimeNanos();
		long remainingMs = task.hasDeathProof() || diffNanos <= 0L ? 0L : (diffNanos + 999_999L) / 1_000_000L;
		if (remainingMs <= 0L) {
			runReleaseFinish(task);
			return true;
		}
		try {
			TaskSpec.ofAction(() -> runReleaseFinish(task))
					.name("GcmLeaseReleaseDelay-" + task.permissionEpoch())
					.scheduleNow(remainingMs);
			return true;
		} catch (Throwable ex) {
			// 调度失败挂入 pendingDelayedReleases 由 tickReclaimTimeout 兜底执行，严禁永久卡死 RECLAIM 或丢锁释放
			if (!closed.get() && !deposed.get())
				pendingDelayedReleases.put(task.permissionEpoch(), task);
			logger.error("scheduleReleaseCallback failed for epoch={}, queued for daemon fallback",
					task.permissionEpoch(), ex);
			return false;
		}
	}

	private void clearQuarantineEpochAsync(long permissionEpoch) {
		if (raftMode || permissionEpoch <= 0 || closed.get() || deposed.get())
			return;
		try {
			Task.executeInDbIoPool(() -> {
				var rl = dbOpLock.readLock();
				rl.lock();
				try {
					if (closed.get() || deposed.get())
						return;
					controlPlane.clearQuarantineEpochs(deploymentId, shardIndex, gcmTerm, List.of(permissionEpoch));
				} catch (TermPreemptedException preempted) {
					if (!closed.get())
						markDeposed(preempted.getMessage());
				} catch (Throwable ex) {
					if (!closed.get() && !deposed.get())
						pendingQuarantineClears.add(permissionEpoch);
					logger.warn("clearQuarantineEpochAsync failed, queued for retry: shard={} epoch={}",
							shardIndex, permissionEpoch, ex);
				} finally {
					rl.unlock();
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
		if (raftMode) {
			long ct = resolveActiveRaftControlTermForCompat("revokeOnce");
			if (ct > 0)
				controlPlane.markLeaseRevokedAndFence(deploymentId, shardIndex, ct, permissionEpoch, fenceSlotCount, false);
			else
				controlPlane.markLeaseRevokedAndFence(deploymentId, permissionEpoch, fenceSlotCount);
		} else {
			controlPlane.markLeaseRevokedAndFence(deploymentId, shardIndex, gcmTerm,
					permissionEpoch, fenceSlotCount, keepQuarantine);
		}
	}

	private void revokeWithRetryForRaftTerm(long raftTerm, long controlTerm, long permissionEpoch) {
		Throwable last = null;
		for (int attempt = 1; attempt <= MAX_REVOKE_RETRIES; attempt++) {
			try {
				if (closed.get())
					throw new CoordinatorClosedException("GCM closed during revoke: epoch=" + permissionEpoch);
				if (raftTerm <= raftSteppedDownTerm || raftTerm < raftLatestTerm) {
					throw new TermPreemptedException("Raft leader term stale during revoke: expected="
							+ raftTerm + ", latest=" + raftLatestTerm + ", steppedDown=" + raftSteppedDownTerm);
				}
				controlPlane.markLeaseRevokedAndFence(deploymentId, shardIndex, controlTerm,
						permissionEpoch, fenceSlotCount, false);
				return;
			} catch (CoordinatorClosedException | TermPreemptedException stop) {
				throw stop;
			} catch (Throwable ex) {
				last = ex;
				logger.warn("D-Direct Raft revoke attempt {}/{} failed for epoch={}",
						attempt, MAX_REVOKE_RETRIES, permissionEpoch, ex);
				try {
					Thread.sleep(Math.min(1000L, 50L * attempt));
				} catch (InterruptedException ie) {
					Thread.currentThread().interrupt();
					break;
				}
			}
		}
		throw new IllegalStateException("D-Direct Raft revoke failed after retries for epoch=" + permissionEpoch, last);
	}

	private void revokeWithRetry(long permissionEpoch) {
		revokeWithRetry(permissionEpoch, false);
	}

	private void revokeWithRetry(long permissionEpoch, boolean keepQuarantine) {
		var rl = dbOpLock.readLock();
		rl.lock();
		try {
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
		} finally {
			rl.unlock();
		}
	}

	public void close() {
		if (!closed.compareAndSet(false, true))
			return;
		inFlightRevokeEpochs.clear();
		failedRevokes.clear();
		pendingDelayedReleases.clear();
		pendingQuarantineClears.clear();
		pendingCleanCloses.clear();
		// 等待在途控制面 DB 操作退出（限时 5s），避免 dbIoPool 仍在使用时提前销毁 ownedDatabases/ownedProviders
		boolean locked = false;
		try {
			locked = dbOpLock.writeLock().tryLock(5, TimeUnit.SECONDS);
		} catch (InterruptedException ie) {
			Thread.currentThread().interrupt();
		}
		try {
			LeaseControlPlaneFactory.closeQuietly(ownedDatabases);
			LeaseControlPlaneFactory.stopProvidersQuietly(ownedProviders);
		} finally {
			if (locked)
				dbOpLock.writeLock().unlock();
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
