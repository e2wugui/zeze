package Zeze.Dbh2;

import java.util.Objects;

import java.util.concurrent.TimeUnit;
import java.util.function.ToLongFunction;
import Zeze.Builtin.Dbh2.BBatchTid;
import Zeze.Builtin.Dbh2.BBucketMeta;
import Zeze.Builtin.Dbh2.BPrepareBatch;
import Zeze.Builtin.Dbh2.BRefused;
import Zeze.Builtin.Dbh2.CommitBatch;
import Zeze.Builtin.Dbh2.Get;
import Zeze.Builtin.Dbh2.KeepAlive;
import Zeze.Builtin.Dbh2.PrepareBatch;
import Zeze.Builtin.Dbh2.SetBucketMeta;
import Zeze.Builtin.Dbh2.UndoBatch;
import Zeze.Builtin.Dbh2.Walk;
import Zeze.Builtin.Dbh2.WalkKey;
import Zeze.Config;
import Zeze.IModule;
import Zeze.Net.Binary;
import Zeze.Net.Protocol;
import Zeze.Raft.Agent;
import Zeze.Raft.ProxyAgent;
import Zeze.Raft.RaftConfig;
import Zeze.Raft.RaftRpc;
import Zeze.Serialize.ByteBuffer;
import Zeze.Transaction.EmptyBean;
import Zeze.Transaction.Procedure;
import Zeze.Util.Func3;
import Zeze.Util.KV;
import Zeze.Util.TaskCompletionSource;
import Zeze.Util.TaskCompletionSourceX;
import org.jspecify.annotations.Nullable;

/**
 * Dbh2 客户端到单个桶 Raft 集群的代理连接，封装对桶的读写与事务 RPC。
 */
public class Dbh2Agent extends AbstractDbh2Agent {
	// sendForWait 兜底等待余量，避免极端竞态下 future 永不完成导致无界悬挂
	static final long SendForWaitGraceMs = 5_000;
	// 读路径瞬时拒绝码（eBucketNotReady/RaftRetry）的限时重试上限
	static final long NotReadyRetryMaxMs = 10_000;
	private static final org.apache.logging.log4j.Logger logger =
			org.apache.logging.log4j.LogManager.getLogger(Dbh2Agent.class);
	private final Agent raftClient;
	private final TaskCompletionSource<Boolean> loginFuture = new TaskCompletionSource<>();
	private volatile long lastErrorTime;
	private final Dbh2Config config;
	private final String raftConfigString;

	private volatile long activeTime = System.currentTimeMillis();

	public RaftConfig getRaftConfig() {
		return raftClient.getRaftConfig();
	}

	public String getRaftConfigString() {
		return raftConfigString;
	}

	public void setBucketMeta(BBucketMeta.Data meta) {
		var r = new SetBucketMeta();
		r.Argument = meta;
		r.setTimeout(config.getRpcTimeout());
		raftClient.sendForWait(r).await(config.getRpcTimeout() + SendForWaitGraceMs, TimeUnit.MILLISECONDS);
		if (r.getResultCode() != 0 && r.getResultCode() != Procedure.RaftApplied)
			throw new RuntimeException("fail! code=" + r.getResultCode());
	}

	public void setBucketMetaAsync(BBucketMeta.Data meta, ToLongFunction<Protocol<?>> handle) {
		var r = new SetBucketMeta();
		r.Argument = meta;
		raftClient.send(r, handle);
	}

	private final ThreadLocal<@Nullable String> lastRedirectRaftConfig = new ThreadLocal<>();

	public @Nullable String consumeLastRedirectRaftConfig() {
		var redirect = lastRedirectRaftConfig.get();
		if (redirect != null)
			lastRedirectRaftConfig.remove();
		return redirect;
	}

	public KV<Boolean, @Nullable ByteBuffer> get(String databaseName, String tableName, Binary key) {
		lastRedirectRaftConfig.remove();
		// 桶未就绪或切主中属于瞬时态，在单调时钟 NotReadyRetryMaxMs 内退避重试
		var deadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(NotReadyRetryMaxMs);
		while (true) {
			var r = new Get();
			r.Argument.setDatabase(databaseName);
			r.Argument.setTable(tableName);
			r.Argument.setKey(key);
			r.setTimeout(config.getRpcTimeout());
			raftClient.sendForWait(r).await(config.getRpcTimeout() + SendForWaitGraceMs, TimeUnit.MILLISECONDS);

			if (r.getResultCode() == errorCode(eBucketMismatch)) {
				var redirect = r.Result.getRedirectRaftConfig();
				if (!redirect.isEmpty())
					lastRedirectRaftConfig.set(redirect);
				return KV.create(false, null);
			}

			if ((r.getResultCode() == errorCode(eBucketNotReady) || r.getResultCode() == Procedure.RaftRetry)
					&& System.nanoTime() < deadlineNanos) {
				logger.info("get retry {}.{}, code={}", databaseName, tableName, IModule.getErrorCode(r.getResultCode()));
				try {
					Thread.sleep(200);
				} catch (InterruptedException ex) {
					Thread.currentThread().interrupt();
				}
				if (Thread.currentThread().isInterrupted())
					throw new RuntimeException("get interrupted during retry: "
							+ databaseName + '.' + tableName + ", code=" + IModule.getErrorCode(r.getResultCode()));
				continue;
			}

			if (r.getResultCode() != 0 && r.getResultCode() != Procedure.RaftApplied)
				throw new RuntimeException("fail! code=" + r.getResultCode());

			var bb = r.Result.isNull() ? null : ByteBuffer.Wrap(r.Result.getValue());
			return KV.create(true, bb);
		}
	}

	public TaskCompletionSourceX<RaftRpc<BPrepareBatch.Data, BRefused.Data>> prepareBatch(BPrepareBatch.Data batch) {
		var r = new PrepareBatch();
		r.Argument = batch;
		r.setTimeout(config.getRpcTimeout());
		return raftClient.sendForWait(r);
	}

	public TaskCompletionSource<RaftRpc<BBatchTid.Data, EmptyBean.Data>> commitBatch(long tid) {
		var r = new CommitBatch();
		r.Argument.setTid(tid);
		r.setTimeout(config.getRpcTimeout());
		return raftClient.sendForWait(r);
	}

	public TaskCompletionSource<RaftRpc<BBatchTid.Data, EmptyBean.Data>> undoBatch(long tid) {
		var r = new UndoBatch();
		r.Argument.setTid(tid);
		r.setTimeout(config.getRpcTimeout());
		return raftClient.sendForWait(r);
	}

	private void verifyFastFail() {
		if (System.currentTimeMillis() - lastErrorTime < config.getServerFastErrorPeriod())
			throw new RuntimeException("FastErrorPeriod");
	}

	private void setFastFail() {
		var now = System.currentTimeMillis();
		if (now - lastErrorTime > config.getServerFastErrorPeriod())
			lastErrorTime = now;
	}

	public void keepAlive() {
		if (loginFuture.isDone() && !loginFuture.isCompletedExceptionally() && !loginFuture.isCancelled())
			return; // 未登录

		var rpc = new KeepAlive();
		raftClient.send(rpc, p -> {
			if (!rpc.isTimeout() && (rpc.getResultCode() == 0 || rpc.getResultCode() == Procedure.RaftApplied))
				activeTime = System.currentTimeMillis();
			return 0;
		});
	}

	public Dbh2Agent(String raftConfigString) throws Exception {
		this(raftConfigString, (ProxyAgent)null, null);
	}

	public Dbh2Agent(String raftConfigString, @Nullable ProxyAgent proxyAgent) throws Exception {
		this(raftConfigString, proxyAgent, null);
	}

	public Dbh2Agent(String raftConfigString, @Nullable ProxyAgent proxyAgent, @Nullable Dbh2Config dbh2Config) throws Exception {
		this.config = dbh2Config != null ? dbh2Config : new Dbh2Config();
		this.raftConfigString = raftConfigString;
		var raftConf = RaftConfig.loadFromString(raftConfigString);
		raftClient = new Agent("dbh2.raft", raftConf, null, proxyAgent);
		initRaftClient();
	}

	public Dbh2Agent(String raftConfigString, Func3<Agent, String, Config, Agent.NetClient> netClientFactory) throws Exception {
		this(raftConfigString, netClientFactory, null, null);
	}

	public Dbh2Agent(String raftConfigString,
					 Func3<Agent, String, Config, Agent.NetClient> netClientFactory,
					 @Nullable ProxyAgent proxyAgent) throws Exception {
		this(raftConfigString, netClientFactory, proxyAgent, null);
	}

	public Dbh2Agent(String raftConfigString,
					 Func3<Agent, String, Config, Agent.NetClient> netClientFactory,
					 @Nullable ProxyAgent proxyAgent,
					 @Nullable Dbh2Config dbh2Config) throws Exception {
		this.config = dbh2Config != null ? dbh2Config : new Dbh2Config();
		this.raftConfigString = raftConfigString;
		var raftConf = RaftConfig.loadFromString(raftConfigString);
		raftClient = new Agent("dbh2.raft", raftConf, null, netClientFactory, proxyAgent);
		initRaftClient();
	}

	private void initRaftClient() throws Exception {
		var client = Objects.requireNonNull(raftClient.getClient());
		var socketOptions = client.getConfig().getSocketOptions();
		socketOptions.setInputBufferMaxProtocolSize(100 * 1024 * 1024);
		socketOptions.setOutputBufferMaxSize(100 * 1024 * 1024);
		raftClient.setOnSetLeader(this::raftOnSetLeader);
		RegisterProtocols(client);
		client.start();
	}

	private void raftOnSetLeader(Agent agent) {
	}

	public final void close() throws Exception {
		raftClient.stop();
	}

	public Agent getRaftAgent() {
		return raftClient;
	}

	public Walk walk(Binary exclusiveStartKey, int proposeLimit, boolean desc, byte @Nullable [] prefix) {
		return walk(exclusiveStartKey, proposeLimit, desc, prefix, null, null);
	}

	// 预期边界非 null 时校验服务端桶元数据，不匹配则触发 bucketRefuse 供调用方刷新重定位；对瞬时未就绪/切主码限时退避重试
	public Walk walk(Binary exclusiveStartKey, int proposeLimit, boolean desc, byte @Nullable [] prefix,
					  @Nullable Binary expectedKeyFirst, @Nullable Binary expectedKeyLast) {
		var deadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(NotReadyRetryMaxMs);
		while (true) {
			var r = new Walk();
			r.Argument.setExclusiveStartKey(exclusiveStartKey);
			r.Argument.setProposeLimit(proposeLimit);
			r.Argument.setDesc(desc);
			if (prefix != null)
				r.Argument.setPrefix(new Binary(prefix));
			if (expectedKeyFirst != null && expectedKeyLast != null) {
				r.Argument.setVerifyBucketMeta(true);
				r.Argument.setExpectedKeyFirst(expectedKeyFirst);
				r.Argument.setExpectedKeyLast(expectedKeyLast);
			}
			r.setTimeout(config.getRpcTimeout());
			raftClient.sendForWait(r).await(config.getRpcTimeout() + SendForWaitGraceMs, TimeUnit.MILLISECONDS);
			if ((r.getResultCode() == errorCode(eBucketNotReady) || r.getResultCode() == Procedure.RaftRetry)
					&& System.nanoTime() < deadlineNanos) {
				logger.info("walk retry, code={}", IModule.getErrorCode(r.getResultCode()));
				try {
					Thread.sleep(200);
				} catch (InterruptedException ex) {
					Thread.currentThread().interrupt();
					return r;
				}
				continue;
			}
			// 错误在外面处理。
			return r;
		}
	}

	public WalkKey walkKey(Binary exclusiveStartKey, int proposeLimit, boolean desc, byte @Nullable [] prefix) {
		return walkKey(exclusiveStartKey, proposeLimit, desc, prefix, null, null);
	}

	public WalkKey walkKey(Binary exclusiveStartKey, int proposeLimit, boolean desc, byte @Nullable [] prefix,
						   @Nullable Binary expectedKeyFirst, @Nullable Binary expectedKeyLast) {
		var deadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(NotReadyRetryMaxMs);
		while (true) {
			var r = new WalkKey();
			r.Argument.setExclusiveStartKey(exclusiveStartKey);
			r.Argument.setProposeLimit(proposeLimit);
			r.Argument.setDesc(desc);
			if (prefix != null)
				r.Argument.setPrefix(new Binary(prefix));
			if (expectedKeyFirst != null && expectedKeyLast != null) {
				r.Argument.setVerifyBucketMeta(true);
				r.Argument.setExpectedKeyFirst(expectedKeyFirst);
				r.Argument.setExpectedKeyLast(expectedKeyLast);
			}
			r.setTimeout(config.getRpcTimeout());
			raftClient.sendForWait(r).await(config.getRpcTimeout() + SendForWaitGraceMs, TimeUnit.MILLISECONDS);
			if ((r.getResultCode() == errorCode(eBucketNotReady) || r.getResultCode() == Procedure.RaftRetry)
					&& System.nanoTime() < deadlineNanos) {
				logger.info("walkKey retry, code={}", IModule.getErrorCode(r.getResultCode()));
				try {
					Thread.sleep(200);
				} catch (InterruptedException ex) {
					Thread.currentThread().interrupt();
					return r;
				}
				continue;
			}
			// 错误在外面处理。
			return r;
		}
	}
}
