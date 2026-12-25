package GameSim;

import java.util.Arrays;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import org.jspecify.annotations.Nullable;

/**
 * Per-op layered latency and redo recorder (thread-confined per virtual player + system slot).
 * Tracks three latency layers per operation:
 * <ul>
 *   <li>{@code e2e_us}: client send (or local initiation) to response received</li>
 *   <li>{@code dispatchWait_us}: server network decode to Procedure start (TaskOneByOneByKey queue wait)</li>
 *   <li>{@code proc_us}: Procedure execution time (including retries)</li>
 * </ul>
 */
public final class OpRecorder {
	public static final int OP_COUNT = OpType.values().length;

	public enum OpType {
		// Lifecycle
		login, logout, heartbeat, hbScan,
		// Single-role writes (~65%)
		loot, questProgress, bagEnhance, usePotion, sellShop, mailClaim,
		// Shared-row Zipf conflict (~15%)
		guildSignDonate, guildWarehouse, auctionList, auctionBuy, trade,
		// Queries (~20%)
		rolePanelQuery, auctionBrowse, rankQuery, friendQuery, guildQuery,
		// System / async
		worldBossSpike, auctionExpire, buffExpire
	}

	private final long[][][] e2eSamples = new long[2][OP_COUNT][];
	private final long[][][] dispatchSamples = new long[2][OP_COUNT][];
	private final long[][][] procSamples = new long[2][OP_COUNT][];
	private final int[][] lens = new int[2][OP_COUNT];
	private final long[][] redos = new long[2][OP_COUNT];

	private volatile int activeWindow;
	final AtomicLong[] errors = new AtomicLong[OP_COUNT];

	private static OpRecorder @Nullable [] all;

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
		for (int op = 0; op < OP_COUNT; op++)
			errors[op] = new AtomicLong();
	}

	public void record(OpType op, int windowId, long e2eUs, long dispatchWaitUs, long procUs, int redoCount) {
		if (windowId <= 0)
			return;
		int slot = windowId & 1;
		int opIdx = op.ordinal();
		int len = lens[slot][opIdx]++;
		e2eSamples[slot][opIdx] = append(e2eSamples[slot][opIdx], len, e2eUs);
		dispatchSamples[slot][opIdx] = append(dispatchSamples[slot][opIdx], len, dispatchWaitUs);
		procSamples[slot][opIdx] = append(procSamples[slot][opIdx], len, procUs);
		if (redoCount > 0)
			redos[slot][opIdx] += redoCount;
	}

	public void recordLocal(OpType op, int windowId, long startNanos, int redoCount) {
		if (windowId <= 0)
			return;
		long us = Math.max(0L, (System.nanoTime() - startNanos) / 1000L);
		record(op, windowId, us, 0L, us, redoCount);
	}

	private static long[] append(long @Nullable [] buf, int len, long value) {
		if (buf == null)
			buf = new long[128];
		else if (len >= buf.length)
			buf = Arrays.copyOf(buf, buf.length * 2);
		buf[len] = value;
		return buf;
	}

	public void error(OpType op) {
		errors[op.ordinal()].incrementAndGet();
	}

	public static final class Dist {
		public final long count;
		public final double mean, p50, p95, p99, max;

		Dist(long[] xs) {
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

	public static final class OpStats {
		public final long count;
		public final long redoCount;
		public final Dist e2e;
		public final Dist dispatchWait;
		public final Dist proc;

		OpStats(long[] e2eArr, long[] dispatchArr, long[] procArr, long redoCount) {
			this.count = e2eArr.length;
			this.redoCount = redoCount;
			this.e2e = new Dist(e2eArr);
			this.dispatchWait = new Dist(dispatchArr);
			this.proc = new Dist(procArr);
		}
	}

	public static final class WindowHarvest {
		public final OpStats[] perOp;
		public final OpStats global;

		WindowHarvest(OpStats[] perOp, OpStats global) {
			this.perOp = perOp;
			this.global = global;
		}
	}

	public static WindowHarvest harvest(int windowId) {
		int slot = windowId & 1;
		var stats = new OpStats[OP_COUNT];
		int grandTotal = 0;
		for (OpRecorder r : Objects.requireNonNull(all)) {
			for (int op = 0; op < OP_COUNT; op++)
				grandTotal += r.lens[slot][op];
		}
		var allE2e = new long[grandTotal];
		var allDispatch = new long[grandTotal];
		var allProc = new long[grandTotal];
		int grandPos = 0;
		long grandRedo = 0;

		for (int op = 0; op < OP_COUNT; op++) {
			int total = 0;
			long redoSum = 0;
			for (OpRecorder r : Objects.requireNonNull(all)) {
				total += r.lens[slot][op];
				redoSum += r.redos[slot][op];
			}
			var e2eMerged = new long[total];
			var dispMerged = new long[total];
			var procMerged = new long[total];
			int pos = 0;
			for (OpRecorder r : Objects.requireNonNull(all)) {
				int len = r.lens[slot][op];
				if (len == 0)
					continue;
				System.arraycopy(Objects.requireNonNull(r.e2eSamples[slot][op]), 0, e2eMerged, pos, len);
				System.arraycopy(Objects.requireNonNull(r.dispatchSamples[slot][op]), 0, dispMerged, pos, len);
				System.arraycopy(Objects.requireNonNull(r.procSamples[slot][op]), 0, procMerged, pos, len);
				pos += len;
			}
			if (total > 0) {
				System.arraycopy(e2eMerged, 0, allE2e, grandPos, total);
				System.arraycopy(dispMerged, 0, allDispatch, grandPos, total);
				System.arraycopy(procMerged, 0, allProc, grandPos, total);
				grandPos += total;
			}
			grandRedo += redoSum;
			stats[op] = new OpStats(e2eMerged, dispMerged, procMerged, redoSum);
		}
		for (OpRecorder r : Objects.requireNonNull(all)) {
			Arrays.fill(r.lens[slot], 0);
			Arrays.fill(r.redos[slot], 0L);
		}
		return new WindowHarvest(stats, new OpStats(allE2e, allDispatch, allProc, grandRedo));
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
		long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60);
		for (OpRecorder recorder : Objects.requireNonNull(all)) {
			while (recorder.activeWindow == id) {
				if (System.nanoTime() >= deadline)
					throw new AssertionError("window " + id + " still has in-flight ops");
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
