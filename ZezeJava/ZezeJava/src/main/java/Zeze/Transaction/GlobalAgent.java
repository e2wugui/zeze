package Zeze.Transaction;

import java.util.Objects;

import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantLock;
import Zeze.Application;
import Zeze.Net.AsyncSocket;
import Zeze.Net.Binary;
import Zeze.Net.Connector;
import Zeze.Net.Service;
import Zeze.Serialize.ByteBuffer;
import Zeze.Services.AchillesHeelConfig;
import Zeze.Services.GlobalCacheManager.Acquire;
import Zeze.Services.GlobalCacheManager.KeepAlive;
import Zeze.Services.GlobalCacheManager.Login;
import Zeze.Services.GlobalCacheManager.NormalClose;
import Zeze.Services.GlobalCacheManager.ReLogin;
import Zeze.Services.GlobalCacheManager.Reduce;
import Zeze.Services.GlobalCacheManagerConst;
import Zeze.Util.Random;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.jetbrains.annotations.Contract;
import org.jspecify.annotations.Nullable;

/** 单点 GlobalCacheManager 的代理实现：管理多个 Agent 连接，分发 acquire/reduce 并汇总停机。 */
public final class GlobalAgent extends ReentrantLock implements IGlobalAgent {
	private static final Logger logger = LogManager.getLogger(GlobalAgent.class);
	// GCM 依赖环活锁限频告警（soak-20261130-1944 R3：群体acquire超时静默6小时不可见）。
	private static final java.util.concurrent.atomic.LongAdder acquireTimeoutCount = new java.util.concurrent.atomic.LongAdder();
	private static volatile long lastAcquireTimeoutWarnTime;

	public static final class Agent extends GlobalAgentBase {
		private final Connector connector;
		private final AtomicLong loginTimes = new AtomicLong();
		private boolean activeClose;
		private volatile long lastErrorTime;

		public Agent(Application zeze, GlobalClient client, String host, int port,
					 int globalCacheManagerHashIndex) {
			super(zeze);
			connector = new Connector(host, port, true);
			connector.userState = this;
			super.globalCacheManagerHashIndex = globalCacheManagerHashIndex;
			connector.setMaxReconnectDelay(AchillesHeelConfig.reconnectTimer);
			client.getConfig().addConnector(connector);
		}

		@Override
		protected void cancelPending() {
			// 非Raft版本没有Pending，不需要执行操作。以后如果实现了Pending，需要实现Cancel。
		}

		@Override
		public void keepAlive() {
			new KeepAlive().Send(connector.TryGetReadySocket(), rpc -> {
				if (!rpc.isTimeout() && rpc.getResultCode() == 0)
					setActiveTime(System.currentTimeMillis()); // KeepAlive.Response
				return 0;
			}, getConfig().keepAliveTimeout);
		}

		public AtomicLong getLoginTimes() {
			return loginTimes;
		}

		public int getGlobalCacheManagerHashIndex() {
			return globalCacheManagerHashIndex;
		}

		@Contract("_, _ -> fail")
		private static void throwException(String msg, @Nullable Throwable cause) {
			var txn = Transaction.getCurrent();
			if (txn != null && !txn.isCompleted())
				txn.throwAbort(msg, cause);
			throw new IllegalStateException(msg, cause);
		}

		void verifyFastFail() {
			if (System.currentTimeMillis() - lastErrorTime < getConfig().serverFastErrorPeriod)
				throwException("GlobalAgent In FastErrorPeriod", null); // abort
		}

		void setFastFail() {
			var now = System.currentTimeMillis();
			if (now - lastErrorTime > getConfig().serverFastErrorPeriod)
				lastErrorTime = now;
		}

		public AsyncSocket connect() {
			try {
				var so = connector.TryGetReadySocket();
				return so != null ? so : connector.WaitReady();
			} catch (Throwable e) { // rethrow RuntimeException
				setFastFail();
				throwException("GlobalAgent Login Failed", e);
				throw e; // never run here
			}
		}

		public void close() {
			try {
				lock();
				try {
					// 简单保护一下重复主动调用 Close
					if (activeClose)
						return;
					activeClose = true;
				} finally {
					unlock();
				}
				var ready = connector.TryGetReadySocket();
				if (ready != null)
					new NormalClose().SendForWait(ready).await();
			} finally {
				connector.stop(); // 正常关闭，先设置这个，以后 OnSocketClose 的时候判断做不同的处理。
			}
		}

		@Override
		public void startRelease(Application zeze, @Nullable Runnable endAction) {
			super.startRelease(zeze, endAction);
			var socket = connector.TryGetReadySocket();
			if (socket != null)
				socket.close();
		}
	}

	private final Application zeze;
	private final GlobalClient client;
	private final Agent [] agents;

	public Agent [] getAgents() {
		return agents;
	}

	@Override
	public int getAgentCount() {
		return agents.length;
	}

	@Override
	public GlobalAgentBase getAgent(int index) {
		return agents[index];
	}

	public GlobalAgent(Application app, String [] hostNameOrAddress, int port) {
		zeze = app;

		client = new GlobalClient(this, zeze);

		client.AddFactoryHandle(Reduce.TypeId_, new Service.ProtocolFactoryHandle<>(
				Reduce::new, this::processReduceRequest, TransactionLevel.None, DispatchMode.Critical));
		client.AddFactoryHandle(Acquire.TypeId_, new Service.ProtocolFactoryHandle<>(
				Acquire::new, null, TransactionLevel.None, DispatchMode.Direct));
		client.AddFactoryHandle(Login.TypeId_, new Service.ProtocolFactoryHandle<>(
				Login::new, null, TransactionLevel.None, DispatchMode.Critical));
		client.AddFactoryHandle(ReLogin.TypeId_, new Service.ProtocolFactoryHandle<>(
				ReLogin::new, null, TransactionLevel.None, DispatchMode.Critical));
		client.AddFactoryHandle(NormalClose.TypeId_, new Service.ProtocolFactoryHandle<>(
				NormalClose::new, null, TransactionLevel.None, DispatchMode.Direct));
		client.AddFactoryHandle(KeepAlive.TypeId_, new Service.ProtocolFactoryHandle<>(
				KeepAlive::new, null, TransactionLevel.None, DispatchMode.Direct));

		agents = new Agent[hostNameOrAddress.length];
		for (int i = 0; i < hostNameOrAddress.length; i++) {
			var hp = hostNameOrAddress[i].split("_", -1);
			agents[i] = new Agent(zeze, client, hp[0], hp.length > 1 ? Integer.parseInt(hp[1]) : port, i);
		}
	}

	public Application getZeze() {
		return zeze;
	}

	public GlobalClient getClient() {
		return client;
	}

	@Override
	public int getGlobalCacheManagerHashIndex(Binary gkey) {
		return Integer.remainderUnsigned(gkey.hashCode(), agents.length);
	}

	@Override
	public @Nullable AcquireResult acquire(Binary gkey, int state, boolean fresh, boolean noWait) {
		var agent = agents[getGlobalCacheManagerHashIndex(gkey)];
		if (agent.isReleasing()) {
			agent.setFastFail();
			var trans = Transaction.getCurrent();
			if (trans == null || trans.isCompleted())
				throw new GoBackZeze("Acquire In Releasing");
			trans.throwAbort("Acquire In Releasing", null);
		}
		if (getZeze().getConfig().getEnableGlobalFastFail())
			agent.verifyFastFail();
		var socket = agent.connect();
		// 单次请求失败只打断外层事务，不关闭连接。
		var rpc = new Acquire(gkey, state);
		if (fresh)
			rpc.setResultCode(GlobalCacheManagerConst.AcquireFreshSource);
		try {
			if (noWait) {
				rpc.Send(socket);
				return null;
			}
			// 超时加随机抖动错峰：跨进程依赖环中各事务以相同acquireTimeout集体超时→集体abort→
			// 集体重堵，同步活锁永不解环（soak-20261130-1944 R3实锤：145登录+61提交事务park 6小时，
			// 日志完全静默）。任一事务先超时abort即释放其在飞占用，对端reduce得以完成，
			// GCM授予pending的acquire→级联解环。抖动每次取号重新随机，相位随机游走不再同步。
			var acquireTimeout = agent.getConfig().acquireTimeout;
			var timeout = acquireTimeout + Random.getInstance().nextInt(Math.max(1, acquireTimeout));
			rpc.SendForWait(socket, timeout).get();
		} catch (Throwable e) { // rethrow GoBackZeze
			agent.setFastFail(); // 一般是超时失败，此时必须进入快速失败模式。
			var trans = Transaction.getCurrent();
			if (trans == null || trans.isCompleted())
				throw new GoBackZeze("Acquire Failed", e);
			// 限频告警：此路径原本无任何日志，GCM依赖环活锁不可见（同案取证6小时才定位）。
			acquireTimeoutCount.increment();
			var nowMs = System.currentTimeMillis();
			if (nowMs - lastAcquireTimeoutWarnTime >= 1000) {
				lastAcquireTimeoutWarnTime = nowMs;
				logger.warn("Acquire timeout, count={} (rate-limited 1/s): {}",
						acquireTimeoutCount.sumThenReset(), e.toString());
			}
			trans.throwAbort("Acquire Failed", e);
		}
		if (!rpc.isTimeout())
			agent.setActiveTime(System.currentTimeMillis()); // Acquire.Response

		if (rpc.getResultCode() == GlobalCacheManagerConst.AcquireModifyFailed
				|| rpc.getResultCode() == GlobalCacheManagerConst.AcquireShareFailed) {
			var tableId = (int)ByteBuffer.ToLong(gkey.bytesUnsafe(), gkey.getOffset(), Math.min(4, gkey.size()));
			var msg = "Acquire Failed: " + gkey + " tableId=" + tableId;
			var trans = Transaction.getCurrent();
			if (trans == null || trans.isCompleted())
				throw new GoBackZeze(msg);
			trans.throwAbort(msg, null);
		}
		var rc = rpc.getResultCode();
		state = rpc.Result.state;
		return //rc == 0 ? AcquireResult.getSuccessResult(state) :
				new AcquireResult(rc, state, rpc.Result.reducedTid);
	}

	public int processReduceRequest(Reduce rpc) {
		switch (rpc.Argument.state) {
		case GlobalCacheManagerConst.StateInvalid: {
			var bb = ByteBuffer.Wrap(Objects.requireNonNull(rpc.Argument.globalKey));
			var tableId = bb.ReadInt4();
			var table1 = zeze.getTable(tableId);
			if (table1 == null) {
				logger.warn("ReduceInvalid Table Not Found={},ServerId={}",
						tableId, zeze.getConfig().getServerId());
				// 本地没有找到表格看作成功。
				rpc.Result.globalKey = rpc.Argument.globalKey;
				rpc.Result.state = GlobalCacheManagerConst.StateInvalid;
				rpc.SendResultCode(0);
			} else
				table1.reduceInvalid(rpc, bb);
			break;
		}
		case GlobalCacheManagerConst.StateShare: {
			var bb = ByteBuffer.Wrap(Objects.requireNonNull(rpc.Argument.globalKey));
			var tableId = bb.ReadInt4();
			var table = zeze.getTable(tableId);
			if (table == null) {
				logger.warn("ReduceShare Table Not Found={},ServerId={}",
						tableId, zeze.getConfig().getServerId());
				// 本地没有找到表格看作成功。
				rpc.Result.globalKey = rpc.Argument.globalKey;
				rpc.Result.state = GlobalCacheManagerConst.StateInvalid;
				rpc.SendResultCode(0);
			} else
				table.reduceShare(rpc, bb);
			break;
		}
		default:
			rpc.Result = rpc.Argument;
			rpc.SendResultCode(GlobalCacheManagerConst.ReduceErrorState);
			break;
		}
		return 0;
	}

	public void start() throws Exception {
		lock();
		try {
			client.start();

			for (var agent : agents) {
				try {
					agent.connect();
				} catch (Throwable ex) { // logger.error
					// 允许部分GlobalCacheManager连接错误时，继续启动程序，虽然后续相关事务都会失败。
					logger.error("GlobalAgent.Connect", ex);
				}
			}
		} finally {
			unlock();
		}
	}

	@Override
	public void stop() throws Exception {
		lock();
		try {
			for (var agent : agents) {
				try {
					agent.close();
				} catch (Exception e) { // logger.error
					// 尽力关闭每个 agent，单个失败不阻断其余 agent 与停机流程。
					logger.error("GlobalAgent.Stop Agent={}",
							agent.getGlobalCacheManagerHashIndex(), e);
				}
			}
			client.stop();
		} finally {
			unlock();
		}
	}
}
