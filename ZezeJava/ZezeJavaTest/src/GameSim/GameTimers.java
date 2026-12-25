package GameSim;

import java.util.concurrent.atomic.AtomicReference;

import Zeze.Component.TimerContext;
import Zeze.Component.TimerHandle;
import Zeze.Transaction.Transaction;
import demo.Game.BTimerPayload;
import org.jspecify.annotations.Nullable;

/**
 * Persistent {@link Zeze.Component.Timer} handlers for L2_MmoGameSim:
 * <ul>
 *   <li>{@link AuctionExpireHandle}: cancels expired listing, removes from shard index, refunds item via LinkedMap mail.</li>
 *   <li>{@link BuffExpireHandle}: removes expired temporary buff from {@code tRole.Buffs}.</li>
 * </ul>
 */
public final class GameTimers {
	public static final int KindAuctionExpire = 1;
	public static final int KindBuffExpire = 2;

	private static final AtomicReference<@Nullable GameWorld> ACTIVE_WORLD = new AtomicReference<>();

	private GameTimers() {
	}

	static void bindWorld(@Nullable GameWorld world) {
		ACTIVE_WORLD.set(world);
	}

	public static final class AuctionExpireHandle implements TimerHandle {
		@Override
		public void onTimer(TimerContext context) {
			var world = ACTIVE_WORLD.get();
			if (world == null || world.stopped)
				return;
			if (!(context.customData instanceof BTimerPayload payload))
				return;
			long orderId = payload.getTargetId();
			long t0 = System.nanoTime();
			var order = world.tAuctionOrder.get(orderId);
			if (order == null || order.getStatus() != GameWorld.AuctionStatusActive)
				return;
			order.setStatus(GameWorld.AuctionStatusExpired);
			var shard = world.tAuctionShard.get(order.getShardId());
			if (shard != null)
				shard.getActiveOrders().remove(orderId);
			var refundItem = order.getItem().copy();
			long sellerId = order.getSellerId();
			long mailKey = world.allocMailId();
			world.enqueueMail(sellerId, mailKey, 0L, 0L, "AuctionExpired", refundItem);
			int win = world.windowId;
			Transaction.whileCommit(() -> world.sysRecorder.recordLocal(OpRecorder.OpType.auctionExpire, win, t0, 0));
		}
	}

	public static final class BuffExpireHandle implements TimerHandle {
		@Override
		public void onTimer(TimerContext context) {
			var world = ACTIVE_WORLD.get();
			if (world == null || world.stopped)
				return;
			if (!(context.customData instanceof BTimerPayload payload))
				return;
			long roleId = payload.getTargetId();
			int buffId = payload.getSubId();
			long expectedVer = payload.getVersion();
			long t0 = System.nanoTime();
			var role = world.tRole.get(roleId);
			if (role == null)
				return;
			Long curVer = role.getBuffs().get(buffId);
			if (curVer != null && curVer == expectedVer)
				role.getBuffs().remove(buffId);
			int win = world.windowId;
			Transaction.whileCommit(() -> world.sysRecorder.recordLocal(OpRecorder.OpType.buffExpire, win, t0, 0));
		}
	}
}
