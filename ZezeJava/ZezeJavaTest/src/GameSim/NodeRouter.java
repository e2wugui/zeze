package GameSim;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.LongAdder;

import Zeze.Net.AsyncSocket;
import Zeze.Net.Protocol;
import org.jspecify.annotations.Nullable;

/**
 * Node routing boundary for L2_MmoGameSim.
 *
 * <p>Phase 1 uses {@link SingleNodeRouter} (all entities routed to node 0 over pooled loopback TCP).
 * Phase 2 (multi-server + GlobalCoordinator) can replace this with hash/consistent-ring routing across server nodes
 * while keeping gameplay handlers and clients unchanged.
 */
public interface NodeRouter {
	int routeRoleToNode(long roleId);

	int routeGuildToNode(long guildId);

	int routeAuctionShardToNode(int shardId);

	int selectConnIndex(long roleId, int poolSize);

	void bindOnlineSocket(long roleId, AsyncSocket socket);

	void unbindOnlineSocket(long roleId);

	@Nullable AsyncSocket lookupOnlineSocket(long roleId);

	boolean sendPush(long roleId, Protocol<?> push, boolean isChangePush);

	long changePushPackets();

	long changePushBytes();

	long battlePushPackets();

	long battlePushBytes();

	final class SingleNodeRouter implements NodeRouter {
		private final int nodeId;
		private final ConcurrentHashMap<Long, AsyncSocket> roleSockets = new ConcurrentHashMap<>();
		private final LongAdder changePushPackets = new LongAdder();
		private final LongAdder changePushBytes = new LongAdder();
		private final LongAdder battlePushPackets = new LongAdder();
		private final LongAdder battlePushBytes = new LongAdder();

		public SingleNodeRouter(int nodeId) {
			this.nodeId = nodeId;
		}

		@Override
		public int routeRoleToNode(long roleId) {
			return nodeId;
		}

		@Override
		public int routeGuildToNode(long guildId) {
			return nodeId;
		}

		@Override
		public int routeAuctionShardToNode(int shardId) {
			return nodeId;
		}

		@Override
		public int selectConnIndex(long roleId, int poolSize) {
			return (int)Math.floorMod(roleId, poolSize);
		}

		@Override
		public void bindOnlineSocket(long roleId, AsyncSocket socket) {
			roleSockets.put(roleId, socket);
		}

		@Override
		public void unbindOnlineSocket(long roleId) {
			roleSockets.remove(roleId);
		}

		@Override
		public @Nullable AsyncSocket lookupOnlineSocket(long roleId) {
			return roleSockets.get(roleId);
		}

		@Override
		public boolean sendPush(long roleId, Protocol<?> push, boolean isChangePush) {
			var so = roleSockets.get(roleId);
			if (so == null || so.isClosed())
				return false;
			int estimatedBytes = estimatePushSize(push);
			if (!push.Send(so))
				return false;
			if (isChangePush) {
				changePushPackets.increment();
				changePushBytes.add(estimatedBytes);
			} else {
				battlePushPackets.increment();
				battlePushBytes.add(estimatedBytes);
			}
			return true;
		}

		private static int estimatePushSize(Protocol<?> push) {
			// Protocol framing header (moduleId 4 + protocolId 4 + size 4) + payload size.
			return 12 + push.Argument.preAllocSize();
		}

		@Override
		public long changePushPackets() {
			return changePushPackets.sum();
		}

		@Override
		public long changePushBytes() {
			return changePushBytes.sum();
		}

		@Override
		public long battlePushPackets() {
			return battlePushPackets.sum();
		}

		@Override
		public long battlePushBytes() {
			return battlePushBytes.sum();
		}
	}
}
