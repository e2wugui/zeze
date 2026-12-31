package Zeze.Services;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantLock;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.function.BiFunction;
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
 * 范式 D（global-direct）GlobalCoordinator 控制面协调器（单真源 {@code trackedEpochs} + 单串行 Reconciler）：
 * <ul>
 *     <li>非 Raft 模式：所有代次收尾动作（RECLAIM 等待/超时吊销、故障 D-Direct 吊销重试、读租约隔离期释锁、
 *     NormalClose 干净注销重试、60s 孤儿对账与墓碑 GC）收敛在唯一 {@code trackedEpochs} 状态表与单串行 Reconciler 内，
 *     彻底消除并发队列竞态与跨类中间态；</li>
 *     <li>Raft 模式：每次控制面操作均按不可变 {@code RaftTermBinding(raftTerm, controlTerm)} 强制校验单调任期围栏。</li>
 * </ul>
 */
public final class GlobalLeaseCoordinator {
	private static final Logger logger = LogManager.getLogger(GlobalLeaseCoordinator.class);
	private static final int MAX_REVOKE_RETRIES = 16;
	private static final int MAX_REVOKE_FAILURES_PER_PASS = 16;
	private static final int MAX_LOCAL_REVOKED_CACHE = 8192;

	/** 显式本地单步调试开关（生产默认 false）。 */
	public static boolean isUnsafeDebugLeaseDisabled() {
		return "true".equalsIgnoreCase(System.getProperty("zeze.unsafeDisableLeaseForLocalDebug"));
	}

	/** 协调器正在追踪的代次唯一生命周期状态。 */
	enum EpochStage {
		RECLAIM_PENDING, // 切主继承待 GS ReLogin+Reclaim
		REVOKING,        // 已冻结，待 Reconciler 写库落 REVOKED 墓碑
		QUARANTINED,     // 墓碑已落库，等待 safeReleaseBootNanos 读租约隔离期届满后执行 onReleased
		CLEAN_CLOSING    // 正常关闭/空会话，待 Reconciler 从控制面注销
	}

	private static final class EpochEntry {
		final long permissionEpoch;
		final @Nullable ActiveLeaseRecord reclaimRecord;
		volatile EpochStage stage;
		volatile boolean reclaimRevokeRequested;
		volatile boolean keepQuarantine;
		volatile long safeReleaseBootNanos;
		volatile long nextRevokeRetryBootNanos;
		volatile @Nullable Runnable onReleased;

		EpochEntry(long permissionEpoch, @Nullable ActiveLeaseRecord reclaimRecord, EpochStage stage,
				   boolean keepQuarantine, long safeReleaseBootNanos, @Nullable Runnable onReleased) {
			this.permissionEpoch = permissionEpoch;
			this.reclaimRecord = reclaimRecord;
			this.stage = stage;
			this.keepQuarantine = keepQuarantine;
			this.safeReleaseBootNanos = safeReleaseBootNanos;
			this.onReleased = onReleased;
		}

		void appendOnReleased(@Nullable Runnable extra) {
			if (extra == null)
				return;
			var prev = onReleased;
			onReleased = prev == null ? extra : () -> {
				try {
					prev.run();
				} finally {
					extra.run();
				}
			};
		}
	}

	private record RaftTermBinding(long raftTerm, long controlTerm) {
	}

	private static final class CoordinatorClosedException extends RuntimeException {
		CoordinatorClosedException(String message) {
			super(message);
		}
	}

	private final String deploymentId;
	private final int shardIndex;
	private final int shardCount;
	private final String topologyHash;
	private final int leaseDurationMs;
	final int reclaimKeyBytes;
	private final int globalReclaimTimeoutMs;
	private final int fenceSlotCount;
	private final boolean raftMode;
	private final long leaderLeaseWindowNanos;

	private final LeaseControlPlane controlPlane;
	private final List<Database> ownedDatabases;
	private final List<DatabaseProvider> ownedProviders;

	// 单真源代次表 + 单串行 Reconciler
	private final ConcurrentHashMap<Long, EpochEntry> trackedEpochs = new ConcurrentHashMap<>();
	// 仅统计启动时继承且尚未离开 RECLAIM_PENDING 的项。归零后仍须检查吊销及隔离状态。
	private final AtomicInteger pendingReclaims = new AtomicInteger();
	private final AtomicBoolean reconcilerRunning = new AtomicBoolean();
	private final AtomicBoolean reconcilerAgain = new AtomicBoolean();
	// 仅由单串行 Reconciler 使用，达到单轮故障上限后从下一个 epoch 继续。
	private @Nullable Iterator<EpochEntry> revokeCursor;

	private volatile long globalTerm;
	private volatile long localRevokedWatermark;
	private volatile boolean reclaiming;
	private volatile boolean startupQuarantined;
	private volatile boolean needClearQuarantine;
	private volatile long reclaimDeadlineBootNanos;
	private final AtomicLong leaderLeaseDeadlineBootNanos = new AtomicLong(Long.MIN_VALUE);
	private volatile long nextLeaderCheckBootNanos;
	private volatile long nextFenceGcBootNanos = BootClock.bootTimeNanos() + TimeUnit.MINUTES.toNanos(1);
	private volatile long nextReconcileRetryBootNanos;
	private final AtomicLong scheduledQuarantineWakeBootNanos = new AtomicLong(Long.MAX_VALUE);

	// 回调：RECLAIM 吊销冻结时由 host 在 slotLock 内冻结会话并返回释锁回调（无驻留会话时返回 no-op，领导权失效返回 null 拒绝）
	private volatile @Nullable BiFunction<Integer, Long, @Nullable Runnable> onReclaimFreeze;
	private volatile @Nullable Runnable onDeposed;
	private volatile @Nullable Supplier<@Nullable Set<Long>> liveActiveEpochsSupplier;

	private final ConcurrentHashMap<Long, Long> localRevokedEpochs = new ConcurrentHashMap<>();
	private final AtomicLong localRevokedSeq = new AtomicLong();
	private final AtomicBoolean trimmingLocalRevoked = new AtomicBoolean();
	private final AtomicBoolean checkingLeaderTerm = new AtomicBoolean();
	private final AtomicBoolean closed = new AtomicBoolean();
	private final AtomicBoolean deposed = new AtomicBoolean();
	// 读写锁排空在途控制面 DB 操作：业务/后台 DB 操作持读锁，close() 置 closed=true 后持写锁再关闭 ownedDatabases/ownedProviders
	private final ReentrantReadWriteLock dbOpLock = new ReentrantReadWriteLock();

	// Raft 模式单点不可变任期绑定
	private final ReentrantLock raftTermLock = new ReentrantLock();
	private final AtomicLong raftLatestTerm = new AtomicLong();
	private final AtomicLong raftSteppedDownTerm = new AtomicLong();
	private volatile @Nullable RaftTermBinding raftBinding;

	private static void validateShardMeta(int shardIndex, int shardCount) {
		if (shardCount < 1)
			throw new IllegalArgumentException("GlobalCoordinator shardCount (" + shardCount + ") must be >= 1");
		if (shardIndex < 0 || shardIndex >= shardCount)
			throw new IllegalArgumentException(
					"GlobalCoordinator shardIndex (" + shardIndex + ") must be in [0, " + shardCount + ")");
	}

	private static void validateLeaseTimeouts(int leaseDurationMs, int globalReclaimTimeoutMs) {
		if (leaseDurationMs < AchillesHeelConfig.MIN_LEASE_DURATION_MS)
			throw new IllegalArgumentException("GlobalCoordinator leaseDurationMs (" + leaseDurationMs
					+ ") must be >= " + AchillesHeelConfig.MIN_LEASE_DURATION_MS + "ms");
		if (leaseDurationMs > AchillesHeelConfig.MAX_LEASE_DURATION_MS)
			throw new IllegalArgumentException("GlobalCoordinator leaseDurationMs (" + leaseDurationMs
					+ ") must be <= " + AchillesHeelConfig.MAX_LEASE_DURATION_MS + "ms for Daemon kill timeout");
		if (globalReclaimTimeoutMs <= 0)
			throw new IllegalArgumentException("GlobalCoordinator globalReclaimTimeoutMs (" + globalReclaimTimeoutMs + ") must be > 0");
		if (!isUnsafeDebugLeaseDisabled() && (long)globalReclaimTimeoutMs - leaseDurationMs < 50L) {
			throw new IllegalArgumentException("GlobalCoordinator globalReclaimTimeoutMs (" + globalReclaimTimeoutMs
					+ ") must exceed leaseDurationMs (" + leaseDurationMs + ") by at least 50ms");
		}
	}

	private GlobalLeaseCoordinator(
			String deploymentId, int shardIndex, int shardCount, String topologyHash,
			int leaseDurationMs, int globalReclaimTimeoutMs, int fenceSlotCount, boolean raftMode, int keyBytes,
			LeaseControlPlane controlPlane, List<Database> ownedDatabases, List<DatabaseProvider> ownedProviders) {
		validateShardMeta(shardIndex, shardCount);
		validateLeaseTimeouts(leaseDurationMs, globalReclaimTimeoutMs);
		// 在 Async 推进任期、Raft 节点启动之前拒绝不一致的租约窗口，避免提前回收旧主发出的读租约。
		reclaimKeyBytes = controlPlane.bindDeployment(deploymentId, leaseDurationMs, globalReclaimTimeoutMs, keyBytes);
		this.deploymentId = deploymentId;
		this.shardIndex = shardIndex;
		this.shardCount = shardCount;
		this.topologyHash = topologyHash;
		this.leaseDurationMs = leaseDurationMs;
		this.globalReclaimTimeoutMs = globalReclaimTimeoutMs;
		this.fenceSlotCount = fenceSlotCount;
		this.raftMode = raftMode;
		long marginNanos = TimeUnit.MILLISECONDS.toNanos((long)globalReclaimTimeoutMs - leaseDurationMs);
		this.leaderLeaseWindowNanos = marginNanos > 0L
				? Math.max(1L, marginNanos / 2)
				: Math.max(TimeUnit.MILLISECONDS.toNanos(500), TimeUnit.MILLISECONDS.toNanos(leaseDurationMs) / 6);
		this.controlPlane = controlPlane;
		this.ownedDatabases = ownedDatabases;
		this.ownedProviders = ownedProviders;
	}

	public static GlobalLeaseCoordinator open(
			@Nullable Config config,
			@Nullable LeaseControlPlane injectedControlPlane,
			@Nullable Collection<Database> injectedDatabases,
			String deploymentId, int shardIndex, int shardCount, String topologySpec,
			int leaseDurationMs, int globalReclaimTimeoutMs, int fenceSlotCount) {
		return open(config, injectedControlPlane, injectedDatabases, deploymentId, shardIndex, shardCount,
				topologySpec, leaseDurationMs, globalReclaimTimeoutMs, fenceSlotCount, 0);
	}

	static GlobalLeaseCoordinator open(
			@Nullable Config config,
			@Nullable LeaseControlPlane injectedControlPlane,
			@Nullable Collection<Database> injectedDatabases,
			String deploymentId, int shardIndex, int shardCount, String topologySpec,
			int leaseDurationMs, int globalReclaimTimeoutMs, int fenceSlotCount, int keyBytes) {
		int effLeaseMs = leaseDurationMs > 0 ? leaseDurationMs : AchillesHeelConfig.DEFAULT_LEASE_DURATION_MS;
		int effReclaimMs = globalReclaimTimeoutMs > 0 ? globalReclaimTimeoutMs : AchillesHeelConfig.DEFAULT_GLOBAL_LEASE_RECLAIM_MS;
		validateLeaseTimeouts(effLeaseMs, effReclaimMs);
		if (shardCount < 0)
			throw new IllegalArgumentException("GlobalCoordinator shardCount (" + shardCount + ") must be >= 0");
		int effShardCount = shardCount == 0 ? 1 : shardCount;
		validateShardMeta(shardIndex, effShardCount);

		var owned = new ArrayList<Database>();
		var ownedProviders = new ArrayList<DatabaseProvider>();
		LeaseControlPlane cp = LeaseControlPlaneFactory.openControlPlane(
				config, injectedControlPlane, injectedDatabases, deploymentId, owned, ownedProviders);

		var topoHash = sha256Hex(topologySpec.isEmpty() ? ("shardCount=" + effShardCount) : topologySpec);
		GlobalLeaseCoordinator coord;
		try {
			coord = new GlobalLeaseCoordinator(
					deploymentId.isEmpty() ? "default" : deploymentId,
					shardIndex, effShardCount, topoHash, effLeaseMs, effReclaimMs,
					fenceSlotCount > 0 ? fenceSlotCount : LeaseFence.DEFAULT_SLOT_COUNT,
					false, keyBytes, cp, owned, ownedProviders);
		} catch (Throwable ex) {
			LeaseControlPlaneFactory.closeQuietly(owned);
			LeaseControlPlaneFactory.stopProvidersQuietly(ownedProviders);
			throw ex;
		}
		try {
			coord.electAndInitialize();
		} catch (Throwable ex) {
			coord.close();
			throw ex;
		}
		return coord;
	}

	public static GlobalLeaseCoordinator openForRaft(
			@Nullable Config config,
			@Nullable LeaseControlPlane injectedControlPlane,
			@Nullable Collection<Database> injectedDatabases,
			String deploymentId, int shardIndex, int shardCount,
			int leaseDurationMs, int globalReclaimTimeoutMs, int fenceSlotCount) {
		int effLeaseMs = leaseDurationMs > 0 ? leaseDurationMs : AchillesHeelConfig.DEFAULT_LEASE_DURATION_MS;
		int effReclaimMs = globalReclaimTimeoutMs > 0 ? globalReclaimTimeoutMs : AchillesHeelConfig.DEFAULT_GLOBAL_LEASE_RECLAIM_MS;
		validateLeaseTimeouts(effLeaseMs, effReclaimMs);
		if (shardCount < 0)
			throw new IllegalArgumentException("GlobalCoordinator shardCount (" + shardCount + ") must be >= 0");
		int effShardCount = shardCount == 0 ? 1 : shardCount;
		validateShardMeta(shardIndex, effShardCount);

		var owned = new ArrayList<Database>();
		var ownedProviders = new ArrayList<DatabaseProvider>();
		LeaseControlPlane cp = LeaseControlPlaneFactory.openControlPlane(
				config, injectedControlPlane, injectedDatabases, deploymentId, owned, ownedProviders);
		try {
			return new GlobalLeaseCoordinator(
					deploymentId.isEmpty() ? "default" : deploymentId,
					shardIndex, effShardCount, "", effLeaseMs, effReclaimMs,
					fenceSlotCount > 0 ? fenceSlotCount : LeaseFence.DEFAULT_SLOT_COUNT,
					true, 0, cp, owned, ownedProviders);
		} catch (Throwable ex) {
			LeaseControlPlaneFactory.closeQuietly(owned);
			LeaseControlPlaneFactory.stopProvidersQuietly(ownedProviders);
			throw ex;
		}
	}

	static @Nullable Database pickPrimaryDatabase(Collection<Database> databases, @Nullable String preferredName) {
		return LeaseControlPlaneFactory.pickPrimaryDatabase(databases, preferredName);
	}

	private void electAndInitialize() {
		long sendBoot = BootClock.bootTimeNanos();
		LeaderSnapshot snap = controlPlane.electLeaderAndBumpTerm(
				deploymentId, shardIndex, topologyHash, shardCount, fenceSlotCount);
		globalTerm = snap.globalTerm();
		localRevokedWatermark = snap.revokedWatermark();
		for (long ep : snap.revokedEpochs())
			localRevokedEpochs.put(ep, localRevokedSeq.incrementAndGet());
		advanceLeaderLeaseDeadline(sendBoot + leaderLeaseWindowNanos);
		nextLeaderCheckBootNanos = sendBoot + leaderCheckIntervalNanos();

		for (var rec : snap.shardActiveLeases()) {
			trackedEpochs.put(rec.permissionEpoch(),
					new EpochEntry(rec.permissionEpoch(), rec, EpochStage.RECLAIM_PENDING, false, 0L, null));
		}
		pendingReclaims.set(trackedEpochs.size());
		startupQuarantined = snap.shardQuarantined();
		if (!trackedEpochs.isEmpty() || startupQuarantined) {
			reclaiming = true;
			reclaimDeadlineBootNanos = BootClock.bootTimeNanos() + getGlobalReclaimTimeoutNanos();
			logger.info("GlobalCoordinator shard={} term={} entering RECLAIM: pendingLeases={}, startupQuarantined={}, deadlineMs={}",
					shardIndex, globalTerm, trackedEpochs.size(), startupQuarantined, globalReclaimTimeoutMs);
		} else {
			reclaiming = false;
			logger.info("GlobalCoordinator shard={} term={} clean startup (0 pending leases), entering SERVING", shardIndex, globalTerm);
		}
	}

	public void setOnReclaimFreeze(@Nullable BiFunction<Integer, Long, @Nullable Runnable> onReclaimFreeze) {
		this.onReclaimFreeze = onReclaimFreeze;
	}

	public void setOnDeposed(@Nullable Runnable onDeposed) {
		this.onDeposed = onDeposed;
	}

	public void setLiveActiveEpochsSupplier(@Nullable Supplier<@Nullable Set<Long>> supplier) {
		this.liveActiveEpochsSupplier = supplier;
	}

	public long recommendedDaemonPeriodMs() {
		// 半个自检间隔向上取整到毫秒，避免两个守护周期仍差不足 2ms 而推迟到第三轮。
		long periodMs = Math.ceilDiv(leaderCheckIntervalNanos(), TimeUnit.MILLISECONDS.toNanos(2));
		return Math.clamp(periodMs, 10L, 500L);
	}

	private long leaderCheckIntervalNanos() {
		return Math.max(TimeUnit.MILLISECONDS.toNanos(10),
				Math.min(TimeUnit.SECONDS.toNanos(1), leaderLeaseWindowNanos / 3));
	}

	private void advanceLeaderLeaseDeadline(long candidateBootNanos) {
		leaderLeaseDeadlineBootNanos.accumulateAndGet(candidateBootNanos, Math::max);
	}

	public boolean isLeaderAuthorityValid() {
		if (closed.get() || deposed.get())
			return false;
		if (raftMode || isUnsafeDebugLeaseDisabled())
			return true;
		return BootClock.bootTimeNanos() < leaderLeaseDeadlineBootNanos.get();
	}

	public boolean isDeposed() {
		return deposed.get();
	}

	private void markDeposed(String reason) {
		if (deposed.compareAndSet(false, true)) {
			leaderLeaseDeadlineBootNanos.set(Long.MIN_VALUE);
			logger.fatal("GlobalCoordinator shard={} term={} DEPOSED: {}", shardIndex, globalTerm, reason);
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

	public int getShardCount() {
		return shardCount;
	}

	public long getGlobalTerm() {
		return globalTerm;
	}

	public int getLeaseDurationMs() {
		return leaseDurationMs;
	}

	public int getGlobalReclaimTimeoutMs() {
		return globalReclaimTimeoutMs;
	}

	public long getGlobalReclaimTimeoutNanos() {
		return TimeUnit.MILLISECONDS.toNanos(globalReclaimTimeoutMs);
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
			int targetSize = MAX_LOCAL_REVOKED_CACHE - (MAX_LOCAL_REVOKED_CACHE >>> 2);
			int excess = localRevokedEpochs.size() - targetSize;
			if (excess > 0) {
				var entries = new ArrayList<>(localRevokedEpochs.entrySet());
				entries.sort(Comparator.comparingLong(Map.Entry::getValue));
				int dropped = 0;
				for (int i = 0; i < entries.size() && dropped < excess; i++) {
					var entry = entries.get(i);
					long ep = entry.getKey();
					if (ep == protectEpoch || trackedEpochs.containsKey(ep))
						continue;
					if (localRevokedEpochs.remove(ep, entry.getValue()))
						dropped++;
				}
			}
		} finally {
			trimmingLocalRevoked.set(false);
		}
	}

	public boolean isEpochRevokedLocal(long permissionEpoch) {
		if (permissionEpoch <= 0)
			return true;
		if (permissionEpoch <= localRevokedWatermark)
			return true;
		if (localRevokedEpochs.containsKey(permissionEpoch))
			return true;
		return permissionEpoch <= localRevokedWatermark;
	}

	public boolean isEpochRevoked(long permissionEpoch) {
		if (isEpochRevokedLocal(permissionEpoch))
			return true;
		var rl = dbOpLock.readLock();
		rl.lock();
		try {
			if (closed.get())
				throw new CoordinatorClosedException("GlobalCoordinator lease coordinator closed during isEpochRevoked");
			if (controlPlane.isEpochRevoked(deploymentId, permissionEpoch)) {
				markLocalRevoked(permissionEpoch);
				return true;
			}
			return false;
		} finally {
			rl.unlock();
		}
	}

	// ============================== 非 Raft 发号与 RECLAIM ==============================

	public long allocateEpochAndRegister(int serverId, long instanceId) {
		TermPreemptedException preemptedToDepose = null;
		var rl = dbOpLock.readLock();
		rl.lock();
		try {
			if (closed.get())
				throw new CoordinatorClosedException("GlobalCoordinator lease coordinator closed during allocateEpochAndRegister");
			long sendBoot = BootClock.bootTimeNanos();
			try {
				long epoch = controlPlane.allocateEpochAndRegisterLease(
						deploymentId, shardIndex, globalTerm, serverId, instanceId, fenceSlotCount);
				advanceLeaderLeaseDeadline(sendBoot + leaderLeaseWindowNanos);
				return epoch;
			} catch (TermPreemptedException preempted) {
				preemptedToDepose = preempted;
			}
		} finally {
			rl.unlock();
		}
		if (!closed.get())
			markDeposed(preemptedToDepose.getMessage());
		throw preemptedToDepose;
	}

	public boolean isReclaimPending(long permissionEpoch) {
		if (permissionEpoch <= 0 || closed.get())
			return false;
		var entry = trackedEpochs.get(permissionEpoch);
		return entry != null && entry.stage == EpochStage.RECLAIM_PENDING;
	}

	public @Nullable ActiveLeaseRecord lookupPendingReclaim(int serverId, long instanceId, long permissionEpoch) {
		if (permissionEpoch <= 0 || isEpochRevokedLocal(permissionEpoch))
			return null;
		var result = new ActiveLeaseRecord[1];
		trackedEpochs.computeIfPresent(permissionEpoch, (ep, entry) -> {
			var rec = entry.reclaimRecord;
			if (rec != null && entry.stage == EpochStage.RECLAIM_PENDING
					&& rec.serverId() == serverId
					&& (rec.instanceId() == 0 || rec.instanceId() == instanceId)) {
				result[0] = rec;
			}
			return entry;
		});
		return result[0];
	}

	public boolean tryCompleteReclaim(long permissionEpoch) {
		if (permissionEpoch <= 0 || closed.get() || isEpochRevokedLocal(permissionEpoch) || !isLeaderAuthorityValid())
			return false;
		var completed = new boolean[1];
		trackedEpochs.computeIfPresent(permissionEpoch, (ep, entry) -> {
			if (entry.stage == EpochStage.RECLAIM_PENDING) {
				completed[0] = true;
				return null; // 原子摘除，完成 RECLAIM
			}
			return entry;
		});
		if (completed[0] && pendingReclaims.decrementAndGet() == 0)
			tryExitReclaimIfDrained(BootClock.bootTimeNanos());
		return completed[0];
	}

	public void notifyExitedInstance(long exitedInstanceId) {
		if (exitedInstanceId == 0 || closed.get() || deposed.get() || !isLeaderAuthorityValid())
			return;
		boolean matched = false;
		for (var entry : trackedEpochs.values()) {
			var rec = entry.reclaimRecord;
			if (rec != null && rec.instanceId() == exitedInstanceId && entry.stage == EpochStage.RECLAIM_PENDING) {
				entry.reclaimRevokeRequested = true;
				matched = true;
			}
		}
		if (matched)
			kickReconciler();
	}

	public boolean markClosedCleanlySync(long permissionEpoch) {
		if (permissionEpoch <= 0)
			return true;
		if (closed.get() || deposed.get())
			return false;
		TermPreemptedException preemptedToDepose = null;
		boolean committed = false;
		var rl = dbOpLock.readLock();
		rl.lock();
		try {
			if (closed.get() || deposed.get())
				return false;
			controlPlane.markLeaseClosedCleanly(deploymentId, shardIndex, globalTerm, permissionEpoch);
			trackedEpochs.computeIfPresent(permissionEpoch, (ep, e) -> {
				if (e.stage == EpochStage.RECLAIM_PENDING) {
					pendingReclaims.decrementAndGet();
					return null;
				}
				return e.stage == EpochStage.CLEAN_CLOSING ? null : e;
			});
			tryExitReclaimIfDrained(BootClock.bootTimeNanos());
			committed = true;
		} catch (TermPreemptedException preempted) {
			preemptedToDepose = preempted;
		} catch (Throwable ex) {
			if (!closed.get() && !deposed.get())
				queueCleanClose(permissionEpoch);
			logger.error("markClosedCleanlySync failed, queued in reconciler: epoch={}", permissionEpoch, ex);
		} finally {
			rl.unlock();
		}
		if (preemptedToDepose != null && !closed.get())
			markDeposed(preemptedToDepose.getMessage());
		return committed;
	}

	public void markClosedCleanlyAsync(long permissionEpoch) {
		if (permissionEpoch <= 0 || closed.get() || deposed.get())
			return;
		queueCleanClose(permissionEpoch);
		kickReconciler();
	}

	private void queueCleanClose(long permissionEpoch) {
		trackedEpochs.compute(permissionEpoch, (ep, existing) -> {
			if (existing == null)
				return new EpochEntry(ep, null, EpochStage.CLEAN_CLOSING, false, 0L, null);
			if (existing.stage != EpochStage.RECLAIM_PENDING)
				return existing;
			existing.stage = EpochStage.CLEAN_CLOSING;
			pendingReclaims.decrementAndGet();
			return existing;
		});
	}

	// 由对应 epoch 的 compute 调用，只有从 RECLAIM_PENDING 离开时才扣减一次。
	private void beginRevoking(EpochEntry entry) {
		boolean pending = entry.stage == EpochStage.RECLAIM_PENDING;
		entry.stage = EpochStage.REVOKING;
		if (pending)
			pendingReclaims.decrementAndGet();
	}

	/** 登记异步 D-Direct 吊销与到期放权回调（原子合入唯一 trackedEpochs 并唤醒单串行 Reconciler）。 */
	public void revokeAndScheduleRelease(long permissionEpoch, boolean hasDeathProof,
										 long safeReleaseBootNanos, Runnable onSafeToRelease) {
		markLocalRevoked(permissionEpoch);
		if (closed.get() || deposed.get())
			return;
		long targetReleaseNanos = hasDeathProof ? 0L : safeReleaseBootNanos;
		boolean keepQuarantine = !raftMode && !hasDeathProof && targetReleaseNanos > BootClock.bootTimeNanos();
		trackedEpochs.compute(permissionEpoch, (ep, existing) -> {
			if (existing == null) {
				return new EpochEntry(ep, null, EpochStage.REVOKING,
						keepQuarantine, targetReleaseNanos, onSafeToRelease);
			}
			if (existing.stage == EpochStage.RECLAIM_PENDING || existing.stage == EpochStage.CLEAN_CLOSING) {
				beginRevoking(existing);
				existing.keepQuarantine = existing.keepQuarantine || keepQuarantine;
				existing.safeReleaseBootNanos = Math.max(existing.safeReleaseBootNanos, targetReleaseNanos);
				existing.appendOnReleased(onSafeToRelease);
				return existing;
			}
			// 已处于 REVOKING 或 QUARANTINED：合并隔离期与放权回调；若 QUARANTINED 刚升级 keepQuarantine=true，回退 REVOKING 补落控制面隔离标记
			if (existing.stage == EpochStage.QUARANTINED && keepQuarantine && !existing.keepQuarantine)
				existing.stage = EpochStage.REVOKING;
			existing.keepQuarantine = existing.keepQuarantine || keepQuarantine;
			existing.safeReleaseBootNanos = Math.max(existing.safeReleaseBootNanos, targetReleaseNanos);
			existing.appendOnReleased(onSafeToRelease);
			return existing;
		});
		kickReconciler();
	}

	// ============================== 非 Raft 单串行 Reconciler 与任期心跳 ==============================

	public void tickReclaimTimeout() {
		if (closed.get() || deposed.get())
			return;
		long nowBoot = BootClock.bootTimeNanos();
		checkLeaderTerm(nowBoot);
		if (hasReconcilerWork(nowBoot))
			kickReconciler();
	}

	private boolean hasReconcilerWork(long nowBoot) {
		if (nowBoot >= nextFenceGcBootNanos)
			return true;
		if (needClearQuarantine && !reclaiming && !hasActiveQuarantinedEntry() && !startupQuarantined
				&& nowBoot >= nextReconcileRetryBootNanos)
			return true;
		if (reclaiming && nowBoot >= reclaimDeadlineBootNanos)
			return true;
		for (var entry : trackedEpochs.values()) {
			var st = entry.stage;
			if (st == EpochStage.REVOKING && nowBoot >= entry.nextRevokeRetryBootNanos)
				return true;
			if (st == EpochStage.CLEAN_CLOSING && nowBoot >= nextReconcileRetryBootNanos)
				return true;
			if (st == EpochStage.QUARANTINED && nowBoot >= entry.safeReleaseBootNanos)
				return true;
			if (st == EpochStage.RECLAIM_PENDING && entry.reclaimRevokeRequested)
				return true;
		}
		return false;
	}

	private void checkLeaderTerm(long nowBoot) {
		if (raftMode || nowBoot < nextLeaderCheckBootNanos || !checkingLeaderTerm.compareAndSet(false, true))
			return;
		nextLeaderCheckBootNanos = nowBoot + leaderCheckIntervalNanos();
		try {
			Task.getCriticalThreadPool().execute(() -> {
				String deposeReason = null;
				var rl = dbOpLock.readLock();
				rl.lock();
				try {
					if (closed.get() || deposed.get())
						return;
					long sendBoot = BootClock.bootTimeNanos();
					long curTerm = controlPlane.getCurrentTerm(deploymentId, shardIndex);
					if (curTerm != globalTerm)
						deposeReason = "controlPlane term=" + curTerm + " != local globalTerm=" + globalTerm;
					else
						advanceLeaderLeaseDeadline(sendBoot + leaderLeaseWindowNanos);
				} catch (Throwable ex) {
					logger.warn("GlobalCoordinator leader term check failed: shard={} term={}", shardIndex, globalTerm, ex);
				} finally {
					rl.unlock();
					checkingLeaderTerm.set(false);
				}
				if (deposeReason != null && !closed.get())
					markDeposed(deposeReason);
			});
		} catch (Throwable submitEx) {
			checkingLeaderTerm.set(false);
			logger.warn("submit leader term check failed", submitEx);
		}
	}

	private void kickReconciler() {
		if (raftMode || closed.get() || deposed.get())
			return;
		reconcilerAgain.set(true);
		if (!reconcilerRunning.compareAndSet(false, true))
			return;
		try {
			Task.executeInDbIoPool(this::runReconcilerLoop);
		} catch (Throwable submitEx) {
			reconcilerRunning.set(false);
			logger.warn("submit reconciler failed", submitEx);
		}
	}

	private void runReconcilerLoop() {
		try {
			while (!closed.get() && !deposed.get() && reconcilerAgain.getAndSet(false)) {
				reconcileOnce();
			}
		} finally {
			reconcilerRunning.set(false);
			if (!closed.get() && !deposed.get() && reconcilerAgain.get()
					&& reconcilerRunning.compareAndSet(false, true)) {
				try {
					Task.executeInDbIoPool(this::runReconcilerLoop);
				} catch (Throwable ex) {
					reconcilerRunning.set(false);
				}
			}
		}
	}

	private void reconcileOnce() {
		long nowBoot = BootClock.bootTimeNanos();
		// 1. 推进 RECLAIM 超时或收到死亡证明的 RECLAIM_PENDING -> REVOKING
		if (isLeaderAuthorityValid()) {
			boolean reclaimTimedOut = reclaiming && nowBoot >= reclaimDeadlineBootNanos;
			for (var entry : trackedEpochs.values()) {
				if (closed.get() || deposed.get())
					return;
				if (!isLeaderAuthorityValid())
					break;
				if (entry.stage != EpochStage.RECLAIM_PENDING)
					continue;
				if (!reclaimTimedOut && !entry.reclaimRevokeRequested)
					continue;
				var rec = entry.reclaimRecord;
				if (rec == null)
					continue;
				Runnable releaseCb = () -> {};
				var freezeFn = onReclaimFreeze;
				if (freezeFn != null) {
					releaseCb = freezeFn.apply(rec.serverId(), entry.permissionEpoch);
					if (releaseCb == null)
						continue; // 主权威瞬态失效，下轮重试
				}
				final var finalCb = releaseCb;
				var transitioned = new boolean[1];
				trackedEpochs.computeIfPresent(entry.permissionEpoch, (ep, cur) -> {
					if (cur.stage == EpochStage.RECLAIM_PENDING || cur.stage == EpochStage.CLEAN_CLOSING) {
						beginRevoking(cur);
						cur.safeReleaseBootNanos = 0L; // RECLAIM 超时或已有死亡证明，落墓碑后即可立即放权
						cur.appendOnReleased(finalCb);
						transitioned[0] = true;
					} else if (cur.stage == EpochStage.REVOKING || cur.stage == EpochStage.QUARANTINED) {
						// 并发路径已将该代次推入吊销/隔离阶段：仍须挂载本次冻结返回的释锁回调，严禁静默丢弃
						cur.appendOnReleased(finalCb);
					}
					return cur;
				});
				if (transitioned[0])
					markLocalRevoked(entry.permissionEpoch);
			}
		}

		// 2. 每个到期 epoch 仅尝试一次。单条失败只冻结该项，整体故障时限制写库次数并保留遍历位置。
		long earliestQuarantineNanos = Long.MAX_VALUE;
		int failures = 0;
		var cursor = revokeCursor != null ? revokeCursor : trackedEpochs.values().iterator();
		revokeCursor = null;
		while (cursor.hasNext()) {
			if (closed.get() || deposed.get())
				return;
			var entry = cursor.next();
			if (entry.stage != EpochStage.REVOKING || nowBoot < entry.nextRevokeRetryBootNanos
					|| trackedEpochs.get(entry.permissionEpoch) != entry)
				continue;
			boolean fencedWithQuarantine = entry.keepQuarantine;
			try {
				revokeOnce(entry.permissionEpoch, fencedWithQuarantine);
			} catch (CoordinatorClosedException ignored) {
				return;
			} catch (TermPreemptedException preempted) {
				if (!closed.get())
					markDeposed(preempted.getMessage());
				return;
			} catch (Throwable ex) {
				entry.nextRevokeRetryBootNanos = BootClock.bootTimeNanos() + TimeUnit.SECONDS.toNanos(2);
				logger.error("D-Direct revoke failed for epoch={}, keeping keys frozen until retry",
						entry.permissionEpoch, ex);
				if (++failures >= MAX_REVOKE_FAILURES_PER_PASS) {
					if (cursor.hasNext())
						revokeCursor = cursor;
					break;
				}
				continue;
			}
			var needReFence = new boolean[1];
			trackedEpochs.computeIfPresent(entry.permissionEpoch, (ep, cur) -> {
				if (cur.stage == EpochStage.REVOKING) {
					if (cur.keepQuarantine && !fencedWithQuarantine) {
						needReFence[0] = true; // 写库期间刚升级 keepQuarantine=true，下轮补写控制面隔离标记
					} else {
						cur.stage = EpochStage.QUARANTINED;
					}
				}
				return cur;
			});
			if (needReFence[0])
				reconcilerAgain.set(true);
		}

		// 3. 排空已到期 QUARANTINED：在 computeIfPresent 内原子校验到期并摘除，杜绝与并发 revokeAndScheduleRelease 合并竞态
		nowBoot = BootClock.bootTimeNanos();
		for (var entry : trackedEpochs.values()) {
			if (closed.get() || deposed.get())
				return;
			if (entry.stage != EpochStage.QUARANTINED)
				continue;
			final long checkBoot = nowBoot;
			var callbackHolder = new Runnable[1];
			var hadQuarantine = new boolean[1];
			var pendingDeadline = new long[]{Long.MAX_VALUE};
			trackedEpochs.computeIfPresent(entry.permissionEpoch, (ep, cur) -> {
				if (cur.stage != EpochStage.QUARANTINED)
					return cur;
				if (checkBoot >= cur.safeReleaseBootNanos) {
					callbackHolder[0] = cur.onReleased;
					hadQuarantine[0] = cur.keepQuarantine;
					return null;
				}
				pendingDeadline[0] = cur.safeReleaseBootNanos;
				return cur;
			});
			if (hadQuarantine[0])
				needClearQuarantine = true;
			var cb = callbackHolder[0];
			if (cb != null) {
				try {
					cb.run();
				} catch (Throwable ex) {
					logger.error("onReleased callback failed for epoch={}", entry.permissionEpoch, ex);
				}
			} else if (pendingDeadline[0] < earliestQuarantineNanos) {
				earliestQuarantineNanos = pendingDeadline[0];
			}
		}
		if (earliestQuarantineNanos != Long.MAX_VALUE) {
			nowBoot = BootClock.bootTimeNanos();
			if (earliestQuarantineNanos <= nowBoot) {
				reconcilerAgain.set(true);
			} else {
				long prevWake = scheduledQuarantineWakeBootNanos.get();
				if (earliestQuarantineNanos < prevWake || prevWake <= nowBoot) {
					final long targetWake = earliestQuarantineNanos;
					scheduledQuarantineWakeBootNanos.set(targetWake);
					long delayMs = Math.max(1L, (targetWake - nowBoot + 999_999L) / 1_000_000L);
					try {
						TaskSpec.ofAction(() -> {
							scheduledQuarantineWakeBootNanos.compareAndSet(targetWake, Long.MAX_VALUE);
							kickReconciler();
						}).name("GlobalLeaseQuarantineWake").scheduleNow(delayMs);
					} catch (Throwable ignored) {
						scheduledQuarantineWakeBootNanos.compareAndSet(targetWake, Long.MAX_VALUE);
						// 守护线程 tickReclaimTimeout 兜底唤醒
					}
				}
			}
		}

		// 4. 判定退出 RECLAIM 并清理控制面分片隔离标记（仅退出 RECLAIM、无在途隔离项且未处 DB 退避窗时清理）
		nowBoot = BootClock.bootTimeNanos();
		tryExitReclaimIfDrained(nowBoot);
		if (needClearQuarantine && !reclaiming && !hasActiveQuarantinedEntry() && !startupQuarantined
				&& nowBoot >= nextReconcileRetryBootNanos
				&& !closed.get() && !deposed.get() && isLeaderAuthorityValid()) {
			TermPreemptedException preemptedToDepose = null;
			var rl = dbOpLock.readLock();
			rl.lock();
			try {
				if (!closed.get() && !deposed.get()) {
					controlPlane.clearShardQuarantine(deploymentId, shardIndex, globalTerm);
					needClearQuarantine = false;
				}
			} catch (TermPreemptedException preempted) {
				preemptedToDepose = preempted;
			} catch (Throwable ex) {
				nextReconcileRetryBootNanos = BootClock.bootTimeNanos() + TimeUnit.SECONDS.toNanos(2);
				logger.warn("clearShardQuarantine failed, will retry: shard={}", shardIndex, ex);
			} finally {
				rl.unlock();
			}
			if (preemptedToDepose != null) {
				if (!closed.get())
					markDeposed(preemptedToDepose.getMessage());
				return;
			}
		}

		// 5. 批量排空 CLEAN_CLOSING
		if (nowBoot >= nextReconcileRetryBootNanos) {
			var cleanList = new ArrayList<Long>();
			for (var entry : trackedEpochs.values()) {
				if (entry.stage == EpochStage.CLEAN_CLOSING)
					cleanList.add(entry.permissionEpoch);
			}
			if (!cleanList.isEmpty() && !closed.get() && !deposed.get()) {
				TermPreemptedException preemptedToDepose = null;
				var rl = dbOpLock.readLock();
				rl.lock();
				try {
					if (!closed.get() && !deposed.get()) {
						controlPlane.markLeasesClosedCleanly(deploymentId, shardIndex, globalTerm, cleanList);
						for (long ep : cleanList)
							trackedEpochs.computeIfPresent(ep, (k, e) -> e.stage == EpochStage.CLEAN_CLOSING ? null : e);
					}
				} catch (TermPreemptedException preempted) {
					preemptedToDepose = preempted;
				} catch (Throwable ex) {
					nextReconcileRetryBootNanos = BootClock.bootTimeNanos() + TimeUnit.SECONDS.toNanos(2);
					logger.warn("retry markLeasesClosedCleanly failed: count={}", cleanList.size(), ex);
				} finally {
					rl.unlock();
				}
				if (preemptedToDepose != null) {
					if (!closed.get())
						markDeposed(preemptedToDepose.getMessage());
					return;
				}
			}
		}

		// 6. 周期性孤儿活跃代次对账 + 历史已吊销栅栏墓碑 GC（与上方步骤串行，彻底杜绝与在途吊销竞态！）
		nowBoot = BootClock.bootTimeNanos();
		if (nowBoot >= nextFenceGcBootNanos && !closed.get() && !deposed.get()) {
			nextFenceGcBootNanos = nowBoot + TimeUnit.MINUTES.toNanos(1);
			TermPreemptedException preemptedToDepose = null;
			var rl = dbOpLock.readLock();
			rl.lock();
			try {
				if (closed.get() || deposed.get())
					return;
				reconcileOrphanActiveLeasesLocked(globalTerm);
				long wm = controlPlane.gcRevokedFences(deploymentId, shardIndex, globalTerm, fenceSlotCount);
				advanceLocalWatermark(wm);
			} catch (CoordinatorClosedException ignored) {
				// 正常关停
			} catch (TermPreemptedException preempted) {
				preemptedToDepose = preempted;
			} catch (Throwable ex) {
				logger.warn("periodic gcRevokedFences failed for deployment={}", deploymentId, ex);
			} finally {
				rl.unlock();
			}
			if (preemptedToDepose != null && !closed.get())
				markDeposed(preemptedToDepose.getMessage());
		}
	}

	private boolean hasActiveQuarantinedEntry() {
		for (var e : trackedEpochs.values()) {
			if (e.keepQuarantine && (e.stage == EpochStage.REVOKING || e.stage == EpochStage.QUARANTINED))
				return true;
		}
		return false;
	}

	private void tryExitReclaimIfDrained(long nowBoot) {
		if (!reclaiming || pendingReclaims.get() != 0)
			return;
		if (startupQuarantined && nowBoot < reclaimDeadlineBootNanos)
			return;
		for (var e : trackedEpochs.values()) {
			var st = e.stage;
			if (st == EpochStage.RECLAIM_PENDING)
				return;
			if (e.reclaimRecord != null && (st == EpochStage.REVOKING || st == EpochStage.QUARANTINED))
				return;
		}
		if (startupQuarantined) {
			needClearQuarantine = true;
			startupQuarantined = false;
		}
		reclaiming = false;
		logger.info("GlobalCoordinator shard={} term={} completed Modify-Only RECLAIM, entering SERVING", shardIndex, globalTerm);
	}

	private void advanceLocalWatermark(long wm) {
		if (wm > localRevokedWatermark) {
			localRevokedWatermark = wm;
			localRevokedEpochs.keySet().removeIf(ep -> ep <= wm);
		}
	}

	private void reconcileOrphanActiveLeasesLocked(long controlTerm) {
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
			if (ep <= 0 || liveEpochs.contains(ep) || trackedEpochs.containsKey(ep) || isEpochRevokedLocal(ep))
				continue;
			if (!raftMode && rec.globalTerm() > controlTerm)
				continue;
			orphans.add(ep);
		}
		if (orphans.isEmpty() || reclaiming)
			return;
		controlPlane.markLeasesClosedCleanly(deploymentId, shardIndex, controlTerm, orphans);
		logger.warn("Reconciled {} orphaned active lease(s) in control plane: deployment={} shard={} epochs={}",
				orphans.size(), deploymentId, shardIndex, orphans);
	}

	private void revokeOnce(long permissionEpoch, boolean keepQuarantine) {
		var rl = dbOpLock.readLock();
		rl.lock();
		try {
			if (closed.get())
				throw new CoordinatorClosedException("GlobalCoordinator closed during revoke: epoch=" + permissionEpoch);
			if (deposed.get())
				throw new TermPreemptedException("GlobalCoordinator deposed during revoke: epoch=" + permissionEpoch);
			controlPlane.markLeaseRevokedAndFence(deploymentId, shardIndex, globalTerm,
					permissionEpoch, fenceSlotCount, keepQuarantine);
		} finally {
			rl.unlock();
		}
	}

	// ============================== Raft 模式强任期围栏接口 ==============================

	void warmUpRaftRevocations(long raftTerm, Collection<Long> epochs) {
		if (epochs.isEmpty())
			return;
		var rl = dbOpLock.readLock();
		rl.lock();
		try {
			if (closed.get() || raftTerm != raftLatestTerm.get() || raftTerm <= raftSteppedDownTerm.get())
				return;
			var revoked = controlPlane.findRevokedEpochs(deploymentId, epochs);
			// 读控制面期间可能已退位。只缓存明确的吊销结论，不缓存存活结论。
			if (closed.get() || raftTerm != raftLatestTerm.get() || raftTerm <= raftSteppedDownTerm.get())
				return;
			for (long ep : revoked)
				markLocalRevoked(ep);
		} finally {
			rl.unlock();
		}
	}

	public void onRaftLeaderReady(long raftTerm) {
		if (!raftMode || raftTerm <= 0 || closed.get())
			return;
		raftLatestTerm.accumulateAndGet(raftTerm, Math::max);
		try {
			Task.executeInDbIoPool(() -> {
				var rl = dbOpLock.readLock();
				rl.lock();
				try {
					if (closed.get() || raftTerm < raftLatestTerm.get() || raftTerm <= raftSteppedDownTerm.get())
						return;
					ensureRaftControlTerm(raftTerm);
				} catch (CoordinatorClosedException | TermPreemptedException ignored) {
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

	public void onRaftStepDown(long prevRaftTerm) {
		if (!raftMode)
			return;
		raftSteppedDownTerm.accumulateAndGet(prevRaftTerm, Math::max);
		var binding = raftBinding;
		if (binding != null && binding.raftTerm() <= prevRaftTerm)
			raftBinding = null;
	}

	private long ensureRaftControlTerm(long expectedRaftTerm) {
		if (closed.get())
			throw new CoordinatorClosedException("GlobalCoordinator lease coordinator closed");
		if (expectedRaftTerm <= 0 || expectedRaftTerm <= raftSteppedDownTerm.get()
				|| expectedRaftTerm < raftLatestTerm.get()) {
			throw new TermPreemptedException("Raft leader term stale before control-plane op: expected="
					+ expectedRaftTerm + ", latest=" + raftLatestTerm.get()
					+ ", steppedDown=" + raftSteppedDownTerm.get());
		}
		var binding = raftBinding;
		if (binding != null && binding.raftTerm() == expectedRaftTerm && binding.controlTerm() > 0L)
			return binding.controlTerm();
		raftTermLock.lock();
		try {
			if (closed.get())
				throw new CoordinatorClosedException("GlobalCoordinator lease coordinator closed");
			if (expectedRaftTerm <= raftSteppedDownTerm.get() || expectedRaftTerm < raftLatestTerm.get()) {
				throw new TermPreemptedException("Raft leader term stale before control-plane op: expected="
						+ expectedRaftTerm + ", latest=" + raftLatestTerm.get()
						+ ", steppedDown=" + raftSteppedDownTerm.get());
			}
			binding = raftBinding;
			if (binding != null && binding.raftTerm() == expectedRaftTerm && binding.controlTerm() > 0L)
				return binding.controlTerm();
			var snap = controlPlane.electRaftLeader(deploymentId, shardIndex, shardCount, expectedRaftTerm, fenceSlotCount);
			if (expectedRaftTerm <= raftSteppedDownTerm.get() || expectedRaftTerm < raftLatestTerm.get()) {
				throw new TermPreemptedException("Raft leader term stepped down during electRaftLeader: expected="
						+ expectedRaftTerm + ", latest=" + raftLatestTerm.get()
						+ ", steppedDown=" + raftSteppedDownTerm.get());
			}
			raftBinding = new RaftTermBinding(expectedRaftTerm, snap.globalTerm());
			advanceLocalWatermark(snap.revokedWatermark());
			return snap.globalTerm();
		} finally {
			raftTermLock.unlock();
		}
	}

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

	public void revokeSyncForRaft(long raftTerm, long permissionEpoch) {
		if (permissionEpoch <= 0)
			return;
		var rl = dbOpLock.readLock();
		rl.lock();
		try {
			long ct = ensureRaftControlTerm(raftTerm);
			Throwable last = null;
			for (int attempt = 1; attempt <= MAX_REVOKE_RETRIES; attempt++) {
				try {
					if (closed.get())
						throw new CoordinatorClosedException("GlobalCoordinator closed during revoke: epoch=" + permissionEpoch);
					if (raftTerm <= raftSteppedDownTerm.get() || raftTerm < raftLatestTerm.get()) {
						throw new TermPreemptedException("Raft leader term stale during revoke: expected="
								+ raftTerm + ", latest=" + raftLatestTerm.get()
								+ ", steppedDown=" + raftSteppedDownTerm.get());
					}
					controlPlane.markLeaseRevokedAndFence(deploymentId, shardIndex, ct,
							permissionEpoch, fenceSlotCount, false);
					markLocalRevoked(permissionEpoch);
					trackedEpochs.remove(permissionEpoch);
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
		} finally {
			rl.unlock();
		}
	}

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
			trackedEpochs.remove(permissionEpoch);
		} catch (CoordinatorClosedException | TermPreemptedException ignored) {
		} catch (Throwable ex) {
			if (!closed.get()) {
				trackedEpochs.putIfAbsent(permissionEpoch,
						new EpochEntry(permissionEpoch, null, EpochStage.CLEAN_CLOSING, false, 0L, null));
			}
			logger.error("markClosedCleanlySyncForRaft failed, queued for retry: epoch={}", permissionEpoch, ex);
		} finally {
			rl.unlock();
		}
	}

	public void tickFenceGcForRaft(long raftTerm) {
		if (!raftMode || raftTerm <= 0 || closed.get())
			return;
		long nowBoot = BootClock.bootTimeNanos();
		boolean hasCleanClose = !trackedEpochs.isEmpty() && nowBoot >= nextReconcileRetryBootNanos;
		boolean needGc = nowBoot >= nextFenceGcBootNanos;
		if (!hasCleanClose && !needGc)
			return;
		if (!reconcilerRunning.compareAndSet(false, true))
			return;
		if (needGc)
			nextFenceGcBootNanos = nowBoot + TimeUnit.MINUTES.toNanos(1);
		try {
			Task.executeInDbIoPool(() -> {
				var rl = dbOpLock.readLock();
				rl.lock();
				try {
					if (closed.get())
						return;
					long ct = ensureRaftControlTerm(raftTerm);
					var cleanList = new ArrayList<Long>();
					for (var e : trackedEpochs.values()) {
						if (e.stage == EpochStage.CLEAN_CLOSING)
							cleanList.add(e.permissionEpoch);
					}
					if (!cleanList.isEmpty()) {
						try {
							controlPlane.markLeasesClosedCleanly(deploymentId, shardIndex, ct, cleanList);
							for (long ep : cleanList)
								trackedEpochs.remove(ep);
						} catch (TermPreemptedException | CoordinatorClosedException stop) {
							return;
						} catch (Throwable ex) {
							nextReconcileRetryBootNanos = BootClock.bootTimeNanos() + TimeUnit.SECONDS.toNanos(5);
							logger.warn("retry Raft markLeasesClosedCleanly failed: count={}", cleanList.size(), ex);
						}
					}
					if (needGc) {
						reconcileOrphanActiveLeasesLocked(ct);
						long wm = controlPlane.gcRevokedFences(deploymentId, shardIndex, ct, fenceSlotCount);
						advanceLocalWatermark(wm);
					}
				} catch (CoordinatorClosedException | TermPreemptedException ignored) {
				} catch (Throwable ex) {
					logger.warn("Raft periodic fence GC failed for deployment={}", deploymentId, ex);
				} finally {
					rl.unlock();
					reconcilerRunning.set(false);
				}
			});
		} catch (Throwable submitEx) {
			reconcilerRunning.set(false);
			logger.warn("submit tickFenceGcForRaft failed", submitEx);
		}
	}

	public void close() {
		if (!closed.compareAndSet(false, true))
			return;
		trackedEpochs.clear();
		boolean interrupted = Thread.interrupted();
		boolean locked = false;
		try {
			// 覆盖 revokeSyncForRaft 16 次重试（~6.8s + DB I/O）窗口，避免在途写库未退出即提前关库。
			long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
			while (!locked) {
				long remainNanos = deadline - System.nanoTime();
				if (remainNanos <= 0L)
					break;
				try {
					locked = dbOpLock.writeLock().tryLock(remainNanos, TimeUnit.NANOSECONDS);
				} catch (InterruptedException ie) {
					interrupted = true;
				}
			}
			if (!locked)
				logger.warn("GlobalLeaseCoordinator.close timed out waiting for dbOpLock writeLock, proceeding with shutdown");
			LeaseControlPlaneFactory.closeQuietly(ownedDatabases);
			LeaseControlPlaneFactory.stopProvidersQuietly(ownedProviders);
		} finally {
			if (locked)
				dbOpLock.writeLock().unlock();
			if (interrupted)
				Thread.currentThread().interrupt();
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
