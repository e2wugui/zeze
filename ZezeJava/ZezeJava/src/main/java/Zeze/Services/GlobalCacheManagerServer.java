package Zeze.Services;

import java.net.InetAddress;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;
import Zeze.Config;
import Zeze.Net.Acceptor;
import Zeze.Net.AsyncSocket;
import Zeze.Net.Binary;
import Zeze.Net.Protocol;
import Zeze.Net.ProtocolHandle;
import Zeze.Net.Rpc;
import Zeze.Net.RpcTimeoutException;
import Zeze.Net.Service;
import Zeze.Raft.RaftConfig;
import Zeze.Serialize.ByteBuffer;
import Zeze.Services.GlobalCacheManager.Acquire;
import Zeze.Services.GlobalCacheManager.BGlobalKeyState;
import Zeze.Services.GlobalCacheManager.Cleanup;
import Zeze.Services.GlobalCacheManager.KeepAlive;
import Zeze.Services.GlobalCacheManager.Login;
import Zeze.Services.GlobalCacheManager.NormalClose;
import Zeze.Services.GlobalCacheManager.ReLogin;
import Zeze.Services.GlobalCacheManager.Reclaim;
import Zeze.Services.GlobalCacheManager.Reduce;
import Zeze.Transaction.Database;
import Zeze.Transaction.DispatchMode;
import Zeze.Transaction.LeaseFence;
import Zeze.Transaction.TransactionLevel;
import Zeze.Util.BootClock;
import Zeze.Util.DaemonTimer;
import Zeze.Util.Id128;
import Zeze.Util.IdentityHashSet;
import Zeze.Util.KVNotNull;
import Zeze.Util.LongConcurrentHashMap;
import Zeze.Util.OutInt;
import Zeze.Util.OutObject;
import Zeze.Util.Task;
import Zeze.Util.TaskSpec;
import Zeze.Util.ZezeCounter;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.apache.logging.log4j.core.LoggerContext;
import org.jspecify.annotations.Nullable;
import org.w3c.dom.Element;
import static Zeze.Util.Args.requireInt;
import static Zeze.Util.Args.requireValue;

/**
 * 同步版全局缓存管理器服务器（单例，范式 D · gcm-direct）：
 * 管理 cache-sync 的全局锁所有权协商（Acquire/Reduce/Release），
 * 每个 GlobalTableKey 一把 ReentrantLock，通过不可复用会话对象（SessionLease）与
 * {@link GcmLeaseCoordinator} 提供的控制面和 D-Direct 数据库栅栏吊销保证跨进程 cache 强一致性。
 */
public final class GlobalCacheManagerServer extends ReentrantLock implements GlobalCacheManagerConst {
	static {
		var level = Level.toLevel(System.getProperty("logLevel"), Level.INFO);
		((LoggerContext)LogManager.getContext(false)).getConfiguration().getRootLogger().setLevel(level);
	}

	private static final boolean ENABLE_PERF = true;
	private static final Logger logger = LogManager.getLogger(GlobalCacheManagerServer.class);
	private static final boolean isDebugEnabled = logger.isDebugEnabled();
	private static final GlobalCacheManagerServer instance = new GlobalCacheManagerServer();

	public static GlobalCacheManagerServer getInstance() {
		return instance;
	}

	enum LeaseState {
		ACTIVE,
		CLOSING,
		FROZEN,
		RELEASED
	}

	// stop 仅停止对象而不置 null，避免在飞协议或晚到守护解引用 NPE；open 作为活/死闸门
	private volatile @Nullable ServerService server;
	private @Nullable AsyncSocket serverSocket;
	private @Nullable ConcurrentHashMap<Binary, CacheState> global;
	private final AtomicLong serialIdGenerator = new AtomicLong();
	// 活跃会话表：仅索引每个 serverId 当前 ACTIVE 的不可复用 SessionLease
	private @Nullable LongConcurrentHashMap<CacheHolder> sessions;
	private final ReentrantLock[] serverSlotLocks = new ReentrantLock[256];
	private final GCMConfig gcmConfig = new GCMConfig();
	private @Nullable AchillesHeelConfig achillesHeelConfig;
	private final DaemonTimer achillesHeelDaemonTimer =
			new DaemonTimer("GlobalCacheManager.AchillesHeelDaemon", 500, this::achillesHeelDaemon);
	private boolean adjustedDaemonPeriod;
	private volatile boolean open;
	private boolean stopping;
	private @Nullable GlobalCacheManagerPerf perf;

	// 范式 D 控制面与参数（可在 start 前注入；0 表示沿用 gcmConfig/XML 配置）
	private @Nullable LeaseControlPlane configuredControlPlane;
	private @Nullable Collection<Database> configuredFenceDatabases;
	private String deploymentId = "";
	private int shardIndex;
	private int shardCount = 1;
	private String topologySpec = "";
	private int leaseDurationMs;
	private int gcmReclaimTimeoutMs;
	private int fenceSlotCount;
	private volatile @Nullable GcmLeaseCoordinator leaseCoordinator;

	private ServerService getServer() {
		var server = this.server;
		assert server != null;
		return server;
	}

	private ConcurrentHashMap<Binary, CacheState> getGlobal() {
		var global = this.global;
		assert global != null;
		return global;
	}

	private LongConcurrentHashMap<CacheHolder> getSessions() {
		var sessions = this.sessions;
		assert sessions != null;
		return sessions;
	}

	private AchillesHeelConfig getAchillesHeelConfig() {
		var config = achillesHeelConfig;
		assert config != null;
		return config;
	}

	private GcmLeaseCoordinator getLeaseCoordinator() {
		var coord = leaseCoordinator;
		assert coord != null;
		return coord;
	}

	public @Nullable GcmLeaseCoordinator getLeaseCoordinatorOrNull() {
		return leaseCoordinator;
	}

	private GlobalCacheManagerPerf getPerf() {
		var perf = this.perf;
		assert perf != null;
		return perf;
	}

	public static final class GCMConfig implements Config.ICustomize {
		// 设置这么大，开始使用后大概会占用700M内存；作为全局服务器足够，
		// 且尽量不重新调整ConcurrentHashMap。
		int initialCapacity = 10_000_000;

		int maxNetPing = 3_000;
		int serverProcessTime = 14_000;
		int serverReleaseTimeout = 60_000;
		int leaseDurationMs = AchillesHeelConfig.DEFAULT_LEASE_DURATION_MS;
		int gcmReclaimTimeoutMs = AchillesHeelConfig.DEFAULT_GCM_LEASE_RECLAIM_MS;
		int fenceSlotCount = LeaseFence.DEFAULT_SLOT_COUNT;
		String deploymentId = "";

		@Override
		public String getName() {
			return "GlobalCacheManager";
		}

		@Override
		public void parse(Element self) {
			var attr = self.getAttribute("InitialCapacity");
			if (!attr.isBlank())
				initialCapacity = Math.max(Integer.parseInt(attr), 31);

			attr = self.getAttribute("MaxNetPing");
			if (!attr.isEmpty())
				maxNetPing = Integer.parseInt(attr);
			attr = self.getAttribute("ServerProcessTime");
			if (!attr.isEmpty())
				serverProcessTime = Integer.parseInt(attr);
			attr = self.getAttribute("ServerReleaseTimeout");
			if (!attr.isEmpty())
				serverReleaseTimeout = Integer.parseInt(attr);
			attr = self.getAttribute("LeaseDurationMs");
			if (!attr.isEmpty())
				leaseDurationMs = Integer.parseInt(attr);
			attr = self.getAttribute("GcmReclaimTimeoutMs");
			if (!attr.isEmpty())
				gcmReclaimTimeoutMs = Integer.parseInt(attr);
			attr = self.getAttribute("FenceSlotCount");
			if (!attr.isEmpty())
				fenceSlotCount = Integer.parseInt(attr);
			attr = self.getAttribute("DeploymentId");
			if (!attr.isEmpty())
				deploymentId = attr;
		}
	}

	public GCMConfig getGcmConfig() {
		return gcmConfig;
	}

	public void setLeaseControlPlane(@Nullable LeaseControlPlane controlPlane) {
		this.configuredControlPlane = controlPlane;
	}

	public void setFenceDatabases(@Nullable Collection<Database> databases) {
		this.configuredFenceDatabases = databases;
	}

	public void setShardMeta(String deploymentId, int shardIndex, int shardCount, String topologySpec) {
		this.deploymentId = deploymentId;
		this.shardIndex = shardIndex;
		this.shardCount = Math.max(1, shardCount);
		this.topologySpec = topologySpec;
	}

	public void setLeaseTimeouts(int leaseDurationMs, int gcmReclaimTimeoutMs) {
		this.leaseDurationMs = leaseDurationMs;
		this.gcmReclaimTimeoutMs = gcmReclaimTimeoutMs;
	}

	public void setFenceSlotCount(int fenceSlotCount) {
		this.fenceSlotCount = fenceSlotCount;
	}

	/** 供单测在单例重启前重置范式 D 注入配置。 */
	public void resetLeaseConfig() {
		configuredControlPlane = null;
		configuredFenceDatabases = null;
		deploymentId = "";
		shardIndex = 0;
		shardCount = 1;
		topologySpec = "";
		leaseDurationMs = 0;
		gcmReclaimTimeoutMs = 0;
		fenceSlotCount = 0;
	}

	private GlobalCacheManagerServer() {
		for (int i = 0; i < serverSlotLocks.length; i++)
			serverSlotLocks[i] = new ReentrantLock();
	}

	public void start(@Nullable InetAddress ipaddress, int port) {
		start(ipaddress, port, null);
	}

	public void start(@Nullable InetAddress ipaddress, int port, @Nullable Config config) {
		lock();
		try {
			if (open || stopping)
				return;

			ZezeCounter.tryInit();

			if (config == null)
				config = Config.load();
			config.parseCustomize(this.gcmConfig);
			achillesHeelConfig = new AchillesHeelConfig(gcmConfig.maxNetPing,
					gcmConfig.serverProcessTime, gcmConfig.serverReleaseTimeout);

			sessions = new LongConcurrentHashMap<>(4096);
			global = new ConcurrentHashMap<>(this.gcmConfig.initialCapacity);
			frozenReclaimSessions.clear();

			var effDeployId = !deploymentId.isEmpty() ? deploymentId
					: (!gcmConfig.deploymentId.isEmpty() ? gcmConfig.deploymentId : config.getName());
			var effTopology = !topologySpec.isEmpty() ? topologySpec : config.getGlobalCacheManagerHostNameOrAddress();
			int effLeaseMs = leaseDurationMs > 0 ? leaseDurationMs : gcmConfig.leaseDurationMs;
			int effReclaimMs = gcmReclaimTimeoutMs > 0 ? gcmReclaimTimeoutMs : gcmConfig.gcmReclaimTimeoutMs;
			int effSlots = fenceSlotCount > 0 ? fenceSlotCount : gcmConfig.fenceSlotCount;
			var coord = GcmLeaseCoordinator.open(
					config, configuredControlPlane, configuredFenceDatabases,
					effDeployId, shardIndex, shardCount, effTopology,
					effLeaseMs, effReclaimMs, effSlots);
			coord.setOnReclaimRevoked(this::freezeOnlyByRevokedEpoch, this::releaseFrozenReclaimEpoch);
			coord.setOnDeposed(this::onCoordinatorDeposed);
			leaseCoordinator = coord;

			server = new ServerService(config);

			getServer().AddFactoryHandle(Acquire.TypeId_, new Service.ProtocolFactoryHandle<>(
					Acquire::new, this::processAcquireRequest, TransactionLevel.None, DispatchMode.Normal));
			getServer().AddFactoryHandle(Reduce.TypeId_, new Service.ProtocolFactoryHandle<>(
					Reduce::new, null, TransactionLevel.None, DispatchMode.Critical));
			getServer().AddFactoryHandle(Login.TypeId_, new Service.ProtocolFactoryHandle<>(
					Login::new, this::processLogin, TransactionLevel.None, DispatchMode.Critical));
			getServer().AddFactoryHandle(ReLogin.TypeId_, new Service.ProtocolFactoryHandle<>(
					ReLogin::new, this::processReLogin, TransactionLevel.None, DispatchMode.Critical));
			getServer().AddFactoryHandle(Reclaim.TypeId_, new Service.ProtocolFactoryHandle<>(
					Reclaim::new, this::processReclaim, TransactionLevel.None, DispatchMode.Critical));
			getServer().AddFactoryHandle(NormalClose.TypeId_, new Service.ProtocolFactoryHandle<>(
					NormalClose::new, this::processNormalClose, TransactionLevel.None, DispatchMode.Critical));
			getServer().AddFactoryHandle(Cleanup.TypeId_, new Service.ProtocolFactoryHandle<>(
					Cleanup::new, this::processCleanup, TransactionLevel.None, DispatchMode.Direct));
			getServer().AddFactoryHandle(KeepAlive.TypeId_, new Service.ProtocolFactoryHandle<>(
					KeepAlive::new, this::processKeepAliveRequest, TransactionLevel.None, DispatchMode.Direct));

			open = true;
			try {
				if (ENABLE_PERF)
					perf = new GlobalCacheManagerPerf("", serialIdGenerator);
				serverSocket = getServer().newServerSocket(ipaddress, port,
						new Acceptor(port, ipaddress != null ? ipaddress.getHostAddress() : null));

				// 守护周期需自适应小于 leaderLeaseWindowNanos/3，防止低裕度配置下 500ms 固定周期饿死任期自检
				long marginMs = Math.max(0L, (long)effReclaimMs - effLeaseMs);
				long daemonPeriodMs = marginMs > 0L ? Math.min(500L, Math.max(25L, marginMs / 6L)) : 500L;
				if (daemonPeriodMs < 500L) {
					achillesHeelDaemonTimer.setPeriodMs(daemonPeriodMs);
					adjustedDaemonPeriod = true;
				}
				achillesHeelDaemonTimer.start();
			} catch (RuntimeException e) {
				try {
					stop();
				} catch (Throwable ex) {
					logger.error("start failed and stop cleanup exception: ", ex);
				}
				throw e;
			}
		} finally {
			unlock();
		}
	}

	private ReentrantLock serverSlotLock(int serverId) {
		return serverSlotLocks[serverId & (serverSlotLocks.length - 1)];
	}

	private final ConcurrentHashMap<Long, CacheHolder> frozenReclaimSessions = new ConcurrentHashMap<>();

	private void freezeOnlyByRevokedEpoch(int serverId, long revokedEpoch) {
		var activeSessions = sessions;
		if (activeSessions == null)
			return;
		var slotLock = serverSlotLock(serverId);
		slotLock.lock();
		try {
			getLeaseCoordinator().markLocalRevoked(revokedEpoch);
			var target = activeSessions.get(serverId);
			if (target == null || target.permissionEpoch != revokedEpoch)
				return;
			target.lock();
			try {
				if (target.leaseState != LeaseState.ACTIVE)
					return;
				target.leaseState = LeaseState.FROZEN;
				target.kickLocked();
			} finally {
				target.unlock();
			}
			if (activeSessions.get(serverId) == target)
				activeSessions.remove(serverId, target);
			frozenReclaimSessions.put(revokedEpoch, target);
		} finally {
			slotLock.unlock();
		}
	}

	private void releaseFrozenReclaimEpoch(long revokedEpoch) {
		var target = frozenReclaimSessions.remove(revokedEpoch);
		if (target == null)
			return;
		ArrayList<Binary> releaseKeys;
		long fireGeneration;
		target.lock();
		try {
			releaseKeys = new ArrayList<>(target.acquired.keySet());
			fireGeneration = target.generation;
		} finally {
			target.unlock();
		}
		finishLeaseRelease(target, releaseKeys, fireGeneration, getGlobal());
	}

	private void onCoordinatorDeposed() {
		var activeSessions = sessions;
		if (activeSessions == null)
			return;
		var all = new ArrayList<CacheHolder>();
		activeSessions.forEach(all::add);
		for (var session : all) {
			var slotLock = serverSlotLock(session.serverId);
			slotLock.lock();
			try {
				session.lock();
				try {
					if (session.leaseState == LeaseState.ACTIVE) {
						session.leaseState = LeaseState.FROZEN;
						session.kickLocked();
					}
				} finally {
					session.unlock();
				}
				if (activeSessions.get(session.serverId) == session)
					activeSessions.remove(session.serverId, session);
			} finally {
				slotLock.unlock();
			}
		}
	}

	private void achillesHeelDaemon() {
		BootClock.refreshBootOffset();
		var coord = leaseCoordinator;
		if (coord != null) {
			coord.tickReclaimTimeout();
			if (!coord.isLeaderAuthorityValid())
				return;
		}

		var activeSessions = sessions;
		if (activeSessions == null)
			return;
		activeSessions.forEach(session -> {
			boolean expired;
			session.lock();
			try {
				expired = session.leaseState == LeaseState.ACTIVE && session.isExpired(BootClock.bootTimeNanos());
			} finally {
				session.unlock();
			}
			if (expired)
				freezeAndRevokeLease(session, false, true, true);
		});
	}

	private boolean freezeAndRevokeLease(CacheHolder lease, boolean hasDeathProof, boolean alreadyExpired,
										 boolean requireExpired) {
		ArrayList<Binary> releaseKeys;
		long fireGeneration;
		boolean everGranted;
		boolean wasReclaimPending;
		long safeReleaseBootNanos;
		var coord = getLeaseCoordinator();
		var slotLock = serverSlotLock(lease.serverId);
		slotLock.lock();
		try {
			lease.lock();
			try {
				if (lease.leaseState != LeaseState.ACTIVE)
					return false;
				if (requireExpired && !lease.isExpired(BootClock.bootTimeNanos()))
					return false;
				// 抗 GC 停顿顺序（t2 >= t1）：确认过期后、冻结并写入 localRevokedEpochs 前复核领导权仍有效，
				// 严禁已失权旧主污染本地吊销缓存并向健康 GS 返回 SessionRevoked 触发误杀！
				if (!coord.isEpochRevokedLocal(lease.permissionEpoch) && !coord.isLeaderAuthorityValid())
					return false;
				lease.leaseState = LeaseState.FROZEN;
				lease.kickLocked();
				releaseKeys = new ArrayList<>(lease.acquired.keySet());
				fireGeneration = lease.generation;
				everGranted = lease.everGranted;
				wasReclaimPending = lease.reclaimPending;
				safeReleaseBootNanos = lease.activeBootNanos + coord.getGcmReclaimTimeoutNanos();
			} finally {
				lease.unlock();
			}
			if (everGranted || wasReclaimPending || !releaseKeys.isEmpty())
				coord.markLocalRevoked(lease.permissionEpoch);
			if (getSessions().get(lease.serverId) == lease)
				getSessions().remove(lease.serverId, lease);
		} finally {
			slotLock.unlock();
		}

		scheduleRevokeAndRelease(lease, releaseKeys, fireGeneration, everGranted || wasReclaimPending,
				safeReleaseBootNanos, hasDeathProof, alreadyExpired);
		return true;
	}

	private static long revokeResultErrorCode(GcmLeaseCoordinator coord, CacheHolder lease, boolean frozen) {
		if (frozen || coord.isEpochRevokedLocal(lease.permissionEpoch))
			return SessionRevoked;
		return !coord.isLeaderAuthorityValid() ? GcmNotLeader : BindConflict;
	}

	private void scheduleRevokeAndRelease(CacheHolder lease, List<Binary> releaseKeys, long fireGeneration,
										  boolean everGranted, long safeReleaseBootNanos,
										  boolean hasDeathProof, boolean alreadyExpired) {
		var coord = getLeaseCoordinator();
		var operationGlobal = getGlobal();
		if (!everGranted && releaseKeys.isEmpty()) {
			coord.markClosedCleanlyAsync(lease.permissionEpoch);
			finishLeaseRelease(lease, releaseKeys, fireGeneration, operationGlobal);
			return;
		}
		boolean immediateReleaseAfterFence = hasDeathProof || alreadyExpired;
		coord.revokeAndScheduleRelease(lease.permissionEpoch, immediateReleaseAfterFence, safeReleaseBootNanos, () -> {
			finishLeaseRelease(lease, releaseKeys, fireGeneration, operationGlobal);
			logger.info("Sync GCM lease revoked & released: serverId={}, epoch={}, keys={}",
					lease.serverId, lease.permissionEpoch, releaseKeys.size());
		});
	}

	private void finishLeaseRelease(CacheHolder lease, List<Binary> releaseKeys, long fireGeneration,
									ConcurrentHashMap<Binary, CacheState> operationGlobal) {
		for (var k : releaseKeys) {
			try {
				release(lease, k, false, fireGeneration, operationGlobal);
			} catch (InterruptedException ex) {
				Thread.currentThread().interrupt();
				logger.warn("finishLeaseRelease interrupted: lease={} key={}", lease, k, ex);
				return;
			}
		}
		lease.lock();
		try {
			lease.leaseState = LeaseState.RELEASED;
		} finally {
			lease.unlock();
		}
	}

	public void stop() throws Exception {
		lock();
		try {
			if (!open)
				return;
			open = false;
			stopping = true;
		} finally {
			unlock();
		}
		achillesHeelDaemonTimer.stop();
		if (adjustedDaemonPeriod) {
			achillesHeelDaemonTimer.setPeriodMs(500);
			adjustedDaemonPeriod = false;
		}
		lock();
		try {
			if (serverSocket != null) {
				serverSocket.close();
				serverSocket = null;
			}
			getServer().stop();
			if (perf != null)
				getPerf().close();
			if (leaseCoordinator != null)
				leaseCoordinator.close();
			frozenReclaimSessions.clear();
		} finally {
			stopping = false;
			unlock();
		}
	}

	private long processCleanup(Cleanup rpc) {
		logger.info("ProcessCleanup: {} RequestId={} {}", rpc.getSender(), rpc.getSessionId(), rpc.Argument);
		if (achillesHeelConfig != null) {
			logger.warn("ProcessCleanup: {} RequestId={} result={}",
					rpc.getSender(), rpc.getSessionId(), CleanupErrorDisabled);
			rpc.SendResultCode(CleanupErrorDisabled);
			return 0;
		}
		if (!rpc.Argument.secureKey.equals("Ok! verify secure.")) {
			rpc.SendResultCode(CleanupErrorSecureKey);
			return 0;
		}
		var session = getSessions().get(rpc.Argument.serverId);
		if (session == null) {
			rpc.SendResultCode(0);
			return 0;
		}
		if (session.globalCacheManagerHashIndex != rpc.Argument.globalCacheManagerHashIndex) {
			rpc.SendResultCode(CleanupErrorGlobalCacheManagerHashIndex);
			return 0;
		}
		if (getServer().GetSocket(session.sessionId) != null) {
			rpc.SendResultCode(CleanupErrorHasConnection);
			return 0;
		}
		freezeAndRevokeLease(session, true, true, false);
		rpc.SendResultCode(0);
		return 0;
	}

	private long processLogin(Login rpc) {
		logger.info("ProcessLogin: {} RequestId={} {}", rpc.getSender(), rpc.getSessionId(), rpc.Argument);
		var socket = rpc.getSender();
		if (socket == null)
			return 0;
		var coord = getLeaseCoordinator();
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
		Task.executeInDbIoPool(() -> completeLoginAsync(rpc, socket, coord));
		return 0;
	}

	private void completeLoginAsync(Login rpc, AsyncSocket socket, GcmLeaseCoordinator coord) {
		try {
			if (!open || socket.isClosed()) {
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

			// 预检：在向控制面分配新 epoch 前先做快速失败校验，避免非法重试污染活跃 epoch 登记表
			var slotLock = serverSlotLock(serverId);
			slotLock.lock();
			try {
				if (!open || socket.isClosed() || socket.getUserState() != null) {
					rpc.SendResultCode(LoginBindSocketFail);
					return;
				}
				var existing = getSessions().get(serverId);
				if (existing != null) {
					existing.lock();
					try {
						boolean oldSocketAlive = existing.sessionId != 0
								&& getServer().GetSocket(existing.sessionId) != null;
						boolean oldExpired = existing.isExpired(BootClock.bootTimeNanos());
						boolean sameEmptyRetry = instanceId != 0
								&& existing.instanceId == instanceId && !existing.everGranted;
						boolean hasProof = sameEmptyRetry
								|| (exitedInstanceId != 0 && exitedInstanceId == existing.instanceId);
						if (oldSocketAlive && !oldExpired && !hasProof) {
							logger.warn("ProcessLogin precheck rejected: serverId={} live socket sessionId={}",
									serverId, existing.sessionId);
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
			try {
				newEpoch = coord.allocateEpochAndRegister(serverId, instanceId);
			} catch (IllegalStateException preempted) {
				logger.warn("ProcessLogin rejected (term preempted): {}", preempted.getMessage());
				rpc.SendResultCode(GcmNotLeader);
				return;
			}

			CacheHolder oldFrozen = null;
			ArrayList<Binary> oldReleaseKeys = null;
			long oldFireGen = 0L;
			boolean oldEverGranted = false;
			long oldSafeReleaseBoot = 0L;
			boolean deathProof = false;
			boolean alreadyExpired = false;
			boolean boundNewLease = false;
			CacheHolder newLease;
			slotLock.lock();
			try {
				if (!open || !coord.isLeaderAuthorityValid() || socket.isClosed() || socket.getUserState() != null) {
					rpc.SendResultCode(!coord.isLeaderAuthorityValid() ? GcmNotLeader : LoginBindSocketFail);
					return;
				}
				var old = getSessions().get(serverId);
				if (old != null) {
					boolean oldSocketAlive;
					old.lock();
					try {
						if (newEpoch <= old.permissionEpoch) {
							logger.warn("ProcessLogin rejected stale concurrent epoch={} <= current epoch={} serverId={}",
									newEpoch, old.permissionEpoch, serverId);
							rpc.SendResultCode(LoginBindSocketFail);
							return;
						}
						long nowBoot = BootClock.bootTimeNanos();
						oldSocketAlive = old.sessionId != 0 && getServer().GetSocket(old.sessionId) != null;
						alreadyExpired = old.isExpired(nowBoot);
						boolean sameEmptyRetry = instanceId != 0 && old.instanceId == instanceId && !old.everGranted;
						deathProof = sameEmptyRetry || (exitedInstanceId != 0 && exitedInstanceId == old.instanceId);
						if (oldSocketAlive && !alreadyExpired && !deathProof) {
							logger.warn("ProcessLogin rejected: serverId={} already has live socket sessionId={}",
									serverId, old.sessionId);
							rpc.SendResultCode(LoginBindSocketFail);
							return;
						}
						if (old.leaseState == LeaseState.ACTIVE) {
							old.leaseState = LeaseState.FROZEN;
							old.kickLocked();
							oldReleaseKeys = new ArrayList<>(old.acquired.keySet());
							oldFireGen = old.generation;
							oldEverGranted = old.everGranted || old.reclaimPending;
							oldSafeReleaseBoot = old.activeBootNanos + coord.getGcmReclaimTimeoutNanos();
							oldFrozen = old;
						}
					} finally {
						old.unlock();
					}
					if (oldFrozen != null && (oldEverGranted || (oldReleaseKeys != null && !oldReleaseKeys.isEmpty())))
						coord.markLocalRevoked(oldFrozen.permissionEpoch);
					getSessions().remove(serverId, old);
				}
				newLease = new CacheHolder(serverId, instanceId, newEpoch, coord.getGcmTerm(), hashIndex);
				newLease.setDebugMode(rpc.Argument.debugMode);
				if (!newLease.bindInitialSocket(socket)) {
					rpc.SendResultCode(LoginBindSocketFail);
					return;
				}
				getSessions().put(serverId, newLease);
				boundNewLease = true;
			} finally {
				slotLock.unlock();
				// 当前已在 dbIoPool 线程且已释放内存锁：凡未绑定成功（含异常路径）均同步注销多余 epoch，避免崩溃后误导新主选主
				if (!boundNewLease)
					coord.markClosedCleanlySync(newEpoch);
				// 即使新连接 bindInitialSocket 失败提前返回，也必须派发已冻结摘除的 oldFrozen 吊销与放权，严防永久锁泄漏！
				if (oldFrozen != null && oldReleaseKeys != null) {
					scheduleRevokeAndRelease(oldFrozen, oldReleaseKeys, oldFireGen, oldEverGranted,
							oldSafeReleaseBoot, deathProof, alreadyExpired);
				}
			}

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
		} catch (Throwable ex) {
			logger.error("ProcessLogin failed", ex);
			rpc.SendResultCode(LoginBindSocketFail);
		}
	}

	private long processReLogin(ReLogin rpc) {
		logger.info("ProcessReLogin: {} RequestId={} {}", rpc.getSender(), rpc.getSessionId(), rpc.Argument);
		var socket = rpc.getSender();
		if (socket == null)
			return 0;
		int serverId = rpc.Argument.serverId;
		long instanceId = rpc.Argument.instanceId;
		long reqEpoch = rpc.Argument.permissionEpoch;
		long reqTerm = rpc.Argument.gcmTerm;
		var coord = getLeaseCoordinator();
		if (!coord.isLeaderAuthorityValid() || reqTerm > coord.getGcmTerm()) {
			rpc.SendResultCode(GcmNotLeader);
			return 0;
		}
		if (reqEpoch > 0 && coord.isEpochRevokedLocal(reqEpoch)) {
			rpc.SendResultCode(SessionRevoked);
			return 0;
		}

		var slotLock = serverSlotLock(serverId);
		CacheHolder expiredToFreeze = null;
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
			if (!open || socket.getUserState() != null) {
				rpc.SendResultCode(BindConflict);
				return 0;
			}
			var active = getSessions().get(serverId);
			if (active == null) {
				if (coord.isReclaiming()) {
					var pending = coord.matchPendingReclaim(serverId, instanceId, reqEpoch);
					if (pending == null) {
						if (!coord.isLeaderAuthorityValid()) {
							rpc.SendResultCode(GcmNotLeader);
							return 0;
						}
						if (reqEpoch > 0) {
							needAsyncRevokeCheck = true;
							asyncFallbackCode = EpochMismatch;
						} else {
							rpc.SendResultCode(EpochMismatch);
						}
					} else {
						var reclaimed = new CacheHolder(serverId, pending.instanceId(),
								pending.permissionEpoch(), coord.getGcmTerm(), rpc.Argument.globalCacheManagerHashIndex);
						reclaimed.reclaimPending = true;
						reclaimed.everGranted = true;
						reclaimed.setDebugMode(rpc.Argument.debugMode);
						if (!reclaimed.bindInitialSocket(socket)) {
							rpc.SendResultCode(BindConflict);
							return 0;
						}
						getSessions().put(serverId, reclaimed);
						rpc.Result.leaseEnabled = true;
						rpc.Result.permissionEpoch = reclaimed.permissionEpoch;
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
					if (reqEpoch > 0) {
						needAsyncRevokeCheck = true;
						asyncFallbackCode = ReLoginBindSocketFail;
					} else {
						rpc.SendResultCode(ReLoginBindSocketFail);
						return 0;
					}
				}
			} else {
				active.lock();
				try {
					long nowBoot = BootClock.bootTimeNanos();
					if (!coord.isEpochRevokedLocal(active.permissionEpoch) && !coord.isLeaderAuthorityValid()) {
						rpc.SendResultCode(GcmNotLeader);
						return 0;
					}
					if (active.leaseState != LeaseState.ACTIVE || coord.isEpochRevokedLocal(active.permissionEpoch)) {
						expiredToFreeze = active.leaseState == LeaseState.ACTIVE ? active : null;
						if (expiredToFreeze == null) {
							rpc.SendResultCode(inactiveSessionErrorCode(coord, active));
							return 0;
						}
						expiredToFreezeAlreadyExpired = active.isExpired(nowBoot);
						expiredToFreezeRequireExpired = !coord.isEpochRevokedLocal(active.permissionEpoch);
					} else if (active.isExpired(nowBoot)) {
						expiredToFreeze = active;
						expiredToFreezeAlreadyExpired = true;
						expiredToFreezeRequireExpired = true;
					} else if (active.permissionEpoch > 0 && reqEpoch != active.permissionEpoch) {
						rpc.SendResultCode(EpochMismatch);
						return 0;
					} else if (active.instanceId != 0 && instanceId != active.instanceId) {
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
						rpc.Result.permissionEpoch = active.permissionEpoch;
						rpc.Result.gcmTerm = active.gcmTerm;
						rpc.Result.leaseDurationMs = coord.getLeaseDurationMs();
						rpc.Result.needReclaim = active.reclaimPending;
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
			boolean frozen = freezeAndRevokeLease(
					expiredToFreeze, false, expiredToFreezeAlreadyExpired, expiredToFreezeRequireExpired);
			rpc.SendResultCode(revokeResultErrorCode(coord, expiredToFreeze, frozen));
		}
		return 0;
	}

	private long processReclaim(Reclaim rpc) {
		var socket = rpc.getSender();
		if (socket == null)
			return 0;
		var userState = socket.getUserState();
		if (!(userState instanceof CacheHolder sender)) {
			rpc.SendResultCode(AcquireNotLogin);
			return 0;
		}
		var coord = getLeaseCoordinator();
		if (!coord.isLeaderAuthorityValid()) {
			rpc.SendResultCode(GcmNotLeader);
			return 0;
		}
		if (coord.isEpochRevokedLocal(sender.permissionEpoch)) {
			if (coord.isReclaimRevoking(sender.permissionEpoch)) {
				rpc.SendResultCode(SessionRevoked);
				return 0;
			}
			boolean alreadyExpired;
			sender.lock();
			try {
				alreadyExpired = sender.isExpired(BootClock.bootTimeNanos());
			} finally {
				sender.unlock();
			}
			boolean frozen = freezeAndRevokeLease(sender, false, alreadyExpired, false);
			rpc.SendResultCode(revokeResultErrorCode(coord, sender, frozen));
			return 0;
		}
		boolean expired = false;
		boolean alreadyReclaimed = false;
		sender.lock();
		try {
			long nowBoot = BootClock.bootTimeNanos();
			if (!coord.isEpochRevokedLocal(sender.permissionEpoch) && !coord.isLeaderAuthorityValid()) {
				rpc.SendResultCode(GcmNotLeader);
				return 0;
			}
			if (sender.leaseState != LeaseState.ACTIVE) {
				rpc.SendResultCode(inactiveSessionErrorCode(coord, sender));
				return 0;
			}
			if (sender.sessionId != socket.getSessionId()
					|| sender.permissionEpoch != rpc.Argument.permissionEpoch
					|| sender.gcmTerm != rpc.Argument.gcmTerm) {
				rpc.SendResultCode(EpochMismatch);
				return 0;
			}
			if (sender.isExpired(nowBoot)) {
				expired = true;
			} else if (!sender.reclaimPending) {
				alreadyReclaimed = true;
			} else {
				sender.refreshActiveLocked(nowBoot);
			}
		} finally {
			sender.unlock();
		}
		if (expired) {
			if (coord.isReclaimRevoking(sender.permissionEpoch)) {
				rpc.SendResultCode(SessionRevoked);
				return 0;
			}
			boolean frozen = freezeAndRevokeLease(sender, false, true, true);
			rpc.SendResultCode(revokeResultErrorCode(coord, sender, frozen));
			return 0;
		}
		if (alreadyReclaimed) {
			rpc.SendResultCode(0);
			return 0;
		}

		var operationGlobal = getGlobal();
		for (var k : rpc.Argument.modifyKeys) {
			while (true) {
				var cs = operationGlobal.computeIfAbsent(k, CacheState::new);
				boolean conflict = false;
				cs.lock();
				try {
					while (cs.acquireStatePending != StateInvalid && cs.acquireStatePending != StateRemoved)
						cs.await();
					if (cs.acquireStatePending == StateRemoved)
						continue;
					sender.lock();
					try {
						if (sender.leaseState != LeaseState.ACTIVE || !sender.reclaimPending
								|| coord.isEpochRevokedLocal(sender.permissionEpoch)) {
							if (cs.modify == null && cs.share.isEmpty()) {
								cs.acquireStatePending = StateRemoved;
								operationGlobal.remove(k, cs);
							}
							long rc = (sender.leaseState != LeaseState.ACTIVE
									|| coord.isEpochRevokedLocal(sender.permissionEpoch))
									? inactiveSessionErrorCode(coord, sender) : 0;
							rpc.SendResultCode(rc);
							return 0;
						}
						if ((cs.modify != null && cs.modify != sender) || !cs.share.isEmpty()) {
							logger.error("Sync ProcessReclaim conflict on key={} existingModify={} shareSize={} sender={}",
									k, cs.modify, cs.share.size(), sender);
							conflict = true;
						} else {
							cs.modify = sender;
							sender.acquired.put(cs.globalKey, StateModify);
							sender.everGranted = true;
						}
					} finally {
						sender.unlock();
					}
					if (conflict && cs.modify == null && cs.share.isEmpty()) {
						cs.acquireStatePending = StateRemoved;
						operationGlobal.remove(k, cs);
					}
					if (!conflict)
						break;
				} catch (InterruptedException ie) {
					Thread.currentThread().interrupt();
					rpc.SendResultCode(AcquireException);
					return 0;
				} finally {
					cs.unlock();
				}
				// 冲突时在 cs.lock 外先检查是否已常规退位（非本地吊销），否则冻结并吊销 sender（绝不 0ms 误放权）
				if (!coord.isEpochRevokedLocal(sender.permissionEpoch) && !coord.isLeaderAuthorityValid()) {
					rpc.SendResultCode(GcmNotLeader);
					return 0;
				}
				if (coord.isReclaimRevoking(sender.permissionEpoch)) {
					rpc.SendResultCode(SessionRevoked);
					return 0;
				}
				boolean conflictExpired;
				sender.lock();
				try {
					conflictExpired = sender.isExpired(BootClock.bootTimeNanos());
				} finally {
					sender.unlock();
				}
				boolean frozen = freezeAndRevokeLease(sender, false, conflictExpired, false);
				rpc.SendResultCode(revokeResultErrorCode(coord, sender, frozen));
				return 0;
			}
		}

		boolean revoked = false;
		boolean notLeader = false;
		boolean alreadyExpired = false;
		sender.lock();
		try {
			long nowBoot = BootClock.bootTimeNanos();
			alreadyExpired = sender.isExpired(nowBoot);
			boolean revokedLocal = coord.isEpochRevokedLocal(sender.permissionEpoch);
			if (!revokedLocal && !coord.isLeaderAuthorityValid()) {
				notLeader = true;
			} else if (sender.leaseState != LeaseState.ACTIVE || alreadyExpired || revokedLocal) {
				if (!revokedLocal && !coord.isLeaderAuthorityValid())
					notLeader = true;
				else
					revoked = true;
			} else if (!sender.reclaimPending) {
				// 并发重复 Reclaim 已由同会话另一请求完成，幂等返回成功
				sender.refreshActiveLocked(nowBoot);
			} else if (!coord.tryCompleteReclaim(sender.permissionEpoch)) {
				if (!coord.isEpochRevokedLocal(sender.permissionEpoch) && !coord.isLeaderAuthorityValid())
					notLeader = true;
				else
					revoked = true;
			} else {
				sender.reclaimPending = false;
				sender.refreshActiveLocked(nowBoot);
			}
		} finally {
			sender.unlock();
		}
		if (notLeader) {
			rpc.SendResultCode(GcmNotLeader);
			return 0;
		}
		if (revoked) {
			if (coord.isReclaimRevoking(sender.permissionEpoch)) {
				rpc.SendResultCode(SessionRevoked);
				return 0;
			}
			boolean frozen = freezeAndRevokeLease(sender, false, alreadyExpired, false);
			rpc.SendResultCode(revokeResultErrorCode(coord, sender, frozen));
			return 0;
		}
		rpc.SendResultCode(0);
		return 0;
	}

	private static long inactiveSessionErrorCode(GcmLeaseCoordinator coord, CacheHolder sender) {
		if (!coord.isEpochRevokedLocal(sender.permissionEpoch) && !coord.isLeaderAuthorityValid())
			return GcmNotLeader;
		return SessionRevoked;
	}

	private long processNormalClose(NormalClose rpc) throws Exception {
		logger.info("ProcessNormalClose: {} RequestId={}", rpc.getSender(), rpc.getSessionId());
		var socket = rpc.getSender();
		if (socket == null)
			return 0;
		var session = (CacheHolder)socket.getUserState();
		if (session == null) {
			logger.warn("ProcessNormalClose: {} RequestId={} result={}",
					rpc.getSender(), rpc.getSessionId(), AcquireNotLogin);
			rpc.SendResultCode(AcquireNotLogin);
			return 0;
		}
		var coord = getLeaseCoordinator();
		if (!coord.isLeaderAuthorityValid()) {
			rpc.SendResultCode(GcmNotLeader);
			return 0;
		}
		ArrayList<Binary> releaseKeys = null;
		long fireGeneration = 0L;
		boolean revokedOrExpired = false;
		boolean alreadyExpired = false;
		boolean requireExpired = false;
		var slotLock = serverSlotLock(session.serverId);
		slotLock.lock();
		try {
			session.lock();
			try {
				long nowBoot = BootClock.bootTimeNanos();
				alreadyExpired = session.isExpired(nowBoot);
				if (coord.isEpochRevokedLocal(session.permissionEpoch)) {
					revokedOrExpired = true;
				} else if (!coord.isLeaderAuthorityValid()) {
					rpc.SendResultCode(GcmNotLeader);
					return 0;
				} else if (session.leaseState != LeaseState.ACTIVE) {
					rpc.SendResultCode(inactiveSessionErrorCode(coord, session));
					return 0;
				} else if (getSessions().get(session.serverId) != session) {
					rpc.SendResultCode(NormalCloseUnbindFail);
					return 0;
				} else if (session.reclaimPending) {
					rpc.SendResultCode(GcmReclaiming);
					return 0;
				} else if (alreadyExpired) {
					revokedOrExpired = true;
					requireExpired = true;
				} else if (!session.tryUnBindSocketLocked(socket)) {
					logger.warn("ProcessNormalClose: {} RequestId={} result={}",
							rpc.getSender(), rpc.getSessionId(), NormalCloseUnbindFail);
					rpc.SendResultCode(NormalCloseUnbindFail);
					return 0;
				} else {
					session.leaseState = LeaseState.CLOSING;
					releaseKeys = new ArrayList<>(session.acquired.keySet());
					fireGeneration = session.generation;
				}
			} finally {
				session.unlock();
			}
			if (!revokedOrExpired && getSessions().get(session.serverId) == session)
				getSessions().remove(session.serverId, session);
		} finally {
			slotLock.unlock();
		}
		if (revokedOrExpired) {
			boolean frozen = freezeAndRevokeLease(session, false, alreadyExpired, requireExpired);
			rpc.SendResultCode(revokeResultErrorCode(coord, session, frozen));
			return 0;
		}

		var operationGlobal = getGlobal();
		for (var k : releaseKeys) {
			release(session, k, false, fireGeneration, operationGlobal);
		}
		session.lock();
		try {
			session.leaseState = LeaseState.RELEASED;
		} finally {
			session.unlock();
		}
		getLeaseCoordinator().markClosedCleanlyAsync(session.permissionEpoch);
		rpc.SendResultCode(0);
		logger.info("After NormalClose global.Count={}", getGlobal().size());
		return 0;
	}

	private long processKeepAliveRequest(KeepAlive rpc) {
		var socket = rpc.getSender();
		if (socket == null)
			return 0;
		var coord = getLeaseCoordinator();
		if (!coord.isLeaderAuthorityValid()) {
			rpc.SendResultCode(GcmNotLeader);
			return 0;
		}
		var userState = socket.getUserState();
		if (!(userState instanceof CacheHolder sender)) {
			rpc.SendResultCode(AcquireNotLogin);
			return 0;
		}
		boolean expired = false;
		sender.lock();
		try {
			long nowBoot = BootClock.bootTimeNanos();
			if (coord.isEpochRevokedLocal(sender.permissionEpoch)) {
				rpc.SendResultCode(SessionRevoked);
				return 0;
			}
			if (!coord.isLeaderAuthorityValid()) {
				rpc.SendResultCode(GcmNotLeader);
				return 0;
			}
			if (sender.leaseState != LeaseState.ACTIVE) {
				rpc.SendResultCode(inactiveSessionErrorCode(coord, sender));
				return 0;
			}
			if (sender.sessionId != socket.getSessionId()) {
				rpc.SendResultCode(BindConflict);
				return 0;
			}
			if (sender.reclaimPending) {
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
			boolean frozen = freezeAndRevokeLease(sender, false, true, true);
			rpc.SendResultCode(revokeResultErrorCode(coord, sender, frozen));
			return 0;
		}
		rpc.SendResult();
		return 0;
	}

	private long processAcquireRequest(Acquire rpc) {
		var acquireState = rpc.Argument.state;
		if (ENABLE_PERF)
			getPerf().onAcquireBegin(rpc, acquireState);
		rpc.Result.globalKey = rpc.Argument.globalKey;
		rpc.Result.state = acquireState;

		var socket = rpc.getSender();
		var userState = socket != null ? socket.getUserState() : null;
		if (!(userState instanceof CacheHolder sender)) {
			rpc.Result.state = StateInvalid;
			rpc.SendResultCode(AcquireNotLogin);
		} else if (!getLeaseCoordinator().isLeaderAuthorityValid()) {
			rpc.Result.state = StateInvalid;
			rpc.SendResultCode(GcmNotLeader);
		} else if (getLeaseCoordinator().isReclaiming() && acquireState != StateInvalid) {
			rpc.Result.state = StateInvalid;
			rpc.SendResultCode(GcmReclaiming);
		} else {
			try {
				long fireGeneration = -1;
				boolean expired = false;
				boolean reclaiming = false;
				boolean bindConflict = false;
				boolean notLeader = false;
				var coord = getLeaseCoordinator();
				sender.lock();
				try {
					long nowBoot = BootClock.bootTimeNanos();
					if (coord.isEpochRevokedLocal(sender.permissionEpoch)) {
						// fireGeneration remains -1 -> SessionRevoked
					} else if (!coord.isLeaderAuthorityValid()) {
						notLeader = true;
					} else if (sender.leaseState == LeaseState.ACTIVE) {
						if (sender.sessionId != socket.getSessionId()) {
							bindConflict = true;
						} else if (sender.isExpired(nowBoot)) {
							expired = true;
						} else if (sender.reclaimPending) {
							reclaiming = true;
						} else {
							// 不在 Acquire 入口提前续租：仅在授权成功后（或 StateInvalid 释放成功）刷新 activeBootNanos
							fireGeneration = sender.generation;
						}
					} else if (!coord.isLeaderAuthorityValid()) {
						notLeader = true;
					}
				} finally {
					sender.unlock();
				}

				if (expired) {
					boolean frozen = freezeAndRevokeLease(sender, false, true, true);
					rpc.Result.state = StateInvalid;
					rpc.SendResultCode(revokeResultErrorCode(coord, sender, frozen));
				} else if (notLeader) {
					rpc.Result.state = StateInvalid;
					rpc.SendResultCode(GcmNotLeader);
				} else if (bindConflict) {
					rpc.Result.state = StateInvalid;
					rpc.SendResultCode(BindConflict);
				} else if (reclaiming) {
					rpc.Result.state = StateInvalid;
					rpc.SendResultCode(GcmReclaiming);
				} else if (fireGeneration == -1) {
					rpc.Result.state = StateInvalid;
					rpc.SendResultCode(inactiveSessionErrorCode(coord, sender));
				} else {
					switch (acquireState) {
					case StateInvalid:
						int relState = release(sender, rpc.Argument.globalKey, true, fireGeneration, getGlobal());
						rpc.Result.state = relState;
						rpc.SendResultCode(sender.leaseState != LeaseState.ACTIVE
								? inactiveSessionErrorCode(coord, sender) : 0);
						break;
					case StateShare:
						acquireShare(rpc, sender);
						break;
					case StateModify:
						acquireModify(rpc, sender);
						break;
					default:
						rpc.Result.state = StateInvalid;
						rpc.SendResultCode(AcquireErrorState);
						break;
					}
				}
			} catch (Throwable ex) {
				logger.error("ProcessAcquireRequest", ex);
				rpc.Result.state = StateInvalid;
				rpc.SendResultCode(AcquireException);
			}
		}
		if (ENABLE_PERF)
			getPerf().onAcquireEnd(rpc, acquireState);
		return 0;
	}

	@SuppressWarnings("unused")
	private int release(CacheHolder sender, Binary _gKey, boolean noWait) throws InterruptedException {
		return release(sender, _gKey, noWait, sender.generation, getGlobal());
	}

	private int release(CacheHolder sender, Binary _gKey, boolean noWait, long fireGeneration,
						ConcurrentHashMap<Binary, CacheState> operationGlobal) throws InterruptedException {
		while (true) {
			CacheState cs = operationGlobal.computeIfAbsent(_gKey, CacheState::new);
			cs.lock();
			try {
				if (cs.acquireStatePending == StateRemoved)
					continue;

				var gKey = cs.globalKey;
				while (cs.acquireStatePending != StateInvalid && cs.acquireStatePending != StateRemoved) {
					switch (cs.acquireStatePending) {
					case StateShare:
					case StateModify:
						if (isDebugEnabled)
							logger.debug("Release 0 {} {} {}", sender, gKey, cs);
						if (noWait)
							return cs.getSenderCacheState(sender);
						break;
					case StateRemoving:
						break;
					}
					cs.await();
				}
				if (cs.acquireStatePending == StateRemoved)
					continue;

				int resState = StateInvalid;
				boolean didRemove = false;
				sender.lock();
				try {
					if (noWait && sender.leaseState != LeaseState.ACTIVE) {
						resState = StateInvalid;
					} else if (sender.leaseState == LeaseState.ACTIVE && sender.generation != fireGeneration) {
						resState = cs.getSenderCacheState(sender);
					} else {
						cs.acquireStatePending = StateRemoving;
						if (cs.modify == sender)
							cs.modify = null;
						cs.share.remove(sender);
						sender.acquired.remove(gKey);
						didRemove = true;
					}
				} finally {
					sender.unlock();
				}

				if (didRemove)
					cleanupIfEmptyLocked(operationGlobal, cs);
				return resState;
			} finally {
				cs.unlock();
			}
		}
	}

	private static boolean hasClosingHolder(CacheState cs) {
		if (cs.modify != null && cs.modify.leaseState == LeaseState.CLOSING)
			return true;
		for (var it = cs.share.iterator(); it.moveToNext(); ) {
			if (it.value().leaseState == LeaseState.CLOSING)
				return true;
		}
		return false;
	}

	/** 严格按 (permissionEpoch, identityHashCode) 升序加锁一组非重复会话，确保与 cs.lock 组合时无死锁。 */
	private static List<CacheHolder> lockHoldersOrdered(Collection<CacheHolder> holders) {
		var sorted = new ArrayList<CacheHolder>(holders.size());
		for (var h : holders) {
			if (h != null && !sorted.contains(h))
				sorted.add(h);
		}
		sorted.sort((a, b) -> {
			int cmp = Long.compare(a.permissionEpoch, b.permissionEpoch);
			return cmp != 0 ? cmp : Integer.compare(System.identityHashCode(a), System.identityHashCode(b));
		});
		for (var h : sorted)
			h.lock();
		return sorted;
	}

	private static void unlockHoldersReverse(List<CacheHolder> sorted) {
		for (int i = sorted.size() - 1; i >= 0; i--)
			sorted.get(i).unlock();
	}

	private static void cleanupIfEmptyLocked(ConcurrentHashMap<Binary, CacheState> operationGlobal, CacheState cs) {
		if (cs.modify == null && cs.share.isEmpty()) {
			cs.acquireStatePending = StateRemoved;
			operationGlobal.remove(cs.globalKey, cs);
		} else {
			cs.acquireStatePending = StateInvalid;
		}
		cs.signalAll();
	}

	private void acquireShare(Acquire rpc, CacheHolder sender) throws InterruptedException {
		var operationGlobal = getGlobal();
		while (true) {
			CacheState cs = operationGlobal.computeIfAbsent(rpc.Argument.globalKey, CacheState::new);
			var ownsPending = false;
			CacheHolder expiredHolder = null;
			CacheHolder expiredSender = null;
			cs.lock();
			try {
				if (cs.acquireStatePending == StateRemoved)
					continue;

				if (cs.modify != null && !cs.share.isEmpty())
					throw new IllegalStateException("CacheState state error");

				while (cs.acquireStatePending != StateInvalid && cs.acquireStatePending != StateRemoved
						|| (cs.modify != null && cs.modify.leaseState == LeaseState.CLOSING)) {
					if (!getLeaseCoordinator().isLeaderAuthorityValid()) {
						rpc.Result.state = StateInvalid;
						rpc.SendResultCode(GcmNotLeader);
						return;
					}
					if (sender.leaseState != LeaseState.ACTIVE) {
						rpc.Result.state = StateInvalid;
						rpc.SendResultCode(inactiveSessionErrorCode(getLeaseCoordinator(), sender));
						return;
					}
					if (cs.acquireStatePending != StateInvalid && cs.acquireStatePending != StateRemoved) {
						switch (cs.acquireStatePending) {
						case StateShare:
							if (cs.modify == null)
								throw new IllegalStateException("CacheState state error");
							if (cs.modify == sender) {
								rpc.Result.state = StateInvalid;
								rpc.SendResultCode(AcquireShareDeadLockFound);
								return;
							}
							break;
						case StateModify:
							if (cs.modify == sender || cs.share.contains(sender)) {
								rpc.Result.state = StateInvalid;
								rpc.SendResultCode(AcquireShareDeadLockFound);
								return;
							}
							break;
						case StateRemoving:
							break;
						}
					}
					cs.await();
					if (cs.modify != null && !cs.share.isEmpty())
						throw new IllegalStateException("CacheState state error");
				}
				if (cs.acquireStatePending == StateRemoved)
					continue;
				if (!getLeaseCoordinator().isLeaderAuthorityValid()) {
					cleanupIfEmptyLocked(operationGlobal, cs);
					rpc.Result.state = StateInvalid;
					rpc.SendResultCode(GcmNotLeader);
					return;
				}
				if (sender.leaseState != LeaseState.ACTIVE) {
					cleanupIfEmptyLocked(operationGlobal, cs);
					rpc.Result.state = StateInvalid;
					rpc.SendResultCode(inactiveSessionErrorCode(getLeaseCoordinator(), sender));
					return;
				}

				cs.acquireStatePending = StateShare;
				ownsPending = true;
				serialIdGenerator.getAndIncrement();

				var gKey = cs.globalKey;
				var reduceTid = new OutObject<>(Id128.Zero);
				if (cs.modify != null) {
					if (cs.modify == sender) {
						long resCode;
						var coord = getLeaseCoordinator();
						sender.lock();
						try {
							long nowBoot = BootClock.bootTimeNanos();
							if (!coord.isLeaderAuthorityValid()) {
								resCode = GcmNotLeader;
							} else if (sender.leaseState != LeaseState.ACTIVE
									|| coord.isEpochRevokedLocal(sender.permissionEpoch)) {
								resCode = inactiveSessionErrorCode(coord, sender);
							} else if (sender.reclaimPending) {
								resCode = GcmReclaiming;
							} else if (sender.isExpired(nowBoot)) {
								expiredSender = sender;
								resCode = SessionRevoked;
							} else {
								sender.everGranted = true;
								sender.acquired.put(gKey, StateModify);
								sender.refreshActiveLocked(nowBoot);
								resCode = AcquireShareAlreadyIsModify;
							}
						} finally {
							sender.unlock();
						}
						cleanupIfEmptyLocked(operationGlobal, cs);
						if (expiredSender != null)
							return; // 推迟至 finally 释放 cs 并完成 freezeAndRevokeLease 后按 revokeResultErrorCode 应答
						if (resCode != AcquireShareAlreadyIsModify) {
							rpc.Result.state = StateInvalid;
							rpc.SendResultCode(resCode);
							return;
						}
						rpc.Result.state = StateModify;
						rpc.SendResultCode(AcquireShareAlreadyIsModify);
						return;
					}

					var oldModify = cs.modify;
					if (oldModify.leaseState != LeaseState.ACTIVE) {
						cleanupIfEmptyLocked(operationGlobal, cs);
						rpc.Result.state = StateInvalid;
						rpc.SendResultCode(AcquireShareFailed);
						return;
					}

					var reduceResultState = new OutInt(StateReduceNetError);
					var reduceDone = new boolean[]{false};
					if (oldModify.reduce(gKey, rpc.getResultCode(), r -> {
						if (ENABLE_PERF)
							getPerf().onReduceEnd(r);
						if (r.isTimeout()) {
							reduceResultState.value = StateReduceRpcTimeout;
						} else if (!GlobalCacheManagerConst.isReduceResultCodeSuccess(r.getResultCode())) {
							reduceResultState.value = StateReduceNetError;
						} else {
							reduceResultState.value = r.Result.state;
							reduceTid.value = r.Result.reducedTid;
						}
						cs.lock();
						try {
							reduceDone[0] = true;
							cs.signalAll();
						} finally {
							cs.unlock();
						}
						return 0;
					})) {
						while (!reduceDone[0])
							cs.await();
					}

					if (cs.modify != oldModify) {
						cleanupIfEmptyLocked(operationGlobal, cs);
						rpc.Result.state = StateInvalid;
						rpc.SendResultCode(AcquireShareFailed);
						return;
					}

					// 严格按 permissionEpoch 升序锁定 oldModify 与 sender，杜绝并发回收复活或提前绕过冻结放权
					long resultCode;
					int resultState = StateInvalid;
					var locked = lockHoldersOrdered(List.of(oldModify, sender));
					var coord = getLeaseCoordinator();
					try {
						long nowBoot = BootClock.bootTimeNanos();
						if (!coord.isLeaderAuthorityValid()) {
							resultCode = GcmNotLeader;
						} else if (oldModify.leaseState != LeaseState.ACTIVE) {
							resultCode = AcquireShareFailed;
						} else if (oldModify.isExpired(nowBoot)) {
							expiredHolder = oldModify;
							resultCode = AcquireShareFailed;
						} else if (sender.leaseState != LeaseState.ACTIVE
								|| coord.isEpochRevokedLocal(sender.permissionEpoch)) {
							resultCode = inactiveSessionErrorCode(coord, sender);
						} else if (sender.reclaimPending) {
							resultCode = GcmReclaiming;
						} else if (sender.isExpired(nowBoot)) {
							expiredSender = sender;
							resultCode = SessionRevoked;
						} else {
							switch (reduceResultState.value) {
							case StateShare:
								oldModify.acquired.put(gKey, StateShare);
								cs.share.add(oldModify);
								cs.modify = null;
								sender.everGranted = true;
								sender.acquired.put(gKey, StateShare);
								sender.refreshActiveLocked(nowBoot);
								cs.share.add(sender);
								resultState = StateShare;
								resultCode = 0;
								break;
							case StateInvalid:
								oldModify.acquired.remove(gKey);
								cs.modify = null;
								sender.everGranted = true;
								sender.acquired.put(gKey, StateShare);
								sender.refreshActiveLocked(nowBoot);
								cs.share.add(sender);
								resultState = StateShare;
								resultCode = 0;
								break;
							case StateReduceErrorFreshAcquire:
								if (ENABLE_PERF)
									getPerf().onOthers("XXX Fresh " + StateShare);
								resultCode = StateReduceErrorFreshAcquire;
								break;
							default:
								if (ENABLE_PERF)
									getPerf().onOthers("XXX 8 " + StateShare + " " + reduceResultState.value);
								resultCode = AcquireShareFailed;
								break;
							}
						}
					} finally {
						unlockHoldersReverse(locked);
					}
					cleanupIfEmptyLocked(operationGlobal, cs);
					if (expiredSender != null)
						return; // 推迟至 finally 释放 cs 并完成 freezeAndRevokeLease 后按 revokeResultErrorCode 应答
					rpc.Result.state = resultState;
					if (resultCode == 0)
						rpc.Result.reducedTid = reduceTid.value;
					rpc.SendResultCode(resultCode);
					return;
				}

				long resCode;
				var coord = getLeaseCoordinator();
				sender.lock();
				try {
					long nowBoot = BootClock.bootTimeNanos();
					if (!coord.isLeaderAuthorityValid()) {
						resCode = GcmNotLeader;
					} else if (sender.leaseState != LeaseState.ACTIVE
							|| coord.isEpochRevokedLocal(sender.permissionEpoch)) {
						resCode = inactiveSessionErrorCode(coord, sender);
					} else if (sender.reclaimPending) {
						resCode = GcmReclaiming;
					} else if (sender.isExpired(nowBoot)) {
						expiredSender = sender;
						resCode = SessionRevoked;
					} else {
						sender.everGranted = true;
						sender.acquired.put(gKey, StateShare);
						sender.refreshActiveLocked(nowBoot);
						cs.share.add(sender);
						resCode = 0;
					}
				} finally {
					sender.unlock();
				}
				cleanupIfEmptyLocked(operationGlobal, cs);
				if (expiredSender != null)
					return; // 推迟至 finally 释放 cs 并完成 freezeAndRevokeLease 后按 revokeResultErrorCode 应答
				if (resCode != 0) {
					rpc.Result.state = StateInvalid;
					rpc.SendResultCode(resCode);
					return;
				}
				rpc.Result.reducedTid = reduceTid.value;
				rpc.SendResultCode(0);
				return;
			} finally {
				if (ownsPending && (cs.acquireStatePending == StateShare || cs.acquireStatePending == StateModify)) {
					cleanupIfEmptyLocked(operationGlobal, cs);
				}
				cs.unlock();
				if (expiredHolder != null)
					freezeAndRevokeLease(expiredHolder, false, true, true);
				if (expiredSender != null) {
					boolean frozen = freezeAndRevokeLease(expiredSender, false, true, true);
					rpc.Result.state = StateInvalid;
					rpc.SendResultCode(revokeResultErrorCode(getLeaseCoordinator(), expiredSender, frozen));
				}
			}
		}
	}

	private void acquireModify(Acquire rpc, CacheHolder sender) throws InterruptedException {
		var operationGlobal = getGlobal();
		while (true) {
			CacheState cs = operationGlobal.computeIfAbsent(rpc.Argument.globalKey, CacheState::new);
			var ownsPending = false;
			CacheHolder expiredHolder = null;
			CacheHolder expiredSender = null;
			cs.lock();
			try {
				if (cs.acquireStatePending == StateRemoved)
					continue;

				if (cs.modify != null && !cs.share.isEmpty())
					throw new IllegalStateException("CacheState state error");

				while (cs.acquireStatePending != StateInvalid && cs.acquireStatePending != StateRemoved
						|| hasClosingHolder(cs)) {
					if (!getLeaseCoordinator().isLeaderAuthorityValid()) {
						rpc.Result.state = StateInvalid;
						rpc.SendResultCode(GcmNotLeader);
						return;
					}
					if (sender.leaseState != LeaseState.ACTIVE) {
						rpc.Result.state = StateInvalid;
						rpc.SendResultCode(inactiveSessionErrorCode(getLeaseCoordinator(), sender));
						return;
					}
					if (cs.acquireStatePending != StateInvalid && cs.acquireStatePending != StateRemoved) {
						switch (cs.acquireStatePending) {
						case StateShare:
							if (cs.modify == null)
								throw new IllegalStateException("CacheState state error");
							if (cs.modify == sender) {
								rpc.Result.state = StateInvalid;
								rpc.SendResultCode(AcquireModifyDeadLockFound);
								return;
							}
							break;
						case StateModify:
							if (cs.modify == sender || cs.share.contains(sender)) {
								rpc.Result.state = StateInvalid;
								rpc.SendResultCode(AcquireModifyDeadLockFound);
								return;
							}
							break;
						case StateRemoving:
							break;
						}
					}
					cs.await();
					if (cs.modify != null && !cs.share.isEmpty())
						throw new IllegalStateException("CacheState state error");
				}
				if (cs.acquireStatePending == StateRemoved)
					continue;
				if (!getLeaseCoordinator().isLeaderAuthorityValid()) {
					cleanupIfEmptyLocked(operationGlobal, cs);
					rpc.Result.state = StateInvalid;
					rpc.SendResultCode(GcmNotLeader);
					return;
				}
				if (sender.leaseState != LeaseState.ACTIVE) {
					cleanupIfEmptyLocked(operationGlobal, cs);
					rpc.Result.state = StateInvalid;
					rpc.SendResultCode(inactiveSessionErrorCode(getLeaseCoordinator(), sender));
					return;
				}

				cs.acquireStatePending = StateModify;
				ownsPending = true;
				serialIdGenerator.getAndIncrement();

				var gKey = cs.globalKey;
				var reduceTid = new OutObject<>(Id128.Zero);
				if (cs.modify != null) {
					if (cs.modify == sender) {
						long resCode;
						var coord = getLeaseCoordinator();
						sender.lock();
						try {
							long nowBoot = BootClock.bootTimeNanos();
							if (!coord.isLeaderAuthorityValid()) {
								resCode = GcmNotLeader;
							} else if (sender.leaseState != LeaseState.ACTIVE
									|| coord.isEpochRevokedLocal(sender.permissionEpoch)) {
								resCode = inactiveSessionErrorCode(coord, sender);
							} else if (sender.reclaimPending) {
								resCode = GcmReclaiming;
							} else if (sender.isExpired(nowBoot)) {
								expiredSender = sender;
								resCode = SessionRevoked;
							} else {
								sender.everGranted = true;
								sender.acquired.put(gKey, StateModify);
								sender.refreshActiveLocked(nowBoot);
								resCode = AcquireModifyAlreadyIsModify;
							}
						} finally {
							sender.unlock();
						}
						cleanupIfEmptyLocked(operationGlobal, cs);
						if (expiredSender != null)
							return; // 推迟至 finally 释放 cs 并完成 freezeAndRevokeLease 后按 revokeResultErrorCode 应答
						if (resCode != AcquireModifyAlreadyIsModify) {
							rpc.Result.state = StateInvalid;
							rpc.SendResultCode(resCode);
							return;
						}
						rpc.SendResultCode(AcquireModifyAlreadyIsModify);
						return;
					}

					var oldModify = cs.modify;
					if (oldModify.leaseState != LeaseState.ACTIVE) {
						cleanupIfEmptyLocked(operationGlobal, cs);
						rpc.Result.state = StateInvalid;
						rpc.SendResultCode(AcquireModifyFailed);
						return;
					}

					var reduceResultState = new OutInt(StateReduceNetError);
					var reduceDone = new boolean[]{false};
					if (oldModify.reduce(gKey, rpc.getResultCode(), r -> {
						if (ENABLE_PERF)
							getPerf().onReduceEnd(r);
						if (r.isTimeout()) {
							reduceResultState.value = StateReduceRpcTimeout;
						} else if (!GlobalCacheManagerConst.isReduceResultCodeSuccess(r.getResultCode())) {
							reduceResultState.value = StateReduceNetError;
						} else {
							reduceResultState.value = r.Result.state;
							reduceTid.value = r.Result.reducedTid;
						}
						cs.lock();
						try {
							reduceDone[0] = true;
							cs.signalAll();
						} finally {
							cs.unlock();
						}
						return 0;
					})) {
						while (!reduceDone[0])
							cs.await();
					}

					if (cs.modify != oldModify) {
						cleanupIfEmptyLocked(operationGlobal, cs);
						rpc.Result.state = StateInvalid;
						rpc.SendResultCode(AcquireModifyFailed);
						return;
					}

					long resultCode;
					int resultState = StateInvalid;
					var locked = lockHoldersOrdered(List.of(oldModify, sender));
					var coord = getLeaseCoordinator();
					try {
						long nowBoot = BootClock.bootTimeNanos();
						if (!coord.isLeaderAuthorityValid()) {
							resultCode = GcmNotLeader;
						} else if (oldModify.leaseState != LeaseState.ACTIVE) {
							resultCode = AcquireModifyFailed;
						} else if (oldModify.isExpired(nowBoot)) {
							expiredHolder = oldModify;
							resultCode = AcquireModifyFailed;
						} else if (sender.leaseState != LeaseState.ACTIVE
								|| coord.isEpochRevokedLocal(sender.permissionEpoch)) {
							resultCode = inactiveSessionErrorCode(coord, sender);
						} else if (sender.reclaimPending) {
							resultCode = GcmReclaiming;
						} else if (sender.isExpired(nowBoot)) {
							expiredSender = sender;
							resultCode = SessionRevoked;
						} else {
							switch (reduceResultState.value) {
							case StateInvalid:
								oldModify.acquired.remove(gKey);
								cs.modify = sender;
								cs.share.remove(sender);
								sender.everGranted = true;
								sender.acquired.put(gKey, StateModify);
								sender.refreshActiveLocked(nowBoot);
								resultState = StateModify;
								resultCode = 0;
								break;
							case StateReduceErrorFreshAcquire:
								if (ENABLE_PERF)
									getPerf().onOthers("XXX Fresh " + StateModify);
								resultCode = StateReduceErrorFreshAcquire;
								break;
							default:
								if (ENABLE_PERF)
									getPerf().onOthers("XXX 9 " + StateModify + " " + reduceResultState.value);
								resultCode = AcquireModifyFailed;
								break;
							}
						}
					} finally {
						unlockHoldersReverse(locked);
					}
					cleanupIfEmptyLocked(operationGlobal, cs);
					if (expiredSender != null)
						return; // 推迟至 finally 释放 cs 并完成 freezeAndRevokeLease 后按 revokeResultErrorCode 应答
					rpc.Result.state = resultState;
					if (resultCode == 0)
						rpc.Result.reducedTid = reduceTid.value;
					rpc.SendResultCode(resultCode);
					return;
				}

				ArrayList<KVNotNull<CacheHolder, Reduce>> reducePending = new ArrayList<>();
				IdentityHashSet<CacheHolder> reduceSucceed = new IdentityHashSet<>();
				boolean senderIsShare = false;
				for (var it = cs.share.iterator(); it.moveToNext(); ) {
					var c = it.value();
					if (c == sender) {
						senderIsShare = true;
						reduceSucceed.add(sender);
						continue;
					}
					if (c.leaseState != LeaseState.ACTIVE)
						break;
					Reduce reduce = c.reduceWaitLater(gKey, rpc.getResultCode());
					if (reduce == null)
						break;
					reducePending.add(KVNotNull.create(c, reduce));
				}

				var errorFreshAcquire = new boolean[1];
				var waitReduceDone = new boolean[]{false};
				if (!cs.share.isEmpty() && (!senderIsShare || !reducePending.isEmpty())) {
					TaskSpec.ofAction(() -> {
						var freshAcquire = false;
						for (var reduce : reducePending) {
							try {
								var future = reduce.getValue().getFuture();
								if (future == null)
									throw new IllegalStateException("Reduce RPC future is null");
								future.await();
								if (reduce.getValue().isTimeout()
										|| !GlobalCacheManagerConst.isReduceResultCodeSuccess(reduce.getValue().getResultCode())) {
									reduce.getKey().setError();
									continue;
								}
								switch (reduce.getValue().Result.state) {
								case StateInvalid:
									reduceSucceed.add(reduce.getKey());
									break;
								case StateReduceErrorFreshAcquire:
									freshAcquire = true;
									break;
								default:
									reduce.getKey().setError();
									logger.error("Reduce result state={}", reduce.getValue().Result.state);
									break;
								}
							} catch (Throwable ex) {
								reduce.getKey().setError();
								if (Task.getRootCause(ex) instanceof RpcTimeoutException) {
									logger.warn("Reduce Timeout {} AcquireState={} CacheState={} arg={}",
											sender, StateModify, cs, reduce.getValue().Argument);
								} else {
									logger.error("Reduce {} AcquireState={} CacheState={} arg={}",
											sender, StateModify, cs, reduce.getValue().Argument, ex);
								}
							} finally {
								if (ENABLE_PERF) {
									var r = reduce.getValue();
									var future = r.getFuture();
									if (r.isTimeout() || future != null && future.isDone() && !future.isCompletedExceptionally())
										getPerf().onReduceEnd(r);
									else
										getPerf().onReduceCancel(r);
								}
							}
						}
						errorFreshAcquire[0] = freshAcquire;
						cs.lock();
						try {
							waitReduceDone[0] = true;
							cs.signalAll();
						} finally {
							cs.unlock();
						}
					}).name("GlobalCacheManager.AcquireModify.WaitReduce")
							.dispatchMode(DispatchMode.Critical).runNow();
					while (!waitReduceDone[0])
						cs.await();
				}

				var toLock = new ArrayList<CacheHolder>(reduceSucceed.size() + 1);
				toLock.add(sender);
				for (var it = reduceSucceed.iterator(); it.moveToNext(); )
					toLock.add(it.value());

				long resultCode;
				int resultState = StateInvalid;
				var locked = lockHoldersOrdered(toLock);
				var coord = getLeaseCoordinator();
				try {
					long nowBoot = BootClock.bootTimeNanos();
					// 仅移除仍处于 ACTIVE 的其他已降级者；已冻结持有者（含 sender 自身）绝不提前摘除！
					for (var it = reduceSucceed.iterator(); it.moveToNext(); ) {
						var succeed = it.value();
						if (succeed != sender && succeed.leaseState == LeaseState.ACTIVE) {
							succeed.acquired.remove(gKey);
							cs.share.remove(succeed);
						}
					}
					if (!coord.isLeaderAuthorityValid()) {
						resultCode = GcmNotLeader;
					} else if (sender.leaseState != LeaseState.ACTIVE
							|| coord.isEpochRevokedLocal(sender.permissionEpoch)) {
						resultCode = inactiveSessionErrorCode(coord, sender);
					} else if (sender.reclaimPending) {
						resultCode = GcmReclaiming;
					} else if (sender.isExpired(nowBoot)) {
						expiredSender = sender;
						resultCode = SessionRevoked;
					} else if (cs.share.isEmpty() || (senderIsShare && cs.share.size() == 1 && cs.share.contains(sender))) {
						if (senderIsShare)
							cs.share.remove(sender);
						sender.everGranted = true;
						sender.acquired.put(gKey, StateModify);
						sender.refreshActiveLocked(nowBoot);
						cs.modify = sender;
						resultState = StateModify;
						resultCode = 0;
					} else {
						if (ENABLE_PERF)
							getPerf().onOthers("XXX 10 " + StateModify + ' ' + errorFreshAcquire[0]);
						resultCode = errorFreshAcquire[0] ? StateReduceErrorFreshAcquire : AcquireModifyFailed;
					}
				} finally {
					unlockHoldersReverse(locked);
				}

				cleanupIfEmptyLocked(operationGlobal, cs);
				if (expiredSender != null)
					return; // 推迟至 finally 释放 cs 并完成 freezeAndRevokeLease 后按 revokeResultErrorCode 应答
				rpc.Result.state = resultState;
				if (resultCode == 0)
					rpc.Result.reducedTid = reduceTid.value;
				rpc.SendResultCode(resultCode);
				return;
			} finally {
				if (ownsPending && (cs.acquireStatePending == StateShare || cs.acquireStatePending == StateModify)) {
					cleanupIfEmptyLocked(operationGlobal, cs);
				}
				cs.unlock();
				if (expiredHolder != null)
					freezeAndRevokeLease(expiredHolder, false, true, true);
				if (expiredSender != null) {
					boolean frozen = freezeAndRevokeLease(expiredSender, false, true, true);
					rpc.Result.state = StateInvalid;
					rpc.SendResultCode(revokeResultErrorCode(getLeaseCoordinator(), expiredSender, frozen));
				}
			}
		}
	}

	private static final class CacheState extends ReentrantLock {
		final Binary globalKey;
		final IdentityHashSet<CacheHolder> share = new IdentityHashSet<>();
		@Nullable CacheHolder modify;
		int acquireStatePending = StateInvalid;
		private final Condition thisCond = newCondition();

		public CacheState(Binary gKey) {
			globalKey = gKey;
		}

		public void await() throws InterruptedException {
			thisCond.await();
		}

		public void signalAll() {
			thisCond.signalAll();
		}

		int getSenderCacheState(CacheHolder sender) {
			if (modify == sender)
				return StateModify;
			if (share.contains(sender))
				return StateShare;
			return StateInvalid;
		}

		@Override
		public String toString() {
			StringBuilder sb = new StringBuilder();
			ByteBuffer.BuildString(sb, share);
			return String.format("P%d M%s S%s", acquireStatePending, modify, sb);
		}
	}

	private static final class CacheHolder extends ReentrantLock {
		final int serverId;
		final long instanceId;
		final long permissionEpoch;
		final long gcmTerm;
		final ConcurrentHashMap<Binary, Integer> acquired = new ConcurrentHashMap<>();
		long sessionId;
		int globalCacheManagerHashIndex;
		private volatile long activeBootNanos = BootClock.bootTimeNanos();
		private volatile long lastErrorTime;
		private volatile boolean debugMode;
		private volatile LeaseState leaseState = LeaseState.ACTIVE;
		private volatile boolean everGranted;
		private volatile boolean reclaimPending;
		private volatile long generation;

		CacheHolder(int serverId, long instanceId, long permissionEpoch, long gcmTerm, int hashIndex) {
			this.serverId = serverId;
			this.instanceId = instanceId;
			this.permissionEpoch = permissionEpoch;
			this.gcmTerm = gcmTerm;
			this.globalCacheManagerHashIndex = hashIndex;
		}

		boolean isExpired(long nowBootNanos) {
			if (debugMode && GcmLeaseCoordinator.isUnsafeDebugLeaseDisabled())
				return false;
			var coord = instance.leaseCoordinator;
			long timeoutNanos = coord != null ? coord.getGcmReclaimTimeoutNanos()
					: java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(AchillesHeelConfig.DEFAULT_GCM_LEASE_RECLAIM_MS);
			return nowBootNanos - activeBootNanos > timeoutNanos;
		}

		boolean isAliveForGrantLocked(long nowBootNanos) {
			return leaseState == LeaseState.ACTIVE && !reclaimPending && !isExpired(nowBootNanos);
		}

		void refreshActiveLocked(long nowBootNanos) {
			activeBootNanos = nowBootNanos;
		}

		void setDebugMode(boolean debugMode) {
			this.debugMode = debugMode;
		}

		boolean bindInitialSocket(AsyncSocket newSocket) {
			lock();
			try {
				if (!instance.open || newSocket.isClosed() || newSocket.getUserState() != null || leaseState != LeaseState.ACTIVE)
					return false;
				sessionId = newSocket.getSessionId();
				newSocket.setUserState(this);
				if (newSocket.isClosed()) {
					newSocket.setUserState(null);
					sessionId = 0;
					return false;
				}
				activeBootNanos = BootClock.bootTimeNanos();
				//noinspection NonAtomicOperationOnVolatileField
				++generation;
				return true;
			} finally {
				unlock();
			}
		}

		boolean tryRebindSocketLocked(AsyncSocket newSocket, int hashIndex) {
			if (!instance.open || newSocket.isClosed() || newSocket.getUserState() != null || leaseState != LeaseState.ACTIVE)
				return false;
			if (this.globalCacheManagerHashIndex != hashIndex)
				return false;
			var oldSocket = instance.getServer().GetSocket(sessionId);
			if (oldSocket != null && oldSocket != newSocket) {
				logger.warn("TryRebindSocket: existing live socket SessionId={}", sessionId);
				return false;
			}
			sessionId = newSocket.getSessionId();
			newSocket.setUserState(this);
			if (newSocket.isClosed()) {
				newSocket.setUserState(null);
				sessionId = 0;
				return false;
			}
			//noinspection NonAtomicOperationOnVolatileField
			++generation;
			return true;
		}

		void kickLocked() {
			var peer = instance.getServer().GetSocket(sessionId);
			if (peer != null) {
				peer.setUserState(null);
				peer.close(kickException);
			}
			sessionId = 0;
			//noinspection NonAtomicOperationOnVolatileField
			++generation;
		}

		boolean tryUnBindSocket(AsyncSocket oldSocket) {
			lock();
			try {
				return tryUnBindSocketLocked(oldSocket);
			} finally {
				unlock();
			}
		}

		boolean tryUnBindSocketLocked(AsyncSocket oldSocket) {
			if (oldSocket.getUserState() != this)
				return false;
			var current = instance.getServer().GetSocket(sessionId);
			if (current != null && current != oldSocket)
				return false;
			sessionId = 0;
			oldSocket.setUserState(null);
			return true;
		}

		@Override
		public String toString() {
			return "Lease(server=" + serverId + ",epoch=" + permissionEpoch + ",sid=" + sessionId + ")";
		}

		boolean reduce(Binary gkey, long fresh, ProtocolHandle<Rpc<BGlobalKeyState, BGlobalKeyState>> response) {
			try {
				if (leaseState != LeaseState.ACTIVE)
					return false;
				long last = lastErrorTime;
				if (last != 0L && BootClock.bootTimeMillis() - last < instance.getAchillesHeelConfig().globalForbidPeriod)
					return false;
				AsyncSocket peer = instance.getServer().GetSocket(sessionId);
				if (peer != null) {
					var reduce = new Reduce(gkey, StateInvalid);
					reduce.setResultCode(fresh);
					if (ENABLE_PERF)
						instance.getPerf().onReduceBegin(reduce);
					if (reduce.Send(peer, response, instance.getAchillesHeelConfig().reduceTimeout))
						return true;
					if (ENABLE_PERF)
						instance.getPerf().onReduceCancel(reduce);
				}
				logger.warn("Send Reduce failed. SessionId={}, peer={}, gkey={}", sessionId, peer, gkey);
			} catch (Exception ex) {
				logger.error("Reduce Exception {}", gkey, ex);
			}
			setError();
			return false;
		}

		void setError() {
			long now = BootClock.bootTimeMillis();
			long last = lastErrorTime;
			if (last == 0L || now - last > instance.getAchillesHeelConfig().globalForbidPeriod)
				lastErrorTime = now;
		}

		@Nullable Reduce reduceWaitLater(Binary gkey, long fresh) {
			Reduce reduce = null;
			try {
				if (leaseState != LeaseState.ACTIVE)
					return null;
				long last = lastErrorTime;
				if (last != 0L && BootClock.bootTimeMillis() - last < instance.getAchillesHeelConfig().globalForbidPeriod)
					return null;
				AsyncSocket peer = instance.getServer().GetSocket(sessionId);
				if (peer != null) {
					reduce = new Reduce(gkey, StateInvalid);
					reduce.setResultCode(fresh);
					if (ENABLE_PERF)
						instance.getPerf().onReduceBegin(reduce);
					reduce.SendForWait(peer, instance.getAchillesHeelConfig().reduceTimeout);
					return reduce;
				}
				logger.warn("Send Reduce failed. SessionId={}, gkey={}", sessionId, gkey);
			} catch (Throwable ex) {
				if (ENABLE_PERF && reduce != null)
					instance.getPerf().onReduceCancel(reduce);
				logger.error("ReduceWaitLater Exception {}", gkey, ex);
			}
			setError();
			return null;
		}
	}

	private static final class ServerService extends Service {
		ServerService(Config config) {
			super("GlobalCacheManager", config);
		}

		@Override
		public void OnSocketAccept(AsyncSocket so) throws Exception {
			logger.info("OnSocketAccept {}", so);
			super.OnSocketAccept(so);
		}

		@Override
		public void OnSocketClose(AsyncSocket so, @Nullable Throwable e) throws Exception {
			logger.info("OnSocketClose {}", so);
			var session = (CacheHolder)so.getUserState();
			if (session != null)
				session.tryUnBindSocket(so);
			super.OnSocketClose(so, e);
		}

		@Override
		public <P extends Protocol<?>> void dispatchRpcResponse(P rpc, ProtocolHandle<P> responseHandle,
																ProtocolFactoryHandle<?> factoryHandle) {
			try {
				responseHandle.handle(rpc);
			} catch (Throwable e) {
				logger.error("dispatchRpcResponse exception:", e);
			}
		}
	}

	public static void main(String[] args) throws Exception {
		Thread.setDefaultUncaughtExceptionHandler((t, e) -> {
			//noinspection CallToPrintStackTrace
			e.printStackTrace();
			logger.error("uncaught exception in {}:", t, e);
		});

		String ip = null;
		int port = 5002;
		String raftName = null;
		String raftConf = "global.raft.xml";

		Task.tryInitThreadPool();

		for (int i = 0; i < args.length; ++i) {
			switch (args[i]) {
			case "-ip":
				ip = requireValue(args, ++i, "-ip");
				break;
			case "-port":
				port = requireInt(args, ++i, "-port");
				break;
			case "-raft":
				raftName = requireValue(args, ++i, "-raft");
				break;
			case "-raftConf":
				raftConf = requireValue(args, ++i, "-raftConf");
				break;
			case "-threads":
				i++;
				break;
			default:
				throw new IllegalArgumentException("unknown argument: " + args[i]);
			}
		}

		if (raftName == null || raftName.isEmpty()) {
			logger.info("Start {}:{}", ip != null ? ip : "any", port);
			InetAddress address = (ip != null && !ip.isBlank()) ? InetAddress.getByName(ip) : null;
			instance.start(address, port);
			synchronized (Thread.currentThread()) {
				Thread.currentThread().wait();
			}
		} else if (raftName.equals("RunAllNodes")) {
			logger.info("Start Raft=RunAllNodes");
			//noinspection unused
			try (var GlobalRaft1 = new GlobalCacheManagerWithRaft("127.0.0.1_5556", RaftConfig.load(raftConf));
				 var GlobalRaft2 = new GlobalCacheManagerWithRaft("127.0.0.1_5557", RaftConfig.load(raftConf));
				 var GlobalRaft3 = new GlobalCacheManagerWithRaft("127.0.0.1_5558", RaftConfig.load(raftConf))) {
				synchronized (Thread.currentThread()) {
					Thread.currentThread().wait();
				}
			}
		} else {
			logger.info("Start Raft={},{}", raftName, raftConf);
			//noinspection unused
			try (var GlobalRaft = new GlobalCacheManagerWithRaft(raftName, RaftConfig.load(raftConf))) {
				synchronized (Thread.currentThread()) {
					Thread.currentThread().wait();
				}
			}
		}
	}
}
