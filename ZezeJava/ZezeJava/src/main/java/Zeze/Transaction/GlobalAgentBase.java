package Zeze.Transaction;

import java.util.concurrent.locks.ReentrantLock;
import Zeze.Application;
import Zeze.Services.AchillesHeelConfig;

/**
 * GlobalCacheManager 代理基类（范式 D · gcm-direct）：
 * 维护 activeTime、AchillesHeel 配置与单调租约/栅栏钩子。
 */
public abstract class GlobalAgentBase extends ReentrantLock {
	public final Application zeze;
	// IO 线程 initialize() 写入、daemon/业务线程无锁读取，须 volatile 保证可见性。
	private volatile AchillesHeelConfig config = new AchillesHeelConfig(1500, 10000, 60 * 1000);
	private volatile long activeTime = System.currentTimeMillis();
	protected int globalCacheManagerHashIndex;

	public GlobalAgentBase(Application zeze) {
		this.zeze = zeze;
	}

	public final AchillesHeelConfig getConfig() {
		return config;
	}

	public final long getActiveTime() {
		return activeTime;
	}

	public final void setActiveTime(long value) {
		activeTime = value;
	}

	/** 当前分片是否已完成 Login 并绑定范式 D 租约。 */
	public boolean isLeaseEnabled() {
		return false;
	}

	/** 当前分片租约是否处于需要守护巡检的活跃/排空态（ACTIVE / DRAINING）。 */
	public boolean isLeaseActiveOrDraining() {
		return false;
	}

	public long getLeaseDeadlineBootNanos() {
		return Long.MAX_VALUE;
	}

	public long getLastConfirmedSendBootNanos() {
		return 0L;
	}

	public long getLeaseDurationNanos() {
		return 0L;
	}

	public long getLeaseElapsedMillis() {
		return Math.max(0L, System.currentTimeMillis() - activeTime);
	}

	/** 返回用于外部 Daemon 汇报的活跃时刻（毫秒）：真实范式 D 代理基于 BootClock + 启动锚定基准免疫 NTP 跳变。 */
	public long getReportedActiveTimeMillis(long bootToWallBaseMs) {
		return Math.max(1L, System.currentTimeMillis() - getLeaseElapsedMillis());
	}

	public int getLeaseDaemonTimeoutMs() {
		return config.serverDaemonTimeout;
	}

	public int getLeaseKillTimeoutMs() {
		return config.serverKillTimeout;
	}

	public boolean tryMarkSoftProtectTriggered() {
		return false;
	}

	public String getDeploymentId() {
		return "default";
	}

	public long getPermissionEpoch() {
		return 0L;
	}

	public LeaseFence.SlotTokenPool requireSlotTokenPool() {
		throw new UnsupportedOperationException("Lease SlotTokenPool not supported on " + getClass().getSimpleName());
	}

	public void markTaintedAndHalt(String reason) {
		zeze.haltNow(44002, reason);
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
