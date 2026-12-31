package Zeze.Services;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.locks.ReentrantLock;
import Zeze.Net.AsyncSocket;
import Zeze.Net.Binary;
import Zeze.Net.Service;
import Zeze.Services.GlobalCoordinator.Cleanup;
import Zeze.Services.GlobalCoordinator.KeepAlive;
import Zeze.Services.GlobalCoordinator.Login;
import Zeze.Services.GlobalCoordinator.NormalClose;
import Zeze.Services.GlobalCoordinator.ReLogin;
import Zeze.Services.GlobalCoordinator.Reclaim;
import Zeze.Util.BootClock;
import Zeze.Util.LongConcurrentHashMap;
import Zeze.Util.Task;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.jspecify.annotations.Nullable;

import static Zeze.Services.GlobalCoordinatorConst.*;

/**
 * 非 Raft 异步 GlobalCoordinator（{@link GlobalCoordinatorServer}）的会话生命周期协作器：
 * 统一收口 Login、ReLogin、Reclaim、KeepAlive、NormalClose、Cleanup、冻结吊销及守护巡检。
 */
final class GlobalSessionManager<H extends GlobalSessionManager.SessionHandle> {
	private static final Logger logger = LogManager.getLogger(GlobalSessionManager.class);

	enum FreezeReason {
		EXPIRED(false, true),
		REVOKED(false, false),
		RECLAIM_CONFLICT(false, false),
		CLEANUP(true, false);

		final boolean hasDeathProof;
		final boolean requireExpired;

		FreezeReason(boolean hasDeathProof, boolean requireExpired) {
			this.hasDeathProof = hasDeathProof;
			this.requireExpired = requireExpired;
		}
	}

	record FrozenLease<H>(
			H holder,
			boolean everGranted,
			boolean immediateReleaseAfterFence,
			long safeReleaseBootNanos) {
	}

	enum ReclaimResult {
		INSTALLED, LOAD_FAILED, CONFLICT
	}

	// 仅在持有会话锁时读写。新连接从零重报，旧连接的完成回调不能推进新进度。
	static final class ReclaimProgress {
		private long sessionId;
		private int installed;
		private int total;
		private @Nullable Reclaim inFlight;

		boolean begin(long socketId, Reclaim rpc) {
			var arg = rpc.Argument;
			if (socketId != sessionId) {
				if (arg.offset != 0)
					return false;
				sessionId = socketId;
				installed = 0;
				total = arg.totalKeys;
				inFlight = null;
			}
			if (inFlight != null || arg.offset != installed || arg.totalKeys != total)
				return false;
			inFlight = rpc;
			return true;
		}

		boolean isInFlight(long socketId, Reclaim rpc) {
			return socketId != 0L && socketId == sessionId && rpc == inFlight;
		}

		boolean finish(long socketId, Reclaim rpc, ReclaimResult result) {
			if (!isInFlight(socketId, rpc))
				return false;
			inFlight = null;
			if (result == ReclaimResult.INSTALLED)
				installed += rpc.Argument.modifyKeys.size();
			return true;
		}

		boolean complete() {
			return installed == total;
		}
	}

	interface SessionHandle {
		void lock();

		void unlock();

		int serverId();

		long instanceId();

		long permissionEpoch();

		long globalTerm();

		int hashIndex();

		long sessionId();

		long generation();

		boolean isActive();

		boolean isCleanClosingOrClosed();

		void markRevokingLocked();

		void markRevokedLocked();

		void markClosedLocked();

		boolean everGranted();

		void setEverGranted(boolean value);

		boolean reclaimPending();

		ReclaimProgress reclaimProgress();

		void setReclaimPending(boolean value);

		long activeBootNanos();

		boolean isExpired(long nowBootNanos);

		void refreshActiveLocked(long nowBootNanos);

		void setDebugMode(boolean debugMode);

		boolean bindInitialSocket(AsyncSocket newSocket);

		boolean tryRebindSocketLocked(AsyncSocket newSocket, int hashIndex);

		boolean tryUnBindSocketLocked(AsyncSocket oldSocket);

		void kickLocked();
	}

	interface Host<H extends SessionHandle> {
		boolean isOpen();

		Service getServer();

		@Nullable LongConcurrentHashMap<H> getSessionsOrNull();

		LongConcurrentHashMap<H> getSessions();

		@Nullable GlobalLeaseCoordinator getLeaseCoordinatorOrNull();

		GlobalLeaseCoordinator getLeaseCoordinator();

		@Nullable AchillesHeelConfig getAchillesHeelConfig();

		GlobalConfig getGlobalConfig();

		ReentrantLock serverSlotLock(int serverId);

		H newHolder(int serverId, long instanceId, long permissionEpoch, long globalTerm, int hashIndex);

		/** 登录或重连未绑定成功时撤销临时注册的 holder。 */
		void retireUnboundHolder(H holder);

		/** 吊销墓碑落库且过安全窗后，O(1) 将会话置为 REVOKED 并从 epoch 索引注销。 */
		void finishRevokedLeaseRelease(H holder);

		/** NormalClose 逻辑释放完成后，卸载同步注销控制面并应答 rpc。 */
		void finishNormalClose(H holder, NormalClose rpc);
	}

	private final Host<H> host;
	private final java.util.concurrent.atomic.AtomicInteger inFlightLogins = new java.util.concurrent.atomic.AtomicInteger();
	private final java.util.concurrent.atomic.AtomicLong loginAllocSeq = new java.util.concurrent.atomic.AtomicLong();
	private final Object inFlightLoginMonitor = new Object();

	GlobalSessionManager(Host<H> host) {
		this.host = host;
	}

	/** 供停服在关闭控制面 DB 之前排空在途 completeLoginAsync，避免未绑定 epoch 来不及注销而泄漏为孤儿代次。 */
	void awaitInFlightLogins(long timeoutMs) {
		long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(Math.max(0L, timeoutMs));
		synchronized (inFlightLoginMonitor) {
			while (inFlightLogins.get() > 0) {
				long remainMs = java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime());
				if (remainMs <= 0L)
					break;
				try {
					inFlightLoginMonitor.wait(Math.min(100L, remainMs));
				} catch (InterruptedException ie) {
					Thread.currentThread().interrupt();
					break;
				}
			}
		}
	}

	/** 供 60s 周期对账控制面孤儿活跃代次：无在途登录分配且序列号未变动时返回本地权威活跃代次集合。 */
	java.util.@Nullable Set<Long> snapshotLiveActiveEpochs(LongConcurrentHashMap<H> activeSessions) {
		if (!host.isOpen() || host.getSessionsOrNull() != activeSessions)
			return null;
		long seqBefore = loginAllocSeq.get();
		if (inFlightLogins.get() > 0)
			return null;
		var live = new java.util.HashSet<Long>();
		activeSessions.forEach(s -> {
			if (s.permissionEpoch() > 0)
				live.add(s.permissionEpoch());
		});
		if (inFlightLogins.get() > 0 || loginAllocSeq.get() != seqBefore
				|| !host.isOpen() || host.getSessionsOrNull() != activeSessions)
			return null;
		return live;
	}

	static long inactiveSessionErrorCode(GlobalLeaseCoordinator coord, SessionHandle sender) {
		if (coord.isEpochRevokedLocal(sender.permissionEpoch()))
			return SessionRevoked;
		if (!coord.isLeaderAuthorityValid())
			return GlobalNotLeader;
		if (sender.isCleanClosingOrClosed())
			return NormalCloseUnbindFail;
		return SessionRevoked;
	}

	static long revokeResultErrorCode(GlobalLeaseCoordinator coord, SessionHandle lease, boolean frozen) {
		if (frozen || coord.isEpochRevokedLocal(lease.permissionEpoch()))
			return SessionRevoked;
		return !coord.isLeaderAuthorityValid() ? GlobalNotLeader : BindConflict;
	}

	/**
	 * RECLAIM 超时/退出吊销冻结回调（由 Reconciler 在写库前调用）：
	 * 持 {@code serverSlotLock(serverId)} 校验主权威与 {@code isReclaimPending}（与 {@link #finishReclaim} 互斥），
	 * 冻结会话、踢出连接并摘除 {@code sessions}，直接返回落墓碑后的释锁回调；
	 * 若主权威失效或 RECLAIM 已被 {@link #finishReclaim} 完成/移交则返回 {@code null}。
	 */
	@Nullable Runnable freezeReclaimEpoch(GlobalLeaseCoordinator coord, int serverId, long revokedEpoch) {
		var activeSessions = host.getSessionsOrNull();
		if (activeSessions == null)
			return () -> {};
		var slotLock = host.serverSlotLock(serverId);
		slotLock.lock();
		try {
			if (host.getLeaseCoordinatorOrNull() != coord || !coord.isLeaderAuthorityValid()
					|| !coord.isReclaimPending(revokedEpoch))
				return null;
			var target = activeSessions.get(serverId);
			if (target == null || target.permissionEpoch() != revokedEpoch) {
				coord.markLocalRevoked(revokedEpoch);
				return () -> {};
			}
			target.lock();
			try {
				if (!target.isActive() || !target.reclaimPending())
					return null;
				coord.markLocalRevoked(revokedEpoch);
				target.markRevokingLocked();
				target.kickLocked();
			} finally {
				target.unlock();
			}
			activeSessions.remove(serverId, target);
			return () -> host.finishRevokedLeaseRelease(target);
		} finally {
			slotLock.unlock();
		}
	}

	/** 本机 globalTerm 已被新主抢占：立即踢出全部本地连接，禁止继续续租或授权。 */
	void onCoordinatorDeposed(LongConcurrentHashMap<H> activeSessions) {
		if (host.getSessionsOrNull() != activeSessions)
			return;
		var all = new ArrayList<H>();
		activeSessions.forEach(all::add);
		for (var session : all) {
			var slotLock = host.serverSlotLock(session.serverId());
			slotLock.lock();
			try {
				if (host.getSessionsOrNull() != activeSessions)
					return;
				session.lock();
				try {
					if (session.isActive()) {
						session.markRevokingLocked();
						session.kickLocked();
					}
				} finally {
					session.unlock();
				}
				activeSessions.remove(session.serverId(), session);
			} finally {
				slotLock.unlock();
			}
		}
	}

	void achillesHeelDaemon() {
		BootClock.refreshBootOffset();
		var coord = host.getLeaseCoordinatorOrNull();
		if (coord != null) {
			coord.tickReclaimTimeout();
			if (!coord.isLeaderAuthorityValid())
				return;
		}
		var activeSessions = host.getSessionsOrNull();
		if (activeSessions == null)
			return;
		activeSessions.forEach(session -> {
			boolean expired;
			session.lock();
			try {
				expired = session.isActive() && session.isExpired(BootClock.bootTimeNanos());
			} finally {
				session.unlock();
			}
			if (expired)
				freezeAndRevoke(session, FreezeReason.EXPIRED);
		});
	}

	boolean freezeAndRevoke(H lease, FreezeReason reason) {
		return freezeAndRevoke(lease, reason.hasDeathProof, reason == FreezeReason.EXPIRED, reason.requireExpired);
	}

	/**
	 * 冻结并在持有 slotLock 内原子向协调器登记吊销/清理（非阻塞，绝不在 IO 线程写库），
	 * 保证 epoch 先落入 {@code trackedEpochs} 再从 {@code sessions} 摘除，消除一切在途竞态窗。
	 */
	boolean freezeAndRevoke(H lease, boolean hasDeathProof, boolean alreadyExpired, boolean requireExpired) {
		var coord = host.getLeaseCoordinator();
		var slotLock = host.serverSlotLock(lease.serverId());
		slotLock.lock();
		try {
			if (host.getLeaseCoordinatorOrNull() != coord || host.getSessions().get(lease.serverId()) != lease)
				return false;
			FrozenLease<H> frozen;
			lease.lock();
			try {
				if (!lease.isActive())
					return false;
				long nowBoot = BootClock.bootTimeNanos();
				boolean expiredNow = lease.isExpired(nowBoot);
				if (requireExpired && !expiredNow)
					return false;
				// 抗 GC 停顿顺序（t2 >= t1）：确认过期后、冻结并写入 localRevokedEpochs 前复核领导权仍有效
				if (!coord.isEpochRevokedLocal(lease.permissionEpoch()) && !coord.isLeaderAuthorityValid())
					return false;
				frozen = freezeLocked(lease, coord, hasDeathProof, alreadyExpired || expiredNow);
			} finally {
				lease.unlock();
			}
			enqueueFrozenLeaseLocked(frozen, coord);
			host.getSessions().remove(lease.serverId(), lease);
			return true;
		} finally {
			slotLock.unlock();
		}
	}

	/** 必须在同时持有 {@code serverSlotLock(lease.serverId)} 与 {@code lease.lock()} 时调用。 */
	private FrozenLease<H> freezeLocked(H lease, GlobalLeaseCoordinator coord,
										boolean hasDeathProof, boolean alreadyExpired) {
		boolean everGranted = lease.everGranted() || lease.reclaimPending();
		if (!everGranted)
			lease.markRevokedLocked();
		else
			lease.markRevokingLocked();
		lease.kickLocked();
		long safeReleaseBootNanos = lease.activeBootNanos() + coord.getGlobalReclaimTimeoutNanos();
		return new FrozenLease<>(lease, everGranted, hasDeathProof || alreadyExpired, safeReleaseBootNanos);
	}

	/** 必须在持有 {@code serverSlotLock} 时调用：纯内存登记到协调器单真源表，绝不阻塞 DB I/O。 */
	private void enqueueFrozenLeaseLocked(FrozenLease<H> frozen, GlobalLeaseCoordinator coord) {
		var lease = frozen.holder();
		if (!frozen.everGranted()) {
			coord.markLocalRevoked(lease.permissionEpoch());
			coord.markClosedCleanlyAsync(lease.permissionEpoch());
			return;
		}
		coord.revokeAndScheduleRelease(lease.permissionEpoch(), frozen.immediateReleaseAfterFence(),
				frozen.safeReleaseBootNanos(), () -> {
					host.finishRevokedLeaseRelease(lease);
					logger.info("Lease revoked & logically released: serverId={}, epoch={}",
							lease.serverId(), lease.permissionEpoch());
				});
	}

	long processCleanup(Cleanup rpc) {
		logger.info("ProcessCleanup: {} RequestId={} {}", rpc.getSender(), rpc.getSessionId(), rpc.Argument);
		if (host.getAchillesHeelConfig() != null) {
			logger.warn("ProcessCleanup: {} RequestId={} result={}",
					rpc.getSender(), rpc.getSessionId(), CleanupErrorDisabled);
			rpc.SendResultCode(CleanupErrorDisabled);
			return 0;
		}
		//noinspection DataFlowIssue
		if (!rpc.Argument.secureKey.equals("Ok! verify secure.")) {
			rpc.SendResultCode(CleanupErrorSecureKey);
			return 0;
		}
		var session = host.getSessions().get(rpc.Argument.serverId);
		if (session == null) {
			rpc.SendResultCode(0);
			return 0;
		}
		if (session.hashIndex() != rpc.Argument.globalCoordinatorHashIndex) {
			rpc.SendResultCode(CleanupErrorGlobalCoordinatorHashIndex);
			return 0;
		}
		if (host.getServer().GetSocket(session.sessionId()) != null) {
			rpc.SendResultCode(CleanupErrorHasConnection);
			return 0;
		}
		freezeAndRevoke(session, FreezeReason.CLEANUP);
		rpc.SendResultCode(0);
		return 0;
	}

	long processLogin(Login rpc) {
		logger.info("ProcessLogin: {} RequestId={} {}", rpc.getSender(), rpc.getSessionId(), rpc.Argument);
		var socket = rpc.getSender();
		if (socket == null)
			return 0;
		var coord = host.getLeaseCoordinator();
		if (!coord.isLeaderAuthorityValid()) {
			rpc.SendResultCode(GlobalNotLeader);
			return 0;
		}
		if (!GlobalCoordinatorConst.isLoginShardValid(
				rpc.Argument.globalCoordinatorHashIndex, rpc.Argument.shardCount,
				coord.getShardIndex(), coord.getShardCount())) {
			logger.error("ProcessLogin rejected (shard mismatch): serverId={} clientShard={}/{} actualShard={}/{}",
					rpc.Argument.serverId, rpc.Argument.globalCoordinatorHashIndex, rpc.Argument.shardCount,
					coord.getShardIndex(), coord.getShardCount());
			rpc.SendResultCode(ShardMismatch);
			return 0;
		}
		if (rpc.Argument.exitedInstanceId != 0)
			coord.notifyExitedInstance(rpc.Argument.exitedInstanceId);
		if (coord.isReclaiming()) {
			rpc.SendResultCode(GlobalReclaiming);
			return 0;
		}
		// 严禁在 NIO Selector 线程中做 DB 控制面发号写盘：异步卸载到 dbIoPool 执行。
		try {
			Task.executeInDbIoPool(() -> completeLoginAsync(rpc, socket, coord));
		} catch (Throwable ex) {
			logger.warn("ProcessLogin submit to dbIoPool failed", ex);
			rpc.SendResultCode(!coord.isLeaderAuthorityValid() ? GlobalNotLeader : LoginBindSocketFail);
		}
		return 0;
	}

	private void completeLoginAsync(Login rpc, AsyncSocket socket, GlobalLeaseCoordinator coord) {
		try {
			if (!host.isOpen() || socket.isClosed()) {
				rpc.SendResultCode(LoginBindSocketFail);
				return;
			}
			if (coord.isReclaiming()) {
				rpc.SendResultCode(GlobalReclaiming);
				return;
			}
			int serverId = rpc.Argument.serverId;
			long instanceId = rpc.Argument.instanceId;
			long exitedInstanceId = rpc.Argument.exitedInstanceId;
			int hashIndex = rpc.Argument.globalCoordinatorHashIndex;

			// 预检：在向控制面分配新 epoch 前先做快速失败校验，避免非法重试白白消耗控制面 epoch CAS 写。
			var slotLock = host.serverSlotLock(serverId);
			slotLock.lock();
			try {
				if (!host.isOpen() || socket.isClosed() || socket.getUserState() != null) {
					rpc.SendResultCode(LoginBindSocketFail);
					return;
				}
				var existing = host.getSessions().get(serverId);
				if (existing != null) {
					existing.lock();
					try {
						boolean oldSocketAlive = existing.sessionId() != 0
								&& host.getServer().GetSocket(existing.sessionId()) != null;
						boolean oldExpired = existing.isExpired(BootClock.bootTimeNanos());
						boolean sameEmptyRetry = instanceId != 0
								&& existing.instanceId() == instanceId && !existing.everGranted();
						boolean hasProof = sameEmptyRetry
								|| (exitedInstanceId != 0 && exitedInstanceId == existing.instanceId());
						if (existing.isActive() && oldSocketAlive && !oldExpired && !hasProof) {
							logger.warn("ProcessLogin fast-rejected: serverId={} already has live socket sessionId={}",
									serverId, existing.sessionId());
							rpc.SendResultCode(LoginBindSocketFail);
							return;
						}
					} finally {
						existing.unlock();
					}
				}
			} finally {
				slotLock.unlock();
			}

			long newEpoch;
			inFlightLogins.incrementAndGet();
			loginAllocSeq.incrementAndGet();
			try {
				// Dekker 屏障：先递增 inFlightLogins 再复核 host.isOpen()，防止停服 awaitInFlightLogins 漏排空而泄漏孤儿代次
				if (!host.isOpen() || socket.isClosed()) {
					rpc.SendResultCode(LoginBindSocketFail);
					return;
				}
				try {
					newEpoch = coord.allocateEpochAndRegister(serverId, instanceId);
				} catch (IllegalStateException preempted) {
					logger.warn("ProcessLogin rejected (term preempted): {}", preempted.getMessage());
					rpc.SendResultCode(GlobalNotLeader);
					return;
				}

				boolean boundNewLease = false;
				slotLock.lock();
				try {
					if (!host.isOpen() || !coord.isLeaderAuthorityValid() || socket.isClosed() || socket.getUserState() != null) {
						rpc.SendResultCode(!coord.isLeaderAuthorityValid() ? GlobalNotLeader : LoginBindSocketFail);
						return;
					}
					var old = host.getSessions().get(serverId);
					if (old != null) {
						FrozenLease<H> frozenOld = null;
						old.lock();
						try {
							if (newEpoch <= old.permissionEpoch()) {
								logger.warn("ProcessLogin rejected stale concurrent epoch={} <= current epoch={} serverId={}",
										newEpoch, old.permissionEpoch(), serverId);
								rpc.SendResultCode(LoginBindSocketFail);
								return;
							}
							long nowBoot = BootClock.bootTimeNanos();
							boolean oldSocketAlive = old.sessionId() != 0
									&& host.getServer().GetSocket(old.sessionId()) != null;
							boolean alreadyExpired = old.isExpired(nowBoot);
							boolean sameEmptyRetry = instanceId != 0 && old.instanceId() == instanceId && !old.everGranted();
							boolean deathProof = sameEmptyRetry || (exitedInstanceId != 0 && exitedInstanceId == old.instanceId());
							if (old.isActive() && oldSocketAlive && !alreadyExpired && !deathProof) {
								logger.warn("ProcessLogin rejected: serverId={} already has live socket sessionId={}",
										serverId, old.sessionId());
								rpc.SendResultCode(LoginBindSocketFail);
								return;
							}
							if (!coord.isLeaderAuthorityValid()) {
								rpc.SendResultCode(GlobalNotLeader);
								return;
							}
							if (old.isActive())
								frozenOld = freezeLocked(old, coord, deathProof, alreadyExpired);
						} finally {
							old.unlock();
						}
						if (frozenOld != null)
							enqueueFrozenLeaseLocked(frozenOld, coord);
						host.getSessions().remove(serverId, old);
					}
					if (!coord.isLeaderAuthorityValid()) {
						rpc.SendResultCode(GlobalNotLeader);
						return;
					}
					H newLease = host.newHolder(serverId, instanceId, newEpoch, coord.getGlobalTerm(), hashIndex);
					newLease.setDebugMode(rpc.Argument.debugMode);
					if (!newLease.bindInitialSocket(socket)) {
						host.retireUnboundHolder(newLease);
						rpc.SendResultCode(LoginBindSocketFail);
						return;
					}
					host.getSessions().put(serverId, newLease);
					// Dekker 屏障：put 之后立即复核主权威，防止与一次性 onCoordinatorDeposed 交错泄漏未踢 ACTIVE 会话
					if (!coord.isLeaderAuthorityValid()) {
						newLease.lock();
						try {
							newLease.markRevokingLocked();
							newLease.kickLocked();
						} finally {
							newLease.unlock();
						}
						host.getSessions().remove(serverId, newLease);
						host.retireUnboundHolder(newLease);
						rpc.SendResultCode(GlobalNotLeader);
						return;
					}
					boundNewLease = true;
				} finally {
					slotLock.unlock();
					if (!boundNewLease)
						coord.markClosedCleanlySync(newEpoch);
				}

				var globalConfig = host.getGlobalConfig();
				rpc.Result.maxNetPing = globalConfig.maxNetPing;
				rpc.Result.serverProcessTime = globalConfig.serverProcessTime;
				rpc.Result.serverReleaseTimeout = globalConfig.serverReleaseTimeout;
				rpc.Result.leaseEnabled = true;
				rpc.Result.permissionEpoch = newEpoch;
				rpc.Result.globalTerm = coord.getGlobalTerm();
				rpc.Result.leaseDurationMs = coord.getLeaseDurationMs();
				rpc.Result.fenceSlotCount = coord.getFenceSlotCount();
				rpc.Result.deploymentId = coord.getDeploymentId();
				rpc.Result.shardIndex = coord.getShardIndex();
				rpc.Result.shardCount = coord.getShardCount();
				rpc.SendResultCode(0);
			} finally {
				if (inFlightLogins.decrementAndGet() == 0) {
					synchronized (inFlightLoginMonitor) {
						inFlightLoginMonitor.notifyAll();
					}
				}
			}
		} catch (Throwable ex) {
			logger.error("ProcessLogin failed", ex);
			rpc.SendResultCode(LoginBindSocketFail);
		}
	}

	long processReLogin(ReLogin rpc) {
		logger.info("ProcessReLogin: {} RequestId={} {}", rpc.getSender(), rpc.getSessionId(), rpc.Argument);
		var socket = rpc.getSender();
		if (socket == null)
			return 0;
		int serverId = rpc.Argument.serverId;
		long instanceId = rpc.Argument.instanceId;
		rpc.Result.reclaimMaxBytes = host.getServer().getSocketOptions().getInputBufferMaxProtocolSize();
		long reqEpoch = rpc.Argument.permissionEpoch;
		var coord = host.getLeaseCoordinator();
		if (!coord.isLeaderAuthorityValid() || rpc.Argument.globalTerm > coord.getGlobalTerm()) {
			rpc.SendResultCode(GlobalNotLeader);
			return 0;
		}
		if (!GlobalCoordinatorConst.isLoginShardValid(
				rpc.Argument.globalCoordinatorHashIndex, rpc.Argument.shardCount,
				coord.getShardIndex(), coord.getShardCount())) {
			logger.error("ProcessReLogin rejected (shard mismatch): serverId={} clientShard={}/{} actualShard={}/{}",
					serverId, rpc.Argument.globalCoordinatorHashIndex, rpc.Argument.shardCount,
					coord.getShardIndex(), coord.getShardCount());
			rpc.SendResultCode(ShardMismatch);
			return 0;
		}

		var slotLock = host.serverSlotLock(serverId);
		H expiredToFreeze = null;
		boolean expiredToFreezeAlreadyExpired = false;
		boolean expiredToFreezeRequireExpired = true;
		boolean needAsyncRevokeCheck = false;
		long asyncFallbackCode = ReLoginBindSocketFail;
		slotLock.lock();
		try {
			if (!coord.isLeaderAuthorityValid()) {
				rpc.SendResultCode(GlobalNotLeader);
				return 0;
			}
			if (!host.isOpen() || socket.getUserState() != null) {
				rpc.SendResultCode(BindConflict);
				return 0;
			}
			var active = host.getSessions().get(serverId);
			if (active == null) {
				if (reqEpoch > 0 && coord.isEpochRevokedLocal(reqEpoch)) {
					rpc.SendResultCode(SessionRevoked);
					return 0;
				}
				if (coord.isReclaiming()) {
					var pending = coord.lookupPendingReclaim(serverId, instanceId, reqEpoch);
					if (pending == null) {
						if (!coord.isLeaderAuthorityValid()) {
							rpc.SendResultCode(GlobalNotLeader);
							return 0;
						}
						needAsyncRevokeCheck = reqEpoch > 0;
						asyncFallbackCode = EpochMismatch;
						if (!needAsyncRevokeCheck) {
							rpc.SendResultCode(EpochMismatch);
							return 0;
						}
					} else {
						H reclaimed = host.newHolder(serverId, pending.instanceId(),
								pending.permissionEpoch(), coord.getGlobalTerm(), rpc.Argument.globalCoordinatorHashIndex);
						reclaimed.setReclaimPending(true);
						reclaimed.setEverGranted(true);
						reclaimed.setDebugMode(rpc.Argument.debugMode);
						if (!coord.isLeaderAuthorityValid()) {
							host.retireUnboundHolder(reclaimed);
							rpc.SendResultCode(GlobalNotLeader);
							return 0;
						}
						if (!reclaimed.bindInitialSocket(socket)) {
							host.retireUnboundHolder(reclaimed);
							rpc.SendResultCode(BindConflict);
							return 0;
						}
						host.getSessions().put(serverId, reclaimed);
						if (!coord.isLeaderAuthorityValid()) {
							reclaimed.lock();
							try {
								reclaimed.markRevokingLocked();
								reclaimed.kickLocked();
							} finally {
								reclaimed.unlock();
							}
							host.getSessions().remove(serverId, reclaimed);
							host.retireUnboundHolder(reclaimed);
							rpc.SendResultCode(GlobalNotLeader);
							return 0;
						}
						rpc.Result.leaseEnabled = true;
						rpc.Result.permissionEpoch = reclaimed.permissionEpoch();
						rpc.Result.globalTerm = coord.getGlobalTerm();
						rpc.Result.leaseDurationMs = coord.getLeaseDurationMs();
						rpc.Result.needReclaim = true;
						rpc.SendResultCode(0);
						return 0;
					}
				} else {
					if (!coord.isLeaderAuthorityValid()) {
						rpc.SendResultCode(GlobalNotLeader);
						return 0;
					}
					needAsyncRevokeCheck = reqEpoch > 0;
					asyncFallbackCode = ReLoginBindSocketFail;
					if (!needAsyncRevokeCheck) {
						rpc.SendResultCode(ReLoginBindSocketFail);
						return 0;
					}
				}
			} else {
				active.lock();
				try {
					long nowBoot = BootClock.bootTimeNanos();
					if (!coord.isEpochRevokedLocal(active.permissionEpoch()) && !coord.isLeaderAuthorityValid()) {
						rpc.SendResultCode(GlobalNotLeader);
						return 0;
					}
					if (!active.isActive() || coord.isEpochRevokedLocal(active.permissionEpoch())) {
						expiredToFreeze = active.isActive() ? active : null;
						if (expiredToFreeze == null) {
							rpc.SendResultCode(inactiveSessionErrorCode(coord, active));
							return 0;
						}
						expiredToFreezeAlreadyExpired = active.isExpired(nowBoot);
						expiredToFreezeRequireExpired = !coord.isEpochRevokedLocal(active.permissionEpoch());
					} else if (active.isExpired(nowBoot)) {
						expiredToFreeze = active;
						expiredToFreezeAlreadyExpired = true;
						expiredToFreezeRequireExpired = true;
					} else if (active.permissionEpoch() > 0 && reqEpoch != active.permissionEpoch()) {
						rpc.SendResultCode(EpochMismatch);
						return 0;
					} else if (active.instanceId() != 0 && instanceId != active.instanceId()) {
						rpc.SendResultCode(EpochMismatch);
						return 0;
					} else {
						if (!active.tryRebindSocketLocked(socket, rpc.Argument.globalCoordinatorHashIndex)) {
							rpc.SendResultCode(BindConflict);
							return 0;
						}
						active.setDebugMode(rpc.Argument.debugMode);
						active.refreshActiveLocked(nowBoot);
						rpc.Result.leaseEnabled = true;
						rpc.Result.permissionEpoch = active.permissionEpoch();
						rpc.Result.globalTerm = active.globalTerm();
						rpc.Result.leaseDurationMs = coord.getLeaseDurationMs();
						rpc.Result.needReclaim = active.reclaimPending();
						rpc.SendResultCode(0);
						return 0;
					}
				} finally {
					active.unlock();
				}
			}
		} finally {
			slotLock.unlock();
		}

		if (needAsyncRevokeCheck) {
			long fallback = asyncFallbackCode;
			try {
				Task.executeInDbIoPool(() -> {
					try {
						if (coord.isEpochRevoked(reqEpoch)) {
							rpc.SendResultCode(SessionRevoked);
						} else if (!coord.isLeaderAuthorityValid()) {
							rpc.SendResultCode(GlobalNotLeader);
						} else {
							rpc.SendResultCode(fallback);
						}
					} catch (Throwable ex) {
						logger.warn("ProcessReLogin async revoke check failed for epoch={}", reqEpoch, ex);
						rpc.SendResultCode(!coord.isLeaderAuthorityValid() ? GlobalNotLeader : fallback);
					}
				});
			} catch (Throwable submitEx) {
				logger.warn("ProcessReLogin submit async revoke check failed for epoch={}", reqEpoch, submitEx);
				rpc.SendResultCode(!coord.isLeaderAuthorityValid() ? GlobalNotLeader : fallback);
			}
			return 0;
		}
		if (expiredToFreeze != null) {
			boolean frozen = freezeAndRevoke(
					expiredToFreeze, false, expiredToFreezeAlreadyExpired, expiredToFreezeRequireExpired);
			rpc.SendResultCode(revokeResultErrorCode(coord, expiredToFreeze, frozen));
		}
		return 0;
	}

	@Nullable H precheckReclaim(GlobalLeaseCoordinator coord, Reclaim rpc, Class<H> holderClass) {
		var socket = rpc.getSender();
		if (socket == null)
			return null;
		var userState = socket.getUserState();
		if (!holderClass.isInstance(userState)) {
			rpc.SendResultCode(AcquireNotLogin);
			return null;
		}
		H sender = holderClass.cast(userState);
		if (!host.isOpen() || host.getLeaseCoordinatorOrNull() != coord || !coord.isLeaderAuthorityValid()) {
			rpc.SendResultCode(GlobalNotLeader);
			return null;
		}
		if (rpc.Argument.globalCoordinatorHashIndex != coord.getShardIndex()) {
			logger.error("ProcessReclaim rejected (shard mismatch): serverId={} clientShard={} actualShard={}/{}",
					rpc.Argument.serverId, rpc.Argument.globalCoordinatorHashIndex,
					coord.getShardIndex(), coord.getShardCount());
			rpc.SendResultCode(ShardMismatch);
			return null;
		}
		for (var k : rpc.Argument.modifyKeys) {
			if (!GlobalCoordinatorConst.isKeyOwnedByShard(k, coord.getShardIndex(), coord.getShardCount())) {
				logger.error("ProcessReclaim rejected (wrong shard): key={} expectedShard={} actualShard={}/{} serverId={}",
						k, GlobalCoordinatorConst.computeShardIndex(k, coord.getShardCount()),
						coord.getShardIndex(), coord.getShardCount(), rpc.Argument.serverId);
				rpc.SendResultCode(AcquireWrongShard);
				return null;
			}
		}
		boolean expiredOrRevoked = false;
		boolean alreadyReclaimed = false;
		boolean alreadyExpired = false;
		boolean requireExpired = false;
		sender.lock();
		try {
			long nowBoot = BootClock.bootTimeNanos();
			if (!coord.isEpochRevokedLocal(sender.permissionEpoch()) && !coord.isLeaderAuthorityValid()) {
				rpc.SendResultCode(GlobalNotLeader);
				return null;
			}
			if (!sender.isActive()) {
				rpc.SendResultCode(inactiveSessionErrorCode(coord, sender));
				return null;
			}
			if (host.getSessions().get(sender.serverId()) != sender || sender.sessionId() != socket.getSessionId()) {
				rpc.SendResultCode(BindConflict);
				return null;
			}
			if (sender.serverId() != rpc.Argument.serverId || sender.instanceId() != rpc.Argument.instanceId
					|| sender.hashIndex() != rpc.Argument.globalCoordinatorHashIndex
					|| sender.permissionEpoch() != rpc.Argument.permissionEpoch
					|| sender.globalTerm() != rpc.Argument.globalTerm) {
				rpc.SendResultCode(EpochMismatch);
				return null;
			}
			boolean revokedLocal = coord.isEpochRevokedLocal(sender.permissionEpoch());
			alreadyExpired = sender.isExpired(nowBoot);
			if (revokedLocal || alreadyExpired) {
				expiredOrRevoked = true;
				requireExpired = !revokedLocal;
			} else if (!sender.reclaimPending()) {
				alreadyReclaimed = true;
			} else if (!sender.reclaimProgress().begin(socket.getSessionId(), rpc)) {
				rpc.SendResultCode(BindConflict);
				return null;
			} else {
				sender.refreshActiveLocked(nowBoot);
			}
		} finally {
			sender.unlock();
		}
		if (expiredOrRevoked) {
			boolean frozen = freezeAndRevoke(sender, false, alreadyExpired, requireExpired);
			rpc.SendResultCode(revokeResultErrorCode(coord, sender, frozen));
			return null;
		}
		if (alreadyReclaimed) {
			rpc.SendResultCode(0);
			return null;
		}
		return sender;
	}

	void finishReclaim(GlobalLeaseCoordinator coord, H sender, Reclaim rpc, ReclaimResult result) {
		var reqSocket = rpc.getSender();
		long reqSessionId = reqSocket != null ? reqSocket.getSessionId() : 0L;
		boolean revoked = false;
		boolean notLeader = false;
		long retryCode = 0;
		boolean frozen = false;
		// 统一持 serverSlotLock 与 freezeReclaimEpoch / freezeAndRevoke 严格互斥，消除无锁抢占窗口与 IN_FLIGHT_RETRY 中间态；
		// 判定吊销时在同一次 slotLock + sender.lock() 内直接完成冻结登记与摘除，杜绝释放锁后被并发 Reclaim 重试抢先完成
		var slotLock = host.serverSlotLock(sender.serverId());
		slotLock.lock();
		try {
			// 重启恢复可以沿用同一 epoch。旧回调必须在判定过期、写吊销标记之前退出。
			if (!host.isOpen() || host.getLeaseCoordinatorOrNull() != coord) {
				rpc.SendResultCode(GlobalNotLeader);
				return;
			}
			if (host.getSessions().get(sender.serverId()) != sender) {
				rpc.SendResultCode(revokeResultErrorCode(coord, sender, false));
				return;
			}
			FrozenLease<H> frozenLease = null;
			sender.lock();
			try {
				long nowBoot = BootClock.bootTimeNanos();
				boolean alreadyExpired = sender.isExpired(nowBoot);
				boolean revokedLocal = coord.isEpochRevokedLocal(sender.permissionEpoch());
				// 旧连接/旧批次回调（无论成功还是冲突/读盘失败）必须先于 conflict 与 !reclaimPending 判定拦截，
				// 严禁冻结已恢复会话或借旧回调刷新活跃时间；真实的过期与已吊销检查仍保持独立。
				boolean staleBatch = reqSessionId == 0L
						|| sender.sessionId() != reqSessionId
						|| !sender.reclaimPending()
						|| !sender.reclaimProgress().isInFlight(reqSessionId, rpc);
				if (!revokedLocal && !coord.isLeaderAuthorityValid()) {
					notLeader = true;
				} else if (!sender.isActive() || alreadyExpired || revokedLocal) {
					revoked = true;
				} else if (staleBatch) {
					retryCode = BindConflict;
				} else if (result == ReclaimResult.CONFLICT) {
					revoked = true;
				} else if (!sender.reclaimProgress().finish(reqSessionId, rpc, result)) {
					retryCode = BindConflict;
				} else if (result == ReclaimResult.LOAD_FAILED) {
					// 未确认本批全部键，保留已安装的锁、原偏移和全局门禁，允许租期内重报。
					retryCode = GlobalReclaiming;
				} else if (!sender.reclaimProgress().complete()) {
					// 中间批仅确认已安装，保留会话和全局 RECLAIM 门禁。
					sender.refreshActiveLocked(nowBoot);
				} else if (coord.tryCompleteReclaim(sender.permissionEpoch())) {
					sender.setReclaimPending(false);
					sender.refreshActiveLocked(nowBoot);
				} else if (!coord.isEpochRevokedLocal(sender.permissionEpoch()) && !coord.isLeaderAuthorityValid()) {
					notLeader = true;
				} else {
					revoked = true;
				}
				if (revoked && sender.isActive()) {
					// 抗 GC 停顿顺序（t2 >= t1）：写本地吊销前复核领导权仍有效
					if (!coord.isEpochRevokedLocal(sender.permissionEpoch()) && !coord.isLeaderAuthorityValid()) {
						notLeader = true;
						revoked = false;
					} else {
						frozenLease = freezeLocked(sender, coord, false, alreadyExpired);
					}
				}
			} finally {
				sender.unlock();
			}
			if (frozenLease != null) {
				enqueueFrozenLeaseLocked(frozenLease, coord);
				host.getSessions().remove(sender.serverId(), sender);
				frozen = true;
			}
		} finally {
			slotLock.unlock();
		}
		if (notLeader) {
			rpc.SendResultCode(GlobalNotLeader);
			return;
		}
		if (retryCode != 0) {
			rpc.SendResultCode(retryCode);
			return;
		}
		if (revoked) {
			rpc.SendResultCode(revokeResultErrorCode(coord, sender, frozen));
			return;
		}
		rpc.SendResultCode(0);
	}

	long processNormalClose(NormalClose rpc, Class<H> holderClass) {
		logger.info("ProcessNormalClose: {} RequestId={}", rpc.getSender(), rpc.getSessionId());
		var socket = rpc.getSender();
		if (socket == null)
			return 0;
		var userState = socket.getUserState();
		if (!holderClass.isInstance(userState)) {
			rpc.SendResultCode(AcquireNotLogin);
			return 0;
		}
		H session = holderClass.cast(userState);
		var coord = host.getLeaseCoordinator();
		if (!coord.isLeaderAuthorityValid()) {
			rpc.SendResultCode(GlobalNotLeader);
			return 0;
		}
		boolean revokedOrExpired = false;
		boolean alreadyExpired = false;
		boolean requireExpired = false;
		var slotLock = host.serverSlotLock(session.serverId());
		slotLock.lock();
		try {
			session.lock();
			try {
				long nowBoot = BootClock.bootTimeNanos();
				alreadyExpired = session.isExpired(nowBoot);
				if (coord.isEpochRevokedLocal(session.permissionEpoch())) {
					revokedOrExpired = true;
				} else if (!coord.isLeaderAuthorityValid()) {
					rpc.SendResultCode(GlobalNotLeader);
					return 0;
				} else if (!session.isActive()) {
					rpc.SendResultCode(inactiveSessionErrorCode(coord, session));
					return 0;
				} else if (host.getSessions().get(session.serverId()) != session) {
					rpc.SendResultCode(NormalCloseUnbindFail);
					return 0;
				} else if (session.sessionId() != socket.getSessionId()) {
					rpc.SendResultCode(NormalCloseUnbindFail);
					return 0;
				} else if (session.reclaimPending() || coord.isReclaiming()) {
					// 全局 RECLAIM 门禁期间禁止已先重报的会话提前 NormalClose 逻辑释放，防止掩盖其他待重报会话的双 Modify 冲突。
					rpc.SendResultCode(GlobalReclaiming);
					return 0;
				} else if (alreadyExpired) {
					revokedOrExpired = true;
					requireExpired = true;
				} else if (!session.tryUnBindSocketLocked(socket)) {
					rpc.SendResultCode(NormalCloseUnbindFail);
					return 0;
				} else {
					// 解绑成功后 O(1) 置 CLOSED 并从 epoch 索引注销，所有锁权即刻逻辑释放。
					session.markClosedLocked();
				}
			} finally {
				session.unlock();
			}
			if (!revokedOrExpired)
				host.getSessions().remove(session.serverId(), session);
		} finally {
			slotLock.unlock();
		}
		if (revokedOrExpired) {
			boolean frozen = freezeAndRevoke(session, false, alreadyExpired, requireExpired);
			rpc.SendResultCode(revokeResultErrorCode(coord, session, frozen));
			return 0;
		}

		host.finishNormalClose(session, rpc);
		return 0;
	}

	long processKeepAliveRequest(KeepAlive rpc, Class<H> holderClass) {
		var socket = rpc.getSender();
		if (socket == null)
			return 0;
		var coord = host.getLeaseCoordinator();
		if (!coord.isLeaderAuthorityValid()) {
			rpc.SendResultCode(GlobalNotLeader);
			return 0;
		}
		var userState = socket.getUserState();
		if (!holderClass.isInstance(userState)) {
			rpc.SendResultCode(AcquireNotLogin);
			return 0;
		}
		H sender = holderClass.cast(userState);
		boolean expired = false;
		sender.lock();
		try {
			long nowBoot = BootClock.bootTimeNanos();
			if (coord.isEpochRevokedLocal(sender.permissionEpoch())) {
				rpc.SendResultCode(SessionRevoked);
				return 0;
			}
			if (!coord.isLeaderAuthorityValid()) {
				rpc.SendResultCode(GlobalNotLeader);
				return 0;
			}
			if (!sender.isActive()) {
				rpc.SendResultCode(inactiveSessionErrorCode(coord, sender));
				return 0;
			}
			if (sender.sessionId() != socket.getSessionId()) {
				rpc.SendResultCode(BindConflict);
				return 0;
			}
			if (sender.reclaimPending()) {
				rpc.SendResultCode(GlobalReclaiming);
				return 0;
			}
			if (sender.isExpired(nowBoot)) {
				expired = true;
			} else {
				sender.refreshActiveLocked(nowBoot);
			}
		} finally {
			sender.unlock();
		}
		if (expired) {
			boolean frozen = freezeAndRevoke(sender, FreezeReason.EXPIRED);
			rpc.SendResultCode(revokeResultErrorCode(coord, sender, frozen));
			return 0;
		}
		rpc.SendResult();
		return 0;
	}
}
