package Zeze.Transaction;

import Zeze.Application;
import Zeze.Services.GlobalLeaseCoordinator;
import Zeze.Util.BootClock;

/**
 * 多分片 GlobalCoordinator 集群级范式 D 读租约摘要守卫（供 {@link GlobalAgent} 与
 * {@link Zeze.Services.GlobalCoordinatorWithRaftAgent} 共享）：
 * 维护 ~2ns 无锁热路径门禁 {@code minLeaseDeadlineBootNanos}、污点态与停服释放态。
 */
public final class ClusterLeaseGuard {
	private final Object lock = new Object();
	private final String logPrefix;
	private volatile boolean anyTainted;
	private volatile boolean anyReleased;
	private volatile boolean started;
	private volatile long minLeaseDeadlineBootNanos = Long.MAX_VALUE;

	public ClusterLeaseGuard(String logPrefix) {
		this.logPrefix = logPrefix;
	}

	public void markStarted() {
		started = true;
	}

	public void markTainted() {
		synchronized (lock) {
			anyTainted = true;
			minLeaseDeadlineBootNanos = Long.MIN_VALUE;
		}
	}

	public void markReleased() {
		synchronized (lock) {
			anyReleased = true;
		}
	}

	public void recompute(GlobalAgentBase[] agents) {
		synchronized (lock) {
			boolean tainted = anyTainted;
			boolean released = anyReleased;
			long minDeadline = Long.MAX_VALUE;
			for (var a : agents) {
				var st = a.getLeaseState();
				if (st == GlobalAgent.LeaseState.TAINTED_HALT)
					tainted = true;
				else if (st == GlobalAgent.LeaseState.RELEASED)
					released = true;
				else if (st == GlobalAgent.LeaseState.ACTIVE || st == GlobalAgent.LeaseState.DRAINING)
					minDeadline = Math.min(minDeadline, a.getLeaseDeadlineBootNanos());
			}
			anyReleased = released;
			if (tainted) {
				anyTainted = true;
				minLeaseDeadlineBootNanos = Long.MIN_VALUE;
			} else {
				minLeaseDeadlineBootNanos = minDeadline;
			}
		}
	}

	public boolean isAnyTainted() {
		return anyTainted;
	}

	public long getMinLeaseDeadlineBootNanos() {
		return minLeaseDeadlineBootNanos;
	}

	public void assertAllLeasesValidOrHalt(Application zeze, GlobalAgentBase[] agents) {
		assertAllLeasesNotTaintedOrExpiredOrHalt(zeze, agents);
		if (anyReleased)
			throw new IllegalStateException(logPrefix + " lease released during shutdown");
	}

	public void assertAllLeasesNotTaintedOrExpiredOrHalt(Application zeze, GlobalAgentBase[] agents) {
		long minDeadline = minLeaseDeadlineBootNanos;
		if (minDeadline == Long.MAX_VALUE) {
			if (anyTainted)
				zeze.haltNow(44001, logPrefix + " lease tainted");
			if (started && !anyReleased && agents.length > 0
					&& !GlobalLeaseCoordinator.isUnsafeDebugLeaseDisabled()) {
				zeze.haltNow(44001, logPrefix + " started without active Paradigm-D lease");
			}
			return;
		}
		if (minDeadline == Long.MIN_VALUE) {
			zeze.haltNow(44001, logPrefix + " lease tainted");
			return;
		}
		if (BootClock.bootTimeNanos() >= minDeadline
				&& !GlobalLeaseCoordinator.isUnsafeDebugLeaseDisabled() && confirmExpiry(agents)) {
			markAllTaintedAndHalt(zeze, agents, logPrefix + " read lease expired");
		}
	}

	// 续租先在分片锁内更新截止时间，再发布集群摘要。旧摘要只触发复核，不能据此直接熔断。
	// 不持有摘要锁获取分片锁，避免与 markTaintedStateLocked 的锁序相反。
	private boolean confirmExpiry(GlobalAgentBase[] agents) {
		for (;;) {
			long now = BootClock.bootTimeNanos();
			for (var agent : agents) {
				if (now < agent.getLeaseDeadlineBootNanos())
					continue;
				agent.lock();
				try {
					if (agent.isLeaseActiveOrDraining() && agent.isExpiredLocked(BootClock.bootTimeNanos())) {
						agent.markTaintedStateLocked();
						return true;
					}
				} finally {
					agent.unlock();
				}
			}
			recompute(agents);
			long deadline = minLeaseDeadlineBootNanos;
			if (deadline == Long.MIN_VALUE)
				return true;
			if (BootClock.bootTimeNanos() < deadline)
				return false;
		}
	}

	public void markAllTaintedAndHalt(Application zeze, GlobalAgentBase[] agents, String reason) {
		markTainted();
		for (var a : agents)
			a.markTaintedNoHalt();
		zeze.haltNow(44002, reason);
	}

	/** 停服前全分片过期预检：先汇总全部活跃分片最新截止线，任一分片已过期或污点则全片置污点，阻止兄弟分片 NormalClose 与 clearInUse。 */
	public void taintAllIfExpiredBeforeStop(GlobalAgentBase[] agents) {
		recompute(agents);
		long minDeadline = minLeaseDeadlineBootNanos;
		boolean clusterExpiredOrTainted = anyTainted || minDeadline == Long.MIN_VALUE
				|| (minDeadline != Long.MAX_VALUE && !GlobalLeaseCoordinator.isUnsafeDebugLeaseDisabled()
				&& BootClock.bootTimeNanos() >= minDeadline && confirmExpiry(agents));
		if (clusterExpiredOrTainted) {
			markTainted();
			for (var a : agents)
				a.markTaintedNoHalt();
		}
	}
}
