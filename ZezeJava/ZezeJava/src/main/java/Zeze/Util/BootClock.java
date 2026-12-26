package Zeze.Util;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;
import org.jspecify.annotations.Nullable;

/**
 * 含系统休眠补偿的单调时钟（等价 Linux CLOCK_BOOTTIME 语义，免疫 NTP 墙钟跳变）：
 * 以进程启动为基准偏移，返回值严格为正（从 1L 单调递增，292 年不溢出 {@link Long#MAX_VALUE}）；
 * <ul>
 *     <li>非 Linux 平台：热路径仅一次 {@link System#nanoTime()}（JIT 常量折叠消除 Linux 分支）；</li>
 *     <li>Linux 稳态：热路径比较 {@link System#currentTimeMillis()} 与 {@link System#nanoTime()} 增量，
 *     无跳变时 0 syscall、不读 {@code /proc/uptime}；</li>
 *     <li>Linux 休眠恢复或墙钟跳变（差值 &gt; 100ms）：首个调用线程同步读取 {@code /proc/uptime} 校验，
 *     若确认发生 OS 休眠则零延迟推进 {@code bootOffsetNanos}；若仅为 NTP 墙钟跳变则保持偏移不变并重置基线；</li>
 *     <li>后台守护线程仍低频调用 {@link #refreshBootOffset()} 作为纵深兜底。</li>
 * </ul>
 */
public final class BootClock {
	private static final Path LINUX_PROC_UPTIME = Path.of("/proc/uptime");
	private static final boolean IS_LINUX = System.getProperty("os.name", "").toLowerCase().contains("linux")
			&& Files.isReadable(LINUX_PROC_UPTIME);
	// 单次校正阈值：避免 /proc/uptime 厘秒精度抖动误推偏移（50ms）
	static final long SUSPEND_DETECT_THRESHOLD_NS = 50_000_000L;
	// 墙钟与单调钟增量差触发同步 /proc/uptime 校验的阈值（100ms）
	static final long WALL_DRIFT_CHECK_THRESHOLD_MS = 100L;

	private static final long BASE_NANO = System.nanoTime();
	private static final @Nullable LinuxBootTracker LINUX_TRACKER = IS_LINUX
			? LinuxBootTracker.createIfAvailable(System::nanoTime, System::currentTimeMillis, BootClock::readLinuxBootNanos)
			: null;

	private static volatile @Nullable LongSupplier testClock;

	private BootClock() {
	}

	/** 返回严格为正、单调前进的纳秒时间戳（起始基准 1ms，保证 bootTimeNanos 与 bootTimeMillis 均严格大于 0L）。 */
	public static long bootTimeNanos() {
		var custom = testClock;
		if (custom != null)
			return custom.getAsLong();
		long mono = System.nanoTime();
		var tracker = LINUX_TRACKER;
		if (tracker != null)
			return tracker.bootTimeNanos(mono, System.currentTimeMillis());
		return (mono - BASE_NANO) + 1_000_000L;
	}

	/** 返回毫秒精度的单调前进时间戳（仅用于差值计算，不可与墙钟比较）。 */
	public static long bootTimeMillis() {
		return bootTimeNanos() / 1_000_000L;
	}

	/**
	 * 由守护线程低频（如每 200ms~500ms）调用：在 Linux 上对比 {@code /proc/uptime} 与
	 * {@link System#nanoTime()} 推进量，若检测到系统休眠导致单调钟滞后则经 CAS 严格单调推进 {@code bootOffsetNanos}。
	 */
	public static void refreshBootOffset() {
		var tracker = LINUX_TRACKER;
		if (tracker == null || testClock != null)
			return;
		tracker.refresh(false);
	}

	/** Linux 休眠补偿状态机（包级可见，供跨平台单元测试确定性验证休眠零延迟补偿与 NTP 跳变免疫）。 */
	static final class LinuxBootTracker {
		private final Object refreshLock = new Object();
		private final LongSupplier monoNanos;
		private final LongSupplier wallMillis;
		private final LongSupplier procBootNanos;
		private final long baseMonoNanos;
		private final long baseProcBootNanos;
		private final AtomicLong bootOffsetNanos = new AtomicLong();
		// 写入顺序严格保证：先更新 bootOffsetNanos，再更新 lastSyncMonoNanos，最后更新 lastSyncWallMillis；
		// 读端按相反顺序先读 lastSyncWallMillis 再读 lastSyncMonoNanos，由 volatile happens-before 保证可见性。
		private volatile long lastSyncMonoNanos;
		private volatile long lastSyncWallMillis;

		static @Nullable LinuxBootTracker createIfAvailable(LongSupplier monoNanos, LongSupplier wallMillis,
															LongSupplier procBootNanos) {
			long baseProc = procBootNanos.getAsLong();
			if (baseProc < 0)
				return null;
			return new LinuxBootTracker(monoNanos, wallMillis, procBootNanos, baseProc);
		}

		LinuxBootTracker(LongSupplier monoNanos, LongSupplier wallMillis,
						 LongSupplier procBootNanos, long baseProcBootNanos) {
			this.monoNanos = monoNanos;
			this.wallMillis = wallMillis;
			this.procBootNanos = procBootNanos;
			this.baseProcBootNanos = baseProcBootNanos;
			this.baseMonoNanos = monoNanos.getAsLong();
			this.lastSyncMonoNanos = this.baseMonoNanos;
			this.lastSyncWallMillis = wallMillis.getAsLong();
		}

		long bootTimeNanos(long monoNow, long wallNowMs) {
			if (hasWallDrift(monoNow, wallNowMs)) {
				refresh(true);
				monoNow = monoNanos.getAsLong();
			}
			return (monoNow - baseMonoNanos) + bootOffsetNanos.get() + 1_000_000L;
		}

		long bootTimeNanos() {
			return bootTimeNanos(monoNanos.getAsLong(), wallMillis.getAsLong());
		}

		boolean hasWallDrift(long monoNow, long wallNowMs) {
			long syncWall = lastSyncWallMillis;
			long syncMono = lastSyncMonoNanos;
			long wallElapsedMs = wallNowMs - syncWall;
			long monoElapsedMs = (monoNow - syncMono) / 1_000_000L;
			return Math.abs(wallElapsedMs - monoElapsedMs) > WALL_DRIFT_CHECK_THRESHOLD_MS;
		}

		void refresh(boolean onlyIfDrifted) {
			synchronized (refreshLock) {
				if (onlyIfDrifted && !hasWallDrift(monoNanos.getAsLong(), wallMillis.getAsLong()))
					return;
				long procNow = procBootNanos.getAsLong();
				long monoNow = monoNanos.getAsLong();
				long wallNow = wallMillis.getAsLong();
				if (procNow >= 0) {
					long procElapsed = procNow - baseProcBootNanos;
					long monoElapsed = monoNow - baseMonoNanos;
					long expectedOffset = procElapsed - monoElapsed;
					while (true) {
						long cur = bootOffsetNanos.get();
						if (expectedOffset - cur <= SUSPEND_DETECT_THRESHOLD_NS)
							break;
						if (bootOffsetNanos.compareAndSet(cur, expectedOffset))
							break;
					}
				}
				// 无论是否检测到休眠（包括纯 NTP 墙钟跳变），都重置基线，避免后续热路径反复读 /proc/uptime
				lastSyncMonoNanos = monoNow;
				lastSyncWallMillis = wallNow;
			}
		}

		long getBootOffsetNanos() {
			return bootOffsetNanos.get();
		}
	}

	private static long readLinuxBootNanos() {
		if (!IS_LINUX)
			return -1L;
		try {
			var content = Files.readString(LINUX_PROC_UPTIME, StandardCharsets.US_ASCII).trim();
			int space = content.indexOf(' ');
			var uptimeStr = space > 0 ? content.substring(0, space) : content;
			int dot = uptimeStr.indexOf('.');
			if (dot < 0)
				return Long.parseLong(uptimeStr) * 1_000_000_000L;
			long secs = Long.parseLong(uptimeStr.substring(0, dot));
			var frac = uptimeStr.substring(dot + 1);
			long scale = 1_000_000_000L;
			long nanos = 0;
			for (int i = 0; i < frac.length() && scale > 1; i++) {
				char c = frac.charAt(i);
				if (c < '0' || c > '9')
					break;
				scale /= 10;
				nanos += (c - '0') * scale;
			}
			return secs * 1_000_000_000L + nanos;
		} catch (Throwable ignored) {
			return -1L;
		}
	}

	/** 仅供测试注入可控单调时钟（纳秒）；传 null 恢复系统时钟。 */
	public static void setTestClock(@Nullable LongSupplier clockNanos) {
		testClock = clockNanos;
	}

	public static void resetTestClock() {
		testClock = null;
	}
}
