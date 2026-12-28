package Zeze.Services;

import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import Zeze.Application;
import Zeze.Config;
import Zeze.Builtin.GlobalCacheManagerWithRaft.Acquire;
import Zeze.Builtin.GlobalCacheManagerWithRaft.BAchillesHeelConfig;
import Zeze.Builtin.GlobalCacheManagerWithRaft.KeepAlive;
import Zeze.Builtin.GlobalCacheManagerWithRaft.Login;
import Zeze.Builtin.GlobalCacheManagerWithRaft.NormalClose;
import Zeze.Builtin.GlobalCacheManagerWithRaft.ReLogin;
import Zeze.Builtin.GlobalCacheManagerWithRaft.Reduce;
import Zeze.Net.Binary;
import Zeze.Raft.Agent;
import Zeze.Raft.RaftConfig;
import Zeze.Serialize.ByteBuffer;
import Zeze.Transaction.GlobalAgent;
import Zeze.Transaction.GlobalAgentBase;
import Zeze.Transaction.GoBackZeze;
import Zeze.Transaction.IGlobalAgent;
import Zeze.Transaction.LeaseFence;
import Zeze.Transaction.Procedure;
import Zeze.Transaction.Transaction;
import Zeze.Util.BootClock;
import Zeze.Util.Id128;
import Zeze.Util.Task;
import Zeze.Util.TaskCompletionSource;
import Zeze.Util.TaskSpec;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.jetbrains.annotations.Contract;
import org.jspecify.annotations.Nullable;

/**
 * Raft 版全局缓存管理器的客户端 Agent（范式 D · gcm-direct）：
 * <ul>
 *     <li>按 gkey 哈希分片到多个 Raft 分片 {@link RaftAgent}；</li>
 *     <li>支持 30s {@link BootClock} 单调读租约、~2ns 无锁热路径门禁与动态独占 {@code SlotTokenPool}；</li>
 *     <li>Raft 切主后经 {@code ReLogin(instanceId, permissionEpoch)} 无损复用既有 Modify/Share 缓存，
 *     收到 {@code SessionRevoked}/{@code EpochMismatch} 或租约到期立即 {@code haltNow}。</li>
 * </ul>
 */
public class GlobalCacheManagerWithRaftAgent extends AbstractGlobalCacheManagerWithRaftAgent implements IGlobalAgent {
	private static final Logger logger = LogManager.getLogger(GlobalCacheManagerWithRaftAgent.class);

	private final Application zz;
	private final RaftAgent[] agents;

	private final Object leaseSummaryLock = new Object();
	private volatile boolean anyLeaseEnabled;
	private volatile boolean anyTainted;
	private volatile boolean anyReleased;
	private volatile long minLeaseDeadlineBootNanos = Long.MAX_VALUE;

	public RaftAgent[] getAgents() {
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

	public GlobalCacheManagerWithRaftAgent(Application zeze, String[] hosts) throws Exception {
		zz = zeze;

		agents = new RaftAgent[hosts.length];
		for (int i = 0; i < hosts.length; ++i) {
			var raftConf = RaftConfig.load(hosts[i]);
			agents[i] = new RaftAgent(this, zz, i, raftConf);
		}
	}

	public final Application getZeze() {
		return zz;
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
					if (st == GlobalAgent.LeaseState.TAINTED_HALT)
						tainted = true;
					else if (st == GlobalAgent.LeaseState.RELEASED)
						released = true;
					else if (st == GlobalAgent.LeaseState.ACTIVE || st == GlobalAgent.LeaseState.DRAINING)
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
			throw new IllegalStateException("Raft GCM lease released during shutdown");
	}

	@Override
	public void assertAllLeasesNotTaintedOrExpiredOrHalt() {
		long minDeadline = minLeaseDeadlineBootNanos;
		if (minDeadline == Long.MAX_VALUE) {
			if (anyTainted)
				zz.haltNow(44001, "Raft GCM lease tainted");
			return;
		}
		if (minDeadline == Long.MIN_VALUE) {
			zz.haltNow(44001, "Raft GCM lease tainted");
			return;
		}
		if (BootClock.bootTimeNanos() >= minDeadline
				&& !GcmLeaseCoordinator.isUnsafeDebugLeaseDisabled()) {
			markAllTaintedAndHalt("Raft GCM read lease expired");
		}
	}

	@Override
	public void markAllTaintedAndHalt(String reason) {
		markSummaryTainted();
		for (var a : agents)
			a.markTaintedNoHalt();
		zz.haltNow(44002, reason);
	}

	@Override
	public void beginDraining() {
		for (var a : agents)
			a.beginDraining();
	}

	public final void start() throws Exception {
		lock();
		try {
			for (var agent : agents) {
				var client = agent.getRaftClient().getClient();
				if (client == null)
					throw new IllegalStateException("RaftClient NetClient is not initialized");
				client.start();
			}

			for (var agent : agents)
				agent.waitLoginSuccess();
		} finally {
			unlock();
		}
	}

	@Override
	public final void stop() throws Exception {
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
					logger.error("GlobalCacheManagerWithRaftAgent.Stop Agent={}",
							agent.getGlobalCacheManagerHashIndex(), e);
				}
			}
		} finally {
			unlock();
		}
	}

	public static class ReduceBridge extends Zeze.Services.GlobalCacheManager.Reduce {
		private final Reduce real;

		public ReduceBridge(Reduce real) {
			this.real = real;
			Argument.globalKey = real.Argument.getGlobalKey();
			Argument.state = real.Argument.getState();
			setResultCode(real.getResultCode());
		}

		@Override
		public void SendResult(@Nullable Binary result) {
			if (!tryMarkSendResultDone())
				return;
			resultEncoded = result;
			setRequest(false);
			forwardResult(result);
		}

		@Override
		protected boolean sendResultCode(long code, @Nullable Binary result) {
			if (!tryMarkSendResultDone())
				return false;
			setResultCode(code);
			resultEncoded = result;
			setRequest(false);
			forwardResult(result);
			return true;
		}

		private void forwardResult(@Nullable Binary result) {
			real.Result.setGlobalKey(real.Argument.getGlobalKey());
			real.Result.setState(Result.state);
			var reducedTid = Result.reducedTid;
			real.Result.setReduceTid(reducedTid != null ? reducedTid : Id128.Zero);
			real.SendResultCode(getResultCode(), result);
		}
	}

	@Override
	protected long ProcessReduceRequest(Reduce rpc) {
		try {
			// 干净停服发 NormalClose 期间可能仍有在途 Reduce：允许无污点且未过期时正常降级回包，防止与 NormalClose 环路死锁
			assertAllLeasesNotTaintedOrExpiredOrHalt();
		} catch (Application.LeaseHaltedError halted) {
			rpc.Result.setGlobalKey(rpc.Argument.getGlobalKey());
			rpc.Result.setState(GlobalCacheManagerConst.StateReduceException);
			rpc.SendResultCode(GlobalCacheManagerConst.SessionRevoked);
			return 0;
		}
		switch (rpc.Argument.getState()) {
		case GlobalCacheManagerConst.StateInvalid: {
			var bb = ByteBuffer.Wrap(rpc.Argument.getGlobalKey());
			var tableId = bb.ReadInt4();
			var table = zz.getTable(tableId);
			if (table == null) {
				logger.warn("ReduceInvalid Table Not Found={},ServerId={}",
						tableId, zz.getConfig().getServerId());
				rpc.Result.setGlobalKey(rpc.Argument.getGlobalKey());
				rpc.Result.setState(GlobalCacheManagerConst.StateInvalid);
				rpc.SendResultCode(0);
			} else
				table.reduceInvalid(new ReduceBridge(rpc), bb);
			break;
		}
		case GlobalCacheManagerConst.StateShare: {
			var bb = ByteBuffer.Wrap(rpc.Argument.getGlobalKey());
			var tableId = bb.ReadInt4();
			var table = zz.getTable(tableId);
			if (table == null) {
				logger.warn("ReduceShare Table Not Found={},ServerId={}",
						tableId, zz.getConfig().getServerId());
				rpc.Result.setGlobalKey(rpc.Argument.getGlobalKey());
				rpc.Result.setState(GlobalCacheManagerConst.StateInvalid);
				rpc.SendResultCode(0);
			} else
				table.reduceShare(new ReduceBridge(rpc), bb);
			break;
		}
		default:
			rpc.Result = rpc.Argument;
			rpc.SendResultCode(GlobalCacheManagerConst.ReduceErrorState);
			break;
		}
		return 0;
	}

	@Override
	public final int getGlobalCacheManagerHashIndex(Binary gkey) {
		return Integer.remainderUnsigned(gkey.hashCode(), agents.length);
	}

	@Override
	public @Nullable AcquireResult acquire(Binary gkey, int state, boolean fresh, boolean noWait) {
		assertAllLeasesValidOrHalt();
		var agent = agents[getGlobalCacheManagerHashIndex(gkey)];
		if (getZeze().getConfig().getEnableGlobalFastFail())
			agent.verifyFastFail();
		try {
			agent.waitLoginSuccess();
		} catch (Application.LeaseHaltedError halted) {
			throw halted;
		} catch (Throwable e) {
			if (GlobalAgentBase.isInterruptedThrowable(e)) {
				Thread.currentThread().interrupt();
			} else {
				agent.setFastFail();
			}
			Transaction trans = Transaction.getCurrent();
			if (trans == null || trans.isCompleted())
				throw new GoBackZeze("WaitLoginSuccess", e);
			trans.throwAbort("WaitLoginSuccess", e);
		}

		long sendBoot = BootClock.bootTimeNanos();
		var rpc = new Acquire();
		rpc.setIgnoreDebugTimeout(true);
		if (fresh)
			rpc.setResultCode(GlobalCacheManagerConst.AcquireFreshSource);
		rpc.Argument.setGlobalKey(gkey);
		rpc.Argument.setState(state);
		rpc.getUnique().setClientId(String.valueOf(getZeze().getConfig().getServerId()));
		rpc.setTimeout(agent.getConfig().acquireTimeout);
		try {
			var future = agent.raftClient.sendForWait(rpc);
			if (noWait)
				return null;
			future.await();
		} catch (Application.LeaseHaltedError halted) {
			throw halted;
		} catch (Throwable e) {
			if (GlobalAgentBase.isInterruptedThrowable(e)) {
				Thread.currentThread().interrupt();
			} else {
				agent.setFastFail();
			}
			Transaction trans = Transaction.getCurrent();
			if (trans == null || trans.isCompleted())
				throw new GoBackZeze("Acquire Timeout", e);
			trans.throwAbort("Acquire Timeout", e);
		}

		var rc = rpc.getResultCode();
		if (rc == GlobalCacheManagerConst.SessionRevoked || rc == GlobalCacheManagerConst.EpochMismatch) {
			agent.markTaintedAndHalt("Raft Acquire permanently rejected: code=" + rc);
		}
		if (rc == GlobalCacheManagerConst.AcquireNotLogin || rc == GlobalCacheManagerConst.BindConflict) {
			if (agent.isLeaseActiveOrDraining())
				agent.triggerReLoginIfIdle(agent.raftClient, rpc.getSender());
		}

		// 仅授权类成功应答（Share/Modify 且非超时、非 StateInvalid 释放）才续期读租约。
		if (!rpc.isTimeout() && state != GlobalCacheManagerConst.StateInvalid
				&& (rc == 0
				|| rc == GlobalCacheManagerConst.AcquireShareAlreadyIsModify
				|| rc == GlobalCacheManagerConst.AcquireModifyAlreadyIsModify)) {
			agent.renewLeaseOnConfirmedRpc(sendBoot);
		}

		if (rc < 0 || rc == GlobalCacheManagerConst.AcquireModifyFailed
				|| rc == GlobalCacheManagerConst.AcquireShareFailed) {
			Transaction trans = Transaction.getCurrent();
			var msg = "GlobalAgent.Acquire Failed: " + rc;
			if (trans == null || trans.isCompleted())
				throw new GoBackZeze(msg);
			trans.throwAbort(msg, null);
		}
		int resultState = rpc.Result.getState();
		return new AcquireResult(rc, resultState, rpc.Result.getReduceTid());
	}

	public static class RaftAgent extends GlobalAgentBase {
		private static final long LOGIN_RETRY_MIN_DELAY_MS = 200;
		private static final long LOGIN_RETRY_MAX_DELAY_MS = 1000;

		private final GlobalCacheManagerWithRaftAgent globalCacheManagerWithRaftAgent;
		private final Agent raftClient;
		private volatile TaskCompletionSource<Boolean> loginFuture = new TaskCompletionSource<>();
		private @Nullable ScheduledFuture<?> loginRetryTask;

		@Override
		protected String leaseLogPrefix() {
			return "Raft GCM";
		}

		@Override
		protected void onSummaryTainted() {
			globalCacheManagerWithRaftAgent.markSummaryTainted();
		}

		@Override
		protected void onSummaryRecompute() {
			globalCacheManagerWithRaftAgent.recomputeMinLeaseDeadline();
		}

		private boolean onLoginSuccess(TaskCompletionSource<Boolean> future, long sendBootNanos,
		                               BAchillesHeelConfig res) {
			boolean duplicateHalt = false;
			boolean expiredHalt = false;
			lock();
			try {
				// 代际切换、关闭与首次绑定必须在同一把锁下判定。
				if (activeClose || future != loginFuture)
					return false;
				if (leaseState == GlobalAgent.LeaseState.TAINTED_HALT || leaseState == GlobalAgent.LeaseState.RELEASED)
					return false;
				if (leaseState != GlobalAgent.LeaseState.UNBOUND) {
					markTaintedStateLocked();
					duplicateHalt = true;
				} else if (!res.isLeaseEnabled()) {
					logger.error("Raft Login rejected (fail-closed): GCM returned leaseEnabled=false on shard={}",
							globalCacheManagerHashIndex);
					return false;
				} else {
					initBoundLeaseLocked(res.getPermissionEpoch(), res.getDeploymentId(),
							res.getLeaseDurationMs(), res.getFenceSlotCount(), sendBootNanos);
					if (isExpiredLocked(BootClock.bootTimeNanos())) {
						markTaintedStateLocked();
						expiredHalt = true;
					}
				}
			} finally {
				unlock();
			}
			if (duplicateHalt) {
				zeze.haltNow(44002, "Duplicate Raft Login on already-bound shard=" + globalCacheManagerHashIndex);
				return false;
			}
			if (expiredHalt) {
				zeze.haltNow(44002, "Raft Login reply arrived after lease expiry on shard=" + globalCacheManagerHashIndex);
				return false;
			}
			globalCacheManagerWithRaftAgent.recomputeMinLeaseDeadline();
			initialize(res.getMaxNetPing(), res.getServerProcessTime(), res.getServerReleaseTimeout());
			return true;
		}

		void renewLeaseOnConfirmedRpc(long sendBootNanos) {
			if (!leaseEnabled) {
				setActiveTime(System.currentTimeMillis());
				return;
			}
			if (canCoalesceLeaseRenew(sendBootNanos))
				return;
			boolean expiredHalt = false;
			lock();
			try {
				if (leaseState != GlobalAgent.LeaseState.ACTIVE && leaseState != GlobalAgent.LeaseState.DRAINING)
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
				zeze.haltNow(44002, "Raft late RPC reply arrived after lease expiry on shard=" + globalCacheManagerHashIndex);
				return;
			}
			globalCacheManagerWithRaftAgent.recomputeMinLeaseDeadline();
		}

		boolean onReLoginSuccess(TaskCompletionSource<Boolean> future, long sendBootNanos) {
			boolean expiredHalt = false;
			boolean accepted = false;
			lock();
			try {
				if (activeClose || future != loginFuture)
					return false;
				if (leaseState != GlobalAgent.LeaseState.ACTIVE && leaseState != GlobalAgent.LeaseState.DRAINING)
					return false;
				if (leaseEnabled && isExpiredLocked(BootClock.bootTimeNanos())) {
					markTaintedStateLocked();
					expiredHalt = true;
				} else {
					if (leaseEnabled) {
						renewLeaseLocked(sendBootNanos);
					} else {
						setActiveTime(System.currentTimeMillis());
					}
					loginTimes.getAndIncrement();
					accepted = true;
				}
			} finally {
				unlock();
			}
			if (expiredHalt) {
				zeze.haltNow(44002, "Raft ReLogin reply arrived after lease expiry on shard=" + globalCacheManagerHashIndex);
				return false;
			}
			if (accepted)
				globalCacheManagerWithRaftAgent.recomputeMinLeaseDeadline();
			return accepted;
		}

		void markTaintedBeforeWakeup() {
			markTaintedNoHalt();
			globalCacheManagerWithRaftAgent.recomputeMinLeaseDeadline();
		}

		void verifyFastFail() {
			if (isInFastFailPeriod())
				throwException("GlobalAgent In FastErrorPeriod", null);
		}

		@SuppressWarnings("SameParameterValue")
		@Contract("_, _ -> fail")
		private static void throwException(String msg, @Nullable Throwable cause) {
			var txn = Transaction.getCurrent();
			if (txn != null && !txn.isCompleted())
				txn.throwAbort(msg, cause);
			throw new GoBackZeze(msg, cause);
		}

		public RaftAgent(GlobalCacheManagerWithRaftAgent global, Application zeze,
						 int _GlobalCacheManagerHashIndex) throws Exception {
			this(global, zeze, _GlobalCacheManagerHashIndex, null);
		}

		private static final java.io.IOException keepAliveTimeoutException =
				new java.io.IOException("Raft GCM KeepAlive timeout");
		private static final java.io.IOException loginTimeoutException =
				new java.io.IOException("Raft GCM Login/ReLogin timeout");

		@Override
		public void keepAlive() {
			if (activeClose)
				return;
			assertLeaseValidOrHalt();
			// 若已有在途 Login/ReLogin（如刚切主或重连退避中），跳过心跳探测，避免回复 AcquireNotLogin 反复打断在途 ReLogin
			if (!loginFuture.isDone())
				return;
			long sendBoot = BootClock.bootTimeNanos();
			var leaderBefore = raftClient.getLeader();
			var soBefore = leaderBefore != null ? leaderBefore.getConnector().TryGetReadySocket() : null;
			var rpc = new KeepAlive();
			rpc.setIgnoreDebugTimeout(true);
			int timeoutMs = computeKeepAliveTimeoutMs();
			rpc.setTimeout(timeoutMs);
			raftClient.send(rpc, p -> {
				if (rpc.isTimeout()) {
					// 心跳超时时主动关闭未切换的半开 Leader 连接，促使尽快重连而不干等到读租约耗尽
					if (soBefore != null && !soBefore.isClosed()
							&& raftClient.getLeader() == leaderBefore
							&& leaderBefore.getConnector().TryGetReadySocket() == soBefore) {
						soBefore.close(keepAliveTimeoutException);
					}
					return 0;
				}
				long rc = rpc.getResultCode();
				if (rc == GlobalCacheManagerConst.SessionRevoked || rc == GlobalCacheManagerConst.EpochMismatch) {
					if (!activeClose && (leaseState == GlobalAgent.LeaseState.ACTIVE
							|| leaseState == GlobalAgent.LeaseState.DRAINING)) {
						try {
							markTaintedAndHalt("Raft KeepAlive permanently rejected: code=" + rc);
						} catch (Application.LeaseHaltedError ignored) {
						}
					}
					return 0;
				}
				if (rc == GlobalCacheManagerConst.AcquireNotLogin || rc == GlobalCacheManagerConst.BindConflict) {
					if (leaseState == GlobalAgent.LeaseState.ACTIVE || leaseState == GlobalAgent.LeaseState.DRAINING)
						triggerReLoginIfIdle(raftClient, rpc.getSender());
					return 0;
				}
				if (rc == 0) {
					try {
						renewLeaseOnConfirmedRpc(sendBoot);
					} catch (Application.LeaseHaltedError ignored) {
					}
				}
				return 0;
			});
		}

		private void triggerReLoginIfIdle(Agent agent, Zeze.Net.@Nullable AsyncSocket sender) {
			if (activeClose || sender == null || sender.isClosed())
				return;
			var leader = agent.getLeader();
			if (leader == null || leader.getConnector().TryGetReadySocket() != sender)
				return;
			var client = agent.getClient();
			if (client == null)
				return;
			var zeze = client.getZeze();
			if (zeze == null)
				return;
			TaskCompletionSource<Boolean> future;
			lock();
			try {
				if (activeClose || !loginFuture.isDone())
					return;
				cancelLoginRetryTask();
				var old = loginFuture;
				future = new TaskCompletionSource<Boolean>();
				loginFuture = future;
				old.cancel(true);
			} finally {
				unlock();
			}
			sendLogin(agent, zeze.getConfig(), future, 1);
		}

		public RaftAgent(GlobalCacheManagerWithRaftAgent global, Application zeze,
						 int _GlobalCacheManagerHashIndex, @Nullable RaftConfig raftConf) throws Exception {
			super(zeze);
			if (raftConf == null)
				throw new IllegalArgumentException("raftConf must not be null");
			globalCacheManagerWithRaftAgent = global;
			super.globalCacheManagerHashIndex = _GlobalCacheManagerHashIndex;
			raftClient = new Agent("global.raft", zeze, raftConf, Agent.NetClient::new);
			raftClient.setOnSetLeader(this::raftOnSetLeader);
			raftClient.dispatchProtocolToInternalThreadPool = true;
			var client = raftClient.getClient();
			if (client == null)
				throw new IllegalStateException("RaftClient NetClient is not initialized");
			getGlobalCacheManagerWithRaftAgent().RegisterProtocols(client);
		}

		public final GlobalCacheManagerWithRaftAgent getGlobalCacheManagerWithRaftAgent() {
			return globalCacheManagerWithRaftAgent;
		}

		public final Agent getRaftClient() {
			return raftClient;
		}

		public final boolean getActiveClose() {
			return activeClose;
		}

		public final void close() throws Exception {
			boolean closedCleanly = false;
			lock();
			try {
				if (activeClose)
					return;
				activeClose = true;
				if (leaseState == GlobalAgent.LeaseState.ACTIVE)
					leaseState = GlobalAgent.LeaseState.DRAINING;
				cancelLoginRetryTask();
				loginFuture.cancel(true);
			} finally {
				unlock();
			}
			try {
				if (isCloseBlockedByLeaseState(globalCacheManagerWithRaftAgent.isAnyLeaseTainted(),
						globalCacheManagerWithRaftAgent.getMinLeaseDeadlineBootNanos())) {
					// 已污点/熔断或任一分片读租约过期时严禁发 NormalClose，并立即把污点传播到全局阻止兄弟分片与 clearInUse
					if (leaseState != GlobalAgent.LeaseState.RELEASED) {
						markTaintedNoHalt();
						globalCacheManagerWithRaftAgent.markSummaryTainted();
					}
					closedCleanly = false;
				} else if (loginTimes.get() > 0) {
					if (leaseEnabled)
						globalCacheManagerWithRaftAgent.markSummaryReleased();
					var nc = new NormalClose();
					nc.setIgnoreDebugTimeout(true);
					boolean completed = raftClient.sendForWait(nc).await(10 * 1000);
					if (completed && !nc.isTimeout() && nc.getResultCode() == 0)
						closedCleanly = true;
				} else {
					closedCleanly = true;
				}
			} catch (Exception e) {
				if (GlobalAgentBase.isInterruptedThrowable(e))
					Thread.currentThread().interrupt();
				logger.error("NormalClose await fail", e);
			} finally {
				try {
					raftClient.stop();
				} catch (Exception e) {
					logger.error("RaftClient Stop Fail Agent={}", globalCacheManagerHashIndex, e);
				}
				if (closedCleanly) {
					markReleased();
				} else if (leaseEnabled && leaseState != GlobalAgent.LeaseState.RELEASED) {
					// NormalClose 失败（超时/断连/SessionRevoked/异常）：立即标记污点并广播全局，
					// 阻止后续兄弟分片继续 NormalClose 及 Application.stopUnderLock() 误执行 clearInUse()
					markTaintedNoHalt();
				}
			}
		}

		public final void waitLoginSuccess() {
			globalCacheManagerWithRaftAgent.assertAllLeasesValidOrHalt();
			var deadline = BootClock.bootTimeMillis() + getConfig().loginTimeout;
			for (; ; ) {
				globalCacheManagerWithRaftAgent.assertAllLeasesValidOrHalt();
				if (activeClose)
					throw new IllegalStateException("GlobalCacheManagerWithRaftAgent closed.");
				var volatileTmp = loginFuture;
				boolean ready;
				try {
					ready = volatileTmp.isDone() || volatileTmp.await(Math.max(1, deadline - BootClock.bootTimeMillis()));
				} catch (Application.LeaseHaltedError halted) {
					throw halted;
				} catch (Throwable e) {
					globalCacheManagerWithRaftAgent.assertAllLeasesValidOrHalt();
					if (e instanceof InterruptedException) {
						Thread.currentThread().interrupt();
						throw new IllegalStateException("login interrupted.", e);
					}
					ready = volatileTmp.isDone();
				}
				globalCacheManagerWithRaftAgent.assertAllLeasesValidOrHalt();
				if (ready) {
					if (activeClose)
						throw new IllegalStateException("GlobalCacheManagerWithRaftAgent closed.");
					try {
						if (Boolean.TRUE.equals(volatileTmp.get()))
							return;
						globalCacheManagerWithRaftAgent.assertAllLeasesValidOrHalt();
						throw new IllegalStateException("login fail.");
					} catch (Application.LeaseHaltedError halted) {
						throw halted;
					} catch (IllegalStateException e) {
						globalCacheManagerWithRaftAgent.assertAllLeasesValidOrHalt();
						throw e;
					} catch (Throwable ignored) {
						globalCacheManagerWithRaftAgent.assertAllLeasesValidOrHalt();
						if (volatileTmp == loginFuture)
							throw new IllegalStateException("login canceled.");
					}
				}
				if (activeClose)
					throw new IllegalStateException("GlobalCacheManagerWithRaftAgent closed.");
				if (BootClock.bootTimeMillis() >= deadline) {
					globalCacheManagerWithRaftAgent.assertAllLeasesValidOrHalt();
					throw new IllegalStateException("login timeout.");
				}
			}
		}

		private void cancelLoginRetryTask() {
			var task = loginRetryTask;
			if (task != null) {
				loginRetryTask = null;
				task.cancel(false);
			}
		}

		private @Nullable TaskCompletionSource<Boolean> startNewLogin() {
			lock();
			try {
				cancelLoginRetryTask();
				var old = loginFuture;
				if (activeClose) {
					old.cancel(true);
					return null;
				}
				var next = new TaskCompletionSource<Boolean>();
				loginFuture = next;
				old.cancel(true);
				return next;
			} finally {
				unlock();
			}
		}

		private void scheduleLoginRetry(Agent agent, Config config, TaskCompletionSource<Boolean> future, int attempt) {
			if (activeClose || future != loginFuture)
				return;
			long delayMs = attempt <= 1 ? LOGIN_RETRY_MIN_DELAY_MS : LOGIN_RETRY_MAX_DELAY_MS;
			lock();
			try {
				if (activeClose || future != loginFuture)
					return;
				cancelLoginRetryTask();
				loginRetryTask = TaskSpec.ofAction(() -> {
					lock();
					try {
						if (activeClose || future != loginFuture)
							return;
						loginRetryTask = null;
					} finally {
						unlock();
					}
					sendLogin(agent, config, future, attempt + 1);
				}).name("GlobalCacheManagerWithRaftAgent.LoginRetry").scheduleNow(delayMs);
			} finally {
				unlock();
			}
		}

		private void raftOnSetLeader(Agent agent) {
			if (activeClose)
				return;
			var client = agent.getClient();
			if (client == null)
				return;
			var zeze = client.getZeze();
			if (zeze == null)
				return;
			var config = zeze.getConfig();
			var future = startNewLogin();
			if (future == null)
				return;
			sendLogin(agent, config, future, 1);
		}

		private void sendLogin(Agent agent, Config config, TaskCompletionSource<Boolean> future, int attempt) {
			if (activeClose || future != loginFuture)
				return;
			if (leaseState == GlobalAgent.LeaseState.TAINTED_HALT || leaseState == GlobalAgent.LeaseState.RELEASED) {
				future.setException(new IllegalStateException("Raft Agent lease inactive: " + leaseState));
				return;
			}
			boolean debugFlag = GcmLeaseCoordinator.isUnsafeDebugLeaseDisabled();
			if (loginTimes.get() == 0) {
				var login = new Login();
				login.Argument.setServerId(config.getServerId());
				login.Argument.setGlobalCacheManagerHashIndex(globalCacheManagerHashIndex);
				login.Argument.setDebugMode(debugFlag);
				login.Argument.setInstanceId(zeze.getInstanceId());
				login.Argument.setExitedInstanceId(zeze.getExitedInstanceId());
				login.setIgnoreDebugTimeout(true);
				login.setTimeout(config.getGlobalCacheManagerLoginTimeout());
				long sendBoot = BootClock.bootTimeNanos();
				var leaderBefore = agent.getLeader();
				var soBefore = leaderBefore != null ? leaderBefore.getConnector().TryGetReadySocket() : null;

				agent.send(login, p -> {
					if (activeClose || future != loginFuture)
						return 0;
					var rpc = (Login)p;
					var rc = rpc.getResultCode();
					if (rpc.isTimeout() || rc != 0) {
						logger.error("Login Timeout Or ResultCode != 0. isTimeout={}, Code={}",
								rpc.isTimeout(), rc);
						if (rpc.isTimeout() && soBefore != null && !soBefore.isClosed()
								&& agent.getLeader() == leaderBefore
								&& leaderBefore.getConnector().TryGetReadySocket() == soBefore) {
							soBefore.close(loginTimeoutException);
						}
						if (rpc.isTimeout() || rc == GlobalCacheManagerConst.LoginBindSocketFail
								|| rc == GlobalCacheManagerConst.BindConflict
								|| rc == Procedure.RaftRetry) {
							scheduleLoginRetry(agent, config, future, attempt);
						} else {
							future.setException(new IllegalStateException("Raft Login failed: code=" + rc));
						}
					} else {
						try {
							if (onLoginSuccess(future, sendBoot, login.Result))
								future.setResult(true);
							else
								future.setException(new IllegalStateException("Raft Login rejected locally"));
						} catch (Application.LeaseHaltedError halted) {
							future.setException(halted);
						}
					}
					return 0;
				});
			} else {
				try {
					assertLeaseValidOrHalt();
				} catch (Application.LeaseHaltedError halted) {
					future.setException(halted);
					return;
				}
				int reloginTimeout = config.getGlobalCacheManagerLoginTimeout();
				if (leaseEnabled) {
					long deadline = leaseDeadlineBootNanos;
					long nowBoot = BootClock.bootTimeNanos();
					// 防并发 taint 置 Long.MIN_VALUE 导致减法有符号下溢
					if (deadline == Long.MIN_VALUE || (!debugFlag && nowBoot >= deadline)) {
						try {
							markTaintedAndHalt("Lease expired before sending Raft ReLogin");
						} catch (Application.LeaseHaltedError halted) {
							future.setException(halted);
						}
						future.setException(new IllegalStateException("Lease expired before sending Raft ReLogin"));
						return;
					}
					if (!debugFlag) {
						long remainMs = TimeUnit.NANOSECONDS.toMillis(deadline - nowBoot);
						if (remainMs <= 0) {
							try {
								markTaintedAndHalt("Lease expired before sending Raft ReLogin");
							} catch (Application.LeaseHaltedError halted) {
								future.setException(halted);
							}
							future.setException(new IllegalStateException("Lease expired before sending Raft ReLogin"));
							return;
						}
						reloginTimeout = (int)Math.min(reloginTimeout, Math.max(500L, remainMs));
					}
				}
				var relogin = new ReLogin();
				relogin.Argument.setServerId(config.getServerId());
				relogin.Argument.setGlobalCacheManagerHashIndex(globalCacheManagerHashIndex);
				relogin.Argument.setDebugMode(debugFlag);
				relogin.Argument.setInstanceId(zeze.getInstanceId());
				relogin.Argument.setPermissionEpoch(permissionEpoch);
				relogin.setIgnoreDebugTimeout(true);
				relogin.setTimeout(reloginTimeout);
				long sendBoot = BootClock.bootTimeNanos();
				var leaderBefore = agent.getLeader();
				var soBefore = leaderBefore != null ? leaderBefore.getConnector().TryGetReadySocket() : null;

				agent.send(relogin, p -> {
					if (activeClose || future != loginFuture)
						return 0;
					var rpc = (ReLogin)p;
					var rc = rpc.getResultCode();
					if (rc == GlobalCacheManagerConst.SessionRevoked
							|| rc == GlobalCacheManagerConst.EpochMismatch
							|| (leaseEnabled && rc == GlobalCacheManagerConst.ReLoginBindSocketFail)) {
						// 先置 tainted 摘要再唤醒等待线程，阻止等待者在 halt 生效前通过 finalRollback 逃逸
						markTaintedBeforeWakeup();
						future.setException(new IllegalStateException("Raft ReLogin permanently rejected: code=" + rc));
						try {
							zeze.haltNow(44002, "Raft ReLogin permanently rejected: code=" + rc);
						} catch (Application.LeaseHaltedError ignored) {
						}
						return 0;
					}
					if (rpc.isTimeout() || rc != 0) {
						logger.error("ReLogin Timeout Or ResultCode != 0. isTimeout={}, Code={}",
								rpc.isTimeout(), rc);
						if (rpc.isTimeout() && soBefore != null && !soBefore.isClosed()
								&& agent.getLeader() == leaderBefore
								&& leaderBefore.getConnector().TryGetReadySocket() == soBefore) {
							soBefore.close(loginTimeoutException);
						}
						// 永久拒绝错误已于上方熔断；剩余非 0 瞬态错误（含服务端 DB 抖动返回 Procedure.Exception）在剩余租约内退避重试，
						// 绝不毒化 loginFuture 导致分片永久卡死且 KeepAlive 持续续租。
						if (leaseEnabled || rpc.isTimeout() || rc == GlobalCacheManagerConst.BindConflict
								|| rc == Procedure.RaftRetry) {
							scheduleLoginRetry(agent, config, future, attempt);
						} else {
							future.setException(new IllegalStateException("Raft ReLogin failed: code=" + rc));
						}
					} else {
						try {
							if (onReLoginSuccess(future, sendBoot))
								future.setResult(true);
							else
								future.setException(new IllegalStateException("Raft ReLogin rejected locally"));
						} catch (Application.LeaseHaltedError halted) {
							future.setException(halted);
						}
					}
					return 0;
				});
			}
		}
	}
}
