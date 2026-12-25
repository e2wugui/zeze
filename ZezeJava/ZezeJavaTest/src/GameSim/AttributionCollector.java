package GameSim;

import java.lang.management.ManagementFactory;
import java.util.LinkedHashMap;
import java.util.Map;

import Zeze.Util.ZezeCounter;
import org.jspecify.annotations.Nullable;

/**
 * Zero-intrusion full-stack attribution collector sampling JVM CPU/allocation/GC,
 * {@link GameBenchCounter} deltas (table cache/storage/redo, checkpoint, RocksDB, RRS lock waits),
 * and push bandwidth at measurement window boundaries.
 */
public final class AttributionCollector {
	private static final com.sun.management.@Nullable OperatingSystemMXBean OS_BEAN =
			ManagementFactory.getOperatingSystemMXBean() instanceof com.sun.management.OperatingSystemMXBean b ? b : null;
	private static final com.sun.management.@Nullable ThreadMXBean THREAD_BEAN = initThreadBean();

	private static com.sun.management.@Nullable ThreadMXBean initThreadBean() {
		if (ManagementFactory.getThreadMXBean() instanceof com.sun.management.ThreadMXBean tb) {
			if (tb.isThreadAllocatedMemorySupported() && !tb.isThreadAllocatedMemoryEnabled())
				tb.setThreadAllocatedMemoryEnabled(true);
			return tb;
		}
		return null;
	}

	public static final class WindowMark {
		final long cpuNanos;
		final long allocBytes;
		final long gcCount;
		final long gcTimeMs;
		final long changePushPackets;
		final long changePushBytes;
		final long battlePushPackets;
		final long battlePushBytes;
		final GameBenchCounter.@Nullable RawSnapshot counterSnap;

		WindowMark(long cpuNanos, long allocBytes, long gcCount, long gcTimeMs,
				   long changePushPackets, long changePushBytes,
				   long battlePushPackets, long battlePushBytes,
				   GameBenchCounter.@Nullable RawSnapshot counterSnap) {
			this.cpuNanos = cpuNanos;
			this.allocBytes = allocBytes;
			this.gcCount = gcCount;
			this.gcTimeMs = gcTimeMs;
			this.changePushPackets = changePushPackets;
			this.changePushBytes = changePushBytes;
			this.battlePushPackets = battlePushPackets;
			this.battlePushBytes = battlePushBytes;
			this.counterSnap = counterSnap;
		}
	}

	public static final class WindowMetrics {
		public final long totalTxns;
		public final double seconds;
		public final double cpuUsPerTxn;
		public final double allocBytesPerTxn;
		public final long gcCount;
		public final long gcTimeMs;

		public final long txnRedo;
		public final long txnRedoRelease;
		public final double globalRedoRate;

		public final long cacheGetTotal;
		public final long storageGetTotal;
		public final double cacheHitRate;
		public final double cacheMissRate;
		public final long storageGetCount;
		public final double storageGetAvgUs;
		public final double storageGetTotalMs;
		public final long rocksGetCount;
		public final double rocksGetAvgUs;
		public final long rocksWriteCount;
		public final double rocksWriteAvgUs;

		public final long checkpointRounds;
		public final double checkpointTotalMs;
		public final double checkpointAvgMs;
		public final long checkpointFlushRecords;
		public final long checkpointFlushBytes;

		public final double rrsCommitWaitAvgUs;
		public final long rrsCommitWaitCount;
		public final double rrsFlushWaitAvgUs;
		public final long rrsFlushWaitCount;

		public final long changePushPackets;
		public final long changePushBytes;
		public final long battlePushPackets;
		public final long battlePushBytes;

		public final Map<String, TableAttr> perTable;

		WindowMetrics(long totalTxns, double seconds, double cpuUsPerTxn, double allocBytesPerTxn,
					  long gcCount, long gcTimeMs, long txnRedo, long txnRedoRelease, double globalRedoRate,
					  long cacheGetTotal, long storageGetTotal, double cacheHitRate, double cacheMissRate,
					  long storageGetCount, double storageGetAvgUs, double storageGetTotalMs,
					  long rocksGetCount, double rocksGetAvgUs, long rocksWriteCount, double rocksWriteAvgUs,
					  long checkpointRounds, double checkpointTotalMs, double checkpointAvgMs,
					  long checkpointFlushRecords, long checkpointFlushBytes,
					  double rrsCommitWaitAvgUs, long rrsCommitWaitCount,
					  double rrsFlushWaitAvgUs, long rrsFlushWaitCount,
					  long changePushPackets, long changePushBytes,
					  long battlePushPackets, long battlePushBytes,
					  Map<String, TableAttr> perTable) {
			this.totalTxns = totalTxns;
			this.seconds = seconds;
			this.cpuUsPerTxn = cpuUsPerTxn;
			this.allocBytesPerTxn = allocBytesPerTxn;
			this.gcCount = gcCount;
			this.gcTimeMs = gcTimeMs;
			this.txnRedo = txnRedo;
			this.txnRedoRelease = txnRedoRelease;
			this.globalRedoRate = globalRedoRate;
			this.cacheGetTotal = cacheGetTotal;
			this.storageGetTotal = storageGetTotal;
			this.cacheHitRate = cacheHitRate;
			this.cacheMissRate = cacheMissRate;
			this.storageGetCount = storageGetCount;
			this.storageGetAvgUs = storageGetAvgUs;
			this.storageGetTotalMs = storageGetTotalMs;
			this.rocksGetCount = rocksGetCount;
			this.rocksGetAvgUs = rocksGetAvgUs;
			this.rocksWriteCount = rocksWriteCount;
			this.rocksWriteAvgUs = rocksWriteAvgUs;
			this.checkpointRounds = checkpointRounds;
			this.checkpointTotalMs = checkpointTotalMs;
			this.checkpointAvgMs = checkpointAvgMs;
			this.checkpointFlushRecords = checkpointFlushRecords;
			this.checkpointFlushBytes = checkpointFlushBytes;
			this.rrsCommitWaitAvgUs = rrsCommitWaitAvgUs;
			this.rrsCommitWaitCount = rrsCommitWaitCount;
			this.rrsFlushWaitAvgUs = rrsFlushWaitAvgUs;
			this.rrsFlushWaitCount = rrsFlushWaitCount;
			this.changePushPackets = changePushPackets;
			this.changePushBytes = changePushBytes;
			this.battlePushPackets = battlePushPackets;
			this.battlePushBytes = battlePushBytes;
			this.perTable = perTable;
		}
	}

	public record TableAttr(long cacheGet, long storageGet, long redo, long readLock, long writeLock) {
		public double hitRate() {
			long total = cacheGet + storageGet;
			return total > 0 ? (double)cacheGet / total : 1.0;
		}
	}

	public static WindowMark mark(NodeRouter router) {
		long cpu = OS_BEAN != null ? Math.max(0L, OS_BEAN.getProcessCpuTime()) : 0L;
		long alloc = sampleTotalAllocatedBytes();
		long[] gc = gcStats();
		var c = GameBenchCounter.current();
		return new WindowMark(
				cpu, alloc, gc[0], gc[1],
				router.changePushPackets(), router.changePushBytes(),
				router.battlePushPackets(), router.battlePushBytes(),
				c != null ? c.capture() : null
		);
	}

	public static WindowMetrics diff(WindowMark before, WindowMark after, long totalTxns, double seconds) {
		long cpuDeltaNs = Math.max(0L, after.cpuNanos - before.cpuNanos);
		long allocDelta = (before.allocBytes >= 0 && after.allocBytes >= 0)
				? Math.max(0L, after.allocBytes - before.allocBytes) : -1L;
		double cpuUsPerTxn = totalTxns > 0 ? (cpuDeltaNs / 1000.0) / totalTxns : 0.0;
		double allocPerTxn = (totalTxns > 0 && allocDelta >= 0) ? (double)allocDelta / totalTxns : -1.0;

		long txnRedo = 0, txnRedoRel = 0;
		long cacheGetTotal = 0, storageGetTotal = 0;
		long stoObsCnt = 0;
		double stoObsAvgUs = 0, stoObsTotalMs = 0;
		long rGetCnt = 0, rWriteCnt = 0;
		double rGetAvgUs = 0, rWriteAvgUs = 0;
		long cpRounds = 0, cpRecords = 0, cpBytes = 0;
		double cpTotalMs = 0, cpAvgMs = 0;
		long rrsCommitCnt = 0, rrsFlushCnt = 0;
		double rrsCommitAvgUs = 0, rrsFlushAvgUs = 0;
		var perTable = new LinkedHashMap<String, TableAttr>();

		if (before.counterSnap != null && after.counterSnap != null) {
			var b = before.counterSnap;
			var a = after.counterSnap;
			long pRedo = 0, pRedoRel = 0;
			for (var ps : a.procedureDeltas(b).values()) {
				pRedo += ps.redo();
				pRedoRel += ps.redoRelease();
			}
			txnRedo = Math.max(pRedo, a.counterDelta(b, "Transaction.Redo"));
			txnRedoRel = Math.max(pRedoRel, a.counterDelta(b, "Transaction.RedoAndReleaseLock"));

			var stoObs = a.observerDelta(b, "Table.storageGet");
			stoObsCnt = stoObs.count();
			stoObsAvgUs = stoObs.avgUs();
			stoObsTotalMs = stoObs.totalNanos() / 1e6;

			var rGet = a.observerDelta(b, "rocksdb_operation.get");
			rGetCnt = rGet.count();
			rGetAvgUs = rGet.avgUs();
			var rWrite = a.observerDelta(b, "rocksdb_operation.write");
			rWriteCnt = rWrite.count();
			rWriteAvgUs = rWrite.avgUs();

			var cpPer = a.observerDelta(b, "Checkpoint.periodic");
			var cpRun = a.observerDelta(b, "Checkpoint.runOnce");
			cpRounds = cpPer.count() + cpRun.count();
			long cpNanos = cpPer.totalNanos() + cpRun.totalNanos();
			cpTotalMs = cpNanos / 1e6;
			cpAvgMs = cpRounds > 0 ? cpTotalMs / cpRounds : 0.0;
			cpRecords = a.counterDelta(b, "Checkpoint.flushRecords");
			cpBytes = a.counterDelta(b, "Checkpoint.flushBytes");

			var rrsC = a.observerDelta(b, "RRS.commitLockWait");
			rrsCommitCnt = rrsC.count();
			rrsCommitAvgUs = rrsC.avgUs();
			var rrsF = a.observerDelta(b, "RRS.flushLockWait");
			rrsFlushCnt = rrsF.count();
			rrsFlushAvgUs = rrsF.avgUs();

			for (var e : a.tableDeltas(b).entrySet()) {
				var ts = e.getValue();
				long cg = ts.get(ZezeCounter.TableMetric.CACHE_GET);
				long sg = ts.get(ZezeCounter.TableMetric.STORAGE_GET);
				long rd = ts.get(ZezeCounter.TableMetric.REDO);
				long rl = ts.get(ZezeCounter.TableMetric.READ_LOCK);
				long wl = ts.get(ZezeCounter.TableMetric.WRITE_LOCK);
				if ((cg | sg | rd | rl | wl) == 0)
					continue;
				cacheGetTotal += cg;
				storageGetTotal += sg;
				perTable.put(e.getKey(), new TableAttr(cg, sg, rd, rl, wl));
			}
		}

		long totalGets = cacheGetTotal + storageGetTotal;
		double hitRate = totalGets > 0 ? (double)cacheGetTotal / totalGets : 1.0;
		double missRate = totalGets > 0 ? (double)storageGetTotal / totalGets : 0.0;
		double globalRedoRate = totalTxns > 0 ? (double)(txnRedo + txnRedoRel) / totalTxns : 0.0;

		return new WindowMetrics(
				totalTxns, seconds, cpuUsPerTxn, allocPerTxn,
				after.gcCount - before.gcCount, after.gcTimeMs - before.gcTimeMs,
				txnRedo, txnRedoRel, globalRedoRate,
				cacheGetTotal, storageGetTotal, hitRate, missRate,
				stoObsCnt, stoObsAvgUs, stoObsTotalMs,
				rGetCnt, rGetAvgUs, rWriteCnt, rWriteAvgUs,
				cpRounds, cpTotalMs, cpAvgMs, cpRecords, cpBytes,
				rrsCommitAvgUs, rrsCommitCnt, rrsFlushAvgUs, rrsFlushCnt,
				after.changePushPackets - before.changePushPackets,
				after.changePushBytes - before.changePushBytes,
				after.battlePushPackets - before.battlePushPackets,
				after.battlePushBytes - before.battlePushBytes,
				perTable
		);
	}

	private static long sampleTotalAllocatedBytes() {
		if (THREAD_BEAN == null || !THREAD_BEAN.isThreadAllocatedMemorySupported())
			return -1L;
		try {
			return THREAD_BEAN.getTotalThreadAllocatedBytes();
		} catch (Throwable ignored) {
			return -1L;
		}
	}

	public static long usedHeapAfterGc() {
		System.gc();
		try {
			Thread.sleep(150);
		} catch (InterruptedException ignored) {
		}
		System.gc();
		return ManagementFactory.getMemoryMXBean().getHeapMemoryUsage().getUsed();
	}

	public static long[] gcStats() {
		long count = 0, time = 0;
		for (var gc : ManagementFactory.getGarbageCollectorMXBeans()) {
			count += Math.max(0, gc.getCollectionCount());
			time += Math.max(0, gc.getCollectionTime());
		}
		return new long[]{count, time};
	}
}
