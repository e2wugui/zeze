package Zeze.Transaction;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantLock;
import Zeze.Application;
import Zeze.Net.AsyncSocket;
import Zeze.Net.Binary;
import Zeze.Net.Connector;
import Zeze.Net.Service;
import Zeze.Serialize.ByteBuffer;
import Zeze.Services.AchillesHeelConfig;
import Zeze.Services.GcmLeaseCoordinator;
import Zeze.Services.GlobalCacheManager.Acquire;
import Zeze.Services.GlobalCacheManager.BAchillesHeelConfig;
import Zeze.Services.GlobalCacheManager.KeepAlive;
import Zeze.Services.GlobalCacheManager.Login;
import Zeze.Services.GlobalCacheManager.NormalClose;
import Zeze.Services.GlobalCacheManager.ReLogin;
import Zeze.Services.GlobalCacheManager.Reclaim;
import Zeze.Services.GlobalCacheManager.Reduce;
import Zeze.Services.GlobalCacheManagerConst;
import Zeze.Util.BootClock;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.jetbrains.annotations.Contract;
import org.jspecify.annotations.Nullable;

/**
 * 单点/分片 GlobalCacheManager 代理实现（范式 D · gcm-direct）：
 * <ul>
 *     <li>每个分片单进程生命周期仅建立一次 {@code (permissionEpoch)}，基于 {@link BootClock} 维护 30s 读租约；</li>
 *     <li>热路径通过全局 {@code minLeaseDeadlineBootNanos} 做 ~2ns 无锁校验；</li>
 *     <li>维护 {@code shareGen} 实现热备切主 {@code RECLAIM} 时 O(1) {@code StateShare} 失效与 {@code Modify}-Only 上报。</li>
 * </ul>
 */
public final class GlobalAgent extends ReentrantLock implements IGlobalAgent {
	private static final Logger logger = LogManager.getLogger(GlobalAgent.class);
	private static final IOException keepAliveTimeoutException = new IOException("GlobalAgent KeepAlive timeout");

	public enum LeaseState {
		UNBOUND,
		ACTIVE,
		DRAINING,
		RELEASED,
		TAINTED_HALT
	}

	public static final class Agent extends GlobalAgentBase {
		private final GlobalAgent owner;
		private final Connector connector;
		private final AtomicLong loginTimes = new AtomicLong();
		private boolean activeClose;
		private volatile long lastErrorTime;

		// 范式 D 租约与栅栏状态
		private volatile LeaseState leaseState = LeaseState.UNBOUND;
		private volatile boolean leaseEnabled;
		private volatile long permissionEpoch;
		private volatile long gcmTerm;
		private volatile String deploymentId = "default";
		private volatile int leaseDurationMs = AchillesHeelConfig.DEFAULT_LEASE_DURATION_MS;
		private volatile long leaseDurationNanos = TimeUnit.MILLISECONDS.toNanos(AchillesHeelConfig.DEFAULT_LEASE_DURATION_MS);
		private volatile long lastConfirmedSendBootNanos;
		private volatile long leaseDeadlineBootNanos = Long.MAX_VALUE;
		private volatile LeaseFence.@Nullable SlotTokenPool slotTokenPool;
		private final AtomicBoolean softProtectTriggered = new AtomicBoolean();
		private final ConcurrentHashMap.KeySetView<Binary, Boolean> modifyKeys = ConcurrentHashMap.newKeySet();

		public Agent(GlobalAgent owner, Application zeze, GlobalClient client, String host, int port,
					 int globalCacheManagerHashIndex) {
			super(zeze);
			this.owner = owner;
			connector = new Connector(host, port, true);
			connector.userState = this;
			super.globalCacheManagerHashIndex = globalCacheManagerHashIndex;
			connector.setInitialReconnectDelay(200);
			connector.setMaxReconnectDelay(AchillesHeelConfig.reconnectTimer);
			client.getConfig().addConnector(connector);
		}

		GlobalAgent getGlobalAgent() {
			return owner;
		}

		Connector getConnector() {
			return connector;
		}

		public LeaseState getLeaseState() {
			return leaseState;
		}

		@Override
		public boolean isLeaseEnabled() {
			return leaseEnabled;
		}

		@Override
		public boolean isLeaseActiveOrDraining() {
			var s = leaseState;
			return leaseEnabled && (s == LeaseState.ACTIVE || s == LeaseState.DRAINING);
		}

		public long getPermissionEpoch() {
			return permissionEpoch;
		}

		public long getGcmTerm() {
			return gcmTerm;
		}

		public String getDeploymentId() {
			return deploymentId;
		}

		public int getLeaseDurationMs() {
			return leaseDurationMs;
		}

		@Override
		public long getLeaseDurationNanos() {
			return leaseDurationNanos;
		}

		@Override
		public long getLastConfirmedSendBootNanos() {
			return lastConfirmedSendBootNanos;
		}

		@Override
		public long getLeaseDeadlineBootNanos() {
			return leaseDeadlineBootNanos;
		}

		@Override
		public long getLeaseElapsedMillis() {
			if (!leaseEnabled || lastConfirmedSendBootNanos == 0L)
				return super.getLeaseElapsedMillis();
			return Math.max(0L, TimeUnit.NANOSECONDS.toMillis(BootClock.bootTimeNanos() - lastConfirmedSendBootNanos));
		}

		@Override
		public int getLeaseDaemonTimeoutMs() {
			return leaseEnabled ? Math.min(AchillesHeelConfig.DEFAULT_SOFT_PROTECT_IDLE_MS, leaseDurationMs / 2)
					: super.getLeaseDaemonTimeoutMs();
		}

		@Override
		public int getLeaseKillTimeoutMs() {
			return leaseEnabled ? leaseDurationMs + 3_000 : super.getLeaseKillTimeoutMs();
		}

		@Override
		public boolean tryMarkSoftProtectTriggered() {
			return softProtectTriggered.compareAndSet(false, true);
		}

		public LeaseFence.SlotTokenPool requireSlotTokenPool() {
			var pool = slotTokenPool;
			if (pool == null)
				throw new IllegalStateException("Lease SlotTokenPool not initialized for shard=" + globalCacheManagerHashIndex);
			return pool;
		}

		void onModifyAcquired(Binary gkey) {
			modifyKeys.add(gkey);
		}

		void onModifyReleased(Binary gkey) {
			modifyKeys.remove(gkey);
		}

		List<Binary> snapshotModifyKeys() {
			return new ArrayList<>(modifyKeys);
		}

		/** Login 握手成功后在锁内一次性建立单调 epoch 与 30s 读租约。 */
		boolean onLoginSuccess(AsyncSocket so, long sendBootNanos, BAchillesHeelConfig res) {
			lock();
			try {
				if (so.isClosed() || connector.getSocket() != so)
					return false;
				if (leaseState == LeaseState.TAINTED_HALT || leaseState == LeaseState.RELEASED)
					return false;
				if (leaseState != LeaseState.UNBOUND) {
					markTaintedAndHaltLocked("Duplicate Login on already-bound shard=" + globalCacheManagerHashIndex);
					return false;
				}
				if (res.leaseEnabled) {
					int durMs = res.leaseDurationMs > 0 ? res.leaseDurationMs : AchillesHeelConfig.DEFAULT_LEASE_DURATION_MS;
					int slots = res.fenceSlotCount > 0 ? res.fenceSlotCount : LeaseFence.DEFAULT_SLOT_COUNT;
					leaseEnabled = true;
					permissionEpoch = res.permissionEpoch;
					gcmTerm = res.gcmTerm;
					deploymentId = res.deploymentId.isEmpty() ? "default" : res.deploymentId;
					leaseDurationMs = durMs;
					leaseDurationNanos = TimeUnit.MILLISECONDS.toNanos(durMs);
					slotTokenPool = new LeaseFence.SlotTokenPool(slots);
					lastConfirmedSendBootNanos = sendBootNanos;
					leaseDeadlineBootNanos = sendBootNanos + leaseDurationNanos;
					softProtectTriggered.set(false);
					leaseState = LeaseState.ACTIVE;
				}
				setActiveTime(System.currentTimeMillis());
				loginTimes.incrementAndGet();
			} finally {
				unlock();
			}
			owner.recomputeMinLeaseDeadline();
			initialize(res.maxNetPing, res.serverProcessTime, res.serverReleaseTimeout);
			return true;
		}

		/** ReLogin 成功后在锁内校验连接归属并续期；若切换了新 GCM 任期同步更新 gcmTerm。 */
		boolean onReLoginSuccess(AsyncSocket so, long sendBootNanos, long newGcmTerm) {
			lock();
			try {
				if (so.isClosed() || connector.getSocket() != so)
					return false;
				if (leaseState != LeaseState.ACTIVE && leaseState != LeaseState.DRAINING)
					return false;
				if (leaseEnabled && isExpiredLocked(BootClock.bootTimeNanos())) {
					markTaintedAndHaltLocked("ReLogin reply arrived after lease expiry on shard=" + globalCacheManagerHashIndex);
					return false;
				}
				if (newGcmTerm > gcmTerm)
					gcmTerm = newGcmTerm;
				renewLeaseLocked(sendBootNanos);
				loginTimes.incrementAndGet();
			} finally {
				unlock();
			}
			owner.recomputeMinLeaseDeadline();
			return true;
		}

		void renewLeaseOnConfirmedRpc(long sendBootNanos) {
			if (!leaseEnabled) {
				setActiveTime(System.currentTimeMillis());
				return;
			}
			lock();
			try {
				if (leaseState != LeaseState.ACTIVE && leaseState != LeaseState.DRAINING)
					return;
				if (isExpiredLocked(BootClock.bootTimeNanos())) {
					markTaintedAndHaltLocked("Late RPC reply arrived after lease expiry on shard=" + globalCacheManagerHashIndex);
					return;
				}
				renewLeaseLocked(sendBootNanos);
			} finally {
				unlock();
			}
			owner.recomputeMinLeaseDeadline();
		}

		private void renewLeaseLocked(long sendBootNanos) {
			if (sendBootNanos > lastConfirmedSendBootNanos)
				lastConfirmedSendBootNanos = sendBootNanos;
			long candidateDeadline = sendBootNanos + leaseDurationNanos;
			if (candidateDeadline > leaseDeadlineBootNanos || leaseDeadlineBootNanos == Long.MAX_VALUE)
				leaseDeadlineBootNanos = candidateDeadline;
			softProtectTriggered.set(false);
			setActiveTime(System.currentTimeMillis());
		}

		private boolean isExpiredLocked(long nowBootNanos) {
			if (GcmLeaseCoordinator.isUnsafeDebugLeaseDisabled())
				return false;
			return nowBootNanos >= leaseDeadlineBootNanos;
		}

		void assertLeaseValidOrHalt() {
			if (!leaseEnabled)
				return;
			var s = leaseState;
			if (s == LeaseState.TAINTED_HALT) {
				zeze.haltNow(44001, "GCM lease tainted on shard=" + globalCacheManagerHashIndex);
				return;
			}
			if ((s == LeaseState.ACTIVE || s == LeaseState.DRAINING)
					&& !GcmLeaseCoordinator.isUnsafeDebugLeaseDisabled()
					&& BootClock.bootTimeNanos() >= leaseDeadlineBootNanos) {
				markTaintedAndHalt("GCM read lease expired on shard=" + globalCacheManagerHashIndex);
			}
		}

		@Override
		public void markTaintedAndHalt(String reason) {
			lock();
			try {
				markTaintedAndHaltLocked(reason);
			} finally {
				unlock();
			}
		}

		private void markTaintedAndHaltLocked(String reason) {
			leaseState = LeaseState.TAINTED_HALT;
			leaseDeadlineBootNanos = Long.MIN_VALUE;
			owner.anyTainted = true;
			owner.minLeaseDeadlineBootNanos = Long.MIN_VALUE;
			zeze.haltNow(44002, reason);
		}

		void beginDraining() {
			lock();
			try {
				if (leaseState == LeaseState.ACTIVE)
					leaseState = LeaseState.DRAINING;
			} finally {
				unlock();
			}
		}

		void markReleased() {
			lock();
			try {
				if (leaseState != LeaseState.TAINTED_HALT) {
					leaseState = LeaseState.RELEASED;
					leaseDeadlineBootNanos = Long.MAX_VALUE;
				}
			} finally {
				unlock();
			}
			owner.recomputeMinLeaseDeadline();
		}

		@Override
		protected void cancelPending() {
		}

		@Override
		public void keepAlive() {
			assertLeaseValidOrHalt();
			var so = connector.TryGetReadySocket();
			if (so == null)
				return;
			long sendBoot = BootClock.bootTimeNanos();
			var rpc = new KeepAlive();
			rpc.setIgnoreDebugTimeout(true);
			int timeoutMs = leaseEnabled
					? Math.min(getConfig().keepAliveTimeout, Math.max(500, leaseDurationMs / 6))
					: getConfig().keepAliveTimeout;
			rpc.Send(so, r -> {
				if (r.isTimeout()) {
					// 超时主动断开疑似半开 TCP 连接，触发 200ms 快速重连。
					so.close(keepAliveTimeoutException);
					return 0;
				}
				long rc = r.getResultCode();
				if (rc == GlobalCacheManagerConst.SessionRevoked
						|| rc == GlobalCacheManagerConst.EpochMismatch) {
					if (connector.getSocket() == so || isLeaseActiveOrDraining()) {
						try {
							markTaintedAndHalt("KeepAlive permanently rejected: code=" + rc);
						} catch (Application.LeaseHaltedError ignored) {
						}
					}
					return 0;
				}
				if (rc == 0) {
					try {
						renewLeaseOnConfirmedRpc(sendBoot);
					} catch (Application.LeaseHaltedError ignored) {
					}
				}
				return 0;
			}, timeoutMs);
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
				throwException("GlobalAgent In FastErrorPeriod", null);
		}

		void setFastFail() {
			var now = System.currentTimeMillis();
			if (now - lastErrorTime > getConfig().serverFastErrorPeriod)
				lastErrorTime = now;
		}

		public AsyncSocket connect() {
			assertLeaseValidOrHalt();
			try {
				var so = connector.TryGetReadySocket();
				return so != null ? so : connector.WaitReady();
			} catch (Application.LeaseHaltedError halted) {
				throw halted;
			} catch (Throwable e) {
				setFastFail();
				throwException("GlobalAgent Login Failed", e);
				throw e;
			}
		}

		public void close() {
			boolean closedCleanly = false;
			try {
				lock();
				try {
					if (activeClose)
						return;
					activeClose = true;
					if (leaseState == LeaseState.ACTIVE)
						leaseState = LeaseState.DRAINING;
				} finally {
					unlock();
				}
				if (leaseState == LeaseState.UNBOUND) {
					closedCleanly = true;
				} else {
					var ready = connector.TryGetReadySocket();
					if (ready != null) {
						var nc = new NormalClose();
						nc.setIgnoreDebugTimeout(true);
						nc.SendForWait(ready).await();
						if (nc.getResultCode() == 0)
							closedCleanly = true;
					}
				}
			} finally {
				connector.stop();
				if (closedCleanly)
					markReleased();
			}
		}

		@Override
		public void startRelease(Application zeze, @Nullable Runnable endAction) {
			if (leaseEnabled) {
				// 范式 D 严禁走旧 Releaser，直接熔断由 DB 栅栏接管。
				markTaintedAndHalt("Legacy startRelease forbidden under Paradigm-D lease");
				return;
			}
			super.startRelease(zeze, endAction);
			var socket = connector.TryGetReadySocket();
			if (socket != null)
				socket.close();
		}
	}

	private final Application zeze;
	private final GlobalClient client;
	private final Agent[] agents;

	// 热路径无锁门禁状态（~2ns 检查）
	private volatile boolean anyLeaseEnabled;
	private volatile boolean anyTainted;
	private volatile long minLeaseDeadlineBootNanos = Long.MAX_VALUE;
	// 全局 StateShare 世代号：任意分片热备切主 RECLAIM 时递增，O(1) 失效所有旧 Share 缓存
	private volatile int shareGen = 1;

	public Agent[] getAgents() {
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

	public GlobalAgent(Application app, String[] hostNameOrAddress, int port) {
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
		client.AddFactoryHandle(Reclaim.TypeId_, new Service.ProtocolFactoryHandle<>(
				Reclaim::new, null, TransactionLevel.None, DispatchMode.Critical));
		client.AddFactoryHandle(NormalClose.TypeId_, new Service.ProtocolFactoryHandle<>(
				NormalClose::new, null, TransactionLevel.None, DispatchMode.Direct));
		client.AddFactoryHandle(KeepAlive.TypeId_, new Service.ProtocolFactoryHandle<>(
				KeepAlive::new, null, TransactionLevel.None, DispatchMode.Direct));

		agents = new Agent[hostNameOrAddress.length];
		for (int i = 0; i < hostNameOrAddress.length; i++) {
			var hp = hostNameOrAddress[i].split("_", -1);
			agents[i] = new Agent(this, zeze, client, hp[0], hp.length > 1 ? Integer.parseInt(hp[1]) : port, i);
		}
	}

	void recomputeMinLeaseDeadline() {
		boolean enabled = false;
		boolean tainted = anyTainted;
		long minDeadline = Long.MAX_VALUE;
		for (var a : agents) {
			if (a.isLeaseEnabled()) {
				enabled = true;
				var st = a.getLeaseState();
				if (st == LeaseState.TAINTED_HALT)
					tainted = true;
				else if (st == LeaseState.ACTIVE || st == LeaseState.DRAINING)
					minDeadline = Math.min(minDeadline, a.getLeaseDeadlineBootNanos());
			}
		}
		anyLeaseEnabled = enabled;
		if (tainted) {
			anyTainted = true;
			minLeaseDeadlineBootNanos = Long.MIN_VALUE;
		} else {
			minLeaseDeadlineBootNanos = minDeadline;
		}
	}

	/** 热备切主 RECLAIM 前原子递增 shareGen，使本地全部 StateShare 缓存 O(1) 立即失效。 */
	int invalidateAllShares() {
		lock();
		try {
			//noinspection NonAtomicOperationOnVolatileField
			return ++shareGen;
		} finally {
			unlock();
		}
	}

	@Override
	public int getShareGen() {
		return shareGen;
	}

	@Override
	public boolean isAnyLeaseEnabled() {
		return anyLeaseEnabled;
	}

	@Override
	public boolean isAnyLeaseTainted() {
		return anyTainted;
	}

	@Override
	public long getMinLeaseDeadlineBootNanos() {
		return minLeaseDeadlineBootNanos;
	}

	@Override
	public void assertAllLeasesValidOrHalt() {
		if (!anyLeaseEnabled)
			return;
		if (anyTainted) {
			zeze.haltNow(44001, "GCM lease tainted");
			return;
		}
		if (BootClock.bootTimeNanos() >= minLeaseDeadlineBootNanos
				&& !GcmLeaseCoordinator.isUnsafeDebugLeaseDisabled()) {
			markAllTaintedAndHalt("GCM read lease expired");
		}
	}

	public void markAllTaintedAndHalt(String reason) {
		anyTainted = true;
		minLeaseDeadlineBootNanos = Long.MIN_VALUE;
		for (var a : agents) {
			if (a.isLeaseEnabled())
				a.leaseState = LeaseState.TAINTED_HALT;
		}
		zeze.haltNow(44002, reason);
	}

	@Override
	public void onModifyAcquired(Binary gkey) {
		agents[getGlobalCacheManagerHashIndex(gkey)].onModifyAcquired(gkey);
	}

	@Override
	public void onModifyReleased(Binary gkey) {
		agents[getGlobalCacheManagerHashIndex(gkey)].onModifyReleased(gkey);
	}

	@Override
	public void beginDraining() {
		for (var a : agents)
			a.beginDraining();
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
		assertAllLeasesValidOrHalt();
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
		// 在 connect() 返回后（已完成任何 RECLAIM）、发送前捕获 shareGen 与 sendBoot。
		int capturedShareGen = shareGen;
		long sendBoot = BootClock.bootTimeNanos();
		var rpc = new Acquire(gkey, state);
		rpc.setIgnoreDebugTimeout(true);
		if (fresh)
			rpc.setResultCode(GlobalCacheManagerConst.AcquireFreshSource);
		try {
			if (noWait) {
				rpc.Send(socket);
				return null;
			}
			rpc.SendForWait(socket, agent.getConfig().acquireTimeout).get();
		} catch (Application.LeaseHaltedError halted) {
			throw halted;
		} catch (Throwable e) {
			agent.setFastFail();
			var trans = Transaction.getCurrent();
			if (trans == null || trans.isCompleted())
				throw new GoBackZeze("Acquire Failed", e);
			trans.throwAbort("Acquire Failed", e);
		}

		var rc = rpc.getResultCode();
		if (rc == GlobalCacheManagerConst.SessionRevoked || rc == GlobalCacheManagerConst.EpochMismatch) {
			agent.markTaintedAndHalt("Acquire permanently rejected: code=" + rc);
		}
		if (rc == GlobalCacheManagerConst.GcmReclaiming || rc == GlobalCacheManagerConst.GcmNotLeader) {
			var msg = "Acquire transient GCM state: code=" + rc + " key=" + gkey;
			var trans = Transaction.getCurrent();
			if (trans == null || trans.isCompleted())
				throw new GoBackZeze(msg);
			trans.throwAbort(msg, null);
		}

		// 仅授权类成功应答（Share/Modify 且非超时、非 StateInvalid 释放）才续期读租约。
		if (!rpc.isTimeout() && state != GlobalCacheManagerConst.StateInvalid
				&& (rc == 0
				|| rc == GlobalCacheManagerConst.AcquireShareAlreadyIsModify
				|| rc == GlobalCacheManagerConst.AcquireModifyAlreadyIsModify)) {
			agent.renewLeaseOnConfirmedRpc(sendBoot);
		}

		if (rc == GlobalCacheManagerConst.AcquireModifyFailed
				|| rc == GlobalCacheManagerConst.AcquireShareFailed) {
			var tableId = (int)ByteBuffer.ToLong(gkey.bytesUnsafe(), gkey.getOffset(), Math.min(4, gkey.size()));
			var msg = "Acquire Failed: " + gkey + " tableId=" + tableId;
			var trans = Transaction.getCurrent();
			if (trans == null || trans.isCompleted())
				throw new GoBackZeze(msg);
			trans.throwAbort(msg, null);
		}

		int resultState = rpc.Result.state;
		var result = new AcquireResult(rc, resultState, rpc.Result.reducedTid, capturedShareGen);
		if (result.isSuccess() && resultState == GlobalCacheManagerConst.StateModify) {
			// 在应答落地瞬间立即登记 Modify 键，确保后续若切主 RECLAIM 绝不遗漏。
			agent.onModifyAcquired(gkey);
		}
		return result;
	}

	public int processReduceRequest(Reduce rpc) {
		try {
			assertAllLeasesValidOrHalt();
		} catch (Application.LeaseHaltedError halted) {
			rpc.Result.globalKey = rpc.Argument.globalKey;
			rpc.Result.state = GlobalCacheManagerConst.StateReduceException;
			rpc.SendResultCode(GlobalCacheManagerConst.SessionRevoked);
			return 0;
		}
		switch (rpc.Argument.state) {
		case GlobalCacheManagerConst.StateInvalid: {
			var bb = ByteBuffer.Wrap(rpc.Argument.globalKey);
			var tableId = bb.ReadInt4();
			var table1 = zeze.getTable(tableId);
			if (table1 == null) {
				logger.warn("ReduceInvalid Table Not Found={},ServerId={}",
						tableId, zeze.getConfig().getServerId());
				onModifyReleased(rpc.Argument.globalKey);
				rpc.Result.globalKey = rpc.Argument.globalKey;
				rpc.Result.state = GlobalCacheManagerConst.StateInvalid;
				rpc.SendResultCode(0);
			} else {
				table1.reduceInvalid(rpc, bb);
			}
			break;
		}
		case GlobalCacheManagerConst.StateShare: {
			var bb = ByteBuffer.Wrap(rpc.Argument.globalKey);
			var tableId = bb.ReadInt4();
			var table = zeze.getTable(tableId);
			if (table == null) {
				logger.warn("ReduceShare Table Not Found={},ServerId={}",
						tableId, zeze.getConfig().getServerId());
				onModifyReleased(rpc.Argument.globalKey);
				rpc.Result.globalKey = rpc.Argument.globalKey;
				rpc.Result.state = GlobalCacheManagerConst.StateInvalid;
				rpc.SendResultCode(0);
			} else {
				table.reduceShare(rpc, bb);
			}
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
				} catch (Throwable ex) {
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
				} catch (Exception e) {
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
