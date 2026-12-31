package GameSim;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Objects;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.LongAdder;

import Zeze.AppBase;
import Zeze.Application;
import Zeze.Arch.ProviderApp;
import Zeze.Builtin.Game.Rank.BConcurrentKey;
import Zeze.Collections.LinkedMap;
import Zeze.Collections.Queue;
import Zeze.Component.AutoKey;
import Zeze.Component.Timer;
import Zeze.Component.TimerSpec;
import Zeze.Config;
import Zeze.Game.Rank;
import Zeze.Net.AsyncSocket;
import Zeze.Net.Binary;
import Zeze.Serialize.ByteBuffer;
import Zeze.Transaction.Changes;
import Zeze.Transaction.Procedure;
import Zeze.Transaction.Transaction;
import Zeze.Util.Action0;
import Zeze.Util.DaemonTimer;
import demo.Game.BAffix;
import demo.Game.BClientReq;
import demo.Game.BClientRes;
import demo.Game.BFriendInfo;
import demo.Game.BGuildMember;
import demo.Game.BItem;
import demo.Game.BItemExtraConsumable;
import demo.Game.BItemExtraEquip;
import demo.Game.BLogEntry;
import demo.Game.BMail;
import demo.Game.BQuestState;
import demo.Game.BRoleBag;
import demo.Game.BTimerPayload;
import demo.Game.tAuctionOrder;
import demo.Game.tAuctionShard;
import demo.Game.tGuild;
import demo.Game.tRole;
import demo.Game.tRoleBag;
import demo.Game.tRoleQuest;
import demo.Game.tRoleSocial;
import demo.Game.tSession;
import org.jspecify.annotations.Nullable;

/**
 * L2_MmoGameSim game world: single-server full-stack closed loop over Zeze.
 *
 * <p>Components enabled:
 * <ul>
 *   <li>{@link Rank} (512 concurrent shards, level + damage boards)</li>
 *   <li>{@link AutoKey} (itemUid, auctionOrderId, mailId, logSeq)</li>
 *   <li>{@link LinkedMap} (per-role paged mailbox)</li>
 *   <li>{@link Queue} (sharded audit/event queues drained by a background consumer)</li>
 *   <li>{@link Timer} (local persistent timers without SM/Online for auction expiry & buff expiry)</li>
 *   <li>Hybrid {@link Zeze.Transaction.ChangeListener} registered BEFORE {@code zeze.start()}
 *       on player-visible sync tables ({@code tRole}, {@code tRoleBag}, {@code tRoleQuest}) only.</li>
 * </ul>
 */
public final class GameWorld {
	private static final org.apache.logging.log4j.Logger logger =
			org.apache.logging.log4j.LogManager.getLogger(GameWorld.class);

	public static final int AuctionStatusActive = 1;
	public static final int AuctionStatusSold = 2;
	public static final int AuctionStatusExpired = 3;

	public static final int BuffPotionHaste = 101;

	public final GameConfig cfg;
	public final Ledger ledger = new Ledger();
	public final NodeRouter router = new NodeRouter.SingleNodeRouter(0);
	private final StorageBackend storage;
	public final Application zeze;
	public final Rank rank;
	public final Timer timer;
	public final LinkedMap.Module linkedMapModule;
	public final Queue.Module queueModule;
	public final AutoKey itemUidKey;
	public final AutoKey auctionOrderIdKey;
	public final AutoKey mailIdKey;
	public final AutoKey logSeqKey;

	public final tRole tRole;
	public final tRoleBag tRoleBag;
	public final tRoleQuest tRoleQuest;
	public final tRoleSocial tRoleSocial;
	public final tGuild tGuild;
	public final tAuctionOrder tAuctionOrder;
	public final tAuctionShard tAuctionShard;
	public final tSession tSession;

	public final BConcurrentKey levelBoard;
	public final BConcurrentKey damageBoard;
	public final ZipfGenerator guildZipf;
	public final ZipfGenerator auctionShardZipf;

	@SuppressWarnings("unchecked")
	private final Queue<BLogEntry>[] auditQueues;
	private final long[] roleGuildMap;

	// Online registry: roleId -> PlayerSim slot (always matches tSession)
	public final ConcurrentHashMap<Long, PlayerSim> online = new ConcurrentHashMap<>();
	// Offline role pool: roles NOT currently bound to any online player slot
	private final ArrayDeque<Long> offlinePool = new ArrayDeque<>();
	private final ConcurrentLinkedQueue<PlayerSim> matchmaking = new ConcurrentLinkedQueue<>();

	// Recent active auction order ids per shard (soft hint for auctionBuy; authoritative check in txn)
	@SuppressWarnings("unchecked")
	private final ConcurrentLinkedQueue<Long>[] activeOrderHints;
	// All auction order ids ever created (for exact full-table conservation verification)
	final Set<Long> allAuctionOrderIds = ConcurrentHashMap.newKeySet();

	private final LongAdder mailsInserted = new LongAdder();
	private final LongAdder mailsClaimed = new LongAdder();
	private final LongAdder kickCount = new LongAdder();
	private final LongAdder listenerNotifications = new LongAdder();
	private final LongAdder queueEnqueued = new LongAdder();
	private final LongAdder queueDequeued = new LongAdder();
	private final AtomicLong buffVersionSeq = new AtomicLong(1);
	private final AtomicLong timerCancelled = new AtomicLong();

	public volatile boolean stopped;
	public volatile boolean pushEnabled;
	public volatile int windowId;

	private final long startNanos = System.nanoTime();
	private final DaemonTimer hbScanner;
	private final DaemonTimer queueDrainer;
	final OpRecorder sysRecorder;
	private @Nullable GameNetTransport transport;
	private int roomSeq;
	private final Set<Thread> rooms = ConcurrentHashMap.newKeySet();
	final AtomicReference<@Nullable Throwable> failure = new AtomicReference<>();
	private final AtomicBoolean loopErrorPrinted = new AtomicBoolean();
	private boolean netStarted;

	public GameWorld(GameConfig cfg) throws Exception {
		this.cfg = cfg;
		this.guildZipf = new ZipfGenerator(cfg.guilds, cfg.zipfSkew);
		this.auctionShardZipf = new ZipfGenerator(cfg.auctionShards, cfg.zipfSkew);
		this.roleGuildMap = new long[cfg.totalRoles];
		this.activeOrderHints = new ConcurrentLinkedQueue[cfg.auctionShards];
		for (int i = 0; i < cfg.auctionShards; i++)
			this.activeOrderHints[i] = new ConcurrentLinkedQueue<>();

		var config = new Config();
		if (cfg.sm) {
			config.setServiceManager("");
			var smConf = new Zeze.Net.ServiceConf();
			smConf.addConnector(new Zeze.Net.ConnectorConf("127.0.0.1", 5001, false));
			config.getServiceConfMap().put("Zeze.Services.ServiceManager.Agent", smConf);
		} else {
			config.setServiceManager("disable");
		}
		config.setServerId(harness.FastServerIds.GAMESIM_WORLD);
		config.setCheckpointPeriod(cfg.checkpointPeriodMs);

		storage = StorageBackend.configure(cfg, config);
		zeze = new Application("L2GameSim", config);
		zeze.registerExtensions(demo.Game.AbstractModule.SCHEMA.extensions());

		// Local persistent Timer without SM or Online (production assembly path via ProviderApp).
		new ProviderApp(zeze);
		var appBase = new AppBase() {
			@Override
			public Application getZeze() {
				return zeze;
			}
		};
		zeze.initialize(appBase);
		timer = zeze.getTimer();
		timer.setCountPerNode(1);

		tRole = new tRole();
		tRoleBag = new tRoleBag();
		tRoleQuest = new tRoleQuest();
		tRoleSocial = new tRoleSocial();
		tGuild = new tGuild();
		tAuctionOrder = new tAuctionOrder();
		tAuctionShard = new tAuctionShard();
		tSession = new tSession();

		zeze.addTable("", tRole);
		zeze.addTable("", tRoleBag);
		zeze.addTable("", tRoleQuest);
		zeze.addTable("", tRoleSocial);
		zeze.addTable("", tGuild);
		zeze.addTable("", tAuctionOrder);
		zeze.addTable("", tAuctionShard);
		zeze.addTable("", tSession);

		// LinkedMap module (registered before zeze.start(), unregistered after zeze.stop()).
		linkedMapModule = new LinkedMap.Module(zeze);
		queueModule = zeze.getQueueModule();
		auditQueues = new Queue[cfg.auditQueueShards];
		for (int i = 0; i < cfg.auditQueueShards; i++)
			auditQueues[i] = queueModule.open("l2_audit_q_" + i, BLogEntry.class, 32);

		itemUidKey = zeze.getAutoKey("GameSim.ItemUid");
		auctionOrderIdKey = zeze.getAutoKey("GameSim.AuctionOrderId");
		mailIdKey = zeze.getAutoKey("GameSim.MailId");
		logSeqKey = zeze.getAutoKey("GameSim.LogSeq");

		rank = Zeze.Game.GameRankFactory.createLocal(zeze);
		rank.setFuncConcurrentLevel(rankType -> GameConfig.RankConcurrentLevel);
		rank.setFuncRankCacheTimeout(rankType -> 10_000L);
		levelBoard = Rank.newRankKey(GameConfig.RankTypeLevel, BConcurrentKey.TimeTypeTotal);
		damageBoard = Rank.newRankKey(GameConfig.RankTypeDamage, BConcurrentKey.TimeTypeTotal);

		sysRecorder = OpRecorder.createSystem();
		hbScanner = new DaemonTimer("L2GameSim.HbScan", cfg.wall(GameConfig.HbScanPeriodMs),
				(Action0)this::scanHeartbeats);
		queueDrainer = new DaemonTimer("L2GameSim.QueueDrain", 2_000L, (Action0)this::drainAuditQueues);
	}

	boolean markLoopError() {
		return loopErrorPrinted.compareAndSet(false, true);
	}

	public StorageBackend storageBackend() {
		return storage;
	}

	public @Nullable GameNetTransport transport() {
		return transport;
	}

	public long listenerNotifications() {
		return listenerNotifications.sum();
	}

	public long kickCount() {
		return kickCount.sum();
	}

	public long mailsInserted() {
		return mailsInserted.sum();
	}

	public long mailsClaimed() {
		return mailsClaimed.sum();
	}

	public long queueEnqueued() {
		return queueEnqueued.sum();
	}

	public long queueDequeued() {
		return queueDequeued.sum();
	}

	public long timerCancelled() {
		return timerCancelled.get();
	}

	public long allocMailId() {
		return mailIdKey.nextId();
	}

	public long allocItemUid() {
		return itemUidKey.nextId();
	}

	public long allocOrderId() {
		return auctionOrderIdKey.nextId();
	}

	public long allocLogSeq() {
		return logSeqKey.nextId();
	}

	public long gameNow() {
		return (System.nanoTime() - startNanos) / 1_000_000L * cfg.timeScaleK;
	}

	public synchronized long pollOfflineRole() {
		Long roleId = offlinePool.pollFirst();
		if (roleId == null)
			throw new IllegalStateException("offline role pool exhausted");
		return roleId;
	}

	public synchronized void returnOfflineRole(long roleId) {
		offlinePool.addLast(roleId);
	}

	public synchronized int offlinePoolSize() {
		return offlinePool.size();
	}

	public boolean totalSwapAllowed() {
		return cfg.totalRoles > cfg.players;
	}

	public synchronized long swapOnlineRole(long oldRoleId) {
		offlinePool.addLast(oldRoleId);
		return Objects.requireNonNull(offlinePool.pollFirst());
	}

	/**
	 * Starts Zeze, registers hybrid ChangeListeners BEFORE zeze.start(),
	 * opens the loopback TCP pool, and starts persistent timers.
	 */
	public void start() throws Exception {
		start(true);
	}

	/** Overload allowing unit tests (e.g. listener switch test) to skip TCP server creation. */
	public void start(boolean withNetworkAndTimers) throws Exception {
		if (cfg.listener) {
			// Register ChangeListener ONLY on player-visible sync tables BEFORE zeze.start().
			// Shared/internal tables (tRoleSocial, tGuild, tAuctionOrder, tAuctionShard, tSession) stay NONE.
			registerRoleChangeListener(tRole, tRole.getId());
			registerRoleChangeListener(tRoleBag, tRoleBag.getId());
			registerRoleChangeListener(tRoleQuest, tRoleQuest.getId());
		}
		GameTimers.bindWorld(this);
		zeze.start();
		if (withNetworkAndTimers) {
			timer.start();
			transport = new GameNetTransport(zeze, cfg, router, this::dispatchRpc);
			netStarted = true;
			hbScanner.start();
			queueDrainer.start();
		}
	}

	private void registerRoleChangeListener(Zeze.Transaction.Table table, int tableId) {
		table.getChangeListenerMap().addListener((key, record) -> {
			listenerNotifications.increment();
			if (!pushEnabled)
				return;
			long roleId = (Long)key;
			var bb = ByteBuffer.Allocate(128);
			record.encode(bb);
			var push = new GameProtocol.ChangePush();
			push.Argument.setRoleId(roleId);
			push.Argument.setTableId(tableId);
			push.Argument.setChangeState(record.getState());
			push.Argument.setDelta(new Binary(bb));
			router.sendPush(roleId, push, true);
		});
	}

	/** Pre-populates guilds, auction shards, and the full role pool (online + offline). */
	public void seedWorld() {
		long t0 = System.nanoTime();
		var seedRng = new Random(0x2026_1225L);
		// 1. Pre-create guilds
		for (int g = 1; g <= cfg.guilds; g++) {
			final long gid = g;
			long rc = zeze.newProcedure(() -> {
				var guild = tGuild.getOrAdd(gid);
				guild.setGuildId(gid);
				guild.setName("Guild_" + gid);
				guild.setLevel(1 + (int)(gid % 10));
				guild.setFund(10_000L);
				guild.setNotice("Welcome to guild #" + gid + " - daily sign-in & boss raid at 20:00");
				Transaction.whileCommit(() -> {
					ledger.money(10_000L);
					ledger.guildFund(10_000L);
				});
				return 0L;
			}, "GameSim.SeedGuild").call();
			if (rc != 0)
				throw new IllegalStateException("seedGuild failed: " + gid + " rc=" + rc);
		}
		// 2. Pre-create auction shards
		for (int s = 0; s < cfg.auctionShards; s++) {
			final int sid = s;
			long rc = zeze.newProcedure(() -> {
				var shard = tAuctionShard.getOrAdd(sid);
				shard.setShardId(sid);
				return 0L;
			}, "GameSim.SeedAuctionShard").call();
			if (rc != 0)
				throw new IllegalStateException("seedAuctionShard failed: " + sid + " rc=" + rc);
		}
		// 3. Assign guild membership via Zipf distribution (head guilds are hot!).
		for (int r = 0; r < cfg.totalRoles; r++) {
			roleGuildMap[r] = 1L + guildZipf.sample(seedRng.nextDouble());
		}
		// 4. Seed roles in parallel batches of independent transactions for fast startup.
		int batchWorkers = Math.min(8, Math.max(2, Runtime.getRuntime().availableProcessors() / 2));
		var seedErrors = new AtomicReference<@Nullable Throwable>();
		var workerThreads = new Thread[batchWorkers];
		for (int w = 0; w < batchWorkers; w++) {
			final int workerId = w;
			workerThreads[w] = Thread.ofVirtual().name("l2-seed-" + w).start(() -> {
				var rng = new Random(0x5EED_CAFE_0000L + workerId);
				for (int roleId = workerId; roleId < cfg.totalRoles; roleId += batchWorkers) {
					if (seedErrors.get() != null)
						return;
					try {
						seedSingleRole(roleId, roleGuildMap[roleId], rng);
					} catch (Throwable ex) {
						seedErrors.compareAndSet(null, ex);
						return;
					}
				}
			});
		}
		for (var t : workerThreads) {
			try {
				t.join();
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
				throw new IllegalStateException("seed interrupted", e);
			}
		}
		if (seedErrors.get() != null)
			throw new IllegalStateException("seedWorld failed", seedErrors.get());

		// 5. All roles start in the offline pool; PlayerSim slots pull roles during login ramp.
		synchronized (this) {
			offlinePool.clear();
			for (long r = 0; r < cfg.totalRoles; r++)
				offlinePool.addLast(r);
		}
		double ms = (System.nanoTime() - t0) / 1e6;
		System.out.printf("L2_MmoGameSim seeded totalRoles=%d guilds=%d shards=%d ms=%.0f%n",
				cfg.totalRoles, cfg.guilds, cfg.auctionShards, ms);
	}

	private void seedSingleRole(long roleId, long guildId, Random rng) {
		long[] friends = new long[20];
		for (int i = 0; i < friends.length; i++) {
			long fid;
			do {
				fid = rng.nextInt(cfg.totalRoles);
			} while (fid == roleId);
			friends[i] = fid;
		}
		long rc = zeze.newProcedure(() -> {
			var role = tRole.getOrAdd(roleId);
			role.setLevel(1);
			role.setMoney(2_000L);
			role.setHp(GameConfig.PlayerMaxHp);
			role.setName("Hero_" + roleId);
			role.setTitle("Adventurer_T" + (roleId % 7));
			role.setAppearance("body=1;hair=" + (roleId % 12) + ";color=" + (roleId % 24) + ";cloak=" + (roleId % 5));
			role.setGuildId(guildId);
			role.setCombatPower(1_000L + (roleId % 500));
			role.setMapId(1 + (int)(roleId % 10));
			role.setPosX((int)(roleId * 17 % 1024));
			role.setPosY((int)(roleId * 31 % 1024));
			role.getStats().put(1, 100);
			role.getStats().put(2, 50);
			role.getStats().put(3, 80);
			role.getStats().put(4, 25);
			role.getTags().add("season1");
			role.getTags().add("realm0");
			role.getTags().add("class_" + (roleId % 6));

			var bagBean = tRoleBag.getOrAdd(roleId);
			bagBean.setCapacity(GameConfig.BagCapacity);
			long potCount = 0, wpnCount = 0, armCount = 0, matCount = 0, accCount = 0;

			// 8 equipped items with DynamicBean BItemExtraEquip + affixes + gems
			for (int eq = 0; eq < cfg.equipSlots; eq++) {
				int itemId = (eq % 2 == 0) ? GameConfig.ItemWeapon : GameConfig.ItemArmor;
				var equipItem = buildEquipItem(itemId, 1, 10 + eq * 2, 8 + eq, eq % 4, 2, "EQ_" + roleId + "_" + eq);
				bagBean.getEquip().put(eq, equipItem);
				if (itemId == GameConfig.ItemWeapon) wpnCount++;
				else armCount++;
			}
			// Initial bag slots (~80..100 slots) yielding ~4..8 KB serialized size per role.
			for (int s = 0; s < cfg.bagInitialSlots; s++) {
				BItem item;
				int mod = s % 5;
				if (mod == 0) {
					item = buildConsumableItem(GameConfig.ItemPotion, 3, 30, 5, "POT_" + s);
					potCount += 3;
				} else if (mod == 1) {
					item = buildEquipItem(GameConfig.ItemWeapon, 1, 10, 0, s % 4, 1, "WPN_" + s);
					wpnCount++;
				} else if (mod == 2) {
					item = buildEquipItem(GameConfig.ItemArmor, 1, 0, 8, s % 4, 1, "ARM_" + s);
					armCount++;
				} else if (mod == 3) {
					item = buildConsumableItem(GameConfig.ItemMaterial, 2, 0, 8, "MAT_" + s);
					matCount += 2;
				} else {
					item = buildEquipItem(GameConfig.ItemAccessory, 1, 4, 4, s % 4, 1, "ACC_" + s);
					accCount++;
				}
				bagBean.getBag().put(s, item);
			}
			bagBean.getLockedSlots().add(0);
			bagBean.getLockedSlots().add(1);

			// Quest state + audit logs + tracks
			var quest = tRoleQuest.getOrAdd(roleId);
			for (int q = 1; q <= 6; q++) {
				var qs = new BQuestState();
				qs.setQuestId(q);
				qs.setProgress(q % 3);
				qs.setTarget(10);
				qs.setState(1);
				qs.setUpdateTimeMs(0L);
				quest.getActiveQuests().put(q, qs);
			}
			for (int c = 100; c < 110; c++)
				quest.getCompletedQuests().add(c);
			for (int t = 0; t < 8; t++)
				quest.getTracks().add(roleId * 100 + t);
			for (int l = 0; l < 6; l++) {
				var entry = new BLogEntry();
				entry.setSeq(l + 1);
				entry.setKind(1);
				entry.setActorId(roleId);
				entry.setDelta(10);
				entry.setTimeMs(0L);
				entry.setNote("init_" + l);
				quest.getAuditLog().add(entry);
			}

			// Social table (20 friends, signature, blocked set, recent partners)
			var social = tRoleSocial.getOrAdd(roleId);
			social.setSignature("L2 MMO player #" + roleId);
			for (int f = 0; f < friends.length; f++) {
				var fi = new BFriendInfo();
				fi.setFriendId(friends[f]);
				fi.setIntimacy(10 + f * 3);
				fi.setGroupId(f % 3);
				fi.setRemark("fr_" + f);
				fi.setAddTimeMs(0L);
				social.getFriends().put(friends[f], fi);
			}
			social.getBlocked().add((roleId + 17) % cfg.totalRoles);
			for (int p = 0; p < 5; p++)
				social.getRecentPartners().add(friends[p]);

			// Guild membership (strictly consistent with tRole.GuildId)
			var guild = Objects.requireNonNull(tGuild.get(guildId));
			var gm = new BGuildMember();
			gm.setRoleId(roleId);
			gm.setPosition(1);
			gm.setContribution(0L);
			gm.setLastSignDay(0);
			gm.setJoinTimeMs(0L);
			guild.getMembers().put(roleId, gm);
			guild.getMemberSet().add(roleId);

			final long fPot = potCount, fWpn = wpnCount, fArm = armCount, fMat = matCount, fAcc = accCount;
			Transaction.whileCommit(() -> {
				ledger.money(2_000L);
				ledger.roleMoney(roleId, 2_000L);
				if (fPot > 0) ledger.item(GameConfig.ItemPotion, fPot);
				if (fWpn > 0) ledger.item(GameConfig.ItemWeapon, fWpn);
				if (fArm > 0) ledger.item(GameConfig.ItemArmor, fArm);
				if (fMat > 0) ledger.item(GameConfig.ItemMaterial, fMat);
				if (fAcc > 0) ledger.item(GameConfig.ItemAccessory, fAcc);
			});
			return 0L;
		}, "GameSim.SeedRole").call();
		if (rc != 0)
			throw new IllegalStateException("seedSingleRole failed: " + roleId + " rc=" + rc);
	}

	private BItem buildEquipItem(int itemId, int count, int atk, int def, int quality, int affixCount, String bindTag) {
		var item = new BItem();
		item.setItemId(itemId);
		item.setCount(count);
		item.setAtk(atk);
		item.setDef(def);
		item.setAddHp(0);
		item.setPrice(itemPrice(itemId));
		item.setUid(allocItemUid());
		item.setQuality(quality);
		var extra = new BItemExtraEquip();
		extra.setEnhanceLevel(0);
		extra.setDurability(100);
		extra.setSocketCount(2);
		extra.setBindTag(bindTag);
		for (int a = 0; a < affixCount; a++) {
			var af = new BAffix();
			af.setAttrId(a + 1);
			af.setValue(5 + a * 3 + quality);
			af.setTier(1 + quality);
			extra.getAffixes().add(af);
		}
		extra.getGems().put(0, 101 + quality);
		item.setExtra(extra);
		return item;
	}

	private BItem buildConsumableItem(int itemId, int count, int addHp, int price, String batchTag) {
		var item = new BItem();
		item.setItemId(itemId);
		item.setCount(count);
		item.setAtk(0);
		item.setDef(0);
		item.setAddHp(addHp);
		item.setPrice(price);
		item.setUid(allocItemUid());
		item.setQuality(1);
		var extra = new BItemExtraConsumable();
		extra.setExpireMs(0L);
		extra.setStackLimit(99);
		extra.setBatchTag(batchTag);
		item.setExtra(extra);
		return item;
	}

	/** Measures average serialized bytes per role across the 4 split role tables. */
	public double measureAvgRoleBytes(int sampleCount) {
		int n = Math.min(sampleCount, cfg.totalRoles);
		long[] total = {0};
		long rc = zeze.newProcedure(() -> {
			long bytes = 0;
			var bb = ByteBuffer.Allocate(4096);
			for (int i = 0; i < n; i++) {
				long roleId = (long)i * cfg.totalRoles / n;
				var r = tRole.selectDirty(roleId);
				var b = tRoleBag.selectDirty(roleId);
				var q = tRoleQuest.selectDirty(roleId);
				var s = tRoleSocial.selectDirty(roleId);
				if (r != null) { bb.Reset(); r.encode(bb); bytes += bb.size(); }
				if (b != null) { bb.Reset(); b.encode(bb); bytes += bb.size(); }
				if (q != null) { bb.Reset(); q.encode(bb); bytes += bb.size(); }
				if (s != null) { bb.Reset(); s.encode(bb); bytes += bb.size(); }
			}
			total[0] = bytes;
			return 0L;
		}, "GameSim.SampleRoleBytes").call();
		return (rc == 0 && n > 0) ? (double)total[0] / n : 0.0;
	}

	/** Server-side RPC dispatcher invoked inside a Zeze Procedure serialized per roleId. */
	private long dispatchRpc(BClientReq req, BClientRes res, AsyncSocket sender, int[] redoOut) throws Exception {
		var ops = OpRecorder.OpType.values();
		int code = req.getOpCode();
		if (code < 0 || code >= ops.length)
			return Procedure.LogicError;
		return switch (ops[code]) {
			case login -> handleLogin(req, res, sender);
			case logout -> handleLogout(req);
			case heartbeat -> handleHeartbeat(req);
			case loot -> handleLoot(req);
			case questProgress -> handleQuestProgress(req);
			case bagEnhance -> handleBagEnhance(req);
			case usePotion -> handleUsePotion(req);
			case sellShop -> handleSellShop(req);
			case mailClaim -> handleMailClaim(req, res);
			case guildSignDonate -> handleGuildSignDonate(req);
			case guildWarehouse -> handleGuildWarehouse(req);
			case auctionList -> handleAuctionList(req, res);
			case auctionBuy -> handleAuctionBuy(req, res);
			case trade -> handleTrade(req);
			case rolePanelQuery -> handleRolePanelQuery(req, res);
			case auctionBrowse -> handleAuctionBrowse(req, res);
			case rankQuery -> handleRankQuery(res);
			case friendQuery -> handleFriendQuery(req, res);
			case guildQuery -> handleGuildQuery(req, res);
			default -> Procedure.Success;
		};
	}

	// ===== Lifecycle RPC handlers =====

	private long handleLogin(BClientReq req, BClientRes res, AsyncSocket sender) {
		long roleId = req.getRoleId();
		var role = tRole.get(roleId);
		if (role == null)
			return Procedure.LogicError;
		long now = gameNow();
		role.setLastLoginMs(now);
		var session = tSession.getOrAdd(roleId);
		session.setLastActive(now);
		session.setConnId(router.selectConnIndex(roleId, cfg.connPoolSize));
		session.setLoginTimeMs(now);
		session.setNodeId(router.routeRoleToNode(roleId));
		var social = tRoleSocial.get(roleId);
		res.setValue0(role.getGuildId());
		res.setValue1(social != null ? social.getFriends().size() : 0);
		Transaction.whileCommit(() -> router.bindOnlineSocket(roleId, sender));
		return Procedure.Success;
	}

	private long handleLogout(BClientReq req) {
		long roleId = req.getRoleId();
		tSession.remove(roleId);
		Transaction.whileCommit(() -> router.unbindOnlineSocket(roleId));
		return Procedure.Success;
	}

	private long handleHeartbeat(BClientReq req) {
		long roleId = req.getRoleId();
		var session = tSession.get(roleId);
		if (session != null)
			session.setLastActive(req.getArg0());
		return Procedure.Success;
	}

	// ===== Single-role write handlers (~65%) =====

	private long handleLoot(BClientReq req) {
		long roleId = req.getRoleId();
		long exp = req.getArg0();
		long damage = req.getArg1();
		long money = req.getArg2();
		int itemId = req.getArg3();
		int count = req.getArg4();

		var role = tRole.get(roleId);
		var bagBean = tRoleBag.get(roleId);
		var quest = tRoleQuest.get(roleId);
		if (role == null || bagBean == null || quest == null)
			return Procedure.LogicError;

		if (count < 0) {
			// Death penalty path
			long loss = Math.min(role.getMoney(), money);
			role.setMoney(role.getMoney() - loss);
			Transaction.whileCommit(() -> {
				ledger.money(-loss);
				ledger.roleMoney(roleId, -loss);
			});
			return Procedure.Success;
		}

		role.setExp(role.getExp() + exp);
		int oldLevel = role.getLevel();
		while (role.getExp() >= GameConfig.expToNext(role.getLevel())) {
			role.setExp(role.getExp() - GameConfig.expToNext(role.getLevel()));
			role.setLevel(role.getLevel() + 1);
		}
		if (role.getLevel() != oldLevel)
			rank.updateRank((int)roleId, levelBoard, roleId, new Zeze.Builtin.Game.Rank.BValueLong(role.getLevel()));

		long newDmg = role.getDamageTotal() + damage;
		role.setDamageTotal(newDmg);
		rank.updateRank((int)roleId, damageBoard, roleId, new Zeze.Builtin.Game.Rank.BValueLong(newDmg));

		if (itemId != 0 && count > 0) {
			if (insertItem(bagBean, itemId, count) >= 0) {
				Transaction.whileCommit(() -> ledger.item(itemId, count));
			}
		}
		if (money > 0) {
			role.setMoney(role.getMoney() + money);
			Transaction.whileCommit(() -> {
				ledger.money(money);
				ledger.roleMoney(roleId, money);
			});
		}
		// Update quest kill counter
		var q = quest.getActiveQuests().get(1);
		if (q != null) {
			q.setProgress(q.getProgress() + 1);
			q.setUpdateTimeMs(gameNow());
		}
		return Procedure.Success;
	}

	private long handleQuestProgress(BClientReq req) {
		long roleId = req.getRoleId();
		int qid = Math.max(1, (int)(Math.floorMod(req.getArg0(), 6) + 1));
		var quest = tRoleQuest.get(roleId);
		var role = tRole.get(roleId);
		if (quest == null || role == null)
			return Procedure.LogicError;

		var qs = quest.getActiveQuests().get(qid);
		if (qs != null) {
			int next = qs.getProgress() + 1;
			if (next >= qs.getTarget()) {
				qs.setProgress(0);
				qs.setState(qs.getState() + 1);
				quest.setDailyScore(quest.getDailyScore() + 10);
				role.setExp(role.getExp() + 25);
			} else {
				qs.setProgress(next);
			}
			qs.setUpdateTimeMs(gameNow());
		}
		// Keep AuditLog & Tracks bounded so per-role size stays realistic (~4-8 KB).
		var log = new BLogEntry();
		log.setSeq(allocLogSeq());
		log.setKind(2);
		log.setActorId(roleId);
		log.setDelta(1);
		log.setTimeMs(gameNow());
		log.setNote("q" + qid);
		quest.getAuditLog().add(log);
		while (quest.getAuditLog().size() > 16)
			quest.getAuditLog().remove(0);

		quest.getTracks().add(req.getArg1());
		while (quest.getTracks().size() > 16)
			quest.getTracks().remove(0);
		return Procedure.Success;
	}

	private long handleBagEnhance(BClientReq req) {
		long roleId = req.getRoleId();
		int eqSlot = Math.floorMod(req.getArg3(), cfg.equipSlots);
		var role = tRole.get(roleId);
		var bagBean = tRoleBag.get(roleId);
		if (role == null || bagBean == null)
			return Procedure.LogicError;

		var eq = bagBean.getEquip().get(eqSlot);
		if (eq != null && eq.getExtra().getBean() instanceof BItemExtraEquip extra) {
			int nextLv = (extra.getEnhanceLevel() + 1) % 16;
			extra.setEnhanceLevel(nextLv);
			extra.setDurability(100);
			if (!extra.getAffixes().isEmpty()) {
				var af = extra.getAffixes().get(0);
				af.setValue(af.getValue() + (nextLv == 0 ? -15 : 1));
			}
			role.setCombatPower(role.getCombatPower() + (nextLv == 0 ? -15 : 1));
		}
		// Occasionally swap an equippable item from bag with equipment slot (using copy to avoid HasManagedException).
		int bagSlot = Math.floorMod(req.getArg4(), cfg.bagInitialSlots);
		var candidate = bagBean.getBag().get(bagSlot);
		if (candidate != null && eq != null
				&& (candidate.getItemId() == GameConfig.ItemWeapon || candidate.getItemId() == GameConfig.ItemArmor)
				&& candidate.getItemId() == eq.getItemId()) {
			var eqCopy = eq.copy();
			var candCopy = candidate.copy();
			bagBean.getEquip().put(eqSlot, candCopy);
			bagBean.getBag().put(bagSlot, eqCopy);
		}
		bagBean.setSortVersion(bagBean.getSortVersion() + 1);
		return Procedure.Success;
	}

	private long handleUsePotion(BClientReq req) {
		long roleId = req.getRoleId();
		var role = tRole.get(roleId);
		var bagBean = tRoleBag.get(roleId);
		if (role == null || bagBean == null)
			return Procedure.LogicError;

		int potSlot = findSlotByItem(bagBean, GameConfig.ItemPotion);
		if (potSlot >= 0) {
			removeAt(bagBean, potSlot, 1);
			role.setHp(Math.min(GameConfig.PlayerMaxHp, role.getHp() + 30));
			Transaction.whileCommit(() -> ledger.item(GameConfig.ItemPotion, -1));
		} else {
			// Refresh small buff even if potion temporarily depleted
			role.setHp(Math.min(GameConfig.PlayerMaxHp, role.getHp() + 5));
		}
		// Schedule persistent Timer to clear temporary buff (with low sampling rate to avoid timer flood).
		long ver = buffVersionSeq.getAndIncrement();
		role.getBuffs().put(BuffPotionHaste, ver);
		if (req.getArg0() % 10 == 0) {
			var payload = new BTimerPayload();
			payload.setKind(GameTimers.KindBuffExpire);
			payload.setTargetId(roleId);
			payload.setSubId(BuffPotionHaste);
			payload.setVersion(ver);
			timer.schedule(TimerSpec.ofDelay(1_500L).times(1).oneByOneKey("buff_" + roleId),
					GameTimers.BuffExpireHandle.class, payload);
		}
		return Procedure.Success;
	}

	private long handleSellShop(BClientReq req) {
		long roleId = req.getRoleId();
		var role = tRole.get(roleId);
		var bagBean = tRoleBag.get(roleId);
		if (role == null || bagBean == null)
			return Procedure.LogicError;

		int slot = findNonPotionSlot(bagBean, req.getArg3());
		if (slot < 0)
			return Procedure.Success;
		var item = bagBean.getBag().get(slot);
		if (item == null || item.getCount() <= 0)
			return Procedure.Success;
		int itemId = item.getItemId();
		long gain = item.getPrice();
		removeAt(bagBean, slot, 1);
		role.setMoney(role.getMoney() + gain);
		Transaction.whileCommit(() -> {
			ledger.money(gain);
			ledger.roleMoney(roleId, gain);
			ledger.item(itemId, -1);
		});
		return Procedure.Success;
	}

	private long handleMailClaim(BClientReq req, BClientRes res) {
		long roleId = req.getRoleId();
		var role = tRole.get(roleId);
		var bagBean = tRoleBag.get(roleId);
		var social = tRoleSocial.get(roleId);
		if (role == null || bagBean == null || social == null)
			return Procedure.LogicError;

		var mailbox = openMailbox(roleId);
		var nodeIdOut = new Zeze.Util.OutLong();
		var firstNode = mailbox.getFirstNode(nodeIdOut);
		if (firstNode == null || firstNode.getValuesReadOnly().isEmpty())
			return Procedure.Success;
		var firstVal = firstNode.getValuesReadOnly().get(0);
		String key = firstVal.getId();
		var mail = mailbox.get(key);
		if (mail == null)
			return Procedure.Success;

		// Verify capacity before mutating
		for (var e : mail.getItems().entrySet()) {
			var it = e.getValue();
			if (findInsertSlot(bagBean, it.getItemId()) < 0)
				return Procedure.Success;
		}
		for (var e : mail.getItems().entrySet()) {
			var it = e.getValue();
			insertItemCopy(bagBean, it);
		}
		long money = mail.getMoney();
		if (money > 0)
			role.setMoney(role.getMoney() + money);
		mailbox.remove(key);
		social.setMailCount(Math.max(0, (int)mailbox.size()));
		res.setValue0(money);
		Transaction.whileCommit(() -> {
			mailsClaimed.increment();
			if (money > 0)
				ledger.roleMoney(roleId, money);
		});
		return Procedure.Success;
	}

	// ===== Shared-row Zipf conflict handlers (~15%) =====

	private long handleGuildSignDonate(BClientReq req) {
		long roleId = req.getRoleId();
		long donate = 5L;
		var role = tRole.get(roleId);
		if (role == null)
			return Procedure.LogicError;
		long guildId = role.getGuildId();
		var guild = tGuild.get(guildId);
		if (guild == null)
			return Procedure.LogicError;

		guild.setSignInCount(guild.getSignInCount() + 1);
		long actualDonate = role.getMoney() >= donate ? donate : 0L;
		if (actualDonate > 0) {
			role.setMoney(role.getMoney() - actualDonate);
			guild.setFund(guild.getFund() + actualDonate);
		}
		var gm = guild.getMembers().get(roleId);
		if (gm != null) {
			gm.setContribution(gm.getContribution() + actualDonate + 1);
			gm.setLastSignDay((int)(gameNow() / 60_000L));
		}
		var entry = new BLogEntry();
		entry.setSeq(allocLogSeq());
		entry.setKind(10);
		entry.setActorId(roleId);
		entry.setDelta(actualDonate);
		entry.setTimeMs(gameNow());
		entry.setNote("donate");
		guild.getRecentLogs().add(entry);
		while (guild.getRecentLogs().size() > 32)
			guild.getRecentLogs().remove(0);

		int qShard = (int)Math.floorMod(guildId, cfg.auditQueueShards);
		auditQueues[qShard].add(entry.copy());
		Transaction.whileCommit(() -> {
			queueEnqueued.increment();
			if (actualDonate > 0) {
				ledger.guildFund(actualDonate);
				ledger.roleMoney(roleId, -actualDonate);
			}
		});
		return Procedure.Success;
	}

	private long handleGuildWarehouse(BClientReq req) {
		long roleId = req.getRoleId();
		var role = tRole.get(roleId);
		var bagBean = tRoleBag.get(roleId);
		if (role == null || bagBean == null)
			return Procedure.LogicError;
		var guild = tGuild.get(role.getGuildId());
		if (guild == null)
			return Procedure.LogicError;

		int slot = Math.floorMod(req.getArg3(), 24);
		var gw = guild.getWarehouse();
		var existing = gw.get(slot);
		if (existing == null) {
			// Deposit 1 consumable/material from bag to guild warehouse
			int bagSlot = findSlotByItem(bagBean, GameConfig.ItemMaterial);
			if (bagSlot >= 0) {
				var src = bagBean.getBag().get(bagSlot);
				if (src != null) {
					var copy = buildConsumableItem(src.getItemId(), 1, src.getAddHp(), src.getPrice(), "GW");
					removeAt(bagBean, bagSlot, 1);
					gw.put(slot, copy);
				}
			}
		} else {
			// Withdraw back to role bag
			if (findInsertSlot(bagBean, existing.getItemId()) >= 0) {
				insertItemCopy(bagBean, existing);
				gw.remove(slot);
			}
		}
		return Procedure.Success;
	}

	private long handleAuctionList(BClientReq req, BClientRes res) {
		long roleId = req.getRoleId();
		int shardId = (int)Math.floorMod(req.getArg0(), cfg.auctionShards);
		long price = Math.max(10L, req.getArg1());
		var bagBean = tRoleBag.get(roleId);
		var shard = tAuctionShard.get(shardId);
		if (bagBean == null || shard == null)
			return Procedure.LogicError;

		if (shard.getActiveOrders().size() >= 64)
			return Procedure.Success; // keep shard index bounded

		int slot = findNonPotionSlot(bagBean, req.getArg3());
		if (slot < 0)
			return Procedure.Success;
		var src = bagBean.getBag().get(slot);
		if (src == null || src.getCount() <= 0)
			return Procedure.Success;

		BItem escrowItem = cloneSingleUnit(src);
		removeAt(bagBean, slot, 1);

		long orderId = allocOrderId();
		long now = gameNow();
		var order = tAuctionOrder.getOrAdd(orderId);
		order.setOrderId(orderId);
		order.setSellerId(roleId);
		order.setItem(escrowItem);
		order.setPrice(price);
		order.setShardId(shardId);
		order.setCreateTimeMs(now);
		order.setExpireTimeMs(now + 60_000L);
		order.setStatus(AuctionStatusActive);

		var payload = new BTimerPayload();
		payload.setKind(GameTimers.KindAuctionExpire);
		payload.setTargetId(orderId);
		payload.setSubId(shardId);
		String timerId = timer.schedule(
				TimerSpec.ofDelay(20_000L).times(1).oneByOneKey("auc_" + shardId),
				GameTimers.AuctionExpireHandle.class, payload);
		order.setTimerId(timerId);

		shard.getActiveOrders().put(orderId, price);
		shard.setTotalListed(shard.getTotalListed() + 1);
		res.setValue0(orderId);
		Transaction.whileCommit(() -> {
			allAuctionOrderIds.add(orderId);
			activeOrderHints[shardId].add(orderId);
		});
		return Procedure.Success;
	}

	private long handleAuctionBuy(BClientReq req, BClientRes res) {
		long buyerId = req.getRoleId();
		int shardId = (int)Math.floorMod(req.getArg0(), cfg.auctionShards);
		var shard = tAuctionShard.get(shardId);
		var buyer = tRole.get(buyerId);
		var buyerBag = tRoleBag.get(buyerId);
		if (shard == null || buyer == null || buyerBag == null)
			return Procedure.LogicError;

		Long orderId = activeOrderHints[shardId].poll();
		if (orderId == null) {
			var it = shard.getActiveOrders().keySet().iterator();
			if (it.hasNext())
				orderId = it.next();
		}
		if (orderId == null)
			return Procedure.Success;

		var order = tAuctionOrder.get(orderId);
		if (order == null || order.getStatus() != AuctionStatusActive)
			return Procedure.Success;
		if (order.getSellerId() == buyerId || buyer.getMoney() < order.getPrice())
			return Procedure.Success;
		if (findInsertSlot(buyerBag, order.getItem().getItemId()) < 0)
			return Procedure.Success;

		long price = order.getPrice();
		long sellerId = order.getSellerId();
		var boughtItem = order.getItem().copy();
		order.setStatus(AuctionStatusSold);
		shard.getActiveOrders().remove(orderId);
		shard.setTotalSold(shard.getTotalSold() + 1);

		String tid = order.getTimerId();
		if (!tid.isEmpty()) {
			timer.cancel(tid);
			timerCancelled.incrementAndGet();
		}
		buyer.setMoney(buyer.getMoney() - price);
		insertItemCopy(buyerBag, boughtItem);

		// Pay seller via LinkedMap mailbox (avoids extra cross-role lock contention on seller row).
		long mailKey = allocMailId();
		enqueueMail(sellerId, mailKey, buyerId, price, "AuctionSold", null);

		var log = new BLogEntry();
		log.setSeq(allocLogSeq());
		log.setKind(20);
		log.setActorId(buyerId);
		log.setDelta(price);
		log.setTimeMs(gameNow());
		log.setNote("buy_" + orderId);
		auditQueues[(int)Math.floorMod(shardId, cfg.auditQueueShards)].add(log);
		res.setValue0(orderId);
		Transaction.whileCommit(() -> {
			queueEnqueued.increment();
			ledger.roleMoney(buyerId, -price);
		});
		return Procedure.Success;
	}

	/** Dual-role trade using ordered lock acquisition: min(roleA, roleB) -> max(roleA, roleB). */
	private long handleTrade(BClientReq req) {
		long roleA = req.getRoleId();
		long roleB = req.getArg0();
		if (roleA == roleB || roleB < 0 || roleB >= cfg.totalRoles)
			return Procedure.Success;
		long first = Math.min(roleA, roleB);
		long second = Math.max(roleA, roleB);

		// Deterministic ordered reads prevent deadlocks across concurrent dual-role trades.
		var rFirst = tRole.get(first);
		var rSecond = tRole.get(second);
		var bFirst = tRoleBag.get(first);
		var bSecond = tRoleBag.get(second);
		if (rFirst == null || rSecond == null || bFirst == null || bSecond == null)
			return Procedure.Success;

		var rA = first == roleA ? rFirst : rSecond;
		var rB = first == roleA ? rSecond : rFirst;
		var bA = first == roleA ? bFirst : bSecond;
		var bB = first == roleA ? bSecond : bFirst;

		int slot = findSlotByItem(bA, GameConfig.ItemPotion);
		if (slot < 0)
			return Procedure.Success;
		int pay = 5;
		if (rB.getMoney() < pay)
			return Procedure.Success;
		if (findInsertSlot(bB, GameConfig.ItemPotion) < 0)
			return Procedure.Success;

		removeAt(bA, slot, 1);
		insertItem(bB, GameConfig.ItemPotion, 1);
		rA.setMoney(rA.getMoney() + pay);
		rB.setMoney(rB.getMoney() - pay);
		Transaction.whileCommit(() -> {
			ledger.roleMoney(roleA, pay);
			ledger.roleMoney(roleB, -pay);
		});
		return Procedure.Success;
	}

	// ===== Mixed query handlers (~20%: consistent get + display selectDirty) =====

	private long handleRolePanelQuery(BClientReq req, BClientRes res) {
		long roleId = req.getRoleId();
		var role = tRole.get(roleId);
		var bag = tRoleBag.get(roleId);
		var quest = tRoleQuest.get(roleId);
		if (role == null || bag == null || quest == null)
			return Procedure.LogicError;
		var mailbox = openMailbox(roleId);
		long mailSize = mailbox.size();
		res.setValue0(role.getCombatPower() + mailSize);
		res.setValue1(bag.getBag().size() + quest.getActiveQuests().size());
		return Procedure.Success;
	}

	private long handleAuctionBrowse(BClientReq req, BClientRes res) {
		int shardId = (int)Math.floorMod(req.getArg0(), cfg.auctionShards);
		var shard = tAuctionShard.selectDirty(shardId);
		int count = 0;
		if (shard != null) {
			for (long orderId : shard.getActiveOrders().keySet()) {
				var order = tAuctionOrder.selectDirty(orderId);
				if (order != null && order.getStatus() == AuctionStatusActive)
					count++;
				if (count >= 12)
					break;
			}
		}
		res.setValue1(count);
		return Procedure.Success;
	}

	private long handleRankQuery(BClientRes res) {
		var dmg = rank.getRankTotal(damageBoard).getTableValue();
		res.setValue1(dmg != null ? dmg.getRankListReadOnly().size() : 0);
		return Procedure.Success;
	}

	private long handleFriendQuery(BClientReq req, BClientRes res) {
		long roleId = req.getRoleId();
		var social = tRoleSocial.get(roleId);
		int onlineCount = 0;
		if (social != null) {
			for (long fid : social.getFriendsReadOnly().keySet()) {
				if (tSession.selectDirty(fid) != null)
					onlineCount++;
			}
		}
		res.setValue1(onlineCount);
		return Procedure.Success;
	}

	private long handleGuildQuery(BClientReq req, BClientRes res) {
		long gid = Math.floorMod(req.getArg0(), cfg.guilds) + 1L;
		var guild = tGuild.selectDirty(gid);
		if (guild != null) {
			res.setValue0(guild.getFund());
			res.setValue1(guild.getMembers().size());
		}
		return Procedure.Success;
	}

	// ===== World Boss Settlement Spike (1 deterministic burst per measurement window) =====

	public void triggerWorldBossSpike(int win) {
		long t0 = System.nanoTime();
		int batch = cfg.worldBossPlayers;
		int stride = Math.max(1, cfg.totalRoles / Math.max(1, batch));
		long errors = 0;
		for (int i = 0; i < batch; i++) {
			final long roleId = ((long)i * stride + win * 13L) % cfg.totalRoles;
			final long bonusDmg = 500L + (batch - i) * 5L;
			final long rewardMoney = 100L;
			final long mailKey = allocMailId();
			long txnT0 = System.nanoTime();
			long rc = zeze.newProcedure(() -> {
				var role = tRole.get(roleId);
				var quest = tRoleQuest.get(roleId);
				if (role == null || quest == null)
					return Procedure.Success;
				long newDmg = role.getDamageTotal() + bonusDmg;
				role.setDamageTotal(newDmg);
				quest.setWorldBossContrib(quest.getWorldBossContrib() + bonusDmg);
				rank.updateRank((int)roleId, damageBoard, roleId, new Zeze.Builtin.Game.Rank.BValueLong(newDmg));

				var rewardItem = buildConsumableItem(GameConfig.ItemPotion, 2, 30, 5, "BOSS");
				enqueueMail(roleId, mailKey, 0L, rewardMoney, "WorldBossReward", rewardItem);

				var log = new BLogEntry();
				log.setSeq(allocLogSeq());
				log.setKind(30);
				log.setActorId(roleId);
				log.setDelta(bonusDmg);
				log.setTimeMs(gameNow());
				log.setNote("boss_w" + win);
				auditQueues[(int)Math.floorMod(roleId, cfg.auditQueueShards)].add(log);
				Transaction.whileCommit(() -> {
					queueEnqueued.increment();
					ledger.money(rewardMoney);
					ledger.item(GameConfig.ItemPotion, 2);
				});
				return Procedure.Success;
			}, "GameSim.WorldBossSpike").call();
			if (rc == 0)
				sysRecorder.recordLocal(OpRecorder.OpType.worldBossSpike, win, txnT0, 0);
			else
				errors++;
		}
		if (errors > 0)
			sysRecorder.error(OpRecorder.OpType.worldBossSpike);
		if (TimelineLog.enabled)
			TimelineLog.event("worldBossSpike win=" + win + " batch=" + batch
					+ " ms=" + (System.nanoTime() - t0) / 1_000_000 + " errors=" + errors);
	}

	// ===== LinkedMap mailbox helper (must be called inside a running transaction) =====

	public LinkedMap<BMail> openMailbox(long roleId) {
		return linkedMapModule.open("l2_mail_" + roleId, BMail.class, 16);
	}

	void enqueueMail(long toRoleId, long mailKey, long fromRoleId, long money, String title, @Nullable BItem item) {
		var mailbox = openMailbox(toRoleId);
		var mail = new BMail();
		mail.setMailId(mailKey);
		mail.setFrom(fromRoleId);
		mail.setTitle(title);
		mail.setMoney(money);
		mail.setCreateTimeMs(gameNow());
		if (item != null)
			mail.getItems().put(0, item);
		mailbox.put(mailKey, mail);
		var social = tRoleSocial.get(toRoleId);
		if (social != null)
			social.setMailCount((int)mailbox.size());
		Transaction.whileCommit(mailsInserted::increment);
	}

	// ===== Background Queue consumer =====

	private void drainAuditQueues() {
		if (stopped)
			return;
		for (int s = 0; s < auditQueues.length; s++) {
			final int shard = s;
			long rc = zeze.newProcedure(() -> {
				int drained = 0;
				var q = auditQueues[shard];
				while (drained < 64 && q.poll() != null)
					drained++;
				final int fDrained = drained;
				if (fDrained > 0)
					Transaction.whileCommit(() -> queueDequeued.add(fDrained));
				return Procedure.Success;
			}, "GameSim.QueueDrain").call();
			if (rc != 0)
				logger.warn("queue drain shard {} failed rc={}", shard, rc);
		}
	}

	// ===== Heartbeat scanner =====

	private void scanHeartbeats() {
		if (stopped)
			return;
		long now = gameNow();
		for (var p : online.values()) {
			long rid = p.activeRoleId();
			if (!p.loggedIn || now - p.lastActiveGameMs <= GameConfig.HeartbeatTimeoutMs)
				continue;
			long t0 = System.nanoTime();
			long rc = zeze.newProcedure(() -> {
				tSession.remove(rid);
				Transaction.whileCommit(() -> router.unbindOnlineSocket(rid));
				return Procedure.Success;
			}, "GameSim.HbKick").call();
			sysRecorder.recordLocal(OpRecorder.OpType.hbScan, windowId, t0, 0);
			if (rc == 0) {
				online.remove(rid, p);
				kickCount.increment();
				p.kicked = true;
			}
		}
	}

	// ===== Matchmaking =====

	public void joinMatchmaking(PlayerSim p) {
		matchmaking.add(p);
		var room = new PlayerSim[GameConfig.PartySize];
		synchronized (matchmaking) {
			if (stopped || matchmaking.size() < GameConfig.PartySize)
				return;
			for (int i = 0; i < room.length; i++)
				room[i] = matchmaking.poll();
			int seq = ++roomSeq;
			var battle = new BattleRoom(this, room, seq);
			var thread = Thread.ofVirtual().name("l2-room-" + seq).unstarted(() -> {
				try {
					battle.run();
				} catch (Throwable error) {
					failure.compareAndSet(null, error);
				} finally {
					rooms.remove(Thread.currentThread());
				}
			});
			rooms.add(thread);
			thread.start();
		}
	}

	// ===== Bag helpers =====

	private int insertItem(BRoleBag bagBean, int itemId, int count) {
		var bag = bagBean.getBag();
		if (itemId == GameConfig.ItemPotion || itemId == GameConfig.ItemMaterial) {
			for (var e : bag.entrySet()) {
				var it = e.getValue();
				if (it.getItemId() == itemId) {
					it.setCount(it.getCount() + count);
					return e.getKey();
				}
			}
		}
		for (int s = 0; s < bagBean.getCapacity(); s++) {
			if (!bag.containsKey(s)) {
				var item = (itemId == GameConfig.ItemPotion || itemId == GameConfig.ItemMaterial)
						? buildConsumableItem(itemId, count, itemId == GameConfig.ItemPotion ? 30 : 0, itemPrice(itemId), "DROP")
						: buildEquipItem(itemId, count, itemId == GameConfig.ItemWeapon ? 10 : 4, itemId == GameConfig.ItemArmor ? 8 : 4, 1, 2, "DROP");
				bag.put(s, item);
				return s;
			}
		}
		return -1;
	}

	private static void insertItemCopy(BRoleBag bagBean, BItem src) {
		var bag = bagBean.getBag();
		int itemId = src.getItemId();
		if (itemId == GameConfig.ItemPotion || itemId == GameConfig.ItemMaterial) {
			for (var e : bag.entrySet()) {
				var it = e.getValue();
				if (it.getItemId() == itemId) {
					it.setCount(it.getCount() + src.getCount());
					return;
				}
			}
		}
		for (int s = 0; s < bagBean.getCapacity(); s++) {
			if (!bag.containsKey(s)) {
				bag.put(s, src.copy());
				return;
			}
		}
	}

	private static int findInsertSlot(BRoleBag bagBean, int itemId) {
		var bag = bagBean.getBag();
		if (itemId == GameConfig.ItemPotion || itemId == GameConfig.ItemMaterial) {
			for (var e : bag.entrySet())
				if (e.getValue().getItemId() == itemId)
					return e.getKey();
		}
		for (int s = 0; s < bagBean.getCapacity(); s++)
			if (!bag.containsKey(s))
				return s;
		return -1;
	}

	private static int findSlotByItem(BRoleBag bagBean, int itemId) {
		for (var e : bagBean.getBag().entrySet())
			if (e.getValue().getItemId() == itemId && e.getValue().getCount() > 0)
				return e.getKey();
		return -1;
	}

	private static int findNonPotionSlot(BRoleBag bagBean, int preferred) {
		var bag = bagBean.getBag();
		int pref = Math.floorMod(preferred, bagBean.getCapacity());
		var p = bag.get(pref);
		if (p != null && p.getItemId() != GameConfig.ItemPotion && p.getCount() > 0)
			return pref;
		for (var e : bag.entrySet()) {
			var it = e.getValue();
			if (it.getItemId() != GameConfig.ItemPotion && it.getCount() > 0)
				return e.getKey();
		}
		return -1;
	}

	private BItem cloneSingleUnit(BItem src) {
		var copy = src.copy();
		copy.setCount(1);
		copy.setUid(allocItemUid());
		return copy;
	}

	private static void removeAt(BRoleBag bagBean, int slot, int count) {
		var bag = bagBean.getBag();
		var it = bag.get(slot);
		if (it == null)
			return;
		if (it.getCount() > count)
			it.setCount(it.getCount() - count);
		else
			bag.remove(slot);
	}

	private static int itemPrice(int itemId) {
		return switch (itemId) {
			case GameConfig.ItemPotion -> 5;
			case GameConfig.ItemWeapon -> 100;
			case GameConfig.ItemArmor -> 80;
			case GameConfig.ItemMaterial -> 8;
			case GameConfig.ItemAccessory -> 60;
			default -> 1;
		};
	}

	// ===== Shutdown & Stop =====

	public void shutdown() {
		synchronized (matchmaking) {
			stopped = true;
		}
		hbScanner.stop();
		queueDrainer.stop();
	}

	void awaitRooms(long deadline) throws InterruptedException {
		for (var thread : rooms) {
			TimeUnit.NANOSECONDS.timedJoin(thread, deadline - System.nanoTime());
			if (thread.isAlive()) {
				thread.interrupt();
				failure.compareAndSet(null, new AssertionError(thread.getName() + " did not stop"));
			}
		}
	}

	/** Stops persistent timers & loopback transport before running final conservation checks. */
	public void quiesceBeforeVerify() throws Exception {
		pushEnabled = false;
		if (netStarted)
			timer.stop();
		if (transport != null) {
			transport.close();
			transport = null;
		}
		GameTimers.bindWorld(null);
	}

	public void stop() throws Exception {
		shutdown();
		quiesceBeforeVerify();
		zeze.stop();
		linkedMapModule.UnRegister();
		storage.close();
	}
}
