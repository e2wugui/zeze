package Zeze.Util;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;
import org.jspecify.annotations.Nullable;

/**
 * 含系统休眠补偿的单调时钟（等价 Linux CLOCK_BOOTTIME 语义，免疫 NTP 墙钟跳变）：
 * 以进程启动为基准偏移，返回值严格为正（从 1L 单调递增，292 年不溢出 {@link Long#MAX_VALUE}），
 * 热路径仅做一次 {@link System#nanoTime()} + 单次 volatile 读（~2ns，0 syscall）；
 * 后台低频校正线程在 Linux 上读取 {@code /proc/uptime} 捕获休眠跳过的时间并经 CAS 单调累加到偏移量。
 */
public final class BootClock {
	private static final Path LINUX_PROC_UPTIME = Path.of("/proc/uptime");
	private static final boolean IS_LINUX = System.getProperty("os.name", "").toLowerCase().contains("linux")
			&& Files.isReadable(LINUX_PROC_UPTIME);
	// 单次校正阈值：避免 /proc/uptime 厘秒精度抖动误推偏移（50ms）
	private static final long SUSPEND_DETECT_THRESHOLD_NS = 50_000_000L;

	private static final long BASE_NANO = System.nanoTime();
	private static final long BASE_PROC_BOOT_NS = readLinuxBootNanos();

	private static final AtomicLong bootOffsetNanos = new AtomicLong();
	private static volatile @Nullable LongSupplier testClock;

	private BootClock() {
	}

	/** 返回严格为正、单调前进的纳秒时间戳（起始基准 1ms，保证 bootTimeNanos 与 bootTimeMillis 均严格大于 0L）。 */
	public static long bootTimeNanos() {
		var custom = testClock;
		if (custom != null)
			return custom.getAsLong();
		return (System.nanoTime() - BASE_NANO) + bootOffsetNanos.get() + 1_000_000L;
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
		if (!IS_LINUX || BASE_PROC_BOOT_NS < 0 || testClock != null)
			return;
		long procNow = readLinuxBootNanos();
		if (procNow < 0)
			return;
		long procElapsed = procNow - BASE_PROC_BOOT_NS;
		long monoElapsed = System.nanoTime() - BASE_NANO;
		long expectedOffset = procElapsed - monoElapsed;
		while (true) {
			long cur = bootOffsetNanos.get();
			if (expectedOffset - cur <= SUSPEND_DETECT_THRESHOLD_NS)
				return;
			if (bootOffsetNanos.compareAndSet(cur, expectedOffset))
				return;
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
