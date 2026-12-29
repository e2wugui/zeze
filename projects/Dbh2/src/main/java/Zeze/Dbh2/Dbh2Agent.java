package Zeze.Dbh2;

import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import Zeze.Builtin.Dbh2.ActivateBucket;
import Zeze.Builtin.Dbh2.BBatchTid;
import Zeze.Builtin.Dbh2.BBucketMeta;
import Zeze.Builtin.Dbh2.BImportBatch;
import Zeze.Builtin.Dbh2.BPrepareBatch;
import Zeze.Builtin.Dbh2.CommitBatch;
import Zeze.Builtin.Dbh2.Get;
import Zeze.Builtin.Dbh2.ImportBatch;
import Zeze.Builtin.Dbh2.InitBucket;
import Zeze.Builtin.Dbh2.PrepareBatch;
import Zeze.Builtin.Dbh2.UndoBatch;
import Zeze.Builtin.Dbh2.Walk;
import Zeze.Builtin.Dbh2.WalkKey;
import Zeze.Config;
import Zeze.IModule;
import Zeze.Net.Binary;
import Zeze.Raft.Agent;
import Zeze.Raft.ProxyAgent;
import Zeze.Raft.RaftConfig;
import Zeze.Raft.RaftRpc;
import Zeze.Serialize.ByteBuffer;
import Zeze.Transaction.EmptyBean;
import Zeze.Transaction.Procedure;
import Zeze.Util.Func3;
import Zeze.Util.TaskCompletionSource;
import Zeze.Util.TaskCompletionSourceX;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.jspecify.annotations.Nullable;

/**
 * 客户端/协调器到单个桶 Raft 集群的代理连接。
 * 所有读写请求统一携带 {@code (expectedBucketId, expectedEpoch)}。
 */
public class Dbh2Agent extends AbstractDbh2Agent {
	static final long SendForWaitGraceMs = 5_000;
	static final long NotReadyRetryMaxMs = 10_000;
	private static final Logger logger = LogManager.getLogger(Dbh2Agent.class);
	// 同进程的桶代理共享发号器。不同进程可能使用相同 ServerId 和各自的序号文件，必须隔离 Raft 去重身份。
	private static final String processClientId = "dbh2.raft." + UUID.randomUUID();

	/** 目标桶因源桶换主/重试或已激活而拒绝当前导入批次（eImportFenced）。 */
	public static final class ImportFencedException extends RuntimeException {
		public ImportFencedException(String message) {
			super(message);
		}
	}

	private final Agent raftClient;
	private final Dbh2Config config;
	private final String raftConfigString;

	public enum GetStatus {
		OK,
		EPOCH_MISMATCH,
		MIGRATING
	}

	public record GetResult(GetStatus status, @Nullable ByteBuffer value) {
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
		try {
			initRaftClient();
		} catch (Throwable ex) {
			try {
				raftClient.stop();
			} catch (Throwable cleanup) {
				ex.addSuppressed(cleanup);
			}
			if (ex instanceof Exception e)
				throw e;
			if (ex instanceof Error err)
				throw err;
			throw new RuntimeException(ex);
		}
	}

	public Dbh2Agent(String raftConfigString,
					 Func3<Agent, String, Config, Agent.NetClient> netClientFactory,
					 @Nullable ProxyAgent proxyAgent,
					 @Nullable Dbh2Config dbh2Config) throws Exception {
		this.config = dbh2Config != null ? dbh2Config : new Dbh2Config();
		this.raftConfigString = raftConfigString;
		var raftConf = RaftConfig.loadFromString(raftConfigString);
		raftClient = new Agent("dbh2.raft", raftConf, null, netClientFactory, proxyAgent);
		try {
			initRaftClient();
		} catch (Throwable ex) {
			try {
				raftClient.stop();
			} catch (Throwable cleanup) {
				ex.addSuppressed(cleanup);
			}
			if (ex instanceof Exception e)
				throw e;
			if (ex instanceof Error err)
				throw err;
			throw new RuntimeException(ex);
		}
	}

	private void initRaftClient() throws Exception {
		raftClient.setUniqueClientId(processClientId);
		var client = Objects.requireNonNull(raftClient.getClient());
		var socketOptions = client.getConfig().getSocketOptions();
		socketOptions.setInputBufferMaxProtocolSize(100 * 1024 * 1024);
		socketOptions.setOutputBufferMaxSize(100 * 1024 * 1024);
		RegisterProtocols(client);
		client.start();
	}

	public RaftConfig getRaftConfig() {
		return raftClient.getRaftConfig();
	}

	public String getRaftConfigString() {
		return raftConfigString;
	}

	public Agent getRaftAgent() {
		return raftClient;
	}

	public final void close() throws Exception {
		raftClient.stop();
	}

	// --- 桶初始化与迁移导入 ---

	public void initBucket(BBucketMeta.Data meta, long migrationId) {
		var r = new InitBucket();
		r.Argument.setMeta(meta);
		r.Argument.setMigrationId(migrationId);
		r.setTimeout(config.getRpcTimeout());
		raftClient.sendForWait(r).await(config.getRpcTimeout() + SendForWaitGraceMs, TimeUnit.MILLISECONDS);
		if (r.getResultCode() != 0 && r.getResultCode() != Procedure.RaftApplied)
			throw new RuntimeException("initBucket fail code=" + IModule.getErrorCode(r.getResultCode()));
	}

	public void importBatch(BImportBatch.Data arg) {
		var r = new ImportBatch();
		r.Argument = arg;
		r.setTimeout(config.getRpcTimeout());
		raftClient.sendForWait(r).await(config.getRpcTimeout() + SendForWaitGraceMs, TimeUnit.MILLISECONDS);
		long rc = r.getResultCode();
		if (rc == errorCode(eImportFenced))
			throw new ImportFencedException("importBatch fenced migrationId=" + arg.getMigrationId() + " term=" + arg.getSourceTerm());
		if (rc != 0 && rc != Procedure.RaftApplied)
			throw new RuntimeException("importBatch fail code=" + IModule.getErrorCode(rc));
	}

	public void activateBucket(long migrationId, long sourceTerm, BBucketMeta.Data meta) {
		var r = new ActivateBucket();
		r.Argument.setMigrationId(migrationId);
		r.Argument.setSourceTerm(sourceTerm);
		r.Argument.setMeta(meta);
		r.setTimeout(config.getRpcTimeout());
		raftClient.sendForWait(r).await(config.getRpcTimeout() + SendForWaitGraceMs, TimeUnit.MILLISECONDS);
		long rc = r.getResultCode();
		if (rc == errorCode(eImportFenced))
			throw new ImportFencedException("activateBucket fenced migrationId=" + migrationId + " term=" + sourceTerm);
		if (rc != 0 && rc != Procedure.RaftApplied)
			throw new RuntimeException("activateBucket fail code=" + IModule.getErrorCode(rc));
	}

	// --- 读操作（单调钟重试瞬态未就绪/切主） ---

	public GetResult get(String databaseName, String tableName, Binary key,
						 long expectedBucketId, long expectedEpoch) {
		var deadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(NotReadyRetryMaxMs);
		while (true) {
			var r = new Get();
			r.Argument.setDatabase(databaseName);
			r.Argument.setTable(tableName);
			r.Argument.setKey(key);
			r.Argument.setExpectedBucketId(expectedBucketId);
			r.Argument.setExpectedEpoch(expectedEpoch);
			r.setTimeout(config.getRpcTimeout());
			raftClient.sendForWait(r).await(config.getRpcTimeout() + SendForWaitGraceMs, TimeUnit.MILLISECONDS);

			long rc = r.getResultCode();
			if (rc == errorCode(eEpochMismatch) || rc == errorCode(eKeyOutOfRange))
				return new GetResult(GetStatus.EPOCH_MISMATCH, null);
			if (rc == errorCode(eBucketMigrating))
				return new GetResult(GetStatus.MIGRATING, null);

			if ((rc == errorCode(eBucketNotReady) || rc == Procedure.RaftRetry)
					&& (deadlineNanos - System.nanoTime()) > 0) {
				logger.info("get retry {}.{}, code={}", databaseName, tableName, IModule.getErrorCode(rc));
				sleepRetry(200);
				continue;
			}
			if (rc != 0 && rc != Procedure.RaftApplied)
				throw new RuntimeException("get fail code=" + IModule.getErrorCode(rc));
			var bb = r.Result.isNull() ? null : ByteBuffer.Wrap(r.Result.getValue());
			return new GetResult(GetStatus.OK, bb);
		}
	}

	public Walk walk(Binary exclusiveStartKey, int proposeLimit, boolean desc, byte @Nullable [] prefix,
					 long expectedBucketId, long expectedEpoch) {
		return walk(exclusiveStartKey, exclusiveStartKey.size() > 0, proposeLimit, desc, prefix, expectedBucketId, expectedEpoch);
	}

	public Walk walk(Binary exclusiveStartKey, boolean hasExclusiveStartKey, int proposeLimit, boolean desc,
					 byte @Nullable [] prefix, long expectedBucketId, long expectedEpoch) {
		var deadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(NotReadyRetryMaxMs);
		while (true) {
			var r = new Walk();
			r.Argument.setExclusiveStartKey(exclusiveStartKey);
			r.Argument.setHasExclusiveStartKey(hasExclusiveStartKey);
			r.Argument.setProposeLimit(proposeLimit);
			r.Argument.setDesc(desc);
			if (prefix != null)
				r.Argument.setPrefix(new Binary(prefix));
			r.Argument.setExpectedBucketId(expectedBucketId);
			r.Argument.setExpectedEpoch(expectedEpoch);
			r.setTimeout(config.getRpcTimeout());
			raftClient.sendForWait(r).await(config.getRpcTimeout() + SendForWaitGraceMs, TimeUnit.MILLISECONDS);
			long rc = r.getResultCode();
			if ((rc == errorCode(eBucketNotReady) || rc == Procedure.RaftRetry)
					&& (deadlineNanos - System.nanoTime()) > 0) {
				logger.info("walk retry code={}", IModule.getErrorCode(rc));
				sleepRetry(200);
				continue;
			}
			return r;
		}
	}

	public WalkKey walkKey(Binary exclusiveStartKey, int proposeLimit, boolean desc, byte @Nullable [] prefix,
						   long expectedBucketId, long expectedEpoch) {
		return walkKey(exclusiveStartKey, exclusiveStartKey.size() > 0, proposeLimit, desc, prefix, expectedBucketId, expectedEpoch);
	}

	public WalkKey walkKey(Binary exclusiveStartKey, boolean hasExclusiveStartKey, int proposeLimit, boolean desc,
						   byte @Nullable [] prefix, long expectedBucketId, long expectedEpoch) {
		var deadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(NotReadyRetryMaxMs);
		while (true) {
			var r = new WalkKey();
			r.Argument.setExclusiveStartKey(exclusiveStartKey);
			r.Argument.setHasExclusiveStartKey(hasExclusiveStartKey);
			r.Argument.setProposeLimit(proposeLimit);
			r.Argument.setDesc(desc);
			if (prefix != null)
				r.Argument.setPrefix(new Binary(prefix));
			r.Argument.setExpectedBucketId(expectedBucketId);
			r.Argument.setExpectedEpoch(expectedEpoch);
			r.setTimeout(config.getRpcTimeout());
			raftClient.sendForWait(r).await(config.getRpcTimeout() + SendForWaitGraceMs, TimeUnit.MILLISECONDS);
			long rc = r.getResultCode();
			if ((rc == errorCode(eBucketNotReady) || rc == Procedure.RaftRetry)
					&& (deadlineNanos - System.nanoTime()) > 0) {
				logger.info("walkKey retry code={}", IModule.getErrorCode(rc));
				sleepRetry(200);
				continue;
			}
			return r;
		}
	}

	// --- 2PC 操作 ---

	public TaskCompletionSourceX<RaftRpc<BPrepareBatch.Data, EmptyBean.Data>> prepareBatch(BPrepareBatch.Data batch) {
		return prepareBatch(batch, config.getRpcTimeout());
	}

	TaskCompletionSourceX<RaftRpc<BPrepareBatch.Data, EmptyBean.Data>> prepareBatch(BPrepareBatch.Data batch,
																				 int timeoutMs) {
		var r = new PrepareBatch();
		r.Argument = batch;
		r.setTimeout(timeoutMs);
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

	private static void sleepRetry(long ms) {
		try {
			Thread.sleep(ms);
		} catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
			throw new RuntimeException("interrupted during retry", ex);
		}
	}
}
