package Zeze.Services;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.net.InetAddress;
import java.util.ArrayList;
import java.util.Collection;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicLongFieldUpdater;
import java.util.concurrent.atomic.AtomicReference;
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
import Zeze.Services.GlobalCoordinator.Acquire;
import Zeze.Services.GlobalCoordinator.BGlobalKeyState;
import Zeze.Services.GlobalCoordinator.BReclaimParam;
import Zeze.Services.GlobalCoordinator.Cleanup;
import Zeze.Services.GlobalCoordinator.KeepAlive;
import Zeze.Services.GlobalCoordinator.Login;
import Zeze.Services.GlobalCoordinator.NormalClose;
import Zeze.Services.GlobalCoordinator.ReLogin;
import Zeze.Services.GlobalCoordinator.Reclaim;
import Zeze.Services.GlobalCoordinator.Reduce;
import Zeze.Services.GlobalSessionManager.ReclaimResult;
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
import Zeze.Util.ShutdownHook;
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
 * 异步版全局缓存管理器服务器（范式 D · global-direct）：
 * <ul>
 *     <li>热路径 Acquire/Reduce/KeepAlive 保持纯内存非阻塞、每 GlobalTableKey 一把 AsyncLock 串行化；</li>
 *     <li>按不可复用会话对象（SessionLease）隔离同 serverId 新旧实例，杜绝并发复活与身份混淆；</li>
 *     <li>故障吊销经 {@link GlobalLeaseCoordinator} 卸载至 dbIoPool 直写各库 {@code _ZezeLeaseFence_ = REVOKED} 墓碑；</li>
 *     <li>切主/重启依托控制面权威活跃表执行 {@code Modify}-Only {@code RECLAIM} 无损重建锁表。</li>
 * </ul>
 */
public final class GlobalCoordinatorServer extends ReentrantLock implements GlobalCoordinatorConst {
	static {
		var level = Level.toLevel(System.getProperty("logLevel"), Level.INFO);
		((LoggerContext)LogManager.getContext(false)).getConfiguration().getRootLogger().setLevel(level);
	}

	private static final boolean ENABLE_PERF = true;
	private static final Logger logger = LogManager.getLogger(GlobalCoordinatorServer.class);
	private static final boolean isDebugEnabled = logger.isDebugEnabled();
	// -tryNextSync 启动参数置位，main里start前设置、之后只读；创建CacheState时选择锁实现。
	private static volatile boolean useSyncLock;

	static final byte IO_LOADING = 0;
	static final byte IO_READY = 1;
	static final byte IO_EVICTING = 2;
	static final byte IO_REMOVED = 3;

	private static final int STORE_READY = 0;
	private static final int STORE_DEFERRED = 1;
	private static final int STORE_LOAD_FAILED = -1;

	// stop 仅停止对象而不置 null，避免在飞协议或晚到守护解引用 NPE；open 作为活/死闸门
	private volatile @Nullable ServerService server;
	private @Nullable AsyncSocket serverSocket;
	private @Nullable GlobalStateStore global;
	private final @Nullable Executor configuredLockExecutor;
	private volatile @Nullable Executor lockExecutor;
	private final AtomicLong serialIdGenerator = new AtomicLong();
	// 活跃会话表：仅索引每个 serverId 当前处于 ACTIVE 的不可复用 SessionLease。
	private @Nullable LongConcurrentHashMap<CacheHolder> sessions;
	// 按不可复用 permissionEpoch 索引的会话表：保留 ACTIVE 与 REVOKING，仅在 CLOSED/REVOKED 后移除。
	private @Nullable LongConcurrentHashMap<CacheHolder> sessionsByEpoch;
	private final AtomicLong retiredEpochCount = new AtomicLong();
	private static final int SLOT_LOCK_MASK = 255;
	private final ReentrantLock[] serverSlotLocks = new ReentrantLock[SLOT_LOCK_MASK + 1];
	{
		for (int i = 0; i < serverSlotLocks.length; i++)
			serverSlotLocks[i] = new ReentrantLock();
	}
	private final GlobalConfig globalConfig = new GlobalConfig();
	private final GlobalSessionManager<CacheHolder> sessionManager = new GlobalSessionManager<>(new SessionHost());
	private @Nullable AchillesHeelConfig achillesHeelConfig;
	private final DaemonTimer achillesHeelDaemonTimer =
			new DaemonTimer("GlobalCoordinator.AchillesHeelDaemon", 500, this::achillesHeelDaemon);
	private boolean adjustedDaemonPeriod;
	private volatile boolean open;
	private boolean stopping;
	private @Nullable GlobalCoordinatorPerf perf;

	// 范式 D 控制面与参数（可在 start 前注入；0 表示使用 GlobalConfig/默认值）
	private @Nullable LeaseControlPlane configuredControlPlane;
	private @Nullable Collection<Database> configuredFenceDatabases;
	private String deploymentId = "";
	private @Nullable Integer shardIndexOverride;
	private @Nullable Integer shardCountOverride;
	private String topologySpec = "";
	private int leaseDurationMs;
	private int globalReclaimTimeoutMs;
	private int fenceSlotCount;
	private @Nullable Integer cacheCapacityOverride;
	private @Nullable String spillRocksDbPathOverride;
	private final Object spillShutdownKey = new Object();
	private volatile @Nullable GlobalLeaseCoordinator leaseCoordinator;
	private volatile int maxReclaimableKeyBytes;

	private ServerService getServer() {
		var s = server;
		assert s != null : "server has not been initialized";
		return s;
	}

	private GlobalStateStore getGlobal() {
		var g = global;
		assert g != null : "global has not been initialized";
		return g;
	}

	GlobalStateStore getGlobalStoreForTest() {
		return getGlobal();
	}

	private LongConcurrentHashMap<CacheHolder> getSessions() {
		var s = sessions;
		assert s != null : "sessions have not been initialized";
		return s;
	}

	private LongConcurrentHashMap<CacheHolder> getSessionsByEpoch() {
		var s = sessionsByEpoch;
		assert s != null : "sessionsByEpoch have not been initialized";
		return s;
	}

	@Nullable CacheHolder lookupSessionByEpoch(long epoch) {
		var map = sessionsByEpoch;
		return map != null && epoch > 0 ? map.get(epoch) : null;
	}

	private void registerSessionEpoch(CacheHolder holder) {
		if (holder.permissionEpoch > 0)
			getSessionsByEpoch().put(holder.permissionEpoch, holder);
	}

	private void unregisterSessionEpoch(CacheHolder holder) {
		var map = sessionsByEpoch;
		if (map != null && holder.permissionEpoch > 0 && map.remove(holder.permissionEpoch, holder)) {
			retiredEpochCount.incrementAndGet();
			var store = global;
			if (store != null)
				store.onSessionRetired();
		}
	}

	long getRetiredEpochCount() {
		return retiredEpochCount.get();
	}

	private AchillesHeelConfig getAchillesHeelConfig() {
		var config = achillesHeelConfig;
		assert config != null : "achillesHeelConfig has not been initialized";
		return config;
	}

	private GlobalLeaseCoordinator getLeaseCoordinator() {
		var coord = leaseCoordinator;
		assert coord != null : "leaseCoordinator has not been initialized";
		return coord;
	}

	public @Nullable GlobalLeaseCoordinator getLeaseCoordinatorOrNull() {
		return leaseCoordinator;
	}

	private GlobalCoordinatorPerf getPerf() {
		var p = perf;
		assert p != null : "perf has not been initialized";
		return p;
	}

	@Nullable GlobalCoordinatorPerf getPerfOrNull() {
		return perf;
	}

	@Nullable Executor getLockExecutor() {
		return lockExecutor;
	}

	public GlobalCoordinatorServer() {
		this(null);
	}

	public GlobalCoordinatorServer(@Nullable Executor lockExecutor) {
		this.configuredLockExecutor = lockExecutor;
	}

	public GlobalConfig getGlobalConfig() {
		return globalConfig;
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
		if (shardCount < 0)
			throw new IllegalArgumentException("GlobalCoordinator shardCount (" + shardCount + ") must be >= 0");
		int effShardCount = shardCount == 0 ? 1 : shardCount;
		if (shardIndex < 0 || shardIndex >= effShardCount)
			throw new IllegalArgumentException(
					"GlobalCoordinator shardIndex (" + shardIndex + ") must be in [0, " + effShardCount + ")");
		this.deploymentId = deploymentId;
		this.shardIndexOverride = shardIndex;
		this.shardCountOverride = effShardCount;
		this.topologySpec = topologySpec;
	}

	/** 供 CLI 按字段独立覆盖（未指定字段留 null，在 start 解析 XML 后逐字段合并再做边界校验）。 */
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

	/** 自定义范式 D 读租约与 GlobalCoordinator 回收超时（毫秒，测试可缩短加速验证）。 */
	public void setLeaseTimeouts(int leaseDurationMs, int globalReclaimTimeoutMs) {
		this.leaseDurationMs = leaseDurationMs;
		this.globalReclaimTimeoutMs = globalReclaimTimeoutMs;
	}

	public void setFenceSlotCount(int fenceSlotCount) {
		this.fenceSlotCount = fenceSlotCount;
	}

	/** 配置内存 LRU 上限（>0 启用 LRU+RocksDB 溢写，<=0 回退纯内存模式；须在 start 前调用）。 */
	public void setCacheCapacity(int cacheCapacity) {
		this.cacheCapacityOverride = cacheCapacity;
	}

	/** 配置 RocksDB 本地溢写根目录（须在 start 前调用）。 */
	public void setSpillRocksDbPath(@Nullable String spillRocksDbPath) {
		this.spillRocksDbPathOverride = spillRocksDbPath;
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
			config.parseCustomize(globalConfig);
			if (cacheCapacityOverride != null)
				globalConfig.cacheCapacity = cacheCapacityOverride;
			if (spillRocksDbPathOverride != null)
				globalConfig.spillRocksDbPath = spillRocksDbPathOverride;
			achillesHeelConfig = new AchillesHeelConfig(globalConfig.maxNetPing,
					globalConfig.serverProcessTime, globalConfig.serverReleaseTimeout);
			lockExecutor = useSyncLock ? null
					: (configuredLockExecutor != null ? configuredLockExecutor : Task.getCriticalThreadPool());

			sessions = new LongConcurrentHashMap<>(4096);
			sessionsByEpoch = new LongConcurrentHashMap<>(4096);

			var effDeployId = !deploymentId.isEmpty() ? deploymentId
					: (!globalConfig.deploymentId.isEmpty() ? globalConfig.deploymentId : config.getName());
			int effShardIndex = shardIndexOverride != null ? shardIndexOverride : globalConfig.shardIndex;
			int effShardCount = shardCountOverride != null ? shardCountOverride : globalConfig.shardCount;
			var effTopology = !topologySpec.isEmpty() ? topologySpec
					: (!globalConfig.topologySpec.isEmpty() ? globalConfig.topologySpec
					: config.getGlobalCoordinatorHostNameOrAddress());
			int effLeaseMs = leaseDurationMs > 0 ? leaseDurationMs : globalConfig.leaseDurationMs;
			int effReclaimMs = globalReclaimTimeoutMs > 0 ? globalReclaimTimeoutMs : globalConfig.globalReclaimTimeoutMs;
			int effSlots = fenceSlotCount > 0 ? fenceSlotCount : globalConfig.fenceSlotCount;

			GlobalStateStore openedStore;
			try {
				openedStore = globalConfig.cacheCapacity > 0
						? new LruRocksGlobalStateStore(globalConfig, effShardIndex, port,
						this::newCacheState, this::lookupSessionByEpoch)
						: new MemoryGlobalStateStore(globalConfig.initialCapacity, this::newCacheState);
			} catch (Throwable ex) {
				throw Task.forceThrow(ex);
			}
			global = openedStore;

			try {
				server = new ServerService(config);
				int maxProtocolSize = getServer().getSocketOptions().getInputBufferMaxProtocolSize();
				int maxKeyBytes = BReclaimParam.maxKeyBytesForLimit(maxProtocolSize);
				if (maxKeyBytes <= 0) {
					throw new IllegalArgumentException("GlobalCoordinator InputBufferMaxProtocolSize (" + maxProtocolSize
							+ ") is too small to reclaim even a 1-byte key (minimum="
							+ BReclaimParam.minPacketSizeForKey(1) + ")");
				}
				int recommendedMinSize = BReclaimParam.minPacketSizeForKey(Database.eMaxKeyLength + 4);
				if (maxProtocolSize < recommendedMinSize) {
					logger.warn("GlobalCoordinator InputBufferMaxProtocolSize ({}) is smaller than recommended"
									+ " reclaim budget ({}) for max KV global key ({} bytes); larger keys will be rejected on Acquire",
							maxProtocolSize, recommendedMinSize, Database.eMaxKeyLength + 4);
				}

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

				// 先完成本机校验和实际绑定，选主成功并启动守护后才允许客户端握手。
				serverSocket = getServer().newServerSocket(ipaddress, port,
						new Acceptor(port, ipaddress != null ? ipaddress.getHostAddress() : null));
				var coord = GlobalLeaseCoordinator.open(
						config, configuredControlPlane, configuredFenceDatabases,
						effDeployId, effShardIndex, effShardCount, effTopology,
						effLeaseMs, effReclaimMs, effSlots, maxKeyBytes);
				maxReclaimableKeyBytes = coord.reclaimKeyBytes;
				if (maxReclaimableKeyBytes < maxKeyBytes)
					logger.info("GlobalCoordinator uses deployment Reclaim key limit {} bytes (local capacity {})",
							maxReclaimableKeyBytes, maxKeyBytes);
				// stop/start 会替换会话表。异步回调只能处理注册时的那一代会话。
				var startedSessions = getSessions();
				coord.setOnReclaimFreeze((sid, ep) -> sessionManager.freezeReclaimEpoch(coord, sid, ep));
				coord.setOnDeposed(() -> sessionManager.onCoordinatorDeposed(startedSessions));
				coord.setLiveActiveEpochsSupplier(() -> sessionManager.snapshotLiveActiveEpochs(startedSessions));
				leaseCoordinator = coord;
				open = true;
				if (ENABLE_PERF)
					perf = new GlobalCoordinatorPerf("", serialIdGenerator, () -> lockExecutor);

				// 守护周期严格使用已归一化协调器导出的推荐周期，防止 LeaseDurationMs=0 或低裕度配置饿死任期自检
				long daemonPeriodMs = coord.recommendedDaemonPeriodMs();
				if (daemonPeriodMs < 500L) {
					achillesHeelDaemonTimer.setPeriodMs(daemonPeriodMs);
					adjustedDaemonPeriod = true;
				}
				achillesHeelDaemonTimer.start();
				if (openedStore.isSpillEnabled())
					ShutdownHook.add(spillShutdownKey, this::stop);
				getServer().accepting = true;
			} catch (Throwable e) {
				try {
					if (open) {
						stop();
					} else {
						if (serverSocket != null) {
							serverSocket.close();
							serverSocket = null;
						}
						if (server != null)
							server.stop();
						openedStore.close();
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
		return serverSlotLocks[serverId & SLOT_LOCK_MASK];
	}

	private final class SessionHost implements GlobalSessionManager.Host<CacheHolder> {
		@Override
		public boolean isOpen() {
			return open;
		}

		@Override
		public Service getServer() {
			return GlobalCoordinatorServer.this.getServer();
		}

		@Override
		public @Nullable LongConcurrentHashMap<CacheHolder> getSessionsOrNull() {
			return sessions;
		}

		@Override
		public LongConcurrentHashMap<CacheHolder> getSessions() {
			return GlobalCoordinatorServer.this.getSessions();
		}

		@Override
		public @Nullable GlobalLeaseCoordinator getLeaseCoordinatorOrNull() {
			return leaseCoordinator;
		}

		@Override
		public GlobalLeaseCoordinator getLeaseCoordinator() {
			return GlobalCoordinatorServer.this.getLeaseCoordinator();
		}

		@Override
		public @Nullable AchillesHeelConfig getAchillesHeelConfig() {
			return achillesHeelConfig;
		}

		@Override
		public GlobalConfig getGlobalConfig() {
			return globalConfig;
		}

		@Override
		public ReentrantLock serverSlotLock(int serverId) {
			return GlobalCoordinatorServer.this.serverSlotLock(serverId);
		}

		@Override
		public CacheHolder newHolder(int serverId, long instanceId, long permissionEpoch, long globalTerm, int hashIndex) {
			var holder = new CacheHolder(GlobalCoordinatorServer.this, serverId, instanceId, permissionEpoch, globalTerm, hashIndex);
			registerSessionEpoch(holder);
			return holder;
		}

		@Override
		public void retireUnboundHolder(CacheHolder holder) {
			holder.lock();
			try {
				holder.markClosedLocked();
			} finally {
				holder.unlock();
			}
		}

		@Override
		public void finishRevokedLeaseRelease(CacheHolder holder) {
			GlobalCoordinatorServer.this.finishRevokedLeaseRelease(holder);
		}

		@Override
		public void finishNormalClose(CacheHolder holder, NormalClose rpc) {
			// NormalClose 已在持锁内完成 O(1) 逻辑释放，卸载到 dbIoPool 完成控制面同步注销后再回包
			var coord = getLeaseCoordinator();
			try {
				Task.executeInDbIoPool(() -> {
					boolean closedInCp = false;
					try {
						closedInCp = coord.markClosedCleanlySync(holder.permissionEpoch);
					} finally {
						rpc.SendResultCode(closedInCp ? 0
								: (!coord.isLeaderAuthorityValid() ? GlobalNotLeader : NormalCloseUnbindFail));
						logger.info("After NormalClose global.MemoryCount={}", getGlobal().memorySize());
					}
				});
			} catch (Throwable submitEx) {
				coord.markClosedCleanlyAsync(holder.permissionEpoch);
				rpc.SendResultCode(!coord.isLeaderAuthorityValid() ? GlobalNotLeader : NormalCloseUnbindFail);
				logger.info("After NormalClose global.MemoryCount={}", getGlobal().memorySize());
			}
		}
	}

	private void achillesHeelDaemon() {
		sessionManager.achillesHeelDaemon();
	}

	private boolean freezeAndRevokeLease(CacheHolder lease, boolean hasDeathProof, boolean alreadyExpired,
										 boolean requireExpired) {
		return sessionManager.freezeAndRevoke(lease, hasDeathProof, alreadyExpired, requireExpired);
	}

	private static long revokeResultErrorCode(GlobalLeaseCoordinator coord, CacheHolder lease, boolean frozen) {
		return GlobalSessionManager.revokeResultErrorCode(coord, lease, frozen);
	}

	private void finishRevokedLeaseRelease(CacheHolder lease) {
		lease.lock();
		try {
			lease.markRevokedLocked();
		} finally {
			lease.unlock();
		}
	}

	public void stop() throws Exception {
		lock();
		try {
			if (!open)
				return;
			getServer().accepting = false;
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
			if (global != null) {
				if (global.isSpillEnabled())
					ShutdownHook.remove(spillShutdownKey);
				global.close();
			}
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
		return sessionManager.processCleanup(rpc);
	}

	private long processLogin(Login rpc) {
		return sessionManager.processLogin(rpc);
	}

	private long processReLogin(ReLogin rpc) {
		return sessionManager.processReLogin(rpc);
	}

	private long processReclaim(Reclaim rpc) {
		var coord = getLeaseCoordinator();
		var operationGlobal = getGlobal();
		var sender = sessionManager.precheckReclaim(coord, rpc, CacheHolder.class);
		if (sender == null)
			return 0;
		var reqSocket = rpc.getSender();
		long reqSessionId = reqSocket != null ? reqSocket.getSessionId() : 0L;
		var keys = rpc.Argument.modifyKeys;
		if (keys.isEmpty()) {
			sessionManager.finishReclaim(coord, sender, rpc, ReclaimResult.INSTALLED);
			return 0;
		}
		var result = new AtomicReference<>(ReclaimResult.INSTALLED);
		var allInstalled = new CountDownFuture();
		for (var k : keys) {
			if (result.get() == ReclaimResult.CONFLICT)
				break;
			allInstalled.createOne();
			installReclaimKey(operationGlobal, sender, rpc, reqSessionId, coord, k, result, allInstalled);
		}
		allInstalled.then(__ -> sessionManager.finishReclaim(coord, sender, rpc, result.get()));
		return 0;
	}

	private void installReclaimKey(GlobalStateStore operationGlobal,
								   CacheHolder sender, Reclaim rpc, long reqSessionId,
								   GlobalLeaseCoordinator coord, Binary key,
								   AtomicReference<ReclaimResult> result,
								   CountDownFuture allInstalled) {
		if (result.get() == ReclaimResult.CONFLICT) {
			allInstalled.finishOne();
			return;
		}
		var cs = operationGlobal.getOrCreate(key);
		cs.lock.enter(() -> {
			int storeStatus = prepareStoreStateLocked(operationGlobal, cs,
					() -> installReclaimKey(operationGlobal, sender, rpc, reqSessionId, coord, key, result, allInstalled));
			if (storeStatus == STORE_DEFERRED)
				return;
			if (storeStatus == STORE_LOAD_FAILED) {
				// 其他键仍须核对，读盘失败绝不能覆盖同批已发现的真实冲突。
				result.compareAndSet(ReclaimResult.INSTALLED, ReclaimResult.LOAD_FAILED);
				cs.lock.leave();
				allInstalled.finishOne();
				return;
			}
			if (cs.acquireStatePending != StateInvalid) {
				cs.lock.leaveAndWaitNotify();
				return;
			}
			try {
				sender.lock();
				try {
					if (result.get() != ReclaimResult.CONFLICT && sender.leaseState == LeaseState.ACTIVE && sender.reclaimPending
							&& sender.sessionId == reqSessionId
							&& sender.reclaimProgress().isInFlight(reqSessionId, rpc)
							&& !coord.isEpochRevokedLocal(sender.permissionEpoch)) {
						// 任意非自身 Modify（含 REVOKING 尚在吊销落盘中）或非空 Share 均视为硬冲突，绝不覆盖！
						if ((cs.modify != null && cs.modify != sender) || !cs.share.isEmpty()) {
							result.set(ReclaimResult.CONFLICT);
							logger.error("RECLAIM Modify conflict on key={}: existing modify={} shareSize={} vs incoming epoch={} serverId={}",
									key, cs.modify, cs.share.size(), sender.permissionEpoch, sender.serverId);
						} else {
							cs.setModify(sender, 0L);
							cs.dirty = true;
							sender.everGranted = true;
						}
					}
				} finally {
					sender.unlock();
				}
				removeIfEmptyAndUnpersistedLocked(operationGlobal, cs);
			} finally {
				cs.lock.leave();
				allInstalled.finishOne();
			}
		});
	}

	private static long inactiveSessionErrorCode(GlobalLeaseCoordinator coord, CacheHolder sender) {
		return GlobalSessionManager.inactiveSessionErrorCode(coord, sender);
	}

	private long processNormalClose(NormalClose rpc) {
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
			if (ENABLE_PERF)
				getPerf().onAcquireEnd(rpc, acquireState);
			return 0;
		}

		var coord = getLeaseCoordinator();
		if (!coord.isLeaderAuthorityValid()) {
			rpc.Result.state = StateInvalid;
			rpc.SendResultCode(GlobalNotLeader);
			if (ENABLE_PERF)
				getPerf().onAcquireEnd(rpc, acquireState);
			return 0;
		}
		// 全局 RECLAIM 门禁期间拒绝全部 Acquire（含 StateInvalid），防止已先完成重报的会话提前释放掩盖双 Modify 冲突。
		if (coord.isReclaiming()) {
			rpc.Result.state = StateInvalid;
			rpc.SendResultCode(GlobalReclaiming);
			if (ENABLE_PERF)
				getPerf().onAcquireEnd(rpc, acquireState);
			return 0;
		}
		// 最终分片归属兜底校验：拒绝不属于本分片的全局键，防止客户端配置漂移或越权路由造成双 Modify。
		if (!GlobalCoordinatorConst.isKeyOwnedByShard(rpc.Argument.globalKey, coord.getShardIndex(), coord.getShardCount())) {
			logger.error("Acquire rejected (wrong shard): key={} expectedShard={} actualShard={}/{} serverId={}",
					rpc.Argument.globalKey,
					GlobalCoordinatorConst.computeShardIndex(rpc.Argument.globalKey, coord.getShardCount()),
					coord.getShardIndex(), coord.getShardCount(), sender.serverId);
			rpc.Result.state = StateInvalid;
			rpc.SendResultCode(AcquireWrongShard);
			if (ENABLE_PERF)
				getPerf().onAcquireEnd(rpc, acquireState);
			return 0;
		}
		// 统一 Acquire 与 Reclaim 的单键编码预算（放行 StateInvalid 释放）：
		// 绝不向超过当前协议包上限所能 Reclaim 重报的大键授予权限，避免切主恢复陷入反复失败死循环。
		int maxKeyBytes = maxReclaimableKeyBytes;
		if (acquireState != StateInvalid && maxKeyBytes > 0 && rpc.Argument.globalKey.size() > maxKeyBytes) {
			logger.error("Acquire rejected (key too large for reclaim budget): keyBytes={} maxKeyBytes={} serverId={}",
					rpc.Argument.globalKey.size(), maxKeyBytes, sender.serverId);
			rpc.Result.state = StateInvalid;
			rpc.SendResultCode(AcquireKeyTooLarge);
			if (ENABLE_PERF)
				getPerf().onAcquireEnd(rpc, acquireState);
			return 0;
		}

		long fireGeneration;
		long requestSeq = 0L;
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
				rpc.SendResultCode(GlobalNotLeader);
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
				rpc.SendResultCode(GlobalReclaiming);
				if (ENABLE_PERF)
					getPerf().onAcquireEnd(rpc, acquireState);
				return 0;
			}
			if (sender.isExpired(nowBoot)) {
				expired = true;
				fireGeneration = -1;
			} else {
				// 仅校验通过时捕获世代与请求序号；活动时间推迟到锁内真正授权成功时刷新，防止失败/冻结路径误续约。
				fireGeneration = sender.generation;
				requestSeq = ++sender.acquireSeq;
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
				releaseAsync(rpc, sender, fireGeneration, requestSeq, getGlobal());
				return 0;
			case StateShare:
				acquireShareAsync(rpc, sender, requestSeq, getGlobal());
				return 0;
			case StateModify:
				acquireModifyAsync(rpc, sender, requestSeq, getGlobal());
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
		list.sort(GlobalCoordinatorServer::compareLeases);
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
			long fireGeneration, GlobalStateStore operationGlobal) {
		var cs = operationGlobal.getOrCreate(_gKey);
		var state = new Object() {
			int stage;
		};
		cs.lock.enter(() -> {
			var ownsRemoving = false;
			try {
				var gKey = cs.globalKey;
				int storeStatus = prepareStoreStateLocked(operationGlobal, cs,
						() -> releaseAsync(sender, gKey, future, fireGeneration, operationGlobal));
				if (storeStatus == STORE_DEFERRED)
					return;
				if (storeStatus == STORE_LOAD_FAILED) {
					future.finishOne();
					return;
				}
				if (state.stage == 1 && cs.modify != null && !cs.share.isEmpty())
					throw new IllegalStateException("CacheState state error");

				if (cs.acquireStatePending != StateInvalid && cs.acquireStatePending != StateRemoved) {
					state.stage = 1;
					cs.lock.leaveAndWaitNotify();
					return;
				}
				boolean earlyExit = false;
				sender.lock();
				try {
					if (sender.leaseState == LeaseState.ACTIVE && sender.generation != fireGeneration) {
						earlyExit = true;
					} else {
						cs.acquireStatePending = StateRemoving;
						ownsRemoving = true;

						if (cs.modify == sender) {
							cs.clearModify();
							cs.dirty = true;
						}
						if (cs.share.remove(sender) != null)
							cs.dirty = true;
					}
				} finally {
					sender.unlock();
				}
				if (earlyExit) {
					if (removeIfEmptyAndUnpersistedLocked(operationGlobal, cs))
						cs.lock.notifyAllWait();
					future.finishOne();
					return;
				}

				finishPendingStateLocked(operationGlobal, cs);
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

	private void releaseAsync(Acquire rpc, CacheHolder sender, long fireGeneration, long requestSeq,
			GlobalStateStore operationGlobal) {
		var reqSocket = rpc.getSender();
		//noinspection DataFlowIssue
		var cs = operationGlobal.getOrCreate(rpc.Argument.globalKey);
		var state = new Object() {
			int stage;
		};
		cs.lock.enter(() -> {
			var ownsRemoving = false;
			try {
				int storeStatus = prepareStoreStateLocked(operationGlobal, cs,
						() -> releaseAsync(rpc, sender, fireGeneration, requestSeq, operationGlobal));
				if (storeStatus == STORE_DEFERRED)
					return;
				if (storeStatus == STORE_LOAD_FAILED) {
					rpc.Result.state = StateInvalid;
					rpc.SendResultCode(AcquireException);
					if (ENABLE_PERF)
						getPerf().onAcquireEnd(rpc, StateInvalid);
					return;
				}
				if (state.stage == 1 && cs.modify != null && !cs.share.isEmpty())
					throw new IllegalStateException("CacheState state error");

				if (cs.acquireStatePending == StateRemoving) {
					state.stage = 1;
					cs.lock.leaveAndWaitNotify();
					return;
				}

				long rc = 0;
				int resState = StateInvalid;
				boolean expired = false;
				boolean pendingOtherTransition = cs.acquireStatePending == StateShare
						|| cs.acquireStatePending == StateModify;
				var coord = getLeaseCoordinator();
				// 无论是否存在并发 Share/Modify 转换，均先在 sender.lock() 内完成全量权威、RECLAIM、绑定与租约复核。
				sender.lock();
				try {
					long nowBoot = BootClock.bootTimeNanos();
					if (!coord.isLeaderAuthorityValid()) {
						rc = GlobalNotLeader;
					} else if (sender.leaseState != LeaseState.ACTIVE
							|| coord.isEpochRevokedLocal(sender.permissionEpoch)) {
						rc = inactiveSessionErrorCode(coord, sender);
					} else if (coord.isReclaiming() || sender.reclaimPending) {
						rc = GlobalReclaiming;
					} else if (sender.generation != fireGeneration
							|| (reqSocket != null && sender.sessionId != reqSocket.getSessionId())) {
						rc = BindConflict;
					} else if (sender.isExpired(nowBoot)) {
						expired = true;
						rc = SessionRevoked;
					} else if (pendingOtherTransition || requestSeq <= cs.lastGrantSeq(sender)) {
						resState = cs.getSenderCacheState(sender);
					} else {
						cs.acquireStatePending = StateRemoving;
						ownsRemoving = true;
						if (cs.modify == sender) {
							cs.clearModify();
							cs.dirty = true;
						}
						if (cs.share.remove(sender) != null)
							cs.dirty = true;
					}
				} finally {
					sender.unlock();
				}

				if (ownsRemoving) {
					finishPendingStateLocked(operationGlobal, cs);
					ownsRemoving = false;
					cs.lock.notifyAllWait();
				} else if (removeIfEmptyAndUnpersistedLocked(operationGlobal, cs)) {
					cs.lock.notifyAllWait();
				}
				cs.lock.leave();
				if (expired) {
					boolean frozen = freezeAndRevokeLease(sender, false, true, true);
					rc = revokeResultErrorCode(coord, sender, frozen);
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

	private void acquireShareAsync(Acquire rpc, CacheHolder sender, long requestSeq,
			GlobalStateStore operationGlobal) {
		var reqSocket = rpc.getSender();
		//noinspection DataFlowIssue
		var cs = operationGlobal.getOrCreate(rpc.Argument.globalKey);
		var state = new Object() {
			int stage;
			int reduceResultState;
			@Nullable Id128 reduceTid;
			@Nullable CacheHolder reducedHolder;
		};
		cs.lock.enter(() -> {
			var ownsPending = state.stage == 2;
			try {
				if (state.stage <= 1) {
					int storeStatus = prepareStoreStateLocked(operationGlobal, cs,
							() -> acquireShareAsync(rpc, sender, requestSeq, operationGlobal));
					if (storeStatus == STORE_DEFERRED)
						return;
					if (storeStatus == STORE_LOAD_FAILED) {
						rpc.Result.state = StateInvalid;
						rpc.SendResultCode(AcquireException);
						if (ENABLE_PERF)
							getPerf().onAcquireEnd(rpc, StateShare);
						return;
					}
					if (cs.modify != null && !cs.share.isEmpty())
						throw new IllegalStateException("CacheState state error");

					// 先校验主权威与发送方会话活跃态，避免失权主或已吊销会话先返回 DeadLockFound 延迟止血
					if (!getLeaseCoordinator().isLeaderAuthorityValid()) {
						removeIfEmptyAndUnpersistedLocked(operationGlobal, cs);
						rpc.Result.state = StateInvalid;
						rpc.SendResultCode(GlobalNotLeader);
						if (ENABLE_PERF)
							getPerf().onAcquireEnd(rpc, StateShare);
						return;
					}
					if (sender.leaseState != LeaseState.ACTIVE) {
						removeIfEmptyAndUnpersistedLocked(operationGlobal, cs);
						rpc.Result.state = StateInvalid;
						rpc.SendResultCode(inactiveSessionErrorCode(getLeaseCoordinator(), sender));
						if (ENABLE_PERF)
							getPerf().onAcquireEnd(rpc, StateShare);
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
								if (ENABLE_PERF)
									getPerf().onAcquireEnd(rpc, StateShare);
								return;
							}
							break;
						case StateModify:
							if (cs.modify == sender || cs.share.containsKey(sender)) {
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

					cs.acquireStatePending = StateShare;
					ownsPending = true;
					serialIdGenerator.getAndIncrement();
				}

				var gKey = cs.globalKey;
				if (cs.modify != null || state.stage == 2) {
					if (state.stage != 2) {
						var holder = cs.modify;
						if (holder == sender) {
							boolean expired = false;
							long resCode;
							var coord = getLeaseCoordinator();
							sender.lock();
							try {
								long nowBoot = BootClock.bootTimeNanos();
								if (!coord.isLeaderAuthorityValid()) {
									resCode = GlobalNotLeader;
								} else if (sender.leaseState != LeaseState.ACTIVE || coord.isEpochRevokedLocal(sender.permissionEpoch)) {
									resCode = inactiveSessionErrorCode(coord, sender);
								} else if (reqSocket != null && sender.sessionId != reqSocket.getSessionId()) {
									resCode = BindConflict;
								} else if (sender.isExpired(nowBoot)) {
									expired = true;
									resCode = SessionRevoked;
								} else {
									sender.everGranted = true;
									sender.refreshActiveLocked(nowBoot);
									if (cs.setModify(sender, requestSeq))
										cs.dirty = true;
									resCode = AcquireShareAlreadyIsModify;
								}
							} finally {
								sender.unlock();
							}
							finishPendingStateLocked(operationGlobal, cs);
							ownsPending = false;
							cs.lock.notifyAllWait();
							cs.lock.leave();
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
							finishPendingStateLocked(operationGlobal, cs);
							ownsPending = false;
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
								holder.setError(r.getSender());
								logger.warn("acquireShare: reduce timeout. so={}, time={}, arg={}",
										r.getSender(), r.getTimeout(), r.Argument);
								state.reduceResultState = StateReduceRpcTimeout;
							} else if (!GlobalCoordinatorConst.isReduceResultCodeSuccess(r.getResultCode())) {
								holder.setError(r.getSender());
								state.reduceResultState = StateReduceNetError;
							} else {
								int rs = r.Result.state;
								if (rs != StateShare && rs != StateInvalid && rs != StateReduceErrorFreshAcquire)
									holder.setError(r.getSender());
								state.reduceResultState = rs;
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
						finishPendingStateLocked(operationGlobal, cs);
						ownsPending = false;
						cs.lock.notifyAllWait();
						rpc.Result.state = StateInvalid;
						rpc.SendResultCode(AcquireShareFailed);
						if (ENABLE_PERF)
							getPerf().onAcquireEnd(rpc, StateShare);
						return;
					}

					CacheHolder expiredHolder = null;
					CacheHolder expiredSender = null;
					long resultCode = 0;
					int resultState = StateInvalid;
					var coord = getLeaseCoordinator();
					var locked = lockTwoLeasesSorted(holder, sender);
					try {
						long nowBoot = BootClock.bootTimeNanos();
						if (!coord.isLeaderAuthorityValid()) {
							resultCode = GlobalNotLeader;
						} else if (holder.isLogicallyReleased()) {
							// 被降级方已在等待 Reduce 期间合法释放（CLOSED/REVOKED）：清空占位后允许评估授予 sender。
							cs.clearModify();
							cs.dirty = true;
							if (sender.leaseState != LeaseState.ACTIVE
									|| coord.isEpochRevokedLocal(sender.permissionEpoch)) {
								resultCode = inactiveSessionErrorCode(coord, sender);
							} else if (reqSocket != null && sender.sessionId != reqSocket.getSessionId()) {
								resultCode = BindConflict;
							} else if (sender.isExpired(nowBoot)) {
								expiredSender = sender;
								resultCode = SessionRevoked;
							} else {
								sender.everGranted = true;
								sender.refreshActiveLocked(nowBoot);
								cs.putShare(sender, requestSeq);
								cs.dirty = true;
								resultState = StateShare;
								resultCode = 0;
							}
						} else if (holder.leaseState != LeaseState.ACTIVE) {
							// 被降级方处于 REVOKING（墓碑未落库/未过安全窗）：严禁按迟到 Reduce 写回 cs.share 或放权！
							resultCode = AcquireShareFailed;
						} else if (holder.isExpired(nowBoot)) {
							expiredHolder = holder;
							resultCode = AcquireShareFailed;
						} else {
							// 先落实活跃 holder 已完成的降级结果，避免因 sender 断连/过期/吊销丢弃 holder 的真实释放导致锁表失步
							boolean holderReduced = false;
							switch (state.reduceResultState) {
							case StateShare:
								cs.demoteModifyToShare(holder);
								cs.dirty = true;
								holderReduced = true;
								break;
							case StateInvalid:
								cs.clearModify();
								cs.dirty = true;
								holderReduced = true;
								break;
							case StateReduceErrorFreshAcquire:
								resultCode = StateReduceErrorFreshAcquire;
								break;
							default:
								// 发送失败与回调超时/异常/非法状态均已按对应连接调用 setErrorIfSession，此处不再无参置错以免污染重绑新连接。
								resultCode = AcquireShareFailed;
								break;
							}
							if (holderReduced) {
								if (sender.leaseState != LeaseState.ACTIVE
										|| coord.isEpochRevokedLocal(sender.permissionEpoch)) {
									resultCode = inactiveSessionErrorCode(coord, sender);
								} else if (reqSocket != null && sender.sessionId != reqSocket.getSessionId()) {
									resultCode = BindConflict;
								} else if (sender.isExpired(nowBoot)) {
									expiredSender = sender;
									resultCode = SessionRevoked;
								} else {
									sender.everGranted = true;
									sender.refreshActiveLocked(nowBoot);
									cs.putShare(sender, requestSeq);
									cs.dirty = true;
									resultState = StateShare;
									resultCode = 0;
								}
							}
						}
					} finally {
						unlockLeases(locked);
					}

					finishPendingStateLocked(operationGlobal, cs);
					ownsPending = false;
					cs.lock.notifyAllWait();
					cs.lock.leave();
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
				boolean expired = false;
				long resultCode;
				int resultState = StateInvalid;
				var coord = getLeaseCoordinator();
				sender.lock();
				try {
					long nowBoot = BootClock.bootTimeNanos();
					if (!coord.isLeaderAuthorityValid()) {
						resultCode = GlobalNotLeader;
					} else if (sender.leaseState != LeaseState.ACTIVE || coord.isEpochRevokedLocal(sender.permissionEpoch)) {
						resultCode = inactiveSessionErrorCode(coord, sender);
					} else if (reqSocket != null && sender.sessionId != reqSocket.getSessionId()) {
						resultCode = BindConflict;
					} else if (sender.isExpired(nowBoot)) {
						expired = true;
						resultCode = SessionRevoked;
					} else {
						sender.everGranted = true;
						sender.refreshActiveLocked(nowBoot);
						if (cs.putShare(sender, requestSeq))
							cs.dirty = true;
						resultState = StateShare;
						resultCode = 0;
					}
				} finally {
					sender.unlock();
				}
				finishPendingStateLocked(operationGlobal, cs);
				ownsPending = false;
				cs.lock.notifyAllWait();
				cs.lock.leave();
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
					finishPendingStateLocked(operationGlobal, cs);
					cs.lock.notifyAllWait();
				}
			}
		});
	}

	private void acquireModifyAsync(Acquire rpc, CacheHolder sender, long requestSeq,
			GlobalStateStore operationGlobal) {
		var reqSocket = rpc.getSender();
		//noinspection DataFlowIssue
		var cs = operationGlobal.getOrCreate(rpc.Argument.globalKey);
		var state = new Object() {
			int stage;
			int reduceResultState;
			@Nullable Id128 reduceTid;
			@Nullable CacheHolder reducedHolder;
		};
		cs.lock.enter(() -> {
			var ownsPending = state.stage == 2;
			try {
				if (state.stage <= 1) {
					int storeStatus = prepareStoreStateLocked(operationGlobal, cs,
							() -> acquireModifyAsync(rpc, sender, requestSeq, operationGlobal));
					if (storeStatus == STORE_DEFERRED)
						return;
					if (storeStatus == STORE_LOAD_FAILED) {
						rpc.Result.state = StateInvalid;
						rpc.SendResultCode(AcquireException);
						if (ENABLE_PERF)
							getPerf().onAcquireEnd(rpc, StateModify);
						return;
					}
					if (cs.modify != null && !cs.share.isEmpty())
						throw new IllegalStateException("CacheState state error");

					// 先校验主权威与发送方会话活跃态，避免失权主或已吊销会话先返回 DeadLockFound 延迟止血
					if (!getLeaseCoordinator().isLeaderAuthorityValid()) {
						removeIfEmptyAndUnpersistedLocked(operationGlobal, cs);
						rpc.Result.state = StateInvalid;
						rpc.SendResultCode(GlobalNotLeader);
						if (ENABLE_PERF)
							getPerf().onAcquireEnd(rpc, StateModify);
						return;
					}
					if (sender.leaseState != LeaseState.ACTIVE) {
						removeIfEmptyAndUnpersistedLocked(operationGlobal, cs);
						rpc.Result.state = StateInvalid;
						rpc.SendResultCode(inactiveSessionErrorCode(getLeaseCoordinator(), sender));
						if (ENABLE_PERF)
							getPerf().onAcquireEnd(rpc, StateModify);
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
								if (ENABLE_PERF)
									getPerf().onAcquireEnd(rpc, StateModify);
								return;
							}
							break;
						case StateModify:
							if (cs.modify == sender || cs.share.containsKey(sender)) {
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

					cs.acquireStatePending = StateModify;
					ownsPending = true;
					serialIdGenerator.getAndIncrement();
				}

				var gKey = cs.globalKey;
				if (cs.modify != null || state.stage == 2) {
					if (state.stage != 2) {
						var holder = cs.modify;
						if (holder == sender) {
							boolean expired = false;
							long resCode;
							var coord = getLeaseCoordinator();
							sender.lock();
							try {
								long nowBoot = BootClock.bootTimeNanos();
								if (!coord.isLeaderAuthorityValid()) {
									resCode = GlobalNotLeader;
								} else if (sender.leaseState != LeaseState.ACTIVE || coord.isEpochRevokedLocal(sender.permissionEpoch)) {
									resCode = inactiveSessionErrorCode(coord, sender);
								} else if (reqSocket != null && sender.sessionId != reqSocket.getSessionId()) {
									resCode = BindConflict;
								} else if (sender.isExpired(nowBoot)) {
									expired = true;
									resCode = SessionRevoked;
								} else {
									sender.everGranted = true;
									sender.refreshActiveLocked(nowBoot);
									if (cs.setModify(sender, requestSeq))
										cs.dirty = true;
									resCode = AcquireModifyAlreadyIsModify;
								}
							} finally {
								sender.unlock();
							}
							finishPendingStateLocked(operationGlobal, cs);
							ownsPending = false;
							cs.lock.notifyAllWait();
							cs.lock.leave();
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
							finishPendingStateLocked(operationGlobal, cs);
							ownsPending = false;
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
								holder.setError(r.getSender());
								logger.warn("acquireModify: reduce timeout. so={}, time={}, arg={}",
										r.getSender(), r.getTimeout(), r.Argument);
								state.reduceResultState = StateReduceRpcTimeout;
							} else if (!GlobalCoordinatorConst.isReduceResultCodeSuccess(r.getResultCode())) {
								holder.setError(r.getSender());
								state.reduceResultState = StateReduceNetError;
							} else {
								int rs = r.Result.state;
								if (rs != StateInvalid && rs != StateReduceErrorFreshAcquire)
									holder.setError(r.getSender());
								state.reduceResultState = rs;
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
						finishPendingStateLocked(operationGlobal, cs);
						ownsPending = false;
						cs.lock.notifyAllWait();
						rpc.Result.state = StateInvalid;
						rpc.SendResultCode(AcquireModifyFailed);
						if (ENABLE_PERF)
							getPerf().onAcquireEnd(rpc, StateModify);
						return;
					}

					CacheHolder expiredHolder = null;
					CacheHolder expiredSender = null;
					long resultCode = 0;
					int resultState = StateInvalid;
					var coord = getLeaseCoordinator();
					var locked = lockTwoLeasesSorted(holder, sender);
					try {
						long nowBoot = BootClock.bootTimeNanos();
						if (!coord.isLeaderAuthorityValid()) {
							resultCode = GlobalNotLeader;
						} else if (holder.isLogicallyReleased()) {
							// 被降级方已在等待 Reduce 期间合法释放（CLOSED/REVOKED）：清空占位后允许评估授予 sender。
							cs.clearModify();
							cs.dirty = true;
							if (sender.leaseState != LeaseState.ACTIVE
									|| coord.isEpochRevokedLocal(sender.permissionEpoch)) {
								resultCode = inactiveSessionErrorCode(coord, sender);
							} else if (reqSocket != null && sender.sessionId != reqSocket.getSessionId()) {
								resultCode = BindConflict;
							} else if (sender.isExpired(nowBoot)) {
								expiredSender = sender;
								resultCode = SessionRevoked;
							} else {
								cs.setModify(sender, requestSeq);
								cs.dirty = true;
								sender.everGranted = true;
								sender.refreshActiveLocked(nowBoot);
								resultState = StateModify;
								resultCode = 0;
							}
						} else if (holder.leaseState != LeaseState.ACTIVE) {
							resultCode = AcquireModifyFailed;
						} else if (holder.isExpired(nowBoot)) {
							expiredHolder = holder;
							resultCode = AcquireModifyFailed;
						} else {
							// 先落实活跃 holder 已完成的降级结果，避免因 sender 断连/过期/吊销丢弃 holder 的真实释放导致锁表失步
							boolean holderReduced = false;
							switch (state.reduceResultState) {
							case StateInvalid:
								cs.clearModify();
								cs.dirty = true;
								holderReduced = true;
								break;
							case StateReduceErrorFreshAcquire:
								resultCode = StateReduceErrorFreshAcquire;
								break;
							default:
								// 发送失败与回调超时/异常/非法状态均已按对应连接调用 setErrorIfSession，此处不再无参置错以免污染重绑新连接。
								resultCode = AcquireModifyFailed;
								break;
							}
							if (holderReduced) {
								if (sender.leaseState != LeaseState.ACTIVE
										|| coord.isEpochRevokedLocal(sender.permissionEpoch)) {
									resultCode = inactiveSessionErrorCode(coord, sender);
								} else if (reqSocket != null && sender.sessionId != reqSocket.getSessionId()) {
									resultCode = BindConflict;
								} else if (sender.isExpired(nowBoot)) {
									expiredSender = sender;
									resultCode = SessionRevoked;
								} else {
									cs.setModify(sender, requestSeq);
									cs.dirty = true;
									sender.everGranted = true;
									sender.refreshActiveLocked(nowBoot);
									resultState = StateModify;
									resultCode = 0;
								}
							}
						}
					} finally {
						unlockLeases(locked);
					}

					finishPendingStateLocked(operationGlobal, cs);
					ownsPending = false;
					cs.lock.notifyAllWait();
					cs.lock.leave();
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
				// 预先检查 sender 是否已在 share 中，避免遇到 REVOKING 或 reduce 失败提前 break 后漏判 senderIsShare
				boolean senderIsShare = cs.share.containsKey(sender);
				if (senderIsShare)
					reduceSucceed.add(sender);
				for (var c : cs.share.keySet()) {
					if (c == sender)
						continue;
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
				var errorFreshAcquire = new OutObject<>(Boolean.FALSE);

				Action0 lastStage = () -> {
					boolean pendingOwned = true;
					try {
						var involved = new ArrayList<CacheHolder>(reduceSucceed.size() + 1);
						involved.add(sender);
						for (var it = reduceSucceed.iterator(); it.moveToNext(); )
							involved.add(it.value());

						CacheHolder expiredSender = null;
						long resultCode;
						int resultState = StateInvalid;
						var coord = getLeaseCoordinator();
						var locked = lockLeasesSorted(involved);
						try {
							long nowBoot = BootClock.bootTimeNanos();
							if (!coord.isLeaderAuthorityValid()) {
								resultCode = GlobalNotLeader;
							} else {
								// 先清理等待 Reduce 期间已逻辑释放（CLOSED/REVOKED）的旧 Share；REVOKING 仍保留占位。
								if (pruneReleasedHolders(cs))
									cs.dirty = true;
								// 仅在主权威有效时移除仍处于 ACTIVE 的其他已降级者；已冻结持有者（含 sender 自身）绝不提前摘除！
								for (var it = reduceSucceed.iterator(); it.moveToNext(); ) {
									var succeed = it.value();
									if (succeed != sender && succeed.leaseState == LeaseState.ACTIVE) {
										if (cs.share.remove(succeed) != null)
											cs.dirty = true;
									}
								}
								if (sender.leaseState != LeaseState.ACTIVE
										|| coord.isEpochRevokedLocal(sender.permissionEpoch)) {
									// 严禁移除已冻结 sender 在 cs.share 的占位，也不得复活已冻结/回收的申请者！
									resultCode = inactiveSessionErrorCode(coord, sender);
								} else if (reqSocket != null && sender.sessionId != reqSocket.getSessionId()) {
									resultCode = BindConflict;
								} else if (sender.isExpired(nowBoot)) {
									expiredSender = sender;
									resultCode = SessionRevoked;
								} else if (cs.share.isEmpty() || (cs.share.size() == 1 && cs.share.containsKey(sender))) {
									sender.everGranted = true;
									sender.refreshActiveLocked(nowBoot);
									cs.setModify(sender, requestSeq);
									cs.dirty = true;
									resultState = StateModify;
									resultCode = 0;
								} else {
									//noinspection DataFlowIssue
									resultCode = errorFreshAcquire.value ? StateReduceErrorFreshAcquire : AcquireModifyFailed;
								}
							}
						} finally {
							unlockLeases(locked);
						}

						finishPendingStateLocked(operationGlobal, cs);
						pendingOwned = false;
						cs.lock.notifyAllWait();
						cs.lock.leave();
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
					} catch (Throwable ex) {
						logger.error("AcquireModifyAsync.lastStage", ex);
						rpc.Result.state = StateInvalid;
						rpc.SendResultCode(AcquireException);
						if (ENABLE_PERF)
							getPerf().onAcquireEnd(rpc, StateModify);
					} finally {
						if (pendingOwned && cs.acquireStatePending == StateModify) {
							finishPendingStateLocked(operationGlobal, cs);
							cs.lock.notifyAllWait();
						}
					}
				};

				if (!cs.share.isEmpty() && (!senderIsShare || !reducePending.isEmpty())) {
					ownsPending = false;
					allReduceFuture.then(__ -> {
						var freshAcquire = false;
						try {
							for (var e : reducePending) {
								var cacheHolder = e.getKey();
								var reduce = e.getValue();
								if (reduce.isTimeout()) {
									cacheHolder.setError(reduce.getSender());
									logger.warn("reduce timeout {} AcquireState={} key={} arg={}",
											rpc.getSender(), StateModify, gKey, reduce.Argument);
								} else if (!GlobalCoordinatorConst.isReduceResultCodeSuccess(reduce.getResultCode())) {
									cacheHolder.setError(reduce.getSender());
								} else {
									switch (reduce.Result.state) {
									case StateInvalid:
										reduceSucceed.add(cacheHolder);
										break;
									case StateReduceErrorFreshAcquire:
										freshAcquire = true;
										break;
									default:
										cacheHolder.setError(reduce.getSender());
										logger.error("Reduce result state={}", reduce.Result.state);
										break;
									}
								}
							}
						} catch (Throwable ex) {
							logger.error("AcquireModifyAsync.allReduceFuture key={}", gKey, ex);
						} finally {
							errorFreshAcquire.value = freshAcquire;
							cs.lock.enter(lastStage);
						}
					});
				} else {
					ownsPending = false;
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
					finishPendingStateLocked(operationGlobal, cs);
					cs.lock.notifyAllWait();
				}
			}
		});
	}

	/**
	 * 公共存储门控（须在持有 {@code cs.lock} 时调用）：
	 * 统一处理已摘除重试、LRU miss 异步单飞加载、驱逐中等待、加载异常清理与空闲态惰性清理死会话。
	 */
	private static int prepareStoreStateLocked(GlobalStateStore store, CacheState cs, Runnable retryOnRemoved) {
		if (cs.ioState == IO_REMOVED || cs.acquireStatePending == StateRemoved) {
			cs.lock.leave();
			retryOnRemoved.run();
			return STORE_DEFERRED;
		}
		if (cs.ioState == IO_LOADING) {
			if (!cs.loadDispatched) {
				cs.loadDispatched = true;
				store.loadAsync(cs);
			}
			cs.lock.leaveAndWaitNotify();
			return STORE_DEFERRED;
		}
		if (cs.ioState == IO_EVICTING) {
			cs.lock.leaveAndWaitNotify();
			return STORE_DEFERRED;
		}
		if (cs.loadError != null) {
			if (cs.acquireStatePending == StateInvalid && !cs.lock.hasWaiters()
					&& cs.modify == null && cs.share.isEmpty() && !cs.persistedInDb) {
				cs.ioState = IO_REMOVED;
				cs.acquireStatePending = StateRemoved;
				store.remove(cs.globalKey, cs);
			}
			return STORE_LOAD_FAILED;
		}
		if (cs.acquireStatePending == StateInvalid && pruneReleasedHolders(cs) && cs.persistedInDb)
			cs.dirty = true;
		return STORE_READY;
	}

	/** 结束当前 pending 状态：仅当未曾落盘且变空时立即从内存摘除；曾落盘的空条目留在内存标 dirty 待异步删盘，防幽灵复活。 */
	private static void finishPendingStateLocked(GlobalStateStore store, CacheState cs) {
		if (cs.modify == null && cs.share.isEmpty() && !cs.persistedInDb) {
			cs.ioState = IO_REMOVED;
			cs.acquireStatePending = StateRemoved;
			store.remove(cs.globalKey, cs);
		} else {
			cs.acquireStatePending = StateInvalid;
		}
	}

	/** 非 pending 退出路径清理空且未落盘的占位条目。 */
	private static boolean removeIfEmptyAndUnpersistedLocked(GlobalStateStore store, CacheState cs) {
		if (cs.acquireStatePending == StateInvalid && cs.modify == null && cs.share.isEmpty() && !cs.persistedInDb) {
			cs.ioState = IO_REMOVED;
			cs.acquireStatePending = StateRemoved;
			store.remove(cs.globalKey, cs);
			return true;
		}
		return false;
	}

	/**
	 * 惰性清理已逻辑释放（CLOSED/REVOKED）的持有者；REVOKING（墓碑未落库/未过安全窗）绝不清理。
	 * 须在持有 {@code cs.lock} 时调用。
	 */
	static boolean pruneReleasedHolders(CacheState cs) {
		boolean pruned = false;
		if (cs.modify != null && cs.modify.isLogicallyReleased()) {
			cs.clearModify();
			pruned = true;
		}
		if (!cs.share.isEmpty()) {
			ArrayList<CacheHolder> released = null;
			for (var h : cs.share.keySet()) {
				if (h.isLogicallyReleased()) {
					if (released == null)
						released = new ArrayList<>();
					released.add(h);
				}
			}
			if (released != null) {
				for (var h : released)
					cs.share.remove(h);
				pruned = true;
			}
		}
		return pruned;
	}

	/** 包级测试观测辅助：穿透内存 LRU 与 RocksDB 查询指定会话对某 key 的有效状态（已逻辑释放视为 StateInvalid）。 */
	int getKeyStateForTest(Object holderObj, Binary key) {
		if (!(holderObj instanceof CacheHolder holder))
			return StateInvalid;
		return getGlobal().inspectKeyStateForTest(holder, key);
	}

	/** 包级测试观测辅助：查询某 key 当前的 acquireStatePending（已落盘不在内存的条目必为 StateInvalid）。 */
	int getPendingStateForTest(Binary key) {
		var cs = getGlobal().getIfPresent(key);
		if (cs == null)
			return StateInvalid;
		var observed = new java.util.concurrent.CompletableFuture<Integer>();
		cs.lock.enter(() -> observed.complete(cs.ioState == IO_REMOVED ? StateInvalid : cs.acquireStatePending));
		return observed.join();
	}

	private CacheState newCacheState(Binary gKey) {
		//noinspection DataFlowIssue
		return new CacheState(gKey, useSyncLock ? new InlineAsyncLock() : new AsyncLock(lockExecutor));
	}

	enum LeaseState {
		ACTIVE,
		CLOSED,
		REVOKING,
		REVOKED
	}

	static final class CacheState {
		final Binary globalKey;
		final IdentityHashMap<CacheHolder, Long> share = new IdentityHashMap<>();
		final AbstractAsyncLock lock;
		@Nullable CacheHolder modify;
		long modifyGrantSeq;
		int acquireStatePending = StateInvalid;
		byte ioState = IO_READY;
		boolean persistedInDb;
		boolean dirty;
		boolean loadDispatched;
		@Nullable Throwable loadError;
		volatile long lastAccessTick;

		public CacheState(Binary gKey, AbstractAsyncLock lock) {
			globalKey = gKey;
			this.lock = lock;
		}

		long lastGrantSeq(CacheHolder sender) {
			if (modify == sender)
				return modifyGrantSeq;
			Long seq = share.get(sender);
			return seq != null ? seq : 0L;
		}

		boolean setModify(CacheHolder sender, long reqSeq) {
			long prev = lastGrantSeq(sender);
			long next = Math.max(prev, reqSeq);
			boolean removedShare = share.remove(sender) != null;
			boolean changed = modify != sender || modifyGrantSeq != next || removedShare;
			modify = sender;
			modifyGrantSeq = next;
			return changed;
		}

		void clearModify() {
			modify = null;
			modifyGrantSeq = 0L;
		}

		boolean putShare(CacheHolder sender, long reqSeq) {
			long prev = lastGrantSeq(sender);
			long next = Math.max(prev, reqSeq);
			Long old = share.put(sender, next);
			return old == null || old != next;
		}

		void demoteModifyToShare(CacheHolder holder) {
			long seq = modifyGrantSeq;
			modify = null;
			modifyGrantSeq = 0L;
			Long old = share.get(holder);
			share.put(holder, old != null ? Math.max(old, seq) : seq);
		}

		int getSenderCacheState(CacheHolder sender) {
			if (modify == sender)
				return StateModify;
			if (share.containsKey(sender))
				return StateShare;
			return StateInvalid;
		}

		@Override
		public String toString() {
			StringBuilder sb = new StringBuilder();
			ByteBuffer.BuildString(sb, share.keySet());
			return String.format("(P%d IO%d M%s S%s)", acquireStatePending, ioState, modify, sb);
		}
	}

	/** 不可复用会话租约实体（SessionLease）：每个 (serverId, instanceId, permissionEpoch) 对应独立对象实例。 */
	static final class CacheHolder extends ReentrantLock implements GlobalSessionManager.SessionHandle {
		private static final AtomicLongFieldUpdater<CacheHolder> generationUpdater =
				AtomicLongFieldUpdater.newUpdater(CacheHolder.class, "generation");
		private final GlobalCoordinatorServer owner;
		final int serverId;
		final long instanceId;
		final long permissionEpoch;
		final long globalTerm;
		final int globalCoordinatorHashIndex;

		volatile long sessionId;
		volatile LeaseState leaseState = LeaseState.ACTIVE;
		volatile boolean everGranted;
		volatile boolean reclaimPending;
		private final GlobalSessionManager.ReclaimProgress reclaimProgress = new GlobalSessionManager.ReclaimProgress();

		@Override
		public GlobalSessionManager.ReclaimProgress reclaimProgress() {
			return reclaimProgress;
		}
		private volatile long activeBootNanos = BootClock.bootTimeNanos();
		private volatile long lastErrorTime;
		private volatile boolean debugMode;
		private volatile long generation;
		// 仅在持有本会话锁时递增：在首个入口按 TCP 到达序定序，防止旧释放撤销同一连接上更晚的授权。
		private long acquireSeq;

		CacheHolder(GlobalCoordinatorServer owner, int serverId, long instanceId,
					long permissionEpoch, long globalTerm, int globalCoordinatorHashIndex) {
			this.owner = owner;
			this.serverId = serverId;
			this.instanceId = instanceId;
			this.permissionEpoch = permissionEpoch;
			this.globalTerm = globalTerm;
			this.globalCoordinatorHashIndex = globalCoordinatorHashIndex;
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
		public long globalTerm() {
			return globalTerm;
		}

		@Override
		public int hashIndex() {
			return globalCoordinatorHashIndex;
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
			return leaseState == LeaseState.CLOSED;
		}

		boolean isLogicallyReleased() {
			var s = leaseState;
			return s == LeaseState.CLOSED || s == LeaseState.REVOKED;
		}

		@Override
		public void markRevokingLocked() {
			leaseState = LeaseState.REVOKING;
		}

		@Override
		public void markRevokedLocked() {
			leaseState = LeaseState.REVOKED;
			owner.unregisterSessionEpoch(this);
		}

		@Override
		public void markClosedLocked() {
			leaseState = LeaseState.CLOSED;
			owner.unregisterSessionEpoch(this);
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
		public void refreshActiveLocked(long nowBootNanos) {
			if (nowBootNanos > activeBootNanos)
				activeBootNanos = nowBootNanos;
		}

		@Override
		public boolean isExpired(long nowBootNanos) {
			if (debugMode && GlobalLeaseCoordinator.isUnsafeDebugLeaseDisabled())
				return false;
			return nowBootNanos - activeBootNanos > owner.getLeaseCoordinator().getGlobalReclaimTimeoutNanos();
		}

		@Override
		public void setDebugMode(boolean debugMode) {
			this.debugMode = debugMode;
		}

		@Override
		public boolean bindInitialSocket(AsyncSocket newSocket) {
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

		@Override
		public boolean tryRebindSocketLocked(AsyncSocket newSocket, int hashIndex) {
			if (!owner.open || newSocket.isClosed() || newSocket.getUserState() != null || leaseState != LeaseState.ACTIVE)
				return false;
			if (this.globalCoordinatorHashIndex != hashIndex)
				return false;
			var existing = owner.getServer().GetSocket(sessionId);
			if (existing != null && existing != newSocket) {
				// 范式 D ReLogin 已校验 permissionEpoch 与 instanceId 双重匹配，允许替换同主半开旧连接避免 BindConflict 死循环
				if (permissionEpoch <= 0 || instanceId == 0)
					return false;
				existing.setUserState(null);
				existing.close(null);
			}
			generationUpdater.incrementAndGet(this);
			sessionId = newSocket.getSessionId();
			newSocket.setUserState(this);
			if (newSocket.isClosed()) {
				newSocket.setUserState(null);
				sessionId = 0;
				return false;
			}
			lastErrorTime = 0L;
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

		@Override
		public void kickLocked() {
			generationUpdater.incrementAndGet(this);
			var peer = owner.getServer().GetSocket(sessionId);
			if (peer != null && peer.getUserState() == this) {
				peer.setUserState(null);
				peer.close(kickException);
			}
			sessionId = 0;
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

		// 在会话锁内校验当前 sessionId，彻底消除与 tryRebindSocketLocked 清零 lastErrorTime 的 TOCTOU 窗口。
		void setErrorIfSession(long expectedSessionId) {
			lock();
			try {
				if (sessionId != expectedSessionId)
					return;
				setError();
			} finally {
				unlock();
			}
		}

		// 旧连接的异步 OnSocketDisposed/超时回调不得污染已通过 ReLogin 重绑的健康新连接。
		void setError(@Nullable AsyncSocket failedSocket) {
			if (failedSocket == null)
				return;
			setErrorIfSession(failedSocket.getSessionId());
		}

		@Nullable Reduce reduceWaitLater(Binary gkey, long fresh,
										 ProtocolHandle<Rpc<BGlobalKeyState, BGlobalKeyState>> handle) {
			Reduce reduce = null;
			long targetSid = sessionId;
			try {
				if (leaseState != LeaseState.ACTIVE)
					return null;
				long last = lastErrorTime;
				if (last != 0L && BootClock.bootTimeMillis() - last < owner.getAchillesHeelConfig().globalForbidPeriod)
					return null;
				AsyncSocket peer = owner.getServer().GetSocket(targetSid);
				if (peer != null) {
					// 刻意统一发送 StateInvalid（即使请求方申请的是 StateShare）：
					// Zeze 事务读改写总是先 TableX.load(StateShare) 再提交升级 StateModify；
					// 若降为 StateShare，跨服写迁移将触发两次 Reduce RTT 并增加升级死锁重做。
					reduce = new Reduce(gkey, StateInvalid);
					reduce.setResultCode(fresh);
					if (ENABLE_PERF)
						owner.getPerf().onReduceBegin(reduce);
					if (reduce.Send(peer, handle, owner.getAchillesHeelConfig().reduceTimeout))
						return reduce;
					if (ENABLE_PERF)
						owner.getPerf().onReduceCancel(reduce);
				}
				logger.warn("Send Reduce failed. SessionId={}, peer={}, gkey={}", targetSid, peer, gkey);
			} catch (Throwable ex) {
				if (ENABLE_PERF && reduce != null)
					owner.getPerf().onReduceCancel(reduce);
				logger.error("ReduceWaitLater Exception {}", gkey, ex);
			}
			setErrorIfSession(targetSid);
			return null;
		}
	}

	private static final class ServerService extends Service {
		private volatile boolean accepting;

		ServerService(@Nullable Config config) {
			super("GlobalCoordinator", config);
		}

		@Override
		public void OnSocketAccept(AsyncSocket so) throws Exception {
			if (!accepting) {
				so.close();
				return;
			}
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
		String cliDeployId = null;
		Integer cliShardIndex = null;
		Integer cliShardCount = null;
		String cliTopology = null;
		Integer cliCacheCapacity = null;
		String cliSpillDir = null;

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
			case "-cacheCapacity":
				cliCacheCapacity = requireInt(args, ++i, "-cacheCapacity");
				break;
			case "-spillDir":
				cliSpillDir = requireValue(args, ++i, "-spillDir");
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
			var server = new GlobalCoordinatorServer(taskPool);
			server.setCliShardOverrides(cliDeployId, cliShardIndex, cliShardCount, cliTopology);
			if (cliCacheCapacity != null)
				server.setCacheCapacity(cliCacheCapacity);
			if (cliSpillDir != null)
				server.setSpillRocksDbPath(cliSpillDir);
			server.start(address, port);
			synchronized (Thread.currentThread()) {
				Thread.currentThread().wait();
			}
		} else if (raftName.equals("RunAllNodes")) {
			logger.info("Start Raft=RunAllNodes");
			//noinspection unused
			try (var GlobalRaft1 = GlobalCoordinatorWithRaft.createWithOverrides(
						"127.0.0.1:5556", RaftConfig.load(raftConf), null, cliDeployId, cliShardIndex, cliShardCount, cliCacheCapacity);
				 var GlobalRaft2 = GlobalCoordinatorWithRaft.createWithOverrides(
						"127.0.0.1:5557", RaftConfig.load(raftConf), null, cliDeployId, cliShardIndex, cliShardCount, cliCacheCapacity);
				 var GlobalRaft3 = GlobalCoordinatorWithRaft.createWithOverrides(
						"127.0.0.1:5558", RaftConfig.load(raftConf), null, cliDeployId, cliShardIndex, cliShardCount, cliCacheCapacity)) {
				synchronized (Thread.currentThread()) {
					Thread.currentThread().wait();
				}
			}
		} else {
			logger.info("Start Raft={},{}", raftName, raftConf);
			//noinspection unused
			try (var GlobalRaft = GlobalCoordinatorWithRaft.createWithOverrides(
						raftName, RaftConfig.load(raftConf), null, cliDeployId, cliShardIndex, cliShardCount, cliCacheCapacity)) {
				synchronized (Thread.currentThread()) {
					Thread.currentThread().wait();
				}
			}
		}
	}
}
