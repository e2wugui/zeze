package Zeze.Services;

import java.io.Closeable;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicLongFieldUpdater;
import java.util.concurrent.locks.ReentrantLock;
import Zeze.Builtin.GlobalCoordinatorWithRaft.Acquire;
import Zeze.Builtin.GlobalCoordinatorWithRaft.BCacheState;
import Zeze.Builtin.GlobalCoordinatorWithRaft.BGlobalDeployment;
import Zeze.Builtin.GlobalCoordinatorWithRaft.BReduceParam;
import Zeze.Builtin.GlobalCoordinatorWithRaft.BSessionLease;
import Zeze.Builtin.GlobalCoordinatorWithRaft.Cleanup;
import Zeze.Builtin.GlobalCoordinatorWithRaft.KeepAlive;
import Zeze.Builtin.GlobalCoordinatorWithRaft.Login;
import Zeze.Builtin.GlobalCoordinatorWithRaft.NormalClose;
import Zeze.Builtin.GlobalCoordinatorWithRaft.ReLogin;
import Zeze.Builtin.GlobalCoordinatorWithRaft.Reduce;
import Zeze.Config;
import Zeze.Net.AsyncSocket;
import Zeze.Net.Binary;
import Zeze.Net.ProtocolHandle;
import Zeze.Net.Rpc;
import Zeze.Net.RpcTimeoutException;
import Zeze.Raft.RaftConfig;
import Zeze.Raft.RocksRaft.PessimismLock;
import Zeze.Raft.RocksRaft.Procedure;
import Zeze.Raft.RocksRaft.Record;
import Zeze.Raft.RocksRaft.Rocks;
import Zeze.Raft.RocksRaft.RocksMode;
import Zeze.Raft.RocksRaft.Table;
import Zeze.Raft.RocksRaft.Transaction;
import Zeze.Transaction.Database;
import Zeze.Util.BootClock;
import Zeze.Util.DaemonTimer;
import Zeze.Util.Id128;
import Zeze.Util.IdentityHashSet;
import Zeze.Util.KV;
import Zeze.Util.LongConcurrentHashMap;
import Zeze.Util.OutInt;
import Zeze.Util.Task;
import Zeze.Util.TaskSpec;
import Zeze.Util.ZezeCounter;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.apache.logging.log4j.core.LoggerContext;
import org.jspecify.annotations.Nullable;
import org.rocksdb.ReadOptions;

/**
 * Raft 版全局缓存管理器服务器（范式 D · global-direct）：
 * <ul>
 *     <li>全局锁所有权（{@code Global}，按不可复用 {@code permissionEpoch} 记录）与会话租约（{@code SessionLease}）
 *     经 rocks-raft 共识复制持久化，切主无需 RECLAIM 重建锁表；</li>
 *     <li>每个 {@code Login} 分配不可复用 {@code CacheHolder} 与全局单调 {@code permissionEpoch}；</li>
 *     <li>NormalClose、超时吊销与 Login 顶替均通过更新 {@code SessionLease} 完成 O(1) 单次 Raft 提交逻辑释放，
 *     不再维护 {@code Session#<serverId>} 倒排表；后台低优先级清扫回收已终结会话的冷锁记录；</li>
 *     <li>超时或顶替回收前严格先经 {@link GlobalLeaseCoordinator#revokeSyncForRaft(long, long)} D-Direct 写库
 *     {@code _ZezeLeaseFence_ = STATE_REVOKED}（fail-closed），落库成功后才推进 {@code SessionLease} 逻辑释放。</li>
 * </ul>
 */
public class GlobalCoordinatorWithRaft
		extends AbstractGlobalCoordinatorWithRaft implements Closeable, GlobalCoordinatorConst {
	final ReentrantLock sessionScanLock = new ReentrantLock();

	static {
		var level = Level.toLevel(System.getProperty("logLevel"), Level.INFO);
		((LoggerContext)LogManager.getContext(false)).getConfiguration().getRootLogger().setLevel(level);
	}

	private static final boolean ENABLE_PERF = true;
	private static final Logger logger = LogManager.getLogger(GlobalCoordinatorWithRaft.class);
	private static final boolean isDebugEnabled = logger.isDebugEnabled();
	public static final int GlobalSerialIdAtomicLongIndex = 0;

	static final int LEASE_STATE_ACTIVE = 1;
	static final int LEASE_STATE_REVOKED = 2;
	static final int LEASE_STATE_CLOSED = 3;

	enum LeaseState {
		ACTIVE,
		CLOSING,
		CLOSED,
		REVOKING,
		REVOKED
	}

	private final Rocks rocks;
	private final GlobalLocks locks = new GlobalLocks();
	private final Zeze.Raft.RocksRaft.TableTemplate<Binary, BCacheState> globalTemplate;
	private final Table<Binary, BCacheState> globalStates;
	private final Table<Integer, BSessionLease> sessionLeases;
	private final Table<Integer, BGlobalDeployment> deployments;
	private final AtomicBoolean preparingLeadership = new AtomicBoolean();
	private volatile long rejectedDeploymentTerm;
	// 活跃会话表：仅索引每个 serverId 当前 ACTIVE 的不可复用 CacheHolder
	private final LongConcurrentHashMap<CacheHolder> sessions = new LongConcurrentHashMap<>();
	// 按不可复用 permissionEpoch 索引的会话表：保留本任期 ACTIVE 与 REVOKING，仅在 CLOSED/REVOKED 后注销
	private final LongConcurrentHashMap<CacheHolder> sessionsByEpoch = new LongConcurrentHashMap<>();
	private static final class ServerSlotLock extends ReentrantLock implements PessimismLock {
	}
	private final ServerSlotLock[] serverSlotLocks = new ServerSlotLock[256];
	// 专用于在途吊销互斥（已过期 / 有死亡证明 / 已吊销）：期间禁止放权与续租，并维持 SessionRevoked 语义
	private final Set<Long> inFlightRevokes = ConcurrentHashMap.newKeySet();
	// 专用于优雅关停与空会话干净替换互斥（NormalClose / sameEmptyRetry）：拒绝并发续租与放权，但返回 NormalCloseUnbindFail/BindConflict，绝不误发 SessionRevoked 污点客户端
	private final Set<Long> inFlightCloses = ConcurrentHashMap.newKeySet();
	private final Object inFlightTerminalLock = new Object();

	private boolean tryClaimInFlightRevoke(long epoch) {
		if (epoch <= 0L)
			return true;
		synchronized (inFlightTerminalLock) {
			if (inFlightCloses.contains(epoch) || inFlightRevokes.contains(epoch))
				return false;
			inFlightRevokes.add(epoch);
			return true;
		}
	}

	private boolean tryClaimInFlightClose(long epoch) {
		if (epoch <= 0L)
			return true;
		synchronized (inFlightTerminalLock) {
			if (inFlightRevokes.contains(epoch) || inFlightCloses.contains(epoch))
				return false;
			inFlightCloses.add(epoch);
			return true;
		}
	}

	private void releaseInFlightRevoke(long epoch) {
		if (epoch <= 0L)
			return;
		synchronized (inFlightTerminalLock) {
			inFlightRevokes.remove(epoch);
		}
	}

	private void releaseInFlightClose(long epoch) {
		if (epoch <= 0L)
			return;
		synchronized (inFlightTerminalLock) {
			inFlightCloses.remove(epoch);
		}
	}

	private boolean isInFlightTerminal(long epoch) {
		return epoch > 0L && (inFlightRevokes.contains(epoch) || inFlightCloses.contains(epoch));
	}

	private final GlobalConfig globalConfig = new GlobalConfig();
	private final AchillesHeelConfig achillesHeelConfig;
	private final GlobalLeaseCoordinator leaseCoordinator;
	private final DaemonTimer achillesHeelDaemonTimer;
	// 停机标记：daemon 在模块锁内首查，置位后立即退出不再触碰 rocks
	private volatile boolean closed;
	private final GlobalCoordinatorPerf perf;
	private final AtomicLong serialId = new AtomicLong();
	private final AtomicLong retiredEpochCount = new AtomicLong();
	private final AtomicLong lastSweptRetiredCount = new AtomicLong();
	private final AtomicLong lastSweepBootNanos = new AtomicLong(BootClock.bootTimeNanos());
	private final AtomicLong sweptDeadKeysCount = new AtomicLong();
	private final AtomicBoolean deadKeySweeping = new AtomicBoolean();
	private static final long SWEEP_TIME_FALLBACK_NANOS = TimeUnit.SECONDS.toNanos(60);

	record Leadership(long term, long readyNanos) {
		boolean reconnectWindowElapsed(long currentTerm, long nowNanos, long timeoutMillis) {
			return term == currentTerm && nowNanos - readyNanos > TimeUnit.MILLISECONDS.toNanos(timeoutMillis);
		}
	}

	private volatile @Nullable Leadership leadership;
	private volatile long activeLeaderTerm;
	// 切主门禁：仅当本任期已从 SessionLease 完成 sessions + sessionsByEpoch 重建后才等于 activeLeaderTerm
	private volatile long sessionsRebuiltTerm;
	private volatile boolean warnedStorageNull;
	// 登录日志可能在 UNKNOWN 返回后才应用，不能等到下一轮历史记录巡检才恢复。
	private final Set<Integer> pendingLoginChecks = ConcurrentHashMap.newKeySet();
	private static final long SESSION_SCAN_INTERVAL_NANOS = TimeUnit.SECONDS.toNanos(60);
	private static final int SESSION_SCAN_PAGE_SIZE = 256;
	// 仅守护线程在模块锁内推进。切换任期后丢弃旧游标。
	private long sessionScanTerm;
	private long lastSessionScanNanos;
	private byte @Nullable [] sessionScanCursor;

	public GlobalConfig getGlobalConfig() {
		return globalConfig;
	}

	/** 动态调整 Global 表内存 LRU 上限（<=0 表示无上限），同步更新 TableTemplate 与已打开表避免被热路径覆写。 */
	public void setCacheCapacity(int cacheCapacity) {
		globalConfig.cacheCapacity = cacheCapacity;
		int effCap = Math.max(0, cacheCapacity);
		globalTemplate.setCacheCapacity(effCap);
		globalStates.setCacheCapacity(effCap);
	}

	public GlobalLeaseCoordinator getLeaseCoordinator() {
		return leaseCoordinator;
	}

	public GlobalCoordinatorWithRaft(String raftName) throws Exception {
		this(raftName, null, null, null, null, null, null, null, 0, 0, 0);
	}

	public GlobalCoordinatorWithRaft(String raftName, @Nullable RaftConfig raftConf) throws Exception {
		this(raftName, raftConf, null, null, null, null, null, null, 0, 0, 0);
	}

	public GlobalCoordinatorWithRaft(String raftName, @Nullable RaftConfig raftConf, @Nullable Config config) throws Exception {
		this(raftName, raftConf, config, null, null, null, null, null, 0, 0, 0);
	}

	static GlobalCoordinatorWithRaft createWithOverrides(
			String raftName, @Nullable RaftConfig raftConf, @Nullable Config config,
			@Nullable String deploymentIdOverride, @Nullable Integer shardIndexOverride,
			@Nullable Integer shardCountOverride) throws Exception {
		return createWithOverrides(raftName, raftConf, config,
				deploymentIdOverride, shardIndexOverride, shardCountOverride, null);
	}

	static GlobalCoordinatorWithRaft createWithOverrides(
			String raftName, @Nullable RaftConfig raftConf, @Nullable Config config,
			@Nullable String deploymentIdOverride, @Nullable Integer shardIndexOverride,
			@Nullable Integer shardCountOverride, @Nullable Integer cacheCapacityOverride) throws Exception {
		return new GlobalCoordinatorWithRaft(
				raftName, raftConf, config, null, null,
				deploymentIdOverride, shardIndexOverride, shardCountOverride, 0, 0, 0, cacheCapacityOverride);
	}

	public GlobalCoordinatorWithRaft(
			String raftName,
			@Nullable RaftConfig raftConf,
			@Nullable Config config,
			@Nullable LeaseControlPlane injectedControlPlane,
			@Nullable Collection<Database> injectedFenceDatabases,
			String deploymentId,
			int shardIndex,
			int shardCount,
			int leaseDurationMs,
			int globalReclaimTimeoutMs,
			int fenceSlotCount) throws Exception {
		this(raftName, raftConf, config, injectedControlPlane, injectedFenceDatabases,
				deploymentId, Integer.valueOf(shardIndex), Integer.valueOf(shardCount),
				leaseDurationMs, globalReclaimTimeoutMs, fenceSlotCount, null);
	}

	// 目录格式覆盖 Global 表、增量日志和快照，必须在 Rocks 构造触发恢复之前校验。
	private static final String STORAGE_FORMAT = "global-epoch-grant-v1";

	static void checkStorageFormat(Path home) throws IOException {
		Files.createDirectories(home);
		var marker = home.resolve("global.format");
		if (Files.exists(marker)) {
			if (!STORAGE_FORMAT.equals(Files.readString(marker)))
				throw new IOException("Unsupported Raft GlobalCoordinator storage format in " + home);
			return;
		}
		try (var entries = Files.list(home)) {
			if (entries.findAny().isPresent())
				throw new IOException("Unversioned Raft GlobalCoordinator storage in " + home + ", use a fresh DbHome");
		}
		Files.writeString(marker, STORAGE_FORMAT, StandardOpenOption.CREATE_NEW);
	}

	private GlobalCoordinatorWithRaft(
			String raftName,
			@Nullable RaftConfig raftConf,
			@Nullable Config config,
			@Nullable LeaseControlPlane injectedControlPlane,
			@Nullable Collection<Database> injectedFenceDatabases,
			@Nullable String deploymentId,
			@Nullable Integer shardIndexOverride,
			@Nullable Integer shardCountOverride,
			int leaseDurationMs,
			int globalReclaimTimeoutMs,
			int fenceSlotCount) throws Exception {
		this(raftName, raftConf, config, injectedControlPlane, injectedFenceDatabases,
				deploymentId, shardIndexOverride, shardCountOverride,
				leaseDurationMs, globalReclaimTimeoutMs, fenceSlotCount, null);
	}

	private GlobalCoordinatorWithRaft(
			String raftName,
			@Nullable RaftConfig raftConf,
			@Nullable Config config,
			@Nullable LeaseControlPlane injectedControlPlane,
			@Nullable Collection<Database> injectedFenceDatabases,
			@Nullable String deploymentId,
			@Nullable Integer shardIndexOverride,
			@Nullable Integer shardCountOverride,
			int leaseDurationMs,
			int globalReclaimTimeoutMs,
			int fenceSlotCount,
			@Nullable Integer cacheCapacityOverride) throws Exception {
		for (int i = 0; i < serverSlotLocks.length; i++)
			serverSlotLocks[i] = new ServerSlotLock();

		if (config == null)
			config = Config.load();
		config.parseCustomize(this.globalConfig);
		if (cacheCapacityOverride != null)
			this.globalConfig.cacheCapacity = cacheCapacityOverride;
		achillesHeelConfig = new AchillesHeelConfig(globalConfig.maxNetPing,
				globalConfig.serverProcessTime, globalConfig.serverReleaseTimeout);

		var effDeployId = (deploymentId != null && !deploymentId.isEmpty()) ? deploymentId
				: (!globalConfig.deploymentId.isEmpty() ? globalConfig.deploymentId : config.getName());
		int effShardIndex = shardIndexOverride != null ? shardIndexOverride : globalConfig.shardIndex;
		int effShardCount = shardCountOverride != null ? shardCountOverride : globalConfig.shardCount;
		int effLeaseMs = leaseDurationMs > 0 ? leaseDurationMs : globalConfig.leaseDurationMs;
		int effReclaimMs = globalReclaimTimeoutMs > 0 ? globalReclaimTimeoutMs : globalConfig.globalReclaimTimeoutMs;
		int effSlots = fenceSlotCount > 0 ? fenceSlotCount : globalConfig.fenceSlotCount;
		if (raftConf == null)
			raftConf = RaftConfig.load();
		checkStorageFormat(Path.of(raftConf.resolveDbHome(raftName)));
		leaseCoordinator = GlobalLeaseCoordinator.openForRaft(
				config, injectedControlPlane, injectedFenceDatabases,
				effDeployId, effShardIndex, effShardCount, effLeaseMs, effReclaimMs, effSlots);

		var storageOpts = new Rocks.StorageOptions(
				globalConfig.rocksDbBlockCacheMb, globalConfig.rocksDbWriteBufferMb, true);
		try {
			rocks = new Rocks(raftName, RocksMode.Pessimism, raftConf, config, storageOpts);
		} catch (Throwable e) {
			leaseCoordinator.close();
			throw e;
		}

		GlobalCoordinatorPerf createdPerf = null;
		DaemonTimer createdTimer = null;
		try {
			RegisterRocksTables(rocks);
			RegisterProtocols(rocks.requireRaft().getServer());
			// Acquire 携带可变租约/锁所有权，禁止 Raft.Server 绕过会话门禁提前重放历史成功存根；
			// 已应用存根由 ProcessAcquireRequest 在通过全部会话/任期/锁校验后按实时状态拦截。
			rocks.requireRaft().getServer().disableEarlyAppliedReplay(Acquire.TypeId_);

			var gTemplate = rocks.<Binary, BCacheState>getTableTemplate("Global");
			if (gTemplate == null)
				throw new IllegalStateException("Table template 'Global' not registered");
			gTemplate.setCacheCapacity(Math.max(0, globalConfig.cacheCapacity));
			gTemplate.setLruTryRemoveCallback(this::globalLruTryRemove);
			globalTemplate = gTemplate;
			globalStates = gTemplate.openTable(0);

			var sessionLeaseTemplate = rocks.<Integer, BSessionLease>getTableTemplate("SessionLease");
			if (sessionLeaseTemplate == null)
				throw new IllegalStateException("Table template 'SessionLease' not registered");
			sessionLeases = sessionLeaseTemplate.openTable(0);
			var deploymentTemplate = rocks.<Integer, BGlobalDeployment>getTableTemplate("GlobalDeployment");
			if (deploymentTemplate == null)
				throw new IllegalStateException("Table template 'GlobalDeployment' not registered");
			deployments = deploymentTemplate.openTable(0);
			var local = deployments.selectDirty(0);
			if (local != null && !matchesDeployment(local))
				throw new IllegalStateException("Raft GlobalCoordinator deployment mismatch in DbHome: " + local);

			var raft = rocks.requireRaft();
			// 根据 GlobalCoordinator 读租约上限向 Raft 注入心跳间隔提示，防止低裕度配置下空闲健康 Leader 周期性失鲜返回 RaftRetry
			raft.setQuorumLeaseMaxAgeHintMs(TimeUnit.NANOSECONDS.toMillis(raftQuorumLeaseMaxAgeNanos(raft)));
			leaseCoordinator.setLiveActiveEpochsSupplier(this::snapshotAuthoritativeActiveEpochs);
			raft.setOnStepDown(() -> {
				long prevTerm = activeLeaderTerm;
				activeLeaderTerm = -1L;
				sessionsRebuiltTerm = 0L;
				if (prevTerm > 0)
					leaseCoordinator.onRaftStepDown(prevTerm);
				try {
					Task.executeInDbIoPool(this::freezeAndKickAllSessionsOnStepDown);
				} catch (Throwable ex) {
					logger.warn("submit freezeAndKickAllSessionsOnStepDown failed", ex);
				}
			});
			raft.setOnLeaderReady(() -> {
				long readyTerm = raft.getLogSequence().getTerm();
				activeLeaderTerm = readyTerm;
				prepareLeadership(readyTerm);
			});

			ZezeCounter.tryInit();

			createdPerf = new GlobalCoordinatorPerf(raftName, serialId);
			createdTimer = new DaemonTimer("GlobalCoordinatorWithRaft.AchillesHeelDaemon", 500,
					this::achillesHeelDaemon);
			perf = createdPerf;
			achillesHeelDaemonTimer = createdTimer;

			rocks.getRaft().getServer().start();
			createdTimer.start();
		} catch (Throwable e) {
			try {
				closed = true;
				leaseCoordinator.close();
				if (createdTimer != null)
					createdTimer.stop();
				if (createdPerf != null)
					createdPerf.close();
				rocks.close();
			} catch (Throwable cleanupError) {
				e.addSuppressed(cleanupError);
			}
			throw e;
		}
	}

	private boolean matchesDeployment(BGlobalDeployment metadata) {
		return leaseCoordinator.getDeploymentId().equals(metadata.getDeploymentId())
				&& leaseCoordinator.getShardIndex() == metadata.getShardIndex()
				&& leaseCoordinator.getShardCount() == metadata.getShardCount();
	}

	// 首次引导只允许空集群。任期就绪心跳已应用，旧主所有已提交的绑定均可见。
	private boolean bindDeployment(long term) throws Exception {
		var stored = deployments.selectDirty(0);
		if (stored == null) {
			if (!sessionLeases.walk((k, v) -> false) || !globalStates.walk((k, v) -> false)) {
				rejectedDeploymentTerm = term;
				logger.error("Raft GlobalCoordinator missing deployment metadata in non-empty storage, term={}", term);
				return false;
			}
			var bind = rocks.newProcedure(() -> {
				if (deployments.get(0) == null)
					deployments.put(0, new BGlobalDeployment(leaseCoordinator.getDeploymentId(),
							leaseCoordinator.getShardIndex(), leaseCoordinator.getShardCount()));
				return 0L;
			});
			bind.setExpectedTerm(term);
			if (bind.call() != 0)
				return false;
			stored = deployments.selectDirty(0);
			if (stored == null)
				return false;
		}
		if (matchesDeployment(stored))
			return true;
		rejectedDeploymentTerm = term;
		logger.error("Raft GlobalCoordinator deployment mismatch term={} replicated={} local={}/{}/{}",
				term, stored, leaseCoordinator.getDeploymentId(), leaseCoordinator.getShardIndex(),
				leaseCoordinator.getShardCount());
		return false;
	}

	// 回调持有 raft.lock()，提交元数据、抢占控制面和获取槽锁都移到异步任务中。
	private void prepareLeadership(long term) {
		if (closed || term <= 0 || term == rejectedDeploymentTerm || !preparingLeadership.compareAndSet(false, true))
			return;
		try {
			Task.executeInDbIoPool(() -> {
				try {
					var current = leadership;
					if (closed || activeLeaderTerm != term || current != null && current.term() == term
							|| !bindDeployment(term) || closed || activeLeaderTerm != term)
						return;
					leaseCoordinator.onRaftLeaderReady(term);
					reconcileSessionsOnNewLeaderTerm(term);
					if (closed || activeLeaderTerm != term)
						return;
					leadership = new Leadership(term, BootClock.bootTimeNanos());
					if (rebuildSessionsFromStorage(term, false) && !closed && activeLeaderTerm == term
							&& sessionsRebuiltTerm != term) {
						sessionsRebuiltTerm = term;
						retiredEpochCount.incrementAndGet();
					}
					var restoredEpochs = new ArrayList<Long>();
					sessions.forEach(h -> {
						if (h.leaderTerm == term && h.permissionEpoch > 0
								&& !leaseCoordinator.isEpochRevokedLocal(h.permissionEpoch))
							restoredEpochs.add(h.permissionEpoch);
					});
					if (!closed && activeLeaderTerm == term)
						leaseCoordinator.warmUpRaftRevocations(term, restoredEpochs);
				} catch (Throwable e) {
					logger.warn("Raft GlobalCoordinator leader initialization failed term={}", term, e);
				} finally {
					preparingLeadership.set(false);
				}
			});
		} catch (Throwable ex) {
			preparingLeadership.set(false);
			logger.warn("submit leader initialization failed term={}", term, ex);
		}
	}

	private ServerSlotLock serverSlotLock(int serverId) {
		return serverSlotLocks[serverId & (serverSlotLocks.length - 1)];
	}

	private void indexEpochLocked(CacheHolder holder) {
		long ep = holder.permissionEpoch;
		if (ep <= 0)
			return;
		var existing = sessionsByEpoch.putIfAbsent(ep, holder);
		if (existing != null && existing != holder)
			throw new IllegalStateException("Raft epoch already bound: epoch=" + ep + " serverId="
					+ existing.serverId + " requested=" + holder.serverId);
	}

	private void registerSessionLocked(CacheHolder holder) {
		indexEpochLocked(holder);
		sessions.put(holder.serverId, holder);
	}

	private boolean unregisterEpochOnTerminal(CacheHolder holder) {
		return holder.permissionEpoch > 0 && sessionsByEpoch.remove(holder.permissionEpoch, holder);
	}

	/** 必须在终态落盘且最后一个在途保护（inFlightRevokes）移除之后发布，防止并发清扫提前消耗回收信号。 */
	private void publishRetiredEpoch() {
		retiredEpochCount.incrementAndGet();
	}

	long getSweptDeadKeysCountForTest() {
		return sweptDeadKeysCount.get();
	}

	Table<Binary, BCacheState> getGlobalStatesForTest() {
		return globalStates;
	}

	private boolean isSessionsReadyForTerm(long expectedTerm) {
		return expectedTerm > 0 && activeLeaderTerm == expectedTerm && sessionsRebuiltTerm == expectedTerm;
	}

	private long raftQuorumLeaseMaxAgeNanos(Zeze.Raft.Raft raft) {
		long marginNanos = TimeUnit.MILLISECONDS.toNanos(
				Math.max(0L, (long)leaseCoordinator.getGlobalReclaimTimeoutMs() - leaseCoordinator.getLeaseDurationMs()));
		long globalBoundNanos = marginNanos <= 0L
				? TimeUnit.MILLISECONDS.toNanos(100)
				: Math.max(1L, marginNanos - Math.min(TimeUnit.MILLISECONDS.toNanos(500), marginNanos / 10));
		// 严格取 GlobalCoordinator 裕度与 Raft 最小选举静默窗口的较小值，杜绝分区旧主在多数派选出新主后继续续签或误杀健康 GS
		return Math.min(globalBoundNanos, raft.defaultQuorumLeaseMaxAgeNanos());
	}

	private boolean isActiveFreshLeader(Zeze.Raft.@Nullable Raft raft, long expectedTerm) {
		var current = leadership;
		return !closed && raft != null && expectedTerm > 0 && activeLeaderTerm == expectedTerm
				&& current != null && current.term() == expectedTerm
				&& raft.isLeaderQuorumFresh(expectedTerm, raftQuorumLeaseMaxAgeNanos(raft))
				&& activeLeaderTerm == expectedTerm;
	}

	/** 退位后异步冻结并踢出旧任期内存 sessions，防止旧主连接在后续任期复用过期句柄。 */
	private void freezeAndKickAllSessionsOnStepDown() {
		var snapshot = new ArrayList<CacheHolder>();
		sessions.forEach(snapshot::add);
		for (var holder : snapshot) {
			if (holder.leaderTerm == activeLeaderTerm && activeLeaderTerm > 0)
				continue;
			var slotLock = serverSlotLock(holder.serverId);
			slotLock.lock();
			try {
				if (holder.leaderTerm == activeLeaderTerm && activeLeaderTerm > 0)
					continue;
				holder.lock();
				try {
					holder.leaseState = LeaseState.REVOKING;
					holder.kickLocked();
				} finally {
					holder.unlock();
				}
				sessions.remove(holder.serverId, holder);
				if (holder.permissionEpoch > 0)
					sessionsByEpoch.remove(holder.permissionEpoch, holder);
			} finally {
				slotLock.unlock();
			}
		}
		var staleByEpoch = new ArrayList<CacheHolder>();
		sessionsByEpoch.forEach(h -> {
			if (h.leaderTerm != activeLeaderTerm || activeLeaderTerm <= 0)
				staleByEpoch.add(h);
		});
		for (var h : staleByEpoch) {
			if (h.leaderTerm != activeLeaderTerm || activeLeaderTerm <= 0)
				sessionsByEpoch.remove(h.permissionEpoch, h);
		}
	}

	/** 每次当选新任期 Leader 时清理过时内存 sessions（兼容测试反射调用，读取当前任期）。 */
	private void reconcileSessionsOnNewLeaderTerm() {
		var raft = rocks.getRaft();
		long term = raft != null ? raft.getLogSequence().getTerm() : activeLeaderTerm;
		reconcileSessionsOnNewLeaderTerm(term);
	}

	private void reconcileSessionsOnNewLeaderTerm(long expectedTerm) {
		if (closed || expectedTerm <= 0 || activeLeaderTerm != expectedTerm)
			return;
		var stale = new ArrayList<CacheHolder>();
		sessions.forEach(stale::add);
		for (var holder : stale) {
			if (closed || activeLeaderTerm != expectedTerm)
				return;
			var slotLock = serverSlotLock(holder.serverId);
			slotLock.lock();
			try {
				if (closed || activeLeaderTerm != expectedTerm)
					return;
				if (sessions.get(holder.serverId) != holder)
					continue;
				var stored = sessionLeases.selectDirty(holder.serverId);
				// A->B->A 重选时，上一任期遗留的 CacheHolder（leaderTerm != expectedTerm）即使 epoch 相同也携带着
				// 过期的 activeBootNanos 和旧 sessionId，必须全部冻结摘除后由 rebuildSessionsFromStorage 用新任期重建！
				boolean stillMatchesActive = holder.leaderTerm == expectedTerm
						&& stored != null
						&& stored.getState() == LEASE_STATE_ACTIVE
						&& stored.getPermissionEpoch() == holder.permissionEpoch
						&& (holder.leaseState == LeaseState.ACTIVE || holder.leaseState == LeaseState.CLOSING
						|| holder.leaseState == LeaseState.REVOKING);
				if (!stillMatchesActive) {
					holder.lock();
					try {
						holder.leaseState = LeaseState.REVOKING;
						holder.kickLocked();
					} finally {
						holder.unlock();
					}
					sessions.remove(holder.serverId, holder);
					if (holder.permissionEpoch > 0)
						sessionsByEpoch.remove(holder.permissionEpoch, holder);
				}
			} finally {
				slotLock.unlock();
			}
		}
		removeOlderEpochs(expectedTerm);
	}

	void removeOlderEpochs(long expectedTerm) {
		// 旧任务可能在前一轮遍历后挂起，恢复时不能摘除新任期已重建的索引。
		if (closed || activeLeaderTerm != expectedTerm)
			return;
		var staleEpochs = new ArrayList<CacheHolder>();
		sessionsByEpoch.forEach(h -> {
			if (h.leaderTerm < expectedTerm)
				staleEpochs.add(h);
		});
		for (var h : staleEpochs) {
			if (closed || activeLeaderTerm != expectedTerm)
				return;
			if (h.leaderTerm < expectedTerm)
				sessionsByEpoch.remove(h.permissionEpoch, h);
		}
	}

	private final java.util.concurrent.atomic.AtomicInteger inFlightLoginAllocations = new java.util.concurrent.atomic.AtomicInteger();
	private final java.util.concurrent.atomic.AtomicLong loginAllocationSeq = new java.util.concurrent.atomic.AtomicLong();

	/** 供 60s 周期对账控制面孤儿活跃代次：在无在途 Login 分配且序列号未变动时返回 Raft SessionLease 权威活跃代次集合。 */
	private java.util.@Nullable Set<Long> snapshotAuthoritativeActiveEpochs() {
		var raft = rocks.getRaft();
		long term = activeLeaderTerm;
		if (!isActiveFreshLeader(raft, term))
			return null;
		long seqBefore = loginAllocationSeq.get();
		if (inFlightLoginAllocations.get() > 0)
			return null;
		var live = new java.util.HashSet<Long>();
		try {
			sessionLeases.walk((sid, lease) -> {
				if (lease.getState() == LEASE_STATE_ACTIVE && lease.getPermissionEpoch() > 0)
					live.add(lease.getPermissionEpoch());
				return true;
			});
		} catch (Throwable ex) {
			logger.warn("snapshotAuthoritativeActiveEpochs walk failed", ex);
			return null;
		}
		sessions.forEach(h -> {
			if (h.permissionEpoch > 0)
				live.add(h.permissionEpoch);
		});
		live.addAll(inFlightRevokes);
		live.addAll(inFlightCloses);
		if (inFlightLoginAllocations.get() > 0 || loginAllocationSeq.get() != seqBefore
				|| !isActiveFreshLeader(raft, term))
			return null;
		return live;
	}

	private void achillesHeelDaemon() {
		BootClock.refreshBootOffset();
		var raft = rocks.getRaft();
		long curTerm = activeLeaderTerm;
		var current = leadership;
		if (current == null || current.term() != curTerm) {
			prepareLeadership(curTerm);
			return;
		}
		// 必须先确认多数派新鲜度，严防与集群分区但仍能连库的旧 Raft Leader 对健康 GS 误写库吊销或执行 GC！
		if (!isActiveFreshLeader(raft, curTerm))
			return;
		leaseCoordinator.tickFenceGcForRaft(curTerm);
		long fireTerm;
		ArrayList<CacheHolder> expiredList;
		sessionScanLock.lock();
		try {
			fireTerm = activeLeaderTerm;
			if (!isActiveFreshLeader(raft, fireTerm))
				return;
			expiredList = collectExpiredSessionsLocked(raft, fireTerm);
		} finally {
			sessionScanLock.unlock();
		}
		if (expiredList == null)
			return;
		for (var session : expiredList) {
			if (!isActiveFreshLeader(raft, fireTerm))
				return;
			boolean revoked = session.permissionEpoch > 0
					&& leaseCoordinator.isEpochRevokedLocal(session.permissionEpoch);
			long targetTerm = fireTerm;
			try {
				Task.executeInDbIoPool(() -> revokeAndReleaseExpiredSession(session, targetTerm, !revoked));
			} catch (Throwable submitEx) {
				logger.warn("submit achillesHeelDaemon revoke failed for serverId={}", session.serverId, submitEx);
			}
		}
		if (isSessionsReadyForTerm(fireTerm)) {
			long delta = retiredEpochCount.get() - lastSweptRetiredCount.get();
			boolean byCount = delta >= 8L;
			boolean byTime = delta > 0L
					&& BootClock.bootTimeNanos() - lastSweepBootNanos.get() >= SWEEP_TIME_FALLBACK_NANOS;
			if (byCount || byTime)
				scheduleDeadKeySweep(fireTerm);
		}
	}

	private @Nullable ArrayList<CacheHolder> collectExpiredSessionsLocked(Zeze.Raft.Raft raft, long fireTerm) {
		if (!isActiveFreshLeader(raft, fireTerm))
			return null;
		try {
			// 切主后仍须完整重建才能开放授权。稳态只对账未决操作，低频分页核对持久化记录。
			if (isSessionsReadyForTerm(fireTerm)) {
				reconcileSteadySessions(fireTerm, BootClock.bootTimeNanos());
			} else if (rebuildSessionsFromStorage(fireTerm, true) && !closed && activeLeaderTerm == fireTerm) {
				if (sessionsRebuiltTerm != fireTerm) {
					sessionsRebuiltTerm = fireTerm;
					retiredEpochCount.incrementAndGet();
				}
			}
		} catch (Throwable e) {
			logger.error("RebuildSessionsFromStorage exception", e);
		}
		var currentLeadership = leadership;
		// 新任期先给存活客户端一个完整的重连窗口，避免误回收切主前活跃会话；
		// 已在控制面登记吊销的会话无需等待重连窗口，但仍须完成业务库栅栏。
		long nowBoot = BootClock.bootTimeNanos();
		boolean windowElapsed = currentLeadership != null && currentLeadership.reconnectWindowElapsed(fireTerm,
				nowBoot, leaseCoordinator.getGlobalReclaimTimeoutMs());

		var expiredList = new ArrayList<CacheHolder>();
		sessions.forEach(session -> {
			session.lock();
			try {
				boolean revoked = session.permissionEpoch > 0
						&& leaseCoordinator.isEpochRevokedLocal(session.permissionEpoch);
				if ((session.leaseState == LeaseState.ACTIVE || session.leaseState == LeaseState.CLOSING
						|| session.leaseState == LeaseState.REVOKING)
						&& session.leaderTerm == fireTerm
						&& (revoked || session.leaseState == LeaseState.REVOKING
						|| (windowElapsed && session.isExpired(BootClock.bootTimeNanos())))
						&& isActiveFreshLeader(raft, fireTerm)) {
					expiredList.add(session);
				}
			} finally {
				session.unlock();
			}
		});
		return expiredList;
	}

	/**
	 * 范式 D fail-closed 吊销流程：
	 * <ol>
	 *     <li>按 epoch 去重并在锁内二次校验过期条件，防止与并发 KeepAlive/ReLogin 竞态误杀；</li>
	 *     <li>在确认过期（t1）之后、调用 {@link GlobalLeaseCoordinator#revokeSync(long)} 之前校验多数派新鲜度（t2 >= t1），
	 *     抗 GC 停顿严防被分区的旧 Raft Leader 向数据库写入墓碑误杀全集群健康 GS；</li>
	 *     <li>在 {@code serverSlotLock(serverId)} 保护下完成冻结摘除、逐键 Raft 释放锁表、
	 *     以及按 {@code expectedEpoch} 条件更新 {@code SessionLease=REVOKED}，严防与同服新 Login 交错。</li>
	 * </ol>
	 */
	private void revokeAndReleaseExpiredSession(CacheHolder session, long fireTerm, boolean requireExpired) {
		var raft = rocks.getRaft();
		if (session.leaderTerm != fireTerm || !isActiveFreshLeader(raft, fireTerm))
			return;

		long epoch = session.permissionEpoch;
		boolean addedInFlight = false;
		boolean retired = false;
		// 与 Login/ReLogin/NormalClose 统一按 slotLock -> session.lock 串行化，避免与并发接替互相抢占 inFlightRevokes。
		var slotLock = serverSlotLock(session.serverId);
		slotLock.lock();
		try {
			// 在执行 DB 吊销前先锁内二次确认仍处于 ACTIVE/CLOSING/REVOKING（含因瞬态 RaftRetry 滞留的中间态）、任期匹配且满足过期条件（t1），
			// 再复核多数派新鲜度（t2 >= t1）后才登记 inFlightRevokes，防止终止路径污染并发正常请求
			session.lock();
			try {
				if ((session.leaseState != LeaseState.ACTIVE && session.leaseState != LeaseState.CLOSING
						&& session.leaseState != LeaseState.REVOKING)
						|| session.leaderTerm != fireTerm)
					return;
				if (requireExpired && session.leaseState != LeaseState.REVOKING
						&& !session.isExpired(BootClock.bootTimeNanos()))
					return;
				if (!isActiveFreshLeader(raft, fireTerm))
					return;
				if (epoch > 0) {
					if (!tryClaimInFlightRevoke(epoch))
						return;
					addedInFlight = true;
				}
			} finally {
				session.unlock();
			}

			// 1. 先执行带控制面任期围栏的 D-Direct 数据库墓碑吊销（失权旧 Raft 主写库前即被 TermPreemptedException 拦截；fail-closed）
			if (epoch > 0) {
				try {
					leaseCoordinator.revokeSyncForRaft(fireTerm, epoch);
				} catch (LeaseControlPlane.TermPreemptedException preempted) {
					logger.warn("Raft GlobalCoordinator revokeSyncForRaft preempted for serverId={} epoch={} term={}: {}",
							session.serverId, epoch, fireTerm, preempted.getMessage());
					return;
				} catch (Throwable ex) {
					logger.fatal("Raft GlobalCoordinator D-Direct revokeSync FAILED for serverId={} epoch={}, keep locks frozen (fail-closed)",
							session.serverId, epoch, ex);
					return;
				}
			}

			if (closed || !raft.isLeader() || raft.getLogSequence().getTerm() != fireTerm)
				return;
			session.lock();
			try {
				if (session.leaseState != LeaseState.ACTIVE && session.leaseState != LeaseState.CLOSING
						&& session.leaseState != LeaseState.REVOKING)
					return;
				// 置 REVOKING 并从 sessions 摘除，但仍保留在 sessionsByEpoch 中直到 Raft SessionLease=REVOKED 提交成功
				session.leaseState = LeaseState.REVOKING;
				session.kickLocked();
			} finally {
				session.unlock();
			}
			if (sessions.get(session.serverId) == session)
				sessions.remove(session.serverId, session);

			try {
				long persistRc = persistSessionLeaseState(session.serverId, epoch, session.instanceId,
						LEASE_STATE_REVOKED, fireTerm, epoch);
				if (persistRc != 0) {
					logger.warn("AchillesHeelDaemon.persistSessionLeaseState failed serverId={} epoch={} rc={}",
							session.serverId, epoch, persistRc);
					return;
				}
				session.lock();
				try {
					session.leaseState = LeaseState.REVOKED;
				} finally {
					session.unlock();
				}
				retired = unregisterEpochOnTerminal(session);
				logger.info("Raft GlobalCoordinator lease revoked & O(1) logically released: serverId={} epoch={}",
						session.serverId, epoch);
			} catch (Throwable e) {
				logger.error("AchillesHeelDaemon.Revoke {} exception", session, e);
			}
		} finally {
			if (addedInFlight)
				releaseInFlightRevoke(epoch);
			if (retired)
				publishRetiredEpoch();
			slotLock.unlock();
		}
	}

	private record PersistLeaseResult(long code, Procedure.CommitOutcome outcome) {
	}

	private long persistSessionLeaseState(int serverId, long permissionEpoch, long instanceId,
										  int state, long expectedTerm, long expectedExistingEpoch) throws Exception {
		return persistSessionLeaseStateWithOutcome(
				serverId, permissionEpoch, instanceId, state, expectedTerm, expectedExistingEpoch).code();
	}

	private PersistLeaseResult persistSessionLeaseStateWithOutcome(
			int serverId, long permissionEpoch, long instanceId,
			int state, long expectedTerm, long expectedExistingEpoch) throws Exception {
		var proc = rocks.newProcedure(() -> {
			if (expectedTerm >= 0) {
				var curRaft = rocks.getRaft();
				if (curRaft == null || !curRaft.isLeader()
						|| curRaft.getLogSequence().getTerm() != expectedTerm)
					return Zeze.Transaction.Procedure.RaftRetry;
			}
			if (expectedExistingEpoch > 0) {
				var cur = sessionLeases.get(serverId);
				if (cur != null && cur.getPermissionEpoch() != expectedExistingEpoch)
					return state == LEASE_STATE_CLOSED ? SessionRevoked : 0L;
			}
			sessionLeases.put(serverId, new BSessionLease(permissionEpoch, instanceId, state, state == LEASE_STATE_ACTIVE));
			return 0L;
		});
		if (expectedTerm >= 0)
			proc.setExpectedTerm(expectedTerm);
		long rc = proc.call();
		return new PersistLeaseResult(rc, proc.getCommitOutcome());
	}

	public Rocks getRocks() {
		return rocks;
	}

	/**
	 * 从 Raft {@code SessionLease} 存储重建内存 {@code sessions} 与 {@code sessionsByEpoch} 视图。
	 */
	private void rebuildSessionsFromStorage() {
		var raft = rocks.getRaft();
		long term = raft != null ? raft.getLogSequence().getTerm() : activeLeaderTerm;
		if (rebuildSessionsFromStorage(term) && !closed && term > 0 && activeLeaderTerm == term)
			sessionsRebuiltTerm = term;
	}

	/**
	 * 全量重建本任期会话视图：仅当 {@code storage != null}、{@code sessionLeases.walk} 完整无异常结束、
	 * 且所有 {@code SessionLease==ACTIVE} 候选均在 {@code sessionsByEpoch} 中以 {@code expectedTerm} 完整就位时
	 * 才返回 {@code true}；调用方仅在返回 {@code true} 时允许推进 {@code sessionsRebuiltTerm}，
	 * 杜绝半重建或旧任期 {@code inFlightRevokes} 失败退出后误清未围栏活锁。
	 */
	private boolean rebuildSessionsFromStorage(long expectedTerm) {
		return rebuildSessionsFromStorage(expectedTerm, false);
	}

	private boolean rebuildSessionsFromStorage(long expectedTerm, boolean nonBlocking) {
		if (closed || expectedTerm <= 0 || activeLeaderTerm != expectedTerm)
			return false;
		var storage = rocks.getStorage();
		if (storage == null) {
			if (!warnedStorageNull) {
				warnedStorageNull = true;
				logger.warn("RebuildSessionsFromStorage storage == null, skip rebuild");
			}
			return false;
		}
		// 仅收集候选 serverId，随后逐个持 serverSlotLock 实时重验 SessionLease 与 activeLeaderTerm，
		// 彻底杜绝 walk 快照过期误杀新 Login 会话、或在 NormalClose 释放窗复活已关闭会话。
		var leaseCandidates = new java.util.HashSet<Integer>();
		try {
			sessionLeases.walk((serverId, lease) -> {
				if (lease.getState() == LEASE_STATE_ACTIVE && lease.getPermissionEpoch() > 0)
					leaseCandidates.add(serverId);
				return true;
			});
		} catch (Throwable ex) {
			logger.error("RebuildSessionsFromStorage(SessionLease) exception", ex);
			return false;
		}

		return reconcileSessionCandidates(expectedTerm, nonBlocking, leaseCandidates);
	}

	/** 调用方持有模块锁。每轮最多扫描一页，迭代器关闭后才尝试获取 serverSlotLock。 */
	void reconcileSteadySessions(long term, long nowNanos) {
		if (closed || !isSessionsReadyForTerm(term) || rocks.getStorage() == null)
			return;
		if (sessionScanTerm != term) {
			sessionScanTerm = term;
			sessionScanCursor = null;
			lastSessionScanNanos = nowNanos;
		}
		var candidates = new java.util.HashSet<>(pendingLoginChecks);
		if (sessionScanCursor != null || nowNanos - lastSessionScanNanos >= SESSION_SCAN_INTERVAL_NANOS) {
			try (var options = new ReadOptions().setFillCache(false)) {
				sessionScanCursor = sessionLeases.walkPage(options, sessionScanCursor, SESSION_SCAN_PAGE_SIZE,
						(serverId, lease) -> {
							if (lease.getState() == LEASE_STATE_ACTIVE && lease.getPermissionEpoch() > 0)
								candidates.add(serverId);
							return true;
						});
				if (sessionScanCursor == null)
					lastSessionScanNanos = nowNanos;
			} catch (Exception ex) {
				// 保留游标重试，巡检读盘失败不能阻断未决会话对账。
				logger.warn("SessionLease page scan failed term={}", term, ex);
			}
		}
		reconcileSessionCandidates(term, true, candidates);
	}

	private boolean reconcileSessionCandidates(long expectedTerm, boolean nonBlocking, Collection<Integer> leaseCandidates) {
		int rebuilt = 0;
		boolean allRepresented = true;
		// 先对账 sessionsByEpoch 中因 persistSessionLeaseState 超时（RaftRetry）滞留的 REVOKING/CLOSING 僵尸句柄：
		// - 持久层 SessionLease 已终态或已换代（滞留日志随后提交）：立即标终态摘除并发布退休信号，解除整任期按键死锁；
		// - 持久层仍为同代 ACTIVE（日志未提交）：补放回 sessions 保持 REVOKING/CLOSING，交由守护线程重试落盘。
		var pendingTerminals = new ArrayList<CacheHolder>();
		sessionsByEpoch.forEach(h -> {
			if (h.leaderTerm == expectedTerm && h.permissionEpoch > 0
					&& (h.leaseState == LeaseState.REVOKING || h.leaseState == LeaseState.CLOSING)
					&& !isInFlightTerminal(h.permissionEpoch)) {
				pendingTerminals.add(h);
			}
		});
		for (var holder : pendingTerminals) {
			if (closed || activeLeaderTerm != expectedTerm)
				return false;
			long ep = holder.permissionEpoch;
			var slotLock = serverSlotLock(holder.serverId);
			if (nonBlocking) {
				if (!slotLock.tryLock()) {
					allRepresented = false;
					continue;
				}
			} else {
				slotLock.lock();
			}
			boolean retired = false;
			try {
				if (closed || activeLeaderTerm != expectedTerm)
					return false;
				if (isInFlightTerminal(ep) || sessionsByEpoch.get(ep) != holder)
					continue;
				if (holder.leaseState != LeaseState.REVOKING && holder.leaseState != LeaseState.CLOSING)
					continue;
				var liveLease = sessionLeases.selectDirty(holder.serverId);
				boolean stillSameActive = liveLease != null
						&& liveLease.getState() == LEASE_STATE_ACTIVE
						&& liveLease.getPermissionEpoch() == ep;
				if (!stillSameActive) {
					boolean cleanlyClosed = liveLease != null
							&& liveLease.getPermissionEpoch() == ep
							&& liveLease.getState() == LEASE_STATE_CLOSED;
					holder.lock();
					try {
						if (holder.leaseState == LeaseState.REVOKING || holder.leaseState == LeaseState.CLOSING)
							holder.leaseState = cleanlyClosed ? LeaseState.CLOSED : LeaseState.REVOKED;
					} finally {
						holder.unlock();
					}
					sessions.remove(holder.serverId, holder);
					retired = unregisterEpochOnTerminal(holder);
					logger.info("Reconciled stranded terminal session: serverId={} epoch={} state={}",
							holder.serverId, ep, holder.leaseState);
				} else if (sessions.get(holder.serverId) == null) {
					sessions.putIfAbsent(holder.serverId, holder);
				}
			} finally {
				slotLock.unlock();
				if (retired)
					publishRetiredEpoch();
			}
		}
		for (int serverId : leaseCandidates) {
			if (closed || activeLeaderTerm != expectedTerm)
				return false;
			var slotLock = serverSlotLock(serverId);
			if (nonBlocking) {
				if (!slotLock.tryLock()) {
					allRepresented = false;
					continue;
				}
			} else {
				slotLock.lock();
			}
			try {
				if (closed || activeLeaderTerm != expectedTerm)
					return false;
				// 与 Login 同持 slotLock。在未决日志应用或截断前，不能用旧磁盘值结清待查项。
				boolean pendingLogin = pendingLoginChecks.contains(serverId);
				if (pendingLogin && rocks.requireRaft().hasUndeterminedPendingLog()) {
					allRepresented = false;
					continue;
				}
				var liveLease = sessionLeases.selectDirty(serverId);
				if (liveLease == null || liveLease.getState() != LEASE_STATE_ACTIVE || liveLease.getPermissionEpoch() <= 0) {
					if (pendingLogin)
						pendingLoginChecks.remove(serverId);
					continue;
				}
				long ep = liveLease.getPermissionEpoch();
				// 绝不因 isEpochRevoked 跳过 SessionLease==ACTIVE：若上次吊销中途崩溃，
				// 必须恢复进 sessions 以便守护线程继续将 SessionLease 置为 REVOKED；
				// 若 ep 仍在 inFlightRevokes 且尚未在本任期 sessionsByEpoch 中就位（例如旧任期吊销未退），
				// 严禁标记 rebuild 完成，防止旧吊销因 TermPreempted 退出移除 inFlightRevokes 后引发脑裂！
				if (isInFlightTerminal(ep)) {
					var existingEp = sessionsByEpoch.get(ep);
					if (existingEp == null || existingEp.leaderTerm != expectedTerm)
						allRepresented = false;
					continue;
				}
				var cur = sessions.get(serverId);
				if (cur != null && (cur.permissionEpoch != ep || cur.leaderTerm != expectedTerm)) {
					cur.lock();
					try {
						cur.leaseState = LeaseState.REVOKING;
						cur.kickLocked();
					} finally {
						cur.unlock();
					}
					sessions.remove(serverId, cur);
					if (cur.permissionEpoch > 0)
						sessionsByEpoch.remove(cur.permissionEpoch, cur);
					cur = null;
				}
				if (cur == null) {
					var existingEp = sessionsByEpoch.get(ep);
					if (existingEp != null && existingEp.leaderTerm == expectedTerm && existingEp.serverId == serverId) {
						// 复用同任期已存在的句柄，绝不新建 ACTIVE 覆写退化状态。
						sessions.putIfAbsent(serverId, existingEp);
					} else {
						var restored = new CacheHolder(this, serverId, liveLease.getInstanceId(), ep, expectedTerm);
						// 仅明确记录尚未授权的空会话可重试 Login，缺少标记时保守地视为已授权。
						restored.everGranted = !liveLease.isGrantPending();
						indexEpochLocked(restored);
						if (sessions.putIfAbsent(serverId, restored) == null)
							++rebuilt;
						else
							sessionsByEpoch.remove(ep, restored);
					}
				} else if (cur.permissionEpoch > 0) {
					indexEpochLocked(cur);
				}
				if (pendingLogin)
					pendingLoginChecks.remove(serverId);
			} finally {
				slotLock.unlock();
			}
		}
		if (rebuilt > 0)
			logger.info("LeaderSessionsRebuilt count={}", rebuilt);
		return allRepresented && !closed && activeLeaderTerm == expectedTerm;
	}

	@Override
	protected long ProcessAcquireRequest(Acquire rpc) throws Exception {
		var acquireState = rpc.Argument.getState();
		if (ENABLE_PERF)
			perf.onAcquireBegin(rpc, acquireState);
		var socket = rpc.requireSender();
		var userState = socket.getUserState();
		rpc.Result.setGlobalKey(rpc.Argument.getGlobalKey());
		rpc.Result.setState(acquireState);

		long result;
		try {
			if (!(userState instanceof CacheHolder sender)) {
				rpc.Result.setState(StateInvalid);
				rpc.SendResultCode(Zeze.Transaction.Procedure.RaftRetry);
				result = 0;
			} else if (!GlobalCoordinatorConst.isKeyOwnedByShard(
					rpc.Argument.getGlobalKey(), leaseCoordinator.getShardIndex(), leaseCoordinator.getShardCount())) {
				logger.error("Raft Acquire rejected (wrong shard): key={} expectedShard={} actualShard={}/{} serverId={}",
						rpc.Argument.getGlobalKey(),
						GlobalCoordinatorConst.computeShardIndex(
								rpc.Argument.getGlobalKey(), leaseCoordinator.getShardCount()),
						leaseCoordinator.getShardIndex(), leaseCoordinator.getShardCount(), sender.serverId);
				rpc.Result.setState(StateInvalid);
				rpc.SendResultCode(AcquireWrongShard);
				result = 0;
			} else {
				long fireGeneration = -1;
				boolean expired = false;
				long rejectCode = 0L;
				var raft = rocks.getRaft();
				sender.lock();
				try {
					long nowBoot = BootClock.bootTimeNanos();
					if (sender.permissionEpoch > 0 && leaseCoordinator.isEpochRevokedLocal(sender.permissionEpoch)) {
						rejectCode = SessionRevoked;
					} else if (sender.leaderTerm != activeLeaderTerm
							|| raft == null || !raft.isLeader()
							|| raft.getLogSequence().getTerm() != sender.leaderTerm) {
						// 常规退位/切主窗口严禁返回 SessionRevoked 误杀健康 GS，统一返回 RaftRetry
						rejectCode = Zeze.Transaction.Procedure.RaftRetry;
					} else if (sender.leaseState != LeaseState.ACTIVE) {
						rejectCode = sender.resolveInactiveErrorCode();
					} else if (sender.sessionId != socket.getSessionId()) {
						fireGeneration = -1;
					} else if (sender.isExpired(nowBoot)) {
						expired = true;
					} else {
						// 不在 Acquire 入口提前续租：仅在授权成功后（checkAliveAndMarkGranted）刷新 activeBootNanos
						fireGeneration = sender.generation;
					}
				} finally {
					sender.unlock();
				}

				if (expired) {
					if (!isActiveFreshLeader(raft, sender.leaderTerm)) {
						rpc.Result.setState(StateInvalid);
						rpc.SendResultCode(Zeze.Transaction.Procedure.RaftRetry);
						return 0;
					}
					long term = sender.leaderTerm;
					Task.executeInDbIoPool(() -> revokeAndReleaseExpiredSession(sender, term, true));
					rpc.Result.setState(StateInvalid);
					rpc.SendResultCode(SessionRevoked);
					return 0;
				}
				if (rejectCode != 0L) {
					rpc.Result.setState(StateInvalid);
					rpc.SendResultCode(rejectCode);
					return 0;
				}
				if (fireGeneration == -1) {
					rpc.Result.setState(StateInvalid);
					rpc.SendResultCode(BindConflict);
					return 0;
				}

				var fireTerm = sender.leaderTerm;
				// 入口复核多数派新鲜度与切主会话重建门禁，避免失权旧主或 sessionsByEpoch 未就绪前误清活锁
				if (!isActiveFreshLeader(raft, fireTerm) || !isSessionsReadyForTerm(fireTerm)) {
					rpc.Result.setState(StateInvalid);
					rpc.SendResultCode(Zeze.Transaction.Procedure.RaftRetry);
					return 0;
				}
				long finalFireGeneration = fireGeneration;
				var proc = new Procedure(rocks, () -> {
					switch (acquireState) {
					case StateInvalid:
						return voluntaryRelease(rpc, sender, finalFireGeneration, fireTerm, socket.getSessionId());
					case StateShare:
						return acquireShare(rpc, sender);
					case StateModify:
						return acquireModify(rpc, sender);
					default:
						rpc.Result.setState(StateInvalid);
						rpc.setResultCode(0);
						return AcquireErrorState;
					}
				});
				if (fireTerm >= 0)
					proc.setExpectedTerm(fireTerm);
				proc.uniqueRequest = rpc;
				proc.autoResponse = rpc;
				result = proc.call();
				// 无上限内存模式（cacheCapacity <= 0）下主动清理自愿释放或失败回滚留下的空 Record 壳
				if (globalStates.getCacheCapacity() <= 0
						&& (acquireState == StateInvalid || result != 0L || rpc.Result.getState() == StateInvalid))
					globalStates.evictEmptyRecordIfUnused(rpc.Argument.getGlobalKey());
			}
		} finally {
			if (ENABLE_PERF)
				perf.onAcquireEnd(rpc, acquireState);
		}
		return result;
	}

	/**
	 * 仅判定是否允许驱逐：删除权与 {@code r.setRemoved(true)} + 精确 pair-remove 由 {@link Table#tryRemoveRecord}
	 * 在 {@code r.mutex} 内统一执行，避免提前非精确 {@code lru.remove(key)} 误删并发重建条目。
	 */
	private boolean globalLruTryRemove(Binary key, Record<Binary> r) {
		var lockey = locks.get(key);
		if (!lockey.tryLock())
			return false;
		try {
			var cs = (BCacheState)r.getValue();
			return cs == null || cs.getAcquireStatePending() == StateInvalid;
		} finally {
			lockey.unlock();
		}
	}

	/**
	 * 惰性清理已逻辑释放（CLOSED/REVOKED 或已不在本任期活跃会话表中）的 permissionEpoch；
	 * REVOKING 与在途吊销（inFlightRevokes）的 epoch 绝不清理，严格守住 fail-closed 红线。
	 * 调用前必须确保 {@code isSessionsReadyForTerm(expectedTerm)} 为 true 且已持有 key 的 {@code lockey}。
	 */
	private boolean pruneReleasedEpochs(BCacheState cs, long expectedTerm) {
		boolean pruned = false;
		long modEp = cs.getModify();
		if (modEp > 0L && isEpochLogicallyReleased(modEp, expectedTerm)) {
			cs.setModify(0L);
			pruned = true;
		}
		if (cs.getShare().size() > 0) {
			ArrayList<Long> released = null;
			for (long ep : cs.getShare().keys()) {
				if (ep <= 0L || isEpochLogicallyReleased(ep, expectedTerm)) {
					if (released == null)
						released = new ArrayList<>();
					released.add(ep);
				}
			}
			if (released != null) {
				for (long ep : released)
					cs.getShare().remove(ep);
				pruned = true;
			}
		}
		return pruned;
	}

	private boolean isEpochLogicallyReleased(long epoch, long expectedTerm) {
		if (epoch <= 0L)
			return true;
		if (isInFlightTerminal(epoch))
			return false;
		var holder = sessionsByEpoch.get(epoch);
		if (holder == null)
			return true;
		return holder.leaderTerm != expectedTerm || holder.isLogicallyReleased();
	}

	private boolean isAcquireAlreadyApplied(Acquire rpc) throws org.rocksdb.RocksDBException {
		if (rpc.getUnique().getRequestId() <= 0L)
			return false;
		var stub = rocks.getUniqueAppliedStub(rpc);
		return stub != null && stub.isApplied();
	}

	private long acquireShare(Acquire rpc, CacheHolder sender) throws Exception {
		var globalTableKey = rpc.Argument.getGlobalKey();
		var fresh = rpc.getResultCode();
		rpc.setResultCode(0);
		long fireTerm = sender.leaderTerm;
		long senderEpoch = sender.permissionEpoch;

		if (!isSessionsReadyForTerm(fireTerm)) {
			rpc.Result.setState(StateInvalid);
			return Zeze.Transaction.Procedure.RaftRetry;
		}
		var lockey = Transaction.requireCurrent().addPessimismLock(locks.get(globalTableKey));

		BCacheState cs = globalStates.getOrAdd(globalTableKey);

		if (cs.getModify() != 0L && cs.getShare().size() != 0)
			throw new IllegalStateException("CacheState state error");

		while (cs.getAcquireStatePending() != StateInvalid && cs.getAcquireStatePending() != StateRemoved) {
			if (sender.leaseState != LeaseState.ACTIVE || sender.leaderTerm != activeLeaderTerm) {
				rpc.Result.setState(StateInvalid);
				return sender.resolveInactiveErrorCode();
			}
			switch (cs.getAcquireStatePending()) {
			case StateShare:
				if (cs.getModify() == 0L)
					throw new IllegalStateException("CacheState state error");
				if (cs.getModify() == senderEpoch) {
					rpc.Result.setState(StateInvalid);
					return AcquireShareDeadLockFound;
				}
				break;
			case StateModify:
				if (cs.getModify() == senderEpoch || cs.getShare().containsKey(senderEpoch)) {
					rpc.Result.setState(StateInvalid);
					return AcquireShareDeadLockFound;
				}
				break;
			case StateRemoving:
				break;
			}
			lockey.await();
			if (cs.getModify() != 0L && cs.getShare().size() != 0)
				throw new IllegalStateException("CacheState state error");
		}

		// await 让出了键锁。同键可能已重建，当前事务仍引用旧 Bean，必须整笔回滚重试。
		if (cs.getAcquireStatePending() == StateRemoved) {
			rpc.Result.setState(StateInvalid);
			return Zeze.Transaction.Procedure.RaftRetry;
		}
		if (!isSessionsReadyForTerm(fireTerm)) {
			rpc.Result.setState(StateInvalid);
			return Zeze.Transaction.Procedure.RaftRetry;
		}
		if (sender.leaseState != LeaseState.ACTIVE || sender.leaderTerm != activeLeaderTerm) {
			rpc.Result.setState(StateInvalid);
			return sender.resolveInactiveErrorCode();
		}
		// 已应用过的 Acquire 重发副本不得再次发起 Reduce 改写当前持有者，也不盲目重放过期成功态，交由客户端新号重试。
		if (isAcquireAlreadyApplied(rpc)) {
			rpc.Result.setState(StateInvalid);
			return AcquireShareFailed;
		}

		cs.setAcquireStatePending(StateShare);
		Transaction.requireCurrent().runWhileRollback(() -> {
			if (cs.getAcquireStatePending() == StateShare) {
				cs.setAcquireStatePending(StateInvalid);
				lockey.pulseAll();
			}
		});
		pruneReleasedEpochs(cs, fireTerm);
		serialId.getAndIncrement();
		var reduceTid = new Id128[]{Id128.Zero};
		if (cs.getModify() != 0L) {
			if (cs.getModify() == senderEpoch) {
				long aliveRc = sender.checkAliveAndMarkGranted(BootClock.bootTimeNanos(), rpc.requireSender().getSessionId());
				if (aliveRc != 0L) {
					cs.setAcquireStatePending(StateInvalid);
					lockey.pulseAll();
					rpc.Result.setState(StateInvalid);
					return aliveRc;
				}
				cs.setAcquireStatePending(StateInvalid);
				lockey.pulseAll();
				rpc.Result.setState(StateModify);
				cs.setModifyRequestId(grantRequestId(cs, senderEpoch, rpc));
				rpc.setResultCode(AcquireShareAlreadyIsModify);
				return 0;
			}

			long modifyEpoch = cs.getModify();
			var targetHolder = sessionsByEpoch.get(modifyEpoch);
			if (targetHolder == null || targetHolder.leaseState != LeaseState.ACTIVE
					|| targetHolder.leaderTerm != fireTerm) {
				cs.setAcquireStatePending(StateInvalid);
				lockey.pulseAll();
				rpc.Result.setState(StateInvalid);
				return AcquireShareFailed;
			}
			var reduceResultState = new OutInt(StateReduceNetError);
			var reduceDone = new boolean[]{false};
			if (targetHolder.reduce(globalTableKey, fresh, r -> {
				if (ENABLE_PERF)
					perf.onReduceEnd(r);
				if (r.isTimeout()) {
					targetHolder.setError(r.getSender());
					reduceResultState.value = StateReduceRpcTimeout;
				} else if (!GlobalCoordinatorConst.isReduceResultCodeSuccess(r.getResultCode())) {
					targetHolder.setError(r.getSender());
					reduceResultState.value = StateReduceNetError;
				} else {
					int rs = r.Result.getState();
					if (rs != StateShare && rs != StateInvalid && rs != StateReduceErrorFreshAcquire)
						targetHolder.setError(r.getSender());
					reduceResultState.value = rs;
					reduceTid[0] = r.Result.getReduceTid();
				}
				lockey.enter();
				try {
					reduceDone[0] = true;
					lockey.pulseAll();
				} finally {
					lockey.exit();
				}
				return 0;
			})) {
				while (!reduceDone[0])
					lockey.await();
			}

			if (!isSessionsReadyForTerm(fireTerm)) {
				cs.setAcquireStatePending(StateInvalid);
				lockey.pulseAll();
				rpc.Result.setState(StateInvalid);
				return Zeze.Transaction.Procedure.RaftRetry;
			}

			boolean targetLogicallyReleased = cs.getModify() == modifyEpoch
					&& isEpochLogicallyReleased(modifyEpoch, fireTerm);
			if (targetLogicallyReleased) {
				// 被降级方已在等待 Reduce 期间合法释放（CLOSED/REVOKED）：清空占位后继续评估授予 sender。
				cs.setModify(0L);
			} else {
				if (cs.getModify() != modifyEpoch
						|| targetHolder.leaseState != LeaseState.ACTIVE
						|| targetHolder.leaderTerm != fireTerm
						|| sessionsByEpoch.get(modifyEpoch) != targetHolder
						|| targetHolder.isExpired(BootClock.bootTimeNanos())
						|| leaseCoordinator.isEpochRevokedLocal(modifyEpoch)
						|| isInFlightTerminal(modifyEpoch)) {
					cs.setAcquireStatePending(StateInvalid);
					lockey.pulseAll();
					rpc.Result.setState(StateInvalid);
					return AcquireShareFailed;
				}

				if (reduceResultState.value == StateReduceErrorFreshAcquire) {
					cs.setAcquireStatePending(StateInvalid);
					if (ENABLE_PERF)
						perf.onOthers("XXX Fresh " + StateShare);
					rpc.Result.setState(StateInvalid);
					lockey.pulseAll();
					return StateReduceErrorFreshAcquire;
				}
				if (reduceResultState.value != StateShare && reduceResultState.value != StateInvalid) {
					// 发送失败与回调超时/异常/非法状态均已按对应连接调用 setErrorIfSession，此处不再无参置错。
					cs.setAcquireStatePending(StateInvalid);
					if (ENABLE_PERF)
						perf.onOthers("XXX 8 " + StateShare + " " + reduceResultState.value);
					rpc.Result.setState(StateInvalid);
					lockey.pulseAll();
					return AcquireShareFailed;
				}

				// 先落实活跃 holder 已完成的降级结果，避免因 sender 断连/过期/吊销回滚丢弃 holder 的真实释放
				if (reduceResultState.value == StateShare)
					cs.getShare().put(modifyEpoch, cs.getModifyRequestId());
				cs.setModify(0L);
			}

			long aliveRc = sender.checkAliveAndMarkGranted(BootClock.bootTimeNanos(), rpc.requireSender().getSessionId());
			if (aliveRc != 0L) {
				if (aliveRc == Zeze.Transaction.Procedure.RaftRetry) {
					cs.setAcquireStatePending(StateInvalid);
					lockey.pulseAll();
					rpc.Result.setState(StateInvalid);
					return aliveRc;
				}
				if (cs.getModify() == 0L && cs.getShare().size() == 0) {
					cs.setAcquireStatePending(StateRemoved);
					globalStates.remove(globalTableKey);
					Transaction.requireCurrent().runWhileRollback(() -> {
						if (cs.getAcquireStatePending() == StateRemoved) {
							cs.setAcquireStatePending(StateInvalid);
							lockey.pulseAll();
						}
					});
				} else {
					cs.setAcquireStatePending(StateInvalid);
				}
				lockey.pulseAll();
				rpc.Result.setState(StateInvalid);
				rpc.setResultCode(aliveRc);
				return 0;
			}
			cs.getShare().put(senderEpoch, grantRequestId(cs, senderEpoch, rpc));
			cs.setAcquireStatePending(StateInvalid);
			lockey.pulseAll();
			rpc.Result.setReduceTid(reduceTid[0]);
			return 0;
		}

		long aliveRc = sender.checkAliveAndMarkGranted(BootClock.bootTimeNanos(), rpc.requireSender().getSessionId());
		if (aliveRc != 0L) {
			cs.setAcquireStatePending(StateInvalid);
			lockey.pulseAll();
			rpc.Result.setState(StateInvalid);
			return aliveRc;
		}
		cs.getShare().put(senderEpoch, grantRequestId(cs, senderEpoch, rpc));
		cs.setAcquireStatePending(StateInvalid);
		lockey.pulseAll();
		rpc.Result.setReduceTid(reduceTid[0]);
		return 0;
	}

	private long acquireModify(Acquire rpc, CacheHolder sender) throws Exception {
		var globalTableKey = rpc.Argument.getGlobalKey();
		var fresh = rpc.getResultCode();
		rpc.setResultCode(0);
		long fireTerm = sender.leaderTerm;
		long senderEpoch = sender.permissionEpoch;

		if (!isSessionsReadyForTerm(fireTerm)) {
			rpc.Result.setState(StateInvalid);
			return Zeze.Transaction.Procedure.RaftRetry;
		}
		var lockey = Transaction.requireCurrent().addPessimismLock(locks.get(globalTableKey));

		BCacheState cs = globalStates.getOrAdd(globalTableKey);

		if (cs.getModify() != 0L && cs.getShare().size() != 0)
			throw new IllegalStateException("CacheState state error");

		while (cs.getAcquireStatePending() != StateInvalid && cs.getAcquireStatePending() != StateRemoved) {
			if (sender.leaseState != LeaseState.ACTIVE || sender.leaderTerm != activeLeaderTerm) {
				rpc.Result.setState(StateInvalid);
				return sender.resolveInactiveErrorCode();
			}
			switch (cs.getAcquireStatePending()) {
			case StateShare:
				if (cs.getModify() == 0L) {
					logger.error("cs state must be modify");
					throw new IllegalStateException("CacheState state error");
				}
				if (cs.getModify() == senderEpoch) {
					rpc.Result.setState(StateInvalid);
					return AcquireModifyDeadLockFound;
				}
				break;
			case StateModify:
				if (cs.getModify() == senderEpoch || cs.getShare().containsKey(senderEpoch)) {
					rpc.Result.setState(StateInvalid);
					return AcquireModifyDeadLockFound;
				}
				break;
			case StateRemoving:
				break;
			}
			lockey.await();
			if (cs.getModify() != 0L && cs.getShare().size() != 0)
				throw new IllegalStateException("CacheState state error");
		}
		if (cs.getAcquireStatePending() == StateRemoved) {
			rpc.Result.setState(StateInvalid);
			return Zeze.Transaction.Procedure.RaftRetry;
		}
		if (!isSessionsReadyForTerm(fireTerm)) {
			rpc.Result.setState(StateInvalid);
			return Zeze.Transaction.Procedure.RaftRetry;
		}
		if (sender.leaseState != LeaseState.ACTIVE || sender.leaderTerm != activeLeaderTerm) {
			rpc.Result.setState(StateInvalid);
			return sender.resolveInactiveErrorCode();
		}
		// 已应用过的 Acquire 重发副本不得再次发起 Reduce 改写当前持有者，也不盲目重放过期成功态，交由客户端新号重试。
		if (isAcquireAlreadyApplied(rpc)) {
			rpc.Result.setState(StateInvalid);
			return AcquireModifyFailed;
		}

		cs.setAcquireStatePending(StateModify);
		Transaction.requireCurrent().runWhileRollback(() -> {
			if (cs.getAcquireStatePending() == StateModify) {
				cs.setAcquireStatePending(StateInvalid);
				lockey.pulseAll();
			}
		});
		pruneReleasedEpochs(cs, fireTerm);
		serialId.getAndIncrement();
		var reduceTid = new Id128[]{Id128.Zero};
		if (cs.getModify() != 0L) {
			if (cs.getModify() == senderEpoch) {
				long aliveRc = sender.checkAliveAndMarkGranted(BootClock.bootTimeNanos(), rpc.requireSender().getSessionId());
				if (aliveRc != 0L) {
					cs.setAcquireStatePending(StateInvalid);
					lockey.pulseAll();
					rpc.Result.setState(StateInvalid);
					return aliveRc;
				}
				cs.setAcquireStatePending(StateInvalid);
				lockey.pulseAll();
				cs.setModifyRequestId(grantRequestId(cs, senderEpoch, rpc));
				rpc.setResultCode(AcquireModifyAlreadyIsModify);
				return 0;
			}

			long modifyEpoch = cs.getModify();
			var targetHolder = sessionsByEpoch.get(modifyEpoch);
			if (targetHolder == null || targetHolder.leaseState != LeaseState.ACTIVE
					|| targetHolder.leaderTerm != fireTerm) {
				cs.setAcquireStatePending(StateInvalid);
				lockey.pulseAll();
				rpc.Result.setState(StateInvalid);
				return AcquireModifyFailed;
			}
			var reduceResultState = new OutInt(StateReduceNetError);
			var reduceDone = new boolean[]{false};
			if (targetHolder.reduce(globalTableKey, fresh, r -> {
				if (ENABLE_PERF)
					perf.onReduceEnd(r);
				if (r.isTimeout()) {
					targetHolder.setError(r.getSender());
					reduceResultState.value = StateReduceRpcTimeout;
				} else if (!GlobalCoordinatorConst.isReduceResultCodeSuccess(r.getResultCode())) {
					targetHolder.setError(r.getSender());
					reduceResultState.value = StateReduceNetError;
				} else {
					int rs = r.Result.getState();
					if (rs != StateInvalid && rs != StateReduceErrorFreshAcquire)
						targetHolder.setError(r.getSender());
					reduceResultState.value = rs;
					reduceTid[0] = r.Result.getReduceTid();
				}
				lockey.enter();
				try {
					reduceDone[0] = true;
					lockey.pulseAll();
				} finally {
					lockey.exit();
				}
				return 0;
			})) {
				while (!reduceDone[0])
					lockey.await();
			}

			if (!isSessionsReadyForTerm(fireTerm)) {
				cs.setAcquireStatePending(StateInvalid);
				lockey.pulseAll();
				rpc.Result.setState(StateInvalid);
				return Zeze.Transaction.Procedure.RaftRetry;
			}

			boolean targetLogicallyReleased = cs.getModify() == modifyEpoch
					&& isEpochLogicallyReleased(modifyEpoch, fireTerm);
			if (targetLogicallyReleased) {
				cs.setModify(0L);
			} else {
				if (cs.getModify() != modifyEpoch
						|| targetHolder.leaseState != LeaseState.ACTIVE
						|| targetHolder.leaderTerm != fireTerm
						|| sessionsByEpoch.get(modifyEpoch) != targetHolder
						|| targetHolder.isExpired(BootClock.bootTimeNanos())
						|| leaseCoordinator.isEpochRevokedLocal(modifyEpoch)
						|| isInFlightTerminal(modifyEpoch)) {
					cs.setAcquireStatePending(StateInvalid);
					lockey.pulseAll();
					rpc.Result.setState(StateInvalid);
					return AcquireModifyFailed;
				}

				if (reduceResultState.value == StateReduceErrorFreshAcquire) {
					cs.setAcquireStatePending(StateInvalid);
					if (ENABLE_PERF)
						perf.onOthers("XXX Fresh " + StateModify);
					rpc.Result.setState(StateInvalid);
					lockey.pulseAll();
					return StateReduceErrorFreshAcquire;
				}
				if (reduceResultState.value != StateInvalid) {
					// 发送失败与回调超时/异常/非法状态均已按对应连接调用 setErrorIfSession，此处不再无参置错。
					cs.setAcquireStatePending(StateInvalid);
					if (ENABLE_PERF)
						perf.onOthers("XXX 9 " + StateModify + " " + reduceResultState.value);
					rpc.Result.setState(StateInvalid);
					lockey.pulseAll();
					return AcquireModifyFailed;
				}

				// 先落实活跃 holder 已完成的降级结果，避免因 sender 断连/过期/吊销回滚丢弃 holder 的真实释放
				cs.setModify(0L);
			}

			long aliveRc = sender.checkAliveAndMarkGranted(BootClock.bootTimeNanos(), rpc.requireSender().getSessionId());
			if (aliveRc != 0L) {
				if (aliveRc == Zeze.Transaction.Procedure.RaftRetry) {
					cs.setAcquireStatePending(StateInvalid);
					lockey.pulseAll();
					rpc.Result.setState(StateInvalid);
					return aliveRc;
				}
				if (cs.getModify() == 0L && cs.getShare().size() == 0) {
					cs.setAcquireStatePending(StateRemoved);
					globalStates.remove(globalTableKey);
					Transaction.requireCurrent().runWhileRollback(() -> {
						if (cs.getAcquireStatePending() == StateRemoved) {
							cs.setAcquireStatePending(StateInvalid);
							lockey.pulseAll();
						}
					});
				} else {
					cs.setAcquireStatePending(StateInvalid);
				}
				lockey.pulseAll();
				rpc.Result.setState(StateInvalid);
				rpc.setResultCode(aliveRc);
				return 0;
			}
			cs.setModifyRequestId(grantRequestId(cs, senderEpoch, rpc));
			cs.setModify(senderEpoch);
			cs.getShare().remove(senderEpoch);
			cs.setAcquireStatePending(StateInvalid);
			lockey.pulseAll();
			rpc.Result.setReduceTid(reduceTid[0]);
			return 0;
		}

		ArrayList<KV<CacheHolder, Reduce>> reducePending = new ArrayList<>();
		IdentityHashSet<CacheHolder> reduceSucceed = new IdentityHashSet<>();
		var waitReduceDone = new boolean[]{false};
		boolean senderIsShare = cs.getShare().containsKey(senderEpoch);
		if (senderIsShare)
			reduceSucceed.add(sender);
		for (long shareEpoch : cs.getShare().keys()) {
			if (shareEpoch == senderEpoch)
				continue;
			var shareTarget = sessionsByEpoch.get(shareEpoch);
			if (shareTarget == null || shareTarget.leaderTerm != fireTerm)
				break;
			var kv = CacheHolder.reduceWaitLater(sessionsByEpoch, shareEpoch, globalTableKey, fresh);
			if (kv == null || kv.getKey() != shareTarget)
				break;
			reducePending.add(kv);
		}
		var errorFreshAcquire = new boolean[1];
		if (cs.getShare().size() != 0 && (!senderIsShare || !reducePending.isEmpty())) {
			TaskSpec.ofAction(() -> {
				var freshAcquire = false;
				for (var kv : reducePending) {
					CacheHolder session = kv.getKey();
					Reduce reduce = kv.getValue();
					try {
						var future = reduce.getFuture();
						if (future == null)
							throw new IllegalStateException("Reduce RPC future is null");
						future.await();
						if (reduce.isTimeout()
								|| !GlobalCoordinatorConst.isReduceResultCodeSuccess(reduce.getResultCode())) {
							session.setError(reduce.getSender());
							if (ENABLE_PERF)
								perf.onReduceEnd(reduce);
							continue;
						}
						switch (reduce.Result.getState()) {
						case StateInvalid:
							reduceSucceed.add(session);
							break;
						case StateReduceErrorFreshAcquire:
							freshAcquire = true;
							break;
						default:
							session.setError(reduce.getSender());
							logger.error("Reduce {}=>{} AcquireState={} CacheState={} res={}",
									sender, session, StateModify, cs, reduce.Result);
							break;
						}
						if (ENABLE_PERF)
							perf.onReduceEnd(reduce);
					} catch (Throwable ex) {
						if (ENABLE_PERF) {
							if (reduce.isTimeout())
								perf.onReduceEnd(reduce);
							else
								perf.onReduceCancel(reduce);
						}
						session.setError(reduce.getSender());
						if (Task.getRootCause(ex) instanceof RpcTimeoutException) {
							logger.warn("Reduce Timeout {}=>{} AcquireState={} CacheState={} arg={}",
									sender, session, StateModify, cs, reduce.Argument);
						} else {
							logger.error("Reduce {}=>{} AcquireState={} CacheState={} arg={}",
									sender, session, StateModify, cs, reduce.Argument, ex);
						}
					}
				}
				lockey.enter();
				try {
					errorFreshAcquire[0] = freshAcquire;
					waitReduceDone[0] = true;
					lockey.pulseAll();
				} finally {
					lockey.exit();
				}
			}).name("GlobalCoordinatorWithRaft.AcquireModify.WaitReduce")
					.dispatchMode(Zeze.Transaction.DispatchMode.Critical).runNow();
			while (!waitReduceDone[0])
				lockey.await();
		}

		if (!isSessionsReadyForTerm(fireTerm)) {
			cs.setAcquireStatePending(StateInvalid);
			lockey.pulseAll();
			rpc.Result.setState(StateInvalid);
			return Zeze.Transaction.Procedure.RaftRetry;
		}

		// 先清理等待 Reduce 期间已逻辑释放（CLOSED/REVOKED）的旧 Share；REVOKING 仍保留占位
		boolean reducedAnyOther = pruneReleasedEpochs(cs, fireTerm);
		// 仅移除仍处于 ACTIVE、未超期未吊销、任期匹配且未切代的其他已降级者；严禁剥离已冻结/已替换的旧持有者或自身
		long nowShareBoot = BootClock.bootTimeNanos();
		for (var it = reduceSucceed.iterator(); it.moveToNext(); ) {
			CacheHolder succeed = it.value();
			long succeedEp = succeed.permissionEpoch;
			if (succeedEp != senderEpoch
					&& succeed.leaseState == LeaseState.ACTIVE
					&& succeed.leaderTerm == fireTerm
					&& sessionsByEpoch.get(succeedEp) == succeed
					&& !succeed.isExpired(nowShareBoot)
					&& !leaseCoordinator.isEpochRevokedLocal(succeedEp)
					&& !isInFlightTerminal(succeedEp)) {
				if (cs.getShare().containsKey(succeedEp)) {
					cs.getShare().remove(succeedEp);
					reducedAnyOther = true;
				}
			}
		}

		int remainingShares = cs.getShare().size();
		boolean onlySenderRemains = remainingShares == 0
				|| (senderIsShare && remainingShares == 1 && cs.getShare().containsKey(senderEpoch));
		if (!onlySenderRemains) {
			cs.setAcquireStatePending(StateInvalid);
			if (ENABLE_PERF)
				perf.onOthers("XXX 10 " + StateModify + ' ' + errorFreshAcquire[0]);
			rpc.Result.setState(StateInvalid);
			lockey.pulseAll();
			rpc.setResultCode(errorFreshAcquire[0]
					? StateReduceErrorFreshAcquire
					: AcquireModifyFailed);
			rpc.Result.setReduceTid(reduceTid[0]);
			return 0;
		}

		long aliveRc = sender.checkAliveAndMarkGranted(BootClock.bootTimeNanos(), rpc.requireSender().getSessionId());
		if (aliveRc != 0L) {
			if (reducedAnyOther && aliveRc != Zeze.Transaction.Procedure.RaftRetry) {
				if (cs.getModify() == 0L && cs.getShare().size() == 0) {
					cs.setAcquireStatePending(StateRemoved);
					globalStates.remove(globalTableKey);
					Transaction.requireCurrent().runWhileRollback(() -> {
						if (cs.getAcquireStatePending() == StateRemoved) {
							cs.setAcquireStatePending(StateInvalid);
							lockey.pulseAll();
						}
					});
				} else {
					cs.setAcquireStatePending(StateInvalid);
				}
				lockey.pulseAll();
				rpc.Result.setState(StateInvalid);
				rpc.setResultCode(aliveRc);
				return 0;
			}
			cs.setAcquireStatePending(StateInvalid);
			lockey.pulseAll();
			rpc.Result.setState(StateInvalid);
			return aliveRc;
		}
		cs.setModifyRequestId(grantRequestId(cs, senderEpoch, rpc));
		if (senderIsShare)
			cs.getShare().remove(senderEpoch);
		cs.setModify(senderEpoch);
		cs.setAcquireStatePending(StateInvalid);
		lockey.pulseAll();
		rpc.Result.setReduceTid(reduceTid[0]);
		return 0;
	}

	// Raft Agent 按发送顺序分配持久化递增请求号，重发沿用原号。仅在同一键、同一 epoch 内比较。
	private static long lastGrantRequestId(BCacheState cs, long epoch) {
		if (cs.getModify() == epoch)
			return cs.getModifyRequestId();
		var id = cs.getShare().get(epoch);
		return id != null ? id : 0L;
	}

	private static long grantRequestId(BCacheState cs, long epoch, Acquire rpc) {
		return Math.max(lastGrantRequestId(cs, epoch), rpc.getUnique().getRequestId());
	}

	/** 客户端自愿 Acquire(StateInvalid) 释放：持 lockey 后按 lockey -> sender.lock() 全量校验围栏与租约，严禁过期/吊销中会话提前放锁。 */
	private long voluntaryRelease(Acquire rpc, CacheHolder sender, long generation, long term,
								  long expectedSessionId) throws Exception {
		var gkey = rpc.Argument.getGlobalKey();
		long senderEpoch = sender.permissionEpoch;
		if (!isSessionsReadyForTerm(term)) {
			rpc.Result.setState(StateInvalid);
			return Zeze.Transaction.Procedure.RaftRetry;
		}
		var lockey = Transaction.requireCurrent().addPessimismLock(locks.get(gkey));

		BCacheState cs = globalStates.get(gkey);

		while (cs != null && cs.getAcquireStatePending() == StateRemoving)
			lockey.await();
		if (cs != null && cs.getAcquireStatePending() == StateRemoved) {
			rpc.Result.setState(StateInvalid);
			return Zeze.Transaction.Procedure.RaftRetry;
		}

		long rejectRc = 0L;
		sender.lock();
		try {
			long ep = sender.permissionEpoch;
			if (ep > 0 && leaseCoordinator.isEpochRevokedLocal(ep)) {
				rejectRc = SessionRevoked;
			} else {
				var curRaft = rocks.getRaft();
				if (sender.leaderTerm != activeLeaderTerm
						|| !isSessionsReadyForTerm(term)
						|| !isActiveFreshLeader(curRaft, term)) {
					rejectRc = Zeze.Transaction.Procedure.RaftRetry;
				} else if (ep > 0 && inFlightRevokes.contains(ep)) {
					rejectRc = isActiveFreshLeader(curRaft, term)
							? SessionRevoked : Zeze.Transaction.Procedure.RaftRetry;
				} else if (ep > 0 && inFlightCloses.contains(ep)) {
					rejectRc = NormalCloseUnbindFail;
				} else if (sender.leaseState != LeaseState.ACTIVE) {
					rejectRc = sender.resolveInactiveErrorCode();
				} else if (sender.generation != generation || sender.sessionId != expectedSessionId) {
					rejectRc = BindConflict;
				} else if (sender.isExpired(BootClock.bootTimeNanos())) {
					rejectRc = isActiveFreshLeader(curRaft, term)
							? SessionRevoked : Zeze.Transaction.Procedure.RaftRetry;
				}
			}
		} finally {
			sender.unlock();
		}
		if (rejectRc != 0L) {
			rpc.Result.setState(StateInvalid);
			return rejectRc;
		}
		// 已应用过的自愿释放重发幂等返回当前状态，绝不撤销更晚的授权。
		if (isAcquireAlreadyApplied(rpc)) {
			rpc.Result.setState(cs != null ? getSenderCacheState(cs, sender) : StateInvalid);
			rpc.setResultCode(0);
			return 0;
		}
		// 记录原本不存在：免走一次无效 Raft Remove 共识直接返回 StateInvalid。
		if (cs == null) {
			rpc.Result.setState(StateInvalid);
			rpc.setResultCode(0);
			return 0;
		}
		// 淘汰释放超时后同一会话可能已重新获权。旧释放不得撤销更晚的授权。
		if (rpc.getUnique().getRequestId() <= lastGrantRequestId(cs, senderEpoch)
				|| cs.getAcquireStatePending() == StateShare || cs.getAcquireStatePending() == StateModify) {
			if (isDebugEnabled)
				logger.debug("Release 0 {} {} {}", sender, gkey, cs);
			rpc.Result.setState(getSenderCacheState(cs, sender));
			rpc.setResultCode(0);
			return 0;
		}

		cs.setAcquireStatePending(StateRemoving);
		Transaction.requireCurrent().runWhileRollback(() -> {
			if (cs.getAcquireStatePending() == StateRemoving) {
				cs.setAcquireStatePending(StateInvalid);
				lockey.pulseAll();
			}
		});

		pruneReleasedEpochs(cs, term);
		if (cs.getModify() == senderEpoch)
			cs.setModify(0L);
		cs.getShare().remove(senderEpoch);

		if (cs.getModify() == 0L && cs.getShare().size() == 0) {
			cs.setAcquireStatePending(StateRemoved);
			globalStates.remove(gkey);
			Transaction.requireCurrent().runWhileRollback(() -> {
				if (cs.getAcquireStatePending() == StateRemoved) {
					cs.setAcquireStatePending(StateInvalid);
					lockey.pulseAll();
				}
			});
		} else {
			cs.setAcquireStatePending(StateInvalid);
		}
		lockey.pulseAll();
		rpc.Result.setState(StateInvalid);
		rpc.setResultCode(0);
		return 0;
	}

	// 供单测直接调用验证 StateRemoved 事务回滚复位逻辑
	@SuppressWarnings("unused")
	private long release(CacheHolder sender, Binary gkey) throws Exception {
		var raft = rocks.getRaft();
		long term = raft != null ? raft.getLogSequence().getTerm() : -1;
		long gen = sender.generation;
		var procedure = rocks.newProcedure(() -> {
			int state = release(sender, gkey, false, gen, term);
			var curRaft = rocks.getRaft();
			if (state != StateInvalid || sender.generation != gen
					|| curRaft == null || !curRaft.isLeader() || curRaft.getLogSequence().getTerm() != term)
				return Zeze.Transaction.Procedure.RaftRetry;
			return 0L;
		});
		procedure.setExpectedTerm(term);
		return procedure.call();
	}

	@SuppressWarnings("unused")
	private int release(CacheHolder sender, Binary gkey, boolean noWait) throws InterruptedException {
		var raft = rocks.getRaft();
		return release(sender, gkey, noWait, sender.generation,
				raft != null ? raft.getLogSequence().getTerm() : -1);
	}

	private int release(CacheHolder sender, Binary gkey, boolean noWait, long generation, long term)
			throws InterruptedException {
		long senderEpoch = sender.permissionEpoch;
		var lockey = Transaction.requireCurrent().addPessimismLock(locks.get(gkey));

		BCacheState cs = globalStates.getOrAdd(gkey);

		while (cs.getAcquireStatePending() != StateInvalid && cs.getAcquireStatePending() != StateRemoved) {
			switch (cs.getAcquireStatePending()) {
			case StateShare:
			case StateModify:
				if (isDebugEnabled)
					logger.debug("Release 0 {} {} {}", sender, gkey, cs);
				if (noWait)
					return getSenderCacheState(cs, sender);
				break;
			case StateRemoving:
				break;
			}
			lockey.await();
		}
		if (cs.getAcquireStatePending() == StateRemoved)
			return StateRemoved; // 外层 Procedure 将非 StateInvalid 转为 RaftRetry。
		var raft = rocks.getRaft();
		if (sender.generation != generation || raft == null || !raft.isLeader()
				|| raft.getLogSequence().getTerm() != term)
			return getSenderCacheState(cs, sender);
		cs.setAcquireStatePending(StateRemoving);
		Transaction.requireCurrent().runWhileRollback(() -> {
			if (cs.getAcquireStatePending() == StateRemoving) {
				cs.setAcquireStatePending(StateInvalid);
				lockey.pulseAll();
			}
		});

		if (cs.getModify() == senderEpoch)
			cs.setModify(0L);
		cs.getShare().remove(senderEpoch);

		if (cs.getModify() == 0L && cs.getShare().size() == 0) {
			cs.setAcquireStatePending(StateRemoved);
			globalStates.remove(gkey);
			Transaction.requireCurrent().runWhileRollback(() -> {
				if (cs.getAcquireStatePending() == StateRemoved) {
					cs.setAcquireStatePending(StateInvalid);
					lockey.pulseAll();
				}
			});
		} else {
			cs.setAcquireStatePending(StateInvalid);
		}
		lockey.pulseAll();
		return StateInvalid;
	}

	private static int getSenderCacheState(BCacheState cs, CacheHolder sender) {
		long ep = sender.permissionEpoch;
		if (ep <= 0L)
			return StateInvalid;
		if (cs.getModify() == ep)
			return StateModify;
		if (cs.getShare().containsKey(ep))
			return StateShare;
		return StateInvalid;
	}

	private void scheduleDeadKeySweep(long fireTerm) {
		if (closed || !deadKeySweeping.compareAndSet(false, true))
			return;
		try {
			Task.executeInDbIoPool(() -> {
				try {
					sweepDeadGlobalKeys(fireTerm);
				} finally {
					deadKeySweeping.set(false);
				}
			});
		} catch (Throwable ex) {
			deadKeySweeping.set(false);
			logger.warn("submit sweepDeadGlobalKeys failed", ex);
		}
	}

	/** 供单测确定性触发一次死记录清扫并返回本次清理条数。 */
	long triggerDeadKeySweepNowForTest() {
		long term = activeLeaderTerm;
		if (term <= 0L || !isSessionsReadyForTerm(term))
			return 0L;
		long before = sweptDeadKeysCount.get();
		sweepDeadGlobalKeys(term);
		return sweptDeadKeysCount.get() - before;
	}

	/**
	 * 低优先级后台分页清扫 Global 表中全部持有者已终结的死记录：
	 * 每次使用 {@code fillCache=false} 游标分页扫描后**先关闭 RocksIterator**，再在迭代器外按小批发起 Raft 事务，
	 * 彻底杜绝持 {@code openIterators} 请求 {@code raft.lock()} 与 {@code Rocks.restore()} 构成 AB-BA 死锁及 UAF。
	 */
	private void sweepDeadGlobalKeys(long fireTerm) {
		var raft = rocks.getRaft();
		if (closed || !isActiveFreshLeader(raft, fireTerm) || !isSessionsReadyForTerm(fireTerm))
			return;
		long retiredSnapshot = retiredEpochCount.get();
		boolean completedAll = true;
		byte @Nullable [] cursor = null;
		var pageDeadKeys = new ArrayList<Binary>(256);
		try (var readOpts = new ReadOptions().setFillCache(false)) {
			while (!closed && isActiveFreshLeader(raft, fireTerm) && isSessionsReadyForTerm(fireTerm)) {
				pageDeadKeys.clear();
				boolean[] aborted = new boolean[1];
				byte @Nullable [] nextCursor = globalStates.walkPage(readOpts, cursor, 256, (key, cs) -> {
					if (closed || !isActiveFreshLeader(raft, fireTerm) || !isSessionsReadyForTerm(fireTerm)) {
						aborted[0] = true;
						return false;
					}
					if (isAllEpochsLogicallyReleased(cs, fireTerm))
						pageDeadKeys.add(key);
					return true;
				});
				if (aborted[0]) {
					completedAll = false;
					break;
				}
				// RocksIterator 已在 walkPage 返回前关闭，此刻安全提交小批 Raft 删除事务
				for (int i = 0; i < pageDeadKeys.size(); i += 64) {
					if (closed || !isActiveFreshLeader(raft, fireTerm) || !isSessionsReadyForTerm(fireTerm)) {
						completedAll = false;
						break;
					}
					var sub = pageDeadKeys.subList(i, Math.min(i + 64, pageDeadKeys.size()));
					if (!deleteDeadGlobalBatch(sub, fireTerm))
						completedAll = false;
				}
				if (nextCursor == null || !completedAll)
					break;
				cursor = nextCursor;
			}
			if (closed || !isActiveFreshLeader(raft, fireTerm) || !isSessionsReadyForTerm(fireTerm))
				completedAll = false;
		} catch (Throwable ex) {
			completedAll = false;
			if (!closed)
				logger.warn("sweepDeadGlobalKeys walkPage failed", ex);
		}
		if (completedAll) {
			lastSweptRetiredCount.accumulateAndGet(retiredSnapshot, Math::max);
			lastSweepBootNanos.set(BootClock.bootTimeNanos());
		}
	}

	private boolean isAllEpochsLogicallyReleased(BCacheState cs, long expectedTerm) {
		long modEp = cs.getModify();
		if (modEp > 0L && !isEpochLogicallyReleased(modEp, expectedTerm))
			return false;
		for (long ep : cs.getShare().keys()) {
			if (ep > 0L && !isEpochLogicallyReleased(ep, expectedTerm))
				return false;
		}
		return true;
	}

	private boolean deleteDeadGlobalBatch(List<Binary> keys, long fireTerm) {
		var raft = rocks.getRaft();
		if (closed || keys.isEmpty() || !isActiveFreshLeader(raft, fireTerm) || !isSessionsReadyForTerm(fireTerm))
			return false;
		var sorted = new ArrayList<Binary>(keys);
		sorted.sort(Binary::compareTo);
		try {
			var removedKeys = new ArrayList<Binary>(sorted.size());
			var proc = rocks.newProcedure(() -> {
				removedKeys.clear();
				var curRaft = rocks.getRaft();
				if (closed || !isActiveFreshLeader(curRaft, fireTerm) || !isSessionsReadyForTerm(fireTerm))
					return Zeze.Transaction.Procedure.RaftRetry;
				for (var key : sorted) {
					var lockey = Transaction.requireCurrent().addPessimismLock(locks.get(key));
					var cs = globalStates.get(key);
					if (cs == null || cs.getAcquireStatePending() != StateInvalid)
						continue;
					pruneReleasedEpochs(cs, fireTerm);
					if (cs.getModify() == 0L && cs.getShare().size() == 0) {
						cs.setAcquireStatePending(StateRemoved);
						globalStates.remove(key);
						Transaction.requireCurrent().runWhileRollback(() -> {
							if (cs.getAcquireStatePending() == StateRemoved) {
								cs.setAcquireStatePending(StateInvalid);
								lockey.pulseAll();
							}
						});
						removedKeys.add(key);
					}
				}
				return 0L;
			});
			proc.setExpectedTerm(fireTerm);
			if (proc.call() == 0L) {
				if (!removedKeys.isEmpty()) {
					sweptDeadKeysCount.addAndGet(removedKeys.size());
					// 无上限模式（cacheCapacity <= 0）下主动清理空闲的空 Record 壳，防止内存滞留
					if (globalStates.getCacheCapacity() <= 0) {
						for (var removedKey : removedKeys)
							globalStates.evictEmptyRecordIfUnused(removedKey);
					}
				}
				return true;
			}
			return false;
		} catch (Throwable ex) {
			if (!closed)
				logger.warn("deleteDeadGlobalBatch failed, size={}", sorted.size(), ex);
			return false;
		}
	}

	@Override
	protected long ProcessLoginRequest(Login rpc) throws Exception {
		var socket = rpc.requireSender();
		var raft = rocks.getRaft();
		long term = activeLeaderTerm;
		if (!isActiveFreshLeader(raft, term)) {
			rpc.SendResultCode(Zeze.Transaction.Procedure.RaftRetry);
			return 0;
		}
		int serverId = rpc.Argument.getServerId();
		long instanceId = rpc.Argument.getInstanceId();
		long exitedInstanceId = rpc.Argument.getExitedInstanceId();
		int hashIndex = rpc.Argument.getGlobalCoordinatorHashIndex();
		int reqShardCount = rpc.Argument.getShardCount();
		if (!GlobalCoordinatorConst.isLoginShardValid(
				hashIndex, reqShardCount, leaseCoordinator.getShardIndex(), leaseCoordinator.getShardCount())) {
			logger.error("Raft Login rejected (shard mismatch): serverId={} clientShard={}/{} actualShard={}/{}",
					serverId, hashIndex, reqShardCount,
					leaseCoordinator.getShardIndex(), leaseCoordinator.getShardCount());
			rpc.SendResultCode(ShardMismatch);
			return 0;
		}

		var slotLock = serverSlotLock(serverId);
		slotLock.lock();
		try {
			if (!isActiveFreshLeader(raft, term)) {
				rpc.SendResultCode(Zeze.Transaction.Procedure.RaftRetry);
				return 0;
			}
			if (socket.isClosed()) {
				rpc.SendResultCode(LoginBindSocketFail);
				return 0;
			}
			var existingUserState = socket.getUserState();
			if (existingUserState instanceof CacheHolder existingHolder) {
				if (existingHolder.serverId != serverId) {
					rpc.SendResultCode(LoginBindSocketFail);
					return 0;
				}
				// 幂等重发同一连接上的 Login（Raft Agent 重发场景）：必须复验多数派新鲜度、任期一致、未过期且未吊销
				if (existingHolder.leaseState == LeaseState.ACTIVE
						&& (instanceId == 0 || existingHolder.instanceId == instanceId)) {
					if (!isActiveFreshLeader(raft, term) || existingHolder.leaderTerm != term) {
						rpc.SendResultCode(Zeze.Transaction.Procedure.RaftRetry);
						return 0;
					}
					boolean resendValid = false;
					boolean notFresh = false;
					existingHolder.lock();
					try {
						long nowBoot = BootClock.bootTimeNanos();
						if (!isActiveFreshLeader(raft, term) || existingHolder.leaderTerm != term) {
							notFresh = true;
						} else if (existingHolder.leaseState == LeaseState.ACTIVE
								&& !existingHolder.isExpired(nowBoot)
								&& (existingHolder.permissionEpoch <= 0
								|| (!leaseCoordinator.isEpochRevokedLocal(existingHolder.permissionEpoch)
								&& !isInFlightTerminal(existingHolder.permissionEpoch)))) {
							existingHolder.refreshActiveLocked(nowBoot);
							existingHolder.setDebugMode(rpc.Argument.isDebugMode());
							resendValid = true;
						}
					} finally {
						existingHolder.unlock();
					}
					if (notFresh) {
						rpc.SendResultCode(Zeze.Transaction.Procedure.RaftRetry);
						return 0;
					}
					if (resendValid) {
						fillLoginResult(rpc, existingHolder.permissionEpoch);
						rpc.SendResultCode(0);
						return 0;
					}
					boolean locallyRevoked = existingHolder.permissionEpoch > 0
							&& leaseCoordinator.isEpochRevokedLocal(existingHolder.permissionEpoch);
					if (!locallyRevoked && existingHolder.permissionEpoch > 0
							&& inFlightCloses.contains(existingHolder.permissionEpoch)) {
						rpc.SendResultCode(NormalCloseUnbindFail);
						return 0;
					}
					rpc.SendResultCode(locallyRevoked || isActiveFreshLeader(raft, term)
							? SessionRevoked
							: Zeze.Transaction.Procedure.RaftRetry);
					return 0;
				}
			}

			var old = sessions.get(serverId);
			if (old != null && old.leaderTerm != term) {
				// A->B->A 重选后旧任期 CacheHolder 携带着过期的 activeBootNanos，必须先驱逐再走新任期重连窗口门禁
				old.lock();
				try {
					old.leaseState = LeaseState.REVOKING;
					old.kickLocked();
				} finally {
					old.unlock();
				}
				sessions.remove(serverId, old);
				if (old.permissionEpoch > 0)
					sessionsByEpoch.remove(old.permissionEpoch, old);
				old = null;
			}
			long oldEpochToRevoke = 0L;
			long oldInstanceId = 0L;
			boolean oldHadGrants = false;
			boolean storedCleanRetry = false;
			if (old != null) {
				// 先只读预检，未过回收期、无死亡证明且本地尚未标吊销时先查 DB 控制面（兼容切主后 localRevokedEpochs 为空），
				// 仍未吊销才拒绝，不提前冻结/踢出 old
				boolean needDbRevokeProbe = false;
				long probeEpoch = 0L;
				old.lock();
				try {
					boolean alreadyExpired = old.isExpired(BootClock.bootTimeNanos());
					boolean alreadyRevoked = old.permissionEpoch > 0
							&& leaseCoordinator.isEpochRevokedLocal(old.permissionEpoch);
					boolean sameEmptyRetry = instanceId != 0 && old.instanceId == instanceId && !old.everGranted;
					boolean deathProof = sameEmptyRetry || (exitedInstanceId != 0 && exitedInstanceId == old.instanceId);
					if (!alreadyExpired && !deathProof && !alreadyRevoked) {
						if (old.permissionEpoch > 0) {
							needDbRevokeProbe = true;
							probeEpoch = old.permissionEpoch;
						} else {
							rpc.SendResultCode(LoginBindSocketFail);
							return 0;
						}
					}
				} finally {
					old.unlock();
				}
				if (needDbRevokeProbe) {
					boolean revokedInDb;
					try {
						revokedInDb = leaseCoordinator.isEpochRevoked(probeEpoch);
					} catch (Throwable ex) {
						logger.warn("Raft Login isEpochRevoked transient error for old epoch={}", probeEpoch, ex);
						rpc.SendResultCode(Zeze.Transaction.Procedure.RaftRetry);
						return 0;
					}
					if (!revokedInDb) {
						rpc.SendResultCode(LoginBindSocketFail);
						return 0;
					}
				}
			} else {
				// 兜底检查 Raft 存储中是否有历史活跃租约（如刚切主尚未执行 rebuildSessionsFromStorage）
				var storedLease = sessionLeases.selectDirty(serverId);
				if (storedLease != null && storedLease.getState() == LEASE_STATE_ACTIVE
						&& storedLease.getPermissionEpoch() > 0) {
					boolean deathProof = exitedInstanceId != 0 && exitedInstanceId == storedLease.getInstanceId();
					var curLeadership = leadership;
					boolean windowElapsed = curLeadership != null && curLeadership.reconnectWindowElapsed(
							term, BootClock.bootTimeNanos(), leaseCoordinator.getGlobalReclaimTimeoutMs());
					storedCleanRetry = storedLease.isGrantPending() && instanceId != 0
							&& storedLease.getInstanceId() == instanceId && !windowElapsed;
					if (!storedCleanRetry && !deathProof && !windowElapsed) {
						boolean revoked;
						try {
							revoked = leaseCoordinator.isEpochRevoked(storedLease.getPermissionEpoch());
						} catch (Throwable ex) {
							logger.warn("Raft Login isEpochRevoked transient error for epoch={}",
									storedLease.getPermissionEpoch(), ex);
							rpc.SendResultCode(Zeze.Transaction.Procedure.RaftRetry);
							return 0;
						}
						if (!revoked) {
							rpc.SendResultCode(LoginBindSocketFail);
							return 0;
						}
					}
					if (!isActiveFreshLeader(raft, term)) {
						rpc.SendResultCode(Zeze.Transaction.Procedure.RaftRetry);
						return 0;
					}
					oldEpochToRevoke = storedLease.getPermissionEpoch();
					oldInstanceId = storedLease.getInstanceId();
					oldHadGrants = !storedLease.isGrantPending();
				}
			}

			// 1. 复核新鲜领导权与新连接存活后，在 old.lock() 内原子抢占 inFlightRevokes 再读 everGranted，
			//    杜绝并发 Acquire 在释放 old.lock() 后到登记 inFlightRevokes 前的窗口获授 Modify 导致跳过 DB 墓碑！
			if (!isActiveFreshLeader(raft, term)) {
				rpc.SendResultCode(Zeze.Transaction.Procedure.RaftRetry);
				return 0;
			}
			if (socket.isClosed() || socket.getUserState() != null) {
				rpc.SendResultCode(LoginBindSocketFail);
				return 0;
			}
			long claimedOldEpoch = 0L;
			boolean claimedAsClose = false;
			boolean retiredOldEpoch = false;
			try {
				if (old != null) {
					old.lock();
					try {
						long ep = old.permissionEpoch;
						boolean alreadyExpired = old.isExpired(BootClock.bootTimeNanos());
						boolean alreadyRevoked = ep > 0 && leaseCoordinator.isEpochRevokedLocal(ep);
						boolean sameEmptyRetry = instanceId != 0 && old.instanceId == instanceId && !old.everGranted;
						boolean deathProof = sameEmptyRetry || (exitedInstanceId != 0 && exitedInstanceId == old.instanceId);
						if (!alreadyExpired && !deathProof && !alreadyRevoked) {
							rpc.SendResultCode(LoginBindSocketFail);
							return 0;
						}
						// 抗 GC 停顿（t2 >= t1）：在判定过期之后、登记在途终结互斥与执行吊销之前复核仍为新鲜主节点，
						// 既严禁失权旧 Leader 跨任期吊销健康 GS，又避免被拒 Login 污染在途状态误杀健康 GS！
						if (!isActiveFreshLeader(raft, term)) {
							rpc.SendResultCode(Zeze.Transaction.Procedure.RaftRetry);
							return 0;
						}
						// 仅在全部准入校验通过后仍在 old.lock() 内原子抢占在途终结互斥再读 everGranted：
						// 纯空会话重试（sameEmptyRetry 且未过期未吊销）归入 inFlightCloses，避免误发 SessionRevoked；
						// 已过期/已吊销/有死亡证明的替换归入 inFlightRevokes。
						if (ep > 0) {
							boolean cleanRetry = sameEmptyRetry && !alreadyExpired && !alreadyRevoked;
							boolean claimed = cleanRetry ? tryClaimInFlightClose(ep) : tryClaimInFlightRevoke(ep);
							if (!claimed) {
								rpc.SendResultCode(BindConflict);
								return 0;
							}
							claimedOldEpoch = ep;
							claimedAsClose = cleanRetry;
						}
						oldEpochToRevoke = ep;
						oldInstanceId = old.instanceId;
						oldHadGrants = old.everGranted;
					} finally {
						old.unlock();
					}
				} else if (oldEpochToRevoke > 0) {
					claimedAsClose = storedCleanRetry && !leaseCoordinator.isEpochRevokedLocal(oldEpochToRevoke);
					boolean claimed = claimedAsClose ? tryClaimInFlightClose(oldEpochToRevoke)
							: tryClaimInFlightRevoke(oldEpochToRevoke);
					if (!claimed) {
						// 后台守护正在吊销同一旧代次：避免重叠操作与状态分叉，返回 BindConflict 由客户端重试
						rpc.SendResultCode(BindConflict);
						return 0;
					}
					claimedOldEpoch = oldEpochToRevoke;
				}

				boolean oldRevoked = (old != null && old.leaseState == LeaseState.REVOKING)
						|| (oldEpochToRevoke > 0 && leaseCoordinator.isEpochRevokedLocal(oldEpochToRevoke));
				// 本地吊销标记只能阻止旧会话继续使用。控制面可能已登记吊销，但部分业务库尚未写完墓碑。
				// 只要旧代次可能获过权，就在替换前幂等补齐全部栅栏，失败时保留旧锁。
				if (oldEpochToRevoke > 0 && (oldHadGrants || oldRevoked)) {
					if (!isActiveFreshLeader(raft, term)) {
						rpc.SendResultCode(Zeze.Transaction.Procedure.RaftRetry);
						return 0;
					}
					try {
						leaseCoordinator.revokeSyncForRaft(term, oldEpochToRevoke);
					} catch (LeaseControlPlane.TermPreemptedException preempted) {
						logger.warn("Raft Login revokeSyncForRaft preempted for old epoch={} term={}: {}",
								oldEpochToRevoke, term, preempted.getMessage());
						rpc.SendResultCode(Zeze.Transaction.Procedure.RaftRetry);
						return 0;
					} catch (Throwable ex) {
						logger.fatal("Raft Login revokeSync failed for old epoch={}", oldEpochToRevoke, ex);
						rpc.SendResultCode(LoginBindSocketFail);
						return 0;
					}
					oldRevoked = true;
				}

				// 仅在吊销确认成功（或无需吊销）后才冻结踢出并从 sessions 摘除 old（仍保留在 sessionsByEpoch 直到新租约或旧终态写入 Raft）
				if (old != null) {
					old.lock();
					try {
						old.leaseState = oldRevoked ? LeaseState.REVOKING : LeaseState.CLOSING;
						old.kickLocked();
					} finally {
						old.unlock();
					}
					sessions.remove(serverId, old);
				}

				long allocatedNewEpoch = 0L;
				Procedure.CommitOutcome newEpochOutcome = Procedure.CommitOutcome.NOT_COMMITTED;
				boolean boundNewLease = false;
				inFlightLoginAllocations.incrementAndGet();
				loginAllocationSeq.incrementAndGet();
				try {
					if (socket.isClosed() || socket.getUserState() != null) {
						rpc.SendResultCode(LoginBindSocketFail);
						return 0;
					}

					// 2. 分配全局单调新 permissionEpoch（带控制面任期围栏）并经单次 Raft 提交替换 SessionLease（旧代次随之 O(1) 失效）
					long newEpoch;
					try {
						newEpoch = leaseCoordinator.allocateEpochForRaft(term, serverId, instanceId);
					} catch (LeaseControlPlane.TermPreemptedException preempted) {
						logger.warn("Raft Login allocateEpochForRaft preempted serverId={} term={}: {}",
								serverId, term, preempted.getMessage());
						rpc.SendResultCode(Zeze.Transaction.Procedure.RaftRetry);
						return 0;
					} catch (Throwable ex) {
						logger.warn("Raft Login allocateEpochForRaft transient failure serverId={} term={}",
								serverId, term, ex);
						rpc.SendResultCode(Zeze.Transaction.Procedure.RaftRetry);
						return 0;
					}
					if (newEpoch <= 0 || sessionsByEpoch.containsKey(newEpoch)) {
						// 碰撞代次可能属于其他活跃会话，绝不能进入本次 Login 的注销补偿。
						logger.error("Raft Login duplicate or invalid epoch={} serverId={}", newEpoch, serverId);
						rpc.SendResultCode(Zeze.Transaction.Procedure.RaftRetry);
						return 0;
					}
					allocatedNewEpoch = newEpoch;
					newEpochOutcome = Procedure.CommitOutcome.UNKNOWN;
					var leaseRes = persistSessionLeaseStateWithOutcome(
							serverId, newEpoch, instanceId, LEASE_STATE_ACTIVE, term, 0L);
					newEpochOutcome = leaseRes.outcome();
					if (leaseRes.code() != 0) {
						rpc.SendResultCode(leaseRes.code());
						return 0;
					}
					// 新租约已提交 Raft，无论 old 是否仍在 sessions 中，一律按 oldEpochToRevoke 注销 sessionsByEpoch 僵尸句柄防永久死锁！
					if (finalizeRetiredOldEpoch(old, oldEpochToRevoke, oldRevoked))
						retiredOldEpoch = true;
					// 仅在新租约已写入 Raft 后才同步注销无需吊销的旧空代次，避免切主前延迟异步任务误删或丢失清理
					if (!oldRevoked && oldEpochToRevoke > 0)
						leaseCoordinator.markClosedCleanlySyncForRaft(term, oldEpochToRevoke);

					var newLease = new CacheHolder(this, serverId, instanceId, newEpoch, term);
					newLease.setDebugMode(rpc.Argument.isDebugMode());
					if (!newLease.bindInitialSocket(socket, hashIndex)) {
						rpc.SendResultCode(LoginBindSocketFail);
						return 0;
					}
					registerSessionLocked(newLease);
					boundNewLease = true;

					fillLoginResult(rpc, newEpoch);
					rpc.SendResultCode(0);
					logger.info("Login {} {} epoch={}.", raft.getName(), rpc.getSender(), newEpoch);
					return 0;
				} finally {
					// 凡已分配但未成功绑定上线的新 epoch，必须严格区分 COMMITTED / NOT_COMMITTED / UNKNOWN：
					// 仅当确定未写入 Raft，或已提交 ACTIVE 且补写 CLOSED 亦确认提交时，才允许注销控制面，
					// 杜绝“控制面已注销、Raft 仍为或后续变为 ACTIVE”的状态分裂。
					if (allocatedNewEpoch > 0 && !boundNewLease) {
						boolean canCleanCloseControlPlane = (newEpochOutcome == Procedure.CommitOutcome.NOT_COMMITTED);
						if (newEpochOutcome == Procedure.CommitOutcome.COMMITTED) {
							try {
								var closeRes = persistSessionLeaseStateWithOutcome(serverId, allocatedNewEpoch, instanceId,
										LEASE_STATE_CLOSED, term, allocatedNewEpoch);
								canCleanCloseControlPlane = closeRes.code() == 0
										&& closeRes.outcome() == Procedure.CommitOutcome.COMMITTED;
							} catch (Throwable ex) {
								logger.warn("Login abort cleanup persistSessionLeaseState(new) failed serverId={} newEpoch={}",
										serverId, allocatedNewEpoch, ex);
							}
							if (!canCleanCloseControlPlane) {
								// Raft 已落盘 ACTIVE 但补写 CLOSED 未确认成功：不提前注销控制面，
								// 挂入 CLOSING 句柄交由 rebuildSessionsFromStorage(pendingTerminals) 持续对账收尾。
								var stranded = new CacheHolder(this, serverId, instanceId, allocatedNewEpoch, term);
								stranded.leaseState = LeaseState.CLOSING;
								sessionsByEpoch.putIfAbsent(allocatedNewEpoch, stranded);
							}
						} else if (newEpochOutcome == Procedure.CommitOutcome.UNKNOWN) {
							pendingLoginChecks.add(serverId);
							logger.warn("Login abort with UNKNOWN Raft SessionLease outcome: keep control-plane epoch"
											+ " active for reconciliation serverId={} newEpoch={} term={}",
									serverId, allocatedNewEpoch, term);
						}
						if (canCleanCloseControlPlane)
							leaseCoordinator.markClosedCleanlySyncForRaft(term, allocatedNewEpoch);
					}
					// 若旧租约已完成吊销但新租约确定未提交即中止，落盘推进旧 SessionLease 状态并完成 O(1) 注销，杜绝 ReLogin 复活旧代
					if (newEpochOutcome == Procedure.CommitOutcome.NOT_COMMITTED && oldEpochToRevoke > 0) {
						try {
							long persistOldRc = persistSessionLeaseState(serverId, oldEpochToRevoke, oldInstanceId,
									oldRevoked ? LEASE_STATE_REVOKED : LEASE_STATE_CLOSED, term, oldEpochToRevoke);
							if (persistOldRc == 0) {
								if (finalizeRetiredOldEpoch(old, oldEpochToRevoke, oldRevoked))
									retiredOldEpoch = true;
								if (!oldRevoked)
									leaseCoordinator.markClosedCleanlySyncForRaft(term, oldEpochToRevoke);
							}
						} catch (Throwable ex) {
							logger.warn("Login abort cleanup persistSessionLeaseState failed serverId={} oldEpoch={}",
									serverId, oldEpochToRevoke, ex);
						}
					}
					inFlightLoginAllocations.decrementAndGet();
				}
			} finally {
				if (claimedOldEpoch > 0) {
					if (claimedAsClose)
						releaseInFlightClose(claimedOldEpoch);
					else
						releaseInFlightRevoke(claimedOldEpoch);
				}
				if (retiredOldEpoch)
					publishRetiredEpoch();
			}
		} finally {
			slotLock.unlock();
		}
	}

	private boolean finalizeRetiredOldEpoch(@Nullable CacheHolder old, long oldEpoch, boolean oldRevoked) {
		if (oldEpoch <= 0L)
			return false;
		var holder = old != null ? old : sessionsByEpoch.get(oldEpoch);
		if (holder != null) {
			holder.lock();
			try {
				holder.leaseState = oldRevoked ? LeaseState.REVOKED : LeaseState.CLOSED;
			} finally {
				holder.unlock();
			}
			return unregisterEpochOnTerminal(holder);
		}
		return true;
	}

	private void fillLoginResult(Login rpc, long permissionEpoch) {
		rpc.Result.setMaxNetPing(globalConfig.maxNetPing);
		rpc.Result.setServerProcessTime(globalConfig.serverProcessTime);
		rpc.Result.setServerReleaseTimeout(globalConfig.serverReleaseTimeout);
		rpc.Result.setLeaseEnabled(true);
		rpc.Result.setPermissionEpoch(permissionEpoch);
		rpc.Result.setLeaseDurationMs(leaseCoordinator.getLeaseDurationMs());
		rpc.Result.setFenceSlotCount(leaseCoordinator.getFenceSlotCount());
		rpc.Result.setDeploymentId(leaseCoordinator.getDeploymentId());
		rpc.Result.setShardIndex(leaseCoordinator.getShardIndex());
		rpc.Result.setShardCount(leaseCoordinator.getShardCount());
	}

	@Override
	protected long ProcessReLoginRequest(ReLogin rpc) {
		var socket = rpc.requireSender();
		var raft = rocks.getRaft();
		long curTerm = activeLeaderTerm;
		if (!isActiveFreshLeader(raft, curTerm)) {
			rpc.SendResultCode(Zeze.Transaction.Procedure.RaftRetry);
			return 0;
		}
		int serverId = rpc.Argument.getServerId();
		long instanceId = rpc.Argument.getInstanceId();
		long reqEpoch = rpc.Argument.getPermissionEpoch();
		int reqHashIndex = rpc.Argument.getGlobalCoordinatorHashIndex();
		int reqShardCount = rpc.Argument.getShardCount();
		if (!GlobalCoordinatorConst.isLoginShardValid(
				reqHashIndex, reqShardCount, leaseCoordinator.getShardIndex(), leaseCoordinator.getShardCount())) {
			logger.error("Raft ReLogin rejected (shard mismatch): serverId={} clientShard={}/{} actualShard={}/{}",
					serverId, reqHashIndex, reqShardCount,
					leaseCoordinator.getShardIndex(), leaseCoordinator.getShardCount());
			rpc.SendResultCode(ShardMismatch);
			return 0;
		}
		if (reqEpoch > 0) {
			try {
				if (leaseCoordinator.isEpochRevoked(reqEpoch)) {
					rpc.SendResultCode(SessionRevoked);
					return 0;
				}
			} catch (Throwable ex) {
				logger.warn("ProcessReLogin isEpochRevoked DB check failed for epoch={}, returning RaftRetry", reqEpoch, ex);
				rpc.SendResultCode(Zeze.Transaction.Procedure.RaftRetry);
				return 0;
			}
		}

		var slotLock = serverSlotLock(serverId);
		CacheHolder expiredToRevoke = null;
		slotLock.lock();
		try {
			// 跨同步 DB I/O 与等锁期间可能已退位，锁内必须复核任期与多数派新鲜度，严防已退位 Follower 放行 ReLogin
			if (!isActiveFreshLeader(raft, curTerm)) {
				rpc.SendResultCode(Zeze.Transaction.Procedure.RaftRetry);
				return 0;
			}
			// 锁内即时复检本地吊销集合，堵死外部预检后并发 Login/Reclaim 吊销的窗口
			if (reqEpoch > 0 && leaseCoordinator.isEpochRevokedLocal(reqEpoch)) {
				rpc.SendResultCode(SessionRevoked);
				return 0;
			}
			var active = sessions.get(serverId);
			if (active != null && active.leaderTerm != curTerm) {
				// 切主后尚未完成异步 reconcile 时直接按新任期清理陈旧内存句柄并从 Raft SessionLease 重建
				active.lock();
				try {
					active.leaseState = LeaseState.REVOKING;
					active.kickLocked();
				} finally {
					active.unlock();
				}
				sessions.remove(serverId, active);
				if (active.permissionEpoch > 0)
					sessionsByEpoch.remove(active.permissionEpoch, active);
				active = null;
			}
			if (active == null) {
				// 切主后可能尚未运行 rebuildSessionsFromStorage，按需从 Raft SessionLease 恢复
				var stored = sessionLeases.selectDirty(serverId);
				if (stored != null && stored.getState() == LEASE_STATE_ACTIVE && stored.getPermissionEpoch() > 0) {
					long storedEpoch = stored.getPermissionEpoch();
					if (leaseCoordinator.isEpochRevokedLocal(storedEpoch)) {
						rpc.SendResultCode(SessionRevoked);
						return 0;
					}
					if (inFlightCloses.contains(storedEpoch)) {
						rpc.SendResultCode(NormalCloseUnbindFail);
						return 0;
					}
					if (inFlightRevokes.contains(storedEpoch)) {
						rpc.SendResultCode(BindConflict);
						return 0;
					}
					if (storedEpoch != reqEpoch) {
						try {
							if (leaseCoordinator.isEpochRevoked(storedEpoch)) {
								rpc.SendResultCode(SessionRevoked);
								return 0;
							}
						} catch (Throwable ex) {
							logger.warn("ProcessReLogin isEpochRevoked DB check failed for storedEpoch={}, returning RaftRetry",
									storedEpoch, ex);
							rpc.SendResultCode(Zeze.Transaction.Procedure.RaftRetry);
							return 0;
						}
						// 内层同步 DB I/O 期间可能退位或失联多数派，必须再次复核领导权与多数派新鲜度
						if (!isActiveFreshLeader(raft, curTerm)) {
							rpc.SendResultCode(Zeze.Transaction.Procedure.RaftRetry);
							return 0;
						}
						// 不匹配的陈旧 ReLogin 严禁提前构造并插入新 CacheHolder 刷新 35s 过期时钟
						rpc.SendResultCode(EpochMismatch);
						return 0;
					}
					if (stored.getInstanceId() != 0 && instanceId != stored.getInstanceId()) {
						rpc.SendResultCode(EpochMismatch);
						return 0;
					}
					var existingEp = sessionsByEpoch.get(storedEpoch);
					if (existingEp != null && existingEp.leaderTerm == curTerm && existingEp.serverId == serverId) {
						// 复用同任期已存在的句柄，严禁新建 ACTIVE 复活已冻结会话。
						active = existingEp;
						sessions.putIfAbsent(serverId, existingEp);
					} else {
						active = new CacheHolder(this, serverId, stored.getInstanceId(), storedEpoch, curTerm);
						active.everGranted = !stored.isGrantPending();
						registerSessionLocked(active);
					}
				}
			}
			if (active == null) {
				var stored = sessionLeases.selectDirty(serverId);
				if (stored != null && stored.getState() == LEASE_STATE_REVOKED) {
					rpc.SendResultCode(SessionRevoked);
					return 0;
				}
				rpc.SendResultCode(ReLoginBindSocketFail);
				return 0;
			}

			active.lock();
			try {
				long nowBoot = BootClock.bootTimeNanos();
				if (active.permissionEpoch > 0 && leaseCoordinator.isEpochRevokedLocal(active.permissionEpoch)) {
					rpc.SendResultCode(SessionRevoked);
					return 0;
				}
				if (!isActiveFreshLeader(raft, active.leaderTerm)) {
					rpc.SendResultCode(Zeze.Transaction.Procedure.RaftRetry);
					return 0;
				}
				if (active.permissionEpoch > 0 && inFlightRevokes.contains(active.permissionEpoch)) {
					rpc.SendResultCode(SessionRevoked);
					return 0;
				}
				if (active.permissionEpoch > 0 && inFlightCloses.contains(active.permissionEpoch)) {
					rpc.SendResultCode(NormalCloseUnbindFail);
					return 0;
				}
				if (active.leaseState != LeaseState.ACTIVE) {
					rpc.SendResultCode(SessionRevoked);
					return 0;
				}
				if (active.isExpired(nowBoot)) {
					expiredToRevoke = active;
				} else if (active.permissionEpoch > 0 && reqEpoch != active.permissionEpoch) {
					rpc.SendResultCode(EpochMismatch);
					return 0;
				} else if (active.instanceId != 0 && instanceId != active.instanceId) {
					rpc.SendResultCode(EpochMismatch);
					return 0;
				} else {
					if (!active.tryRebindSocketLocked(socket, rpc.Argument.getGlobalCoordinatorHashIndex())) {
						rpc.SendResultCode(BindConflict);
						return 0;
					}
					active.setDebugMode(rpc.Argument.isDebugMode());
					active.refreshActiveLocked(nowBoot);
					rpc.SendResultCode(0);
					logger.info("ReLogin {} {} epoch={}.", raft.getName(), rpc.getSender(), active.permissionEpoch);
					return 0;
				}
			} finally {
				active.unlock();
			}
		} finally {
			slotLock.unlock();
		}

		if (expiredToRevoke != null) {
			long term = expiredToRevoke.leaderTerm;
			if (!isActiveFreshLeader(raft, term)) {
				rpc.SendResultCode(Zeze.Transaction.Procedure.RaftRetry);
				return 0;
			}
			var target = expiredToRevoke;
			Task.executeInDbIoPool(() -> revokeAndReleaseExpiredSession(target, term, true));
			rpc.SendResultCode(SessionRevoked);
		}
		return 0;
	}

	@Override
	protected long ProcessNormalCloseRequest(NormalClose rpc) throws Exception {
		var socket = rpc.requireSender();
		Object userState = socket.getUserState();
		if (!(userState instanceof CacheHolder session)) {
			rpc.SendResultCode(AcquireNotLogin);
			return 0;
		}
		var raft = rocks.getRaft();
		long term = activeLeaderTerm;
		if (!isActiveFreshLeader(raft, term) || session.leaderTerm != term) {
			rpc.SendResultCode(Zeze.Transaction.Procedure.RaftRetry);
			return 0;
		}
		long rc = 0L;
		boolean expiredToRevoke = false;
		long claimedEpoch = 0L;
		boolean retired = false;
		var slotLock = serverSlotLock(session.serverId);
		slotLock.lock();
		try {
			if (session.permissionEpoch > 0 && leaseCoordinator.isEpochRevokedLocal(session.permissionEpoch)) {
				rpc.SendResultCode(SessionRevoked);
				return 0;
			}
			if (!isActiveFreshLeader(raft, term) || session.leaderTerm != term) {
				rpc.SendResultCode(Zeze.Transaction.Procedure.RaftRetry);
				return 0;
			}
			if (sessions.get(session.serverId) != session) {
				rpc.SendResultCode(NormalCloseUnbindFail);
				return 0;
			}

			long ep = session.permissionEpoch;
			session.lock();
			try {
				long nowBoot = BootClock.bootTimeNanos();
				// 允许同一 socket 重试因瞬态 RaftRetry 中断的 CLOSING 释放，避免提前解绑导致重试报 AcquireNotLogin 并复活 35s 会话
				if (session.leaseState != LeaseState.ACTIVE && session.leaseState != LeaseState.CLOSING) {
					rpc.SendResultCode(NormalCloseUnbindFail);
					return 0;
				}
				if (session.isExpired(nowBoot)) {
					// 已过回收线的会话严禁走 NormalClose 0ms 跳过 DB 墓碑放权，必须转交 D-Direct 吊销
					expiredToRevoke = true;
				} else if (session.sessionId != socket.getSessionId()) {
					rpc.SendResultCode(NormalCloseUnbindFail);
					return 0;
				} else if (ep > 0 && !tryClaimInFlightClose(ep)) {
					// 区分后台 D-Direct 吊销与重复并发 NormalClose：
					// 仅当已被后台吊销占用（或已落本地吊销）时返回 SessionRevoked，重复 NormalClose 返回 BindConflict。
					if (inFlightCloses.contains(ep) && !leaseCoordinator.isEpochRevokedLocal(ep))
						rpc.SendResultCode(BindConflict);
					else
						rpc.SendResultCode(SessionRevoked);
					return 0;
				} else {
					claimedEpoch = ep;
					// 抢占互斥权后二次校验本地吊销标记，防止并发吊销恰好已写完墓碑并退出 inFlightRevokes
					if (ep > 0 && leaseCoordinator.isEpochRevokedLocal(ep)) {
						rpc.SendResultCode(SessionRevoked);
						return 0;
					}
					session.leaseState = LeaseState.CLOSING;
					session.refreshActiveLocked(nowBoot);
				}
			} finally {
				session.unlock();
			}
			if (!expiredToRevoke) {
				// 单次 Raft 提交将 SessionLease 置为 CLOSED，完成 O(1) 逻辑释放
				long persistRc = persistSessionLeaseState(session.serverId, ep, session.instanceId,
						LEASE_STATE_CLOSED, term, ep);
				if (persistRc != 0)
					rc = persistRc;
				if (rc == 0) {
					session.lock();
					try {
						session.tryUnBindSocketLocked(socket);
						session.leaseState = LeaseState.CLOSED;
					} finally {
						session.unlock();
					}
					sessions.remove(session.serverId, session);
					retired = unregisterEpochOnTerminal(session);
					leaseCoordinator.markClosedCleanlySyncForRaft(term, ep);
				}
			}
		} finally {
			if (claimedEpoch > 0)
				releaseInFlightClose(claimedEpoch);
			if (retired)
				publishRetiredEpoch();
			slotLock.unlock();
		}
		if (expiredToRevoke) {
			if (!isActiveFreshLeader(raft, term)) {
				rpc.SendResultCode(Zeze.Transaction.Procedure.RaftRetry);
				return 0;
			}
			Task.executeInDbIoPool(() -> revokeAndReleaseExpiredSession(session, term, true));
			rpc.SendResultCode(SessionRevoked);
			return 0;
		}
		rpc.SendResultCode(rc);
		logger.info("NormalClose {} {}", raft.getName(), rpc.getSender());
		return 0;
	}

	@Override
	@SuppressWarnings("ConstantConditions")
	protected long ProcessCleanupRequest(Cleanup rpc) throws Exception {
		if (achillesHeelConfig != null) {
			rpc.SendResultCode(CleanupErrorDisabled);
			return 0;
		}
		if (!rpc.Argument.getSecureKey().equals("Ok! verify secure.")) {
			rpc.SendResultCode(CleanupErrorSecureKey);
			return 0;
		}
		var session = sessions.get(rpc.Argument.getServerId());
		if (session == null) {
			rpc.SendResultCode(0);
			return 0;
		}
		if (session.globalCoordinatorHashIndex != rpc.Argument.getGlobalCoordinatorHashIndex()) {
			rpc.SendResultCode(CleanupErrorGlobalCoordinatorHashIndex);
			return 0;
		}
		if (rocks.requireRaft().getServer().GetSocket(session.sessionId) != null) {
			rpc.SendResultCode(CleanupErrorHasConnection);
			return 0;
		}
		long term = rocks.requireRaft().getLogSequence().getTerm();
		revokeAndReleaseExpiredSession(session, term, false);
		rpc.SendResultCode(0);
		return 0;
	}

	@Override
	protected long ProcessKeepAliveRequest(KeepAlive rpc) {
		var socket = rpc.requireSender();
		var userState = socket.getUserState();
		if (!(userState instanceof CacheHolder sender)) {
			rpc.SendResultCode(AcquireNotLogin);
			return 0;
		}
		var raft = rocks.getRaft();
		if (!isActiveFreshLeader(raft, sender.leaderTerm)) {
			// 分区孤立或任期失配的旧 Raft Leader 不得无限续期 GS 读租约，返回 RaftRetry 触发 GS 重寻新主
			rpc.SendResultCode(Zeze.Transaction.Procedure.RaftRetry);
			return 0;
		}
		boolean expired = false;
		sender.lock();
		try {
			long nowBoot = BootClock.bootTimeNanos();
			if (sender.permissionEpoch > 0 && leaseCoordinator.isEpochRevokedLocal(sender.permissionEpoch)) {
				rpc.SendResultCode(SessionRevoked);
				return 0;
			}
			if (!isActiveFreshLeader(raft, sender.leaderTerm)) {
				rpc.SendResultCode(Zeze.Transaction.Procedure.RaftRetry);
				return 0;
			}
			if (sender.permissionEpoch > 0 && inFlightRevokes.contains(sender.permissionEpoch)) {
				rpc.SendResultCode(SessionRevoked);
				return 0;
			}
			if (sender.permissionEpoch > 0 && inFlightCloses.contains(sender.permissionEpoch)) {
				rpc.SendResultCode(NormalCloseUnbindFail);
				return 0;
			}
			if (sender.leaseState != LeaseState.ACTIVE) {
				rpc.SendResultCode(sender.resolveInactiveErrorCode());
				return 0;
			}
			if (sender.sessionId != socket.getSessionId()) {
				rpc.SendResultCode(BindConflict);
				return 0;
			}
			if (sender.isExpired(nowBoot)) {
				expired = true;
			} else {
				sender.refreshActiveLocked(nowBoot);
				rpc.SendResultCode(Zeze.Transaction.Procedure.Success);
				return 0;
			}
		} finally {
			sender.unlock();
		}
		if (expired) {
			if (!isActiveFreshLeader(raft, sender.leaderTerm)) {
				rpc.SendResultCode(Zeze.Transaction.Procedure.RaftRetry);
				return 0;
			}
			long term = sender.leaderTerm;
			Task.executeInDbIoPool(() -> revokeAndReleaseExpiredSession(sender, term, true));
			rpc.SendResultCode(SessionRevoked);
		}
		return 0;
	}

	@Override
	public void close() {
		try {
			closed = true;
			// 先关 leaseCoordinator 中断在途 DB 重试，再停 achillesHeelDaemonTimer，避免关停期卡死
			leaseCoordinator.close();
			if (achillesHeelDaemonTimer != null)
				achillesHeelDaemonTimer.stop();
			sessionScanLock.lock();
			sessionScanLock.unlock();
			if (perf != null)
				perf.close();
			rocks.close();
		} catch (Exception e) {
			throw Task.forceThrow(e);
		}
	}

	private static final class CacheHolder extends ReentrantLock {
		private static final AtomicLongFieldUpdater<CacheHolder> generationUpdater =
				AtomicLongFieldUpdater.newUpdater(CacheHolder.class, "generation");
		final GlobalCoordinatorWithRaft globalRaft;
		final int serverId;
		final long instanceId;
		final long permissionEpoch;
		final long leaderTerm;
		private volatile long sessionId;
		private volatile long generation;
		private int globalCoordinatorHashIndex;
		private volatile long activeBootNanos = BootClock.bootTimeNanos();
		private volatile long lastErrorTime;
		private volatile boolean debugMode;
		private volatile LeaseState leaseState = LeaseState.ACTIVE;
		private volatile boolean everGranted;

		CacheHolder(GlobalCoordinatorWithRaft globalRaft, int serverId, long instanceId, long permissionEpoch) {
			this(globalRaft, serverId, instanceId, permissionEpoch, 0L);
		}

		CacheHolder(GlobalCoordinatorWithRaft globalRaft, int serverId, long instanceId, long permissionEpoch,
					long leaderTerm) {
			this.globalRaft = globalRaft;
			this.serverId = serverId;
			this.instanceId = instanceId;
			this.permissionEpoch = permissionEpoch;
			this.leaderTerm = leaderTerm;
		}

		boolean isLogicallyReleased() {
			var s = leaseState;
			return s == LeaseState.CLOSED || s == LeaseState.REVOKED;
		}

		boolean isExpired(long nowBootNanos) {
			if (debugMode && GlobalLeaseCoordinator.isUnsafeDebugLeaseDisabled())
				return false;
			return nowBootNanos - activeBootNanos > globalRaft.leaseCoordinator.getGlobalReclaimTimeoutNanos();
		}

		long resolveInactiveErrorCode() {
			if (permissionEpoch > 0 && globalRaft.leaseCoordinator.isEpochRevokedLocal(permissionEpoch))
				return SessionRevoked;
			var raft = globalRaft.rocks.getRaft();
			if (leaderTerm != globalRaft.activeLeaderTerm
					|| raft == null || !raft.isLeader()
					|| raft.getLogSequence().getTerm() != leaderTerm)
				return Zeze.Transaction.Procedure.RaftRetry;
			if (leaseState == LeaseState.CLOSING || leaseState == LeaseState.CLOSED)
				return NormalCloseUnbindFail;
			return SessionRevoked;
		}

		long checkAliveAndMarkGranted(long nowBootNanos) {
			return checkAliveAndMarkGranted(nowBootNanos, -1L);
		}

		long checkAliveAndMarkGranted(long nowBootNanos, long expectedSessionId) {
			var curTxn = Transaction.getCurrent();
			BSessionLease firstLease = null;
			// 仅首次授权需要与 Login、NormalClose 以及其他键的首次授权串行化。
			// 先取槽锁再取会话锁，槽锁由事务持有至提交或回滚，等待后重新检查租约时限。
			if (curTxn != null && !everGranted) {
				curTxn.addPessimismLock(globalRaft.serverSlotLock(serverId));
				if (!everGranted)
					firstLease = globalRaft.sessionLeases.get(serverId);
				nowBootNanos = BootClock.bootTimeNanos();
			}
			lock();
			try {
				if (permissionEpoch > 0 && globalRaft.leaseCoordinator.isEpochRevokedLocal(permissionEpoch))
					return SessionRevoked;
				var raft = globalRaft.rocks.getRaft();
				if (leaderTerm != globalRaft.activeLeaderTerm
						|| !globalRaft.isActiveFreshLeader(raft, leaderTerm))
					return Zeze.Transaction.Procedure.RaftRetry;
				if (permissionEpoch > 0 && globalRaft.inFlightRevokes.contains(permissionEpoch))
					return SessionRevoked;
				if (permissionEpoch > 0 && globalRaft.inFlightCloses.contains(permissionEpoch))
					return NormalCloseUnbindFail;
				if (leaseState != LeaseState.ACTIVE)
					return resolveInactiveErrorCode();
				if (expectedSessionId >= 0L && sessionId != expectedSessionId)
					return BindConflict;
				if (isExpired(nowBootNanos))
					return SessionRevoked;
				if (curTxn != null) {
					if (!everGranted) {
						if (firstLease == null || firstLease.getState() != LEASE_STATE_ACTIVE
								|| firstLease.getPermissionEpoch() != permissionEpoch || firstLease.getInstanceId() != instanceId)
							return Zeze.Transaction.Procedure.RaftRetry;
						// 与 Global 记录一同复制，回滚时会话仍可按空会话重试。
						firstLease.setGrantPending(false);
					}
					long grantedAt = nowBootNanos;
					// 严禁在 raft.appendLog 提交成功前提前续租：仅提交回调生效且未进入在途终结后才推进 activeBootNanos
					curTxn.runWhileCommit(() -> {
						lock();
						try {
							everGranted = true;
							if (leaseState == LeaseState.ACTIVE
									&& !globalRaft.isInFlightTerminal(permissionEpoch))
								refreshActiveLocked(grantedAt);
						} finally {
							unlock();
						}
					});
				} else {
					everGranted = true;
					refreshActiveLocked(nowBootNanos);
				}
				return 0L;
			} finally {
				unlock();
			}
		}

		void refreshActiveLocked(long nowBootNanos) {
			if (nowBootNanos > activeBootNanos)
				activeBootNanos = nowBootNanos;
		}

		void setDebugMode(boolean debugMode) {
			this.debugMode = debugMode;
		}

		boolean bindInitialSocket(AsyncSocket newSocket, int hashIndex) {
			lock();
			try {
				if (leaseState != LeaseState.ACTIVE || newSocket.isClosed())
					return false;
				if (newSocket.getUserState() != null && newSocket.getUserState() != this)
					return false;
				var raft = globalRaft.getRocks().getRaft();
				if (raft == null)
					return false;
				generationUpdater.incrementAndGet(this);
				sessionId = newSocket.getSessionId();
				newSocket.setUserState(this);
				if (newSocket.isClosed()) {
					newSocket.setUserState(null);
					sessionId = 0;
					return false;
				}
				this.globalCoordinatorHashIndex = hashIndex;
				activeBootNanos = BootClock.bootTimeNanos();
				return true;
			} finally {
				unlock();
			}
		}

		boolean tryRebindSocketLocked(AsyncSocket newSocket, int hashIndex) {
			if (leaseState != LeaseState.ACTIVE || newSocket.isClosed())
				return false;
			if (newSocket.getUserState() != null && newSocket.getUserState() != this)
				return false;
			var raft = globalRaft.getRocks().getRaft();
			if (raft == null)
				return false;
			var socket = raft.getServer().GetSocket(sessionId);
			if (socket != null && socket != newSocket) {
				// 范式 D ReLogin 已校验 permissionEpoch 与 instanceId 双重匹配，允许替换同主半开旧连接避免 BindConflict 死循环
				if (permissionEpoch <= 0 || instanceId == 0)
					return false;
				socket.setUserState(null);
				socket.close(null);
			}
			if (sessionId != newSocket.getSessionId())
				generationUpdater.incrementAndGet(this);
			sessionId = newSocket.getSessionId();
			newSocket.setUserState(this);
			if (newSocket.isClosed()) {
				newSocket.setUserState(null);
				sessionId = 0;
				return false;
			}
			this.globalCoordinatorHashIndex = hashIndex;
			// 成功重绑健康新连接后立即清零历史 Reduce 失败时间，消除切主/闪断后 4s globalForbidPeriod 黑洞
			lastErrorTime = 0L;
			return true;
		}

		void kickLocked() {
			generationUpdater.incrementAndGet(this);
			var raft = globalRaft.getRocks().getRaft();
			if (raft != null) {
				var peer = raft.getServer().GetSocket(sessionId);
				if (peer != null) {
					peer.setUserState(null);
					peer.close(kickException);
				}
			}
			sessionId = 0;
		}

		boolean tryUnBindSocketLocked(AsyncSocket oldSocket) {
			if (oldSocket.getUserState() != this)
				return false;
			var raft = globalRaft.getRocks().getRaft();
			if (raft == null)
				return false;
			var socket = raft.getServer().GetSocket(sessionId);
			if (socket != null && socket != oldSocket)
				return false;
			sessionId = 0;
			oldSocket.setUserState(null);
			return true;
		}

		void setError() {
			long now = BootClock.bootTimeMillis();
			long last = lastErrorTime;
			if (last == 0L || now - last > globalRaft.achillesHeelConfig.globalForbidPeriod)
				lastErrorTime = now;
		}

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

		void setError(@Nullable AsyncSocket failedSocket) {
			if (failedSocket == null)
				return;
			setErrorIfSession(failedSocket.getSessionId());
		}

		static boolean reduce(LongConcurrentHashMap<CacheHolder> sessions, int serverId, Binary gkey, long fresh,
							  ProtocolHandle<Rpc<BReduceParam, BReduceParam>> response) {
			var session = sessions.get(serverId);
			if (session == null) {
				logger.error("ReduceMissingHolder serverId={}", serverId);
				return false;
			}
			return session.reduce(gkey, fresh, response);
		}

		static @Nullable KV<CacheHolder, Reduce> reduceWaitLater(LongConcurrentHashMap<CacheHolder> sessionsByEpoch,
																 long permissionEpoch, Binary gkey, long fresh) {
			CacheHolder session = sessionsByEpoch.get(permissionEpoch);
			if (session == null)
				return null;
			Reduce reduce = session.reduceWaitLater(gkey, fresh);
			if (reduce == null)
				return null;
			return KV.create(session, reduce);
		}

		boolean reduce(Binary gkey, long fresh, ProtocolHandle<Rpc<BReduceParam, BReduceParam>> response) {
			Reduce reduce = null;
			long targetSid = sessionId;
			try {
				if (leaseState != LeaseState.ACTIVE || leaderTerm != globalRaft.activeLeaderTerm)
					return false;
				long last = lastErrorTime;
				if (last != 0L && BootClock.bootTimeMillis() - last < globalRaft.achillesHeelConfig.globalForbidPeriod)
					return false;
				AsyncSocket peer = globalRaft.getRocks().requireRaft().getServer().GetSocket(targetSid);
				if (peer != null) {
					reduce = new Reduce();
					reduce.setResultCode(fresh);
					reduce.Argument.setGlobalKey(gkey);
					// 刻意统一发送 StateInvalid（即使请求方申请的是 StateShare）：
					// Zeze 事务读改写总是先 TableX.load(StateShare) 再提交升级 StateModify；
					// 若降为 StateShare，跨服写迁移将触发两次 Reduce RTT 并增加升级死锁重做。
					reduce.Argument.setState(StateInvalid);
					if (ENABLE_PERF)
						globalRaft.perf.onReduceBegin(reduce);
					if (reduce.Send(peer, response, globalRaft.achillesHeelConfig.reduceTimeout))
						return true;
					if (ENABLE_PERF)
						globalRaft.perf.onReduceCancel(reduce);
					logger.warn("Reduce send failed: {} peer={}, gkey={}", this, peer, gkey);
				} else {
					logger.warn("Reduce invalid: {} gkey={}", this, gkey);
				}
			} catch (Exception ex) {
				if (ENABLE_PERF && reduce != null)
					globalRaft.perf.onReduceCancel(reduce);
				logger.error("Reduce Exception: {} gkey={}", this, gkey, ex);
			}
			setErrorIfSession(targetSid);
			return false;
		}

		@Nullable Reduce reduceWaitLater(Binary gkey, long fresh) {
			Reduce reduce = null;
			long targetSid = sessionId;
			try {
				if (leaseState != LeaseState.ACTIVE || leaderTerm != globalRaft.activeLeaderTerm)
					return null;
				long last = lastErrorTime;
				if (last != 0L && BootClock.bootTimeMillis() - last < globalRaft.achillesHeelConfig.globalForbidPeriod)
					return null;
				AsyncSocket peer = globalRaft.getRocks().requireRaft().getServer().GetSocket(targetSid);
				if (peer != null) {
					reduce = new Reduce();
					reduce.setResultCode(fresh);
					reduce.Argument.setGlobalKey(gkey);
					reduce.Argument.setState(StateInvalid);
					if (ENABLE_PERF)
						globalRaft.perf.onReduceBegin(reduce);
					reduce.SendForWait(peer, globalRaft.achillesHeelConfig.reduceTimeout);
					return reduce;
				}
				logger.warn("ReduceWaitLater invalid: {} gkey={}", this, gkey);
			} catch (Exception ex) {
				if (ENABLE_PERF && reduce != null)
					globalRaft.perf.onReduceCancel(reduce);
				logger.error("ReduceWaitLater Exception: {} gkey={}", this, gkey, ex);
			}
			setErrorIfSession(targetSid);
			return null;
		}

		@Override
		public String toString() {
			return "RaftLease(server=" + serverId + ",epoch=" + permissionEpoch + ",sid=" + sessionId + ")";
		}
	}
}
