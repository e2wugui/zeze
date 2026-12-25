package GameSim;

import java.util.Objects;
import java.util.Random;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.TimeUnit;

import demo.Game.BClientReq;
import org.jspecify.annotations.Nullable;

/**
 * Simulated virtual player slot driving the L2_MmoGameSim workload over pooled loopback TCP.
 *
 * <p>Implements realistic session rotation: after staying online for ~{@code cfg.sessionDurationSec}
 * (jittered per slot), the player logs out, returns its {@code roleId} to the offline pool,
 * and logs back in with another offline role to exercise table cache eviction & RocksDB reloads.
 */
final class PlayerSim implements Runnable {
	private static final org.apache.logging.log4j.Logger logger =
			org.apache.logging.log4j.LogManager.getLogger(PlayerSim.class);

	final GameWorld world;
	final GameConfig cfg;
	final int slotIndex;
	private final OpRecorder rec;
	private final Random rng;

	private volatile long roleId = -1;
	private long roleGuildId = 1;
	private long nextSwapNanos;

	final ConcurrentLinkedQueue<Object> inbox = new ConcurrentLinkedQueue<>();
	volatile int equipAtk = 10;
	volatile int hpMirror = GameConfig.PlayerMaxHp;
	volatile long lastActiveGameMs;
	volatile boolean loggedIn;
	volatile boolean kicked;
	volatile boolean inRoom;
	private volatile @Nullable CompletableFuture<@Nullable Void> roomFuture;

	static final class LootEvent {
		final long roleId, exp, damage, money;
		final int itemId, count;
		LootEvent(long roleId, long exp, long damage, int itemId, int count, long money) {
			this.roleId = roleId;
			this.exp = exp;
			this.damage = damage;
			this.itemId = itemId;
			this.count = count;
			this.money = money;
		}
	}

	static final class DeathEvent {
		final long roleId, moneyLoss;
		DeathEvent(long roleId, long moneyLoss) {
			this.roleId = roleId;
			this.moneyLoss = moneyLoss;
		}
	}

	static LootEvent rollLoot(Random rng, long roleId, long exp, long damage) {
		int roll = rng.nextInt(100);
		if (roll < 40)
			return new LootEvent(roleId, exp, damage, GameConfig.ItemPotion, 1 + rng.nextInt(2), 0);
		if (roll < 55)
			return new LootEvent(roleId, exp, damage, GameConfig.ItemMaterial, 1 + rng.nextInt(2), 0);
		if (roll < 65)
			return new LootEvent(roleId, exp, damage, rng.nextBoolean() ? GameConfig.ItemWeapon : GameConfig.ItemArmor, 1, 0);
		if (roll < 80)
			return new LootEvent(roleId, exp, damage, 0, 0, 20 + rng.nextInt(30));
		return new LootEvent(roleId, exp, damage, 0, 0, 0);
	}

	PlayerSim(GameWorld world, int slotIndex) {
		this.world = world;
		this.cfg = world.cfg;
		this.slotIndex = slotIndex;
		this.rec = OpRecorder.create(slotIndex);
		this.rng = new Random(0x5EED_0000L + slotIndex);
	}

	long activeRoleId() {
		return roleId;
	}

	boolean isStillRole(long expectedRoleId) {
		return loggedIn && roleId == expectedRoleId;
	}

	@Override
	public void run() {
		try {
			Thread.sleep(cfg.wall((long)(rng.nextDouble() * GameConfig.LoginRampMs)));
			loginNewRole();
			while (!world.stopped) {
				try {
					step();
				} catch (InterruptedException ie) {
					Thread.currentThread().interrupt();
					break;
				} catch (Throwable e) {
					if (world.markLoopError())
						logger.error("player loop exception (first)", e);
					rec.error(OpRecorder.OpType.heartbeat);
				}
			}
		} catch (InterruptedException ignored) {
		} finally {
			if (loggedIn && roleId >= 0) {
				logoutCurrentRole();
				world.returnOfflineRole(roleId);
				roleId = -1;
			}
		}
	}

	private void step() throws Exception {
		drainInbox();
		if (kicked) {
			kicked = false;
			loggedIn = false;
			if (roleId >= 0) {
				world.online.remove(roleId, this);
				world.returnOfflineRole(roleId);
				roleId = -1;
			}
			loginNewRole();
			return;
		}
		// Session rotation: periodically log out and pick an offline role from the pool.
		if (!inRoom && world.totalSwapAllowed() && System.nanoTime() >= nextSwapNanos && loggedIn) {
			long old = roleId;
			if (logoutCurrentRole()) {
				long next = world.swapOnlineRole(old);
				roleId = next;
				if (!doLogin(next)) {
					world.returnOfflineRole(next);
					roleId = -1;
					loginNewRole();
				}
			}
		}
		long now = world.gameNow();
		if (loggedIn && now - lastActiveGameMs >= GameConfig.HeartbeatPeriodMs)
			sendHeartbeat(now);
		if (inRoom) {
			try {
				Objects.requireNonNull(roomFuture).get(cfg.wall(500), TimeUnit.MILLISECONDS);
			} catch (java.util.concurrent.TimeoutException ignored) {
			} catch (java.util.concurrent.ExecutionException ignored) {
			}
			return;
		}
		if (loggedIn)
			idleActivity();
		think();
	}

	private void think() throws InterruptedException {
		Thread.sleep(cfg.wall(GameConfig.ThinkMinMs
				+ (long)(rng.nextDouble() * (GameConfig.ThinkMaxMs - GameConfig.ThinkMinMs))));
	}

	private void loginNewRole() {
		if (loggedIn)
			return;
		long picked = world.pollOfflineRole();
		roleId = picked;
		if (!doLogin(picked)) {
			world.returnOfflineRole(picked);
			roleId = -1;
		}
	}

	private boolean doLogin(long targetRoleId) {
		var req = baseReq(OpRecorder.OpType.login, targetRoleId);
		var res = send(OpRecorder.OpType.login, req);
		if (res == null)
			return false;
		roleGuildId = res.getValue0();
		lastActiveGameMs = world.gameNow();
		loggedIn = true;
		hpMirror = GameConfig.PlayerMaxHp;
		// Spread session swaps evenly across [0.5x, 1.5x] of configured sessionDurationSec.
		double jitter = 0.5 + rng.nextDouble();
		nextSwapNanos = System.nanoTime() + TimeUnit.SECONDS.toNanos((long)(cfg.sessionDurationSec * jitter));
		world.online.put(targetRoleId, this);
		return true;
	}

	private boolean logoutCurrentRole() {
		long rid = roleId;
		if (rid < 0)
			return false;
		var req = baseReq(OpRecorder.OpType.logout, rid);
		send(OpRecorder.OpType.logout, req);
		loggedIn = false;
		world.online.remove(rid, this);
		return true;
	}

	private void sendHeartbeat(long now) {
		var req = baseReq(OpRecorder.OpType.heartbeat, roleId);
		req.setArg0(now);
		if (send(OpRecorder.OpType.heartbeat, req) != null)
			lastActiveGameMs = now;
	}

	private void drainInbox() {
		Object ev;
		while ((ev = inbox.poll()) != null) {
			if (!loggedIn)
				continue;
			if (ev instanceof LootEvent e && e.roleId == roleId) {
				var req = baseReq(OpRecorder.OpType.loot, roleId);
				req.setArg0(e.exp);
				req.setArg1(e.damage);
				req.setArg2(e.money);
				req.setArg3(e.itemId);
				req.setArg4(e.count);
				send(OpRecorder.OpType.loot, req);
			} else if (ev instanceof DeathEvent e && e.roleId == roleId) {
				var req = baseReq(OpRecorder.OpType.loot, roleId);
				req.setArg2(e.moneyLoss);
				req.setArg4(-1); // negative count encodes death penalty
				send(OpRecorder.OpType.loot, req);
			}
		}
	}

	private void idleActivity() {
		int r = rng.nextInt(GameConfig.WIdleSum);
		if ((r -= GameConfig.WQuestProgress) < 0) {
			var req = baseReq(OpRecorder.OpType.questProgress, roleId);
			req.setArg0(rng.nextInt(6));
			req.setArg1(rng.nextLong(1_000_000L));
			send(OpRecorder.OpType.questProgress, req);
		} else if ((r -= GameConfig.WBagEnhance) < 0) {
			var req = baseReq(OpRecorder.OpType.bagEnhance, roleId);
			req.setArg3(rng.nextInt(cfg.equipSlots));
			req.setArg4(rng.nextInt(cfg.bagInitialSlots));
			send(OpRecorder.OpType.bagEnhance, req);
		} else if ((r -= GameConfig.WUsePotion) < 0) {
			var req = baseReq(OpRecorder.OpType.usePotion, roleId);
			req.setArg0(rng.nextInt(100));
			send(OpRecorder.OpType.usePotion, req);
		} else if ((r -= GameConfig.WSellShop) < 0) {
			var req = baseReq(OpRecorder.OpType.sellShop, roleId);
			req.setArg3(rng.nextInt(cfg.bagInitialSlots));
			send(OpRecorder.OpType.sellShop, req);
		} else if ((r -= GameConfig.WMailClaim) < 0) {
			send(OpRecorder.OpType.mailClaim, baseReq(OpRecorder.OpType.mailClaim, roleId));
		} else if ((r -= GameConfig.WAdventure) < 0) {
			roomFuture = new CompletableFuture<>();
			inRoom = true;
			world.joinMatchmaking(this);
		} else if ((r -= GameConfig.WGuildSignDonate) < 0) {
			var req = baseReq(OpRecorder.OpType.guildSignDonate, roleId);
			req.setArg0(roleGuildId);
			send(OpRecorder.OpType.guildSignDonate, req);
		} else if ((r -= GameConfig.WGuildWarehouse) < 0) {
			var req = baseReq(OpRecorder.OpType.guildWarehouse, roleId);
			req.setArg3(rng.nextInt(24));
			send(OpRecorder.OpType.guildWarehouse, req);
		} else if ((r -= GameConfig.WAuctionList) < 0) {
			var req = baseReq(OpRecorder.OpType.auctionList, roleId);
			req.setArg0(world.auctionShardZipf.sample(rng.nextDouble()));
			req.setArg1(20 + rng.nextInt(80));
			req.setArg3(rng.nextInt(cfg.bagInitialSlots));
			send(OpRecorder.OpType.auctionList, req);
		} else if ((r -= GameConfig.WAuctionBuy) < 0) {
			var req = baseReq(OpRecorder.OpType.auctionBuy, roleId);
			req.setArg0(world.auctionShardZipf.sample(rng.nextDouble()));
			send(OpRecorder.OpType.auctionBuy, req);
		} else if ((r -= GameConfig.WTrade) < 0) {
			long partner = rng.nextInt(cfg.totalRoles);
			if (partner != roleId) {
				var req = baseReq(OpRecorder.OpType.trade, roleId);
				req.setArg0(partner);
				send(OpRecorder.OpType.trade, req);
			}
		} else if ((r -= GameConfig.WRolePanelQuery) < 0) {
			send(OpRecorder.OpType.rolePanelQuery, baseReq(OpRecorder.OpType.rolePanelQuery, roleId));
		} else if ((r -= GameConfig.WAuctionBrowse) < 0) {
			var req = baseReq(OpRecorder.OpType.auctionBrowse, roleId);
			req.setArg0(world.auctionShardZipf.sample(rng.nextDouble()));
			send(OpRecorder.OpType.auctionBrowse, req);
		} else if ((r -= GameConfig.WRankQuery) < 0) {
			send(OpRecorder.OpType.rankQuery, baseReq(OpRecorder.OpType.rankQuery, roleId));
		} else if ((r -= GameConfig.WFriendQuery) < 0) {
			send(OpRecorder.OpType.friendQuery, baseReq(OpRecorder.OpType.friendQuery, roleId));
		} else {
			var req = baseReq(OpRecorder.OpType.guildQuery, roleId);
			req.setArg0(world.guildZipf.sample(rng.nextDouble()));
			send(OpRecorder.OpType.guildQuery, req);
		}
	}

	void roomDone(long expectedRoleId) {
		if (roleId == expectedRoleId || !inRoom) {
			inRoom = false;
			var f = roomFuture;
			if (f != null)
				f.complete(null);
		}
	}

	private BClientReq baseReq(OpRecorder.OpType op, long targetRoleId) {
		var req = new BClientReq();
		req.setRoleId(targetRoleId);
		req.setOpCode(op.ordinal());
		return req;
	}

	private demo.Game.@Nullable BClientRes send(OpRecorder.OpType op, BClientReq req) {
		var transport = world.transport();
		if (transport == null)
			return null;
		int win = rec.begin(world);
		req.setWindowId(win);
		long t0 = System.nanoTime();
		req.setClientSendNanos(t0);
		try {
			var rpc = transport.sendRpc(req, 30_000);
			long e2eUs = Math.max(0L, (System.nanoTime() - t0) / 1000L);
			var res = rpc.Result;
			rec.record(op, win, e2eUs, res.getDispatchWaitUs(), res.getProcUs(), res.getRedoCount());
			if (TimelineLog.enabled && e2eUs >= TimelineLog.thresholdUs)
				TimelineLog.slowOp(op.name(), e2eUs, win);
			if (rpc.getResultCode() != 0 || res.getCode() != 0) {
				rec.error(op);
				return null;
			}
			return res;
		} catch (Throwable ex) {
			long e2eUs = Math.max(0L, (System.nanoTime() - t0) / 1000L);
			rec.record(op, win, e2eUs, 0L, e2eUs, 0);
			rec.error(op);
			if (world.markLoopError())
				logger.error("rpc send failed op={} role={}", op, req.getRoleId(), ex);
			return null;
		} finally {
			rec.end();
		}
	}
}
