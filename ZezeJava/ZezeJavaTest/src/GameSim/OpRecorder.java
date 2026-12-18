package GameSim;

import java.util.Objects;
import org.jspecify.annotations.Nullable;
import java.util.Arrays;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 每操作类型延迟/计数采集：玩家线程写自己的缓冲（线程封闭无锁），窗口翻转轮换缓冲，
 * 收割时合并排序出分位。延迟单位微秒（32 位上限 ~70 分钟，远超任何单事务耗时）。
 *
 * <p>玩家和心跳事务先发布在途窗口并复读窗口号。收割前关窗，再等各写者退出旧窗口。
 * 邮件和补偿使用不同的系统操作槽，收割前单独等待对应任务完成。
 */
public final class OpRecorder {
	public static final int OP_COUNT = OpType.values().length;

	/** 事务类型=玩家可见操作类型（rank/exp 合并在 loot 事务内，不单列） */
	public enum OpType {
		login, logout, heartbeat, hbScan, loot, usePotion, equipChange, equip, sellShop,
		trade, mailSend, mailClaim, mailFanout, friendQuery, bulkReward, timeline
	}

	// per-线程 per-窗口槽 per-op 缓冲（窗口奇偶双缓冲）：[slot][op] -> 样本数组
	private final long[][][] samples = new long[2][OP_COUNT][];
	private final int[][] lens = new int[2][OP_COUNT];

	private volatile int activeWindow;
	final AtomicLong[] errors = new AtomicLong[OP_COUNT];

	private static OpRecorder @Nullable [] all;

	/** players 个玩家槽 + 1 个系统槽（hbScan/mailFanout 等非玩家线程操作） */
	public static void init(int players) {
		all = new OpRecorder[players + 1];
	}

	public static OpRecorder create(int playerIndex) {
		var r = new OpRecorder();
		Objects.requireNonNull(all)[playerIndex] = r;
		return r;
	}

	public static OpRecorder createSystem() {
		var r = new OpRecorder();
		Objects.requireNonNull(all)[all.length - 1] = r;
		return r;
	}

	private OpRecorder() {
		for (int op = 0; op < OP_COUNT; op++) {
			errors[op] = new AtomicLong();
		}
	}

	/** 记录一次操作：windowId=world 当前窗口（0=非测量段，不进入统计） */
	public void record(OpType op, int windowId, long startNanos) {
		if (windowId <= 0)
			return;
		int slot = windowId & 1; // 窗口奇偶双缓冲：槽位由窗口号直接派生（旧槽由 harness 收割后清零）
		int opIdx = op.ordinal();
		long us = (System.nanoTime() - startNanos) / 1000;
		long[] buf = samples[slot][opIdx];
		if (buf == null) {
			buf = new long[256];
			samples[slot][opIdx] = buf;
		}
		int len = lens[slot][opIdx]++; // 仅本线程写本对象，线程封闭
		if (len >= buf.length) {
			samples[slot][opIdx] = buf = Arrays.copyOf(buf, buf.length * 2);
		}
		buf[len] = us;
	}

	public void error(OpType op) {
		errors[op.ordinal()].incrementAndGet();
	}

	public static final class OpStats {
		public final long count;
		public final double mean, p50, p95, p99, max; // 微秒

		OpStats(long[] xs) {
			count = xs.length;
			if (count == 0) {
				mean = p50 = p95 = p99 = max = 0;
				return;
			}
			Arrays.sort(xs);
			double sum = 0;
			for (long x : xs)
				sum += x;
			mean = sum / count;
			p50 = xs[(int)(count * 50 / 100)];
			p95 = xs[Math.min((int)(count * 95 / 100), (int)count - 1)];
			p99 = xs[Math.min((int)(count * 99 / 100), (int)count - 1)];
			max = xs[(int)count - 1];
		}
	}

	/** 收割指定窗口（slot=windowId&1）的所有 op 样本；收割后该槽清零复用 */
	public static OpStats[] harvest(int windowId) {
		int slot = windowId & 1;
		var stats = new OpStats[OP_COUNT];
		for (int op = 0; op < OP_COUNT; op++) {
			int total = 0;
			long[] merged = new long[0];
			for (OpRecorder r : Objects.requireNonNull(all)) {
				long[] buf = r.samples[slot][op];
				int len = r.lens[slot][op];
				if (buf == null || len == 0)
					continue;
				if (total + len > merged.length)
					merged = Arrays.copyOf(merged, Math.max(merged.length * 2, total + len));
				System.arraycopy(buf, 0, merged, total, len);
				total += len;
			}
			stats[op] = new OpStats(Arrays.copyOf(merged, total));
		}
		for (OpRecorder r : Objects.requireNonNull(all))
			Arrays.fill(r.lens[slot], 0);
		return stats;
	}

	int begin(GameWorld world) {
		int id;
		do {
			id = world.windowId;
			activeWindow = id;
		} while (world.windowId != id);
		return id;
	}

	void end() {
		activeWindow = 0;
	}

	static void awaitDrained(int id) throws InterruptedException {
		long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
		for (OpRecorder recorder : Objects.requireNonNull(all)) {
			while (recorder.activeWindow == id) {
				if (System.nanoTime() >= deadline)
					throw new AssertionError("窗口 " + id + " 仍有事务未完成");
				Thread.sleep(1);
			}
		}
	}

	public static long[] errorTotals() {
		var out = new long[OP_COUNT];
		for (int op = 0; op < OP_COUNT; op++) {
			long sum = 0;
			for (OpRecorder r : Objects.requireNonNull(all))
				sum += r.errors[op].get();
			out[op] = sum;
		}
		return out;
	}
}
