package Zeze.Transaction;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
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
	private static final IOException transientGcmErrorException = new IOException("GlobalAgent transient GCM state");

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
		private volatile boolean reclaimPending;
		private volatile long gcmTerm;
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

		@Override
		protected void onSummaryTainted() {
			owner.markSummaryTainted();
		}

		@Override
		protected void onSummaryRecompute() {
			owner.recomputeMinLeaseDeadline();
		}

		GlobalAgent getGlobalAgent() {
			return owner;
		}

		Connector getConnector() {
			return connector;
		}

		boolean isActiveClose() {
			return activeClose;
		}

		public long getGcmTerm() {
			return gcmTerm;
		}

		void onModifyAcquired(Binary gkey) {
			modifyKeys.add(gkey);
		}

		/** 校验本 Acquire 发起时的 gcmTerm 仍未切主再登记 Modify 键，防范跨越 RECLAIM 的滞后 Modify 应答漏报。 */
		boolean onModifyAcquiredIfSameTerm(Binary gkey, long expectedGcmTerm) {
			lock();
			try {
				if (leaseState != LeaseState.ACTIVE && leaseState != LeaseState.DRAINING)
					return false;
				if (leaseEnabled && gcmTerm != expectedGcmTerm)
					return false;
				modifyKeys.add(gkey);
				return true;
			} finally {
				unlock();
			}
		}

		void onModifyReleased(Binary gkey) {
			lock();
			try {
				modifyKeys.remove(gkey);
			} finally {
				unlock();
			}
		}

		List<Binary> snapshotModifyKeys() {
			lock();
			try {
				return new ArrayList<>(modifyKeys);
			} finally {
				unlock();
			}
		}

		/** Login 握手成功后在锁内一次性建立单调 epoch 与 30s 读租约（fail-closed：拒绝 leaseEnabled=false）。 */
		boolean onLoginSuccess(AsyncSocket so, long sendBootNanos, BAchillesHeelConfig res) {
			boolean duplicateHalt = false;
			boolean expiredHalt = false;
			lock();
			try {
				if (activeClose || so.isClosed() || connector.getSocket() != so)
					return false;
				if (leaseState == LeaseState.TAINTED_HALT || leaseState == LeaseState.RELEASED)
					return false;
				if (leaseState != LeaseState.UNBOUND) {
					markTaintedStateLocked();
					duplicateHalt = true;
				} else if (!res.leaseEnabled) {
					logger.error("Login rejected (fail-closed): GCM returned leaseEnabled=false on shard={}",
							globalCacheManagerHashIndex);
					return false;
				} else {
					gcmTerm = res.gcmTerm;
					initBoundLeaseLocked(res.permissionEpoch, res.deploymentId, res.leaseDurationMs,
							res.fenceSlotCount, sendBootNanos);
					if (isExpiredLocked(BootClock.bootTimeNanos())) {
						markTaintedStateLocked();
						expiredHalt = true;
					}
				}
			} finally {
				unlock();
			}
			if (duplicateHalt) {
				zeze.haltNow(44002, "Duplicate Login on already-bound shard=" + globalCacheManagerHashIndex);
				return false;
			}
			if (expiredHalt) {
				zeze.haltNow(44002, "Login reply arrived after lease expiry on shard=" + globalCacheManagerHashIndex);
				return false;
			}
			owner.recomputeMinLeaseDeadline();
			initialize(res.maxNetPing, res.serverProcessTime, res.serverReleaseTimeout);
			return true;
		}

		/** ReLogin 成功后在锁内校验连接归属并更新 gcmTerm；仅当无需 RECLAIM（renewLease=true）时才续期读租约。 */
		boolean onReLoginSuccess(AsyncSocket so, long sendBootNanos, long newGcmTerm, boolean renewLease) {
			boolean expiredHalt = false;
			lock();
			try {
				if (activeClose || so.isClosed() || connector.getSocket() != so)
					return false;
				if (leaseState != LeaseState.ACTIVE && leaseState != LeaseState.DRAINING)
					return false;
				if (newGcmTerm < gcmTerm)
					return false;
				if (leaseEnabled && isExpiredLocked(BootClock.bootTimeNanos())) {
					markTaintedStateLocked();
					expiredHalt = true;
				} else {
					if (newGcmTerm > gcmTerm)
						gcmTerm = newGcmTerm;
					reclaimPending = !renewLease;
					if (renewLease)
						renewLeaseLocked(sendBootNanos);
					loginTimes.incrementAndGet();
				}
			} finally {
				unlock();
			}
			if (expiredHalt) {
				zeze.haltNow(44002, "ReLogin reply arrived after lease expiry on shard=" + globalCacheManagerHashIndex);
				return false;
			}
			if (renewLease)
				owner.recomputeMinLeaseDeadline();
			return true;
		}

		/** Modify-Only RECLAIM 成功后在锁内校验连接归属、状态与 gcmTerm，通过才清除 pending 并续期读租约。 */
		boolean onReclaimSuccess(AsyncSocket so, long sendBootNanos, long expectedGcmTerm) {
			if (!leaseEnabled) {
				setActiveTime(System.currentTimeMillis());
				return !activeClose && !so.isClosed() && connector.getSocket() == so;
			}
			boolean expiredHalt = false;
			boolean accepted = false;
			lock();
			try {
				if (activeClose || so.isClosed() || connector.getSocket() != so)
					return false;
				if (leaseState != LeaseState.ACTIVE && leaseState != LeaseState.DRAINING)
					return false;
				if (gcmTerm != expectedGcmTerm)
					return false;
				if (isExpiredLocked(BootClock.bootTimeNanos())) {
					markTaintedStateLocked();
					expiredHalt = true;
				} else {
					reclaimPending = false;
					renewLeaseLocked(sendBootNanos);
					accepted = true;
				}
			} finally {
				unlock();
			}
			if (expiredHalt) {
				zeze.haltNow(44002, "Reclaim reply arrived after lease expiry on shard=" + globalCacheManagerHashIndex);
				return false;
			}
			if (accepted)
				owner.recomputeMinLeaseDeadline();
			return accepted;
		}

		void renewLeaseOnConfirmedRpc(long sendBootNanos) {
			renewLeaseOnConfirmedRpc(sendBootNanos, gcmTerm);
		}

		void renewLeaseOnConfirmedRpc(long sendBootNanos, long expectedGcmTerm) {
			if (!leaseEnabled) {
				setActiveTime(System.currentTimeMillis());
				return;
			}
			if (reclaimPending || gcmTerm != expectedGcmTerm)
				return;
			// 热路径合并：距上次续期不足 250ms 且距到期尚远时跳过锁与全分片汇总
			if (canCoalesceLeaseRenew(sendBootNanos))
				return;
			boolean expiredHalt = false;
			lock();
			try {
				if (leaseState != LeaseState.ACTIVE && leaseState != LeaseState.DRAINING)
					return;
				// 严防跨越切主的旧任期迟到回包在未完成 RECLAIM 时提前续租
				if (reclaimPending || gcmTerm != expectedGcmTerm)
					return;
				if (isExpiredLocked(BootClock.bootTimeNanos())) {
					markTaintedStateLocked();
					expiredHalt = true;
				} else {
					renewLeaseLocked(sendBootNanos);
				}
			} finally {
				unlock();
			}
			if (expiredHalt) {
				zeze.haltNow(44002, "Late RPC reply arrived after lease expiry on shard=" + globalCacheManagerHashIndex);
				return;
			}
			owner.recomputeMinLeaseDeadline();
		}

		/** 在关闭连接唤醒阻塞等待线程前先原子发布污点状态，阻止等待者在 halt 生效前经 finalRollback 逃逸。 */
		void markTaintedBeforeClose() {
			markTaintedNoHalt();
		}

		@Override
		public void keepAlive() {
			if (activeClose)
				return;
			assertLeaseValidOrHalt();
			var so = connector.TryGetReadySocket();
			if (so == null)
				return;
			long capturedTerm = gcmTerm;
			long sendBoot = BootClock.bootTimeNanos();
			var rpc = new KeepAlive();
			rpc.setIgnoreDebugTimeout(true);
			int timeoutMs = computeKeepAliveTimeoutMs();
			rpc.Send(so, r -> {
				if (r.isTimeout()) {
					// 超时主动断开疑似半开 TCP 连接，触发 200ms 快速重连。
					so.close(keepAliveTimeoutException);
					return 0;
				}
				long rc = r.getResultCode();
				if (rc == GlobalCacheManagerConst.SessionRevoked
						|| rc == GlobalCacheManagerConst.EpochMismatch) {
					if (!activeClose && (leaseState == LeaseState.ACTIVE || leaseState == LeaseState.DRAINING)) {
						try {
							markTaintedAndHalt("KeepAlive permanently rejected: code=" + rc);
						} catch (Application.LeaseHaltedError ignored) {
						}
					}
					return 0;
				}
				if (rc == GlobalCacheManagerConst.GcmNotLeader
						|| rc == GlobalCacheManagerConst.GcmReclaiming
						|| rc == GlobalCacheManagerConst.AcquireNotLogin
						|| rc == GlobalCacheManagerConst.BindConflict) {
					so.close(transientGcmErrorException);
					return 0;
				}
				if (rc == 0 && connector.getSocket() == so) {
					try {
						renewLeaseOnConfirmedRpc(sendBoot, capturedTerm);
					} catch (Application.LeaseHaltedError ignored) {
					}
				}
				return 0;
			}, timeoutMs);
		}

		@Contract("_, _ -> fail")
		private static void throwException(String msg, @Nullable Throwable cause) {
			var txn = Transaction.getCurrent();
			if (txn != null && !txn.isCompleted())
				txn.throwAbort(msg, cause);
			throw new IllegalStateException(msg, cause);
		}

		void verifyFastFail() {
			if (isInFastFailPeriod())
				throwException("GlobalAgent In FastErrorPeriod", null);
		}

		public AsyncSocket connect() {
			owner.assertAllLeasesValidOrHalt();
			long timeoutMs = Math.max(1000L, zeze.getConfig().getGlobalCacheManagerLoginTimeout());
			long deadlineMs = BootClock.bootTimeMillis() + timeoutMs;
			Throwable lastErr = null;
			while (true) {
				owner.assertAllLeasesValidOrHalt();
				if (activeClose)
					throwException("GlobalAgent Closed", lastErr);
				var so = connector.TryGetReadySocket();
				if (so != null)
					return so;
				long remainMs = deadlineMs - BootClock.bootTimeMillis();
				if (leaseEnabled && !GcmLeaseCoordinator.isUnsafeDebugLeaseDisabled()) {
					long leaseDeadline = leaseDeadlineBootNanos;
					if (leaseDeadline == Long.MIN_VALUE)
						owner.assertAllLeasesValidOrHalt();
					if (leaseDeadline != Long.MAX_VALUE) {
						long leaseRemainMs = java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(
								leaseDeadline - BootClock.bootTimeNanos());
						if (leaseRemainMs <= 0L)
							owner.assertAllLeasesValidOrHalt();
						remainMs = Math.min(remainMs, leaseRemainMs);
					}
				}
				if (remainMs <= 0L) {
					if (lastErr != null)
						setFastFail();
					throwException("GlobalAgent Login Failed", lastErr);
				}
				try {
					so = connector.GetReadySocket(remainMs);
					owner.assertAllLeasesValidOrHalt();
					return so;
				} catch (Application.LeaseHaltedError halted) {
					throw halted;
				} catch (Throwable e) {
					// 唤醒异常（如 onLoginSuccess 过期 halt 或 ReLogin 永久拒绝关连接）前先查全局污点，防 GlobalAgent.start 吞异常启动污点进程
					owner.assertAllLeasesValidOrHalt();
					if (isInterruptedThrowable(e)) {
						Thread.currentThread().interrupt();
						throwException("GlobalAgent Login Failed", e);
					}
					lastErr = e;
					if (e instanceof java.util.concurrent.TimeoutException
							|| e.getCause() instanceof java.util.concurrent.TimeoutException) {
						setFastFail();
						throwException("GlobalAgent Login Failed", e);
					}
					// 启动期首连瞬态失败或切主重连期间 Connector.stop(e) 会替换 futureSocket；在预算与剩余租约内循环等待下次重连
					if (activeClose || !connector.isAutoReconnect()) {
						setFastFail();
						throwException("GlobalAgent Login Failed", e);
					}
					long leftMs = deadlineMs - BootClock.bootTimeMillis();
					if (leftMs <= 0L) {
						setFastFail();
						throwException("GlobalAgent Login Failed", e);
					}
					try {
						//noinspection BusyWait
						Thread.sleep(Math.min(50L, leftMs));
					} catch (InterruptedException ie) {
						Thread.currentThread().interrupt();
						throwException("GlobalAgent Login Failed", ie);
					}
				}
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
				} else if (isCloseBlockedByLeaseState(owner.isAnyLeaseTainted(), owner.getMinLeaseDeadlineBootNanos())) {
					// 已污点停机、任意分片/进程已熔断或任一分片读租约已过期时严禁发 NormalClose，并立即把污点传播到全局阻止兄弟分片与 clearInUse
					if (leaseState != LeaseState.RELEASED) {
						markTaintedNoHalt();
						owner.markSummaryTainted();
					}
					closedCleanly = false;
				} else {
					if (leaseEnabled)
						owner.markSummaryReleased();
					var ready = connector.TryGetReadySocket();
					if (ready != null) {
						var nc = new NormalClose();
						nc.setIgnoreDebugTimeout(true);
						var future = nc.SendForWait(ready);
						future.await();
						if (!future.isCompletedExceptionally() && !nc.isTimeout() && nc.getResultCode() == 0)
							closedCleanly = true;
					}
				}
			} finally {
				connector.stop();
				if (closedCleanly) {
					markReleased();
				} else if (leaseEnabled && leaseState != LeaseState.RELEASED) {
					// NormalClose 失败（超时/断连/SessionRevoked/异常）：立即标记污点并广播全局，
					// 阻止后续兄弟分片继续 NormalClose 及 Application.stopUnderLock() 误执行 clearInUse()
					markTaintedNoHalt();
				}
			}
		}
	}

	private final Application zeze;
	private final GlobalClient client;
	private final Agent[] agents;

	// 热路径无锁门禁状态（单 volatile 检查）
	private final Object leaseSummaryLock = new Object();
	private volatile boolean anyLeaseEnabled;
	private volatile boolean anyTainted;
	private volatile boolean anyReleased;
	private volatile boolean started;
	private volatile long minLeaseDeadlineBootNanos = Long.MAX_VALUE;
	// 全局 StateShare 世代号：任意分片热备切主 RECLAIM 时递增，O(1) 失效所有旧 Share 缓存
	private final AtomicInteger shareGen = new AtomicInteger(1);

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

	@Override
	public void markSummaryTainted() {
		synchronized (leaseSummaryLock) {
			anyTainted = true;
			minLeaseDeadlineBootNanos = Long.MIN_VALUE;
		}
	}

	void markSummaryReleased() {
		synchronized (leaseSummaryLock) {
			anyReleased = true;
		}
	}

	void recomputeMinLeaseDeadline() {
		synchronized (leaseSummaryLock) {
			boolean enabled = false;
			boolean tainted = anyTainted;
			boolean released = anyReleased;
			long minDeadline = Long.MAX_VALUE;
			for (var a : agents) {
				if (a.isLeaseEnabled()) {
					enabled = true;
					var st = a.getLeaseState();
					if (st == LeaseState.TAINTED_HALT)
						tainted = true;
					else if (st == LeaseState.RELEASED)
						released = true;
					else if (st == LeaseState.ACTIVE || st == LeaseState.DRAINING)
						minDeadline = Math.min(minDeadline, a.getLeaseDeadlineBootNanos());
				}
			}
			anyLeaseEnabled = enabled;
			anyReleased = released;
			if (tainted) {
				anyTainted = true;
				minLeaseDeadlineBootNanos = Long.MIN_VALUE;
			} else {
				minLeaseDeadlineBootNanos = minDeadline;
			}
		}
	}

	/** 热备切主 RECLAIM 前原子递增 shareGen，使本地全部 StateShare 缓存 O(1) 立即失效。 */
	int invalidateAllShares() {
		return shareGen.incrementAndGet();
	}

	@Override
	public int getShareGen() {
		return shareGen.get();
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
		assertAllLeasesNotTaintedOrExpiredOrHalt();
		if (anyReleased)
			throw new IllegalStateException("GCM lease released during shutdown");
	}

	@Override
	public void assertAllLeasesNotTaintedOrExpiredOrHalt() {
		long minDeadline = minLeaseDeadlineBootNanos;
		if (minDeadline == Long.MAX_VALUE) {
			if (anyTainted)
				zeze.haltNow(44001, "GCM lease tainted");
			if (started && !anyLeaseEnabled && agents.length > 0
					&& !GcmLeaseCoordinator.isUnsafeDebugLeaseDisabled()) {
				zeze.haltNow(44001, "GCM started without active Paradigm-D lease");
			}
			return;
		}
		if (minDeadline == Long.MIN_VALUE) {
			zeze.haltNow(44001, "GCM lease tainted");
			return;
		}
		if (BootClock.bootTimeNanos() >= minDeadline
				&& !GcmLeaseCoordinator.isUnsafeDebugLeaseDisabled()) {
			markAllTaintedAndHalt("GCM read lease expired");
		}
	}

	public void markAllTaintedAndHalt(String reason) {
		markSummaryTainted();
		for (var a : agents) {
			a.lock();
			try {
				a.markTaintedStateLocked();
			} finally {
				a.unlock();
			}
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
		if (getZeze().getConfig().getEnableGlobalFastFail())
			agent.verifyFastFail();
		var socket = agent.connect();
		// 在 connect() 返回后（已完成任何 RECLAIM）、发送前捕获 shareGen、gcmTerm 与 sendBoot。
		int capturedShareGen = shareGen.get();
		long capturedGcmTerm = agent.getGcmTerm();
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
			if (GlobalAgentBase.isInterruptedThrowable(e)) {
				Thread.currentThread().interrupt();
			} else {
				agent.setFastFail();
			}
			var trans = Transaction.getCurrent();
			if (trans == null || trans.isCompleted())
				throw new GoBackZeze("Acquire Failed", e);
			trans.throwAbort("Acquire Failed", e);
		}

		var rc = rpc.getResultCode();
		if (rc == GlobalCacheManagerConst.SessionRevoked || rc == GlobalCacheManagerConst.EpochMismatch) {
			agent.markTaintedAndHalt("Acquire permanently rejected: code=" + rc);
		}
		if (rc == GlobalCacheManagerConst.GcmReclaiming
				|| rc == GlobalCacheManagerConst.GcmNotLeader
				|| rc == GlobalCacheManagerConst.AcquireNotLogin
				|| rc == GlobalCacheManagerConst.BindConflict) {
			if (rc == GlobalCacheManagerConst.GcmNotLeader
					|| rc == GlobalCacheManagerConst.AcquireNotLogin
					|| rc == GlobalCacheManagerConst.BindConflict) {
				socket.close(transientGcmErrorException);
			}
			var msg = "Acquire transient GCM state: code=" + rc + " key=" + gkey;
			var trans = Transaction.getCurrent();
			if (trans == null || trans.isCompleted())
				throw new GoBackZeze(msg);
			trans.throwAbort(msg, null);
		}

		// 仅授权类成功应答（Share/Modify 且非超时、非 StateInvalid 释放、且未跨切主）才续期读租约。
		if (!rpc.isTimeout() && state != GlobalCacheManagerConst.StateInvalid
				&& (rc == 0
				|| rc == GlobalCacheManagerConst.AcquireShareAlreadyIsModify
				|| rc == GlobalCacheManagerConst.AcquireModifyAlreadyIsModify)) {
			agent.renewLeaseOnConfirmedRpc(sendBoot, capturedGcmTerm);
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
		// 仅真实申请 Share/Modify 时登记 modifyKeys；StateInvalid 释放遇到并发 Reduce(noWait) 可能返回当前 StateModify，绝不可重新写回 modifyKeys！
		if (state != GlobalCacheManagerConst.StateInvalid
				&& result.isSuccess() && resultState == GlobalCacheManagerConst.StateModify) {
			// 校验 gcmTerm 未在 RPC 飞行期间切主（防止跨越 RECLAIM 的滞后 Modify 漏报给新主），通过才登记 Modify 键
			if (!agent.onModifyAcquiredIfSameTerm(gkey, capturedGcmTerm)) {
				var msg = "Acquire Modify crossed GCM term change: key=" + gkey + " capturedTerm=" + capturedGcmTerm;
				var trans = Transaction.getCurrent();
				if (trans == null || trans.isCompleted())
					throw new GoBackZeze(msg);
				trans.throwAbort(msg, null);
			}
		}
		return result;
	}

	public int processReduceRequest(Reduce rpc) {
		// 丢弃来自已断开/非当前活跃连接的陈旧 Reduce（含重连空窗 curSo == null），防止旧主迟到包干扰当前任期状态
		var senderSo = rpc.getSender();
		if (senderSo != null) {
			var targetAgent = agents[getGlobalCacheManagerHashIndex(rpc.Argument.globalKey)];
			var curSo = targetAgent.getConnector().getSocket();
			if (senderSo.isClosed() || curSo != senderSo) {
				rpc.Result.globalKey = rpc.Argument.globalKey;
				rpc.Result.state = GlobalCacheManagerConst.StateReduceException;
				rpc.SendResultCode(GlobalCacheManagerConst.BindConflict);
				return 0;
			}
		}
		if (rpc.capturedShareGen == 0)
			rpc.capturedShareGen = getShareGen();
		try {
			// 干净停服发 NormalClose 期间可能仍有在途 Reduce：允许无污点且未过期时正常降级回包，防止与 NormalClose 环路死锁
			assertAllLeasesNotTaintedOrExpiredOrHalt();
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

			for (var agent : agents)
				agent.connect();
			started = true;
		} finally {
			unlock();
		}
	}

	@Override
	public void stop() throws Exception {
		lock();
		try {
			// 停服前先做全分片租约过期预检：任一分片已过期则立即全片标记污点，禁止任意兄弟分片发 NormalClose 或执行 clearInUse()
			long minDeadline = minLeaseDeadlineBootNanos;
			boolean clusterExpiredOrTainted = anyTainted || minDeadline == Long.MIN_VALUE
					|| (minDeadline != Long.MAX_VALUE && !GcmLeaseCoordinator.isUnsafeDebugLeaseDisabled()
					&& BootClock.bootTimeNanos() >= minDeadline);
			if (clusterExpiredOrTainted) {
				markSummaryTainted();
				for (var agent : agents)
					agent.markTaintedNoHalt();
			}
			for (var agent : agents) {
				try {
					agent.close();
				} catch (Exception e) {
					if (GlobalAgentBase.isInterruptedThrowable(e))
						Thread.currentThread().interrupt();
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
