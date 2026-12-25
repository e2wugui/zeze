package GameSim;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.LongAdder;

/**
 * Conservation shadow ledger for L2_MmoGameSim.
 * Tracks net system mints/burns across money, items, and guild funds.
 */
public final class Ledger {
	private final LongAdder moneyNet = new LongAdder();
	private final LongAdder guildFundNet = new LongAdder();
	private final ConcurrentHashMap<Integer, LongAdder> itemNet = new ConcurrentHashMap<>();
	private final ConcurrentHashMap<Long, LongAdder> roleMoney = new ConcurrentHashMap<>();

	public void money(long delta) {
		moneyNet.add(delta);
	}

	public void guildFund(long delta) {
		guildFundNet.add(delta);
	}

	public void roleMoney(long roleId, long delta) {
		roleMoney.computeIfAbsent(roleId, k -> new LongAdder()).add(delta);
	}

	public long roleMoneyOf(long roleId) {
		var a = roleMoney.get(roleId);
		return a == null ? 0 : a.sum();
	}

	public void item(int itemId, long delta) {
		itemNet.computeIfAbsent(itemId, k -> new LongAdder()).add(delta);
	}

	public long moneyNet() {
		return moneyNet.sum();
	}

	public long guildFundNet() {
		return guildFundNet.sum();
	}

	public long itemNet(int itemId) {
		var a = itemNet.get(itemId);
		return a == null ? 0 : a.sum();
	}

	public ConcurrentHashMap<Integer, LongAdder> items() {
		return itemNet;
	}
}
