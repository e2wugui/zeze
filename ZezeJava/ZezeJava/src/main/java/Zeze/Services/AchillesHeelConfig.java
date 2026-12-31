package Zeze.Services;

/**
 * 全局缓存管理的"阿基里斯之踵"超时配置：由maxNetPing与serverProcessTime推导
 * 守护超时、Release超时、rpc超时与fast-fail窗口等一组相关时限。
 */
public class AchillesHeelConfig {
	// reconnect 这个为静态常量，仅由Server端使用。
	// Zeze.Transaction.GlobalAgent明确使用了这个常量，会覆盖网络配置。
	// Zeze.Services.GlobalCoordinatorWithRaft由于使用Raft，网络由Raft管理。没有明确使用这个设置，但是默认也是1000ms。
	// 所以如果raft.agent的网络配置的重连时间太长，那相当于只要网络断开，最后都会引起Release操作，而没有尝试重连。不会造成致命问题。
	public static final int reconnectTimer = 1000;
	/** 范式 D 默认本地单调读租约时长（30 秒）。 */
	public static final int DEFAULT_LEASE_DURATION_MS = 30_000;
	/** 空闲心跳间隔下限。最短租约给首次心跳、调度及确认留出五个间隔。 */
	public static final int MIN_LEASE_KEEP_ALIVE_IDLE_MS = 100;
	public static final int MIN_LEASE_DURATION_MS = 5 * MIN_LEASE_KEEP_ALIVE_IDLE_MS;
	private static final int MAX_KILL_GRACE_MS = 3_000;
	/** 外部 Daemon 协议用有符号 int 传输租期加宽限时间。 */
	public static final int MAX_LEASE_DURATION_MS = Integer.MAX_VALUE - MAX_KILL_GRACE_MS;
	/** 范式 D 外部 Daemon 强杀兜底阈值（33 秒）。 */
	public static final int DEFAULT_LEASE_KILL_MS = 33_000;
	/** 默认 40 秒回收，配合 30 秒读租约为非 Raft GlobalCoordinator 留出 5 秒 Leader 授权窗口。 */
	public static final int DEFAULT_GLOBAL_LEASE_RECLAIM_MS = 40_000;
	/** 范式 D 失联软保护阈值（10 秒，提前触发 Checkpoint 压低 RPO）。 */
	public static final int DEFAULT_SOFT_PROTECT_IDLE_MS = 10_000;
	/** 范式 D 短心跳周期（3 秒）。 */
	public static final int DEFAULT_LEASE_KEEP_ALIVE_IDLE_MS = 3_000;

	// 心跳保活
	public final int serverKeepAliveIdleTimeout;

	// 看门狗与释放超时（核心时限）
	public final int serverDaemonTimeout;
	public final int serverReleaseTimeout;
	// 外部强杀空闲上限：相对 GlobalCoordinator 超时预留一个扫描周期
	public final int serverKillTimeout;
	public final int globalDaemonTimeout;

	// RPC 超时
	public final int reduceTimeout;
	public final int acquireTimeout;
	public final int keepAliveTimeout;

	public final int serverFastErrorPeriod;
	public final int globalForbidPeriod;

	public final int loginTimeout;

	public static int leaseKillTimeoutMs(int leaseDurationMs) {
		int grace = Math.min(MAX_KILL_GRACE_MS, Math.max(500, leaseDurationMs / 10));
		return Math.addExact(leaseDurationMs, grace);
	}

	public AchillesHeelConfig(int maxNetPing, int serverProcessTime, int serverReleaseTimeout) {
		serverKeepAliveIdleTimeout = maxNetPing;
		serverDaemonTimeout = reconnectTimer * 8;
		this.serverReleaseTimeout = serverReleaseTimeout;
		serverKillTimeout = Math.addExact(serverDaemonTimeout, serverReleaseTimeout) - 1000;
		globalDaemonTimeout = serverDaemonTimeout + this.serverReleaseTimeout + maxNetPing * 2 + 1000;

		reduceTimeout = maxNetPing + serverProcessTime;
		acquireTimeout = reduceTimeout + maxNetPing;
		keepAliveTimeout = maxNetPing;

		serverFastErrorPeriod = serverDaemonTimeout / 2;
		globalForbidPeriod = serverDaemonTimeout / 2;

		loginTimeout = acquireTimeout;
	}
}
