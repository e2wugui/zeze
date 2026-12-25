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
	// 活跃会话表：仅索引每个 serverId 当前 ACTIVE 的不可复用 SessionLease；旧实例冻结后移入 frozenLeases
	private @Nullable LongConcurrentHashMap<CacheHolder> sessions;
	private final ConcurrentHashMap<Long, CacheHolder> frozenLeases = new ConcurrentHashMap<>();
	private final ConcurrentHashMap<Integer, ReentrantLock> serverSlotLocks = new ConcurrentHashMap<>();
	private final GCMConfig gcmConfig = new GCMConfig();
	private @Nullable AchillesHeelConfig achillesHeelConfig;
	private final DaemonTimer achillesHeelDaemonTimer =
			new DaemonTimer("GlobalCacheManager.AchillesHeelDaemon", 500, this::achillesHeelDaemon);
	private volatile boolean open;
	private boolean stopping;
	private @Nullable GlobalCacheManagerPerf perf;

	// 范式 D 控制面与参数（可在 start 前注入）
	private @Nullable LeaseControlPlane configuredControlPlane;
	private @Nullable Collection<Database> configuredFenceDatabases;
	private String deploymentId = "";
	private int shardIndex;
	private int shardCount = 1;
	private String topologySpec = "";
	private int leaseDurationMs = AchillesHeelConfig.DEFAULT_LEASE_DURATION_MS;
	private int gcmReclaimTimeoutMs = AchillesHeelConfig.DEFAULT_GCM_LEASE_RECLAIM_MS;
	private int fenceSlotCount = LeaseFence.DEFAULT_SLOT_COUNT;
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
		leaseDurationMs = AchillesHeelConfig.DEFAULT_LEASE_DURATION_MS;
		gcmReclaimTimeoutMs = AchillesHeelConfig.DEFAULT_GCM_LEASE_RECLAIM_MS;
		fenceSlotCount = LeaseFence.DEFAULT_SLOT_COUNT;
	}

	private GlobalCacheManagerServer() {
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
			frozenLeases.clear();
			global = new ConcurrentHashMap<>(this.gcmConfig.initialCapacity);

			var effDeployId = !deploymentId.isEmpty() ? deploymentId
					: (!gcmConfig.deploymentId.isEmpty() ? gcmConfig.deploymentId : config.getName());
			var effTopology = !topologySpec.isEmpty() ? topologySpec : config.getGlobalCacheManagerHostNameOrAddress();
			int effLeaseMs = leaseDurationMs > 0 ? leaseDurationMs : gcmConfig.leaseDurationMs;
			int effReclaimMs = gcmReclaimTimeoutMs > 0 ? gcmReclaimTimeoutMs : gcmConfig.gcmReclaimTimeoutMs;
			int effSlots = fenceSlotCount > 0 ? fenceSlotCount : gcmConfig.fenceSlotCount;
			leaseCoordinator = GcmLeaseCoordinator.open(
					config, configuredControlPlane, configuredFenceDatabases,
					effDeployId, shardIndex, shardCount, effTopology,
					effLeaseMs, effReclaimMs, effSlots);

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
		return serverSlotLocks.computeIfAbsent(serverId, __ -> new ReentrantLock());
	}

	private void achillesHeelDaemon() {
		BootClock.refreshBootOffset();
		var coord = leaseCoordinator;
		if (coord != null)
			coord.tickReclaimTimeout();

		long nowBoot = BootClock.bootTimeNanos();
		var activeSessions = sessions;
		if (activeSessions == null)
			return;
		activeSessions.forEach(session -> {
			boolean expired;
			session.lock();
			try {
				expired = session.leaseState == LeaseState.ACTIVE && session.isExpired(nowBoot);
			} finally {
				session.unlock();
			}
			if (expired)
				freezeAndRevokeLease(session, false, true);
		});
	}

	private void freezeAndRevokeLease(CacheHolder lease, boolean hasDeathProof, boolean alreadyExpired) {
		ArrayList<Binary> releaseKeys;
		long fireGeneration;
		boolean everGranted;
		long safeReleaseBootNanos;
		var slotLock = serverSlotLock(lease.serverId);
		slotLock.lock();
		try {
			lease.lock();
			try {
				if (lease.leaseState != LeaseState.ACTIVE)
					return;
				lease.leaseState = LeaseState.FROZEN;
				lease.kickLocked();
				releaseKeys = new ArrayList<>(lease.acquired.keySet());
				fireGeneration = lease.generation;
				everGranted = lease.everGranted;
				safeReleaseBootNanos = lease.activeBootNanos + getLeaseCoordinator().getGcmReclaimTimeoutNanos();
			} finally {
				lease.unlock();
			}
			if (getSessions().get(lease.serverId) == lease)
				getSessions().remove(lease.serverId, lease);
			frozenLeases.put(lease.permissionEpoch, lease);
		} finally {
			slotLock.unlock();
		}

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
		frozenLeases.remove(lease.permissionEpoch, lease);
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
		lock();
		try {
			if (serverSocket != null) {
				serverSocket.close();
				serverSocket = null;
			}
			getServer().stop();
			if (perf != null)
				getPerf().close();
			if (leaseCoordinator != null) {
				leaseCoordinator.close();
				leaseCoordinator = null;
			}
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
		freezeAndRevokeLease(session, true, true);
		rpc.SendResultCode(0);
		return 0;
	}

	private long processLogin(Login rpc) {
		logger.info("ProcessLogin: {} RequestId={} {}", rpc.getSender(), rpc.getSessionId(), rpc.Argument);
		var socket = rpc.getSender();
		if (socket == null)
			return 0;
		var coord = getLeaseCoordinator();
		if (rpc.Argument.exitedInstanceId != 0)
			coord.notifyExitedInstance(rpc.Argument.exitedInstanceId);
		if (coord.isReclaiming()) {
			rpc.SendResultCode(GcmReclaiming);
			return 0;
		}
		Task.runInDbIoPool(() -> completeLoginAsync(rpc, socket, coord));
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

			long newEpoch;
			try {
				newEpoch = coord.allocateEpochAndRegister(serverId, instanceId);
			} catch (IllegalStateException preempted) {
				logger.warn("ProcessLogin rejected (term preempted): {}", preempted.getMessage());
				rpc.SendResultCode(GcmNotLeader);
				return;
			}

			CacheHolder toFreeze = null;
			boolean deathProof = false;
			boolean alreadyExpired = false;
			long nowBoot = BootClock.bootTimeNanos();
			CacheHolder newLease;
			var slotLock = serverSlotLock(serverId);
			slotLock.lock();
			try {
				if (!open || socket.isClosed() || socket.getUserState() != null) {
					coord.markClosedCleanlyAsync(newEpoch);
					rpc.SendResultCode(LoginBindSocketFail);
					return;
				}
				var old = getSessions().get(serverId);
				if (old != null) {
					boolean oldSocketAlive;
					old.lock();
					try {
						oldSocketAlive = old.sessionId != 0 && getServer().GetSocket(old.sessionId) != null;
						alreadyExpired = old.isExpired(nowBoot);
						boolean sameEmptyRetry = instanceId != 0 && old.instanceId == instanceId && !old.everGranted;
						deathProof = sameEmptyRetry || (exitedInstanceId != 0 && exitedInstanceId == old.instanceId);
						if (oldSocketAlive && !alreadyExpired && !deathProof) {
							logger.warn("ProcessLogin rejected: serverId={} already has live socket sessionId={}",
									serverId, old.sessionId);
							coord.markClosedCleanlyAsync(newEpoch);
							rpc.SendResultCode(LoginBindSocketFail);
							return;
						}
					} finally {
						old.unlock();
					}
					toFreeze = old;
					getSessions().remove(serverId, old);
				}
				newLease = new CacheHolder(serverId, instanceId, newEpoch, coord.getGcmTerm(), hashIndex);
				newLease.setDebugMode(rpc.Argument.debugMode);
				if (!newLease.bindInitialSocket(socket)) {
					coord.markClosedCleanlyAsync(newEpoch);
					rpc.SendResultCode(LoginBindSocketFail);
					return;
				}
				getSessions().put(serverId, newLease);
			} finally {
				slotLock.unlock();
			}

			if (toFreeze != null)
				freezeAndRevokeLease(toFreeze, deathProof, alreadyExpired);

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
		var coord = getLeaseCoordinator();
		long nowBoot = BootClock.bootTimeNanos();

		var slotLock = serverSlotLock(serverId);
		CacheHolder expiredToFreeze = null;
		slotLock.lock();
		try {
			if (!open || socket.getUserState() != null) {
				rpc.SendResultCode(BindConflict);
				return 0;
			}
			var active = getSessions().get(serverId);
			if (active == null) {
				if (coord.isReclaiming()) {
					var pending = coord.matchPendingReclaim(serverId, instanceId, reqEpoch);
					if (pending == null) {
						rpc.SendResultCode(coord.isEpochRevoked(reqEpoch) ? SessionRevoked : EpochMismatch);
						return 0;
					}
					var reclaimed = new CacheHolder(serverId, pending.instanceId(),
							pending.permissionEpoch(), coord.getGcmTerm(), rpc.Argument.globalCacheManagerHashIndex);
					reclaimed.reclaimPending = true;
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
				if (reqEpoch > 0 && coord.isEpochRevoked(reqEpoch)) {
					rpc.SendResultCode(SessionRevoked);
					return 0;
				}
				rpc.SendResultCode(ReLoginBindSocketFail);
				return 0;
			}

			active.lock();
			try {
				if (active.leaseState != LeaseState.ACTIVE) {
					rpc.SendResultCode(SessionRevoked);
					return 0;
				}
				if (active.isExpired(nowBoot)) {
					expiredToFreeze = active;
				} else if (reqEpoch > 0 && reqEpoch != active.permissionEpoch) {
					rpc.SendResultCode(EpochMismatch);
					return 0;
				} else if (instanceId != 0 && active.instanceId != 0 && instanceId != active.instanceId) {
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
		} finally {
			slotLock.unlock();
		}

		if (expiredToFreeze != null) {
			freezeAndRevokeLease(expiredToFreeze, false, true);
			rpc.SendResultCode(SessionRevoked);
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
		long nowBoot = BootClock.bootTimeNanos();
		sender.lock();
		try {
			if (sender.leaseState != LeaseState.ACTIVE
					|| sender.sessionId != socket.getSessionId()
					|| sender.permissionEpoch != rpc.Argument.permissionEpoch
					|| sender.gcmTerm != rpc.Argument.gcmTerm) {
				rpc.SendResultCode(EpochMismatch);
				return 0;
			}
			if (sender.isExpired(nowBoot)) {
				rpc.SendResultCode(SessionRevoked);
				return 0;
			}
			sender.refreshActiveLocked(nowBoot);
		} finally {
			sender.unlock();
		}

		var operationGlobal = getGlobal();
		for (var k : rpc.Argument.modifyKeys) {
			while (true) {
				var cs = operationGlobal.computeIfAbsent(k, CacheState::new);
				cs.lock();
				try {
					if (cs.acquireStatePending == StateRemoved)
						continue;
					sender.lock();
					try {
						if (sender.leaseState != LeaseState.ACTIVE) {
							rpc.SendResultCode(SessionRevoked);
							return 0;
						}
						cs.modify = sender;
						cs.share.clear();
						sender.acquired.put(cs.globalKey, StateModify);
						sender.everGranted = true;
					} finally {
						sender.unlock();
					}
					break;
				} finally {
					cs.unlock();
				}
			}
		}

		sender.lock();
		try {
			if (sender.leaseState != LeaseState.ACTIVE) {
				rpc.SendResultCode(SessionRevoked);
				return 0;
			}
			sender.reclaimPending = false;
			sender.refreshActiveLocked(BootClock.bootTimeNanos());
		} finally {
			sender.unlock();
		}
		coord.completeReclaim(sender.permissionEpoch);
		rpc.SendResultCode(0);
		return 0;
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
		ArrayList<Binary> releaseKeys;
		long fireGeneration;
		var slotLock = serverSlotLock(session.serverId);
		slotLock.lock();
		try {
			session.lock();
			try {
				if (session.leaseState != LeaseState.ACTIVE || !session.tryUnBindSocketLocked(socket)) {
					logger.warn("ProcessNormalClose: {} RequestId={} result={}",
							rpc.getSender(), rpc.getSessionId(), NormalCloseUnbindFail);
					rpc.SendResultCode(NormalCloseUnbindFail);
					return 0;
				}
				session.leaseState = LeaseState.CLOSING;
				releaseKeys = new ArrayList<>(session.acquired.keySet());
				fireGeneration = session.generation;
			} finally {
				session.unlock();
			}
			if (getSessions().get(session.serverId) == session)
				getSessions().remove(session.serverId, session);
			frozenLeases.put(session.permissionEpoch, session);
		} finally {
			slotLock.unlock();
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
		frozenLeases.remove(session.permissionEpoch, session);
		getLeaseCoordinator().markClosedCleanlyAsync(session.permissionEpoch);
		rpc.SendResultCode(0);
		logger.info("After NormalClose global.Count={}", getGlobal().size());
		return 0;
	}

	private long processKeepAliveRequest(KeepAlive rpc) {
		var socket = rpc.getSender();
		if (socket == null)
			return 0;
		var userState = socket.getUserState();
		if (!(userState instanceof CacheHolder sender)) {
			rpc.SendResultCode(AcquireNotLogin);
			return 0;
		}
		long nowBoot = BootClock.bootTimeNanos();
		boolean expired = false;
		sender.lock();
		try {
			if (sender.leaseState != LeaseState.ACTIVE || sender.sessionId != socket.getSessionId()) {
				rpc.SendResultCode(SessionRevoked);
				return 0;
			}
			if (sender.isExpired(nowBoot)) {
				expired = true;
			} else {
				sender.refreshActiveLocked(nowBoot);
				rpc.SendResult();
				return 0;
			}
		} finally {
			sender.unlock();
		}
		if (expired) {
			freezeAndRevokeLease(sender, false, true);
			rpc.SendResultCode(SessionRevoked);
		}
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
		} else if (getLeaseCoordinator().isReclaiming()) {
			rpc.Result.state = StateInvalid;
			rpc.SendResultCode(GcmReclaiming);
		} else {
			try {
				long nowBoot = BootClock.bootTimeNanos();
				long fireGeneration = -1;
				boolean expired = false;
				boolean reclaiming = false;
				sender.lock();
				try {
					if (sender.leaseState == LeaseState.ACTIVE && sender.sessionId == socket.getSessionId()) {
						if (sender.isExpired(nowBoot)) {
							expired = true;
						} else if (sender.reclaimPending) {
							reclaiming = true;
						} else {
							sender.refreshActiveLocked(nowBoot);
							fireGeneration = sender.generation;
						}
					}
				} finally {
					sender.unlock();
				}

				if (expired) {
					freezeAndRevokeLease(sender, false, true);
					rpc.Result.state = StateInvalid;
					rpc.SendResultCode(SessionRevoked);
				} else if (reclaiming) {
					rpc.Result.state = StateInvalid;
					rpc.SendResultCode(GcmReclaiming);
				} else if (fireGeneration == -1) {
					rpc.Result.state = StateInvalid;
					rpc.SendResultCode(SessionRevoked);
				} else {
					switch (acquireState) {
					case StateInvalid:
						rpc.Result.state = release(sender, rpc.Argument.globalKey, true, fireGeneration, getGlobal());
						rpc.SendResultCode(0);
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
				if (sender.generation != fireGeneration)
					return cs.getSenderCacheState(sender);

				cs.acquireStatePending = StateRemoving;

				if (cs.modify == sender)
					cs.modify = null;
				cs.share.remove(sender);
				sender.acquired.remove(gKey);

				if (cs.modify == null && cs.share.isEmpty()) {
					cs.acquireStatePending = StateRemoved;
					operationGlobal.remove(gKey, cs);
				} else {
					cs.acquireStatePending = StateInvalid;
				}
				cs.signalAll();
				return StateInvalid;
			} finally {
				cs.unlock();
			}
		}
	}

	/** 严格按 permissionEpoch 升序加锁一组非重复会话，确保与 cs.lock 组合时无死锁。 */
	private static List<CacheHolder> lockHoldersOrdered(Collection<CacheHolder> holders) {
		var sorted = new ArrayList<CacheHolder>(holders.size());
		for (var h : holders) {
			if (h != null && !sorted.contains(h))
				sorted.add(h);
		}
		sorted.sort(Comparator.comparingLong(h -> h.permissionEpoch));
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
			cs.lock();
			try {
				if (cs.acquireStatePending == StateRemoved)
					continue;

				if (cs.modify != null && !cs.share.isEmpty())
					throw new IllegalStateException("CacheState state error");

				while (cs.acquireStatePending != StateInvalid && cs.acquireStatePending != StateRemoved) {
					if (sender.leaseState != LeaseState.ACTIVE) {
						rpc.Result.state = StateInvalid;
						rpc.SendResultCode(SessionRevoked);
						return;
					}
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
					cs.await();
					if (cs.modify != null && !cs.share.isEmpty())
						throw new IllegalStateException("CacheState state error");
				}
				if (cs.acquireStatePending == StateRemoved)
					continue;

				cs.acquireStatePending = StateShare;
				ownsPending = true;
				serialIdGenerator.getAndIncrement();

				var gKey = cs.globalKey;
				var reduceTid = new OutObject<>(Id128.Zero);
				if (cs.modify != null) {
					if (cs.modify == sender) {
						long nowBoot = BootClock.bootTimeNanos();
						boolean alive;
						sender.lock();
						try {
							alive = sender.isAliveForGrantLocked(nowBoot);
							if (alive) {
								sender.everGranted = true;
								sender.acquired.put(gKey, StateModify);
							}
						} finally {
							sender.unlock();
						}
						cs.acquireStatePending = StateInvalid;
						cs.signalAll();
						if (!alive) {
							rpc.Result.state = StateInvalid;
							rpc.SendResultCode(SessionRevoked);
							return;
						}
						rpc.Result.state = StateModify;
						rpc.SendResultCode(AcquireShareAlreadyIsModify);
						return;
					}

					var reduceResultState = new OutInt(StateReduceNetError);
					var reduceDone = new boolean[]{false};
					if (cs.modify.reduce(gKey, rpc.getResultCode(), r -> {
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

					var oldModify = cs.modify;
					switch (reduceResultState.value) {
					case StateShare:
					case StateInvalid:
						break;

					case StateReduceErrorFreshAcquire:
						cs.acquireStatePending = StateInvalid;
						cs.signalAll();
						if (ENABLE_PERF)
							getPerf().onOthers("XXX Fresh " + StateShare);
						rpc.Result.state = StateInvalid;
						rpc.SendResultCode(StateReduceErrorFreshAcquire);
						return;

					default:
						cs.acquireStatePending = StateInvalid;
						cs.signalAll();
						if (ENABLE_PERF)
							getPerf().onOthers("XXX 8 " + StateShare + " " + reduceResultState.value);
						rpc.Result.state = StateInvalid;
						rpc.SendResultCode(AcquireShareFailed);
						return;
					}

					// 严格按 permissionEpoch 升序锁定 oldModify 与 sender，杜绝并发复活与死锁
					long nowBoot = BootClock.bootTimeNanos();
					var locked = lockHoldersOrdered(List.of(oldModify, sender));
					boolean senderAlive;
					try {
						cs.modify = null;
						if (reduceResultState.value == StateShare && oldModify.leaseState == LeaseState.ACTIVE) {
							oldModify.acquired.put(gKey, StateShare);
							cs.share.add(oldModify);
						} else {
							oldModify.acquired.remove(gKey);
						}
						senderAlive = sender.isAliveForGrantLocked(nowBoot);
						if (senderAlive) {
							sender.everGranted = true;
							sender.acquired.put(gKey, StateShare);
							cs.share.add(sender);
						}
					} finally {
						unlockHoldersReverse(locked);
					}
					cleanupIfEmptyLocked(operationGlobal, cs);
					if (!senderAlive) {
						rpc.Result.state = StateInvalid;
						rpc.SendResultCode(SessionRevoked);
						return;
					}
					rpc.Result.reducedTid = reduceTid.value;
					rpc.SendResultCode(0);
					return;
				}

				long nowBoot = BootClock.bootTimeNanos();
				boolean senderAlive;
				sender.lock();
				try {
					senderAlive = sender.isAliveForGrantLocked(nowBoot);
					if (senderAlive) {
						sender.everGranted = true;
						sender.acquired.put(gKey, StateShare);
						cs.share.add(sender);
					}
				} finally {
					sender.unlock();
				}
				cleanupIfEmptyLocked(operationGlobal, cs);
				if (!senderAlive) {
					rpc.Result.state = StateInvalid;
					rpc.SendResultCode(SessionRevoked);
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
			}
		}
	}

	private void acquireModify(Acquire rpc, CacheHolder sender) throws InterruptedException {
		var operationGlobal = getGlobal();
		while (true) {
			CacheState cs = operationGlobal.computeIfAbsent(rpc.Argument.globalKey, CacheState::new);
			var ownsPending = false;
			cs.lock();
			try {
				if (cs.acquireStatePending == StateRemoved)
					continue;

				if (cs.modify != null && !cs.share.isEmpty())
					throw new IllegalStateException("CacheState state error");

				while (cs.acquireStatePending != StateInvalid && cs.acquireStatePending != StateRemoved) {
					if (sender.leaseState != LeaseState.ACTIVE) {
						rpc.Result.state = StateInvalid;
						rpc.SendResultCode(SessionRevoked);
						return;
					}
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
					cs.await();
					if (cs.modify != null && !cs.share.isEmpty())
						throw new IllegalStateException("CacheState state error");
				}
				if (cs.acquireStatePending == StateRemoved)
					continue;

				cs.acquireStatePending = StateModify;
				ownsPending = true;
				serialIdGenerator.getAndIncrement();

				var gKey = cs.globalKey;
				var reduceTid = new OutObject<>(Id128.Zero);
				if (cs.modify != null) {
					if (cs.modify == sender) {
						long nowBoot = BootClock.bootTimeNanos();
						boolean alive;
						sender.lock();
						try {
							alive = sender.isAliveForGrantLocked(nowBoot);
							if (alive) {
								sender.everGranted = true;
								sender.acquired.put(gKey, StateModify);
							}
						} finally {
							sender.unlock();
						}
						cs.acquireStatePending = StateInvalid;
						cs.signalAll();
						if (!alive) {
							rpc.Result.state = StateInvalid;
							rpc.SendResultCode(SessionRevoked);
							return;
						}
						rpc.SendResultCode(AcquireModifyAlreadyIsModify);
						return;
					}

					var reduceResultState = new OutInt(StateReduceNetError);
					var reduceDone = new boolean[]{false};
					if (cs.modify.reduce(gKey, rpc.getResultCode(), r -> {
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

					var oldModify = cs.modify;
					switch (reduceResultState.value) {
					case StateInvalid:
						break;

					case StateReduceErrorFreshAcquire:
						cs.acquireStatePending = StateInvalid;
						cs.signalAll();
						if (ENABLE_PERF)
							getPerf().onOthers("XXX Fresh " + StateModify);
						rpc.Result.state = StateInvalid;
						rpc.SendResultCode(StateReduceErrorFreshAcquire);
						return;

					default:
						cs.acquireStatePending = StateInvalid;
						cs.signalAll();
						if (ENABLE_PERF)
							getPerf().onOthers("XXX 9 " + StateModify + " " + reduceResultState.value);
						rpc.Result.state = StateInvalid;
						rpc.SendResultCode(AcquireModifyFailed);
						return;
					}

					long nowBoot = BootClock.bootTimeNanos();
					var locked = lockHoldersOrdered(List.of(oldModify, sender));
					boolean senderAlive;
					try {
						cs.modify = null;
						oldModify.acquired.remove(gKey);
						senderAlive = sender.isAliveForGrantLocked(nowBoot);
						if (senderAlive) {
							sender.everGranted = true;
							sender.acquired.put(gKey, StateModify);
							cs.modify = sender;
							cs.share.remove(sender);
						}
					} finally {
						unlockHoldersReverse(locked);
					}
					cleanupIfEmptyLocked(operationGlobal, cs);
					if (!senderAlive) {
						rpc.Result.state = StateInvalid;
						rpc.SendResultCode(SessionRevoked);
						return;
					}
					rpc.Result.reducedTid = reduceTid.value;
					rpc.SendResultCode(0);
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
					}).name("GlobalCacheManager.AcquireModify.WaitReduce").runNow();
					while (!waitReduceDone[0])
						cs.await();
				}

				var toLock = new ArrayList<CacheHolder>(reduceSucceed.size() + 1);
				toLock.add(sender);
				for (var it = reduceSucceed.iterator(); it.moveToNext(); )
					toLock.add(it.value());

				long nowBoot = BootClock.bootTimeNanos();
				boolean granted = false;
				boolean senderAlive = true;
				var locked = lockHoldersOrdered(toLock);
				try {
					for (var it = reduceSucceed.iterator(); it.moveToNext(); ) {
						var succeed = it.value();
						if (succeed != sender)
							succeed.acquired.remove(gKey);
						cs.share.remove(succeed);
					}
					if (cs.share.isEmpty()) {
						senderAlive = sender.isAliveForGrantLocked(nowBoot);
						if (senderAlive) {
							sender.everGranted = true;
							sender.acquired.put(gKey, StateModify);
							cs.modify = sender;
							granted = true;
						} else if (senderIsShare) {
							cs.share.add(sender);
						}
					} else if (senderIsShare) {
						cs.share.add(sender);
					}
				} finally {
					unlockHoldersReverse(locked);
				}

				cleanupIfEmptyLocked(operationGlobal, cs);
				if (granted) {
					rpc.Result.reducedTid = reduceTid.value;
					rpc.SendResultCode(0);
				} else if (!senderAlive) {
					rpc.Result.state = StateInvalid;
					rpc.SendResultCode(SessionRevoked);
				} else {
					if (ENABLE_PERF)
						getPerf().onOthers("XXX 10 " + StateModify + ' ' + errorFreshAcquire[0]);
					rpc.Result.state = StateInvalid;
					if (errorFreshAcquire[0])
						rpc.SendResultCode(StateReduceErrorFreshAcquire);
					else
						rpc.SendResultCode(AcquireModifyFailed);
				}
				return;
			} finally {
				if (ownsPending && (cs.acquireStatePending == StateShare || cs.acquireStatePending == StateModify)) {
					cleanupIfEmptyLocked(operationGlobal, cs);
				}
				cs.unlock();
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
				if (!instance.open || newSocket.getUserState() != null || leaseState != LeaseState.ACTIVE)
					return false;
				sessionId = newSocket.getSessionId();
				newSocket.setUserState(this);
				activeBootNanos = BootClock.bootTimeNanos();
				//noinspection NonAtomicOperationOnVolatileField
				++generation;
				return true;
			} finally {
				unlock();
			}
		}

		boolean tryRebindSocketLocked(AsyncSocket newSocket, int hashIndex) {
			if (!instance.open || newSocket.getUserState() != null || leaseState != LeaseState.ACTIVE)
				return false;
			var oldSocket = instance.getServer().GetSocket(sessionId);
			if (oldSocket != null && oldSocket != newSocket) {
				logger.warn("TryRebindSocket: existing live socket SessionId={}", sessionId);
				return false;
			}
			sessionId = newSocket.getSessionId();
			newSocket.setUserState(this);
			globalCacheManagerHashIndex = hashIndex;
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
				if (System.currentTimeMillis() - lastErrorTime < instance.getAchillesHeelConfig().globalForbidPeriod)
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
			long now = System.currentTimeMillis();
			if (now - lastErrorTime > instance.getAchillesHeelConfig().globalForbidPeriod)
				lastErrorTime = now;
		}

		@Nullable Reduce reduceWaitLater(Binary gkey, long fresh) {
			Reduce reduce = null;
			try {
				if (leaseState != LeaseState.ACTIVE)
					return null;
				if (System.currentTimeMillis() - lastErrorTime < instance.getAchillesHeelConfig().globalForbidPeriod)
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
