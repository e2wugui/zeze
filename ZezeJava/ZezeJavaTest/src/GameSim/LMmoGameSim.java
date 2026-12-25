package GameSim;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Objects;
import java.util.TreeSet;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

import harness.Bench;
import harness.MacroBench;
import jdk.jfr.Configuration;
import jdk.jfr.Recording;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * L2_MmoGameSim: next-generation Zeze MMO full-stack performance benchmark (Phase 1: single server).
 *
 * <p>Architecture highlights:
 * <ul>
 *   <li>Pooled real {@code Zeze.Net} loopback TCP connections (8..16) simulating Linkd aggregation.</li>
 *   <li>Server decodes {@code GameRpc} and dispatches serially per {@code roleId} via {@code TaskOneByOneByKey}.</li>
 *   <li>Switchable storage backend (RocksDb default / Memory / JDBC / Dbh2) with offline role pool rotation.</li>
 *   <li>Hybrid {@code ChangeListener} registered BEFORE {@code zeze.start()} on role-visible sync tables only.</li>
 *   <li>Built-in components: {@code Rank}, {@code AutoKey}, {@code LinkedMap}, {@code Queue}, {@code Timer}.</li>
 *   <li>65/15/20 workload + in-memory {@code BattleRoom} {@code BattlePush} + deterministic world boss spike.</li>
 *   <li>Zero-intrusion full-stack attribution panel + 8-invariant conservation verification (no {@code assert} dependency).</li>
 * </ul>
 */
@SuppressWarnings("NewClassNamingConvention")
@Bench
@Tag("game")
public class LMmoGameSim {
	@Test
	@Timeout(3600)
	public void testBenchmark() throws Exception {
		long totalStartNanos = System.nanoTime();
		var cfg = new GameConfig();
		OpRecorder.init(cfg.players);
		var world = new GameWorld(cfg);
		world.start();
		var threads = new Thread[cfg.players];
		var failure = world.failure;
		double avgRoleBytes = 0;
		Recording jfrRecording = null;
		String benchName = buildBenchName(cfg);
		try {
			try {
				// Seed full role pool (online + offline) with push disabled so cold seeding does not flood loopback.
				world.pushEnabled = false;
				world.seedWorld();
				avgRoleBytes = world.measureAvgRoleBytes(Math.min(500, cfg.totalRoles));
				System.out.printf(Locale.ROOT,
						"L2_MmoGameSim config preset=%s db=%s players=%d totalRoles=%d cacheCap=%d conns=%d k=%d "
								+ "win=%ds warmups=%d rounds=%d listener=%s ea=%s jfr=%s avgRoleBytes=%.0f%n",
						cfg.preset, cfg.dbBackend, cfg.players, cfg.totalRoles, cfg.hotTableCacheCapacity(),
						cfg.connPoolSize, cfg.timeScaleK, cfg.windowSeconds, cfg.warmups, cfg.rounds,
						cfg.listener, cfg.eaEnabled, cfg.jfr, avgRoleBytes);

				// Enable real ChangeListener incremental push before players start.
				world.pushEnabled = cfg.listener;
				for (int i = 0; i < cfg.players; i++) {
					threads[i] = Thread.ofVirtual().name("l2-player-" + i)
							.uncaughtExceptionHandler((thread, error) -> failure.compareAndSet(null, error))
							.start(new PlayerSim(world, i));
				}

				// Wait briefly for initial login ramp before warmup windows.
				Thread.sleep(Math.min(3_000L, cfg.wall(GameConfig.LoginRampMs) + 500L));

				for (int w = 0; w < cfg.warmups; w++)
					runWindow(world, cfg, 0);

				long residentAfterWarmup = AttributionCollector.usedHeapAfterGc();
				if (cfg.jfr) {
					jfrRecording = new Recording(Configuration.getConfiguration("default"));
					jfrRecording.setName(benchName);
					jfrRecording.start();
				}

				var tps = new double[cfg.rounds];
				var seconds = new double[cfg.rounds];
				var opCountPerRound = new long[cfg.rounds][];
				var statsPerRound = new OpRecorder.OpStats[cfg.rounds][];
				var globalPerRound = new OpRecorder.OpStats[cfg.rounds];
				var attrPerRound = new AttributionCollector.WindowMetrics[cfg.rounds];

				for (int w = 1; w <= cfg.rounds; w++) {
					var markBefore = AttributionCollector.mark(world.router);
					long elapsed = runWindow(world, cfg, w);
					OpRecorder.awaitDrained(w);
					var markAfter = AttributionCollector.mark(world.router);

					var harvest = OpRecorder.harvest(w);
					statsPerRound[w - 1] = harvest.perOp;
					globalPerRound[w - 1] = harvest.global;
					opCountPerRound[w - 1] = Arrays.stream(harvest.perOp).mapToLong(s -> s.count).toArray();
					long count = harvest.global.count;
					seconds[w - 1] = elapsed / 1e9;
					tps[w - 1] = count / seconds[w - 1];
					attrPerRound[w - 1] = AttributionCollector.diff(markBefore, markAfter, count, seconds[w - 1]);
					reportRound(w, count, tps[w - 1], harvest.global, attrPerRound[w - 1]);
				}

				if (jfrRecording != null) {
					jfrRecording.stop();
					var tag = System.getProperty("bench.tag", "adhoc");
					var dir = Path.of(System.getProperty("zeze.test.projectDir", "."), "bench-results", tag);
					Files.createDirectories(dir);
					var jfrFile = dir.resolve(benchName + ".jfr");
					jfrRecording.dump(jfrFile);
					System.out.println("L2_MmoGameSim JFR saved: " + jfrFile);
				}

				long residentSteady = AttributionCollector.usedHeapAfterGc();
				double totalWallSec = (System.nanoTime() - totalStartNanos) / 1e9;
				long listenerNotifications = world.listenerNotifications();
				long kicks = world.kickCount();
				if (cfg.listener)
					Assertions.assertTrue(listenerNotifications > 0, "listener=true but no ChangeListener notifications fired");

				var transport = world.transport();
				long clientChangeRecv = transport != null ? transport.clientChangePushRecv() : 0;
				long clientBattleRecv = transport != null ? transport.clientBattlePushRecv() : 0;

				writeJson(benchName, cfg, tps, seconds, opCountPerRound, statsPerRound, globalPerRound, attrPerRound,
						residentAfterWarmup, residentSteady, avgRoleBytes, listenerNotifications,
						clientChangeRecv, clientBattleRecv, kicks, totalWallSec);
			} finally {
				if (jfrRecording != null)
					jfrRecording.close();
				world.shutdown();
				long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
				world.awaitRooms(deadline);
				for (var thread : threads) {
					if (thread == null)
						continue;
					TimeUnit.NANOSECONDS.timedJoin(thread, Math.max(0L, deadline - System.nanoTime()));
					if (thread.isAlive()) {
						thread.interrupt();
						failure.compareAndSet(null, new AssertionError(thread.getName() + " did not stop"));
					}
				}
			}

			// Stop persistent timers & loopback transport before verifying conservation.
			world.quiesceBeforeVerify();
			if (failure.get() != null)
				throw new AssertionError("L2_MmoGameSim background failure", failure.get());

			var errors = OpRecorder.errorTotals();
			long errSum = Arrays.stream(errors).sum();
			Assertions.assertEquals(0L, errSum, "non-zero transaction errors: " + Arrays.toString(errors));

			if ("steady".equals(cfg.preset))
				Assertions.assertEquals(0L, world.kickCount(), "steady preset requires zero heartbeat kicks");

			verifyConservation(world, cfg);
			System.out.printf(Locale.ROOT,
					"L2_MmoGameSim PASS preset=%s db=%s ea=%s totalWall=%.1fs offlinePool=%d/%d "
							+ "queue=%d/%d timersCancelled=%d listenerNotif=%d%n",
					cfg.preset, cfg.dbBackend, cfg.eaEnabled, (System.nanoTime() - totalStartNanos) / 1e9,
					world.offlinePoolSize(), cfg.totalRoles,
					world.queueEnqueued(), world.queueDequeued(), world.timerCancelled(), world.listenerNotifications());
		} finally {
			world.stop();
		}
	}

	private static String buildBenchName(GameConfig cfg) {
		var sb = new StringBuilder("L2_MmoGameSim_").append(cfg.dbTag()).append('_').append(cfg.preset);
		if (cfg.eaEnabled)
			sb.append("_ea");
		if (cfg.jfr)
			sb.append("_jfr");
		if (!cfg.listener)
			sb.append("_nolistener");
		return sb.toString();
	}

	private static long runWindow(GameWorld world, GameConfig cfg, int windowId) throws Exception {
		long durationMs = cfg.windowSeconds * 1000L;
		var tasks = new ArrayList<ScheduledAction>();
		long start = System.nanoTime();
		world.windowId = windowId;
		try {
			if (windowId > 0 && cfg.worldBossPlayers > 0) {
				long spikeOffsetMs = Math.max(100L, durationMs / 2);
				schedule(tasks, spikeOffsetMs, () -> world.triggerWorldBossSpike(windowId));
			}
			Thread.sleep(durationMs);
			world.windowId = 0;
			long elapsed = System.nanoTime() - start;
			for (var task : tasks)
				task.result.get(60, TimeUnit.SECONDS);
			return elapsed;
		} finally {
			world.windowId = 0;
			for (var task : tasks)
				task.result.cancel(true);
			long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
			for (var task : tasks) {
				TimeUnit.NANOSECONDS.timedJoin(task.thread, Math.max(0L, deadline - System.nanoTime()));
				Assertions.assertFalse(task.thread.isAlive(), "scheduled spike task did not exit");
			}
		}
	}

	private record ScheduledAction(FutureTask<Void> result, Thread thread) {}

	private static void schedule(ArrayList<ScheduledAction> tasks, long offsetMs, Runnable action) {
		var task = new FutureTask<Void>(() -> {
			Thread.sleep(offsetMs);
			action.run();
			return null;
		});
		tasks.add(new ScheduledAction(task, Thread.ofVirtual().name("l2-boss-spike").start(task)));
	}

	private static void reportRound(int w, long count, double tps, OpRecorder.OpStats global,
									AttributionCollector.WindowMetrics m) {
		System.out.printf(Locale.ROOT,
				"L2_MmoGameSim r=%d txns=%d tps=%.0f | e2e p50/p95/p99=%.0f/%.0f/%.0fus dispWait p95=%.0fus proc p95=%.0fus | "
						+ "redo=%.2f%% cacheMiss=%.2f%% stoAvg=%.1fus cp=%d(%.0fms,%drec,%.1fMB) "
						+ "cpu=%.1fus/t alloc=%.0fB/t gc=%d(%dms) push=(chg:%.0f/s,btl:%.0f/s)%n",
				w, count, tps,
				global.e2e.p50, global.e2e.p95, global.e2e.p99,
				global.dispatchWait.p95, global.proc.p95,
				m.globalRedoRate * 100.0,
				m.cacheMissRate * 100.0,
				m.storageGetAvgUs,
				m.checkpointRounds, m.checkpointTotalMs, m.checkpointFlushRecords, m.checkpointFlushBytes / (1024.0 * 1024.0),
				m.cpuUsPerTxn, m.allocBytesPerTxn,
				m.gcCount, m.gcTimeMs,
				m.seconds > 0 ? m.changePushPackets / m.seconds : 0.0,
				m.seconds > 0 ? m.battlePushPackets / m.seconds : 0.0);
	}

	// ===== JSON archive (flat keys compatible with harness.BenchCompare) =====

	private static void writeJson(String benchName, GameConfig cfg, double[] tps, double[] seconds,
								  long[][] opCountPerRound, OpRecorder.OpStats[][] statsPerRound,
								  OpRecorder.OpStats[] globalPerRound, AttributionCollector.WindowMetrics[] attrPerRound,
								  long residentAfterWarmup, long residentSteady, double avgRoleBytes,
								  long listenerNotifications, long clientChangeRecv, long clientBattleRecv,
								  long kicks, double totalWallSec) throws Exception {
		double median = MacroBench.median(tps);
		double mean = Arrays.stream(tps).average().orElseThrow();
		double variance = Arrays.stream(tps).map(v -> (v - mean) * (v - mean)).sum() / tps.length;
		double stdev = Math.sqrt(variance);

		var sb = new StringBuilder(16384);
		sb.append("{\n");
		sb.append("  \"name\": \"").append(benchName).append("\",\n");
		sb.append("  \"profile\": \"L2_MmoGameSim\",\n");
		sb.append("  \"backend\": \"").append(cfg.dbTag()).append("\",\n");
		sb.append("  \"collBackend\": \"").append(Zeze.Collections.Persistents.BACKEND).append("\",\n");
		sb.append("  \"git\": \"").append(MacroBench.git()).append("\",\n");
		sb.append("  \"timestamp\": \"").append(Instant.now()).append("\",\n");
		sb.append("  \"jdk\": \"").append(System.getProperty("java.version")).append("\",\n");
		sb.append("  \"processors\": ").append(Runtime.getRuntime().availableProcessors()).append(",\n");
		sb.append("  \"ea\": ").append(cfg.eaEnabled).append(",\n");
		sb.append("  \"jfr\": ").append(cfg.jfr).append(",\n");
		sb.append("  \"game\": {\"preset\": \"").append(cfg.preset)
				.append("\", \"db\": \"").append(cfg.dbTag())
				.append("\", \"players\": ").append(cfg.players)
				.append(", \"totalRoles\": ").append(cfg.totalRoles)
				.append(", \"cacheRatio\": ").append(cfg.cacheRatio)
				.append(", \"cacheCapacity\": ").append(cfg.hotTableCacheCapacity())
				.append(", \"conns\": ").append(cfg.connPoolSize)
				.append(", \"sessionSec\": ").append(cfg.sessionDurationSec)
				.append(", \"k\": ").append(cfg.timeScaleK)
				.append(", \"windowSeconds\": ").append(cfg.windowSeconds)
				.append(", \"warmups\": ").append(cfg.warmups)
				.append(", \"rounds\": ").append(cfg.rounds)
				.append(", \"checkpointPeriodMs\": ").append(cfg.checkpointPeriodMs)
				.append(", \"listener\": ").append(cfg.listener)
				.append(", \"guilds\": ").append(cfg.guilds)
				.append(", \"auctionShards\": ").append(cfg.auctionShards)
				.append(", \"zipfSkew\": ").append(cfg.zipfSkew).append("},\n");
		sb.append("  \"rounds\": ").append(Arrays.toString(tps)).append(",\n");
		sb.append(String.format(Locale.ROOT, "  \"median\": %.2f,\n", median));
		sb.append(String.format(Locale.ROOT, "  \"mean\": %.2f,\n", mean));
		sb.append(String.format(Locale.ROOT, "  \"min\": %.2f,\n", Arrays.stream(tps).min().orElseThrow()));
		sb.append(String.format(Locale.ROOT, "  \"max\": %.2f,\n", Arrays.stream(tps).max().orElseThrow()));
		sb.append(String.format(Locale.ROOT, "  \"stdev\": %.2f,\n", stdev));
		sb.append(String.format(Locale.ROOT, "  \"totalWallSec\": %.2f,\n", totalWallSec));
		sb.append(String.format(Locale.ROOT, "  \"avgRoleBytes\": %.1f,\n", avgRoleBytes));
		sb.append(String.format(Locale.ROOT, "  \"kicks\": %d,\n", kicks));
		sb.append(String.format(Locale.ROOT, "  \"residentAfterWarmupBytes\": %d,\n", residentAfterWarmup));
		sb.append(String.format(Locale.ROOT, "  \"residentSteadyBytes\": %d,\n", residentSteady));
		sb.append(String.format(Locale.ROOT, "  \"listenerNotifications\": %d,\n", listenerNotifications));
		sb.append(String.format(Locale.ROOT, "  \"clientChangePushRecv\": %d,\n", clientChangeRecv));
		sb.append(String.format(Locale.ROOT, "  \"clientBattlePushRecv\": %d,\n", clientBattleRecv));

		// Global layered latency & full-stack attribution medians across measurement rounds
		sb.append(String.format(Locale.ROOT, "  \"global.e2e_mean_us\": %.1f,\n", medianOf(globalPerRound, s -> s.e2e.mean)));
		sb.append(String.format(Locale.ROOT, "  \"global.e2e_p50_us\": %.1f,\n", medianOf(globalPerRound, s -> s.e2e.p50)));
		sb.append(String.format(Locale.ROOT, "  \"global.e2e_p95_us\": %.1f,\n", medianOf(globalPerRound, s -> s.e2e.p95)));
		sb.append(String.format(Locale.ROOT, "  \"global.e2e_p99_us\": %.1f,\n", medianOf(globalPerRound, s -> s.e2e.p99)));
		sb.append(String.format(Locale.ROOT, "  \"global.e2e_max_us\": %.1f,\n", medianOf(globalPerRound, s -> s.e2e.max)));
		sb.append(String.format(Locale.ROOT, "  \"global.dispatchWait_p50_us\": %.1f,\n", medianOf(globalPerRound, s -> s.dispatchWait.p50)));
		sb.append(String.format(Locale.ROOT, "  \"global.dispatchWait_p95_us\": %.1f,\n", medianOf(globalPerRound, s -> s.dispatchWait.p95)));
		sb.append(String.format(Locale.ROOT, "  \"global.dispatchWait_p99_us\": %.1f,\n", medianOf(globalPerRound, s -> s.dispatchWait.p99)));
		sb.append(String.format(Locale.ROOT, "  \"global.proc_p50_us\": %.1f,\n", medianOf(globalPerRound, s -> s.proc.p50)));
		sb.append(String.format(Locale.ROOT, "  \"global.proc_p95_us\": %.1f,\n", medianOf(globalPerRound, s -> s.proc.p95)));
		sb.append(String.format(Locale.ROOT, "  \"global.proc_p99_us\": %.1f,\n", medianOf(globalPerRound, s -> s.proc.p99)));

		sb.append(String.format(Locale.ROOT, "  \"attr.cpu_us_per_txn\": %.2f,\n", medianOf(attrPerRound, m -> m.cpuUsPerTxn)));
		sb.append(String.format(Locale.ROOT, "  \"attr.alloc_bytes_per_txn\": %.1f,\n", medianOf(attrPerRound, m -> m.allocBytesPerTxn)));
		sb.append(String.format(Locale.ROOT, "  \"attr.gc_count\": %.0f,\n", sumOf(attrPerRound, m -> m.gcCount)));
		sb.append(String.format(Locale.ROOT, "  \"attr.gc_time_ms\": %.0f,\n", sumOf(attrPerRound, m -> m.gcTimeMs)));
		sb.append(String.format(Locale.ROOT, "  \"attr.redo_count\": %.0f,\n", sumOf(attrPerRound, m -> m.txnRedo + m.txnRedoRelease)));
		sb.append(String.format(Locale.ROOT, "  \"attr.redo_rate\": %.5f,\n", medianOf(attrPerRound, m -> m.globalRedoRate)));
		sb.append(String.format(Locale.ROOT, "  \"attr.cache_hit_rate\": %.5f,\n", medianOf(attrPerRound, m -> m.cacheHitRate)));
		sb.append(String.format(Locale.ROOT, "  \"attr.cache_miss_rate\": %.5f,\n", medianOf(attrPerRound, m -> m.cacheMissRate)));
		sb.append(String.format(Locale.ROOT, "  \"attr.cache_get_total\": %.0f,\n", sumOf(attrPerRound, m -> m.cacheGetTotal)));
		sb.append(String.format(Locale.ROOT, "  \"attr.storage_get_total\": %.0f,\n", sumOf(attrPerRound, m -> m.storageGetTotal)));
		sb.append(String.format(Locale.ROOT, "  \"attr.storage_get_avg_us\": %.2f,\n", medianOf(attrPerRound, m -> m.storageGetAvgUs)));
		sb.append(String.format(Locale.ROOT, "  \"attr.rocksdb_get_avg_us\": %.2f,\n", medianOf(attrPerRound, m -> m.rocksGetAvgUs)));
		sb.append(String.format(Locale.ROOT, "  \"attr.rocksdb_write_avg_us\": %.2f,\n", medianOf(attrPerRound, m -> m.rocksWriteAvgUs)));
		sb.append(String.format(Locale.ROOT, "  \"attr.checkpoint_rounds\": %.0f,\n", sumOf(attrPerRound, m -> m.checkpointRounds)));
		sb.append(String.format(Locale.ROOT, "  \"attr.checkpoint_total_ms\": %.1f,\n", sumOf(attrPerRound, m -> m.checkpointTotalMs)));
		sb.append(String.format(Locale.ROOT, "  \"attr.checkpoint_avg_ms\": %.2f,\n", medianOf(attrPerRound, m -> m.checkpointAvgMs)));
		sb.append(String.format(Locale.ROOT, "  \"attr.checkpoint_flush_records\": %.0f,\n", sumOf(attrPerRound, m -> m.checkpointFlushRecords)));
		sb.append(String.format(Locale.ROOT, "  \"attr.checkpoint_flush_bytes\": %.0f,\n", sumOf(attrPerRound, m -> m.checkpointFlushBytes)));
		sb.append(String.format(Locale.ROOT, "  \"attr.rrs_commit_wait_avg_us\": %.2f,\n", medianOf(attrPerRound, m -> m.rrsCommitWaitAvgUs)));
		sb.append(String.format(Locale.ROOT, "  \"attr.rrs_flush_wait_avg_us\": %.2f,\n", medianOf(attrPerRound, m -> m.rrsFlushWaitAvgUs)));

		double totalMeasureSec = Arrays.stream(seconds).sum();
		double chgPkts = sumOf(attrPerRound, m -> m.changePushPackets);
		double chgBytes = sumOf(attrPerRound, m -> m.changePushBytes);
		double btlPkts = sumOf(attrPerRound, m -> m.battlePushPackets);
		double btlBytes = sumOf(attrPerRound, m -> m.battlePushBytes);
		sb.append(String.format(Locale.ROOT, "  \"push.change_pps\": %.1f,\n", totalMeasureSec > 0 ? chgPkts / totalMeasureSec : 0));
		sb.append(String.format(Locale.ROOT, "  \"push.change_kbps\": %.2f,\n", totalMeasureSec > 0 ? chgBytes / 1024.0 / totalMeasureSec : 0));
		sb.append(String.format(Locale.ROOT, "  \"push.battle_pps\": %.1f,\n", totalMeasureSec > 0 ? btlPkts / totalMeasureSec : 0));
		sb.append(String.format(Locale.ROOT, "  \"push.battle_kbps\": %.2f,\n", totalMeasureSec > 0 ? btlBytes / 1024.0 / totalMeasureSec : 0));
		sb.append(String.format(Locale.ROOT, "  \"push.total_kbps\": %.2f,\n", totalMeasureSec > 0 ? (chgBytes + btlBytes) / 1024.0 / totalMeasureSec : 0));

		// Per-op metrics (BenchCompare-compatible flat keys + layered latency & redo)
		for (var op : OpRecorder.OpType.values()) {
			int i = op.ordinal();
			double cntMedian = medianOfCounts(opCountPerRound, i);
			var rates = new double[seconds.length];
			var redoRates = new double[seconds.length];
			for (int r = 0; r < seconds.length; r++) {
				rates[r] = opCountPerRound[r][i] / seconds[r];
				redoRates[r] = opCountPerRound[r][i] > 0
						? (double)statsPerRound[r][i].redoCount / opCountPerRound[r][i] : 0.0;
			}
			sb.append(String.format(Locale.ROOT, "  \"op.%s.count\": %.0f,\n", op, cntMedian));
			sb.append(String.format(Locale.ROOT, "  \"op.%s.tps\": %.1f,\n", op, MacroBench.median(rates)));
			sb.append(String.format(Locale.ROOT, "  \"op.%s.mean_us\": %.1f,\n", op, medianOfOp(statsPerRound, i, s -> s.e2e.mean)));
			sb.append(String.format(Locale.ROOT, "  \"op.%s.p50_us\": %.1f,\n", op, medianOfOp(statsPerRound, i, s -> s.e2e.p50)));
			sb.append(String.format(Locale.ROOT, "  \"op.%s.p95_us\": %.1f,\n", op, medianOfOp(statsPerRound, i, s -> s.e2e.p95)));
			sb.append(String.format(Locale.ROOT, "  \"op.%s.p99_us\": %.1f,\n", op, medianOfOp(statsPerRound, i, s -> s.e2e.p99)));
			sb.append(String.format(Locale.ROOT, "  \"op.%s.max_us\": %.1f,\n", op, medianOfOp(statsPerRound, i, s -> s.e2e.max)));
			sb.append(String.format(Locale.ROOT, "  \"op.%s.dispatchWait_p95_us\": %.1f,\n", op, medianOfOp(statsPerRound, i, s -> s.dispatchWait.p95)));
			sb.append(String.format(Locale.ROOT, "  \"op.%s.proc_p95_us\": %.1f,\n", op, medianOfOp(statsPerRound, i, s -> s.proc.p95)));
			sb.append(String.format(Locale.ROOT, "  \"op.%s.redo_rate\": %.5f,\n", op, MacroBench.median(redoRates)));
		}

		sb.setLength(sb.length() - 2);
		sb.append("\n}\n");
		MacroBench.writeRawJson(benchName, sb.toString());

		double singleWrites = 0, sharedWrites = 0, queries = 0, otherOps = 0;
		for (var op : OpRecorder.OpType.values()) {
			double cnt = medianOfCounts(opCountPerRound, op.ordinal());
			switch (op) {
				case loot, questProgress, bagEnhance, usePotion, sellShop, mailClaim, heartbeat, login, logout -> singleWrites += cnt;
				case guildSignDonate, guildWarehouse, auctionList, auctionBuy, trade -> sharedWrites += cnt;
				case rolePanelQuery, auctionBrowse, rankQuery, friendQuery, guildQuery -> queries += cnt;
				default -> otherOps += cnt;
			}
		}
		double mixTotal = singleWrites + sharedWrites + queries;
		if (mixTotal > 0) {
			System.out.printf(Locale.ROOT,
					"L2_MmoGameSim MIX [%s] singleWrite=%.1f%% sharedConflict=%.1f%% query=%.1f%% (otherSys=%.0f)%n",
					benchName, 100.0 * singleWrites / mixTotal, 100.0 * sharedWrites / mixTotal,
					100.0 * queries / mixTotal, otherOps);
		}
		System.out.printf(Locale.ROOT,
				"L2_MmoGameSim SUMMARY [%s] tps median=%.0f mean=%.0f stdev=%.0f cv=%.4f | "
						+ "e2e p50/p95/p99=%.0f/%.0f/%.0fus | miss=%.2f%% redo=%.2f%% cpu=%.1fus/t alloc=%.0fB/t | "
						+ "push=%.1f KB/s | wall=%.1fs%n",
				benchName, median, mean, stdev, mean > 0 ? stdev / mean : 0,
				medianOf(globalPerRound, s -> s.e2e.p50),
				medianOf(globalPerRound, s -> s.e2e.p95),
				medianOf(globalPerRound, s -> s.e2e.p99),
				medianOf(attrPerRound, m -> m.cacheMissRate) * 100.0,
				medianOf(attrPerRound, m -> m.globalRedoRate) * 100.0,
				medianOf(attrPerRound, m -> m.cpuUsPerTxn),
				medianOf(attrPerRound, m -> m.allocBytesPerTxn),
				totalMeasureSec > 0 ? (chgBytes + btlBytes) / 1024.0 / totalMeasureSec : 0,
				totalWallSec);
	}

	private static double medianOfCounts(long[][] perRound, int opIdx) {
		var xs = new double[perRound.length];
		for (int r = 0; r < perRound.length; r++)
			xs[r] = perRound[r][opIdx];
		return MacroBench.median(xs);
	}

	private interface OpField {
		double of(OpRecorder.OpStats s);
	}

	private interface MetricField {
		double of(AttributionCollector.WindowMetrics m);
	}

	private static double medianOfOp(OpRecorder.OpStats[][] perRound, int opIdx, OpField f) {
		var xs = new double[perRound.length];
		for (int r = 0; r < perRound.length; r++)
			xs[r] = f.of(perRound[r][opIdx]);
		return MacroBench.median(xs);
	}

	private static double medianOf(OpRecorder.OpStats[] perRound, OpField f) {
		var xs = new double[perRound.length];
		for (int r = 0; r < perRound.length; r++)
			xs[r] = f.of(perRound[r]);
		return MacroBench.median(xs);
	}

	private static double medianOf(AttributionCollector.WindowMetrics[] perRound, MetricField f) {
		var xs = new double[perRound.length];
		for (int r = 0; r < perRound.length; r++)
			xs[r] = f.of(perRound[r]);
		return MacroBench.median(xs);
	}

	private static double sumOf(AttributionCollector.WindowMetrics[] perRound, MetricField f) {
		double sum = 0;
		for (var m : perRound)
			sum += f.of(m);
		return sum;
	}

	// ===== 8-invariant conservation verification (NO Java assert dependency!) =====

	private void verifyConservation(GameWorld world, GameConfig cfg) throws Exception {
		long[] moneyRole = {0};
		long[] moneyGuild = {0};
		long[] moneyMail = {0};
		long[] mailRows = {0};
		long[] sessionRows = {0};
		var itemsTotal = new HashMap<Integer, Long>();
		var damageKeys = new ArrayList<long[]>();
		var levelKeys = new ArrayList<long[]>();
		var guildMemberExpected = new HashMap<Long, HashSet<Long>>();
		var guildMemberActual = new HashMap<Long, HashSet<Long>>();
		var activeOrdersFromOrderTable = new HashSet<Long>();
		var activeOrdersFromShardTable = new HashSet<Long>();

		// Verify offline pool completeness (#1)
		Assertions.assertEquals(cfg.totalRoles, world.offlinePoolSize(), "offline pool must contain all totalRoles after shutdown");

		// Scan roles in bounded batches (single-role independent reads to avoid giant transaction).
		final int batchSize = 500;
		for (int base = 0; base < cfg.totalRoles; base += batchSize) {
			final int from = base;
			final int to = Math.min(cfg.totalRoles, base + batchSize);
			long rc = world.zeze.newProcedure(() -> {
				for (long r = from; r < to; r++) {
					var role = world.tRole.get(r);
					var bag = world.tRoleBag.get(r);
					var quest = world.tRoleQuest.get(r);
					var social = world.tRoleSocial.get(r);
					Assertions.assertNotNull(role, "missing tRole row roleId=" + r);
					Assertions.assertNotNull(bag, "missing tRoleBag row roleId=" + r);
					Assertions.assertNotNull(quest, "missing tRoleQuest row roleId=" + r);
					Assertions.assertNotNull(social, "missing tRoleSocial row roleId=" + r);

					if (world.tSession.get(r) != null)
						sessionRows[0]++;

					moneyRole[0] += role.getMoney();
					synchronized (guildMemberExpected) {
						guildMemberExpected.computeIfAbsent(role.getGuildId(), __ -> new HashSet<>()).add(r);
					}
					if (role.getDamageTotal() > 0)
						damageKeys.add(new long[]{role.getDamageTotal(), r});
					if (role.getLevel() > 1)
						levelKeys.add(new long[]{role.getLevel(), r});

					mergeBag(itemsTotal, bag.getBag());
					mergeBag(itemsTotal, bag.getEquip());
					for (var it : bag.getWarehouse())
						itemsTotal.merge(it.getItemId(), (long)it.getCount(), Long::sum);

					// LinkedMap mailbox per role
					var mailbox = world.openMailbox(r);
					mailbox.walk((mailKey, mail) -> {
						mailRows[0]++;
						moneyMail[0] += mail.getMoney();
						for (var e : mail.getItems().entrySet())
							itemsTotal.merge(e.getValue().getItemId(), (long)e.getValue().getCount(), Long::sum);
						return true;
					});
				}
				return 0L;
			}, "GameSim.VerifyRoles").call();
			Assertions.assertEquals(0L, rc, "verifyRoles batch failed from=" + from);
		}

		// Scan guilds (#5 + guild funds + guild warehouse items)
		long rcGuild = world.zeze.newProcedure(() -> {
			for (long g = 1; g <= cfg.guilds; g++) {
				var guild = world.tGuild.get(g);
				Assertions.assertNotNull(guild, "missing tGuild row guildId=" + g);
				moneyGuild[0] += guild.getFund();
				var members = new HashSet<Long>(guild.getMembers().keySet());
				Assertions.assertEquals(members, new HashSet<>(guild.getMemberSet()),
						"guild Members vs MemberSet mismatch guildId=" + g);
				guildMemberActual.put(g, members);
				mergeBag(itemsTotal, guild.getWarehouse());
			}
			return 0L;
		}, "GameSim.VerifyGuilds").call();
		Assertions.assertEquals(0L, rcGuild, "verifyGuilds failed");

		// Scan auction shards & all created orders (#4 + escrow items)
		long rcAuc = world.zeze.newProcedure(() -> {
			for (int s = 0; s < cfg.auctionShards; s++) {
				var shard = world.tAuctionShard.get(s);
				Assertions.assertNotNull(shard, "missing tAuctionShard shardId=" + s);
				activeOrdersFromShardTable.addAll(shard.getActiveOrders().keySet());
			}
			for (long orderId : world.allAuctionOrderIds) {
				var order = world.tAuctionOrder.get(orderId);
				Assertions.assertNotNull(order, "missing tAuctionOrder orderId=" + orderId);
				if (order.getStatus() == GameWorld.AuctionStatusActive) {
					activeOrdersFromOrderTable.add(orderId);
					var it = order.getItem();
					itemsTotal.merge(it.getItemId(), (long)it.getCount(), Long::sum);
				}
			}
			return 0L;
		}, "GameSim.VerifyAuction").call();
		Assertions.assertEquals(0L, rcAuc, "verifyAuction failed");

		var ledger = world.ledger;

		// #2 Global money conservation: roles + guild funds + unclaimed mails == ledger.moneyNet
		long actualMoney = moneyRole[0] + moneyGuild[0] + moneyMail[0];
		Assertions.assertEquals(ledger.moneyNet(), actualMoney,
				"money conservation violated: ledger=" + ledger.moneyNet() + " actual=" + actualMoney
						+ " (role=" + moneyRole[0] + ", guild=" + moneyGuild[0] + ", mail=" + moneyMail[0] + ")");

		// #3 Item conservation per itemId
		var allItemIds = new TreeSet<Integer>();
		allItemIds.addAll(itemsTotal.keySet());
		allItemIds.addAll(ledger.items().keySet());
		for (int itemId : allItemIds) {
			long expect = ledger.itemNet(itemId);
			long actual = itemsTotal.getOrDefault(itemId, 0L);
			Assertions.assertEquals(expect, actual, "item conservation violated itemId=" + itemId);
		}

		// #4 Auction escrow consistency (1-1 between active orders and shard index)
		Assertions.assertEquals(activeOrdersFromOrderTable, activeOrdersFromShardTable,
				"auction active orders mismatch between tAuctionOrder and tAuctionShard");

		// #5 Guild fund & membership consistency
		Assertions.assertEquals(ledger.guildFundNet(), moneyGuild[0],
				"guild fund mismatch: ledger=" + ledger.guildFundNet() + " actual=" + moneyGuild[0]);
		for (long g = 1; g <= cfg.guilds; g++) {
			var expSet = guildMemberExpected.getOrDefault(g, new HashSet<>());
			var actSet = guildMemberActual.getOrDefault(g, new HashSet<>());
			Assertions.assertEquals(expSet, actSet, "guild membership mismatch guildId=" + g);
		}

		// #6 Session leak check
		Assertions.assertEquals(0L, sessionRows[0], "tSession rows leaked");
		Assertions.assertTrue(world.online.isEmpty(), "online registry leaked");

		// #7 Rank board consistency
		assertRank(world, world.damageBoard, damageKeys, "damage");
		assertRank(world, world.levelBoard, levelKeys, "level");

		// #8 Mail conservation
		Assertions.assertEquals(world.mailsInserted() - world.mailsClaimed(), mailRows[0],
				"mail count mismatch: inserted=" + world.mailsInserted()
						+ " claimed=" + world.mailsClaimed() + " rows=" + mailRows[0]);
	}

	private static void mergeBag(HashMap<Integer, Long> into,
								 Zeze.Transaction.Collections.PMap2<Integer, demo.Game.BItem> bag) {
		for (var e : bag.entrySet())
			into.merge(e.getValue().getItemId(), (long)e.getValue().getCount(), Long::sum);
	}

	private static void assertRank(GameWorld world, Zeze.Builtin.Game.Rank.BConcurrentKey board,
								   ArrayList<long[]> scoreRole, String what) {
		scoreRole.sort((a, b) -> {
			int c = Long.compare(b[0], a[0]);
			return c != 0 ? c : Long.compare(a[1], b[1]);
		});
		int expectCount = Math.min(100, scoreRole.size());
		long cutoff = scoreRole.isEmpty() ? 0 : scoreRole.get(expectCount - 1)[0];
		var entries = new ArrayList<long[]>();
		Assertions.assertEquals(0L, world.zeze.newProcedure(() -> {
			var val = Objects.requireNonNull(world.rank.getRankDirect(board));
			for (var e : val.getRankListReadOnly()) {
				var score = ((Zeze.Builtin.Game.Rank.BValueLongReadOnly)e.getDynamicReadOnly().getBean()).getValue();
				entries.add(new long[]{e.getRoleId(), score});
			}
			return 0L;
		}, "GameSim.VerifyRank").call(), "GameSim.VerifyRank");
		Assertions.assertEquals(expectCount, entries.size(), what + " rank count");
		var roleScore = new HashMap<Long, Long>();
		for (var kv : scoreRole)
			roleScore.put(kv[1], kv[0]);
		long aboveExpect = 0;
		for (var sr : scoreRole)
			if (sr[0] > cutoff)
				aboveExpect++;
		long aboveActual = 0;
		for (var e : entries) {
			Assertions.assertEquals(roleScore.get(e[0]), e[1],
					what + " rank score mismatch role=" + e[0]);
			if (e[1] > cutoff)
				aboveActual++;
		}
		Assertions.assertEquals(aboveExpect, aboveActual, what + " rank count above cutoff");
	}
}
