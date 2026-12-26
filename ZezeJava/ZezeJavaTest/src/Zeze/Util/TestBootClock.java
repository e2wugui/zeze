package Zeze.Util;

import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import harness.Fast;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

/**
 * {@link BootClock} Linux 休眠零延迟补偿与 NTP 墙钟跳变免疫测试：
 * <ol>
 *     <li>稳态推进时热路径不读取 {@code /proc/uptime}；</li>
 *     <li>OS 休眠恢复后首个 {@code bootTimeNanos()} 调用同步校准并立即补偿休眠时长（0ms 滞后）；</li>
 *     <li>NTP 墙钟前跳/回拨触发单次校验后不误推 {@code bootOffsetNanos}，保持单调且重回零 syscall 热路径；</li>
 *     <li>休眠与等量反向 NTP 回拨恰好抵消时，守护线程 {@code refresh(false)} 仍可兜底补齐偏移。</li>
 * </ol>
 */
@Fast
public class TestBootClock {
	@Test
	public void testLinuxBootTrackerSuspendZeroLagAndNtpImmunity() {
		var monoNs = new AtomicLong(1_000_000_000L);
		var wallMs = new AtomicLong(1_700_000_000_000L);
		var procBootNs = new AtomicLong(500_000_000_000L);
		var procReads = new AtomicInteger();

		var tracker = BootClock.LinuxBootTracker.createIfAvailable(
				monoNs::get,
				wallMs::get,
				() -> {
					procReads.incrementAndGet();
					return procBootNs.get();
				});
		Assertions.assertNotNull(tracker);
		Assertions.assertEquals(1, procReads.get(), "Initialization reads /proc/uptime once");

		// 1. 稳态推进：mono/wall/proc 同步前进，不触发 /proc/uptime 读取
		long t0 = tracker.bootTimeNanos();
		for (int i = 0; i < 10; i++) {
			monoNs.addAndGet(TimeUnit.MILLISECONDS.toNanos(50));
			wallMs.addAndGet(50);
			procBootNs.addAndGet(TimeUnit.MILLISECONDS.toNanos(50));
			long t = tracker.bootTimeNanos();
			Assertions.assertTrue(t > t0);
			t0 = t;
		}
		Assertions.assertEquals(1, procReads.get(), "Steady state must stay on zero-syscall fast path");
		Assertions.assertEquals(0L, tracker.getBootOffsetNanos());

		// 2. 模拟 OS 休眠 10 秒：wall 与 /proc/uptime 前进 10s，CLOCK_MONOTONIC 停滞
		long suspendNs = TimeUnit.SECONDS.toNanos(10);
		wallMs.addAndGet(10_000L);
		procBootNs.addAndGet(suspendNs);
		long afterSuspend = tracker.bootTimeNanos();
		Assertions.assertEquals(t0 + suspendNs, afterSuspend,
				"First bootTimeNanos() after OS resume must immediately include full suspend duration (0ms lag)");
		Assertions.assertEquals(suspendNs, tracker.getBootOffsetNanos());
		Assertions.assertEquals(2, procReads.get(), "Resume triggers exactly one /proc/uptime sync");

		// 恢复后再次稳态调用不再反复读 /proc/uptime
		monoNs.addAndGet(TimeUnit.MILLISECONDS.toNanos(20));
		wallMs.addAndGet(20);
		procBootNs.addAndGet(TimeUnit.MILLISECONDS.toNanos(20));
		Assertions.assertEquals(afterSuspend + TimeUnit.MILLISECONDS.toNanos(20), tracker.bootTimeNanos());
		Assertions.assertEquals(2, procReads.get());

		// 3. 模拟 NTP 墙钟向前跳变 +60s（未休眠，mono/proc 不变）：不推进 bootOffsetNanos，且重置基线
		long beforeNtpForward = tracker.bootTimeNanos();
		wallMs.addAndGet(60_000L);
		long afterNtpForward = tracker.bootTimeNanos();
		Assertions.assertEquals(beforeNtpForward, afterNtpForward,
				"NTP forward step must NOT advance bootOffsetNanos");
		Assertions.assertEquals(suspendNs, tracker.getBootOffsetNanos());
		Assertions.assertEquals(3, procReads.get());
		// 后续稳态调用不再触发读 /proc/uptime
		Assertions.assertEquals(beforeNtpForward, tracker.bootTimeNanos());
		Assertions.assertEquals(3, procReads.get());

		// 4. 模拟 NTP 墙钟向后回拨 -60s（未休眠）：不改变 bootOffsetNanos，严格单调
		wallMs.addAndGet(-60_000L);
		long afterNtpBackward = tracker.bootTimeNanos();
		Assertions.assertEquals(beforeNtpForward, afterNtpBackward,
				"NTP backward step must NOT change bootOffsetNanos or break monotonicity");
		Assertions.assertEquals(4, procReads.get());
		Assertions.assertEquals(beforeNtpForward, tracker.bootTimeNanos());
		Assertions.assertEquals(4, procReads.get());

		// 5. 模拟休眠 5s 同时恰好被 NTP 反向回拨 5s 掩盖：后台守护 refresh(false) 仍兜底补齐
		long maskedSuspendNs = TimeUnit.SECONDS.toNanos(5);
		procBootNs.addAndGet(maskedSuspendNs);
		// wall 未变（+5s 休眠被 -5s NTP 抵消），热路径无漂移；守护显式 refresh(false) 必须补齐
		tracker.refresh(false);
		Assertions.assertEquals(suspendNs + maskedSuspendNs, tracker.getBootOffsetNanos());
		Assertions.assertEquals(beforeNtpForward + maskedSuspendNs, tracker.bootTimeNanos());
	}
}
