package Zeze.Dbh2.Master;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Future;
import java.util.function.BooleanSupplier;
import org.jspecify.annotations.Nullable;

import Zeze.Builtin.Dbh2.BBucketMeta;
import Zeze.Builtin.Dbh2.Master.BRegisterResult;
import Zeze.Builtin.Dbh2.Master.CheckFreeManager;
import Zeze.Builtin.Dbh2.Master.CreateBucket;
import Zeze.Builtin.Dbh2.Master.CreateDatabase;
import Zeze.Builtin.Dbh2.Master.CreateSplitBucket;
import Zeze.Builtin.Dbh2.Master.CreateTable;
import Zeze.Builtin.Dbh2.Master.DestroyBucket;
import Zeze.Builtin.Dbh2.Master.EndMove;
import Zeze.Builtin.Dbh2.Master.EndSplit;
import Zeze.Builtin.Dbh2.Master.GetBuckets;
import Zeze.Builtin.Dbh2.Master.Register;
import Zeze.Builtin.Dbh2.Master.ReportBucketCount;
import Zeze.Builtin.Dbh2.Master.ReportLoad;
import Zeze.Builtin.Dbh2.Master.SetDbh2Ready;
import Zeze.Config;
import Zeze.IModule;
import Zeze.Net.AsyncSocket;
import Zeze.Net.Connector;
import Zeze.Net.ProtocolHandle;
import Zeze.Transaction.Procedure;
import Zeze.Util.Action0;
import Zeze.Util.Action3;
import Zeze.Util.AllocateId;
import Zeze.Util.AutoKey;
import Zeze.Util.IAutoKeyAgent;
import Zeze.Util.OutObject;
import Zeze.Util.TaskSpec;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

/**
 * Dbh2 客户端访问 Master 服务的代理，封装建库建表、迁移结算与负载上报 RPC。
 */
public class MasterAgent extends AbstractMasterAgent implements IAutoKeyAgent {
	private static final Logger logger = LogManager.getLogger(MasterAgent.class);
	public static final String eServiceName = "Zeze.Dbh2.Master.Agent";
	private final Service service;
	private @Nullable ProtocolHandle<CreateBucket> createBucketHandle;
	private @Nullable ProtocolHandle<DestroyBucket> destroyBucketHandle;
	private volatile boolean stopped;
	// 按目标桶去重跟踪异步结算重试任务，stop() 时统一取消防止僵尸重试链泄漏
	private final ConcurrentHashMap<String, Future<?>> pendingEndRetries = new ConcurrentHashMap<>();

	public MasterAgent(Config config) {
		this(config, null, null, new Service(config));
	}

	// manager 侧构造器：注册 Master→Manager 方向的 CreateBucket/DestroyBucket 处理器（纯客户端传 null 按 NotImplement 拒绝）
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
			// 启动/等待失败时尚未交给管理器持有，必须在本入口回收连接器和重连任务。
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
		stopped = true;
		for (var it = pendingEndRetries.values().iterator(); it.hasNext(); ) {
			var f = it.next();
			it.remove();
			f.cancel(false);
		}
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

	public void createTableAsync(String database, String table, Action3<Integer, Boolean, MasterTable.@Nullable Data> callback) {
		var r = new CreateTable();
		r.Argument.setDatabase(database);
		r.Argument.setTable(table);
		// Send 失败时不派发回调，须显式回调暂时性失败码（eTooFewManager）触发调用方重试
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
		}, 60_000)) {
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
		var r = new Register();
		r.Argument.setDbh2RaftAcceptorName(dbh2RaftAcceptorName);
		r.Argument.setPort(port);
		r.Argument.setBucketCount(bucketCount);
		r.SendForWait(service.GetSocket()).await(); // 这里不能等待，现在直接在网络线程中运行。
		if (r.getResultCode() != 0)
			throw new RuntimeException("register error=" + IModule.getErrorCode(r.getResultCode()));
		return r.Result;
	}

	public void setDbh2Ready() {
		var r = new SetDbh2Ready();
		r.SendForWait(service.GetSocket()).await();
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

	public static class Service extends Zeze.Net.Service {
		public Service(Config config) {
			super(eServiceName, config);
			setNoProcedure(true);
		}

		@Override
		public void OnHandshakeDone(AsyncSocket so) throws Exception {
			super.OnHandshakeDone(so);
			// 只对连向Master的连接（connector方向）触发；此时socket已完成注册可安全发送协议。
			if (null != so.getConnector())
				OnMasterConnected(so);
		}

		/**
		 * 连向 Master 的连接（含断线重连）建立完成时在 IO 线程回调，实现不得同步等待 RPC；子类可在此重发 Register。
		 */
		protected void OnMasterConnected(@SuppressWarnings("unused") AsyncSocket so) throws Exception {
		}
	}

	public void reportLoad(double load) {
		var r = new ReportLoad();
		r.Argument.setLoad(load);
		r.SendForWait(service.GetSocket()).await();
		if (r.getResultCode() != 0)
			throw new RuntimeException("reportLoad error=" + IModule.getErrorCode(r.getResultCode()));
	}

	public BBucketMeta.Data createSplitBucket(BBucketMeta.Data bucket) {
		var r = new CreateSplitBucket();
		r.Argument = bucket;
		r.SendForWait(service.GetSocket(), 60_000).await();
		if (r.getResultCode() != 0)
			throw new RuntimeException("error=" + IModule.getErrorCode(r.getResultCode()));
		return r.Result;
	}

	public void reportBucketCount(int count) {
		var r = new ReportBucketCount();
		r.Argument.setCount(count);
		r.SendForWait(service.GetSocket()).await();
		if (r.getResultCode() != 0)
			throw new RuntimeException("error=" + IModule.getErrorCode(r.getResultCode()));
	}

	static volatile long endRetryDelayMs = 30_000L;

	private static String endRetryKey(String prefix, BBucketMeta.Data to) {
		return prefix + ':' + to.getDatabaseName() + '\0' + to.getTableName()
				+ '\0' + to.getKeyFirst() + '\0' + to.getRaftConfig();
	}

	private boolean isEndCancelled(@Nullable BooleanSupplier cancelled) {
		return stopped || (cancelled != null && cancelled.getAsBoolean());
	}

	private void scheduleEndRetry(String retryKey, @Nullable BooleanSupplier cancelled, Action0 retryAction) {
		if (isEndCancelled(cancelled)) {
			var prev = pendingEndRetries.remove(retryKey);
			if (prev != null)
				prev.cancel(false);
			return;
		}
		var future = TaskSpec.ofAction(() -> {
			pendingEndRetries.remove(retryKey);
			if (isEndCancelled(cancelled))
				return;
			retryAction.run();
		}).name("MasterAgent.EndRetry").scheduleNow(endRetryDelayMs);
		var prev = pendingEndRetries.put(retryKey, future);
		if (prev != null && prev != future)
			prev.cancel(false);
		if (isEndCancelled(cancelled) && pendingEndRetries.remove(retryKey, future))
			future.cancel(false);
	}

	public void endMoveWithRetryAsync(BBucketMeta.Data to) {
		endMoveWithRetryAsync(to, null, null);
	}

	/**
	 * 异步通知 Master 结束迁移并按间隔重试，结算终局（rc==0 或 eSplittingBucketNotFound）时至多执行一次 onSettled。
	 */
	public void endMoveWithRetryAsync(BBucketMeta.Data to, @Nullable Action0 onSettled) {
		endMoveWithRetryAsync(to, onSettled, null);
	}

	public void endMoveWithRetryAsync(BBucketMeta.Data to, @Nullable Action0 onSettled,
									  @Nullable BooleanSupplier cancelled) {
		if (isEndCancelled(cancelled))
			return;
		var retryKey = endRetryKey("M", to);
		var r = new EndMove();
		r.Argument.setTo(to);
		if (!r.Send(service.GetSocket(), (p) -> {
			if (isEndCancelled(cancelled))
				return 0;
			if (p.getResultCode() != 0) {
				// 校验带模块 ID 的完整终局码 eSplittingBucketNotFound，避免其他模块同编号错误码误停重试链
				if (p.getResultCode() != errorCode(eSplittingBucketNotFound)) {
					logger.warn("endMove fail, retry later. error={} to={}",
							IModule.getErrorCode(p.getResultCode()), to);
					scheduleEndRetry(retryKey, cancelled, () -> endMoveWithRetryAsync(to, onSettled, cancelled));
				} else {
					logger.info("endMove already settled. to={}", to);
					runSettled(onSettled);
				}
			} else
				runSettled(onSettled);
			return 0;
		})) {
			scheduleEndRetry(retryKey, cancelled, () -> endMoveWithRetryAsync(to, onSettled, cancelled));
		}
	}

	public void endSplitWithRetryAsync(BBucketMeta.Data from, BBucketMeta.Data to) {
		endSplitWithRetryAsync(from, to, null, null);
	}

	/** 异步通知 Master 结束分裂并重试，onSettled 语义同 {@link #endMoveWithRetryAsync(BBucketMeta.Data, Action0)}。 */
	public void endSplitWithRetryAsync(BBucketMeta.Data from, BBucketMeta.Data to, @Nullable Action0 onSettled) {
		endSplitWithRetryAsync(from, to, onSettled, null);
	}

	public void endSplitWithRetryAsync(BBucketMeta.Data from, BBucketMeta.Data to,
									   @Nullable Action0 onSettled, @Nullable BooleanSupplier cancelled) {
		if (isEndCancelled(cancelled))
			return;
		var retryKey = endRetryKey("S", to);
		var r = new EndSplit();
		r.Argument.setFrom(from);
		r.Argument.setTo(to);
		if (!r.Send(service.GetSocket(), (p) -> {
			if (isEndCancelled(cancelled))
				return 0;
			if (p.getResultCode() != 0) {
				// 校验带模块 ID 的完整终局码 eSplittingBucketNotFound，避免其他模块同编号错误码误停重试链
				if (p.getResultCode() != errorCode(eSplittingBucketNotFound)) {
					logger.warn("endSplit fail, retry later. error={} from={} to={}",
							IModule.getErrorCode(p.getResultCode()), from, to);
					scheduleEndRetry(retryKey, cancelled, () -> endSplitWithRetryAsync(from, to, onSettled, cancelled));
				} else {
					logger.info("endSplit already settled. from={} to={}", from, to);
					runSettled(onSettled);
				}
			} else
				runSettled(onSettled);
			return 0;
		})) {
			scheduleEndRetry(retryKey, cancelled, () -> endSplitWithRetryAsync(from, to, onSettled, cancelled));
		}
	}

	private static void runSettled(@Nullable Action0 onSettled) {
		if (null == onSettled)
			return;
		try {
			onSettled.run();
		} catch (Exception e) {
			// 回调失败不影响settle终局语义（清除日志的收敛由leader-ready补发兜底）。
			logger.error("endSettled callback fail", e);
		}
	}

	public int checkFreeManager() {
		var r = new CheckFreeManager();
		r.SendForWait(service.GetSocket()).await();
		if (r.getResultCode() != 0)
			throw new RuntimeException("error=" + IModule.getErrorCode(r.getResultCode()));
		return r.Result.getCount();
	}
}
