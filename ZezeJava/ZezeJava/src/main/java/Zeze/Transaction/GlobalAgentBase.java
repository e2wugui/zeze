package Zeze.Transaction;

import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantLock;
import Zeze.Application;
import Zeze.Services.AchillesHeelConfig;
import Zeze.Services.GlobalLeaseCoordinator;
import Zeze.Util.BootClock;
import org.jspecify.annotations.Nullable;

/**
 * GlobalCoordinator 代理基类（纯范式 D · global-direct）：
 * 统一维护单分片的 AchillesHeel 配置、单调读租约与槽位栅栏状态机，
 * 供普通 {@link GlobalAgent.Agent} 与 Raft {@link Zeze.Services.GlobalCoordinatorWithRaftAgent.RaftAgent} 共享。
 */
public abstract class GlobalAgentBase extends ReentrantLock {
	protected static final long LEASE_RENEW_COALESCE_NANOS = TimeUnit.MILLISECONDS.toNanos(250);

	public final Application zeze;
	// IO 线程 initialize() 写入、daemon/业务线程无锁读取，须 volatile 保证可见性。
	private volatile AchillesHeelConfig config = new AchillesHeelConfig(1500, 10000, 60 * 1000);
	protected int globalCoordinatorHashIndex;

	protected final AtomicLong loginTimes = new AtomicLong();
	protected volatile boolean activeClose;
	protected volatile long lastErrorTime;

	// 范式 D 读租约与槽位栅栏状态
	protected volatile GlobalAgent.LeaseState leaseState = GlobalAgent.LeaseState.UNBOUND;
	protected volatile long permissionEpoch;
	protected volatile String deploymentId = "default";
	protected volatile int leaseDurationMs = AchillesHeelConfig.DEFAULT_LEASE_DURATION_MS;
	protected volatile long leaseDurationNanos = TimeUnit.MILLISECONDS.toNanos(AchillesHeelConfig.DEFAULT_LEASE_DURATION_MS);
	protected volatile long lastConfirmedSendBootNanos;
	protected volatile long leaseDeadlineBootNanos = Long.MAX_VALUE;
	protected volatile LeaseFence.@Nullable SlotTokenPool slotTokenPool;
	protected final AtomicBoolean softProtectTriggered = new AtomicBoolean();

	public GlobalAgentBase(Application zeze) {
		this.zeze = zeze;
	}

	public final AchillesHeelConfig getConfig() {
		return config;
	}

	public final AtomicLong getLoginTimes() {
		return loginTimes;
	}

	public final int getGlobalCoordinatorHashIndex() {
		return globalCoordinatorHashIndex;
	}

	public final GlobalAgent.LeaseState getLeaseState() {
		return leaseState;
	}

	/** 当前分片是否已完成首次 Login 绑定。 */
	public boolean isLeaseBound() {
		return leaseState != GlobalAgent.LeaseState.UNBOUND;
	}

	/** 当前分片租约是否处于需要守护巡检的活跃/排空态（ACTIVE / DRAINING）。 */
	public boolean isLeaseActiveOrDraining() {
		var s = leaseState;
		return s == GlobalAgent.LeaseState.ACTIVE || s == GlobalAgent.LeaseState.DRAINING;
	}

	public long getLeaseDeadlineBootNanos() {
		return leaseDeadlineBootNanos;
	}

	public long getLastConfirmedSendBootNanos() {
		return lastConfirmedSendBootNanos;
	}

	public int getLeaseDurationMs() {
		return leaseDurationMs;
	}

	public long getLeaseDurationNanos() {
		return leaseDurationNanos;
	}

	public long getLeaseElapsedMillis() {
		long last = lastConfirmedSendBootNanos;
		if (last == 0L)
			return 0L;
		return Math.max(0L, TimeUnit.NANOSECONDS.toMillis(BootClock.bootTimeNanos() - last));
	}

	/** 返回用于外部 Daemon 汇报的活跃时刻（毫秒）：基于 BootClock + 启动锚定基准免疫 NTP 跳变。 */
	public long getReportedActiveTimeMillis(long bootToWallBaseMs) {
		long last = lastConfirmedSendBootNanos;
		if (last > 0L)
			return Math.max(1L, bootToWallBaseMs + TimeUnit.NANOSECONDS.toMillis(last));
		return Math.max(1L, bootToWallBaseMs + BootClock.bootTimeMillis());
	}

	public int getLeaseDaemonTimeoutMs() {
		return Math.min(AchillesHeelConfig.DEFAULT_SOFT_PROTECT_IDLE_MS, leaseDurationMs / 2);
	}

	public int getLeaseKillTimeoutMs() {
		return leaseDurationMs + Math.min(3_000, Math.max(500, leaseDurationMs / 10));
	}

	public boolean tryMarkSoftProtectTriggered() {
		return isLeaseActiveOrDraining() && softProtectTriggered.compareAndSet(false, true);
	}

	public String getDeploymentId() {
		return deploymentId;
	}

	public long getPermissionEpoch() {
		return permissionEpoch;
	}

	public LeaseFence.SlotTokenPool requireSlotTokenPool() {
		var pool = slotTokenPool;
		if (pool == null) {
			throw new IllegalStateException(
					leaseLogPrefix() + " Lease SlotTokenPool not initialized for shard=" + globalCoordinatorHashIndex);
		}
		return pool;
	}

	protected String leaseLogPrefix() {
		return "GlobalCoordinator";
	}

	protected void onSummaryTainted() {
	}

	protected void onSummaryRecompute() {
	}

	protected final void initBoundLeaseLocked(long epoch, String deployId, int durationMs, int fenceSlots,
											  long sendBootNanos) {
		int durMs = durationMs > 0 ? durationMs : AchillesHeelConfig.DEFAULT_LEASE_DURATION_MS;
		int slots = fenceSlots > 0 ? fenceSlots : LeaseFence.DEFAULT_SLOT_COUNT;
		permissionEpoch = epoch;
		deploymentId = deployId.isEmpty() ? "default" : deployId;
		leaseDurationMs = durMs;
		leaseDurationNanos = TimeUnit.MILLISECONDS.toNanos(durMs);
		slotTokenPool = new LeaseFence.SlotTokenPool(slots);
		lastConfirmedSendBootNanos = sendBootNanos;
		leaseDeadlineBootNanos = sendBootNanos + leaseDurationNanos;
		softProtectTriggered.set(false);
		clearFastFail();
		leaseState = GlobalAgent.LeaseState.ACTIVE;
		loginTimes.incrementAndGet();
	}

	protected final void renewLeaseLocked(long sendBootNanos) {
		if (sendBootNanos > lastConfirmedSendBootNanos)
			lastConfirmedSendBootNanos = sendBootNanos;
		long candidateDeadline = sendBootNanos + leaseDurationNanos;
		if (candidateDeadline > leaseDeadlineBootNanos || leaseDeadlineBootNanos == Long.MAX_VALUE)
			leaseDeadlineBootNanos = candidateDeadline;
		softProtectTriggered.set(false);
		clearFastFail();
	}

	protected final boolean isExpiredLocked(long nowBootNanos) {
		if (GlobalLeaseCoordinator.isUnsafeDebugLeaseDisabled())
			return false;
		return nowBootNanos >= leaseDeadlineBootNanos;
	}

	protected final boolean canCoalesceLeaseRenew(long sendBootNanos) {
		long nowBoot = BootClock.bootTimeNanos();
		long curDeadline = leaseDeadlineBootNanos;
		long dur = leaseDurationNanos;
		var s = leaseState;
		long coalesceWindow = dur > 0L ? Math.min(LEASE_RENEW_COALESCE_NANOS, dur >>> 2) : LEASE_RENEW_COALESCE_NANOS;
		return curDeadline != Long.MAX_VALUE
				&& curDeadline != Long.MIN_VALUE
				&& lastErrorTime == 0L
				&& !softProtectTriggered.get()
				&& curDeadline - nowBoot > (dur >>> 1)
				&& (s == GlobalAgent.LeaseState.ACTIVE || s == GlobalAgent.LeaseState.DRAINING)
				&& sendBootNanos - lastConfirmedSendBootNanos < coalesceWindow;
	}

	protected final void markTaintedStateLocked() {
		leaseState = GlobalAgent.LeaseState.TAINTED_HALT;
		leaseDeadlineBootNanos = Long.MIN_VALUE;
		onSummaryTainted();
	}

	public final void markTaintedNoHalt() {
		lock();
		try {
			markTaintedStateLocked();
		} finally {
			unlock();
		}
	}

	public static boolean isInterruptedThrowable(Throwable e) {
		return e instanceof InterruptedException || e.getCause() instanceof InterruptedException;
	}

	public final void assertLeaseValidOrHalt() {
		var s = leaseState;
		if (s == GlobalAgent.LeaseState.TAINTED_HALT || zeze.isHalted()) {
			zeze.haltNow(44001, leaseLogPrefix() + " lease tainted on shard=" + globalCoordinatorHashIndex);
			return;
		}
		if (s == GlobalAgent.LeaseState.RELEASED)
			throw new IllegalStateException(
					leaseLogPrefix() + " lease released during shutdown on shard=" + globalCoordinatorHashIndex);
		if ((s == GlobalAgent.LeaseState.ACTIVE || s == GlobalAgent.LeaseState.DRAINING)
				&& !GlobalLeaseCoordinator.isUnsafeDebugLeaseDisabled()
				&& BootClock.bootTimeNanos() >= leaseDeadlineBootNanos) {
			markTaintedAndHalt(leaseLogPrefix() + " read lease expired on shard=" + globalCoordinatorHashIndex);
		}
	}

	public void markTaintedAndHalt(String reason) {
		markTaintedNoHalt();
		zeze.haltNow(44002, reason);
	}

	public final void beginDraining() {
		lock();
		try {
			if (leaseState == GlobalAgent.LeaseState.ACTIVE)
				leaseState = GlobalAgent.LeaseState.DRAINING;
		} finally {
			unlock();
		}
	}

	public final void markReleased() {
		lock();
		try {
			if (leaseState != GlobalAgent.LeaseState.TAINTED_HALT) {
				leaseState = GlobalAgent.LeaseState.RELEASED;
				leaseDeadlineBootNanos = Long.MAX_VALUE;
			}
		} finally {
			unlock();
		}
		onSummaryRecompute();
	}

	protected final boolean isCloseBlockedByLeaseState(boolean anySummaryTainted, long minLeaseDeadlineBootNanos) {
		var s = leaseState;
		if (s == GlobalAgent.LeaseState.TAINTED_HALT
				|| s == GlobalAgent.LeaseState.RELEASED
				|| anySummaryTainted
				|| minLeaseDeadlineBootNanos == Long.MIN_VALUE
				|| zeze.isHalted()
				|| zeze.isFatalStopping()) {
			return true;
		}
		if (GlobalLeaseCoordinator.isUnsafeDebugLeaseDisabled())
			return false;
		long nowBoot = BootClock.bootTimeNanos();
		if (minLeaseDeadlineBootNanos != Long.MAX_VALUE && nowBoot >= minLeaseDeadlineBootNanos)
			return true;
		return leaseDeadlineBootNanos != Long.MAX_VALUE && nowBoot >= leaseDeadlineBootNanos;
	}

	protected final int computeKeepAliveTimeoutMs() {
		return Math.min(config.keepAliveTimeout, Math.max(500, leaseDurationMs / 6));
	}

	public final void setFastFail() {
		var now = BootClock.bootTimeMillis();
		long last = lastErrorTime;
		if (last == 0L || now - last > config.serverFastErrorPeriod)
			lastErrorTime = now;
	}

	protected final void clearFastFail() {
		lastErrorTime = 0L;
	}

	protected final boolean isInFastFailPeriod() {
		long last = lastErrorTime;
		return last != 0L && BootClock.bootTimeMillis() - last < config.serverFastErrorPeriod;
	}

	public final void initialize(int maxNetPing, int serverProcessTime, int serverReleaseTimeout) {
		config = new AchillesHeelConfig(maxNetPing, serverProcessTime, serverReleaseTimeout);
		// Login 应答可能到达于停机卸载 daemon 之后。
		var daemon = zeze.getAchillesHeelDaemon();
		if (daemon != null)
			daemon.onInitialize(this);
	}

	public abstract void keepAlive();
}
