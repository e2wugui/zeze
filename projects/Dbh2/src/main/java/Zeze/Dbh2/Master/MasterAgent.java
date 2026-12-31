package Zeze.Dbh2.Master;

import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import Zeze.Util.KVNotNull;
import Zeze.Util.TaskSpec;
import Zeze.Builtin.Dbh2.BBucketMeta;
import Zeze.Builtin.Dbh2.Master.AbortMigration;
import Zeze.Builtin.Dbh2.Master.BCommitServerList;
import Zeze.Builtin.Dbh2.Master.BMigrationPlan;
import Zeze.Builtin.Dbh2.Master.BMigrationStatus;
import Zeze.Builtin.Dbh2.Master.BeginMigration;
import Zeze.Builtin.Dbh2.Master.CheckFreeManager;
import Zeze.Builtin.Dbh2.Master.CommitMigration;
import Zeze.Builtin.Dbh2.Master.CreateBucket;
import Zeze.Builtin.Dbh2.Master.CreateDatabase;
import Zeze.Builtin.Dbh2.Master.CreateTable;
import Zeze.Builtin.Dbh2.Master.DestroyBucket;
import Zeze.Builtin.Dbh2.Master.GetBuckets;
import Zeze.Builtin.Dbh2.Master.NotifyCommitServers;
import Zeze.Builtin.Dbh2.Master.QueryMigration;
import Zeze.Builtin.Dbh2.Master.Register;
import Zeze.Builtin.Dbh2.Master.RegisterCommitServer;
import Zeze.Builtin.Dbh2.Master.ReportBucketCount;
import Zeze.Builtin.Dbh2.Master.ReportLoad;
import Zeze.Builtin.Dbh2.Master.SetDbh2Ready;
import Zeze.Builtin.Dbh2.Master.SubscribeCommitServers;
import Zeze.Builtin.Dbh2.Master.BRegisterResult;
import Zeze.Config;
import Zeze.IModule;
import Zeze.Net.AsyncSocket;
import Zeze.Net.Binary;
import Zeze.Net.Connector;
import Zeze.Net.ProtocolHandle;
import Zeze.Transaction.Procedure;
import Zeze.Util.Action3;
import Zeze.Util.AllocateId;
import Zeze.Util.AutoKey;
import Zeze.Util.IAutoKeyAgent;
import Zeze.Util.OutObject;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.jspecify.annotations.Nullable;

/**
 * Dbh2 客户端/桶节点访问 Master 服务的代理，封装建库建表、迁移协调与负载上报 RPC。
 */
public class MasterAgent extends AbstractMasterAgent implements IAutoKeyAgent {
	private static final Logger logger = LogManager.getLogger(MasterAgent.class);
	public static final String eServiceName = "Zeze.Dbh2.Master.Agent";
	private final Service service;
	private final @Nullable ProtocolHandle<CreateBucket> createBucketHandle;
	private final @Nullable ProtocolHandle<DestroyBucket> destroyBucketHandle;
	private volatile @Nullable BiConsumer<@Nullable AsyncSocket, BCommitServerList.Data> commitServersListener;
	// per-socket 单飞去重：确保每条 Master 连接上同一时刻至多 1 条在途订阅/注册重试链，杜绝 Master 卡顿时重试风暴
	private final AtomicReference<@Nullable AsyncSocket> subscribingSocket = new AtomicReference<>();
	private record RegisterFlight(AsyncSocket socket, boolean draining) {
	}
	private final AtomicReference<@Nullable RegisterFlight> registeringFlight = new AtomicReference<>();

	public void setCommitServersListener(@Nullable BiConsumer<@Nullable AsyncSocket, BCommitServerList.Data> listener) {
		commitServersListener = listener;
	}

	public MasterAgent(Config config) {
		this(config, null, null, new Service(config));
	}

	public MasterAgent(Config config, @Nullable ProtocolHandle<CreateBucket> handle,
					   @Nullable ProtocolHandle<DestroyBucket> destroyHandle, Service service) {
		this.service = service;
		this.createBucketHandle = handle;
		this.destroyBucketHandle = destroyHandle;
		RegisterProtocols(this.service);
		AllocateId.registerClient(service);
	}

	@Override
	public void allocate(AutoKey autoKey, int pool) {
		var rpc = new AllocateId();
		rpc.Argument.setName(autoKey.getName());
		rpc.Argument.setCount(pool);
		rpc.SendAndWaitCheckResultCode(service.GetSocket());
		autoKey.setCurrentAndCount(rpc.Result.getStartId(), rpc.Result.getCount());
	}

	public Service getService() {
		return service;
	}

	public void startAndWaitConnectionReady() {
		try {
			service.start();
			service.getConfig().forEachConnector(Connector::WaitReady);
		} catch (Exception e) {
			try {
				service.stop();
			} catch (Exception cleanupFailure) {
				if (cleanupFailure != e)
					e.addSuppressed(cleanupFailure);
			}
			throw new RuntimeException(e);
		}
	}

	public void stop() {
		try {
			service.stop();
		} catch (Exception e) {
			throw new RuntimeException(e);
		}
	}

	public void createDatabase(String database) {
		var r = new CreateDatabase();
		r.Argument.setDatabase(database);
		r.SendForWait(service.GetSocket()).await();
		if (r.getResultCode() != 0)
			throw new RuntimeException("createDatabase error=" + IModule.getErrorCode(r.getResultCode()));
	}

	public boolean createTable(String database, String table, OutObject<MasterTable.Data> out) {
		var r = new CreateTable();
		r.Argument.setDatabase(database);
		r.Argument.setTable(table);
		r.SendForWait(service.GetSocket(), 60_000).await();
		out.value = r.Result;
		var rc = r.getResultCode();
		if (rc != 0 && rc != errorCode(eTableIsNew))
			throw new RuntimeException("fail module=" + IModule.getModuleId(rc) + " code=" + IModule.getErrorCode(rc));
		return rc == errorCode(eTableIsNew);
	}

	public static final int CREATE_TABLE_TIMEOUT_MS = 60_000;

	public void createTableAsync(String database, String table, Action3<Integer, Boolean, MasterTable.@Nullable Data> callback) {
		createTableAsync(database, table, callback, CREATE_TABLE_TIMEOUT_MS);
	}

	public void createTableAsync(String database, String table, Action3<Integer, Boolean, MasterTable.@Nullable Data> callback,
								 int timeoutMs) {
		var r = new CreateTable();
		r.Argument.setDatabase(database);
		r.Argument.setTable(table);
		if (!r.Send(service.GetSocket(), (p) -> {
			var rc = r.getResultCode();
			if (rc == 0) {
				callback.run(0, false, r.Result);
			} else if (rc == errorCode(eTableIsNew)) {
				callback.run(0, true, r.Result);
			} else {
				callback.run(IModule.getErrorCode(rc), false, null);
			}
			return 0;
		}, timeoutMs)) {
			logger.warn("createTableAsync send fail (no master connection). db={} table={}", database, table);
			try {
				callback.run(eTooFewManager, false, null);
			} catch (Exception e) {
				logger.error("createTableAsync callback error", e);
			}
		}
	}

	public MasterTable.Data getBuckets(String database, String table) {
		var r = new GetBuckets();
		r.Argument.setDatabase(database);
		r.Argument.setTable(table);
		r.SendForWait(service.GetSocket()).await();
		if (r.getResultCode() != 0)
			throw new RuntimeException("getBuckets error=" + IModule.getErrorCode(r.getResultCode()));
		return r.Result;
	}

	public BRegisterResult.Data register(String dbh2RaftAcceptorName, int port, int bucketCount) {
		return register(service.GetSocket(), dbh2RaftAcceptorName, port, bucketCount);
	}

	public BRegisterResult.Data register(@Nullable AsyncSocket so, String dbh2RaftAcceptorName, int port, int bucketCount) {
		var r = new Register();
		r.Argument.setDbh2RaftAcceptorName(dbh2RaftAcceptorName);
		r.Argument.setPort(port);
		r.Argument.setBucketCount(bucketCount);
		r.SendForWait(so != null ? so : service.GetSocket()).await();
		if (r.getResultCode() != 0)
			throw new RuntimeException("register error=" + IModule.getErrorCode(r.getResultCode()));
		return r.Result;
	}

	public void setDbh2Ready() {
		setDbh2Ready(service.GetSocket());
	}

	public void setDbh2Ready(@Nullable AsyncSocket so) {
		var r = new SetDbh2Ready();
		r.SendForWait(so != null ? so : service.GetSocket()).await();
		if (r.getResultCode() != 0)
			throw new RuntimeException("setDbh2Ready error=" + IModule.getErrorCode(r.getResultCode()));
	}

	@Override
	protected long ProcessCreateBucketRequest(CreateBucket r) throws Exception {
		if (null == createBucketHandle)
			return Procedure.NotImplement;
		return createBucketHandle.handle(r);
	}

	@Override
	protected long ProcessDestroyBucketRequest(DestroyBucket r) throws Exception {
		if (null == destroyBucketHandle)
			return Procedure.NotImplement;
		return destroyBucketHandle.handle(r);
	}

	@Override
	protected long ProcessNotifyCommitServers(NotifyCommitServers p) {
		var listener = commitServersListener;
		if (listener != null)
			listener.accept(p.getSender(), p.Argument);
		return 0;
	}

	public void registerCommitServer(String host, int port, boolean draining) {
		var r = new RegisterCommitServer();
		r.Argument.setHost(host);
		r.Argument.setPort(port);
		r.Argument.setDraining(draining);
		r.SendForWait(service.GetSocket(), 15_000).await();
		if (r.getResultCode() != 0)
			throw new RuntimeException("registerCommitServer error=" + IModule.getErrorCode(r.getResultCode()));
	}

	public void registerCommitServerAsync(AsyncSocket socket, String host, int port,
										  BooleanSupplier drainingSupplier, BooleanSupplier isStillActive) {
		if (socket.isClosed() || !isStillActive.getAsBoolean())
			return;
		RegisterFlight flight;
		while (true) {
			boolean draining = drainingSupplier.getAsBoolean();
			var current = registeringFlight.get();
			if (current != null && !current.socket().isClosed()) {
				if (current.socket().getSessionId() > socket.getSessionId())
					return; // 已有更新连接在注册
				if (current.socket() == socket && (current.draining() || !draining))
					return; // 同连接已有在途注册/重试链且无 draining=false->true 跃迁，单飞去重
			}
			flight = new RegisterFlight(socket, draining);
			if (registeringFlight.compareAndSet(current, flight))
				break;
		}
		registerCommitServerAsyncWithRetry(flight, host, port, drainingSupplier, isStillActive, 1_000L);
	}

	private void registerCommitServerAsyncWithRetry(RegisterFlight flight, String host, int port,
													BooleanSupplier drainingSupplier, BooleanSupplier isStillActive,
													long retryDelayMs) {
		var socket = flight.socket();
		if (socket.isClosed() || !isStillActive.getAsBoolean() || registeringFlight.get() != flight) {
			registeringFlight.compareAndSet(flight, null);
			return;
		}
		boolean draining = flight.draining() || drainingSupplier.getAsBoolean();
		var r = new RegisterCommitServer();
		r.Argument.setHost(host);
		r.Argument.setPort(port);
		r.Argument.setDraining(draining);
		boolean sent;
		try {
			sent = r.Send(socket, __ -> {
				if (r.getResultCode() != 0) {
					logger.warn("registerCommitServerAsync fail {}:{} draining={} rc={}, retry in {}ms",
							host, port, draining, IModule.getErrorCode(r.getResultCode()), retryDelayMs);
					scheduleRegisterRetry(flight, host, port, drainingSupplier, isStillActive, retryDelayMs);
				} else if (!draining && drainingSupplier.getAsBoolean() && !socket.isClosed() && isStillActive.getAsBoolean()) {
					// 发送 draining=false 期间若并发进入 draining，立即升级为 draining=true 补发防覆盖
					var upgraded = new RegisterFlight(socket, true);
					if (registeringFlight.compareAndSet(flight, upgraded))
						registerCommitServerAsyncWithRetry(upgraded, host, port, drainingSupplier, isStillActive, 1_000L);
				} else {
					registeringFlight.compareAndSet(flight, null);
				}
				return 0;
			}, 15_000);
		} catch (Throwable ex) {
			logger.warn("registerCommitServerAsync send threw {}:{} draining={}, retry in {}ms",
					host, port, draining, retryDelayMs, ex);
			scheduleRegisterRetry(flight, host, port, drainingSupplier, isStillActive, retryDelayMs);
			return;
		}
		if (!sent) {
			logger.warn("registerCommitServerAsync send fail {}:{} draining={}, retry in {}ms",
					host, port, draining, retryDelayMs);
			scheduleRegisterRetry(flight, host, port, drainingSupplier, isStillActive, retryDelayMs);
		}
	}

	private void scheduleRegisterRetry(RegisterFlight flight, String host, int port,
									   BooleanSupplier drainingSupplier, BooleanSupplier isStillActive,
									   long retryDelayMs) {
		var socket = flight.socket();
		if (socket.isClosed() || !isStillActive.getAsBoolean() || registeringFlight.get() != flight) {
			registeringFlight.compareAndSet(flight, null);
			return;
		}
		long nextDelay = Math.min(5_000L, retryDelayMs * 2L);
		try {
			TaskSpec.ofAction(() -> registerCommitServerAsyncWithRetry(
					flight, host, port, drainingSupplier, isStillActive, nextDelay))
					.name("MasterAgent.RetryRegisterCommitServer").scheduleNow(retryDelayMs);
		} catch (Throwable ex) {
			registeringFlight.compareAndSet(flight, null);
			logger.warn("scheduleRegisterRetry fail {}:{}", host, port, ex);
		}
	}

	public KVNotNull<AsyncSocket, BCommitServerList.Data> subscribeCommitServersWithSocket() {
		var so = service.GetSocket();
		var r = new SubscribeCommitServers();
		r.SendForWait(so, 15_000).await();
		if (r.getResultCode() != 0)
			throw new RuntimeException("subscribeCommitServers error=" + IModule.getErrorCode(r.getResultCode()));
		return KVNotNull.create(so, r.Result);
	}

	public BCommitServerList.Data subscribeCommitServers() {
		return subscribeCommitServersWithSocket().getValue();
	}

	public void subscribeCommitServersAsync(AsyncSocket socket,
											BiConsumer<@Nullable AsyncSocket, BCommitServerList.Data> callback,
											BooleanSupplier isStillActive) {
		if (socket.isClosed() || !isStillActive.getAsBoolean())
			return;
		while (true) {
			var current = subscribingSocket.get();
			if (current == socket)
				return; // 同连接已有在途订阅/重试链，直接单飞去重
			if (current != null && !current.isClosed() && current.getSessionId() > socket.getSessionId())
				return; // 已有更新连接在订阅
			if (subscribingSocket.compareAndSet(current, socket))
				break;
		}
		subscribeCommitServersAsyncWithRetry(socket, callback, isStillActive, 1_000L);
	}

	private void subscribeCommitServersAsyncWithRetry(AsyncSocket socket,
													  BiConsumer<@Nullable AsyncSocket, BCommitServerList.Data> callback,
													  BooleanSupplier isStillActive, long retryDelayMs) {
		if (socket.isClosed() || !isStillActive.getAsBoolean()) {
			subscribingSocket.compareAndSet(socket, null);
			return;
		}
		var r = new SubscribeCommitServers();
		boolean sent;
		try {
			sent = r.Send(socket, __ -> {
				if (r.getResultCode() == 0) {
					subscribingSocket.compareAndSet(socket, null);
					callback.accept(socket, r.Result);
				} else {
					logger.warn("subscribeCommitServersAsync fail rc={}, retry in {}ms",
							IModule.getErrorCode(r.getResultCode()), retryDelayMs);
					scheduleSubscribeRetry(socket, callback, isStillActive, retryDelayMs);
				}
				return 0;
			}, 15_000);
		} catch (Throwable ex) {
			logger.warn("subscribeCommitServersAsync send threw, retry in {}ms", retryDelayMs, ex);
			scheduleSubscribeRetry(socket, callback, isStillActive, retryDelayMs);
			return;
		}
		if (!sent) {
			logger.warn("subscribeCommitServersAsync send fail, retry in {}ms", retryDelayMs);
			scheduleSubscribeRetry(socket, callback, isStillActive, retryDelayMs);
		}
	}

	private void scheduleSubscribeRetry(AsyncSocket socket,
										BiConsumer<@Nullable AsyncSocket, BCommitServerList.Data> callback,
										BooleanSupplier isStillActive, long retryDelayMs) {
		if (socket.isClosed() || !isStillActive.getAsBoolean()) {
			subscribingSocket.compareAndSet(socket, null);
			return;
		}
		long nextDelay = Math.min(5_000L, retryDelayMs * 2L);
		try {
			TaskSpec.ofAction(() -> subscribeCommitServersAsyncWithRetry(
					socket, callback, isStillActive, nextDelay))
					.name("MasterAgent.RetrySubscribeCommitServers").scheduleNow(retryDelayMs);
		} catch (Throwable ex) {
			subscribingSocket.compareAndSet(socket, null);
			logger.warn("scheduleSubscribeRetry fail", ex);
		}
	}

	public static class Service extends Zeze.Net.Service {
		public Service(Config config) {
			super(eServiceName, config);
			setNoProcedure(true);
		}

		@Override
		public void OnHandshakeDone(AsyncSocket so) throws Exception {
			super.OnHandshakeDone(so);
			if (null != so.getConnector())
				OnMasterConnected(so);
		}

		protected void OnMasterConnected(@SuppressWarnings("unused") AsyncSocket so) throws Exception {
		}
	}

	public void reportLoad(double load) {
		reportLoad(service.GetSocket(), load);
	}

	public void reportLoad(@Nullable AsyncSocket so, double load) {
		var r = new ReportLoad();
		r.Argument.setLoad(load);
		r.SendForWait(so != null ? so : service.GetSocket()).await();
		if (r.getResultCode() != 0)
			throw new RuntimeException("reportLoad error=" + IModule.getErrorCode(r.getResultCode()));
	}

	public void reportBucketCount(int count) {
		reportBucketCount(service.GetSocket(), count);
	}

	public void reportBucketCount(@Nullable AsyncSocket so, int count) {
		var r = new ReportBucketCount();
		r.Argument.setCount(count);
		r.SendForWait(so != null ? so : service.GetSocket()).await();
		if (r.getResultCode() != 0)
			throw new RuntimeException("reportBucketCount error=" + IModule.getErrorCode(r.getResultCode()));
	}

	public int checkFreeManager() {
		var r = new CheckFreeManager();
		r.SendForWait(service.GetSocket()).await();
		if (r.getResultCode() != 0)
			throw new RuntimeException("checkFreeManager error=" + IModule.getErrorCode(r.getResultCode()));
		return r.Result.getCount();
	}

	public BMigrationPlan.Data beginMigration(String database, String table, long sourceBucketId,
											  long sourceEpoch, boolean isMove, Binary splitKey) {
		return java.util.Objects.requireNonNull(beginMigration(database, table, sourceBucketId, sourceEpoch,
				isMove, splitKey, 0));
	}

	/** 只有自动均衡允许因无合适的目标位置返回 null。 */
	public BMigrationPlan.@Nullable Data beginBalanceMove(BBucketMeta.Data source, double bucketLoad) {
		if (!(bucketLoad > 0) || !Double.isFinite(bucketLoad))
			throw new IllegalArgumentException("invalid balance move load: " + bucketLoad);
		return beginMigration(source.getDatabaseName(), source.getTableName(), source.getBucketId(),
				source.getEpoch(), true, Binary.Empty, bucketLoad);
	}

	private BMigrationPlan.@Nullable Data beginMigration(String database, String table, long sourceBucketId,
			long sourceEpoch, boolean isMove, Binary splitKey, double balanceMoveLoad) {
		var r = new BeginMigration();
		r.Argument.setDatabaseName(database);
		r.Argument.setTableName(table);
		r.Argument.setSourceBucketId(sourceBucketId);
		r.Argument.setSourceEpoch(sourceEpoch);
		r.Argument.setIsMove(isMove);
		r.Argument.setSplitKey(splitKey);
		r.Argument.setBalanceMoveLoad(balanceMoveLoad);
		r.SendForWait(service.GetSocket(), 60_000).await();
		if (balanceMoveLoad > 0 && r.getResultCode() == errorCode(eNoBalanceBenefit))
			return null;
		if (r.getResultCode() != 0)
			throw new RuntimeException("beginMigration error=" + IModule.getErrorCode(r.getResultCode()));
		return r.Result;
	}

	public BMigrationStatus.Data commitMigration(String database, String table, long sourceBucketId,
												 long sourceEpoch, long migrationId) {
		var r = new CommitMigration();
		r.Argument.setDatabaseName(database);
		r.Argument.setTableName(table);
		r.Argument.setSourceBucketId(sourceBucketId);
		r.Argument.setSourceEpoch(sourceEpoch);
		r.Argument.setMigrationId(migrationId);
		r.SendForWait(service.GetSocket(), 30_000).await();
		if (r.getResultCode() != 0)
			throw new RuntimeException("commitMigration error=" + IModule.getErrorCode(r.getResultCode()));
		return r.Result;
	}

	public void abortMigration(String database, String table, long sourceBucketId,
							   long sourceEpoch, long migrationId) {
		var r = new AbortMigration();
		r.Argument.setDatabaseName(database);
		r.Argument.setTableName(table);
		r.Argument.setSourceBucketId(sourceBucketId);
		r.Argument.setSourceEpoch(sourceEpoch);
		r.Argument.setMigrationId(migrationId);
		r.SendForWait(service.GetSocket(), 30_000).await();
		if (r.getResultCode() != 0)
			throw new RuntimeException("abortMigration error=" + IModule.getErrorCode(r.getResultCode()));
	}

	public BMigrationStatus.Data queryMigration(String database, String table, long sourceBucketId,
												long sourceEpoch, long migrationId) {
		return queryMigration(database, table, sourceBucketId, sourceEpoch, migrationId, 0, 0);
	}

	public BMigrationStatus.Data reportMigrationProgress(BMigrationPlan.Data plan, long token, long seq) {
		var target = plan.getTargetBucket();
		return queryMigration(target.getDatabaseName(), target.getTableName(), plan.getSourceBucketId(),
				plan.getSourceEpoch(), plan.getMigrationId(), token, seq);
	}

	private BMigrationStatus.Data queryMigration(String database, String table, long sourceBucketId,
												 long sourceEpoch, long migrationId, long token, long seq) {
		var r = new QueryMigration();
		r.Argument.setDatabaseName(database);
		r.Argument.setTableName(table);
		r.Argument.setSourceBucketId(sourceBucketId);
		r.Argument.setSourceEpoch(sourceEpoch);
		r.Argument.setMigrationId(migrationId);
		r.Argument.setImportFenceToken(token);
		r.Argument.setProgressSeq(seq);
		r.SendForWait(service.GetSocket(), token > 0 ? 3_000 : 30_000).await();
		if (r.getResultCode() != 0)
			throw new RuntimeException("queryMigration error=" + IModule.getErrorCode(r.getResultCode()));
		return r.Result;
	}
}
