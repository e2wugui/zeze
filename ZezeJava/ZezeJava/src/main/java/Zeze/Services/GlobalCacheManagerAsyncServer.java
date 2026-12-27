package Zeze.Services;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.net.InetAddress;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicLongFieldUpdater;
import java.util.concurrent.locks.ReentrantLock;
import Zeze.Arch.RedirectFuture;
import Zeze.Config;
import Zeze.Net.Acceptor;
import Zeze.Net.AsyncSocket;
import Zeze.Net.Binary;
import Zeze.Net.Protocol;
import Zeze.Net.ProtocolHandle;
import Zeze.Net.Rpc;
import Zeze.Net.Selectors;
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
import Zeze.Util.AbstractAsyncLock;
import Zeze.Util.Action0;
import Zeze.Util.Action1;
import Zeze.Util.AsyncLock;
import Zeze.Util.BootClock;
import Zeze.Util.DaemonTimer;
import Zeze.Util.Id128;
import Zeze.Util.IdentityHashSet;
import Zeze.Util.InlineAsyncLock;
import Zeze.Util.KVNotNull;
import Zeze.Util.LongConcurrentHashMap;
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
import static Zeze.Util.Args.requireInt;
import static Zeze.Util.Args.requireValue;

/**
 * 异步版全局缓存管理器服务器（范式 D · gcm-direct）：
 * <ul>
 *     <li>热路径 Acquire/Reduce/KeepAlive 保持纯内存非阻塞、每 GlobalTableKey 一把 AsyncLock 串行化；</li>
 *     <li>按不可复用会话对象（SessionLease）隔离同 serverId 新旧实例，杜绝并发复活与身份混淆；</li>
 *     <li>故障吊销经 {@link GcmLeaseCoordinator} 卸载至 dbIoPool 直写各库 {@code _ZezeLeaseFence_ = REVOKED} 墓碑；</li>
 *     <li>切主/重启依托控制面权威活跃表执行 {@code Modify}-Only {@code RECLAIM} 无损重建锁表。</li>
 * </ul>
 */
public final class GlobalCacheManagerAsyncServer extends ReentrantLock implements GlobalCacheManagerConst {
	static {
		var level = Level.toLevel(System.getProperty("logLevel"), Level.INFO);
		((LoggerContext)LogManager.getContext(false)).getConfiguration().getRootLogger().setLevel(level);
	}

	private static final boolean ENABLE_PERF = true;
	private static final Logger logger = LogManager.getLogger(GlobalCacheManagerAsyncServer.class);
	private static final boolean isDebugEnabled = logger.isDebugEnabled();
	// -tryNextSync 启动参数置位，main里start前设置、之后只读；创建CacheState时选择锁实现。
	private static volatile boolean useSyncLock;

	// stop 仅停止对象而不置 null，避免在飞协议或晚到守护解引用 NPE；open 作为活/死闸门
	private volatile @Nullable ServerService server;
	private @Nullable AsyncSocket serverSocket;
	private @Nullable ConcurrentHashMap<Binary, CacheState> global;
	private final @Nullable Executor configuredLockExecutor;
	private volatile @Nullable Executor lockExecutor;
	private final AtomicLong serialIdGenerator = new AtomicLong();
	// 活跃会话表：仅索引每个 serverId 当前处于 ACTIVE 的不可复用 SessionLease。
	private @Nullable LongConcurrentHashMap<CacheHolder> sessions;
	// RECLAIM 超时被前置冻结、等待 DB 墓碑落盘后清理残留键的会话（按 permissionEpoch 索引）
	private final ConcurrentHashMap<Long, CacheHolder> frozenReclaimSessions = new ConcurrentHashMap<>();
	private static final int SLOT_LOCK_MASK = 255;
	private final ReentrantLock[] serverSlotLocks = new ReentrantLock[SLOT_LOCK_MASK + 1];
	{
		for (int i = 0; i < serverSlotLocks.length; i++)
			serverSlotLocks[i] = new ReentrantLock();
	}
	private final GlobalCacheManagerServer.GCMConfig gcmConfig = new GlobalCacheManagerServer.GCMConfig();
	private @Nullable AchillesHeelConfig achillesHeelConfig;
	private final DaemonTimer achillesHeelDaemonTimer =
			new DaemonTimer("GlobalCacheManagerAsync.AchillesHeelDaemon", 500, this::achillesHeelDaemon);
	private boolean adjustedDaemonPeriod;
	private volatile boolean open;
	private boolean stopping;
	private @Nullable GlobalCacheManagerPerf perf;

	// 范式 D 控制面与参数（可在 start 前注入；0 表示使用 GCMConfig/默认值）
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
		var s = server;
		assert s != null : "server has not been initialized";
		return s;
	}

	private ConcurrentHashMap<Binary, CacheState> getGlobal() {
		var g = global;
		assert g != null : "global has not been initialized";
		return g;
	}

	private LongConcurrentHashMap<CacheHolder> getSessions() {
		var s = sessions;
		assert s != null : "sessions have not been initialized";
		return s;
	}

	private AchillesHeelConfig getAchillesHeelConfig() {
		var config = achillesHeelConfig;
		assert config != null : "achillesHeelConfig has not been initialized";
		return config;
	}

	private GcmLeaseCoordinator getLeaseCoordinator() {
		var coord = leaseCoordinator;
		assert coord != null : "leaseCoordinator has not been initialized";
		return coord;
	}

	public @Nullable GcmLeaseCoordinator getLeaseCoordinatorOrNull() {
		return leaseCoordinator;
	}

	private GlobalCacheManagerPerf getPerf() {
		var p = perf;
		assert p != null : "perf has not been initialized";
		return p;
	}

	@Nullable GlobalCacheManagerPerf getPerfOrNull() {
		return perf;
	}

	@Nullable Executor getLockExecutor() {
		return lockExecutor;
	}

	public GlobalCacheManagerAsyncServer() {
		this(null);
	}

	public GlobalCacheManagerAsyncServer(@Nullable Executor lockExecutor) {
		this.configuredLockExecutor = lockExecutor;
	}

	public GlobalCacheManagerServer.GCMConfig getGcmConfig() {
		return gcmConfig;
	}

	/** 显式注入范式 D 控制面（例如外部 Raft/etcd 或共享控制面测试实例）。 */
	public void setLeaseControlPlane(@Nullable LeaseControlPlane controlPlane) {
		this.configuredControlPlane = controlPlane;
	}

	/** 显式注入 D-Direct 吊销所用的后端数据库集合（与 Application 共用同一部署后端）。 */
	public void setFenceDatabases(@Nullable Collection<Database> databases) {
		this.configuredFenceDatabases = databases;
	}

	/** 配置分片元数据（部署标识、分片号、分片总数及规范化拓扑串）。 */
	public void setShardMeta(String deploymentId, int shardIndex, int shardCount, String topologySpec) {
		this.deploymentId = deploymentId;
		this.shardIndex = shardIndex;
		this.shardCount = Math.max(1, shardCount);
		this.topologySpec = topologySpec;
	}

	/** 自定义范式 D 读租约与 GCM 回收超时（毫秒，测试可缩短加速验证）。 */
	public void setLeaseTimeouts(int leaseDurationMs, int gcmReclaimTimeoutMs) {
		this.leaseDurationMs = leaseDurationMs;
		this.gcmReclaimTimeoutMs = gcmReclaimTimeoutMs;
	}

	public void setFenceSlotCount(int fenceSlotCount) {
		this.fenceSlotCount = fenceSlotCount;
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
			config.parseCustomize(gcmConfig);
			achillesHeelConfig = new AchillesHeelConfig(gcmConfig.maxNetPing,
					gcmConfig.serverProcessTime, gcmConfig.serverReleaseTimeout);
			lockExecutor = useSyncLock ? null
					: (configuredLockExecutor != null ? configuredLockExecutor : Task.getCriticalThreadPool());

			sessions = new LongConcurrentHashMap<>(4096);
			global = new ConcurrentHashMap<>(gcmConfig.initialCapacity);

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
					Acquire::new, this::processAcquireRequest, TransactionLevel.None, DispatchMode.Direct));
			getServer().AddFactoryHandle(Reduce.TypeId_, new Service.ProtocolFactoryHandle<>(
					Reduce::new, null, TransactionLevel.None, DispatchMode.Direct));
			getServer().AddFactoryHandle(Login.TypeId_, new Service.ProtocolFactoryHandle<>(
					Login::new, this::processLogin, TransactionLevel.None, DispatchMode.Direct));
			getServer().AddFactoryHandle(ReLogin.TypeId_, new Service.ProtocolFactoryHandle<>(
					ReLogin::new, this::processReLogin, TransactionLevel.None, DispatchMode.Direct));
			getServer().AddFactoryHandle(Reclaim.TypeId_, new Service.ProtocolFactoryHandle<>(
					Reclaim::new, this::processReclaim, TransactionLevel.None, DispatchMode.Direct));
			getServer().AddFactoryHandle(NormalClose.TypeId_, new Service.ProtocolFactoryHandle<>(
					NormalClose::new, this::processNormalClose, TransactionLevel.None, DispatchMode.Direct));
			getServer().AddFactoryHandle(Cleanup.TypeId_, new Service.ProtocolFactoryHandle<>(
					Cleanup::new, this::processCleanup, TransactionLevel.None, DispatchMode.Direct));
			getServer().AddFactoryHandle(KeepAlive.TypeId_, new Service.ProtocolFactoryHandle<>(
					KeepAlive::new, this::processKeepAliveRequest, TransactionLevel.None, DispatchMode.Direct));

			open = true;
			try {
				if (ENABLE_PERF)
					perf = new GlobalCacheManagerPerf("", serialIdGenerator, () -> lockExecutor);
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
		return serverSlotLocks[serverId & SLOT_LOCK_MASK];
	}

	/** 仅在本地冻结并踢出指定 epoch 的活跃会话（不反向触发 markClosedCleanlyAsync 或重复吊销）。 */
	/**
	 * RECLAIM 超时/退出吊销前半段（写库前）：持 {@code serverSlotLock(serverId)} 冻结会话并踢出连接，
	 * 严禁在墓碑落盘前释放残留锁键；待写库成功后由 {@link #releaseFrozenReclaimEpoch(long)} 统一释放。
	 */
	private void freezeOnlyByRevokedEpoch(int serverId, long revokedEpoch) {
		var activeSessions = sessions;
		if (activeSessions == null)
			return;
		var slotLock = serverSlotLock(serverId);
		slotLock.lock();
		try {
			getLeaseCoordinator().markLocalRevoked(revokedEpoch);
			var session = activeSessions.get(serverId);
			if (session == null || session.permissionEpoch != revokedEpoch)
				return;
			session.lock();
			try {
				if (session.leaseState != LeaseState.ACTIVE)
					return;
				session.leaseState = LeaseState.FROZEN;
				session.kickLocked();
			} finally {
				session.unlock();
			}
			if (activeSessions.get(serverId) == session)
				activeSessions.remove(serverId, session);
			frozenReclaimSessions.put(revokedEpoch, session);
		} finally {
			slotLock.unlock();
		}
	}

	/** RECLAIM 吊销落盘成功后释放该会话可能已部分安装的残留锁键。 */
	private void releaseFrozenReclaimEpoch(long revokedEpoch) {
		var session = frozenReclaimSessions.remove(revokedEpoch);
		if (session == null)
			return;
		ArrayList<Binary> releaseKeys;
		long fireGeneration;
		session.lock();
		try {
			releaseKeys = new ArrayList<>(session.acquired.keySet());
			fireGeneration = session.generation;
		} finally {
			session.unlock();
		}
		finishLeaseRelease(session, releaseKeys, fireGeneration, getGlobal());
	}

	/** 本机 gcmTerm 已被新主抢占：立即踢出全部本地连接，禁止继续续租或授权。 */
	private void onCoordinatorDeposed() {
		var activeSessions = sessions;
		if (activeSessions == null)
			return;
		activeSessions.forEach(session -> {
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
		});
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
			if (expired) {
				freezeAndRevokeLease(session, false, true, true);
			}
		});
	}

	/**
	 * 冻结并经由控制面 D-Direct 吊销该不可复用会话；绝不在 IO 线程执行数据库写入。
	 *
	 * @param hasDeathProof   是否已有外部死亡证明（例如 Daemon 注入的 exitedInstanceId）
	 * @param alreadyExpired  是否已超过服务端 35s 回收阈值（超时回收本身已越过 30s 读租约，吊销落库即 0s 释放）
	 * @param requireExpired  是否为超时触发的吊销（若锁内复验已被健康 KeepAlive 续期则取消冻结）
	 */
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
			// 在释放 slotLock 前同步标记本地已吊销，阻断并发 ReLogin 复活同 epoch 第二个 CacheHolder
			if (everGranted || wasReclaimPending || !releaseKeys.isEmpty())
				coord.markLocalRevoked(lease.permissionEpoch);
			if (getSessions().get(lease.serverId) == lease)
				getSessions().remove(lease.serverId, lease);
		} finally {
			slotLock.unlock();
		}
		dispatchFrozenLeaseRevoke(lease, releaseKeys, fireGeneration, everGranted || wasReclaimPending,
				hasDeathProof, alreadyExpired, safeReleaseBootNanos);
		return true;
	}

	private static long revokeResultErrorCode(GcmLeaseCoordinator coord, CacheHolder lease, boolean frozen) {
		if (frozen || coord.isEpochRevokedLocal(lease.permissionEpoch))
			return SessionRevoked;
		return !coord.isLeaderAuthorityValid() ? GcmNotLeader : BindConflict;
	}

	private void dispatchFrozenLeaseRevoke(CacheHolder lease, ArrayList<Binary> releaseKeys, long fireGeneration,
										   boolean everGranted, boolean hasDeathProof, boolean alreadyExpired,
										   long safeReleaseBootNanos) {
		var coord = getLeaseCoordinator();
		var operationGlobal = getGlobal();
		if (!everGranted && releaseKeys.isEmpty()) {
			// 从未授予过任何权限的空会话（如 Login 丢包重试）：0 秒释放。
			coord.markClosedCleanlyAsync(lease.permissionEpoch);
			finishLeaseRelease(lease, releaseKeys, fireGeneration, operationGlobal);
			return;
		}
		boolean immediateReleaseAfterFence = hasDeathProof || alreadyExpired;
		coord.revokeAndScheduleRelease(lease.permissionEpoch, immediateReleaseAfterFence, safeReleaseBootNanos, () -> {
			finishLeaseRelease(lease, releaseKeys, fireGeneration, operationGlobal);
			logger.info("Lease revoked & released: serverId={}, epoch={}, keys={}",
					lease.serverId, lease.permissionEpoch, releaseKeys.size());
		});
	}

	private void finishLeaseRelease(CacheHolder lease, List<Binary> releaseKeys, long fireGeneration,
									ConcurrentHashMap<Binary, CacheState> operationGlobal) {
		var allReleaseFuture = new CountDownFuture();
		for (var k : releaseKeys)
			releaseAsync(lease, k, allReleaseFuture.createOne(), fireGeneration, operationGlobal);
		allReleaseFuture.then(__ -> {
			lease.lock();
			try {
				lease.leaseState = LeaseState.RELEASED;
			} finally {
				lease.unlock();
			}
		});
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
		//noinspection DataFlowIssue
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
		// 严禁在 NIO Selector 线程中做 DB 控制面发号写盘：异步卸载到 dbIoPool 执行。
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

			// 先做快速本地前置校验，避免明显会被拒的重复 Login 白白消耗控制面 epoch CAS 写。
			var preExisting = getSessions().get(serverId);
			if (preExisting != null) {
				preExisting.lock();
				try {
					boolean oldSocketAlive = preExisting.sessionId != 0
							&& getServer().GetSocket(preExisting.sessionId) != null;
					boolean preExpired = preExisting.isExpired(BootClock.bootTimeNanos());
					boolean preDeath = (instanceId != 0 && preExisting.instanceId == instanceId && !preExisting.everGranted)
							|| (exitedInstanceId != 0 && exitedInstanceId == preExisting.instanceId);
					if (preExisting.leaseState == LeaseState.ACTIVE && oldSocketAlive && !preExpired && !preDeath) {
						logger.warn("ProcessLogin fast-rejected: serverId={} already has live socket sessionId={}",
								serverId, preExisting.sessionId);
						rpc.SendResultCode(LoginBindSocketFail);
						return;
					}
				} finally {
					preExisting.unlock();
				}
			}

			// 分配全局单调 epoch 并在控制面登记活跃租约
			long newEpoch;
			try {
				newEpoch = coord.allocateEpochAndRegister(serverId, instanceId);
			} catch (IllegalStateException preempted) {
				logger.warn("ProcessLogin rejected (term preempted): {}", preempted.getMessage());
				rpc.SendResultCode(GcmNotLeader);
				return;
			}

			CacheHolder frozenOld = null;
			ArrayList<Binary> frozenReleaseKeys = null;
			long frozenFireGen = 0;
			boolean frozenEverGranted = false;
			long frozenSafeReleaseBoot = 0;
			boolean deathProof = false;
			boolean alreadyExpired = false;
			boolean boundNewLease = false;
			CacheHolder newLease;
			var slotLock = serverSlotLock(serverId);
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
						if (old.leaseState == LeaseState.ACTIVE && oldSocketAlive && !alreadyExpired && !deathProof) {
							logger.warn("ProcessLogin rejected: serverId={} already has live socket sessionId={}",
									serverId, old.sessionId);
							rpc.SendResultCode(LoginBindSocketFail);
							return;
						}
						// 在 slotLock + old.lock 内原子冻结 old，杜绝解锁后被并发 KeepAlive/Acquire 续期！
						if (old.leaseState == LeaseState.ACTIVE) {
							old.leaseState = LeaseState.FROZEN;
							old.kickLocked();
							frozenOld = old;
							frozenReleaseKeys = new ArrayList<>(old.acquired.keySet());
							frozenFireGen = old.generation;
							frozenEverGranted = old.everGranted || old.reclaimPending;
							frozenSafeReleaseBoot = old.activeBootNanos + coord.getGcmReclaimTimeoutNanos();
						}
					} finally {
						old.unlock();
					}
					if (frozenOld != null && (frozenEverGranted || (frozenReleaseKeys != null && !frozenReleaseKeys.isEmpty())))
						coord.markLocalRevoked(frozenOld.permissionEpoch);
					getSessions().remove(serverId, old);
				}
				newLease = new CacheHolder(this, serverId, instanceId, newEpoch, coord.getGcmTerm(), hashIndex);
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
				// 即使新连接 bindInitialSocket 失败提前返回，也必须派发已被冻结摘除的 frozenOld 吊销与放权，严防永久锁泄漏！
				if (frozenOld != null && frozenReleaseKeys != null) {
					dispatchFrozenLeaseRevoke(frozenOld, frozenReleaseKeys, frozenFireGen, frozenEverGranted,
							deathProof, alreadyExpired, frozenSafeReleaseBoot);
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
		var coord = getLeaseCoordinator();
		if (!coord.isLeaderAuthorityValid() || rpc.Argument.gcmTerm > coord.getGcmTerm()) {
			rpc.SendResultCode(GcmNotLeader);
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
				if (reqEpoch > 0 && coord.isEpochRevokedLocal(reqEpoch)) {
					rpc.SendResultCode(SessionRevoked);
					return 0;
				}
				// 检查是否为热备切主 RECLAIM 阶段的健康旧会话回归
				if (coord.isReclaiming()) {
					var pending = coord.matchPendingReclaim(serverId, instanceId, reqEpoch);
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
						var reclaimed = new CacheHolder(this, serverId, pending.instanceId(),
								pending.permissionEpoch(), coord.getGcmTerm(), rpc.Argument.globalCacheManagerHashIndex);
						reclaimed.reclaimPending = true;
						// 切主回归会话切主前已持有权限，严禁在超时吊销时走 !everGranted 的免吊销捷径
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
		boolean expiredOrRevoked = false;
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
			if (coord.isEpochRevokedLocal(sender.permissionEpoch) || sender.isExpired(nowBoot)) {
				expiredOrRevoked = true;
			} else if (!sender.reclaimPending) {
				// 重复/滞后的 Reclaim 包：幂等返回成功，绝不覆写 SERVING 阶段已变更的锁表！
				alreadyReclaimed = true;
			} else {
				sender.refreshActiveLocked(nowBoot);
			}
		} finally {
			sender.unlock();
		}
		if (expiredOrRevoked) {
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
		if (alreadyReclaimed) {
			rpc.SendResultCode(0);
			return 0;
		}

		var operationGlobal = getGlobal();
		var keys = rpc.Argument.modifyKeys;
		if (keys.isEmpty()) {
			finishReclaimForSession(sender, coord, rpc, false);
			return 0;
		}
		var conflictDetected = new java.util.concurrent.atomic.AtomicBoolean();
		var allInstalled = new CountDownFuture();
		for (var k : keys) {
			allInstalled.createOne();
			installReclaimKey(operationGlobal, sender, coord, k, conflictDetected, allInstalled);
		}
		allInstalled.then(__ -> finishReclaimForSession(sender, coord, rpc, conflictDetected.get()));
		return 0;
	}

	private void installReclaimKey(ConcurrentHashMap<Binary, CacheState> operationGlobal,
								   CacheHolder sender, GcmLeaseCoordinator coord,
								   Binary key, java.util.concurrent.atomic.AtomicBoolean conflictDetected,
								   CountDownFuture allInstalled) {
		var cs = operationGlobal.computeIfAbsent(key, this::newCacheState);
		cs.lock.enter(() -> {
			if (cs.acquireStatePending == StateRemoved) {
				cs.lock.leave();
				installReclaimKey(operationGlobal, sender, coord, key, conflictDetected, allInstalled);
				return;
			}
			if (cs.acquireStatePending != StateInvalid) {
				cs.lock.leaveAndWaitNotify();
				return;
			}
			try {
				sender.lock();
				try {
					if (sender.leaseState == LeaseState.ACTIVE && sender.reclaimPending
							&& !coord.isEpochRevokedLocal(sender.permissionEpoch)) {
						// 任意非自身 Modify（含 FROZEN/CLOSING 尚在吊销落盘中）或非空 Share 均视为硬冲突，绝不覆盖！
						if ((cs.modify != null && cs.modify != sender) || !cs.share.isEmpty()) {
							conflictDetected.set(true);
							logger.error("RECLAIM Modify conflict on key={}: existing modify={} shareSize={} vs incoming epoch={} serverId={}",
									key, cs.modify, cs.share.size(), sender.permissionEpoch, sender.serverId);
						} else {
							cs.modify = sender;
							sender.acquired.put(cs.globalKey, StateModify);
							sender.everGranted = true;
						}
					}
				} finally {
					sender.unlock();
				}
				if (cs.modify == null && cs.share.isEmpty()) {
					cs.acquireStatePending = StateRemoved;
					operationGlobal.remove(key, cs);
				}
			} finally {
				allInstalled.finishOne();
			}
		});
	}

	private static long inactiveSessionErrorCode(GcmLeaseCoordinator coord, CacheHolder sender) {
		if (!coord.isEpochRevokedLocal(sender.permissionEpoch) && !coord.isLeaderAuthorityValid())
			return GcmNotLeader;
		return SessionRevoked;
	}

	private void finishReclaimForSession(CacheHolder sender, GcmLeaseCoordinator coord, Reclaim rpc, boolean conflict) {
		boolean revoked = conflict;
		boolean notLeader = false;
		boolean alreadyExpired = false;
		sender.lock();
		try {
			long nowBoot = BootClock.bootTimeNanos();
			alreadyExpired = sender.isExpired(nowBoot);
			boolean revokedLocal = coord.isEpochRevokedLocal(sender.permissionEpoch);
			if (!revokedLocal && !coord.isLeaderAuthorityValid()) {
				notLeader = true;
			} else if (conflict || sender.leaseState != LeaseState.ACTIVE || alreadyExpired || revokedLocal) {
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
			return;
		}
		if (revoked) {
			if (coord.isReclaimRevoking(sender.permissionEpoch)) {
				rpc.SendResultCode(SessionRevoked);
				return;
			}
			boolean frozen = freezeAndRevokeLease(sender, false, alreadyExpired, false);
			rpc.SendResultCode(revokeResultErrorCode(coord, sender, frozen));
			return;
		}
		rpc.SendResultCode(0);
	}

	private long processNormalClose(NormalClose rpc) {
		logger.info("ProcessNormalClose: {} RequestId={}", rpc.getSender(), rpc.getSessionId());
		var socket = rpc.getSender();
		if (socket == null)
			return 0;
		var session = (CacheHolder)socket.getUserState();
		if (session == null) {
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
		var allReleaseFuture = new CountDownFuture();
		for (var k : releaseKeys) {
			releaseAsync(session, k, allReleaseFuture.createOne(), fireGeneration, operationGlobal);
		}
		allReleaseFuture.then(__ -> {
			session.lock();
			try {
				session.leaseState = LeaseState.RELEASED;
			} finally {
				session.unlock();
			}
			getLeaseCoordinator().markClosedCleanlyAsync(session.permissionEpoch);
			rpc.SendResultCode(0);
			logger.info("After NormalClose global.Count={}", getGlobal().size());
		});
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
			if (ENABLE_PERF)
				getPerf().onAcquireEnd(rpc, acquireState);
			return 0;
		}

		var coord = getLeaseCoordinator();
		if (!coord.isLeaderAuthorityValid()) {
			rpc.Result.state = StateInvalid;
			rpc.SendResultCode(GcmNotLeader);
			if (ENABLE_PERF)
				getPerf().onAcquireEnd(rpc, acquireState);
			return 0;
		}
		if (coord.isReclaiming() && acquireState != StateInvalid) {
			rpc.Result.state = StateInvalid;
			rpc.SendResultCode(GcmReclaiming);
			if (ENABLE_PERF)
				getPerf().onAcquireEnd(rpc, acquireState);
			return 0;
		}

		long fireGeneration;
		boolean expired = false;
		sender.lock();
		try {
			long nowBoot = BootClock.bootTimeNanos();
			if (coord.isEpochRevokedLocal(sender.permissionEpoch)) {
				rpc.Result.state = StateInvalid;
				rpc.SendResultCode(SessionRevoked);
				if (ENABLE_PERF)
					getPerf().onAcquireEnd(rpc, acquireState);
				return 0;
			}
			if (!coord.isLeaderAuthorityValid()) {
				rpc.Result.state = StateInvalid;
				rpc.SendResultCode(GcmNotLeader);
				if (ENABLE_PERF)
					getPerf().onAcquireEnd(rpc, acquireState);
				return 0;
			}
			if (sender.leaseState != LeaseState.ACTIVE) {
				rpc.Result.state = StateInvalid;
				rpc.SendResultCode(inactiveSessionErrorCode(coord, sender));
				if (ENABLE_PERF)
					getPerf().onAcquireEnd(rpc, acquireState);
				return 0;
			}
			if (sender.sessionId != socket.getSessionId()) {
				rpc.Result.state = StateInvalid;
				rpc.SendResultCode(BindConflict);
				if (ENABLE_PERF)
					getPerf().onAcquireEnd(rpc, acquireState);
				return 0;
			}
			if (sender.reclaimPending) {
				rpc.Result.state = StateInvalid;
				rpc.SendResultCode(GcmReclaiming);
				if (ENABLE_PERF)
					getPerf().onAcquireEnd(rpc, acquireState);
				return 0;
			}
			if (sender.isExpired(nowBoot)) {
				expired = true;
				fireGeneration = -1;
			} else {
				// 仅校验通过时捕获世代；活动时间推迟到锁内真正授权成功时刷新，防止失败/冻结路径误续约。
				fireGeneration = sender.generation;
			}
		} finally {
			sender.unlock();
		}

		if (expired) {
			boolean frozen = freezeAndRevokeLease(sender, false, true, true);
			rpc.Result.state = StateInvalid;
			rpc.SendResultCode(revokeResultErrorCode(coord, sender, frozen));
			if (ENABLE_PERF)
				getPerf().onAcquireEnd(rpc, acquireState);
			return 0;
		}

		try {
			switch (acquireState) {
			case StateInvalid:
				releaseAsync(rpc, sender, fireGeneration, getGlobal());
				return 0;
			case StateShare:
				acquireShareAsync(rpc, sender, getGlobal());
				return 0;
			case StateModify:
				acquireModifyAsync(rpc, sender, getGlobal());
				return 0;
			default:
				rpc.Result.state = StateInvalid;
				rpc.SendResultCode(AcquireErrorState);
				break;
			}
		} catch (Throwable ex) {
			logger.error("ProcessAcquireRequest", ex);
			rpc.Result.state = StateInvalid;
			rpc.SendResultCode(AcquireException);
		}
		if (ENABLE_PERF)
			getPerf().onAcquireEnd(rpc, acquireState);
		return 0;
	}

	/** 单向锁序：在持有 cs.lock 时按 (permissionEpoch, identityHashCode) 升序短锁多个不可复用会话，杜绝死锁。 */
	private static int compareLeases(CacheHolder a, CacheHolder b) {
		int cmp = Long.compare(a.permissionEpoch, b.permissionEpoch);
		if (cmp != 0)
			return cmp;
		return Integer.compare(System.identityHashCode(a), System.identityHashCode(b));
	}

	private static List<CacheHolder> lockLeasesSorted(Collection<CacheHolder> holders) {
		var list = new ArrayList<CacheHolder>(holders.size());
		for (var h : holders) {
			if (!list.contains(h))
				list.add(h);
		}
		list.sort(GlobalCacheManagerAsyncServer::compareLeases);
		for (var h : list)
			h.lock();
		return list;
	}

	private static List<CacheHolder> lockTwoLeasesSorted(CacheHolder a, CacheHolder b) {
		if (a == b) {
			a.lock();
			return List.of(a);
		}
		CacheHolder first = compareLeases(a, b) <= 0 ? a : b;
		CacheHolder second = first == a ? b : a;
		first.lock();
		second.lock();
		return List.of(first, second);
	}

	private static void unlockLeases(List<CacheHolder> locked) {
		for (int i = locked.size() - 1; i >= 0; i--)
			locked.get(i).unlock();
	}

	public static final class CountDownFuture extends RedirectFuture<@Nullable Object> {
		private static final VarHandle vhCounter;

		static {
			try {
				vhCounter = MethodHandles.lookup().findVarHandle(CountDownFuture.class, "counter", int.class);
			} catch (ReflectiveOperationException e) {
				throw new ExceptionInInitializerError(e);
			}
		}

		private volatile @SuppressWarnings("unused") int counter;

		public CountDownFuture createOne() {
			vhCounter.getAndAdd(this, 1);
			return this;
		}

		public void finishOne() {
			if ((int)vhCounter.getAndAdd(this, -1) == 0)
				setResult(null);
		}

		@Override
		public RedirectFuture<@Nullable Object> then(Action1<@Nullable Object> onResult) {
			finishOne();
			return super.then(onResult);
		}
	}

	// 兼容内部/测试调用签名
	@SuppressWarnings("unused")
	private void releaseAsync(CacheHolder sender, Binary _gKey, CountDownFuture future) {
		releaseAsync(sender, _gKey, future, sender.generation, getGlobal());
	}

	private void releaseAsync(CacheHolder sender, Binary _gKey, CountDownFuture future, long fireGeneration) {
		releaseAsync(sender, _gKey, future, fireGeneration, getGlobal());
	}

	private void releaseAsync(CacheHolder sender, Binary _gKey, CountDownFuture future,
			long fireGeneration, ConcurrentHashMap<Binary, CacheState> operationGlobal) {
		var cs = operationGlobal.computeIfAbsent(_gKey, this::newCacheState);
		var state = new Object() {
			int stage;
		};
		cs.lock.enter(() -> {
			var ownsRemoving = false;
			try {
				var gKey = cs.globalKey;
				if (state.stage == 1) {
					if (cs.modify != null && !cs.share.isEmpty())
						throw new IllegalStateException("CacheState state error");
				} else if (cs.acquireStatePending == StateRemoved && state.stage == 0) {
					cs.lock.leave();
					releaseAsync(sender, gKey, future, fireGeneration, operationGlobal);
					return;
				}

				if (cs.acquireStatePending != StateInvalid && cs.acquireStatePending != StateRemoved) {
					state.stage = 1;
					cs.lock.leaveAndWaitNotify();
					return;
				}
				if (cs.acquireStatePending == StateRemoved) {
					cs.lock.leave();
					releaseAsync(sender, gKey, future, fireGeneration, operationGlobal);
					return;
				}
				sender.lock();
				try {
					if (sender.leaseState == LeaseState.ACTIVE && sender.generation != fireGeneration) {
						future.finishOne();
						return;
					}
					cs.acquireStatePending = StateRemoving;
					ownsRemoving = true;

					if (cs.modify == sender)
						cs.modify = null;
					cs.share.remove(sender);
					sender.acquired.remove(gKey);
				} finally {
					sender.unlock();
				}

				if (cs.modify == null && cs.share.isEmpty()) {
					cs.acquireStatePending = StateRemoved;
					operationGlobal.remove(gKey, cs);
				} else {
					cs.acquireStatePending = StateInvalid;
				}
				cs.lock.notifyAllWait();
				future.finishOne();
			} catch (Throwable ex) {
				logger.error("ReleaseAsync", ex);
				future.finishOne();
			} finally {
				if (ownsRemoving && cs.acquireStatePending == StateRemoving) {
					cs.acquireStatePending = StateInvalid;
					cs.lock.notifyAllWait();
				}
			}
		});
	}

	private void releaseAsync(Acquire rpc, CacheHolder sender, long fireGeneration,
			ConcurrentHashMap<Binary, CacheState> operationGlobal) {
		//noinspection DataFlowIssue
		var cs = operationGlobal.computeIfAbsent(rpc.Argument.globalKey, this::newCacheState);
		var state = new Object() {
			int stage;
		};
		cs.lock.enter(() -> {
			var ownsRemoving = false;
			try {
				if (state.stage == 1) {
					if (cs.modify != null && !cs.share.isEmpty())
						throw new IllegalStateException("CacheState state error");
				} else if (cs.acquireStatePending == StateRemoved && state.stage == 0) {
					cs.lock.leave();
					releaseAsync(rpc, sender, fireGeneration, operationGlobal);
					return;
				}

				var gKey = cs.globalKey;
				if (cs.acquireStatePending != StateInvalid && cs.acquireStatePending != StateRemoved) {
					switch (cs.acquireStatePending) {
					case StateShare:
					case StateModify:
						rpc.Result.state = cs.getSenderCacheState(sender);
						rpc.SendResultCode(0);
						if (ENABLE_PERF)
							getPerf().onAcquireEnd(rpc, StateInvalid);
						return;
					case StateRemoving:
						break;
					}
					state.stage = 1;
					cs.lock.leaveAndWaitNotify();
					return;
				}
				if (cs.acquireStatePending == StateRemoved) {
					cs.lock.leave();
					releaseAsync(rpc, sender, fireGeneration, operationGlobal);
					return;
				}

				long rc = 0;
				int resState = StateInvalid;
				sender.lock();
				try {
					if (sender.leaseState != LeaseState.ACTIVE) {
						rc = inactiveSessionErrorCode(getLeaseCoordinator(), sender);
						resState = StateInvalid;
					} else if (sender.generation != fireGeneration) {
						resState = cs.getSenderCacheState(sender);
					} else {
						cs.acquireStatePending = StateRemoving;
						ownsRemoving = true;
						if (cs.modify == sender)
							cs.modify = null;
						cs.share.remove(sender);
						sender.acquired.remove(gKey);
					}
				} finally {
					sender.unlock();
				}

				if (ownsRemoving) {
					if (cs.modify == null && cs.share.isEmpty()) {
						cs.acquireStatePending = StateRemoved;
						operationGlobal.remove(gKey, cs);
					} else {
						cs.acquireStatePending = StateInvalid;
					}
					cs.lock.notifyAllWait();
				}
				rpc.Result.state = resState;
				rpc.SendResultCode(rc);
				if (ENABLE_PERF)
					getPerf().onAcquireEnd(rpc, StateInvalid);
			} catch (Throwable ex) {
				logger.error("ReleaseAsync", ex);
				rpc.Result.state = StateInvalid;
				rpc.SendResultCode(AcquireException);
				if (ENABLE_PERF)
					getPerf().onAcquireEnd(rpc, StateInvalid);
			} finally {
				if (ownsRemoving && cs.acquireStatePending == StateRemoving) {
					cs.acquireStatePending = StateInvalid;
					cs.lock.notifyAllWait();
				}
			}
		});
	}

	private void acquireShareAsync(Acquire rpc, CacheHolder sender,
			ConcurrentHashMap<Binary, CacheState> operationGlobal) {
		//noinspection DataFlowIssue
		var cs = operationGlobal.computeIfAbsent(rpc.Argument.globalKey, this::newCacheState);
		var state = new Object() {
			int stage;
			int reduceResultState;
			@Nullable Id128 reduceTid;
			@Nullable CacheHolder reducedHolder;
		};
		cs.lock.enter(() -> {
			var ownsPending = state.stage == 2;
			try {
				if (state.stage == 0 && cs.acquireStatePending == StateRemoved) {
					cs.lock.leave();
					acquireShareAsync(rpc, sender, operationGlobal);
					return;
				}
				if (state.stage <= 1 && cs.modify != null && !cs.share.isEmpty())
					throw new IllegalStateException("CacheState state error");

				if (state.stage <= 1) {
					if (cs.acquireStatePending != StateInvalid && cs.acquireStatePending != StateRemoved) {
						switch (cs.acquireStatePending) {
						case StateShare:
							if (cs.modify == null)
								throw new IllegalStateException("CacheState state error");
							if (cs.modify == sender) {
								rpc.Result.state = StateInvalid;
								rpc.SendResultCode(AcquireShareDeadLockFound);
								if (ENABLE_PERF)
									getPerf().onAcquireEnd(rpc, StateShare);
								return;
							}
							break;
						case StateModify:
							if (cs.modify == sender || cs.share.contains(sender)) {
								rpc.Result.state = StateInvalid;
								rpc.SendResultCode(AcquireShareDeadLockFound);
								if (ENABLE_PERF)
									getPerf().onAcquireEnd(rpc, StateShare);
								return;
							}
							break;
						case StateRemoving:
							break;
						}
						state.stage = 1;
						cs.lock.leaveAndWaitNotify();
						return;
					}
					if (cs.acquireStatePending == StateRemoved) {
						cs.lock.leave();
						acquireShareAsync(rpc, sender, operationGlobal);
						return;
					}

					// 若当前持有者处于 CLOSING（NormalClose 异步释放中），等待其 releaseAsync 通知而不是发 Reduce。
					if (cs.modify != null && cs.modify.leaseState == LeaseState.CLOSING) {
						state.stage = 1;
						cs.lock.leaveAndWaitNotify();
						return;
					}
					if (!getLeaseCoordinator().isLeaderAuthorityValid()) {
						if (cs.modify == null && cs.share.isEmpty()) {
							cs.acquireStatePending = StateRemoved;
							operationGlobal.remove(cs.globalKey, cs);
						}
						rpc.Result.state = StateInvalid;
						rpc.SendResultCode(GcmNotLeader);
						if (ENABLE_PERF)
							getPerf().onAcquireEnd(rpc, StateShare);
						return;
					}
					if (sender.leaseState != LeaseState.ACTIVE) {
						if (cs.modify == null && cs.share.isEmpty()) {
							cs.acquireStatePending = StateRemoved;
							operationGlobal.remove(cs.globalKey, cs);
						}
						rpc.Result.state = StateInvalid;
						rpc.SendResultCode(inactiveSessionErrorCode(getLeaseCoordinator(), sender));
						if (ENABLE_PERF)
							getPerf().onAcquireEnd(rpc, StateShare);
						return;
					}

					cs.acquireStatePending = StateShare;
					ownsPending = true;
					serialIdGenerator.getAndIncrement();
				}

				var gKey = cs.globalKey;
				if (cs.modify != null || state.stage == 2) {
					if (state.stage != 2) {
						var holder = cs.modify;
						if (holder == sender) {
							long nowBoot = BootClock.bootTimeNanos();
							boolean expired = false;
							long resCode;
							var coord = getLeaseCoordinator();
							sender.lock();
							try {
								if (!coord.isLeaderAuthorityValid()) {
									resCode = GcmNotLeader;
								} else if (sender.leaseState != LeaseState.ACTIVE || coord.isEpochRevokedLocal(sender.permissionEpoch)) {
									resCode = inactiveSessionErrorCode(coord, sender);
								} else if (sender.isExpired(nowBoot)) {
									expired = true;
									resCode = SessionRevoked;
								} else {
									sender.acquired.put(gKey, StateModify);
									sender.everGranted = true;
									sender.refreshActiveLocked(nowBoot);
									resCode = AcquireShareAlreadyIsModify;
								}
							} finally {
								sender.unlock();
							}
							if (cs.modify == null && cs.share.isEmpty()) {
								cs.acquireStatePending = StateRemoved;
								operationGlobal.remove(gKey, cs);
							} else {
								cs.acquireStatePending = StateInvalid;
							}
							cs.lock.notifyAllWait();
							if (expired) {
								boolean frozen = freezeAndRevokeLease(sender, false, true, true);
								resCode = revokeResultErrorCode(coord, sender, frozen);
							}
							if (resCode == AcquireShareAlreadyIsModify) {
								rpc.Result.state = StateModify;
								rpc.SendResultCode(AcquireShareAlreadyIsModify);
							} else {
								rpc.Result.state = StateInvalid;
								rpc.SendResultCode(resCode);
							}
							if (ENABLE_PERF)
								getPerf().onAcquireEnd(rpc, StateShare);
							return;
						}

						// 被降级者已冻结/非活跃时严禁发 Reduce 绕过吊销闸门
						if (holder.leaseState != LeaseState.ACTIVE) {
							if (cs.modify == null && cs.share.isEmpty()) {
								cs.acquireStatePending = StateRemoved;
								operationGlobal.remove(gKey, cs);
							} else {
								cs.acquireStatePending = StateInvalid;
							}
							cs.lock.notifyAllWait();
							rpc.Result.state = StateInvalid;
							rpc.SendResultCode(AcquireShareFailed);
							if (ENABLE_PERF)
								getPerf().onAcquireEnd(rpc, StateShare);
							return;
						}

						state.reducedHolder = holder;
						state.reduceResultState = StateReduceNetError;
						if (holder.reduceWaitLater(gKey, rpc.getResultCode(), r -> {
							if (ENABLE_PERF)
								getPerf().onReduceEnd(r);
							if (r.isTimeout()) {
								logger.warn("acquireShare: reduce timeout. so={}, time={}, arg={}",
										r.getSender(), r.getTimeout(), r.Argument);
								state.reduceResultState = StateReduceRpcTimeout;
							} else if (!GlobalCacheManagerConst.isReduceResultCodeSuccess(r.getResultCode())) {
								state.reduceResultState = StateReduceNetError;
							} else {
								state.reduceResultState = r.Result.state;
								state.reduceTid = r.Result.reducedTid;
							}
							cs.lock.enter(cs.lock::notifyAllWait);
							return 0;
						}) != null) {
							state.stage = 2;
							ownsPending = false;
							cs.lock.leaveAndWaitNotify();
							return;
						}
					}

					// stage == 2 完成后，单向锁序同时校验被降级者与申请者，杜绝并发回收复活旧权限！
					var holder = state.reducedHolder != null ? state.reducedHolder : cs.modify;
					if (holder == null || cs.modify != holder) {
						if (cs.modify == null && cs.share.isEmpty()) {
							cs.acquireStatePending = StateRemoved;
							operationGlobal.remove(gKey, cs);
						} else {
							cs.acquireStatePending = StateInvalid;
						}
						cs.lock.notifyAllWait();
						rpc.Result.state = StateInvalid;
						rpc.SendResultCode(AcquireShareFailed);
						if (ENABLE_PERF)
							getPerf().onAcquireEnd(rpc, StateShare);
						return;
					}

					long nowBoot = BootClock.bootTimeNanos();
					CacheHolder expiredHolder = null;
					CacheHolder expiredSender = null;
					long resultCode;
					int resultState = StateInvalid;
					var coord = getLeaseCoordinator();
					var locked = lockTwoLeasesSorted(holder, sender);
					try {
						if (!coord.isLeaderAuthorityValid()) {
							resultCode = GcmNotLeader;
						} else if (holder.leaseState != LeaseState.ACTIVE) {
							// 被降级方已在等待 Reduce 期间进入 FROZEN/CLOSING：严禁按迟到 Reduce 写回 cs.share 或放权！
							resultCode = AcquireShareFailed;
						} else if (holder.isExpired(nowBoot)) {
							expiredHolder = holder;
							resultCode = AcquireShareFailed;
						} else if (sender.leaseState != LeaseState.ACTIVE
								|| coord.isEpochRevokedLocal(sender.permissionEpoch)) {
							resultCode = inactiveSessionErrorCode(coord, sender);
						} else if (sender.isExpired(nowBoot)) {
							expiredSender = sender;
							resultCode = SessionRevoked;
						} else {
							switch (state.reduceResultState) {
							case StateShare:
								holder.acquired.put(gKey, StateShare);
								cs.share.add(holder);
								cs.modify = null;
								sender.acquired.put(gKey, StateShare);
								sender.everGranted = true;
								sender.refreshActiveLocked(nowBoot);
								cs.share.add(sender);
								resultState = StateShare;
								resultCode = 0;
								break;
							case StateInvalid:
								holder.acquired.remove(gKey);
								cs.modify = null;
								sender.acquired.put(gKey, StateShare);
								sender.everGranted = true;
								sender.refreshActiveLocked(nowBoot);
								cs.share.add(sender);
								resultState = StateShare;
								resultCode = 0;
								break;
							case StateReduceErrorFreshAcquire:
								resultCode = StateReduceErrorFreshAcquire;
								break;
							default:
								resultCode = AcquireShareFailed;
								break;
							}
						}
					} finally {
						unlockLeases(locked);
					}

					if (cs.modify == null && cs.share.isEmpty()) {
						cs.acquireStatePending = StateRemoved;
						operationGlobal.remove(gKey, cs);
					} else {
						cs.acquireStatePending = StateInvalid;
					}
					cs.lock.notifyAllWait();
					if (expiredHolder != null)
						freezeAndRevokeLease(expiredHolder, false, true, true);
					if (expiredSender != null) {
						boolean frozen = freezeAndRevokeLease(expiredSender, false, true, true);
						resultCode = revokeResultErrorCode(coord, expiredSender, frozen);
					}
					rpc.Result.state = resultState;
					if (resultCode == 0)
						rpc.Result.reducedTid = state.reduceTid;
					rpc.SendResultCode(resultCode);
					if (ENABLE_PERF)
						getPerf().onAcquireEnd(rpc, StateShare);
					return;
				}

				// cs.modify == null：直接授予 Share，但仍需在 sender 锁内复查 ACTIVE 且未超期
				long nowBoot = BootClock.bootTimeNanos();
				boolean expired = false;
				long resultCode;
				int resultState = StateInvalid;
				var coord = getLeaseCoordinator();
				sender.lock();
				try {
					if (!coord.isLeaderAuthorityValid()) {
						resultCode = GcmNotLeader;
					} else if (sender.leaseState != LeaseState.ACTIVE || coord.isEpochRevokedLocal(sender.permissionEpoch)) {
						resultCode = inactiveSessionErrorCode(coord, sender);
					} else if (sender.isExpired(nowBoot)) {
						expired = true;
						resultCode = SessionRevoked;
					} else {
						sender.acquired.put(gKey, StateShare);
						sender.everGranted = true;
						sender.refreshActiveLocked(nowBoot);
						cs.share.add(sender);
						resultState = StateShare;
						resultCode = 0;
					}
				} finally {
					sender.unlock();
				}
				if (cs.modify == null && cs.share.isEmpty()) {
					cs.acquireStatePending = StateRemoved;
					operationGlobal.remove(gKey, cs);
				} else {
					cs.acquireStatePending = StateInvalid;
				}
				cs.lock.notifyAllWait();
				if (expired) {
					boolean frozen = freezeAndRevokeLease(sender, false, true, true);
					resultCode = revokeResultErrorCode(coord, sender, frozen);
				}
				rpc.Result.state = resultState;
				if (resultCode == 0)
					rpc.Result.reducedTid = state.reduceTid;
				rpc.SendResultCode(resultCode);
				if (ENABLE_PERF)
					getPerf().onAcquireEnd(rpc, StateShare);
			} catch (Throwable ex) {
				logger.error("AcquireShareAsync", ex);
				rpc.Result.state = StateInvalid;
				rpc.SendResultCode(AcquireException);
				if (ENABLE_PERF)
					getPerf().onAcquireEnd(rpc, StateShare);
			} finally {
				if (ownsPending && (cs.acquireStatePending == StateShare || cs.acquireStatePending == StateModify)) {
					if (cs.modify == null && cs.share.isEmpty()) {
						cs.acquireStatePending = StateRemoved;
						operationGlobal.remove(cs.globalKey, cs);
					} else {
						cs.acquireStatePending = StateInvalid;
					}
					cs.lock.notifyAllWait();
				}
			}
		});
	}

	private void acquireModifyAsync(Acquire rpc, CacheHolder sender,
			ConcurrentHashMap<Binary, CacheState> operationGlobal) {
		//noinspection DataFlowIssue
		var cs = operationGlobal.computeIfAbsent(rpc.Argument.globalKey, this::newCacheState);
		var state = new Object() {
			int stage;
			int reduceResultState;
			@Nullable Id128 reduceTid;
			@Nullable CacheHolder reducedHolder;
		};
		cs.lock.enter(() -> {
			var ownsPending = state.stage == 2;
			try {
				if (state.stage == 0 && cs.acquireStatePending == StateRemoved) {
					cs.lock.leave();
					acquireModifyAsync(rpc, sender, operationGlobal);
					return;
				}
				if (state.stage <= 1 && cs.modify != null && !cs.share.isEmpty())
					throw new IllegalStateException("CacheState state error");

				if (state.stage <= 1) {
					if (cs.acquireStatePending != StateInvalid && cs.acquireStatePending != StateRemoved) {
						switch (cs.acquireStatePending) {
						case StateShare:
							if (cs.modify == null)
								throw new IllegalStateException("CacheState state error");
							if (cs.modify == sender) {
								rpc.Result.state = StateInvalid;
								rpc.SendResultCode(AcquireModifyDeadLockFound);
								if (ENABLE_PERF)
									getPerf().onAcquireEnd(rpc, StateModify);
								return;
							}
							break;
						case StateModify:
							if (cs.modify == sender || cs.share.contains(sender)) {
								rpc.Result.state = StateInvalid;
								rpc.SendResultCode(AcquireModifyDeadLockFound);
								if (ENABLE_PERF)
									getPerf().onAcquireEnd(rpc, StateModify);
								return;
							}
							break;
						case StateRemoving:
							break;
						}
						state.stage = 1;
						cs.lock.leaveAndWaitNotify();
						return;
					}
					if (cs.acquireStatePending == StateRemoved) {
						cs.lock.leave();
						acquireModifyAsync(rpc, sender, operationGlobal);
						return;
					}

					// 若存在处于 CLOSING（NormalClose 异步释放中）的持有者，等 releaseAsync 完成唤醒
					if (hasClosingHolder(cs)) {
						state.stage = 1;
						cs.lock.leaveAndWaitNotify();
						return;
					}
					if (!getLeaseCoordinator().isLeaderAuthorityValid()) {
						if (cs.modify == null && cs.share.isEmpty()) {
							cs.acquireStatePending = StateRemoved;
							operationGlobal.remove(cs.globalKey, cs);
						}
						rpc.Result.state = StateInvalid;
						rpc.SendResultCode(GcmNotLeader);
						if (ENABLE_PERF)
							getPerf().onAcquireEnd(rpc, StateModify);
						return;
					}
					if (sender.leaseState != LeaseState.ACTIVE) {
						if (cs.modify == null && cs.share.isEmpty()) {
							cs.acquireStatePending = StateRemoved;
							operationGlobal.remove(cs.globalKey, cs);
						}
						rpc.Result.state = StateInvalid;
						rpc.SendResultCode(inactiveSessionErrorCode(getLeaseCoordinator(), sender));
						if (ENABLE_PERF)
							getPerf().onAcquireEnd(rpc, StateModify);
						return;
					}

					cs.acquireStatePending = StateModify;
					ownsPending = true;
					serialIdGenerator.getAndIncrement();
				}

				var gKey = cs.globalKey;
				if (cs.modify != null || state.stage == 2) {
					if (state.stage != 2) {
						var holder = cs.modify;
						if (holder == sender) {
							long nowBoot = BootClock.bootTimeNanos();
							boolean expired = false;
							long resCode;
							var coord = getLeaseCoordinator();
							sender.lock();
							try {
								if (!coord.isLeaderAuthorityValid()) {
									resCode = GcmNotLeader;
								} else if (sender.leaseState != LeaseState.ACTIVE || coord.isEpochRevokedLocal(sender.permissionEpoch)) {
									resCode = inactiveSessionErrorCode(coord, sender);
								} else if (sender.isExpired(nowBoot)) {
									expired = true;
									resCode = SessionRevoked;
								} else {
									sender.acquired.put(gKey, StateModify);
									sender.everGranted = true;
									sender.refreshActiveLocked(nowBoot);
									resCode = AcquireModifyAlreadyIsModify;
								}
							} finally {
								sender.unlock();
							}
							if (cs.modify == null && cs.share.isEmpty()) {
								cs.acquireStatePending = StateRemoved;
								operationGlobal.remove(gKey, cs);
							} else {
								cs.acquireStatePending = StateInvalid;
							}
							cs.lock.notifyAllWait();
							if (expired) {
								boolean frozen = freezeAndRevokeLease(sender, false, true, true);
								resCode = revokeResultErrorCode(coord, sender, frozen);
							}
							if (resCode == AcquireModifyAlreadyIsModify) {
								rpc.SendResultCode(AcquireModifyAlreadyIsModify);
							} else {
								rpc.Result.state = StateInvalid;
								rpc.SendResultCode(resCode);
							}
							if (ENABLE_PERF)
								getPerf().onAcquireEnd(rpc, StateModify);
							return;
						}

						if (holder.leaseState != LeaseState.ACTIVE) {
							if (cs.modify == null && cs.share.isEmpty()) {
								cs.acquireStatePending = StateRemoved;
								operationGlobal.remove(gKey, cs);
							} else {
								cs.acquireStatePending = StateInvalid;
							}
							cs.lock.notifyAllWait();
							rpc.Result.state = StateInvalid;
							rpc.SendResultCode(AcquireModifyFailed);
							if (ENABLE_PERF)
								getPerf().onAcquireEnd(rpc, StateModify);
							return;
						}

						state.reducedHolder = holder;
						state.reduceResultState = StateReduceNetError;
						if (holder.reduceWaitLater(gKey, rpc.getResultCode(), r -> {
							if (ENABLE_PERF)
								getPerf().onReduceEnd(r);
							if (r.isTimeout()) {
								logger.warn("acquireModify: reduce timeout. so={}, time={}, arg={}",
										r.getSender(), r.getTimeout(), r.Argument);
								state.reduceResultState = StateReduceRpcTimeout;
							} else if (!GlobalCacheManagerConst.isReduceResultCodeSuccess(r.getResultCode())) {
								state.reduceResultState = StateReduceNetError;
							} else {
								state.reduceResultState = r.Result.state;
								state.reduceTid = r.Result.reducedTid;
							}
							cs.lock.enter(cs.lock::notifyAllWait);
							return 0;
						}) != null) {
							state.stage = 2;
							ownsPending = false;
							cs.lock.leaveAndWaitNotify();
							return;
						}
					}

					var holder = state.reducedHolder != null ? state.reducedHolder : cs.modify;
					if (holder == null || cs.modify != holder) {
						if (cs.modify == null && cs.share.isEmpty()) {
							cs.acquireStatePending = StateRemoved;
							operationGlobal.remove(gKey, cs);
						} else {
							cs.acquireStatePending = StateInvalid;
						}
						cs.lock.notifyAllWait();
						rpc.Result.state = StateInvalid;
						rpc.SendResultCode(AcquireModifyFailed);
						if (ENABLE_PERF)
							getPerf().onAcquireEnd(rpc, StateModify);
						return;
					}

					long nowBoot = BootClock.bootTimeNanos();
					CacheHolder expiredHolder = null;
					CacheHolder expiredSender = null;
					long resultCode;
					int resultState = StateInvalid;
					var coord = getLeaseCoordinator();
					var locked = lockTwoLeasesSorted(holder, sender);
					try {
						if (!coord.isLeaderAuthorityValid()) {
							resultCode = GcmNotLeader;
						} else if (holder.leaseState != LeaseState.ACTIVE) {
							resultCode = AcquireModifyFailed;
						} else if (holder.isExpired(nowBoot)) {
							expiredHolder = holder;
							resultCode = AcquireModifyFailed;
						} else if (sender.leaseState != LeaseState.ACTIVE
								|| coord.isEpochRevokedLocal(sender.permissionEpoch)) {
							resultCode = inactiveSessionErrorCode(coord, sender);
						} else if (sender.isExpired(nowBoot)) {
							expiredSender = sender;
							resultCode = SessionRevoked;
						} else {
							switch (state.reduceResultState) {
							case StateInvalid:
								holder.acquired.remove(gKey);
								cs.modify = sender;
								cs.share.remove(sender);
								sender.acquired.put(gKey, StateModify);
								sender.everGranted = true;
								sender.refreshActiveLocked(nowBoot);
								resultState = StateModify;
								resultCode = 0;
								break;
							case StateReduceErrorFreshAcquire:
								resultCode = StateReduceErrorFreshAcquire;
								break;
							default:
								resultCode = AcquireModifyFailed;
								break;
							}
						}
					} finally {
						unlockLeases(locked);
					}

					if (cs.modify == null && cs.share.isEmpty()) {
						cs.acquireStatePending = StateRemoved;
						operationGlobal.remove(gKey, cs);
					} else {
						cs.acquireStatePending = StateInvalid;
					}
					cs.lock.notifyAllWait();
					if (expiredHolder != null)
						freezeAndRevokeLease(expiredHolder, false, true, true);
					if (expiredSender != null) {
						boolean frozen = freezeAndRevokeLease(expiredSender, false, true, true);
						resultCode = revokeResultErrorCode(coord, expiredSender, frozen);
					}
					rpc.Result.state = resultState;
					if (resultCode == 0)
						rpc.Result.reducedTid = state.reduceTid;
					rpc.SendResultCode(resultCode);
					if (ENABLE_PERF)
						getPerf().onAcquireEnd(rpc, StateModify);
					return;
				}

				// cs.modify == null：多方 Share 降级路径
				var reducePending = new ArrayList<KVNotNull<CacheHolder, Reduce>>();
				var reduceSucceed = new IdentityHashSet<CacheHolder>();
				var allReduceFuture = new CountDownFuture();
				var senderIsShareTmp = false;
				for (var it = cs.share.iterator(); it.moveToNext(); ) {
					CacheHolder c = it.value();
					if (c == sender) {
						senderIsShareTmp = true;
						reduceSucceed.add(sender);
						continue;
					}
					if (c.leaseState != LeaseState.ACTIVE) {
						// 存在已被冻结的旧 Share 持有者：严禁绕过冻结直接放权
						break;
					}
					allReduceFuture.createOne();
					Reduce reduce = c.reduceWaitLater(gKey, rpc.getResultCode(), r -> {
						if (ENABLE_PERF)
							getPerf().onReduceEnd(r);
						allReduceFuture.finishOne();
						return 0;
					});
					if (reduce == null) {
						allReduceFuture.finishOne();
						break;
					}
					reducePending.add(KVNotNull.create(c, reduce));
				}
				boolean senderIsShare = senderIsShareTmp;
				var errorFreshAcquire = new OutObject<>(Boolean.FALSE);

				Action0 lastStage = () -> {
					var involved = new ArrayList<CacheHolder>(reduceSucceed.size() + 1);
					involved.add(sender);
					for (var it = reduceSucceed.iterator(); it.moveToNext(); )
						involved.add(it.value());

					long nowBoot = BootClock.bootTimeNanos();
					CacheHolder expiredSender = null;
					long resultCode;
					int resultState = StateInvalid;
					var coord = getLeaseCoordinator();
					var locked = lockLeasesSorted(involved);
					try {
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
							// 严禁移除已冻结 sender 在 cs.share 的占位，也不得复活已冻结/回收的申请者！
							resultCode = inactiveSessionErrorCode(coord, sender);
						} else if (sender.isExpired(nowBoot)) {
							expiredSender = sender;
							resultCode = SessionRevoked;
						} else if (cs.share.isEmpty() || (senderIsShare && cs.share.size() == 1 && cs.share.contains(sender))) {
							if (senderIsShare)
								cs.share.remove(sender);
							sender.acquired.put(gKey, StateModify);
							sender.everGranted = true;
							sender.refreshActiveLocked(nowBoot);
							cs.modify = sender;
							resultState = StateModify;
							resultCode = 0;
						} else {
							//noinspection DataFlowIssue
							resultCode = errorFreshAcquire.value ? StateReduceErrorFreshAcquire : AcquireModifyFailed;
						}
					} finally {
						unlockLeases(locked);
					}

					if (cs.modify == null && cs.share.isEmpty()) {
						cs.acquireStatePending = StateRemoved;
						operationGlobal.remove(gKey, cs);
					} else {
						cs.acquireStatePending = StateInvalid;
					}
					cs.lock.notifyAllWait();
					if (expiredSender != null) {
						boolean frozen = freezeAndRevokeLease(expiredSender, false, true, true);
						resultCode = revokeResultErrorCode(coord, expiredSender, frozen);
					}
					rpc.Result.state = resultState;
					if (resultCode == 0)
						rpc.Result.reducedTid = state.reduceTid;
					rpc.SendResultCode(resultCode);
					if (ENABLE_PERF)
						getPerf().onAcquireEnd(rpc, StateModify);
				};

				if (!cs.share.isEmpty() && (!senderIsShare || !reducePending.isEmpty())) {
					ownsPending = false;
					allReduceFuture.then(__ -> {
						var freshAcquire = false;
						for (var e : reducePending) {
							var cacheHolder = e.getKey();
							var reduce = e.getValue();
							if (reduce.isTimeout()) {
								cacheHolder.setError();
								logger.warn("reduce timeout {} AcquireState={} CacheState={} arg={}",
										rpc.getSender(), StateModify, cs, reduce.Argument);
							} else if (!GlobalCacheManagerConst.isReduceResultCodeSuccess(reduce.getResultCode())) {
								cacheHolder.setError();
							} else {
								switch (reduce.Result.state) {
								case StateInvalid:
									reduceSucceed.add(cacheHolder);
									break;
								case StateReduceErrorFreshAcquire:
									freshAcquire = true;
									break;
								default:
									cacheHolder.setError();
									logger.error("Reduce result state={}", reduce.Result.state);
									break;
								}
							}
						}
						errorFreshAcquire.value = freshAcquire;
						cs.lock.enter(lastStage);
					});
				} else {
					lastStage.run();
				}
			} catch (Throwable ex) {
				logger.error("AcquireModifyAsync", ex);
				rpc.Result.state = StateInvalid;
				rpc.SendResultCode(AcquireException);
				if (ENABLE_PERF)
					getPerf().onAcquireEnd(rpc, StateModify);
			} finally {
				if (ownsPending && (cs.acquireStatePending == StateShare || cs.acquireStatePending == StateModify)) {
					if (cs.modify == null && cs.share.isEmpty()) {
						cs.acquireStatePending = StateRemoved;
						operationGlobal.remove(cs.globalKey, cs);
					} else {
						cs.acquireStatePending = StateInvalid;
					}
					cs.lock.notifyAllWait();
				}
			}
		});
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

	private CacheState newCacheState(Binary gKey) {
		//noinspection DataFlowIssue
		return new CacheState(gKey, useSyncLock ? new InlineAsyncLock() : new AsyncLock(lockExecutor));
	}

	enum LeaseState {
		ACTIVE,
		CLOSING,
		FROZEN,
		RELEASED
	}

	private static final class CacheState {
		final Binary globalKey;
		final IdentityHashSet<CacheHolder> share = new IdentityHashSet<>();
		final AbstractAsyncLock lock;
		@Nullable CacheHolder modify;
		int acquireStatePending = StateInvalid;

		public CacheState(Binary gKey, AbstractAsyncLock lock) {
			globalKey = gKey;
			this.lock = lock;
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
			return String.format("(P%d M%s S%s)", acquireStatePending, modify, sb);
		}
	}

	/** 不可复用会话租约实体（SessionLease）：每个 (serverId, instanceId, permissionEpoch) 对应独立对象实例。 */
	private static final class CacheHolder extends ReentrantLock {
		private static final AtomicLongFieldUpdater<CacheHolder> generationUpdater =
				AtomicLongFieldUpdater.newUpdater(CacheHolder.class, "generation");
		private final GlobalCacheManagerAsyncServer owner;
		final int serverId;
		final long instanceId;
		final long permissionEpoch;
		final long gcmTerm;
		final int globalCacheManagerHashIndex;
		final ConcurrentHashMap<Binary, Integer> acquired = new ConcurrentHashMap<>();

		long sessionId;
		volatile LeaseState leaseState = LeaseState.ACTIVE;
		volatile boolean everGranted;
		volatile boolean reclaimPending;
		private volatile long activeBootNanos = BootClock.bootTimeNanos();
		private volatile long lastErrorTime;
		private volatile boolean debugMode;
		private volatile long generation;

		CacheHolder(GlobalCacheManagerAsyncServer owner, int serverId, long instanceId,
					long permissionEpoch, long gcmTerm, int globalCacheManagerHashIndex) {
			this.owner = owner;
			this.serverId = serverId;
			this.instanceId = instanceId;
			this.permissionEpoch = permissionEpoch;
			this.gcmTerm = gcmTerm;
			this.globalCacheManagerHashIndex = globalCacheManagerHashIndex;
		}

		void refreshActiveLocked(long nowBootNanos) {
			activeBootNanos = nowBootNanos;
		}

		boolean isExpired(long nowBootNanos) {
			if (debugMode && GcmLeaseCoordinator.isUnsafeDebugLeaseDisabled())
				return false;
			return nowBootNanos - activeBootNanos > owner.getLeaseCoordinator().getGcmReclaimTimeoutNanos();
		}

		void setDebugMode(boolean debugMode) {
			this.debugMode = debugMode;
		}

		boolean bindInitialSocket(AsyncSocket newSocket) {
			lock();
			try {
				if (!owner.open || newSocket.isClosed() || newSocket.getUserState() != null)
					return false;
				generationUpdater.incrementAndGet(this);
				sessionId = newSocket.getSessionId();
				newSocket.setUserState(this);
				if (newSocket.isClosed()) {
					newSocket.setUserState(null);
					sessionId = 0;
					return false;
				}
				refreshActiveLocked(BootClock.bootTimeNanos());
				return true;
			} finally {
				unlock();
			}
		}

		boolean tryRebindSocketLocked(AsyncSocket newSocket, int hashIndex) {
			if (!owner.open || newSocket.isClosed() || newSocket.getUserState() != null || leaseState != LeaseState.ACTIVE)
				return false;
			if (this.globalCacheManagerHashIndex != hashIndex)
				return false;
			var existing = owner.getServer().GetSocket(sessionId);
			if (existing != null)
				return false;
			generationUpdater.incrementAndGet(this);
			sessionId = newSocket.getSessionId();
			newSocket.setUserState(this);
			if (newSocket.isClosed()) {
				newSocket.setUserState(null);
				sessionId = 0;
				return false;
			}
			return true;
		}

		@SuppressWarnings("unused")
		void kick() {
			lock();
			try {
				kickLocked();
			} finally {
				unlock();
			}
		}

		void kickLocked() {
			generationUpdater.incrementAndGet(this);
			var peer = owner.getServer().GetSocket(sessionId);
			if (peer != null) {
				peer.setUserState(null);
				peer.close(kickException);
			}
			sessionId = 0;
		}

		boolean tryUnBindSocketLocked(AsyncSocket oldSocket) {
			if (oldSocket.getUserState() != this)
				return false;
			var current = owner.getServer().GetSocket(sessionId);
			if (current != null && current != oldSocket)
				return false;
			sessionId = 0;
			oldSocket.setUserState(null);
			return true;
		}

		void unbindOnSocketClose(AsyncSocket oldSocket) {
			lock();
			try {
				tryUnBindSocketLocked(oldSocket);
			} finally {
				unlock();
			}
		}

		@Override
		public String toString() {
			return "Lease{sid=" + serverId + ",ep=" + permissionEpoch + ",so=" + sessionId + "," + leaseState + "}";
		}

		void setError() {
			long now = BootClock.bootTimeMillis();
			long last = lastErrorTime;
			if (last == 0L || now - last > owner.getAchillesHeelConfig().globalForbidPeriod)
				lastErrorTime = now;
		}

		@Nullable Reduce reduceWaitLater(Binary gkey, long fresh,
										 ProtocolHandle<Rpc<BGlobalKeyState, BGlobalKeyState>> handle) {
			try {
				if (leaseState != LeaseState.ACTIVE)
					return null;
				long last = lastErrorTime;
				if (last != 0L && BootClock.bootTimeMillis() - last < owner.getAchillesHeelConfig().globalForbidPeriod)
					return null;
				AsyncSocket peer = owner.getServer().GetSocket(sessionId);
				if (peer != null) {
					var reduce = new Reduce(gkey, StateInvalid);
					reduce.setResultCode(fresh);
					if (ENABLE_PERF)
						owner.getPerf().onReduceBegin(reduce);
					if (reduce.Send(peer, handle, owner.getAchillesHeelConfig().reduceTimeout))
						return reduce;
					if (ENABLE_PERF)
						owner.getPerf().onReduceCancel(reduce);
				}
				logger.warn("Send Reduce failed. SessionId={}, peer={}, gkey={}", sessionId, peer, gkey);
			} catch (Throwable ex) {
				logger.error("ReduceWaitLater Exception {}", gkey, ex);
			}
			setError();
			return null;
		}
	}

	private static final class ServerService extends Service {
		ServerService(@Nullable Config config) {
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
				session.unbindOnSocketClose(so);
			super.OnSocketClose(so, e);
		}

		@Override
		public void dispatchProtocol(long typeId, ByteBuffer bb,
									 ProtocolFactoryHandle<?> factoryHandle,
									 @Nullable AsyncSocket so) throws Exception {
			var p = decodeProtocol(typeId, bb, factoryHandle, so);
			p.handle(this, factoryHandle);
		}

		@Override
		public <P extends Protocol<?>> void dispatchRpcResponse(P rpc,
																ProtocolHandle<P> responseHandle,
																ProtocolFactoryHandle<?> factoryHandle) {
			try {
				responseHandle.handle(rpc);
			} catch (Throwable e) {
				logger.error("dispatchRpcResponse exception:", e);
			}
		}
	}

	public static void main(String [] args) throws Exception {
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

		for (int i = 0; i < args.length; ++i) {
			switch (args[i]) {
			case "-ip":
				ip = requireValue(args, ++i, "-ip");
				break;
			case "-port":
				port = requireInt(args, ++i, "-port");
				break;
			case "-threads":
				threadCount = requireInt(args, ++i, "-threads");
				break;
			case "-raft":
				raftName = requireValue(args, ++i, "-raft");
				break;
			case "-raftConf":
				raftConf = requireValue(args, ++i, "-raftConf");
				break;
			case "-tryNextSync":
				useSyncLock = true;
				break;
			default:
				throw new IllegalArgumentException("unknown argument: " + args[i]);
			}
		}

		int cpuCount = Runtime.getRuntime().availableProcessors();
		if (threadCount < 1)
			threadCount = cpuCount;
		var taskPool = Task.newFixedThreadPool(threadCount, "ZezeTaskPool");
		Task.initThreadPool(taskPool,
				Executors.newScheduledThreadPool(1,
						new ThreadFactoryWithName("ZezeScheduledPool", Thread.NORM_PRIORITY + 2)));
		if (Selectors.getInstance().getCount() < cpuCount)
			Selectors.getInstance().add(cpuCount - Selectors.getInstance().getCount());

		if (raftName == null || raftName.isEmpty()) {
			logger.info("Start {}:{}", ip != null ? ip : "any", port);
			InetAddress address = (ip != null && !ip.isBlank()) ? InetAddress.getByName(ip) : null;
			new GlobalCacheManagerAsyncServer(taskPool).start(address, port);
			synchronized (Thread.currentThread()) {
				Thread.currentThread().wait();
			}
		} else if (raftName.equals("RunAllNodes")) {
			logger.info("Start Raft=RunAllNodes");
			//noinspection unused
			try (var GlobalRaft1 = new GlobalCacheManagerWithRaft("127.0.0.1:5556", RaftConfig.load(raftConf));
				 var GlobalRaft2 = new GlobalCacheManagerWithRaft("127.0.0.1:5557", RaftConfig.load(raftConf));
				 var GlobalRaft3 = new GlobalCacheManagerWithRaft("127.0.0.1:5558", RaftConfig.load(raftConf))) {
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
