package GameSim;

import java.util.Arrays;
import java.util.Random;

/**
 * In-memory combat state machine (never touches tables directly).
 * Sends lightweight {@link GameProtocol.BattlePush} sync packets over the loopback TCP pool
 * on each combat tick, and delivers deterministic loot/death events to party members.
 */
final class BattleRoom implements Runnable {
	private final GameWorld world;
	private final GameConfig cfg;
	private final PlayerSim[] party;
	private final long[] memberRoleIds;
	private final Random rng;
	private final int roomId;
	private final int[] monsterHp = new int[GameConfig.MonsterCount];
	private final long[] dmgSinceKill = new long[GameConfig.PartySize];
	private long tickSeq;

	BattleRoom(GameWorld world, PlayerSim[] party, int seq) {
		this.world = world;
		this.cfg = world.cfg;
		this.party = party;
		this.memberRoleIds = new long[party.length];
		for (int i = 0; i < party.length; i++)
			this.memberRoleIds[i] = party[i].activeRoleId();
		this.roomId = seq;
		this.rng = new Random(seq * 1_000_003L);
	}

	@Override
	public void run() {
		try {
			Arrays.fill(monsterHp, GameConfig.MonsterHp);
			while (!world.stopped && aliveMonsters() > 0) {
				tick();
				Thread.sleep(cfg.wall(GameConfig.RoomTickMs));
			}
		} catch (InterruptedException interrupted) {
			Thread.currentThread().interrupt();
			if (!world.stopped)
				throw new IllegalStateException("battle room interrupted early", interrupted);
		} finally {
			for (int i = 0; i < party.length; i++)
				party[i].roomDone(memberRoleIds[i]);
		}
	}

	private int aliveMonsters() {
		int n = 0;
		for (int hp : monsterHp)
			if (hp > 0)
				++n;
		return n;
	}

	private int randomAliveMonster() {
		int n = aliveMonsters();
		if (n == 0)
			return -1;
		int k = rng.nextInt(n);
		for (int i = 0; i < monsterHp.length; i++) {
			if (monsterHp[i] > 0 && k-- == 0)
				return i;
		}
		return -1;
	}

	private void tick() {
		tickSeq++;
		for (int i = 0; i < party.length; i++) {
			var p = party[i];
			long roleId = memberRoleIds[i];
			if (!p.isStillRole(roleId))
				continue;
			int m = randomAliveMonster();
			if (m < 0)
				break;
			int atk = GameConfig.PlayerBaseAtk + p.equipAtk;
			int dmg = Math.max(1, (int)(atk * (0.8 + rng.nextDouble() * 0.4)) - GameConfig.MonsterDef);
			monsterHp[m] -= dmg;
			dmgSinceKill[i] += dmg;
			if (monsterHp[m] <= 0) {
				for (int j = 0; j < party.length; j++) {
					long damage = dmgSinceKill[j];
					dmgSinceKill[j] = 0;
					if (party[j].isStillRole(memberRoleIds[j]))
						party[j].inbox.add(PlayerSim.rollLoot(rng, memberRoleIds[j], 8 + rng.nextInt(5), damage));
				}
			}
		}
		if (tickSeq % 2 == 0) {
			int idx = rng.nextInt(party.length);
			var victim = party[idx];
			long victimRoleId = memberRoleIds[idx];
			if (victim.isStillRole(victimRoleId)) {
				int hp = victim.hpMirror - GameConfig.MonsterAtk;
				if (hp <= 0) {
					hp = GameConfig.PlayerMaxHp / 2;
					victim.inbox.add(new PlayerSim.DeathEvent(victimRoleId, 10));
				}
				victim.hpMirror = hp;
			}
		}
		broadcastTick();
	}

	private void broadcastTick() {
		int alive = aliveMonsters();
		for (int i = 0; i < party.length; i++) {
			long roleId = memberRoleIds[i];
			if (!party[i].isStillRole(roleId))
				continue;
			var push = new GameProtocol.BattlePush();
			push.Argument.setRoomId(roomId);
			push.Argument.setTickSeq(tickSeq);
			push.Argument.setAliveMonsters(alive);
			push.Argument.setHp0(party.length > 0 ? party[0].hpMirror : 0);
			push.Argument.setHp1(party.length > 1 ? party[1].hpMirror : 0);
			push.Argument.setHp2(party.length > 2 ? party[2].hpMirror : 0);
			push.Argument.setHp3(party.length > 3 ? party[3].hpMirror : 0);
			push.Argument.setRoleId(roleId);
			world.router.sendPush(roleId, push, false);
		}
	}
}
