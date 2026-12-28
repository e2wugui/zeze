package Zeze.Services;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;
import Zeze.Net.AsyncSocket;
import Zeze.Net.Binary;
import Zeze.Net.Service;
import Zeze.Services.GlobalCacheManager.Cleanup;
import Zeze.Services.GlobalCacheManager.KeepAlive;
import Zeze.Services.GlobalCacheManager.Login;
import Zeze.Services.GlobalCacheManager.NormalClose;
import Zeze.Services.GlobalCacheManager.ReLogin;
import Zeze.Services.GlobalCacheManager.Reclaim;
import Zeze.Util.BootClock;
import Zeze.Util.LongConcurrentHashMap;
import Zeze.Util.Task;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.jspecify.annotations.Nullable;

import static Zeze.Services.GlobalCacheManagerConst.*;

/**
 * 同步版（{@link GlobalCacheManagerServer}）与异步版（{@link GlobalCacheManagerAsyncServer}）GCM 共用的
 * 会话生命周期协作器（通过组合复用，不干扰两者的阻塞/非阻塞键锁执行模型）。
 * <p>
 * 统一收口 Login、ReLogin、Reclaim 前后校验、KeepAlive、NormalClose、Cleanup、
 * 冻结/吊销/延迟释放（{@link FreezeReason}/{@link FrozenLease}）及守护巡检，消除双写漂移。
 */
final class GcmSessionManager<H extends GcmSessionManager.SessionHandle> {
	private static final Logger logger = LogManager.getLogger(GcmSessionManager.class);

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
			List<Binary> releaseKeys,
			long fireGeneration,
			boolean everGranted,
			boolean immediateReleaseAfterFence,
			long safeReleaseBootNanos) {
	}

	interface SessionHandle {
		void lock();

		void unlock();

		int serverId();

		long instanceId();

		long permissionEpoch();

		long gcmTerm();

		int hashIndex();

		long sessionId();

		long generation();

		boolean isActive();

		boolean isCleanClosingOrClosed();

		void markFrozenLocked();

		void markClosingLocked();

		void markReleasedLocked();

		boolean everGranted();

		void setEverGranted(boolean value);

		boolean reclaimPending();

		void setReclaimPending(boolean value);

		long activeBootNanos();

		boolean isExpired(long nowBootNanos);

		void refreshActiveLocked(long nowBootNanos);

		void setDebugMode(boolean debugMode);

		boolean bindInitialSocket(AsyncSocket newSocket);

		boolean tryRebindSocketLocked(AsyncSocket newSocket, int hashIndex);

		boolean tryUnBindSocketLocked(AsyncSocket oldSocket);

		void kickLocked();

		ArrayList<Binary> snapshotAcquiredKeysLocked();
	}

	interface Host<H extends SessionHandle> {
		boolean isOpen();

		Service getServer();

		@Nullable LongConcurrentHashMap<H> getSessionsOrNull();

		LongConcurrentHashMap<H> getSessions();

		ConcurrentHashMap<Long, H> getFrozenReclaimSessions();

		@Nullable GcmLeaseCoordinator getLeaseCoordinatorOrNull();

		GcmLeaseCoordinator getLeaseCoordinator();

		@Nullable AchillesHeelConfig getAchillesHeelConfig();

		GlobalCacheManagerServer.GCMConfig getGcmConfig();

		ReentrantLock serverSlotLock(int serverId);

		H newHolder(int serverId, long instanceId, long permissionEpoch, long gcmTerm, int hashIndex);

		/** 在当前锁表快照上释放冻结会话持有的所有键并最终置 RELEASED。 */
		void finishLeaseRelease(H holder, List<Binary> releaseKeys, long fireGeneration);

		/** NormalClose 释放当前锁表上持有的所有键，全部释放后置 RELEASED、调 markClosedCleanlyAsync 并应答 rpc(0)。 */
		void releaseNormalClose(H holder, List<Binary> releaseKeys, long fireGeneration, NormalClose rpc) throws Exception;
	}

	private final Host<H> host;
	private final java.util.concurrent.atomic.AtomicInteger inFlightLogins = new java.util.concurrent.atomic.AtomicInteger();
	private final java.util.concurrent.atomic.AtomicLong loginAllocSeq = new java.util.concurrent.atomic.AtomicLong();
	private final Object inFlightLoginMonitor = new Object();

	GcmSessionManager(Host<H> host) {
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
	java.util.@Nullable Set<Long> snapshotLiveActiveEpochs() {
		var activeSessions = host.getSessionsOrNull();
		if (activeSessions == null || !host.isOpen())
			return null;
		long seqBefore = loginAllocSeq.get();
		if (inFlightLogins.get() > 0)
			return null;
		var live = new java.util.HashSet<Long>();
		activeSessions.forEach(s -> {
			if (s.permissionEpoch() > 0)
				live.add(s.permissionEpoch());
		});
		if (inFlightLogins.get() > 0 || loginAllocSeq.get() != seqBefore || !host.isOpen())
			return null;
		return live;
	}

	static long inactiveSessionErrorCode(GcmLeaseCoordinator coord, SessionHandle sender) {
		if (coord.isEpochRevokedLocal(sender.permissionEpoch()))
			return SessionRevoked;
		if (!coord.isLeaderAuthorityValid())
			return GcmNotLeader;
		// 仅真实进入 NormalClose 停服的 CLOSING/RELEASED 返回 NormalCloseUnbindFail，严禁将已吊销 RELEASED 会话误判为正常停服
		if (sender.isCleanClosingOrClosed())
			return NormalCloseUnbindFail;
		return SessionRevoked;
	}

	static long revokeResultErrorCode(GcmLeaseCoordinator coord, SessionHandle lease, boolean frozen) {
		if (frozen || coord.isEpochRevokedLocal(lease.permissionEpoch()))
			return SessionRevoked;
		return !coord.isLeaderAuthorityValid() ? GcmNotLeader : BindConflict;
	}

	/**
	 * RECLAIM 超时/退出吊销前半段（写库前）：持 {@code serverSlotLock(serverId)} 冻结会话并踢出连接，
	 * 严禁在墓碑落盘前释放残留锁键；待写库成功后由 {@link #releaseFrozenReclaimEpoch(long)} 统一释放。
	 */
	boolean freezeOnlyByRevokedEpoch(int serverId, long revokedEpoch) {
		var activeSessions = host.getSessionsOrNull();
		if (activeSessions == null)
			return true;
		var slotLock = host.serverSlotLock(serverId);
		slotLock.lock();
		try {
			var coord = host.getLeaseCoordinator();
			if (!coord.isLeaderAuthorityValid())
				return false;
			coord.markLocalRevoked(revokedEpoch);
			var target = activeSessions.get(serverId);
			if (target == null || target.permissionEpoch() != revokedEpoch)
				return true;
			target.lock();
			try {
				if (!target.isActive())
					return true;
				target.markFrozenLocked();
				target.kickLocked();
			} finally {
				target.unlock();
			}
			if (activeSessions.get(serverId) == target)
				activeSessions.remove(serverId, target);
			host.getFrozenReclaimSessions().put(revokedEpoch, target);
			return true;
		} finally {
			slotLock.unlock();
		}
	}

	/** RECLAIM 吊销落盘成功后释放该会话可能已部分安装的残留锁键。 */
	void releaseFrozenReclaimEpoch(long revokedEpoch) {
		var target = host.getFrozenReclaimSessions().remove(revokedEpoch);
		if (target == null)
			return;
		ArrayList<Binary> releaseKeys;
		long fireGeneration;
		target.lock();
		try {
			releaseKeys = target.snapshotAcquiredKeysLocked();
			fireGeneration = target.generation();
		} finally {
			target.unlock();
		}
		host.finishLeaseRelease(target, releaseKeys, fireGeneration);
	}

	/** 本机 gcmTerm 已被新主抢占：立即踢出全部本地连接，禁止继续续租或授权。 */
	void onCoordinatorDeposed() {
		var activeSessions = host.getSessionsOrNull();
		if (activeSessions == null)
			return;
		var all = new ArrayList<H>();
		activeSessions.forEach(all::add);
		for (var session : all) {
			var slotLock = host.serverSlotLock(session.serverId());
			slotLock.lock();
			try {
				session.lock();
				try {
					if (session.isActive()) {
						session.markFrozenLocked();
						session.kickLocked();
					}
				} finally {
					session.unlock();
				}
				if (activeSessions.get(session.serverId()) == session)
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
	 * 冻结并经由控制面 D-Direct 吊销该不可复用会话；绝不在 IO 线程执行数据库写入。
	 */
	boolean freezeAndRevoke(H lease, boolean hasDeathProof, boolean alreadyExpired, boolean requireExpired) {
		var coord = host.getLeaseCoordinator();
		FrozenLease<H> frozen;
		boolean handoffToRevoking = false;
		boolean markedInFlight = false;
		var slotLock = host.serverSlotLock(lease.serverId());
		slotLock.lock();
		try {
			lease.lock();
			try {
				if (!lease.isActive())
					return false;
				long nowBoot = BootClock.bootTimeNanos();
				boolean expiredNow = lease.isExpired(nowBoot);
				if (requireExpired && !expiredNow)
					return false;
				// 抗 GC 停顿顺序（t2 >= t1）：确认过期后、冻结并写入 localRevokedEpochs 前复核领导权仍有效，
				// 严禁已失权旧主污染本地吊销缓存并向健康 GS 返回 SessionRevoked 触发误杀！
				if (!coord.isEpochRevokedLocal(lease.permissionEpoch()) && !coord.isLeaderAuthorityValid())
					return false;
				frozen = freezeLocked(lease, coord, hasDeathProof, alreadyExpired || expiredNow);
			} finally {
				lease.unlock();
			}
			if (frozen.everGranted() || !frozen.releaseKeys().isEmpty()) {
				coord.markLocalRevoked(lease.permissionEpoch());
				if (!coord.tryMarkReclaimAwaitingRelease(lease.permissionEpoch())) {
					// 该 epoch 已被 executeClaimedReclaimRevoke 原子抢占进入 REVOKING：
					// 在持 slotLock 内移交 frozenReclaimSessions，避免重复写库吊销或提前退出 RECLAIM 导致键锁卡 35s。
					host.getFrozenReclaimSessions().put(lease.permissionEpoch(), lease);
					handoffToRevoking = true;
				} else {
					// 在摘除 sessions 前先登记在途吊销，防止 60s 周期孤儿对账在写库落盘前走 cleanClose 绕过墓碑
					coord.markRevokeInFlight(lease.permissionEpoch());
					markedInFlight = true;
				}
			}
			if (host.getSessions().get(lease.serverId()) == lease)
				host.getSessions().remove(lease.serverId(), lease);
		} finally {
			slotLock.unlock();
		}
		if (!handoffToRevoking) {
			try {
				dispatchFrozenLeaseRevoke(frozen);
			} finally {
				if (markedInFlight)
					coord.clearRevokeInFlight(lease.permissionEpoch());
			}
		}
		return true;
	}

	/** 必须在同时持有 {@code serverSlotLock(lease.serverId)} 与 {@code lease.lock()} 时调用。 */
	private FrozenLease<H> freezeLocked(H lease, GcmLeaseCoordinator coord,
										boolean hasDeathProof, boolean alreadyExpired) {
		lease.markFrozenLocked();
		lease.kickLocked();
		var releaseKeys = lease.snapshotAcquiredKeysLocked();
		long fireGeneration = lease.generation();
		boolean everGranted = lease.everGranted() || lease.reclaimPending();
		long safeReleaseBootNanos = lease.activeBootNanos() + coord.getGcmReclaimTimeoutNanos();
		return new FrozenLease<>(lease, releaseKeys, fireGeneration, everGranted,
				hasDeathProof || alreadyExpired, safeReleaseBootNanos);
	}

	void dispatchFrozenLeaseRevoke(FrozenLease<H> frozen) {
		var coord = host.getLeaseCoordinator();
		var lease = frozen.holder();
		if (!frozen.everGranted() && frozen.releaseKeys().isEmpty()) {
			// 从未授予过任何权限的空会话（如 Login 丢包重试）：0 秒释放。
			coord.markClosedCleanlyAsync(lease.permissionEpoch());
			lease.lock();
			try {
				lease.markReleasedLocked();
			} finally {
				lease.unlock();
			}
			return;
		}
		coord.revokeAndScheduleRelease(lease.permissionEpoch(), frozen.immediateReleaseAfterFence(),
				frozen.safeReleaseBootNanos(), () -> {
					host.finishLeaseRelease(lease, frozen.releaseKeys(), frozen.fireGeneration());
					logger.info("Lease revoked & released: serverId={}, epoch={}, keys={}",
							lease.serverId(), lease.permissionEpoch(), frozen.releaseKeys().size());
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
		if (session.hashIndex() != rpc.Argument.globalCacheManagerHashIndex) {
			rpc.SendResultCode(CleanupErrorGlobalCacheManagerHashIndex);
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
			rpc.SendResultCode(GcmNotLeader);
			return 0;
		}
		if (rpc.Argument.exitedInstanceId != 0)
			coord.notifyExitedInstance(rpc.Argument.exitedInstanceId);
		if (coord.isReclaiming()) {
			rpc.SendResultCode(GcmReclaiming);
			return 0;
		}
		// 严禁在 NIO Selector 线程中做 DB 控制面发号写盘：异步卸载到 dbIoPool 执行。
		Task.executeInDbIoPool(() -> completeLoginAsync(rpc, socket, coord));
		return 0;
	}

	private void completeLoginAsync(Login rpc, AsyncSocket socket, GcmLeaseCoordinator coord) {
		try {
			if (!host.isOpen() || socket.isClosed()) {
				rpc.SendResultCode(LoginBindSocketFail);
				return;
			}
			if (coord.isReclaiming()) {
				rpc.SendResultCode(GcmReclaiming);
				return;
			}
			int serverId = rpc.Argument.serverId;
			long instanceId = rpc.Argument.instanceId;
			long exitedInstanceId = rpc.Argument.exitedInstanceId;
			int hashIndex = rpc.Argument.globalCacheManagerHashIndex;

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
				try {
					newEpoch = coord.allocateEpochAndRegister(serverId, instanceId);
				} catch (IllegalStateException preempted) {
					logger.warn("ProcessLogin rejected (term preempted): {}", preempted.getMessage());
					rpc.SendResultCode(GcmNotLeader);
					return;
				}

				FrozenLease<H> frozenOld = null;
				boolean markedOldInFlight = false;
				boolean boundNewLease = false;
				slotLock.lock();
				try {
					if (!host.isOpen() || !coord.isLeaderAuthorityValid() || socket.isClosed() || socket.getUserState() != null) {
						rpc.SendResultCode(!coord.isLeaderAuthorityValid() ? GcmNotLeader : LoginBindSocketFail);
						return;
					}
					var old = host.getSessions().get(serverId);
					if (old != null) {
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
							// 抗 GC 停顿（t2 >= t1）：在判过期之后、冻结并 markLocalRevoked 前复核领导权仍有效，
							// 严禁已失权旧主污染本地吊销缓存并向健康 GS 返回 SessionRevoked 触发误杀！
							if (!coord.isLeaderAuthorityValid()) {
								rpc.SendResultCode(GcmNotLeader);
								return;
							}
							// 在 slotLock + old.lock 内原子冻结 old，杜绝解锁后被并发 KeepAlive/Acquire 续期！
							if (old.isActive())
								frozenOld = freezeLocked(old, coord, deathProof, alreadyExpired);
						} finally {
							old.unlock();
						}
						if (frozenOld != null && (frozenOld.everGranted() || !frozenOld.releaseKeys().isEmpty())) {
							coord.markLocalRevoked(frozenOld.holder().permissionEpoch());
							coord.markRevokeInFlight(frozenOld.holder().permissionEpoch());
							markedOldInFlight = true;
						}
						host.getSessions().remove(serverId, old);
					}
					if (!coord.isLeaderAuthorityValid()) {
						rpc.SendResultCode(GcmNotLeader);
						return;
					}
					H newLease = host.newHolder(serverId, instanceId, newEpoch, coord.getGcmTerm(), hashIndex);
					newLease.setDebugMode(rpc.Argument.debugMode);
					if (!newLease.bindInitialSocket(socket)) {
						rpc.SendResultCode(LoginBindSocketFail);
						return;
					}
					host.getSessions().put(serverId, newLease);
					// Dekker 屏障：put 之后立即复核主权威，防止与一次性 onCoordinatorDeposed 交错泄漏未踢 ACTIVE 会话并回 0
					if (!coord.isLeaderAuthorityValid()) {
						newLease.lock();
						try {
							newLease.markFrozenLocked();
							newLease.kickLocked();
						} finally {
							newLease.unlock();
						}
						host.getSessions().remove(serverId, newLease);
						rpc.SendResultCode(GcmNotLeader);
						return;
					}
					boundNewLease = true;
				} finally {
					slotLock.unlock();
					// 当前已在 dbIoPool 线程且已释放内存锁：凡未绑定成功（含异常路径）均同步注销多余 epoch，避免崩溃后误导新主选主
					if (!boundNewLease)
						coord.markClosedCleanlySync(newEpoch);
					// 即使新连接 bindInitialSocket 失败提前返回，也必须派发已被冻结摘除的 frozenOld 吊销与放权，严防永久锁泄漏！
					if (frozenOld != null) {
						try {
							dispatchFrozenLeaseRevoke(frozenOld);
						} finally {
							if (markedOldInFlight)
								coord.clearRevokeInFlight(frozenOld.holder().permissionEpoch());
						}
					}
				}

				var gcmConfig = host.getGcmConfig();
				rpc.Result.maxNetPing = gcmConfig.maxNetPing;
				rpc.Result.serverProcessTime = gcmConfig.serverProcessTime;
				rpc.Result.serverReleaseTimeout = gcmConfig.serverReleaseTimeout;
				rpc.Result.leaseEnabled = true;
				rpc.Result.permissionEpoch = newEpoch;
				rpc.Result.gcmTerm = coord.getGcmTerm();
				rpc.Result.leaseDurationMs = coord.getLeaseDurationMs();
				rpc.Result.fenceSlotCount = coord.getFenceSlotCount();
				rpc.Result.deploymentId = coord.getDeploymentId();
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
		long reqEpoch = rpc.Argument.permissionEpoch;
		var coord = host.getLeaseCoordinator();
		if (!coord.isLeaderAuthorityValid() || rpc.Argument.gcmTerm > coord.getGcmTerm()) {
			rpc.SendResultCode(GcmNotLeader);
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
				rpc.SendResultCode(GcmNotLeader);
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
				// 检查是否为热备切主 RECLAIM 阶段的健康旧会话回归（单次原子判定，消除 matchPendingReclaim/isReclaimRevoking TOCTOU）
				if (coord.isReclaiming()) {
					var lookup = coord.lookupPendingReclaim(serverId, instanceId, reqEpoch);
					if (lookup.status() == GcmLeaseCoordinator.PendingReclaimStatus.IN_FLIGHT_RETRY) {
						rpc.SendResultCode(coord.isLeaderAuthorityValid() ? BindConflict : GcmNotLeader);
						return 0;
					}
					var pending = lookup.record();
					if (pending == null) {
						if (!coord.isLeaderAuthorityValid()) {
							rpc.SendResultCode(GcmNotLeader);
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
								pending.permissionEpoch(), coord.getGcmTerm(), rpc.Argument.globalCacheManagerHashIndex);
						reclaimed.setReclaimPending(true);
						// 切主回归会话切主前已持有权限，严禁在超时吊销时走 !everGranted 的免吊销捷径
						reclaimed.setEverGranted(true);
						reclaimed.setDebugMode(rpc.Argument.debugMode);
						if (!coord.isLeaderAuthorityValid()) {
							rpc.SendResultCode(GcmNotLeader);
							return 0;
						}
						if (!reclaimed.bindInitialSocket(socket)) {
							rpc.SendResultCode(BindConflict);
							return 0;
						}
						host.getSessions().put(serverId, reclaimed);
						// Dekker 屏障：put 后复核主权威，杜绝与 onCoordinatorDeposed 交错泄漏未踢 ACTIVE 会话
						if (!coord.isLeaderAuthorityValid()) {
							reclaimed.lock();
							try {
								reclaimed.markFrozenLocked();
								reclaimed.kickLocked();
							} finally {
								reclaimed.unlock();
							}
							host.getSessions().remove(serverId, reclaimed);
							rpc.SendResultCode(GcmNotLeader);
							return 0;
						}
						rpc.Result.leaseEnabled = true;
						rpc.Result.permissionEpoch = reclaimed.permissionEpoch();
						rpc.Result.gcmTerm = coord.getGcmTerm();
						rpc.Result.leaseDurationMs = coord.getLeaseDurationMs();
						rpc.Result.needReclaim = true;
						rpc.SendResultCode(0);
						return 0;
					}
				} else {
					if (!coord.isLeaderAuthorityValid()) {
						rpc.SendResultCode(GcmNotLeader);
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
						rpc.SendResultCode(GcmNotLeader);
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
						if (!active.tryRebindSocketLocked(socket, rpc.Argument.globalCacheManagerHashIndex)) {
							rpc.SendResultCode(BindConflict);
							return 0;
						}
						active.setDebugMode(rpc.Argument.debugMode);
						active.refreshActiveLocked(nowBoot);
						rpc.Result.leaseEnabled = true;
						rpc.Result.permissionEpoch = active.permissionEpoch();
						rpc.Result.gcmTerm = active.gcmTerm();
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
			Task.executeInDbIoPool(() -> {
				try {
					if (coord.isEpochRevoked(reqEpoch)) {
						rpc.SendResultCode(SessionRevoked);
					} else if (!coord.isLeaderAuthorityValid()) {
						rpc.SendResultCode(GcmNotLeader);
					} else {
						rpc.SendResultCode(fallback);
					}
				} catch (Throwable ex) {
					logger.warn("ProcessReLogin async revoke check failed for epoch={}", reqEpoch, ex);
					rpc.SendResultCode(!coord.isLeaderAuthorityValid() ? GcmNotLeader : fallback);
				}
			});
			return 0;
		}
		if (expiredToFreeze != null) {
			boolean frozen = freezeAndRevoke(
					expiredToFreeze, false, expiredToFreezeAlreadyExpired, expiredToFreezeRequireExpired);
			rpc.SendResultCode(revokeResultErrorCode(coord, expiredToFreeze, frozen));
		}
		return 0;
	}

	/**
	 * Reclaim 前置校验（Async/Sync 共用）：通过时返回待安装键的 {@code sender}，
	 * 否则已向 {@code rpc} 发送对应结果码（含幂等 0 / SessionRevoked / GcmNotLeader / EpochMismatch）并返回 {@code null}。
	 */
	@Nullable H precheckReclaim(Reclaim rpc, Class<H> holderClass) {
		var socket = rpc.getSender();
		if (socket == null)
			return null;
		var userState = socket.getUserState();
		if (!holderClass.isInstance(userState)) {
			rpc.SendResultCode(AcquireNotLogin);
			return null;
		}
		H sender = holderClass.cast(userState);
		var coord = host.getLeaseCoordinator();
		if (!coord.isLeaderAuthorityValid()) {
			rpc.SendResultCode(GcmNotLeader);
			return null;
		}
		boolean expiredOrRevoked = false;
		boolean alreadyReclaimed = false;
		boolean alreadyExpired = false;
		boolean requireExpired = false;
		sender.lock();
		try {
			long nowBoot = BootClock.bootTimeNanos();
			if (!coord.isEpochRevokedLocal(sender.permissionEpoch()) && !coord.isLeaderAuthorityValid()) {
				rpc.SendResultCode(GcmNotLeader);
				return null;
			}
			if (!sender.isActive()) {
				rpc.SendResultCode(inactiveSessionErrorCode(coord, sender));
				return null;
			}
			if (sender.sessionId() != socket.getSessionId()) {
				rpc.SendResultCode(BindConflict);
				return null;
			}
			if (sender.permissionEpoch() != rpc.Argument.permissionEpoch
					|| sender.gcmTerm() != rpc.Argument.gcmTerm) {
				rpc.SendResultCode(EpochMismatch);
				return null;
			}
			boolean revokedLocal = coord.isEpochRevokedLocal(sender.permissionEpoch());
			alreadyExpired = sender.isExpired(nowBoot);
			if (revokedLocal || alreadyExpired) {
				expiredOrRevoked = true;
				requireExpired = !revokedLocal;
			} else if (!sender.reclaimPending()) {
				// 重复/滞后的 Reclaim 包：幂等返回成功，绝不覆写 SERVING 阶段已变更的锁表！
				alreadyReclaimed = true;
			} else {
				sender.refreshActiveLocked(nowBoot);
			}
		} finally {
			sender.unlock();
		}
		if (expiredOrRevoked) {
			// 仅当 REVOKING 已越过冻结与 markLocalRevoked 提交点才可直返 SessionRevoked，避免未冻结回退窗口绕过领导权复核
			if (coord.isReclaimRevoking(sender.permissionEpoch())
					&& coord.isEpochRevokedLocal(sender.permissionEpoch())) {
				rpc.SendResultCode(SessionRevoked);
				return null;
			}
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

	/** Reclaim 键安装完成后的统一提交/冲突收尾（Async/Sync 共用）。 */
	void finishReclaim(H sender, Reclaim rpc, boolean conflict) {
		var coord = host.getLeaseCoordinator();
		boolean revoked = conflict;
		boolean notLeader = false;
		boolean retryLater = false;
		boolean alreadyExpired = false;
		sender.lock();
		try {
			long nowBoot = BootClock.bootTimeNanos();
			alreadyExpired = sender.isExpired(nowBoot);
			boolean revokedLocal = coord.isEpochRevokedLocal(sender.permissionEpoch());
			if (!revokedLocal && !coord.isLeaderAuthorityValid()) {
				notLeader = true;
			} else if (conflict || !sender.isActive() || alreadyExpired || revokedLocal) {
				if (!revokedLocal && !coord.isLeaderAuthorityValid())
					notLeader = true;
				else
					revoked = true;
			} else if (!sender.reclaimPending()) {
				// 并发重复 Reclaim 已由同会话另一请求完成，幂等返回成功
				sender.refreshActiveLocked(nowBoot);
			} else {
				var outcome = coord.tryCompleteReclaimOutcome(sender.permissionEpoch());
				if (outcome == GcmLeaseCoordinator.ReclaimCompleteOutcome.COMPLETED) {
					sender.setReclaimPending(false);
					sender.refreshActiveLocked(nowBoot);
				} else if (outcome == GcmLeaseCoordinator.ReclaimCompleteOutcome.IN_FLIGHT_RETRY) {
					if (!coord.isLeaderAuthorityValid())
						notLeader = true;
					else
						retryLater = true;
				} else if (!coord.isEpochRevokedLocal(sender.permissionEpoch()) && !coord.isLeaderAuthorityValid()) {
					notLeader = true;
				} else {
					revoked = true;
				}
			}
		} finally {
			sender.unlock();
		}
		if (notLeader) {
			rpc.SendResultCode(GcmNotLeader);
			return;
		}
		if (retryLater) {
			rpc.SendResultCode(BindConflict);
			return;
		}
		if (revoked) {
			if (coord.isReclaimRevoking(sender.permissionEpoch())
					&& coord.isEpochRevokedLocal(sender.permissionEpoch())) {
				rpc.SendResultCode(SessionRevoked);
				return;
			}
			boolean frozen = freezeAndRevoke(sender, false, alreadyExpired, false);
			rpc.SendResultCode(revokeResultErrorCode(coord, sender, frozen));
			return;
		}
		rpc.SendResultCode(0);
	}

	long processNormalClose(NormalClose rpc, Class<H> holderClass) throws Exception {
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
			rpc.SendResultCode(GcmNotLeader);
			return 0;
		}
		ArrayList<Binary> releaseKeys = null;
		long fireGeneration = 0L;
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
					rpc.SendResultCode(GcmNotLeader);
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
				} else if (session.reclaimPending()) {
					rpc.SendResultCode(GcmReclaiming);
					return 0;
				} else if (alreadyExpired) {
					revokedOrExpired = true;
					requireExpired = true;
				} else if (!session.tryUnBindSocketLocked(socket)) {
					rpc.SendResultCode(NormalCloseUnbindFail);
					return 0;
				} else {
					session.markClosingLocked();
					releaseKeys = session.snapshotAcquiredKeysLocked();
					fireGeneration = session.generation();
				}
			} finally {
				session.unlock();
			}
			if (!revokedOrExpired && host.getSessions().get(session.serverId()) == session)
				host.getSessions().remove(session.serverId(), session);
		} finally {
			slotLock.unlock();
		}
		if (revokedOrExpired) {
			boolean frozen = freezeAndRevoke(session, false, alreadyExpired, requireExpired);
			rpc.SendResultCode(revokeResultErrorCode(coord, session, frozen));
			return 0;
		}

		host.releaseNormalClose(session, releaseKeys, fireGeneration, rpc);
		return 0;
	}

	long processKeepAliveRequest(KeepAlive rpc, Class<H> holderClass) {
		var socket = rpc.getSender();
		if (socket == null)
			return 0;
		var coord = host.getLeaseCoordinator();
		if (!coord.isLeaderAuthorityValid()) {
			rpc.SendResultCode(GcmNotLeader);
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
				rpc.SendResultCode(GcmNotLeader);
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
				rpc.SendResultCode(GcmReclaiming);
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
