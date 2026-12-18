package GameSim;

import java.util.Objects;
import harness.Bench;
import harness.MacroBench;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.lang.management.ManagementFactory;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.TreeSet;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

/**
 * L 场景：MMO-lite 游戏模拟（真实游戏逻辑 + 虚拟线程玩家 + K=10 节奏；
 * 负载主旋钮=在线数，单玩家事务串行无自我并发，见 GameConfig 负载模型注记）。
 *
 * <p>时长窗口制：世界连续运行，窗口=测量区间（预热窗口不计）；玩家操作以发起时窗口归属，
 * 窗口结束排空在途样本再收割。指标=总事务吞吐中位数（同日 A/B、3×噪声协议沿用）
 * + 每操作类型延迟分位（flat key 留档，BenchCompare 直接可配对）。
 *
 * <p>五条守恒律在停机后单只读事务全量对账（影子账本只记系统注入/销毁）。
 */
@SuppressWarnings("NewClassNamingConvention")
@Bench
@Tag("game")
public class LMmoGameSim {
	@Test
	@Timeout(3600) // K=4 窗口墙钟 150s×4轮≈10min，超 junit-platform.properties 全局 300s 护栏：
	// IDEA Run 不经 gradle 车道的 systemProperty 覆盖，注解优先级最高、两车道通吃；
	// 全局 300s 护栏（test 车道防挂死）不动。
	public void testBenchmark() throws Exception {
		var cfg = new GameConfig();
		OpRecorder.init(cfg.players);
		var world = new GameWorld(cfg);
		world.start();
		var threads = new Thread[cfg.players];
		var failure = world.failure;
		try {
			try {
				for (int i = 0; i < cfg.players; i++)
					threads[i] = Thread.ofVirtual().name("gs-player-" + i)
							.uncaughtExceptionHandler((thread, error) -> failure.compareAndSet(null, error))
							.start(new PlayerSim(world, i));
				for (int w = 0; w < cfg.warmups; w++)
					runWindow(world, cfg, 0); // 预热：世界继续跑，统计静默
				// 后端对照内存口径：预热后驻留（数据装载完成的稳态基线）与测量轮 GC 压力
				long residentAfterWarmup = usedHeapAfterGc();
				var gcBefore = gcStats();
				var tps = new double[cfg.rounds];
				var seconds = new double[cfg.rounds];
				var opCountPerRound = new long[cfg.rounds][];
				// 每轮各 op 分位（轮中位数聚合进 JSON）
				var statsPerRound = new OpRecorder.OpStats[cfg.rounds][];
				for (int w = 1; w <= cfg.rounds; w++) {
					long elapsed = runWindow(world, cfg, w);
					OpRecorder.awaitDrained(w);
					statsPerRound[w - 1] = OpRecorder.harvest(w);
					opCountPerRound[w - 1] = Arrays.stream(statsPerRound[w - 1]).mapToLong(s -> s.count).toArray();
					long count = Arrays.stream(opCountPerRound[w - 1]).sum();
					seconds[w - 1] = elapsed / 1e9;
					tps[w - 1] = count / seconds[w - 1];
					reportRound(w, count, tps[w - 1], statsPerRound[w - 1]);
				}
				var gcAfter = gcStats();
				long residentSteady = usedHeapAfterGc();
				// 冷装载回环（只读，不影响其后的守恒对账）：Memory 库无磁盘装载，回环即 PMap2 装载形态
				double coldLoadLastMs = coldLoad(world, cfg);
				long listenerNotifications = world.listenerNotifications();
				if (cfg.listener)
					Assertions.assertTrue(listenerNotifications > 0, "game.listener=true but no change notification received");
				writeJson(cfg, tps, seconds, opCountPerRound, statsPerRound,
						residentAfterWarmup, residentSteady, gcAfter[0] - gcBefore[0], gcAfter[1] - gcBefore[1],
						coldLoadLastMs, listenerNotifications);
			} finally {
				world.shutdown();
				long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
				world.awaitRooms(deadline);
				for (var thread : threads) {
					if (thread == null)
						continue;
					TimeUnit.NANOSECONDS.timedJoin(thread, deadline - System.nanoTime());
					if (thread.isAlive()) {
						thread.interrupt();
						failure.compareAndSet(null, new AssertionError(thread.getName() + " 未结束"));
					}
				}
			}
			if (failure.get() != null)
				throw new AssertionError("游戏后台线程失败", failure.get());
			var errors = OpRecorder.errorTotals();
			Assertions.assertEquals(0, Arrays.stream(errors).sum(), "游戏事务非零返回/异常: " + Arrays.toString(errors));
			verifyConservation(world, cfg);
			clearAll(world, cfg);
		} finally {
			world.stop();
		}
	}

	/** 玩家持续运行，窗口间排空和收割期间不计入任一窗口。 */
	private static long runWindow(GameWorld world, GameConfig cfg, int windowId) throws Exception {
		long duration = cfg.wall(cfg.windowMinutes * 60_000L);
		var tasks = new ArrayList<ScheduledAction>();
		long start = System.nanoTime();
		world.windowId = windowId;
		try {
			if (TimelineLog.enabled)
				TimelineLog.event("window start id=" + windowId);
			if (!cfg.fanoutOff && cfg.wall(GameConfig.MailFanoutAtMs) < duration)
				schedule(tasks, cfg.wall(GameConfig.MailFanoutAtMs), () -> world.systemMailFanout(windowId));
			if (cfg.bulkRewardSlots > 0 && cfg.wall(GameConfig.BulkRewardAtMs) < duration)
				schedule(tasks, cfg.wall(GameConfig.BulkRewardAtMs), () -> world.systemBulkReward(windowId));
			Thread.sleep(duration);
			world.windowId = 0;
			long elapsed = System.nanoTime() - start;
			for (var task : tasks)
				task.result.get(30, TimeUnit.SECONDS);
			return elapsed;
		} finally {
			world.windowId = 0;
			for (var task : tasks)
				task.result.cancel(true);
			long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
			for (var task : tasks) {
				TimeUnit.NANOSECONDS.timedJoin(task.thread, deadline - System.nanoTime());
				Assertions.assertFalse(task.thread.isAlive(), "系统任务取消后未退出");
			}
		}
	}

	private record ScheduledAction(FutureTask<Void> result, Thread thread) {}

	private static void schedule(ArrayList<ScheduledAction> tasks, long offset, Runnable action) {
		var task = new FutureTask<Void>(() -> {
			Thread.sleep(offset);
			action.run();
			return null;
		});
		tasks.add(new ScheduledAction(task, Thread.ofVirtual().start(task)));
	}

	// ===== 后端对照的内存/GC 采集与冷装载 =====

	/** 双 gc 稳定后的堆驻留（相位间调用，暂停不影响测量窗） */
	private static long usedHeapAfterGc() {
		System.gc();
		try {
			Thread.sleep(200);
		} catch (InterruptedException ignored) {
		}
		System.gc();
		return ManagementFactory.getMemoryMXBean().getHeapMemoryUsage().getUsed();
	}

	/** 全体 GC bean 的 {次数, 累计毫秒} */
	private static long[] gcStats() {
		long count = 0, time = 0;
		for (var gc : ManagementFactory.getGarbageCollectorMXBeans()) {
			count += Math.max(0, gc.getCollectionCount());
			time += Math.max(0, gc.getCollectionTime());
		}
		return new long[]{count, time};
	}

	/** 冷装载回环：全量角色 bean encode→decode，每轮一只读事务。返回末轮耗时 ms（0=未启用） */
	private static double coldLoad(GameWorld world, GameConfig cfg) throws Exception {
		if (cfg.coldLoadRounds <= 0)
			return 0;
		var bytes = new long[1];
		double lastMs = 0;
		for (int r = 0; r < cfg.coldLoadRounds; r++) {
			long t0 = System.nanoTime();
			long rc = world.zeze.newProcedure(() -> {
				long sum = 0;
				for (long roleId = 0; roleId < cfg.players; roleId++) {
					var role = world.tRole.get(roleId);
					if (role == null)
						continue;
					var bb = Zeze.Serialize.ByteBuffer.Allocate();
					role.encode(bb);
					sum += bb.size();
					var fresh = new demo.Game.BRole(); // 解码对象仅作汇聚，防死码消除
					fresh.decode(bb);
				}
				bytes[0] = sum;
				return Zeze.Transaction.Procedure.Success;
			}, "GameSim.ColdLoad").call();
			Assertions.assertEquals(Zeze.Transaction.Procedure.Success, rc, "冷装载事务失败");
			Assertions.assertTrue(bytes[0] > 0, "冷装载没有读到角色");
			lastMs = (System.nanoTime() - t0) / 1e6;
			System.out.printf("L_MmoGameSim coldLoad round=%d ms=%.0f bytes=%,d (%.0f B/role)%n",
					r + 1, lastMs, bytes[0], (double)bytes[0] / cfg.players);
		}
		return lastMs;
	}

	private static void reportRound(int w, long count, double tps, OpRecorder.OpStats[] stats) {
		System.out.printf("L_MmoGameSim round=%d txns=%d txn/s=%.0f | loot p50/p95=%.0f/%.0fus hb p95=%.0fus fq p95=%.0fus%n",
				w, count, tps, stats[OpRecorder.OpType.loot.ordinal()].p50,
				stats[OpRecorder.OpType.loot.ordinal()].p95,
				stats[OpRecorder.OpType.heartbeat.ordinal()].p95,
				stats[OpRecorder.OpType.friendQuery.ordinal()].p95);
	}

	// ===== JSON 留档（flat key：BenchCompare 按文件名配对、jsonDouble 直读）=====

	private void writeJson(GameConfig cfg, double[] tps, double[] seconds, long[][] opCountPerRound,
						   OpRecorder.OpStats[][] statsPerRound,
						   long residentAfterWarmup, long residentSteady,
						   long gcCount, long gcTimeMs, double coldLoadLastMs, long listenerNotifications) throws Exception {
		double median = MacroBench.median(tps);
		double mean = Arrays.stream(tps).average().orElseThrow();
		double variance = Arrays.stream(tps).map(v -> (v - mean) * (v - mean)).sum() / tps.length;
		double stdev = Math.sqrt(variance);
		// 后端入档名（bench 档案按文件名配对，防三后端互覆）；pcollections 档延续历史档名
		// L_MmoGameSim（与 2026-10-16 前档案可直接配对），kt/ktt（含默认）带后缀
		var backend = Zeze.Collections.Persistents.BACKEND;
		var benchName = "L_MmoGameSim" + (backend.equals("pcollections") ? "" : "_" + backend)
				+ (cfg.listener ? "_listener" : "");
		var sb = new StringBuilder(4096);
		sb.append("{\n");
		sb.append("  \"name\": \"").append(benchName).append("\",\n");
		sb.append("  \"backend\": \"").append(backend).append("\",\n");
		sb.append("  \"git\": \"").append(MacroBench.git()).append("\",\n");
		sb.append("  \"timestamp\": \"").append(Instant.now()).append("\",\n");
		sb.append("  \"jdk\": \"").append(System.getProperty("java.version")).append("\",\n");
		sb.append("  \"processors\": ").append(Runtime.getRuntime().availableProcessors()).append(",\n");
		sb.append("  \"game\": {\"players\": ").append(cfg.players)
				.append(", \"k\": ").append(cfg.timeScaleK)
				.append(", \"windowMinutes\": ").append(cfg.windowMinutes)
				.append(", \"warmups\": ").append(cfg.warmups)
				.append(", \"rounds\": ").append(cfg.rounds)
				.append(", \"bulkRewardSlots\": ").append(cfg.bulkRewardSlots)
				.append(", \"bulkRewardPlayers\": ").append(cfg.bulkRewardPlayers)
				.append(", \"coldLoadRounds\": ").append(cfg.coldLoadRounds)
				.append(", \"listener\": ").append(cfg.listener).append("},\n");
		sb.append(String.format("  \"residentAfterWarmupBytes\": %d,%n", residentAfterWarmup));
		sb.append(String.format("  \"residentSteadyBytes\": %d,%n", residentSteady));
		sb.append(String.format("  \"gcCountRounds\": %d,%n", gcCount));
		sb.append(String.format("  \"gcTimeMsRounds\": %d,%n", gcTimeMs));
		sb.append(String.format("  \"listenerNotifications\": %d,%n", listenerNotifications));
		sb.append(String.format("  \"coldLoadLastMs\": %.1f,%n", coldLoadLastMs));
		sb.append("  \"rounds\": [").append(Arrays.toString(tps)).append("],\n");
		sb.append("  \"median\": ").append(median).append(",\n");
		sb.append("  \"mean\": ").append(mean).append(",\n");
		sb.append("  \"min\": ").append(Arrays.stream(tps).min().orElseThrow()).append(",\n");
		sb.append("  \"max\": ").append(Arrays.stream(tps).max().orElseThrow()).append(",\n");
		sb.append("  \"stdev\": ").append(stdev).append(",\n");
		// 每 op：轮中位数的分位/均值 + 总次数/速率（flat key，op.<name>.<field>；
		// 显式 \n 而非 %n——Windows 下 %n=\r\n 会破坏尾部去逗号的两字符裁剪）
		for (var op : OpRecorder.OpType.values()) {
			int i = op.ordinal();
			double cntMedian = medianOfCounts(opCountPerRound, i);
			var rates = new double[seconds.length];
			for (int round = 0; round < seconds.length; round++)
				rates[round] = opCountPerRound[round][i] / seconds[round];
			sb.append(String.format("  \"op.%s.count\": %.0f,\n", op, cntMedian));
			sb.append(String.format("  \"op.%s.tps\": %.1f,\n", op, MacroBench.median(rates)));
			sb.append(String.format("  \"op.%s.mean_us\": %.1f,\n", op, medianOf(statsPerRound, i, s -> s.mean)));
			sb.append(String.format("  \"op.%s.p50_us\": %.1f,\n", op, medianOf(statsPerRound, i, s -> s.p50)));
			sb.append(String.format("  \"op.%s.p95_us\": %.1f,\n", op, medianOf(statsPerRound, i, s -> s.p95)));
			sb.append(String.format("  \"op.%s.p99_us\": %.1f,\n", op, medianOf(statsPerRound, i, s -> s.p99)));
			sb.append(String.format("  \"op.%s.max_us\": %.1f,\n", op, medianOf(statsPerRound, i, s -> s.max)));
		}
		sb.setLength(sb.length() - 2); // 去尾逗号换行
		sb.append("\n}\n");
		MacroBench.writeRawJson(benchName, sb.toString());
		System.out.printf("L_MmoGameSim txns/s median=%.0f mean=%.0f stdev=%.0f cv=%.4f%n",
				median, mean, stdev, stdev / mean);
	}

	private static double medianOfCounts(long[][] perRound, int opIdx) {
		var xs = new double[perRound.length];
		for (int r = 0; r < perRound.length; r++)
			xs[r] = perRound[r][opIdx];
		return MacroBench.median(xs);
	}

	private interface StatField {
		double of(OpRecorder.OpStats s);
	}

	private static double medianOf(OpRecorder.OpStats[][] perRound, int opIdx, StatField f) {
		var xs = new double[perRound.length];
		for (int r = 0; r < perRound.length; r++)
			xs[r] = f.of(perRound[r][opIdx]);
		return MacroBench.median(xs);
	}

	// ===== 五条守恒律：停机后单只读事务全量对账 =====

	private void verifyConservation(GameWorld world, GameConfig cfg) {
		var moneyRole = new long[1];
		var moneyMail = new long[1];
		var itemsRole = new HashMap<Integer, Long>();
		var itemsMail = new HashMap<Integer, Long>();
		var damageKeys = new ArrayList<long[]>(); // [damageTotal, roleId]
		var levelKeys = new ArrayList<long[]>();  // [level, roleId]（仅升过级的）
		var mailRows = new long[1];
		var sessionRows = new long[1];
		var roleMismatches = new ArrayList<String>();
		var plistTotal = new long[4]; // PList 对照负载规模留档：Tracks/QuestLog/GiftLog/Warehouse 总条目
		long rc = world.zeze.newProcedure(() -> {
			for (long r = 0; r < cfg.players; r++) {
				var role = world.tRole.get(r);
				var session = world.tSession.get(r);
				if (session != null)
					++sessionRows[0];
				if (role == null)
					continue;
				moneyRole[0] += role.getMoney();
				// 逐角色对账（建号补贴+全流净变动==DB；含转移流）。曾出现全局差 100 的罕见
				// 竞态一次（未复现），此网复发时带 roleId 定位
				long roleExpect = world.ledger.roleMoneyOf(r);
				if (roleExpect != role.getMoney() && roleMismatches.size() < 5)
					roleMismatches.add("role=" + r + " ledger=" + roleExpect + " db=" + role.getMoney());
				mergeItem(itemsRole, role.getBag());
				mergeItem(itemsRole, role.getEquip());
				for (var it : role.getWarehouse()) // PList2 仓库流水并入物品守恒
					itemsRole.merge(it.getItemId(), (long)it.getCount(), Long::sum);
				plistTotal[0] += role.getTracks().size();
				plistTotal[1] += role.getQuestLog().size();
				plistTotal[2] += role.getGiftLog().size();
				plistTotal[3] += role.getWarehouse().size();
				if (role.getDamageTotal() > 0)
					damageKeys.add(new long[]{role.getDamageTotal(), r});
				if (role.getLevel() > 1)
					levelKeys.add(new long[]{role.getLevel(), r});
			}
			for (long k = 0; k < world.mailSeqValue(); k++) {
				var m = world.tMail.get(k);
				if (m == null)
					continue;
				++mailRows[0];
				moneyMail[0] += m.getMoney();
				for (var e : m.getItems().entrySet())
					itemsMail.merge(e.getValue().getItemId(), (long)e.getValue().getCount(), Long::sum);
			}
			return 0L;
		}, "GameSim.Verify").call();
		Assertions.assertEquals(0, rc, "对账事务失败");
		var ledger = world.ledger;
		// PList 负载规模留档（验证"100多"档位达成；不设断言——规模随活动混合比波动）
		System.out.printf("L_MmoGameSim plist sizes avg/role: Tracks=%.1f QuestLog=%.1f GiftLog=%.1f Warehouse=%.1f%n",
				(double)plistTotal[0] / cfg.players, (double)plistTotal[1] / cfg.players,
				(double)plistTotal[2] / cfg.players, (double)plistTotal[3] / cfg.players);

		// #0 逐角色货币对账（比全局更强的网）
		Assertions.assertTrue(roleMismatches.isEmpty(), "角色货币对账失配: " + roleMismatches);
		// #1 货币守恒
		Assertions.assertEquals(ledger.moneyNet(), moneyRole[0] + moneyMail[0],
				"货币守恒: ledger=" + ledger.moneyNet() + " role+mail=" + (moneyRole[0] + moneyMail[0]));
		// #2 物品守恒（逐物品 id）
		var ids = new TreeSet<Integer>();
		ids.addAll(itemsRole.keySet());
		ids.addAll(itemsMail.keySet());
		ids.addAll(ledger.items().keySet());
		for (int id : ids) {
			long expect = ledger.itemNet(id);
			long actual = itemsRole.getOrDefault(id, 0L) + itemsMail.getOrDefault(id, 0L);
			Assertions.assertEquals(expect, actual, "物品守恒 itemId=" + id);
		}
		// #3 会话无泄漏（全部玩家已登出）
		Assertions.assertEquals(0, sessionRows[0], "会话残留");
		Assertions.assertTrue(world.online.isEmpty(), "在线注册残留");
		// #5 邮件对账
		Assertions.assertEquals(world.mailsInserted() - world.mailsClaimed(), mailRows[0],
				"邮件对账: inserted-claimed=" + (world.mailsInserted() - world.mailsClaimed()) + " rows=" + mailRows[0]);

		// #4 榜单一致（Rank 模块口径：伤害榜=DamageTotal、等级榜=升过级角色的 level，容量 100）
		assertRank(world, world.damageBoard, damageKeys, "damage");
		assertRank(world, world.levelBoard, levelKeys, "level");
	}

	private static void mergeItem(HashMap<Integer, Long> into,
								  Zeze.Transaction.Collections.PMap2<Integer, demo.Game.BItem> bag) {
		for (var e : bag.entrySet())
			into.merge(e.getValue().getItemId(), (long)e.getValue().getCount(), Long::sum);
	}

	/** Rank 模块榜单语义验证：榜条数==min(100,候选)；榜内分值==角色表现值；
	 * 高于截断分的条数与重算一致（同分按模块插入序进榜，不做集合级比较） */
	private static void assertRank(GameWorld world, Zeze.Builtin.Game.Rank.BConcurrentKey board,
								   ArrayList<long[]> scoreRole, String what) {
		scoreRole.sort((a, b) -> {
			int c = Long.compare(b[0], a[0]); // 分数降序
			return c != 0 ? c : Long.compare(a[1], b[1]);
		});
		int expectCount = Math.min(100, scoreRole.size());
		long cutoff = scoreRole.isEmpty() ? 0 : scoreRole.get(expectCount - 1)[0];
		var entries = new ArrayList<long[]>(); // [roleId, score]
		Assertions.assertEquals(0L, world.zeze.newProcedure(() -> {
			for (var e : Objects.requireNonNull(world.rank.getRankTotal(board).getTableValue()).getRankListReadOnly()) {
				var score = ((Zeze.Builtin.Game.Rank.BValueLongReadOnly)e.getDynamicReadOnly().getBean()).getValue();
				entries.add(new long[]{e.getRoleId(), score});
			}
			return 0L;
		}, "GameSim.VerifyRank").call(), "GameSim.VerifyRank");
		Assertions.assertEquals(expectCount, entries.size(), what + " 榜条数");
		var roleScore = new HashMap<Long, Long>();
		for (var kv : scoreRole)
			roleScore.put(kv[1], kv[0]);
		long aboveExpect = 0;
		for (var sr : scoreRole)
			if (sr[0] > cutoff)
				++aboveExpect;
		long aboveActual = 0;
		for (var e : entries) {
			Assertions.assertEquals(roleScore.get(e[0]), e[1],
					what + " 榜内分值须等于角色表现值 role=" + e[0]);
			if (e[1] > cutoff)
				++aboveActual;
		}
		Assertions.assertEquals(aboveExpect, aboveActual, what + " 高于截断分条数");
	}

	/** 清场（对齐 MacroBench 轮自包含精神：下场测试零残留） */
	private static void clearAll(GameWorld world, GameConfig cfg) {
		Assertions.assertEquals(0L, world.zeze.newProcedure(() -> {
			for (long r = 0; r < cfg.players; r++) {
				world.tRole.remove(r);
				world.tSession.remove(r);
			}
			for (long k = 0; k < world.mailSeqValue(); k++)
				world.tMail.remove(k);
			return 0L;
		}, "GameSim.Clear").call(), "GameSim.Clear");
	}
}
