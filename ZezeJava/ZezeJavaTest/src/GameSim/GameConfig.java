package GameSim;

import Zeze.Util.PropertiesHelper;

/**
 * L2_MmoGameSim configuration.
 *
 * <p>Supports three presets selected via {@code game.preset} (or {@code game.quick=true}):
 * <ul>
 *   <li>{@code steady}: 5,000 online / 25,000 total roles, 1x60s warmup + 3x60s measure (~4-5 min wall clock)</li>
 *   <li>{@code saturation}: high-concurrency stress probe (default 12,000 online / 36,000 total roles, 1x30s + 2x45s)</li>
 *   <li>{@code quick}: fast smoke preset (1,000 online / 4,000 total roles, 1x15s + 2x15s)</li>
 * </ul>
 */
public final class GameConfig {
	public final String preset;
	public final String dbBackend;       // rocksdb | memory | MySql | PostgreSQL | SqlServer | Dbh2
	public final String dbUrl;
	public final boolean keepDb;

	public final int players;            // online concurrent virtual players
	public final int totalRoles;         // total pre-populated roles (online + offline pool)
	public final int timeScaleK;         // gameTime = wallTime * K
	public final int windowSeconds;      // wall-clock duration per window
	public final int warmups;
	public final int rounds;

	public final double cacheRatio;      // hot role tables cacheCapacity = players * cacheRatio (cacheFactor=1.0)
	public final int cacheHotPeriodMs;
	public final int cacheCleanPeriodMs;
	public final int connPoolSize;       // loopback TCP connection pool size (8..16)
	public final int sessionDurationSec; // average online duration before logout & swap to offline role

	public final int guilds;
	public final int auctionShards;
	public final int auditQueueShards;
	public final double zipfSkew;

	public final int checkpointPeriodMs;
	public final int slowLogMs;
	public final boolean listener;       // true = hybrid ChangeListener on role visible tables
	public final boolean sm;
	public final boolean jfr;
	public final boolean eaEnabled;

	public final int bagInitialSlots;    // ~80-100 initial bag slots (target ~4-8 KB/role)
	public final int equipSlots;         // 8 equipment slots with DynamicBean affixes
	public final int worldBossPlayers;   // deterministic batch size per window spike
	public final int coldLoadRounds;

	// ===== Rhythm (game ms, divided by timeScaleK for wall clock) =====
	public static final long HeartbeatPeriodMs = 15_000;
	public static final long HeartbeatTimeoutMs = 45_000;
	public static final long HbScanPeriodMs = 5_000;
	public static final long ThinkMinMs = 2_000;
	public static final long ThinkMaxMs = 5_500;
	public static final long LoginRampMs = 3_000;
	public static final long RoomTickMs = 1_500;

	// ===== Bag & Items =====
	public static final int BagCapacity = 120;
	public static final int ItemPotion = 1;
	public static final int ItemWeapon = 2;
	public static final int ItemArmor = 3;
	public static final int ItemMaterial = 4;
	public static final int ItemAccessory = 5;

	// ===== Combat (in-memory BattleRoom) =====
	public static final int PartySize = 4;
	public static final int MonsterCount = 4;
	public static final int MonsterHp = 120;
	public static final int MonsterAtk = 12;
	public static final int MonsterDef = 5;
	public static final int PlayerBaseAtk = 20;
	public static final int PlayerMaxHp = 100;

	// ===== Rank boards =====
	public static final int RankTypeLevel = 1001;
	public static final int RankTypeDamage = 1002;
	public static final int RankConcurrentLevel = 512;

	// ===== Activity weights calibrated so executed txns (incl. battle loot) hit ~65% write / ~15% shared / ~20% query =====
	// Single-role write (includes ~4x loot events per adventure room)
	public static final int WQuestProgress = 18;
	public static final int WBagEnhance = 14;
	public static final int WUsePotion = 7;
	public static final int WSellShop = 7;
	public static final int WMailClaim = 8;
	public static final int WAdventure = 5; // 5 * ~4 loot ≈ 20 loot txns
	// Shared-row Zipf conflict
	public static final int WGuildSignDonate = 8;
	public static final int WGuildWarehouse = 3;
	public static final int WAuctionList = 4;
	public static final int WAuctionBuy = 4;
	public static final int WTrade = 3;
	// Mixed queries: get + selectDirty
	public static final int WRolePanelQuery = 9;
	public static final int WAuctionBrowse = 6;
	public static final int WRankQuery = 4;
	public static final int WFriendQuery = 6;
	public static final int WGuildQuery = 4;

	public static final int WIdleSum =
			WQuestProgress + WBagEnhance + WUsePotion + WSellShop + WMailClaim + WAdventure
					+ WGuildSignDonate + WGuildWarehouse + WAuctionList + WAuctionBuy + WTrade
					+ WRolePanelQuery + WAuctionBrowse + WRankQuery + WFriendQuery + WGuildQuery;

	public GameConfig() {
		boolean quick = PropertiesHelper.getBool("game.quick", false);
		String rawPreset = System.getProperty("game.preset", "").trim().toLowerCase();
		if (quick)
			preset = "quick";
		else if (rawPreset.isEmpty())
			preset = "steady";
		else
			preset = rawPreset;

		int defPlayers;
		int defPoolMult;
		int defK;
		int defWinSec;
		int defWarmups;
		int defRounds;
		int defCpMs;
		int defSessionSec;
		int defBossPlayers;
		int defGuilds;
		double defCacheRatio;

		switch (preset) {
			case "quick" -> {
				defPlayers = 1_000;
				defPoolMult = 4;
				defK = 10;
				defWinSec = 15;
				defWarmups = 1;
				defRounds = 2;
				defCpMs = 10_000;
				defSessionSec = 20;
				defBossPlayers = 200;
				defGuilds = 64;
				defCacheRatio = 1.6;
			}
			case "saturation" -> {
				defPlayers = 12_000;
				defPoolMult = 3;
				defK = 14;
				defWinSec = 45;
				defWarmups = 1;
				defRounds = 2;
				defCpMs = 30_000;
				defSessionSec = 90;
				defBossPlayers = 600;
				defGuilds = 200;
				defCacheRatio = 1.6;
			}
			default -> {
				// steady
				defPlayers = 5_000;
				defPoolMult = 5;
				defK = 10;
				defWinSec = 60;
				defWarmups = 1;
				defRounds = 3;
				defCpMs = 30_000;
				defSessionSec = 60;
				defBossPlayers = 400;
				defGuilds = 200;
				defCacheRatio = 1.6;
			}
		}

		dbBackend = System.getProperty("game.db", "rocksdb").trim();
		dbUrl = System.getProperty("game.dbUrl", "").trim();
		keepDb = PropertiesHelper.getBool("game.keepDb", false);

		players = PropertiesHelper.getInt("game.players", defPlayers);
		int poolMult = Math.max(1, PropertiesHelper.getInt("game.poolMult", defPoolMult));
		totalRoles = Math.max(players, PropertiesHelper.getInt("game.totalRoles", players * poolMult));
		timeScaleK = Math.max(1, PropertiesHelper.getInt("game.k", defK));

		int explicitWinSec = PropertiesHelper.getInt("game.windowSec", 0);
		int explicitMin = PropertiesHelper.getInt("game.minutes", 0);
		if (explicitWinSec > 0)
			windowSeconds = explicitWinSec;
		else if (explicitMin > 0)
			windowSeconds = Math.max(1, (explicitMin * 60) / timeScaleK);
		else
			windowSeconds = defWinSec;

		warmups = PropertiesHelper.getInt("game.warmups", defWarmups);
		rounds = PropertiesHelper.getInt("game.rounds", defRounds);

		cacheRatio = Double.parseDouble(System.getProperty("game.cacheRatio", Double.toString(defCacheRatio)));
		cacheHotPeriodMs = PropertiesHelper.getInt("game.cacheHotPeriodMs", quick ? 2_000 : 4_000);
		cacheCleanPeriodMs = PropertiesHelper.getInt("game.cacheCleanPeriodMs", quick ? 2_000 : 4_000);
		connPoolSize = Math.max(8, Math.min(16, PropertiesHelper.getInt("game.conns", 12)));
		sessionDurationSec = Math.max(5, PropertiesHelper.getInt("game.sessionSec", defSessionSec));

		guilds = Math.max(4, PropertiesHelper.getInt("game.guilds", defGuilds));
		auctionShards = Math.max(4, PropertiesHelper.getInt("game.auctionShards", 64));
		auditQueueShards = Math.max(4, PropertiesHelper.getInt("game.auditQueueShards", 16));
		zipfSkew = Double.parseDouble(System.getProperty("game.zipfSkew", "1.05"));

		checkpointPeriodMs = PropertiesHelper.getInt("game.checkpointPeriodMs", defCpMs);
		slowLogMs = PropertiesHelper.getInt("game.slowLogMs", 0);
		listener = PropertiesHelper.getBool("game.listener", true);
		sm = PropertiesHelper.getBool("game.sm", false);
		jfr = PropertiesHelper.getBool("game.jfr", false);
		eaEnabled = detectAssertionsEnabled();

		bagInitialSlots = Math.max(20, Math.min(100, PropertiesHelper.getInt("game.bagInitialSlots", 80)));
		equipSlots = 8;
		worldBossPlayers = Math.min(totalRoles, PropertiesHelper.getInt("game.worldBossPlayers", defBossPlayers));
		coldLoadRounds = PropertiesHelper.getInt("game.coldLoadRounds", 0);
	}

	private static boolean detectAssertionsEnabled() {
		boolean ea = false;
		//noinspection AssertWithSideEffects
		assert ea = true;
		return ea;
	}

	public long wall(long gameMs) {
		return Math.max(1, gameMs / timeScaleK);
	}

	public int hotTableCacheCapacity() {
		return Math.max(64, (int)Math.round(players * cacheRatio));
	}

	public boolean isRocksDb() {
		return dbBackend.equalsIgnoreCase("rocksdb");
	}

	public boolean isMemory() {
		return dbBackend.equalsIgnoreCase("memory");
	}

	public String dbTag() {
		return dbBackend.toLowerCase();
	}

	public static long expToNext(int level) {
		return 100L * level;
	}
}
