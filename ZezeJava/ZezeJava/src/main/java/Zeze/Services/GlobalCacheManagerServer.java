package Zeze.Services;

import java.net.InetAddress;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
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
import Zeze.Util.ThreadFactoryWithName;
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
	private final GcmSessionManager<CacheHolder> sessionManager = new GcmSessionManager<>(new SessionHost());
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
	private @Nullable Integer shardIndexOverride;
	private @Nullable Integer shardCountOverride;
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
		int shardIndex = 0;
		int shardCount = 1;
		String topologySpec = "";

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
			attr = self.getAttribute("ShardIndex");
			if (!attr.isEmpty())
				shardIndex = Integer.parseInt(attr);
			attr = self.getAttribute("ShardCount");
			if (!attr.isEmpty())
				shardCount = Integer.parseInt(attr);
			attr = self.getAttribute("TopologySpec");
			if (!attr.isEmpty())
				topologySpec = attr;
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
		if (shardCount < 0)
			throw new IllegalArgumentException("GCM shardCount (" + shardCount + ") must be >= 0");
		int effShardCount = shardCount == 0 ? 1 : shardCount;
		if (shardIndex < 0 || shardIndex >= effShardCount)
			throw new IllegalArgumentException(
					"GCM shardIndex (" + shardIndex + ") must be in [0, " + effShardCount + ")");
		this.deploymentId = deploymentId;
		this.shardIndexOverride = shardIndex;
		this.shardCountOverride = effShardCount;
		this.topologySpec = topologySpec;
	}

	/** 供 CLI 按字段独立覆盖（未指定的字段留 null/空串，启动时与 XML GCMConfig 合并后再做联合边界校验）。 */
	void setCliShardOverrides(@Nullable String deploymentId, @Nullable Integer shardIndex,
							  @Nullable Integer shardCount, @Nullable String topologySpec) {
		if (deploymentId != null)
			this.deploymentId = deploymentId;
		if (shardIndex != null)
			this.shardIndexOverride = shardIndex;
		if (shardCount != null)
			this.shardCountOverride = shardCount;
		if (topologySpec != null)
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
		shardIndexOverride = null;
		shardCountOverride = null;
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
			int effShardIndex = shardIndexOverride != null ? shardIndexOverride : gcmConfig.shardIndex;
			int effShardCount = shardCountOverride != null ? shardCountOverride : gcmConfig.shardCount;
			var effTopology = !topologySpec.isEmpty() ? topologySpec
					: (!gcmConfig.topologySpec.isEmpty() ? gcmConfig.topologySpec
					: config.getGlobalCacheManagerHostNameOrAddress());
			int effLeaseMs = leaseDurationMs > 0 ? leaseDurationMs : gcmConfig.leaseDurationMs;
			int effReclaimMs = gcmReclaimTimeoutMs > 0 ? gcmReclaimTimeoutMs : gcmConfig.gcmReclaimTimeoutMs;
			int effSlots = fenceSlotCount > 0 ? fenceSlotCount : gcmConfig.fenceSlotCount;
			var coord = GcmLeaseCoordinator.open(
					config, configuredControlPlane, configuredFenceDatabases,
					effDeployId, effShardIndex, effShardCount, effTopology,
					effLeaseMs, effReclaimMs, effSlots);
			coord.setOnReclaimRevoked(this::freezeOnlyByRevokedEpoch, this::releaseFrozenReclaimEpoch);
			coord.setOnDeposed(this::onCoordinatorDeposed);
			coord.setLiveActiveEpochsSupplier(sessionManager::snapshotLiveActiveEpochs);
			leaseCoordinator = coord;

			try {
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
				if (ENABLE_PERF)
					perf = new GlobalCacheManagerPerf("", serialIdGenerator);
				serverSocket = getServer().newServerSocket(ipaddress, port,
						new Acceptor(port, ipaddress != null ? ipaddress.getHostAddress() : null));

				// 守护周期严格使用已归一化协调器导出的推荐周期，防止 LeaseDurationMs=0 或低裕度配置饿死任期自检
				long daemonPeriodMs = coord.recommendedDaemonPeriodMs();
				if (daemonPeriodMs < 500L) {
					achillesHeelDaemonTimer.setPeriodMs(daemonPeriodMs);
					adjustedDaemonPeriod = true;
				}
				achillesHeelDaemonTimer.start();
			} catch (Throwable e) {
				try {
					if (open) {
						stop();
					} else {
						coord.close();
						leaseCoordinator = null;
					}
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

	private final class SessionHost implements GcmSessionManager.Host<CacheHolder> {
		@Override
		public boolean isOpen() {
			return open;
		}

		@Override
		public Service getServer() {
			return GlobalCacheManagerServer.this.getServer();
		}

		@Override
		public @Nullable LongConcurrentHashMap<CacheHolder> getSessionsOrNull() {
			return sessions;
		}

		@Override
		public LongConcurrentHashMap<CacheHolder> getSessions() {
			return GlobalCacheManagerServer.this.getSessions();
		}

		@Override
		public ConcurrentHashMap<Long, CacheHolder> getFrozenReclaimSessions() {
			return frozenReclaimSessions;
		}

		@Override
		public @Nullable GcmLeaseCoordinator getLeaseCoordinatorOrNull() {
			return leaseCoordinator;
		}

		@Override
		public GcmLeaseCoordinator getLeaseCoordinator() {
			return GlobalCacheManagerServer.this.getLeaseCoordinator();
		}

		@Override
		public @Nullable AchillesHeelConfig getAchillesHeelConfig() {
			return achillesHeelConfig;
		}

		@Override
		public GCMConfig getGcmConfig() {
			return gcmConfig;
		}

		@Override
		public ReentrantLock serverSlotLock(int serverId) {
			return GlobalCacheManagerServer.this.serverSlotLock(serverId);
		}

		@Override
		public CacheHolder newHolder(int serverId, long instanceId, long permissionEpoch, long gcmTerm, int hashIndex) {
			return new CacheHolder(serverId, instanceId, permissionEpoch, gcmTerm, hashIndex);
		}

		@Override
		public void finishLeaseRelease(CacheHolder holder, List<Binary> releaseKeys, long fireGeneration) {
			GlobalCacheManagerServer.this.finishLeaseRelease(holder, releaseKeys, fireGeneration, getGlobal());
		}

		@Override
		public void releaseNormalClose(CacheHolder holder, List<Binary> releaseKeys, long fireGeneration, NormalClose rpc)
				throws Exception {
			var operationGlobal = getGlobal();
			for (var k : releaseKeys)
				releaseUninterruptibly(holder, k, fireGeneration, operationGlobal);
			holder.lock();
			try {
				holder.leaseState = LeaseState.RELEASED;
			} finally {
				holder.unlock();
			}
			// NormalClose 已处于非 Selector 的 Critical 池：同步注销控制面后再回 0，杜绝紧随重启引发 35s 无谓 RECLAIM
			getLeaseCoordinator().markClosedCleanlySync(holder.permissionEpoch);
			rpc.SendResultCode(0);
			logger.info("After NormalClose global.Count={}", getGlobal().size());
		}
	}

	private boolean freezeOnlyByRevokedEpoch(int serverId, long revokedEpoch) {
		return sessionManager.freezeOnlyByRevokedEpoch(serverId, revokedEpoch);
	}

	private void releaseFrozenReclaimEpoch(long revokedEpoch) {
		sessionManager.releaseFrozenReclaimEpoch(revokedEpoch);
	}

	private void onCoordinatorDeposed() {
		sessionManager.onCoordinatorDeposed();
	}

	private void achillesHeelDaemon() {
		sessionManager.achillesHeelDaemon();
	}

	private boolean freezeAndRevokeLease(CacheHolder lease, boolean hasDeathProof, boolean alreadyExpired,
										 boolean requireExpired) {
		return sessionManager.freezeAndRevoke(lease, hasDeathProof, alreadyExpired, requireExpired);
	}

	private static long revokeResultErrorCode(GcmLeaseCoordinator coord, CacheHolder lease, boolean frozen) {
		return GcmSessionManager.revokeResultErrorCode(coord, lease, frozen);
	}

	private void finishLeaseRelease(CacheHolder lease, List<Binary> releaseKeys, long fireGeneration,
									ConcurrentHashMap<Binary, CacheState> operationGlobal) {
		for (var k : releaseKeys)
			releaseUninterruptibly(lease, k, fireGeneration, operationGlobal);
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
		// 排空在途 completeLoginAsync（限时 5s），确保已分配但因停服未绑定的 epoch 在关库前同步注销完毕
		sessionManager.awaitInFlightLogins(5_000L);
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
		return sessionManager.processCleanup(rpc);
	}

	private long processLogin(Login rpc) {
		return sessionManager.processLogin(rpc);
	}

	private long processReLogin(ReLogin rpc) {
		return sessionManager.processReLogin(rpc);
	}

	private long processReclaim(Reclaim rpc) {
		var sender = sessionManager.precheckReclaim(rpc, CacheHolder.class);
		if (sender == null)
			return 0;
		var coord = getLeaseCoordinator();
		var operationGlobal = getGlobal();
		boolean conflict = false;
		for (var k : rpc.Argument.modifyKeys) {
			while (true) {
				var cs = operationGlobal.computeIfAbsent(k, CacheState::new);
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
					break;
				} catch (InterruptedException ie) {
					Thread.currentThread().interrupt();
					rpc.SendResultCode(AcquireException);
					return 0;
				} finally {
					cs.unlock();
				}
			}
			if (conflict)
				break;
		}
		sessionManager.finishReclaim(sender, rpc, conflict);
		return 0;
	}

	private static long inactiveSessionErrorCode(GcmLeaseCoordinator coord, CacheHolder sender) {
		return GcmSessionManager.inactiveSessionErrorCode(coord, sender);
	}

	private long processNormalClose(NormalClose rpc) throws Exception {
		return sessionManager.processNormalClose(rpc, CacheHolder.class);
	}

	private long processKeepAliveRequest(KeepAlive rpc) {
		return sessionManager.processKeepAliveRequest(rpc, CacheHolder.class);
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
						releaseForAcquireInvalid(rpc, sender, fireGeneration, coord, getGlobal());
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

	/** 不可中断释放（专供 NormalClose/吊销收尾），严防循环中途被中断导致剩余键永久停留在 CLOSING/FROZEN 死锁。 */
	private void releaseUninterruptibly(CacheHolder sender, Binary _gKey, long fireGeneration,
										ConcurrentHashMap<Binary, CacheState> operationGlobal) {
		boolean interrupted = false;
		try {
			while (true) {
				try {
					release(sender, _gKey, false, fireGeneration, operationGlobal);
					return;
				} catch (InterruptedException ex) {
					interrupted = true;
				}
			}
		} finally {
			if (interrupted)
				Thread.currentThread().interrupt();
		}
	}

	/** 供 Acquire(StateInvalid) 使用：在 sender.lock 内原子判定结果码，避免释放完成后因并发 NormalClose 误返 SessionRevoked。 */
	private void releaseForAcquireInvalid(Acquire rpc, CacheHolder sender, long fireGeneration,
										  GcmLeaseCoordinator coord,
										  ConcurrentHashMap<Binary, CacheState> operationGlobal) throws InterruptedException {
		while (true) {
			CacheState cs = operationGlobal.computeIfAbsent(rpc.Argument.globalKey, CacheState::new);
			CacheHolder expiredSender = null;
			cs.lock();
			try {
				if (cs.acquireStatePending == StateRemoved)
					continue;
				var gKey = cs.globalKey;
				// 先校验主权威与发送方活跃态，防止失权主或已吊销会话在 StateShare/StateModify 期间走快捷路径漏放 0
				if (!coord.isLeaderAuthorityValid()) {
					if (cs.acquireStatePending == StateInvalid)
						cleanupIfEmptyLocked(operationGlobal, cs);
					rpc.Result.state = StateInvalid;
					rpc.SendResultCode(GcmNotLeader);
					return;
				}
				if (sender.leaseState != LeaseState.ACTIVE || coord.isEpochRevokedLocal(sender.permissionEpoch)) {
					if (cs.acquireStatePending == StateInvalid)
						cleanupIfEmptyLocked(operationGlobal, cs);
					rpc.Result.state = StateInvalid;
					rpc.SendResultCode(inactiveSessionErrorCode(coord, sender));
					return;
				}
				if (cs.acquireStatePending != StateInvalid && cs.acquireStatePending != StateRemoved) {
					switch (cs.acquireStatePending) {
					case StateShare:
					case StateModify:
						if (isDebugEnabled)
							logger.debug("Release 0 {} {} {}", sender, gKey, cs);
						rpc.Result.state = cs.getSenderCacheState(sender);
						rpc.SendResultCode(0);
						return;
					case StateRemoving:
						while (cs.acquireStatePending == StateRemoving)
							cs.await();
						continue;
					}
				}
				if (cs.acquireStatePending == StateRemoved)
					continue;

				int resState = StateInvalid;
				long resultCode = 0L;
				boolean didRemove = false;
				sender.lock();
				try {
					long nowBoot = BootClock.bootTimeNanos();
					if (!coord.isLeaderAuthorityValid()) {
						resState = StateInvalid;
						resultCode = GcmNotLeader;
					} else if (sender.leaseState != LeaseState.ACTIVE
							|| coord.isEpochRevokedLocal(sender.permissionEpoch)) {
						resState = StateInvalid;
						resultCode = inactiveSessionErrorCode(coord, sender);
					} else if (sender.isExpired(nowBoot)) {
						expiredSender = sender;
						resState = StateInvalid;
						resultCode = SessionRevoked;
					} else if (sender.generation != fireGeneration) {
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
				if (didRemove || cs.acquireStatePending == StateInvalid)
					cleanupIfEmptyLocked(operationGlobal, cs);
				if (expiredSender != null)
					return; // 推迟至 finally 释放 cs 并完成 freezeAndRevokeLease 后按 revokeResultErrorCode 应答
				rpc.Result.state = resState;
				rpc.SendResultCode(resultCode);
				return;
			} finally {
				cs.unlock();
				if (expiredSender != null) {
					boolean frozen = freezeAndRevokeLease(expiredSender, false, true, true);
					rpc.Result.state = StateInvalid;
					rpc.SendResultCode(revokeResultErrorCode(coord, expiredSender, frozen));
				}
			}
		}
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

				if (didRemove || cs.acquireStatePending == StateInvalid)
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
							oldModify.setError();
							reduceResultState.value = StateReduceRpcTimeout;
						} else if (!GlobalCacheManagerConst.isReduceResultCodeSuccess(r.getResultCode())) {
							oldModify.setError();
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
								oldModify.setError();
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
							oldModify.setError();
							reduceResultState.value = StateReduceRpcTimeout;
						} else if (!GlobalCacheManagerConst.isReduceResultCodeSuccess(r.getResultCode())) {
							oldModify.setError();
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
								oldModify.setError();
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

	private static final class CacheHolder extends ReentrantLock implements GcmSessionManager.SessionHandle {
		final int serverId;
		final long instanceId;
		final long permissionEpoch;
		final long gcmTerm;
		final ConcurrentHashMap<Binary, Integer> acquired = new ConcurrentHashMap<>();
		volatile long sessionId;
		int globalCacheManagerHashIndex;
		private volatile long activeBootNanos = BootClock.bootTimeNanos();
		private volatile long lastErrorTime;
		private volatile boolean debugMode;
		private volatile LeaseState leaseState = LeaseState.ACTIVE;
		private volatile boolean cleanClosing;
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

		@Override
		public int serverId() {
			return serverId;
		}

		@Override
		public long instanceId() {
			return instanceId;
		}

		@Override
		public long permissionEpoch() {
			return permissionEpoch;
		}

		@Override
		public long gcmTerm() {
			return gcmTerm;
		}

		@Override
		public int hashIndex() {
			return globalCacheManagerHashIndex;
		}

		@Override
		public long sessionId() {
			return sessionId;
		}

		@Override
		public long generation() {
			return generation;
		}

		@Override
		public boolean isActive() {
			return leaseState == LeaseState.ACTIVE;
		}

		@Override
		public boolean isCleanClosingOrClosed() {
			var s = leaseState;
			return cleanClosing && (s == LeaseState.CLOSING || s == LeaseState.RELEASED);
		}

		@Override
		public void markFrozenLocked() {
			leaseState = LeaseState.FROZEN;
		}

		@Override
		public void markClosingLocked() {
			cleanClosing = true;
			leaseState = LeaseState.CLOSING;
		}

		@Override
		public void markReleasedLocked() {
			leaseState = LeaseState.RELEASED;
		}

		@Override
		public boolean everGranted() {
			return everGranted;
		}

		@Override
		public void setEverGranted(boolean value) {
			everGranted = value;
		}

		@Override
		public boolean reclaimPending() {
			return reclaimPending;
		}

		@Override
		public void setReclaimPending(boolean value) {
			reclaimPending = value;
		}

		@Override
		public long activeBootNanos() {
			return activeBootNanos;
		}

		@Override
		public ArrayList<Binary> snapshotAcquiredKeysLocked() {
			return new ArrayList<>(acquired.keySet());
		}

		@Override
		public boolean isExpired(long nowBootNanos) {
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

		@Override
		public void refreshActiveLocked(long nowBootNanos) {
			if (nowBootNanos > activeBootNanos)
				activeBootNanos = nowBootNanos;
		}

		@Override
		public void setDebugMode(boolean debugMode) {
			this.debugMode = debugMode;
		}

		@Override
		public boolean bindInitialSocket(AsyncSocket newSocket) {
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

		@Override
		public boolean tryRebindSocketLocked(AsyncSocket newSocket, int hashIndex) {
			if (!instance.open || newSocket.isClosed() || newSocket.getUserState() != null || leaseState != LeaseState.ACTIVE)
				return false;
			if (this.globalCacheManagerHashIndex != hashIndex)
				return false;
			var oldSocket = instance.getServer().GetSocket(sessionId);
			if (oldSocket != null && oldSocket != newSocket) {
				// 范式 D ReLogin 已校验 permissionEpoch 与 instanceId 双重匹配，允许替换同主半开旧连接避免 BindConflict 死循环
				if (permissionEpoch <= 0 || instanceId == 0) {
					logger.warn("TryRebindSocket: existing live socket SessionId={}", sessionId);
					return false;
				}
				oldSocket.setUserState(null);
				oldSocket.close(null);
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
			lastErrorTime = 0L;
			return true;
		}

		@Override
		public void kickLocked() {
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

		@Override
		public boolean tryUnBindSocketLocked(AsyncSocket oldSocket) {
			if (oldSocket.getUserState() != this)
				return false;
			if (sessionId != oldSocket.getSessionId())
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
			Reduce reduce = null;
			try {
				if (leaseState != LeaseState.ACTIVE)
					return false;
				long last = lastErrorTime;
				if (last != 0L && BootClock.bootTimeMillis() - last < instance.getAchillesHeelConfig().globalForbidPeriod)
					return false;
				AsyncSocket peer = instance.getServer().GetSocket(sessionId);
				if (peer != null) {
					reduce = new Reduce(gkey, StateInvalid);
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
				if (ENABLE_PERF && reduce != null)
					instance.getPerf().onReduceCancel(reduce);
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
		int threadCount = 0;
		String raftName = null;
		String raftConf = "global.raft.xml";
		String cliDeployId = null;
		Integer cliShardIndex = null;
		Integer cliShardCount = null;
		String cliTopology = null;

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
			case "-deploymentId":
				cliDeployId = requireValue(args, ++i, "-deploymentId");
				break;
			case "-shardIndex":
				cliShardIndex = requireInt(args, ++i, "-shardIndex");
				break;
			case "-shardCount":
				cliShardCount = requireInt(args, ++i, "-shardCount");
				break;
			case "-topology":
				cliTopology = requireValue(args, ++i, "-topology");
				break;
			case "-threads":
				threadCount = requireInt(args, ++i, "-threads");
				break;
			default:
				throw new IllegalArgumentException("unknown argument: " + args[i]);
			}
		}

		if (threadCount > 0) {
			Task.initThreadPool(Task.newFixedThreadPool(threadCount, "ZezeTaskPool"),
					Executors.newScheduledThreadPool(1,
							new ThreadFactoryWithName("ZezeScheduledPool", Thread.NORM_PRIORITY + 2)));
		} else {
			Task.tryInitThreadPool();
		}

		if (raftName == null || raftName.isEmpty()) {
			logger.info("Start {}:{}", ip != null ? ip : "any", port);
			InetAddress address = (ip != null && !ip.isBlank()) ? InetAddress.getByName(ip) : null;
			instance.setCliShardOverrides(cliDeployId, cliShardIndex, cliShardCount, cliTopology);
			instance.start(address, port);
			synchronized (Thread.currentThread()) {
				Thread.currentThread().wait();
			}
		} else if (raftName.equals("RunAllNodes")) {
			logger.info("Start Raft=RunAllNodes");
			//noinspection unused
			try (var GlobalRaft1 = GlobalCacheManagerWithRaft.createWithOverrides(
						"127.0.0.1:5556", RaftConfig.load(raftConf), null, cliDeployId, cliShardIndex, cliShardCount);
				 var GlobalRaft2 = GlobalCacheManagerWithRaft.createWithOverrides(
						"127.0.0.1:5557", RaftConfig.load(raftConf), null, cliDeployId, cliShardIndex, cliShardCount);
				 var GlobalRaft3 = GlobalCacheManagerWithRaft.createWithOverrides(
						"127.0.0.1:5558", RaftConfig.load(raftConf), null, cliDeployId, cliShardIndex, cliShardCount)) {
				synchronized (Thread.currentThread()) {
					Thread.currentThread().wait();
				}
			}
		} else {
			logger.info("Start Raft={},{}", raftName, raftConf);
			//noinspection unused
			try (var GlobalRaft = GlobalCacheManagerWithRaft.createWithOverrides(
						raftName, RaftConfig.load(raftConf), null, cliDeployId, cliShardIndex, cliShardCount)) {
				synchronized (Thread.currentThread()) {
					Thread.currentThread().wait();
				}
			}
		}
	}
}
