package GameSim;

import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.LongAdder;

import Zeze.Application;
import Zeze.Net.AsyncSocket;
import Zeze.Net.Protocol;
import Zeze.Net.Service;
import Zeze.Net.TcpSocket;
import Zeze.Serialize.ByteBuffer;
import Zeze.Transaction.Procedure;
import Zeze.Transaction.TransactionLevel;
import Zeze.Util.TaskCompletionSource;
import Zeze.Util.TaskOneByOneByKey;
import Zeze.Util.TaskSpec;
import demo.Game.BClientReq;
import demo.Game.BClientRes;
import org.jspecify.annotations.Nullable;

/**
 * Real loopback TCP transport pool simulating Linkd aggregation (8..16 multiplexed connections).
 *
 * <p>Server side decodes {@link GameProtocol.GameRpc}, extracts {@code roleId}, dispatches serially
 * per {@code roleId} via {@link TaskOneByOneByKey} into a Zeze {@link Procedure}, and writes the
 * response back over the loopback socket.
 */
public final class GameNetTransport implements AutoCloseable {
	@FunctionalInterface
	public interface ServerRpcHandler {
		long handle(BClientReq req, BClientRes res, AsyncSocket sender, int[] redoOut) throws Exception;
	}

	private final GameConfig cfg;
	private final NodeRouter router;
	private final ServerRpcHandler handler;
	private final TaskOneByOneByKey oneByOne;
	private final Service server;
	private final Service client;
	private final AsyncSocket[] clientSockets;
	private final int port;

	private final LongAdder clientChangePushRecv = new LongAdder();
	private final LongAdder clientBattlePushRecv = new LongAdder();
	private final LongAdder clientRpcSent = new LongAdder();
	private final LongAdder serverRpcDone = new LongAdder();

	public GameNetTransport(Application zeze, GameConfig cfg, NodeRouter router, ServerRpcHandler handler)
			throws Exception {
		this.cfg = cfg;
		this.router = router;
		this.handler = handler;
		this.oneByOne = new TaskOneByOneByKey(8192);

		this.server = new GameServerService(zeze);
		this.server.AddFactoryHandle(GameProtocol.TypeIdGameRpc,
				new Service.ProtocolFactoryHandle<>(GameProtocol.GameRpc::new, null, TransactionLevel.Serializable));

		var listener = (TcpSocket)server.newServerSocket("127.0.0.1", 0, null);
		this.port = Objects.requireNonNull(listener.getLocalInet()).getPort();

		int poolSize = cfg.connPoolSize;
		@SuppressWarnings("unchecked")
		TaskCompletionSource<AsyncSocket>[] ready = new TaskCompletionSource[poolSize];
		for (int i = 0; i < poolSize; i++)
			ready[i] = new TaskCompletionSource<>();
		var connIdx = new AtomicInteger();

		this.client = new Service("L2GameSim.ClientPool") {
			@Override
			public void OnSocketConnected(AsyncSocket so) throws Exception {
				super.OnSocketConnected(so);
				int idx = connIdx.getAndIncrement();
				if (idx < ready.length)
					ready[idx].setResult(so);
			}
		};
		this.client.AddFactoryHandle(GameProtocol.TypeIdGameRpc,
				new Service.ProtocolFactoryHandle<>(GameProtocol.GameRpc::new, null, TransactionLevel.None));
		this.client.AddFactoryHandle(GameProtocol.TypeIdChangePush,
				new Service.ProtocolFactoryHandle<>(GameProtocol.ChangePush::new, p -> {
					clientChangePushRecv.increment();
					return Procedure.Success;
				}, TransactionLevel.None));
		this.client.AddFactoryHandle(GameProtocol.TypeIdBattlePush,
				new Service.ProtocolFactoryHandle<>(GameProtocol.BattlePush::new, p -> {
					clientBattlePushRecv.increment();
					return Procedure.Success;
				}, TransactionLevel.None));

		this.clientSockets = new AsyncSocket[poolSize];
		for (int i = 0; i < poolSize; i++) {
			client.newClientSocket("127.0.0.1", port, null, null);
		}
		for (int i = 0; i < poolSize; i++) {
			clientSockets[i] = Objects.requireNonNull(ready[i].get(10, TimeUnit.SECONDS),
					"loopback connection #" + i + " timed out");
		}
	}

	public int port() {
		return port;
	}

	public int poolSize() {
		return clientSockets.length;
	}

	public long clientChangePushRecv() {
		return clientChangePushRecv.sum();
	}

	public long clientBattlePushRecv() {
		return clientBattlePushRecv.sum();
	}

	public long clientRpcSent() {
		return clientRpcSent.sum();
	}

	public long serverRpcDone() {
		return serverRpcDone.sum();
	}

	/** Sends a GameRpc over the role's multiplexed loopback connection and waits for response. */
	public GameProtocol.GameRpc sendRpc(BClientReq req, int timeoutMs) throws Exception {
		int idx = router.selectConnIndex(req.getRoleId(), clientSockets.length);
		var so = clientSockets[idx];
		var rpc = new GameProtocol.GameRpc();
		rpc.Argument.assign(req);
		clientRpcSent.increment();
		rpc.SendForWait(so, timeoutMs).get(timeoutMs + 5_000L, TimeUnit.MILLISECONDS);
		return rpc;
	}

	@Override
	public void close() throws Exception {
		try {
			client.stop();
		} finally {
			try {
				oneByOne.shutdown(false);
			} finally {
				server.stop();
			}
		}
	}

	private final class GameServerService extends Service {
		private final Application app;

		GameServerService(Application app) {
			super("L2GameSim.Server", app);
			this.app = app;
		}

		@Override
		public void dispatchProtocol(long typeId, ByteBuffer bb,
									 ProtocolFactoryHandle<?> factoryHandle,
									 @Nullable AsyncSocket so) throws Exception {
			if (typeId != GameProtocol.TypeIdGameRpc || so == null) {
				super.dispatchProtocol(typeId, bb, factoryHandle, so);
				return;
			}
			// Copy raw wire bytes on IO thread, extract roleId, dispatch serially by roleId.
			long recvNanos = System.nanoTime();
			var bytesCopy = bb.Copy();
			var headerProbe = ByteBuffer.Wrap(bytesCopy);
			var probeRpc = new GameProtocol.GameRpc();
			probeRpc.decode(headerProbe);
			long roleId = probeRpc.Argument.getRoleId();
			int opCode = probeRpc.Argument.getOpCode();
			String procName = "GameSim." + opName(opCode);

			TaskSpec.ofAction(() -> {
				long procStartNanos = System.nanoTime();
				long dispatchWaitUs = Math.max(0L, (procStartNanos - recvNanos) / 1000L);
				int[] attempt = {0};
				var rpcHolder = new GameProtocol.GameRpc[1];
				long rc;
				try {
					rc = app.newProcedure(() -> {
						int curAttempt = attempt[0]++;
						var rpc = new GameProtocol.GameRpc();
						rpc.decode(ByteBuffer.Wrap(bytesCopy));
						rpc.setSender(so);
						rpcHolder[0] = rpc;
						int[] redoOut = {Math.max(0, curAttempt)};
						long resCode = handler.handle(rpc.Argument, rpc.Result, so, redoOut);
						rpc.Result.setCode(resCode);
						return resCode;
					}, procName, factoryHandle.Level).call();
				} catch (Throwable ex) {
					rc = Procedure.Exception;
					if (rpcHolder[0] == null) {
						var fallback = new GameProtocol.GameRpc();
						fallback.decode(ByteBuffer.Wrap(bytesCopy));
						fallback.setSender(so);
						rpcHolder[0] = fallback;
					}
					rpcHolder[0].Result.setCode(rc);
				}
				long procUs = Math.max(0L, (System.nanoTime() - procStartNanos) / 1000L);
				var reply = rpcHolder[0];
				if (reply != null) {
					reply.Result.setCode(rc);
					reply.Result.setDispatchWaitUs(dispatchWaitUs);
					reply.Result.setProcUs(procUs);
					reply.Result.setRedoCount(Math.max(0, attempt[0] - 1));
					reply.SendResult();
				}
				serverRpcDone.increment();
			}).name(procName).executeOneByOne(roleId, oneByOne);
		}
	}

	private static String opName(int opCode) {
		var ops = OpRecorder.OpType.values();
		return opCode >= 0 && opCode < ops.length ? ops[opCode].name() : "op" + opCode;
	}
}
