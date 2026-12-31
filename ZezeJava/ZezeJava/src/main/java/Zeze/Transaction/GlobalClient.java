package Zeze.Transaction;

import java.io.IOException;
import java.util.List;
import java.util.concurrent.TimeUnit;
import Zeze.Application;
import Zeze.Net.AsyncSocket;
import Zeze.Net.Binary;
import Zeze.Net.Protocol;
import Zeze.Net.ProtocolHandle;
import Zeze.Net.Service;
import Zeze.Serialize.ByteBuffer;
import Zeze.Services.GlobalLeaseCoordinator;
import Zeze.Services.GlobalCoordinator.BReclaimParam;
import Zeze.Services.GlobalCoordinator.Login;
import Zeze.Services.GlobalCoordinator.ReLogin;
import Zeze.Services.GlobalCoordinator.Reclaim;
import Zeze.Services.GlobalCoordinator.Reduce;
import Zeze.Services.GlobalCoordinatorConst;
import Zeze.Util.BootClock;
import Zeze.Util.Task;
import Zeze.Util.TaskSpec;
import org.jspecify.annotations.Nullable;

/**
 * 与 GlobalCoordinator 的客户端连接服务（范式 D · global-direct）：
 * 负责 Login / ReLogin / Modify-Only RECLAIM 握手与 Reduce 等协议的关键派发。
 */
public final class GlobalClient extends Service {
	private static final IOException loginException = new IOException("login failed");
	private static final IOException reloginTimeoutException = new IOException("relogin timeout");
	private static final IOException reclaimFailedException = new IOException("reclaim failed");
	private static final int MAX_RECLAIM_BATCH_RETRIES = 3;

	private final GlobalAgent globalAgent;
	private final Application zeze;

	public GlobalClient(GlobalAgent agent, @Nullable Application zeze) {
		super(agent.getZeze().getProjectName() + ".GlobalClient", zeze);
		this.globalAgent = agent;
		this.zeze = agent.getZeze();
	}

	@Override
	public void OnHandshakeDone(AsyncSocket so) {
		if (!(so.getUserState() instanceof GlobalAgent.Agent agent))
			throw new IllegalStateException("GlobalClient socket missing Agent userState: " + so);

		var leaseState = agent.getLeaseState();
		if (agent.isActiveClose()
				|| zeze.isHalted() || zeze.isFatalStopping() || globalAgent.isAnyLeaseTainted()
				|| leaseState == GlobalAgent.LeaseState.TAINTED_HALT
				|| leaseState == GlobalAgent.LeaseState.RELEASED) {
			so.close(loginException);
			return;
		}

		boolean debugBypass = GlobalLeaseCoordinator.isUnsafeDebugLeaseDisabled();
		if (agent.getLoginTimes().get() > 0 || leaseState == GlobalAgent.LeaseState.ACTIVE
				|| leaseState == GlobalAgent.LeaseState.DRAINING) {
			sendReLogin(so, agent, debugBypass);
		} else {
			sendLogin(so, agent, debugBypass);
		}
	}

	private void sendLogin(AsyncSocket so, GlobalAgent.Agent agent, boolean debugBypass) {
		var login = new Login();
		login.Argument.serverId = zeze.getConfig().getServerId();
		login.Argument.globalCoordinatorHashIndex = agent.getGlobalCoordinatorHashIndex();
		login.Argument.shardCount = globalAgent.getAgentCount();
		login.Argument.debugMode = debugBypass;
		login.Argument.instanceId = zeze.getInstanceId();
		login.Argument.exitedInstanceId = zeze.getExitedInstanceId();
		login.setIgnoreDebugTimeout(true);
		login.setTimeout(zeze.getConfig().getGlobalCoordinatorLoginTimeout());
		long sendBoot = BootClock.bootTimeNanos();
		logger.debug("GlobalClient Send Login: {}", login.Argument);
		if (!login.Send(so, (ThisRpc) -> {
			if (login.isTimeout() || login.getResultCode() != 0) {
				logger.error("GlobalClient Recv Login. isTimeout={}, resultCode={}",
						login.isTimeout(), login.getResultCode());
				if (!login.isTimeout() && login.getResultCode() == GlobalCoordinatorConst.ShardMismatch) {
					agent.markPermanentLoginFailure("GlobalCoordinator Login rejected (ShardMismatch): clientShard="
							+ agent.getGlobalCoordinatorHashIndex() + "/" + globalAgent.getAgentCount());
				}
				so.close(loginException);
			} else {
				logger.debug("GlobalClient Recv Login success epoch={} term={}",
						login.Result.permissionEpoch, login.Result.globalTerm);
				try {
					if (agent.onLoginSuccess(so, sendBoot, login.Result))
						super.OnHandshakeDone(so);
					else
						so.close(loginException);
				} catch (Application.LeaseHaltedError ignored) {
					so.close(loginException);
				}
			}
			return 0;
		})) {
			so.close(loginException);
		}
	}

	private void sendReLogin(AsyncSocket so, GlobalAgent.Agent agent, boolean debugBypass) {
		try {
			agent.assertLeaseValidOrHalt();
		} catch (Application.LeaseHaltedError ignored) {
			so.close(reloginTimeoutException);
			return;
		}
		var reLogin = new ReLogin();
		reLogin.Argument.serverId = zeze.getConfig().getServerId();
		reLogin.Argument.globalCoordinatorHashIndex = agent.getGlobalCoordinatorHashIndex();
		reLogin.Argument.shardCount = globalAgent.getAgentCount();
		reLogin.Argument.debugMode = debugBypass;
		reLogin.Argument.instanceId = zeze.getInstanceId();
		reLogin.Argument.permissionEpoch = agent.getPermissionEpoch();
		reLogin.Argument.globalTerm = agent.getGlobalTerm();
		reLogin.setIgnoreDebugTimeout(true);

		int loginTimeout = zeze.getConfig().getGlobalCoordinatorLoginTimeout();
		long deadline = agent.getLeaseDeadlineBootNanos();
		long nowBoot = BootClock.bootTimeNanos();
		if (deadline == Long.MIN_VALUE || (!debugBypass && nowBoot >= deadline)) {
			try {
				agent.markTaintedAndHalt("Lease expired before sending ReLogin");
			} catch (Application.LeaseHaltedError ignored) {
			}
			so.close(reloginTimeoutException);
			return;
		}
		if (!debugBypass) {
			long remainMs = TimeUnit.NANOSECONDS.toMillis(deadline - nowBoot);
			if (remainMs <= 0) {
				try {
					agent.markTaintedAndHalt("Lease expired before sending ReLogin");
				} catch (Application.LeaseHaltedError ignored) {
				}
				so.close(reloginTimeoutException);
				return;
			}
			loginTimeout = (int)Math.min(loginTimeout, Math.max(500L, remainMs));
		}
		reLogin.setTimeout(loginTimeout);
		long sendBoot = BootClock.bootTimeNanos();
		logger.debug("GlobalClient Send ReLogin: {}", reLogin.Argument);
		if (!reLogin.Send(so, (ThisRpc) -> {
			if (agent.isActiveClose()) {
				so.close(reloginTimeoutException);
				return 0;
			}
			if (reLogin.isTimeout()) {
				so.close(reloginTimeoutException);
				return 0;
			}
			long rc = reLogin.getResultCode();
			if (rc != 0) {
				if (rc == GlobalCoordinatorConst.SessionRevoked
						|| rc == GlobalCoordinatorConst.EpochMismatch
						|| rc == GlobalCoordinatorConst.ReLoginBindSocketFail
						|| rc == GlobalCoordinatorConst.ShardMismatch) {
					// 先发布污点态再关闭连接唤醒等待线程，防止 connect() 阻塞者在 halt 生效前通过 finalRollback 逃逸
					agent.markTaintedBeforeClose();
					so.close(new IOException("GlobalAgent.ReLogin Fail code=" + rc));
					try {
						agent.markTaintedAndHalt("ReLogin permanently rejected: code=" + rc);
					} catch (Application.LeaseHaltedError ignored) {
					}
					return 0;
				}
				so.close(new IOException("GlobalAgent.ReLogin Fail code=" + rc));
				// 临时错误（BindConflict / GlobalReclaiming / GlobalNotLeader）：关闭 socket 后由 Connector 在剩余租约内退避重试。
				logger.warn("GlobalClient ReLogin transient fail code={}, will retry within lease", rc);
				return 0;
			}

			try {
				boolean needReclaim = reLogin.Result.needReclaim;
				// 若需要 RECLAIM，此时绝不能先延长 30s 读租约，必须等 RECLAIM 真正成功后才续期！
				if (!agent.onReLoginSuccess(so, sendBoot, reLogin.Result.globalTerm, !needReclaim)) {
					so.close(reloginTimeoutException);
					return 0;
				}
				if (needReclaim) {
					// 热备 GlobalCoordinator 切主：先 O(1) 递增 shareGen 失效全部本地 StateShare，再上报 Modify 键集合，
					// 直到 Reclaim 成功才续期租约并调用 super.OnHandshakeDone(so) 放行新 Acquire！
					agent.getGlobalAgent().invalidateAllShares();
					sendReclaim(so, agent, reLogin.Result.globalTerm, agent.snapshotModifyKeys(), 0,
							reLogin.Result.reclaimMaxBytes, 0);
				} else {
					super.OnHandshakeDone(so);
				}
			} catch (Application.LeaseHaltedError ignored) {
				so.close(reloginTimeoutException);
			}
			return 0;
		})) {
			so.close(reloginTimeoutException);
		}
	}

	private void sendReclaim(AsyncSocket so, GlobalAgent.Agent agent, long globalTerm,
							 List<Binary> snapshot, int offset, int serverReclaimMaxBytes, int retries) {
		if (so.isClosed() || agent.isActiveClose() || agent.getConnector().getSocket() != so
				|| agent.getGlobalTerm() != globalTerm || zeze.isHalted() || zeze.isFatalStopping()) {
			so.close(reclaimFailedException);
			return;
		}
		try {
			agent.assertLeaseValidOrHalt();
		} catch (Application.LeaseHaltedError ignored) {
			so.close(reclaimFailedException);
			return;
		}
		int clientOutputMax = (int)Math.min(Integer.MAX_VALUE, getSocketOptions().getOutputBufferMaxSize());
		int maxBytes = Math.min(serverReclaimMaxBytes, clientOutputMax);
		boolean debugBypass = GlobalLeaseCoordinator.isUnsafeDebugLeaseDisabled();
		int reclaimTimeout = zeze.getConfig().getGlobalCoordinatorLoginTimeout();
		long deadline = agent.getLeaseDeadlineBootNanos();
		long nowBoot = BootClock.bootTimeNanos();
		if (deadline == Long.MIN_VALUE || (!debugBypass && nowBoot >= deadline)) {
			try {
				agent.markTaintedAndHalt("Lease expired before sending Reclaim");
			} catch (Application.LeaseHaltedError ignored) {
			}
			so.close(reclaimFailedException);
			return;
		}
		if (!debugBypass) {
			long remainMs = TimeUnit.NANOSECONDS.toMillis(deadline - nowBoot);
			if (remainMs <= 0) {
				try {
					agent.markTaintedAndHalt("Lease expired before sending Reclaim");
				} catch (Application.LeaseHaltedError ignored) {
				}
				so.close(reclaimFailedException);
				return;
			}
			reclaimTimeout = (int)Math.min(reclaimTimeout, Math.max(500L, remainMs));
		}
		var reclaim = new Reclaim();
		reclaim.Argument.serverId = zeze.getConfig().getServerId();
		reclaim.Argument.instanceId = zeze.getInstanceId();
		reclaim.Argument.permissionEpoch = agent.getPermissionEpoch();
		reclaim.Argument.globalTerm = globalTerm;
		reclaim.Argument.globalCoordinatorHashIndex = agent.getGlobalCoordinatorHashIndex();
		int end;
		try {
			end = reclaim.Argument.fillBatch(snapshot, offset, maxBytes);
		} catch (IllegalArgumentException e) {
			int keySize = offset < snapshot.size() ? snapshot.get(offset).size() : -1;
			int maxKeyBytes = BReclaimParam.maxKeyBytesForLimit(maxBytes);
			logger.error("Cannot send Reclaim batch at offset={}: keyBytes={} maxKeyBytes={}"
							+ " serverReclaimMaxBytes={} clientOutputMaxBytes={}",
					offset, keySize, maxKeyBytes, serverReclaimMaxBytes, clientOutputMax, e);
			// 若单键已超过客户端自身输出上限，本机永远无法重报，直接熔断避免反复空转；
			// 若仅因切主后服务端上限变小，断开连接允许租期内重连恢复或随租约到期 fail-closed。
			if (keySize > BReclaimParam.maxKeyBytesForLimit(clientOutputMax)) {
				agent.markTaintedBeforeClose();
				so.close(reclaimFailedException);
				try {
					agent.markTaintedAndHalt("Reclaim key exceeds client outputBufferMaxSize: keyBytes="
							+ keySize + ", outputBufferMaxSize=" + clientOutputMax);
				} catch (Application.LeaseHaltedError ignored) {
				}
			} else {
				so.close(reclaimFailedException);
			}
			return;
		}
		reclaim.setIgnoreDebugTimeout(true);
		reclaim.setTimeout(reclaimTimeout);
		long sendBoot = BootClock.bootTimeNanos();
		logger.info("GlobalClient Send Modify-Only RECLAIM: shard={} epoch={} term={} modifyKeys={}",
				agent.getGlobalCoordinatorHashIndex(), agent.getPermissionEpoch(), globalTerm,
				reclaim.Argument.modifyKeys.size());
		if (!reclaim.Send(so, (ThisRpc) -> {
			if (agent.isActiveClose()) {
				so.close(reclaimFailedException);
				return 0;
			}
			if (reclaim.isTimeout()) {
				so.close(reclaimFailedException);
				return 0;
			}
			long rc = reclaim.getResultCode();
			if (rc == GlobalCoordinatorConst.SessionRevoked
					|| rc == GlobalCoordinatorConst.EpochMismatch
					|| rc == GlobalCoordinatorConst.ShardMismatch
					|| rc == GlobalCoordinatorConst.AcquireWrongShard) {
				// 先发布污点态再关闭连接唤醒等待线程，防止 connect() 阻塞者在 halt 生效前通过 finalRollback 逃逸
				agent.markTaintedBeforeClose();
				so.close(reclaimFailedException);
				try {
					agent.markTaintedAndHalt("Reclaim permanently rejected: code=" + rc);
				} catch (Application.LeaseHaltedError ignored) {
				}
				return 0;
			}
			// 服务端确认读盘失败且未推进本批偏移。仅在原连接、原任期内复用快照重发，
			// 超时或绑定变化时仍由 ReLogin 从头恢复。重试不能延长本地读租约。
			if (rc == GlobalCoordinatorConst.GlobalReclaiming && retries < MAX_RECLAIM_BATCH_RETRIES) {
				long delayMs = 25L << retries;
				if (debugBypass || deadline - BootClock.bootTimeNanos() > TimeUnit.MILLISECONDS.toNanos(delayMs)) {
					try {
						TaskSpec.ofAction(() -> sendReclaim(so, agent, globalTerm, snapshot, offset,
								serverReclaimMaxBytes, retries + 1)).name("GlobalClient.ReclaimRetry").scheduleNow(delayMs);
						return 0;
					} catch (RuntimeException ex) {
						logger.warn("GlobalClient Reclaim retry scheduling failed", ex);
					}
				}
			}
			if (rc != 0) {
				logger.warn("GlobalClient Reclaim transient fail code={}, reconnecting", rc);
				so.close(reclaimFailedException);
				return 0;
			}
			try {
				if (end < snapshot.size()) {
					sendReclaim(so, agent, globalTerm, snapshot, end, serverReclaimMaxBytes, 0);
					return 0;
				}
				if (!agent.onReclaimSuccess(so, sendBoot, globalTerm)) {
					so.close(reclaimFailedException);
					return 0;
				}
				super.OnHandshakeDone(so);
			} catch (Application.LeaseHaltedError ignored) {
				so.close(reclaimFailedException);
			}
			return 0;
		}))
			so.close(reclaimFailedException);
	}

	@Override
	public void dispatchProtocol(long typeId, ByteBuffer bb, ProtocolFactoryHandle<?> factoryHandle,
								 @Nullable AsyncSocket so) throws Exception {
		var p = decodeProtocol(typeId, bb, factoryHandle, so);
		p.dispatch(this, factoryHandle);
	}

	@Override
	public void dispatchProtocol(Protocol<?> p,
								 ProtocolFactoryHandle<?> factoryHandle) throws Exception {
		// 派发前捕获 shareGen，确保 ReduceShare 能识别派发排队期间发生的热备切主 RECLAIM
		if (p instanceof Reduce reduce)
			reduce.capturedShareGen = globalAgent.getShareGen();
		// Reduce 很重要。必须得到执行，不能使用默认线程池(Task.Run),防止饥饿。
		Task.getCriticalThreadPool().execute(() -> TaskSpec.ofFunc(() -> p.handle(this, factoryHandle), p).call());
	}

	@Override
	public <P extends Protocol<?>>
	void dispatchRpcResponse(P rpc, ProtocolHandle<P> responseHandle,
							 ProtocolFactoryHandle<?> factoryHandle) throws Exception {
		try {
			responseHandle.handle(rpc);
		} catch (Throwable e) {
			logger.error("Agent.NetClient.dispatchRpcResponse", e);
		}
	}
}
