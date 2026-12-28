package Zeze.Dbh2;

import java.util.Objects;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import Zeze.Builtin.Dbh2.BBatch;
import Zeze.Builtin.Dbh2.BBucketMeta;
import Zeze.Builtin.Dbh2.BBucketMeta.Data;
import Zeze.Builtin.Dbh2.BWalk;
import Zeze.Builtin.Dbh2.BWalkKeyValue;
import Zeze.Builtin.Dbh2.CommitBatch;
import Zeze.Builtin.Dbh2.Get;
import Zeze.Builtin.Dbh2.KeepAlive;
import Zeze.Builtin.Dbh2.PrepareBatch;
import Zeze.Builtin.Dbh2.SetBucketMeta;
import Zeze.Builtin.Dbh2.SplitPut;
import Zeze.Builtin.Dbh2.UndoBatch;
import Zeze.Builtin.Dbh2.Walk;
import Zeze.Builtin.Dbh2.WalkKey;
import Zeze.Config;
import Zeze.Net.AsyncSocket;
import Zeze.Net.Binary;
import Zeze.Net.Protocol;
import Zeze.Net.ProtocolHandle;
import Zeze.Raft.Agent;
import Zeze.Raft.Raft;
import Zeze.Raft.RaftConfig;
import Zeze.Raft.RaftLog;
import Zeze.Serialize.ByteBuffer;
import Zeze.Transaction.DispatchMode;
import Zeze.Transaction.LeaseFence;
import Zeze.Transaction.Procedure;
import Zeze.Util.Action0;
import Zeze.Util.Action2;
import Zeze.Util.FastLock;
import Zeze.Util.FuncLong;
import Zeze.Util.RocksDatabase;
import Zeze.Util.Task;
import Zeze.Util.TaskOneByOneByKey;
import Zeze.Util.TaskSpec;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.rocksdb.RocksDBException;
import org.rocksdb.RocksIterator;
import org.jspecify.annotations.Nullable;

/**
 * Dbh2 单桶 Raft 服务节点：负责一个桶的数据存储、协议处理与分桶/迁移流程。
 */
public class Dbh2 extends AbstractDbh2 implements AutoCloseable {
	private static final Logger logger = LogManager.getLogger(Dbh2.class);
	private final Dbh2Config dbh2Config = new Dbh2Config();
	private Raft raft;
	private Dbh2StateMachine stateMachine;
	private final @Nullable Dbh2Manager manager;
	private final Locks locks = new Locks();

	public Locks getLocks() {
		return locks;
	}

	public static String formatMeta(@Nullable Data meta) {
		return meta == null ? "" : meta.getDatabaseName() + '.' + meta.getTableName() +
				'[' + meta.getKeyFirst() + ',' + meta.getKeyLast() + ']';
	}

	public class Dbh2RaftServer extends Zeze.Raft.Server {
		public Dbh2RaftServer(Raft raft, String name, Config config) {
			super(raft, name, config);
			setInstanceName(raft.getName());
		}

		private final FastLock prepareQueueLock = new FastLock();
		private @Nullable ConcurrentLinkedQueue<Action0> prepareQueue;

		public void setupPrepareQueue() {
			prepareQueueLock.lock();
			try {
				if (null == prepareQueue)
					prepareQueue = new ConcurrentLinkedQueue<>();
			} finally {
				prepareQueueLock.unlock();
			}
		}

		public @Nullable ConcurrentLinkedQueue<Action0> takePrepareQueue() {
			prepareQueueLock.lock();
			try {
				var tmp = prepareQueue;
				prepareQueue = null;
				return tmp;
			} finally {
				prepareQueueLock.unlock();
			}
		}

		// 原子释放拦截队列并交由 raft 串行执行器排空：在释放 prepareQueueLock 之前提交
		// executeUserTask，保证队列内旧请求严格先于解锁后新到的 PrepareBatch 串行执行，
		// 且绝不在 raft.lock 线程上同步执行用户 RPC。
		public void releasePrepareQueue() {
			prepareQueueLock.lock();
			try {
				var tmp = prepareQueue;
				prepareQueue = null;
				if (null != tmp && !tmp.isEmpty())
					raft.executeUserTask(() -> performPrepareQueue(tmp));
			} finally {
				prepareQueueLock.unlock();
			}
		}

		@Override
		public <P extends Protocol<?>> void dispatchRaftRpcResponse(P p, ProtocolHandle<P> responseHandle,
																	ProtocolFactoryHandle<?> factoryHandle) {
			Raft.executeImportantTask(() -> {
				try {
					responseHandle.handle(p);
				} catch (Exception e) {
					logger.error("", e);
				}
			});
		}

		@Override
		public void dispatchRaftRequest(Protocol<?> p, FuncLong func, String name, Action0 cancel,
										DispatchMode mode) throws Exception {
			if (isQueryRequest(p.getTypeId())) {
				// 允许Get请求并发：query不注册事务、不参与门槛序，锁外常规派发。
				super.dispatchRaftRequest(p, func, name, cancel, mode);
				return;
			}

			// 拦截检查与提交串行执行器必须在 prepareQueueLock 内原子完成，确保不晚于 setupPrepareQueue 漏入迁出写入
			prepareQueueLock.lock();
			try {
				if (null != prepareQueue && isPrepareRequest(p.getTypeId())) {
					prepareQueue.add(() -> TaskSpec.ofFunc(func, p).call());
					return;
				}
				raft.executeUserTask(() -> TaskSpec.ofFunc(func, p).call());
			} finally {
				prepareQueueLock.unlock();
			}
		}
	}

	private static boolean isQueryRequest(long typeId) {
		return typeId == Get.TypeId_
				|| typeId == Walk.TypeId_
				|| typeId == WalkKey.TypeId_;
	}

	private static boolean isPrepareRequest(long typeId) {
		return typeId == PrepareBatch.TypeId_;
	}

	// 死桶不拥有键域，始终允许重定向，避免与单字节哨兵键误判自指
	private static boolean isLocateSelf(BBucketMeta.Data bucketMeta, BBucketMeta.Data locate) {
		if (Bucket.DeadBucketMetaBound.equals(bucketMeta.getKeyFirst())
				&& Bucket.DeadBucketMetaBound.equals(bucketMeta.getKeyLast()))
			return false;
		return locate.getKeyFirst().equals(bucketMeta.getKeyFirst());
	}

	// 新建桶在 SetBucketMeta 生效前或关闭/恢复窗口无元数据，返回 eBucketNotReady 供调用方重试
	private boolean isBucketNotReady() {
		var b = stateMachine.getBucket();
		return b == null || b.getBucketMeta() == null;
	}

	public Raft getRaft() {
		return raft;
	}

	public Dbh2StateMachine getStateMachine() {
		return stateMachine;
	}

	public @Nullable Dbh2Manager getManager() {
		return manager;
	}

	public Dbh2Config getDbh2Config() {
		return dbh2Config;
	}

	public Dbh2(@Nullable Dbh2Manager manager, String raftName, @Nullable RocksDatabase database,
				RaftConfig raftConf, @Nullable Config config,
				TaskOneByOneByKey taskOneByOne) {
		this.manager = manager;

		var selfNode = raftConf.getNodes().get(raftName);
		if (!selfNode.isSuggestMajority()) {
			// 根据配置，发现自己不是推荐的多数派，先去检测(等待)建议的多数派产生Leader。
			// 如果检测失败，继续启动过程，此后即时不是推荐的，也可能成为Leader。
			Agent.waitForLeader(raftConf);
		}
		if (config == null)
			config = Config.load();
		config.parseCustomize(this.dbh2Config);

		try {
			stateMachine = new Dbh2StateMachine(this);
			// 桶存储写选项由RaftConfig.SyncWrite决定（默认普通写），与LogSequence同源同值。
			var writeOptions = raftConf.isSyncWrite()
					? RocksDatabase.getSyncWriteOptions() : RocksDatabase.getDefaultWriteOptions();
			stateMachine.setWriteOptions(writeOptions);
			raft = new Raft(stateMachine, raftName, database, raftConf, config,
					"Zeze.Dbh2.Server", Dbh2RaftServer::new, taskOneByOne);
			raft.getServer().getSocketOptions().setInputBufferMaxProtocolSize(100 * 1024 * 1024);
			raft.getServer().getSocketOptions().setOutputBufferMaxSize(100 * 1024 * 1024);
			raft.getRaftConfig().setSnapshotCommitDelayed(true);
			logger.info("newRaft: {}", raft.getName());
			stateMachine.openBucket();

			RegisterProtocols(raft.getServer());
			raft.setOnLeaderReady(this::recoverSplitting);
			raft.setOnStepDown(this::onStepDown);
			raft.setOnFollowerReceiveKeepAlive(this::onFollowerReceiveKeepAlive);
			raft.getServer().start();
		} catch (Exception ex) {
			// 半失败逆序清理已初始化的 raft 与状态机句柄，避免目录被占用
			if (null != raft) {
				try {
					raft.shutdown();
				} catch (Exception e) {
					ex.addSuppressed(e);
					logger.error("constructor cleanup: raft.shutdown fail. {}", raftName, e);
				}
			}
			if (null != stateMachine) {
				try {
					stateMachine.close();
				} catch (Exception e) {
					ex.addSuppressed(e);
					logger.error("constructor cleanup: stateMachine.close fail. {}", raftName, e);
				}
			}
			throw new RuntimeException(ex);
		}
	}

	private volatile boolean closed;

	@Override
	public void close() {
		if (closed)
			return;
		closed = true;
		logger.info("closeRaft: {}", raft.getName());
		// 逐项独立清理并在结束后重抛首个异常，确保 raft 失败时仍释放 stateMachine 与分桶代理句柄
		Exception first = null;
		try {
			raft.shutdown();
		} catch (Exception e) {
			first = e;
			logger.error("closeRaft: raft.shutdown fail. {}", raft.getName(), e);
		}
		// 必须在 raft.shutdown 之后、stateMachine.close 之前持锁关闭分桶代理：
		// 既与 startSplit 创建代理互斥避免关后泄漏，又立即中止在途 SplitPut 释放 RocksIterator 避免关库卡 30s。
		Dbh2Agent splittingAgent;
		lock();
		try {
			splittingAgent = dbh2Splitting;
			dbh2Splitting = null;
		} finally {
			unlock();
		}
		if (null != splittingAgent) {
			try {
				splittingAgent.close();
			} catch (Exception e) {
				logger.error("closeRaft: dbh2Splitting.close fail. {}", raft.getName(), e);
				if (null == first)
					first = e;
			}
		}
		try {
			stateMachine.close();
		} catch (Exception e) {
			logger.error("closeRaft: stateMachine.close fail. {}", raft.getName(), e);
			if (null == first)
				first = e;
		}
		if (null != first)
			throw new RuntimeException(first);
	}

	@Override
	protected long ProcessSetBucketMetaRequest(SetBucketMeta r) {
		var bucket = stateMachine.getBucket();
		if (bucket != null && !bucket.isSetBucketMetaAllowed(r.Argument))
			return errorCode(eSplitFenced);
		var log = new LogSetBucketMeta(r);
		raft.appendLog(log, r.Result, (raftLog, result)
				-> r.SendResultCode(result ? log.getApplyResultCode() : Procedure.CancelException));
		return 0;
	}

	private boolean isReadLeaseFresh(long expectedTerm) {
		var r = raft;
		if (r == null)
			return true;
		return r.isLeaderQuorumFresh(expectedTerm, r.defaultQuorumLeaseMaxAgeNanos());
	}

	private long sendGetBucketMismatch(Zeze.Builtin.Dbh2.Get r, Bucket bucket, BBucketMeta.Data currentMeta) {
		var locate = bucket.getSplitMetaHistory().locate(r.Argument.getKey());
		if (locate != null && !isLocateSelf(currentMeta, locate)
				&& bucket.inBucket(locate, r.Argument.getDatabase(), r.Argument.getTable(), r.Argument.getKey()))
			r.Result.setRedirectRaftConfig(locate.getRaftConfig());
		r.SendResultCode(errorCode(eBucketMismatch));
		return 0;
	}

	@Override
	protected long ProcessGetRequest(Zeze.Builtin.Dbh2.Get r) throws RocksDBException {
		// 先校验多数派读租约再查元数据：防止未就绪/孤立旧主误报 eBucketNotReady
		long readTerm = raft != null ? raft.getLogSequence().getTerm() : 0L;
		if (!isReadLeaseFresh(readTerm))
			return Procedure.RaftRetry;
		var bucket = stateMachine.getBucket();
		var metaOnCheck = bucket != null ? bucket.getBucketMeta() : null;
		if (metaOnCheck == null)
			return errorCode(eBucketNotReady);
		stateMachine.counterGet.incrementAndGet();
		// 读前快照 meta；miss 时复核引用，若期间发生收尾换代则返回 eBucketMismatch 重路由（endSplit/endMove 先切 meta 后 deleteToEnd）
		if (!bucket.inBucket(metaOnCheck, r.Argument.getDatabase(), r.Argument.getTable(), r.Argument.getKey()))
			return sendGetBucketMismatch(r, bucket, metaOnCheck);
		var value = bucket.get(r.Argument.getKey());
		if (!isReadLeaseFresh(readTerm))
			return Procedure.RaftRetry;
		if (null == value || value.size() == 0) { // 空值为分桶墓碑标记，视为不存在
			var metaOnMiss = bucket.getBucketMeta();
			if (metaOnMiss != metaOnCheck
					|| !bucket.inBucket(metaOnMiss, r.Argument.getDatabase(), r.Argument.getTable(), r.Argument.getKey()))
				return sendGetBucketMismatch(r, bucket, metaOnMiss != null ? metaOnMiss : metaOnCheck);
			r.Result.setNull(true);
		} else {
			r.Result.setValue(value);
			stateMachine.sizeGet.addAndGet(value.size());
		}
		r.SendResult();
		return 0;
	}

	@Override
	protected long ProcessKeepAliveRequest(KeepAlive r) {
		r.SendResult();
		return 0;
	}

	@Override
	protected long ProcessPrepareBatchRequest(PrepareBatch r) throws Exception {
		if (isBucketNotReady())
			return errorCode(eBucketNotReady);
		var tid = r.Argument.getBatch().getTid();
		if (stateMachine.getTransactions().containsKey(tid)
				|| stateMachine.isTombstonedPending(tid)
				|| stateMachine.isAbortedTid(tid))
			return errorCode(eDuplicateTid);
		var bucket = Objects.requireNonNull(stateMachine.getBucket());
		if (!bucket.inBucket(r.Argument.getDatabase(), r.Argument.getTable()))
			return errorCode(eBucketMismatch);

		var refused = r.Result;
		var splitHistory = bucket.getSplitMetaHistory();
		var fenceGuards = r.Argument.getBatch().getFenceGuards();
		var currentMeta = Objects.requireNonNull(bucket.getBucketMeta());
		for (var e : r.Argument.getBatch().getPuts().entrySet()) {
			var key = e.getKey();
			var value = e.getValue();
			if (!bucket.inBucket(currentMeta, key)) {
				var locate = splitHistory.locate(key);

				if (null == locate || isLocateSelf(currentMeta, locate)
						|| !bucket.inBucket(locate, r.Argument.getDatabase(), r.Argument.getTable(), key))
					return errorCode(eBucketNotFound); // 找不到、越界或者又找到了自己。

				var batches = refused.getRefused().computeIfAbsent(locate.getRaftConfig(), (__) -> new BBatch.Data());
				batches.setFenced(r.Argument.getBatch().isFenced());
				batches.getPuts().put(key, value);
				var guardMode = fenceGuards.get(key);
				if (guardMode != null)
					batches.getFenceGuards().put(key, guardMode);
			}
		}
		for (var del : r.Argument.getBatch().getDeletes()) {
			if (!bucket.inBucket(currentMeta, del)) {
				var locate = splitHistory.locate(del);

				if (null == locate || isLocateSelf(currentMeta, locate)
						|| !bucket.inBucket(locate, r.Argument.getDatabase(), r.Argument.getTable(), del))
					return errorCode(eBucketNotFound); // 找不到、越界或者又找到了自己。

				var batches = refused.getRefused().computeIfAbsent(locate.getRaftConfig(), (__) -> new BBatch.Data());
				batches.setFenced(r.Argument.getBatch().isFenced());
				batches.getDeletes().add(del);
				var guardMode = fenceGuards.get(del);
				if (guardMode != null)
					batches.getFenceGuards().put(del, guardMode);
			}
		}

		// 移除拒绝的数据。
		for (var e : refused.getRefused().values()) {
			for (var p : e.getPuts().entrySet()) {
				r.Argument.getBatch().getPuts().remove(p.getKey());
				fenceGuards.remove(p.getKey());
			}
			for (var d : e.getDeletes()) {
				r.Argument.getBatch().getDeletes().remove(d);
				fenceGuards.remove(d);
			}
		}

		// Lockey 获取与 fenceGuards 校验全部下沉到 Dbh2StateMachine.prepareBatch(apply) 按全局 Raft 日志序确定性执行，
		// 彻底消除 Leader 推测锁撞 Follower fatalKill 与跨任期陈旧读提交窗口。
		var log = new LogPrepareBatch(r);
		getRaft().appendLog(log, r.Result, (raftLog, result)
				-> r.SendResultCode(result ? log.getApplyResultCode() : Procedure.CancelException));
		return 0;
	}

	@Override
	protected long ProcessCommitBatchRequest(CommitBatch r) {
		getRaft().appendLog(new LogCommitBatch(r), r.Result,
				(raftLog, result) -> r.SendResultCode(result ? 0 : Procedure.CancelException));
		return 0;
	}

	@Override
	protected long ProcessUndoBatchRequest(UndoBatch r) {
		getRaft().appendLog(new LogUndoBatch(r), r.Result,
				(raftLog, result) -> r.SendResultCode(result ? 0 : Procedure.CancelException));
		return 0;
	}

	private boolean walkDesc(Bucket bucket, BBucketMeta.Data meta, Binary exclusiveStartKey, int proposeLimit,
							 Binary prefix, Action2<Binary, RocksIterator> fill) throws Exception {
		try (var it = bucket.getData().iterator()) {
			var upper = meta.getKeyLast();
			if (exclusiveStartKey.size() > 0 && (upper.size() == 0 || exclusiveStartKey.compareTo(upper) < 0))
				upper = exclusiveStartKey;
			var prefixUpper = prefix.size() > 0 ? prefixUpperBound(prefix) : null;
			if (prefixUpper != null && (upper.size() == 0 || prefixUpper.compareTo(upper) < 0))
				upper = prefixUpper;
			if (upper.size() == 0)
				it.seekToLast();
			else {
				it.seekForPrev(upper.copyIf());
				// 游标、桶尾与前缀上界均为排他边界，seekForPrev 会包含等值键。
				if (RocksDatabase.isValidOrThrow(it) && upper.contentEquals(it.key()))
					it.prev();
			}

			var count = proposeLimit;
			var bucketEnd = false;
			var lower = meta.getKeyFirst();
			for (; RocksDatabase.isValidOrThrow(it) && count > 0; it.prev()) {
				var key = new Binary(it.key());
				if (key.compareTo(lower) < 0 || (prefix.size() > 0 && !key.startsWith(prefix))) {
					bucketEnd = true;
					break;
				}
				if (it.value().length == 0) // 空值为分桶墓碑标记，跳过且不消耗页配额
					continue;
				fill.run(key, it);
				count--;
			}

			return bucketEnd || !RocksDatabase.isValidOrThrow(it);
		}
	}

	// 计算大于所有 prefix 开头键的最小字节串上界；全 0xFF 无有限上界返回 null
	private static @Nullable Binary prefixUpperBound(Binary prefix) {
		var bytes = prefix.toBytes(); // 副本，避免原地修改入参
		for (var i = bytes.length - 1; i >= 0; --i) {
			if (bytes[i] != -1) {
				++bytes[i];
				return new Binary(bytes, 0, i + 1);
			}
		}
		return null;
	}

	private boolean walk(Bucket bucket, BBucketMeta.Data meta, Binary exclusiveStartKey, int proposeLimit,
						 boolean desc, Binary prefix, Action2<Binary, RocksIterator> fill) throws Exception {
		if (desc) {
			return walkDesc(bucket, meta, exclusiveStartKey, proposeLimit, prefix, fill);
		}

		try (var it = bucket.getData().iterator()) {
			var lower = meta.getKeyFirst();
			if (exclusiveStartKey.compareTo(lower) > 0)
				lower = exclusiveStartKey;
			if (prefix.compareTo(lower) > 0)
				lower = prefix;
			if (lower.size() == 0)
				it.seekToFirst();
			else
				it.seek(lower.copyIf());

			if (RocksDatabase.isValidOrThrow(it) && exclusiveStartKey.size() > 0 && exclusiveStartKey.contentEquals(it.key()))
				it.next(); // 跳过排他起始键

			var count = proposeLimit;
			var bucketEnd = false;
			var keyLast = meta.getKeyLast();
			for (; RocksDatabase.isValidOrThrow(it) && count > 0; it.next()) {
				var key = new Binary(it.key());
				if (keyLast.size() > 0 && key.compareTo(keyLast) >= 0) {
					// 分桶中刚完成时，数据可能超过Last，此时应该检查出来并结束walk。
					bucketEnd = true;
					break;
				}
				// 如果使用了prefix，那么发现了新的prefix时，也表示搜索结束。
				if (prefix.size() > 0 && !key.startsWith(prefix)) {
					bucketEnd = true;
					break;
				}
				if (it.value().length == 0) // 空值为分桶墓碑标记，跳过且不消耗页配额
					continue;
				fill.run(key, it);
				count--;
			}

			return bucketEnd || !RocksDatabase.isValidOrThrow(it);
		}
	}

	// 检测死桶、越界游标或客户端陈旧边界，拒绝后由客户端刷新路由重定位
	private boolean isWalkBucketRefuse(BWalk.Data argument, Bucket bucket, BBucketMeta.Data meta) {
		if (Bucket.DeadBucketMetaBound.equals(meta.getKeyFirst())
				&& Bucket.DeadBucketMetaBound.equals(meta.getKeyLast()))
			return true;
		var exclusiveStartKey = argument.getExclusiveStartKey();
		if (exclusiveStartKey.size() > 0 && !bucket.inBucket(meta, exclusiveStartKey))
			return true;
		return argument.isVerifyBucketMeta()
				&& (!meta.getKeyFirst().equals(argument.getExpectedKeyFirst())
				|| !meta.getKeyLast().equals(argument.getExpectedKeyLast()));
	}

	@Override
	protected long ProcessWalkRequest(Walk r) throws Exception {
		long readTerm = raft != null ? raft.getLogSequence().getTerm() : 0L;
		if (!isReadLeaseFresh(readTerm))
			return Procedure.RaftRetry;
		var bucket = stateMachine.getBucket();
		var metaOnCheck = bucket != null ? bucket.getBucketMeta() : null;
		if (metaOnCheck == null)
			return errorCode(eBucketNotReady);
		if (isWalkBucketRefuse(r.Argument, bucket, metaOnCheck)) {
			r.Result.setBucketRefuse(true);
			r.SendResult();
			return 0;
		}
		var bucketEnd = walk(
				bucket, metaOnCheck,
				r.Argument.getExclusiveStartKey(),
				r.Argument.getProposeLimit(),
				r.Argument.isDesc(),
				r.Argument.getPrefix(),
				(key, it) -> r.Result.getKeyValues().add(new BWalkKeyValue.Data(key, new Binary(it.value()))));
		if (!isReadLeaseFresh(readTerm)) {
			r.Result.getKeyValues().clear();
			return Procedure.RaftRetry;
		}
		// 迭代期间若发生收尾换代，丢弃结果并返回 bucketRefuse 触发客户端重定位
		if (bucket.getBucketMeta() != metaOnCheck) {
			r.Result.getKeyValues().clear();
			r.Result.setBucketRefuse(true);
			r.SendResult();
			return 0;
		}
		r.Result.setBucketEnd(bucketEnd);
		r.SendResult();
		return 0;
	}

	@Override
	protected long ProcessWalkKeyRequest(WalkKey r) throws Exception {
		long readTerm = raft != null ? raft.getLogSequence().getTerm() : 0L;
		if (!isReadLeaseFresh(readTerm))
			return Procedure.RaftRetry;
		var bucket = stateMachine.getBucket();
		var metaOnCheck = bucket != null ? bucket.getBucketMeta() : null;
		if (metaOnCheck == null)
			return errorCode(eBucketNotReady);
		if (isWalkBucketRefuse(r.Argument, bucket, metaOnCheck)) {
			r.Result.setBucketRefuse(true);
			r.SendResult();
			return 0;
		}
		var bucketEnd = walk(
				bucket, metaOnCheck,
				r.Argument.getExclusiveStartKey(),
				r.Argument.getProposeLimit(),
				r.Argument.isDesc(),
				r.Argument.getPrefix(),
				(key, it) -> r.Result.getKeys().add(key));
		if (!isReadLeaseFresh(readTerm)) {
			r.Result.getKeys().clear();
			return Procedure.RaftRetry;
		}
		// 同ProcessWalkRequest的正向交错复核。
		if (bucket.getBucketMeta() != metaOnCheck) {
			r.Result.getKeys().clear();
			r.Result.setBucketRefuse(true);
			r.SendResult();
			return 0;
		}
		r.Result.setBucketEnd(bucketEnd);
		r.SendResult();
		return 0;
	}

	class RaftAgentNetClient extends Agent.NetClient {

		public RaftAgentNetClient(Agent agent, String name, Config config) {
			super(agent, name, config);
		}

		@Override
		public <P extends Protocol<?>> void dispatchRpcResponse(P rpc, ProtocolHandle<P> responseHandle,
																ProtocolFactoryHandle<?> factoryHandle) {
			raft.executeUserTask(() -> {
				try {
					responseHandle.handle(rpc);
				} catch (Throwable e) { // run handle. 必须捕捉所有异常。logger.error
					logger.error("Agent.NetClient.dispatchRpcResponse", e);
				}
			});
		}

		@Override
		public void dispatchProtocol(Protocol<?> p, ProtocolFactoryHandle<?> factoryHandle) throws Exception {
			if (p.getTypeId() == Zeze.Raft.LeaderIs.TypeId_) {
				//noinspection DataFlowIssue
				Task.getCriticalThreadPool().execute(() -> TaskSpec.ofFunc(() -> p.handle(this, factoryHandle)).name("InternalRequest").call());
			} else {
				raft.executeUserTask(() -> TaskSpec.ofFunc(() -> p.handle(this, factoryHandle), p).runNow());
			}
		}

		@Override
		public void dispatchProtocol(long typeId, ByteBuffer bb, ProtocolFactoryHandle<?> factoryHandle, @Nullable AsyncSocket so) throws Exception {
			// 不支持事务，传统dispatch即可。
			var p = decodeProtocol(typeId, bb, factoryHandle, so);
			p.dispatch(this, factoryHandle);
		}
	}

	public void tryStartSplit(boolean isMove) throws Exception {
		if (closed || !raft.isLeader())
			return;

		var bucket = stateMachine.getBucket();
		if (null == bucket || bucket.getBucketMeta() == null)
			return;
		var splitting = bucket.getSplittingMeta();
		if (null != splitting) {
			logger.info("start but in splitting or ending. {}->{}", formatMeta(bucket.getBucketMeta()), formatMeta(splitting));
			return; // splitting
		}

		// 上一笔迁移的 pending-settle 标志未清前不启动新迁移，避免单槽覆盖丢失结算恢复源
		var pendingSettle = bucket.getPendingSettle();
		if (null != pendingSettle) {
			logger.info("start split but pending settle not cleared. to={}", formatMeta(pendingSettle.getTo()));
			return;
		}

		startSplit(isMove, -1L);
	}

	/** 供 loadMonitor 周期巡检：若当前 Leader 持有未决 splittingMeta 且无在飞驱动轮次（splitSerialNo==0），触发恢复防永久挂起。 */
	boolean kickStalledSplittingIfNeeded() {
		if (closed || !raft.isLeader())
			return false;
		var bucket = stateMachine.getBucket();
		if (bucket == null)
			return false;
		var splitting = bucket.getSplittingMeta();
		var meta = bucket.getBucketMeta();
		if (splitting == null || meta == null || splitSerialNo != 0)
			return false;
		boolean isMove = isMoveSplittingMeta(meta, splitting);
		logger.warn("kickStalledSplittingIfNeeded resuming stalled split. isMove={} {}->{}",
				isMove, formatMeta(meta), formatMeta(splitting));
		startSplitAsync(isMove, 0L);
		return true;
	}

	private void onFollowerReceiveKeepAlive() {
		// 集群中的leader已经开始工作。自己是follower.
		stateMachine.setLoadSwitch(true);
	}

	private void onStepDown() {
		// 同步失效旧轮次 serialNo、发号区间并摘除待触发回调，防止快速掉主重选后旧回调或旧号段误用
		splitSerialNo = 0;
		var ta = stateMachine.getTidAllocator();
		if (ta != null)
			ta.clearRange();
		stateMachine.clearNoTransactionHandle();
		// onStepDown 在持 raft.mutex 线程执行，禁止同步拿 Dbh2.lock() 或关闭网络代理，转投用户任务池清理
		getRaft().executeUserTask(() -> {
			if (raft.isLeader())
				return;
			releasePrepareGate();
			lock();
			try {
				if (raft.isLeader())
					return;
				closeStaleSplittingAgentLocked(null);
			} finally {
				unlock();
			}
		});
	}

	private void closeStaleSplittingAgentLocked(@Nullable String expectedRaftConfig) {
		var stale = dbh2Splitting;
		if (stale == null)
			return;
		if (expectedRaftConfig != null && expectedRaftConfig.equals(stale.getRaftConfigString()))
			return;
		dbh2Splitting = null;
		try {
			stale.close();
		} catch (Exception ex) {
			logger.warn("closeStaleSplittingAgent fail. {}", raft.getName(), ex);
		}
	}

	private void recoverSplitting() {
		if (!raft.isLeader())
			return;

		// 释放上一任期可能残留的拦截队列，防止新主复选后写请求挂死
		releasePrepareGate();

		// 换主围栏单调时钟锚点，供 driveSplitSync 延迟 replace 投递以避开旧 leader 在途 RPC
		splitLeaderReadyNanos = System.nanoTime();
		stateMachine.setLoadSwitch(true);
		var bucket = stateMachine.getBucket();
		if (bucket == null)
			return;
		var splitting = bucket.getSplittingMeta();
		if (null != splitting) {
			// 仅按元数据边界判别 move/split：move 与源桶同边界，split 的 keyFirst 为严格更大的中位键
			var bucketMeta = bucket.getBucketMeta();
			if (bucketMeta == null)
				return;
			boolean isMove = isMoveSplittingMeta(bucketMeta, splitting);
			splitSerialNo = 0;
			// onLeaderReady 在持 raft.mutex 线程执行，须异步转投工作池避免 ABBA 死锁
			startSplitAsync(isMove, 0L);
			return;
		}
		splitSerialNo = 0;
		if (dbh2Splitting != null) {
			// 前一任期残留的分桶目标代理已无对应 splittingMeta，异步关闭防止跨代复用篡改已上线旧目标桶
			getRaft().executeUserTask(() -> {
				lock();
				try {
					var b = stateMachine.getBucket();
					if (b == null || b.getSplittingMeta() == null)
						closeStaleSplittingAgentLocked(null);
				} finally {
					unlock();
				}
			});
		}

		// splittingMeta 已清空但 pendingSettle 仍在：迁移已 commit 但结算未终局，幂等补发结算通知
		var pending = bucket.getPendingSettle();
		if (null != pending) {
			logger.info("recoverSplitting pending-settle reissue. isMove={} from={} to={}",
					null == pending.getFrom(), formatMeta(pending.getFrom()), formatMeta(pending.getTo()));
			var from = pending.getFrom();
			if (from != null)
				//noinspection DataFlowIssue
				manager.getMasterAgent().endSplitWithRetryAsync(from, pending.getTo(),
						() -> appendClearPendingSettle(pending.getTo()), () -> closed);
			else
				//noinspection DataFlowIssue
				manager.getMasterAgent().endMoveWithRetryAsync(pending.getTo(),
						() -> appendClearPendingSettle(pending.getTo()), () -> closed);
		}
	}

	// 结算终局后异步追加清除日志；任期内失败按 5s 退避重试直至清除、掉主或关闭
	private void appendClearPendingSettle(BBucketMeta.Data to) {
		if (closed || !raft.isLeader())
			return;
		var bucket = stateMachine.getBucket();
		var pending = bucket != null ? bucket.getPendingSettle() : null;
		if (pending == null || !pending.getTo().getKeyFirst().equals(to.getKeyFirst())
				|| !pending.getTo().getRaftConfig().equals(to.getRaftConfig()))
			return;
		try {
			getRaft().appendLog(new LogClearPendingSettle(to), (raftLog, ok) -> {
				if (!Boolean.TRUE.equals(ok))
					scheduleClearPendingSettleRetry(to);
			});
		} catch (Exception e) {
			logger.warn("appendClearPendingSettle fail, schedule retry. to={}", formatMeta(to), e);
			scheduleClearPendingSettleRetry(to);
		}
	}

	private void scheduleClearPendingSettleRetry(BBucketMeta.Data to) {
		if (closed || !raft.isLeader())
			return;
		TaskSpec.ofAction(() -> appendClearPendingSettle(to))
				.name("Dbh2.ClearPendingSettleRetry").scheduleNow(5_000);
	}

	private volatile long splitSerialNo;
	private long endSplitStartedSerialNo;
	private volatile @Nullable Dbh2Agent dbh2Splitting;
	// 事务同步投递状态：单 RPC 在途（FIFO），splitLeaderReadyNanos 为换主围栏单调锚点
	private final AtomicBoolean splitSyncInFlight = new AtomicBoolean();
	private volatile long splitLeaderReadyNanos;

	private @Nullable RocksIterator locateFirst() {
		var bucket = Objects.requireNonNull(stateMachine.getBucket());
		var it = bucket.getData().iterator();
		try {
			it.seekToFirst();
			if (RocksDatabase.isValidOrThrow(it))
				return it;
		} catch (Throwable e) {
			it.close();
			throw e;
		}
		it.close();
		return null;
	}

	// 比较目标 raftConfig 的 sortedNames 是否与本桶一致（自指守卫）
	private boolean isSelfReference(BBucketMeta.Data splitting) {
		try {
			return raft.getRaftConfig().getSortedNames()
					.equals(RaftConfig.loadFromString(splitting.getRaftConfig()).getSortedNames());
		} catch (Exception e) {
			logger.warn("startSplit parse splitting raftConfig fail, treat as not self. entry={}",
					splitting.getRaftConfig(), e);
			return false;
		}
	}

	private @Nullable RocksIterator locateMiddle() throws RocksDBException {
		var bucket = Objects.requireNonNull(stateMachine.getBucket());
		var it = bucket.getData().iterator();
		try {
			var keyNumbers = bucket.getData().getKeyNumbers();
			var count = keyNumbers / 2;
			if (count <= 0) {
				it.close();
				return null;
			}
			//noinspection StatementWithEmptyBody
			for (it.seekToFirst(); RocksDatabase.isValidOrThrow(it) && count > 0; it.next(), --count) {
			}
			if (!RocksDatabase.isValidOrThrow(it)) {
				it.close();
				throw new RocksDBException("middle key not found.");
			}
			logger.info("splitting start locateMiddle keyNumbers={} middle={} {}",
					keyNumbers, new Binary(it.key()),
					formatMeta(stateMachine.getBucket().getBucketMeta()));
			return it;
		} catch (Throwable e) {
			it.close();
			throw e;
		}
	}

	private @Nullable RocksIterator locateMiddle(Binary middleKey) {
		//noinspection DataFlowIssue
		var it = stateMachine.getBucket().getData().iterator();
		try {
			it.seek(Database.copyIf(middleKey.bytesUnsafe(), middleKey.getOffset(), middleKey.size()));
			if (!RocksDatabase.isValidOrThrow(it)) {
				it.close();
				return null;
			}
			return it;
		} catch (Throwable e) {
			it.close();
			throw e;
		}
	}

	private static void performPrepareQueue(@Nullable ConcurrentLinkedQueue<Action0> tmpQueue) {
		if (null != tmpQueue) {
			for (var trans : tmpQueue) {
				try {
					trans.run();
				} catch (Exception e) {
					logger.error("", e);
				}
			}
		}
	}

	// Raft 回调在持 raft.mutex 线程执行，禁止同步获取 Dbh2 锁（避免与 waitLeaderReady 构成 ABBA 死锁）；
	// 投递至普通工作池（由 Dbh2.lock 串行化），避免 compact / 网络 RPC / 等待 apply 阻塞 raft.executeUserTask 写路径。
	private void startSplitAsync(boolean isMove, long expectedSerialNo) {
		TaskSpec.ofAction(() -> {
			if (closed || !raft.isLeader())
				return;
			try {
				startSplit(isMove, expectedSerialNo);
			} catch (Exception e) {
				logger.error("startSplitAsync isMove={}", isMove, e);
				if (!closed && raft.isLeader()) {
					var bucket = stateMachine.getBucket();
					if (bucket != null && bucket.getSplittingMeta() != null)
						scheduleSplitRetry(isMove, splitSerialNo);
				}
			}
		}).name("Dbh2.StartSplit").submitNow();
	}

	private void scheduleSplitRetry(boolean isMove, long serialNo) {
		TaskSpec.ofAction(() -> {
			if (closed || !raft.isLeader())
				return;
			var bucket = stateMachine.getBucket();
			if (bucket == null || bucket.getSplittingMeta() == null)
				return;
			try {
				startSplit(isMove, serialNo);
			} catch (Exception e) {
				logger.error("scheduleSplitRetry startSplit fail. isMove={}", isMove, e);
				if (!closed && raft.isLeader() && bucket.getSplittingMeta() != null)
					scheduleSplitRetry(isMove, splitSerialNo);
			}
		}).name("Dbh2.SplitRetry").scheduleNow(1000);
	}
	private static boolean isMoveSplittingMeta(BBucketMeta.Data bucketMeta, BBucketMeta.Data splittingMeta) {
		return splittingMeta.getKeyFirst().compareTo(bucketMeta.getKeyFirst()) == 0
				&& splittingMeta.getKeyLast().compareTo(bucketMeta.getKeyLast()) == 0;
	}

	private void startSplit(boolean isMove, long expectedSerialNo) throws Exception {
		lock();
		try {
			if (closed || !getRaft().isLeader())
				return;
			var bucket = stateMachine.getBucket();
			if (bucket == null || bucket.getBucketMeta() == null)
				return;
			var splitting = bucket.getSplittingMeta(); // 对于timer，这个会调用两次。
			if (expectedSerialNo > 0) {
				if (expectedSerialNo != splitSerialNo)
					return;
			} else if (expectedSerialNo == 0) {
				if (splitSerialNo != 0 || splitting == null)
					return;
			}
			if (null == splitting && bucket.getPendingSettle() != null) {
				logger.info("startSplit skipped: pending settle not cleared. to={}",
						formatMeta(bucket.getPendingSettle().getTo()));
				return;
			}
			// 已有 splittingMeta 时必须按元数据边界推导 move/split，严禁信任调用方入参 isMove（防 TOCTOU 将 SPLIT 按 MOVE 全量删空源桶）
			final boolean effectiveIsMove = null != splitting
					? isMoveSplittingMeta(Objects.requireNonNull(bucket.getBucketMeta()), splitting)
					: isMove;

			// 先验证任期再发布新 serialNo，杜绝先发号后退位导致同任期恢复与重试互相撤销
			//noinspection DataFlowIssue
			long startTerm = raft.getLogSequence().getTerm();
			if (closed || !getRaft().isLeader())
				return;
			var serialNo = manager.atomicSerialNo.incrementAndGet();
			splitSerialNo = serialNo;
			if (closed || !getRaft().isLeader() || raft.getLogSequence().getTerm() != startTerm) {
				if (splitSerialNo == serialNo)
					splitSerialNo = 0;
				return;
			}
			releasePrepareGate();
			RocksIterator it = null;
			boolean startedOrScheduled = false;
			try {
			if (null == splitting) {
				// 第一次开始分桶，准备阶段。
				// 先去manager查一下可用的manager是否够，简单判断，不原子化。
				if (manager.getMasterAgent().checkFreeManager() < dbh2Config.getRaftClusterCount()) {
					logger.warn("splitting not enough free manager. isMove={}", effectiveIsMove);
					if (splitSerialNo == serialNo)
						splitSerialNo = 0;
					return;
				}
				// 上一次分桶结束的deleteRange可能还没compact，此时keyNumbers不准确，这里总是执行一次。
				bucket.getData().compact();

				// 仅临时定位分界 key，用后立即关闭，避免跨 RPC 钉定陈旧快照视图
				var locateIt = effectiveIsMove ? locateFirst() : locateMiddle();
				if (null == locateIt) {
					logger.info("splitting break start: it is null. isMove={}", effectiveIsMove);
					if (splitSerialNo == serialNo)
						splitSerialNo = 0;
					return;
				}
				//noinspection DataFlowIssue
				var newMeta = stateMachine.getBucket().getBucketMeta().copy();
				newMeta.setRaftConfig("");
				newMeta.getHost2Raft().clear();
				newMeta.setSourceRaft(raft.getRaftConfig().getSortedNames());
				if (!effectiveIsMove)
					newMeta.setKeyFirst(new Binary(locateIt.key()));
				locateIt.close();

				splitting = manager.getMasterAgent().createSplitBucket(newMeta);

				// 防止 resume 命中指向自身的陈旧 splitting 条目导致自搬运并删空本桶数据
				if (isSelfReference(splitting)) {
					logger.error("startSplit self-reference refused, abort this round. self={} entry={}",
							raft.getRaftConfig().getSortedNames(), splitting.getRaftConfig());
					if (splitSerialNo == serialNo)
						splitSerialNo = 0;
					return;
				}

				if (closed || !getRaft().isLeader() || serialNo != splitSerialNo
						|| raft.getLogSequence().getTerm() != startTerm)
					return;

				// 设置分桶进行中的标记到 raft 集群中，绑定 startTerm 防止旧主跨任期迟到覆盖。
				var setLog = new LogSetSplittingMeta(splitting);
				getRaft().appendLog(setLog, null, startTerm);
				if (setLog.getApplyResultCode() != 0L) {
					logger.warn("startSplit LogSetSplittingMeta rejected by stateMachine: rc={}",
							setLog.getApplyResultCode());
					if (splitSerialNo == serialNo)
						splitSerialNo = 0;
					return;
				}
				// 创建到分桶目标的客户端。
				logger.info("splitting start... isMove={} {}->{}",
						effectiveIsMove, formatMeta(bucket.getBucketMeta()), formatMeta(splitting));
			}

			if (closed || !raft.isLeader() || serialNo != splitSerialNo)
				return;
			closeStaleSplittingAgentLocked(splitting.getRaftConfig());
			if (null == dbh2Splitting) {
				dbh2Splitting = new Dbh2Agent(splitting.getRaftConfig(), RaftAgentNetClient::new);
				//noinspection DataFlowIssue
				dbh2Splitting.getRaftAgent().setPendingLimit(Integer.MAX_VALUE);
			}

			// 须等 LogSetSplittingMeta apply 生效（开启事务同步入队）后再创建复制迭代器，确保视图与队列并集无遗漏
			var waitApplyCount = 0;
			while (null == bucket.getSplittingMeta()) {
				if (closed || !raft.isLeader() || serialNo != splitSerialNo)
					return;
				if (++waitApplyCount > 1500) {
					logger.warn("splitting wait splittingMeta apply before copy. isMove={}", effectiveIsMove);
					return;
				}
				//noinspection BusyWait
				Thread.sleep(20);
			}
			driveSplitSync();

			it = effectiveIsMove ? locateFirst() : locateMiddle(splitting.getKeyFirst());
			if (null == it) {
				if (closed || !raft.isLeader() || serialNo != splitSerialNo || bucket.getSplittingMeta() == null)
					return;
				logger.info("splitting nothing to copy, go end. isMove={}", effectiveIsMove);
				startedOrScheduled = true;
				blockPrepareUntilNoTransaction(effectiveIsMove, serialNo);
				return;
			}
			if (bucket.getSplittingMeta() != null)
				logger.info("splitting restart... isMove={} {}->{}",
						effectiveIsMove, formatMeta(bucket.getBucketMeta()), formatMeta(splitting));

			long sourceTerm = raft.getLogSequence().getTerm();
			if (closed || !getRaft().isLeader() || serialNo != splitSerialNo
					|| bucket.getSplittingMeta() == null || sourceTerm != startTerm)
				return;
			if (!isReadLeaseFresh(sourceTerm)) {
				logger.warn("splitting copy deferred: leader read lease not fresh, scheduling retry. term={} isMove={}",
						sourceTerm, effectiveIsMove);
				startedOrScheduled = true;
				scheduleSplitRetry(effectiveIsMove, serialNo);
				return;
			}
			// 开始同步数据，这个阶段对于rocks时同步访问的，对于网络是异步的。
			var puts = buildSplitPut(it, sourceTerm);
			var fit = it;
			var agent = dbh2Splitting;
			if (agent == null)
				return;
			startedOrScheduled = true;
			Objects.requireNonNull(agent.getRaftAgent()).send(puts, (p) -> splitPutNext(effectiveIsMove, (SplitPut)p, fit, serialNo));
			it = null;
			} finally {
				if (null != it)
					it.close();
				// 若因中途早退/校验失败退出且本桶仍持有未决 splittingMeta，必须保活重试链防止永久挂起
				if (!startedOrScheduled && !closed && raft.isLeader() && serialNo == splitSerialNo
						&& bucket.getSplittingMeta() != null) {
					scheduleSplitRetry(effectiveIsMove, serialNo);
				}
			}
		} finally {
			unlock();
		}
	}

	private SplitPut buildSplitPut(RocksIterator it, long sourceTerm) {
		var r = new SplitPut();
		r.Argument.setFromTransaction(false);
		r.Argument.setSourceTerm(sourceTerm);
		var count = dbh2Config.getSplitPutCount();
		for (; RocksDatabase.isValidOrThrow(it) && count > 0; it.next(), --count) {
			r.Argument.getPuts().put(new Binary(it.key()), new Binary(it.value()));
		}
		return r;
	}

	public long splitPutNext(boolean isMove, SplitPut r, RocksIterator it, long serialNo) {
		try {
			if (r.getResultCode() == errorCode(eSplitFenced)) {
				it.close();
				logger.warn("splitPutNext fenced by target bucket, stop stale split. isMove={}", isMove);
				return 0;
			}
			// 重发命中去重存根返回 RaftApplied，视为成功
			var hasError = r.getResultCode() != 0 && r.getResultCode() != Procedure.RaftApplied;
			var agent = dbh2Splitting;
			if (closed || !raft.isLeader() || agent == null || serialNo != splitSerialNo) {
				it.close();
				// 仅在本机仍为 leader 且回调属于当前轮次时异步重试，避免在关键线程池阻塞或由陈旧回调触发新一轮分桶
				if (hasError && !closed && raft.isLeader() && serialNo == splitSerialNo)
					startSplitAsync(isMove, serialNo);
				return 0;
			}

			if (hasError) {
				it.close();
				startSplitAsync(isMove, serialNo);
				return 0;
			}

			long sourceTerm = raft.getLogSequence().getTerm();
			if (!isReadLeaseFresh(sourceTerm)) {
				it.close();
				logger.warn("splitPutNext aborted: leader read lease not fresh, scheduling retry. term={} isMove={}",
						sourceTerm, isMove);
				scheduleSplitRetry(isMove, serialNo);
				return 0;
			}
			var puts = buildSplitPut(it, sourceTerm);
			if (puts.Argument.getPuts().isEmpty()) {
				it.close();

				blockPrepareUntilNoTransaction(isMove, serialNo);
				return 0;
			}

			Objects.requireNonNull(agent.getRaftAgent()).send(puts, (p) -> splitPutNext(isMove, (SplitPut)p, it, serialNo));
		} catch (Exception ex) {
			it.close();
			logger.error("isMove={}", isMove, ex);
			// 本轮仍有效时异步重入 startSplit 续走 resume，防止同任期内分桶悬挂
			if (raft.isLeader() && serialNo == splitSerialNo)
				startSplitAsync(isMove, serialNo);
		}
		return 0;
	}

	private void releasePrepareGate() {
		stateMachine.clearNoTransactionHandle();
		((Dbh2RaftServer)getRaft().getServer()).releasePrepareQueue();
	}

	private void blockPrepareUntilNoTransaction(boolean isMove, long serialNo) {
		if (!raft.isLeader()) {
			releasePrepareGate();
			return;
		}
		if (serialNo != splitSerialNo)
			return;
		//noinspection DataFlowIssue
		var meta = stateMachine.getBucket().getBucketMeta();
		var splittingMeta = stateMachine.getBucket().getSplittingMeta();
		logger.info("splitting end ... isMove={} {}->{}",
				isMove, formatMeta(meta), formatMeta(splittingMeta));

		// 截住新的事务请求。
		var server = (Dbh2RaftServer)getRaft().getServer();
		server.setupPrepareQueue();

		// 在队列中追加 Raft HeartbeatLog 屏障：
		// PrepareBatch 已下沉至 Raft apply 注册 transactions，挂闸后必须等此前已 appendLog 的 LogPrepareBatch
		// 全部按日志序完成 apply，才检查无进行中事务并启动 endSplit0（零新状态）。
		getRaft().executeUserTask(() -> {
			if (!raft.isLeader()) {
				releasePrepareGate();
				return;
			}
			if (serialNo != splitSerialNo)
				return;
			try {
				getRaft().appendBarrier((log, applied) -> getRaft().executeUserTask(() -> {
					if (!raft.isLeader()) {
						releasePrepareGate();
						return;
					}
					if (serialNo != splitSerialNo)
						return;
					if (!Boolean.TRUE.equals(applied)) {
						deferEndSplit(isMove, serialNo);
						return;
					}
					Runnable endSplitTask = () -> endSplit0(isMove, serialNo);
					if (stateMachine.setupOneShotIfNoTransaction(endSplitTask)) {
						// 仅在屏障完成后且确实挂起等待在途事务时才启动 1s 防饿死放行定时器，并绑定本波次精确回调引用，
						// 杜绝 appendBarrier 耗时 > 1s 导致定时器提前空转失活，以及与 deferEndSplit 互抢 handle / 叠加调度
						TaskSpec.ofAction(() -> getRaft().executeUserTask(
								() -> consumePrepareAndBlockAgain(isMove, serialNo, endSplitTask))).scheduleNow(1000);
					}
				}));
			} catch (Throwable ex) {
				logger.warn("blockPrepareUntilNoTransaction barrier appendLog failed. isMove={}", isMove, ex);
				deferEndSplit(isMove, serialNo);
			}
		});
	}

	private void consumePrepareAndBlockAgain(boolean isMove, long serialNo, Runnable expectedHandle) {
		if (!raft.isLeader()) {
			releasePrepareGate();
			return;
		}
		if (serialNo != splitSerialNo)
			return;
		if (stateMachine.takeNoTransactionHandle(expectedHandle)) {
			// 原子摘除本波次待触发的 endSplit0 回调后再放行积压 Prepare 并重新挂闸，杜绝与 triggerNoTransactionIf 竞态并发双发 endSplit0/LogEndSplit
			var server = (Dbh2RaftServer)getRaft().getServer();
			performPrepareQueue(server.takePrepareQueue());
			blockPrepareUntilNoTransaction(isMove, serialNo);
		}
	}

	private void deferEndSplit(boolean isMove, long serialNo) {
		releasePrepareGate();
		TaskSpec.ofAction(() -> getRaft().executeUserTask(
				() -> blockPrepareUntilNoTransaction(isMove, serialNo))).schedule(1000);
	}

	private void endSplit0(boolean isMove, long serialNo) {
		if (!raft.isLeader()) {
			releasePrepareGate();
			return; // 掉主：释放拦截队列并终止重试链，新leader经recoverSplitting→startSplit续走全流程
		}
		if (serialNo != splitSerialNo || endSplitStartedSerialNo == serialNo)
			return;
		//noinspection DataFlowIssue
		var splittingMeta = stateMachine.getBucket().getSplittingMeta();
		if (null == splittingMeta) {
			logger.info("endSplit0 skipped: splittingMeta already cleared. isMove={}", isMove);
			releasePrepareGate();
			return;
		}
		// 必须等事务同步队列全部送达后再收尾，并原子快照此时已送达的复制 seq，供 LogEndSplit/LogEndMove 在全副本确定性校验
		long expectedSplitSyncSeq = stateMachine.getSyncedSplitSyncSeqOrNegative();
		if (expectedSplitSyncSeq < 0L) {
			driveSplitSync();
			deferEndSplit(isMove, serialNo);
			return;
		}
		var splittingAgent = dbh2Splitting;
		if (null == splittingAgent) {
			releasePrepareGate();
			if (!closed && raft.isLeader() && serialNo == splitSerialNo)
				scheduleSplitRetry(isMove, serialNo);
			return;
		}
		long sourceTerm = raft.getLogSequence().getTerm();
		if (!isReadLeaseFresh(sourceTerm)) {
			logger.warn("endSplit0 deferred: leader read lease not fresh. term={} isMove={}", sourceTerm, isMove);
			deferEndSplit(isMove, serialNo);
			return;
		}
		endSplitStartedSerialNo = serialNo;
		// 第一步，设置新桶的meta（携带当前源桶 Raft 任期，由目标桶单调任期+封桶围栏拦截分区旧主）
		var metaToSend = splittingMeta.copy();
		metaToSend.setSourceTerm(sourceTerm);
		try {
			splittingAgent.setBucketMetaAsync(metaToSend, (p) -> {
				getRaft().executeUserTask(() -> endSplit1(p, isMove, serialNo, expectedSplitSyncSeq, sourceTerm));
				return 0;
			});
		} catch (Throwable ex) {
			logger.warn("endSplit0 setBucketMetaAsync fail. isMove={}", isMove, ex);
			releasePrepareGate();
			if (!closed && raft.isLeader() && serialNo == splitSerialNo)
				scheduleSplitRetry(isMove, serialNo);
		}
	}

	@SuppressWarnings("unused") // 保留 4 参桥接供既有反射回归测试调用
	private long endSplit1(Protocol<?> p, boolean isMove, long serialNo, long expectedSplitSyncSeq) {
		return endSplit1(p, isMove, serialNo, expectedSplitSyncSeq, raft.getLogSequence().getTerm());
	}

	private long endSplit1(Protocol<?> p, boolean isMove, long serialNo, long expectedSplitSyncSeq, long sourceTerm) {
		if (serialNo != splitSerialNo)
			return 0;
		if (closed || !raft.isLeader()) {
			releasePrepareGate();
			return 0;
		}
		if (raft.getLogSequence().getTerm() != sourceTerm) {
			logger.warn("endSplit1 aborted: raft term changed ({} -> {}), release gate.",
					sourceTerm, raft.getLogSequence().getTerm());
			releasePrepareGate();
			return 0;
		}

		var r = (SetBucketMeta)p;
		if (r.getResultCode() == errorCode(eSplitFenced)) {
			logger.warn("endSplit1 fenced by target bucket, abort stale split. isMove={}", isMove);
			releasePrepareGate();
			return 0;
		}
		if (r.getResultCode() != 0 && r.getResultCode() != Procedure.RaftApplied) {
			releasePrepareGate();
			startSplitAsync(isMove, serialNo);
			return 0;
		}

		var bucket = stateMachine.getBucket();
		var splittingMeta = bucket != null ? bucket.getSplittingMeta() : null;
		if (null == splittingMeta) {
			releasePrepareGate();
			return 0;
		}
		try {
			if (isMove) {
				getRaft().appendLog(new LogEndMove(splittingMeta, expectedSplitSyncSeq), null,
						(raftLog, result) -> endSplit2(raftLog, result, true, serialNo), sourceTerm);
			} else {
				// 原子化设置源桶状态（修改源桶Meta；保存新桶Meta到历史中；删除分桶Meta）。
				var bucketMeta = bucket.getBucketMeta();
				if (bucketMeta == null) {
					releasePrepareGate();
					return 0;
				}
				var from = bucketMeta.copy();
				from.setKeyLast(splittingMeta.getKeyFirst());
				getRaft().appendLog(new LogEndSplit(from, splittingMeta, expectedSplitSyncSeq), null,
						(raftLog, result) -> endSplit2(raftLog, result, false, serialNo), sourceTerm);
			}
		} catch (Exception e) {
			logger.warn("endSplit1 appendLog fail. isMove={}", isMove, e);
			releasePrepareGate();
			if (!closed && raft.isLeader() && serialNo == splitSerialNo)
				scheduleSplitRetry(isMove, serialNo);
		}
		return 0;
	}

	private void endSplit2(RaftLog raftLog, Boolean result, boolean isMove, long serialNo) {
		if (!result || raftLog.getLog().getApplyResultCode() != 0L) {
			if (!raft.isLeader() || serialNo == splitSerialNo)
				releasePrepareGate();
			try {
				// leaderCallback 在持 raft.mutex 线程执行，禁止同步进入 startSplit
				if (!closed && raft.isLeader() && serialNo == splitSerialNo)
					startSplitAsync(isMove, serialNo);
			} catch (Exception e) {
				logger.error("isMove={}", isMove, e);
			}
			return;
		}

		// 此时进入拒绝模式：释放拦截队列并交由 executeUserTask 串行排空（不在 raft.lock 内执行用户 RPC）。
		releasePrepareGate();

		// 卸载关闭新桶代理到用户任务池并在 Dbh2.lock() 下按代次核对，避免在 raft.lock() 内同步拆连接或与新一轮 startSplit 竞态
		final long finishedSerial = serialNo;
		getRaft().executeUserTask(() -> {
			lock();
			try {
				if (splitSerialNo == finishedSerial) {
					splitSerialNo = 0;
					closeStaleSplittingAgentLocked(null);
				}
			} finally {
				unlock();
			}
		});

		//noinspection DataFlowIssue
		var meta = stateMachine.getBucket().getBucketMeta();
		if (isMove) {
			var endMove = (LogEndMove)raftLog.getLog();
			//noinspection DataFlowIssue
			manager.getMasterAgent().endMoveWithRetryAsync(Objects.requireNonNull(endMove.getTo()),
					() -> appendClearPendingSettle(Objects.requireNonNull(endMove.getTo())), () -> closed);
		} else {
			// 可以安全的发布新旧桶的信息到Master了。
			var endSplit = (LogEndSplit)raftLog.getLog();
			//noinspection DataFlowIssue
			manager.getMasterAgent().endSplitWithRetryAsync(Objects.requireNonNull(endSplit.getFrom()), Objects.requireNonNull(endSplit.getTo()),
					() -> appendClearPendingSettle(Objects.requireNonNull(endSplit.getTo())), () -> closed);
		}
		logger.info("splitting end done. isMove={} {}", isMove, formatMeta(meta));
	}

	// 驱动分桶事务同步持久队列投递：CAS 单飞 FIFO，ACK 后推进水位，失败 1s 后重投；
	// 换主后延迟超过旧 leader RPC 超时围栏再发 replace，避免旧 leader 迟到包覆盖新值。
	public void driveSplitSync() {
		if (!splitSyncInFlight.compareAndSet(false, true))
			return;
		try {
			var agent = dbh2Splitting;
			if (closed || !raft.isLeader() || null == agent) {
				splitSyncInFlight.set(false);
				return;
			}
			long sourceTerm = raft.getLogSequence().getTerm();
			if (!isReadLeaseFresh(sourceTerm)) {
				splitSyncInFlight.set(false);
				TaskSpec.ofAction(this::driveSplitSync).schedule(1000);
				return;
			}
			long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - splitLeaderReadyNanos);
			var delay = splitSyncFenceDelayMs(agent) - elapsedMs;
			if (delay > 0) {
				splitSyncInFlight.set(false);
				TaskSpec.ofAction(this::driveSplitSync).schedule(delay);
				return;
			}
			var batch = stateMachine.pollSplitSync(dbh2Config.getSplitPutCount());
			if (null == batch) {
				splitSyncInFlight.set(false);
				return;
			}
			var r = new SplitPut(batch.data);
			r.Argument.setSourceTerm(sourceTerm);
			final long expectedSerial = splitSerialNo;
			agent.getRaftAgent().send(r, (p) -> {
				if (r.getResultCode() == errorCode(eSplitFenced)) {
					logger.warn("driveSplitSync fenced by target bucket, stop stale split sync.");
					splitSyncInFlight.set(false);
					getRaft().executeUserTask(() -> {
						if (expectedSerial != 0 && expectedSerial == splitSerialNo)
							releasePrepareGate();
					});
					return 0;
				}
				// 重发命中去重存根返回 RaftApplied，视为已落盘
				if (r.getResultCode() != 0 && r.getResultCode() != Procedure.RaftApplied) {
					splitSyncInFlight.set(false);
					TaskSpec.ofAction(this::driveSplitSync).schedule(1000);
					return 0;
				}
				try {
					stateMachine.advanceSplitSyncWatermark(batch);
				} catch (Exception ex) {
					logger.error("advanceSplitSyncWatermark", ex);
					splitSyncInFlight.set(false);
					TaskSpec.ofAction(this::driveSplitSync).schedule(1000);
					return 0;
				}
				splitSyncInFlight.set(false);
				driveSplitSync();
				return 0;
			});
		} catch (Exception ex) {
			logger.error("driveSplitSync", ex);
			splitSyncInFlight.set(false);
			TaskSpec.ofAction(this::driveSplitSync).schedule(1000);
		}
	}

	private static long splitSyncFenceDelayMs(Dbh2Agent agent) {
		// 覆盖旧 leader 在途 RPC 的 AgentTimeout 与重发扫描抖动裕量
		return agent.getRaftAgent().getRaftConfig().getAgentTimeout() + 2000L;
	}

	@Override
	protected long ProcessSplitPutRequest(SplitPut r) {
		var bucket = stateMachine.getBucket();
		if (bucket != null && !bucket.isSplitSourceAllowed(r.Argument.getSourceTerm()))
			return errorCode(eSplitFenced);
		var log = new LogSplitPut(r);
		raft.appendLog(log,
				(raftLog, result) -> r.SendResultCode(result ? log.getApplyResultCode() : Procedure.CancelException));
		return 0;
	}

}
