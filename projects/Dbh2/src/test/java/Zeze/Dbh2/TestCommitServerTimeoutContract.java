package Zeze.Dbh2;

import static java.util.Objects.requireNonNull;

import harness.Extra;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import Zeze.Builtin.Dbh2.BBatchTid;
import Zeze.Builtin.Dbh2.BPrepareBatch;
import Zeze.Builtin.Dbh2.Commit.BPrepareBatches;
import Zeze.Builtin.Dbh2.CommitBatch;
import Zeze.Builtin.Dbh2.PrepareBatch;
import Zeze.Builtin.Dbh2.UndoBatch;
import Zeze.Config;
import Zeze.Net.AcceptorConf;
import Zeze.Net.ServiceConf;
import Zeze.Raft.RaftRpc;
import Zeze.Transaction.EmptyBean;
import Zeze.Util.TaskCompletionSource;
import Zeze.Util.TaskCompletionSourceX;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * CommitServer 提交超时与投递契约：
 * ① 应答绑定投递：ProcessCommitRequest 在 decide（eCommitting 持久化）后同步等待 commitBatch 投递完成才应答；
 * ② 客户端超时派生：Commit rpc 超时 = prepareMaxTime + 2*rpcTimeout + SendForWaitGraceMs + 5000。
 */
@Extra
public class TestCommitServerTimeoutContract {
	private static final String COMMIT_ROCKS_HOME_PROPERTY = "Dbh2CommitRocksHome";

	private static final String RAFT_STUB = """
			<?xml version="1.0" encoding="utf-8"?>
			<raft Name="">
				<node Host="127.0.0.1" Port="19395"/>
				<node Host="127.0.0.1" Port="19396"/>
				<node Host="127.0.0.1" Port="19397"/>
			</raft>
			""";

	private static final class StubBucketAgent extends Dbh2Agent {
		private final CountDownLatch deliveryWaiting = new CountDownLatch(1);
		private volatile @Nullable TaskCompletionSource<RaftRpc<BBatchTid.Data, EmptyBean.Data>> commitFuture;

		StubBucketAgent() throws Exception {
			super(RAFT_STUB);
		}

		@Override
		public TaskCompletionSourceX<RaftRpc<BPrepareBatch.Data, EmptyBean.Data>> prepareBatch(BPrepareBatch.Data batch) {
			var tcs = new TaskCompletionSourceX<RaftRpc<BPrepareBatch.Data, EmptyBean.Data>>();
			tcs.setResult(new PrepareBatch(batch));
			return tcs;
		}

		@Override
		public TaskCompletionSource<RaftRpc<BBatchTid.Data, EmptyBean.Data>> commitBatch(long tid) {
			var tcs = new TaskCompletionSourceX<RaftRpc<BBatchTid.Data, EmptyBean.Data>>() {
				@Override
				public RaftRpc<BBatchTid.Data, EmptyBean.Data> get(long timeout, TimeUnit unit) {
					deliveryWaiting.countDown();
					return super.get(timeout, unit);
				}
			};
			commitFuture = tcs;
			return tcs;
		}

		@Override
		public TaskCompletionSource<RaftRpc<BBatchTid.Data, EmptyBean.Data>> undoBatch(long tid) {
			var tcs = new TaskCompletionSourceX<RaftRpc<BBatchTid.Data, EmptyBean.Data>>();
			tcs.setResult(new UndoBatch());
			return tcs;
		}
	}

	private static Config commitServiceConfig() {
		var config = new Config();
		config.setServerId(844);
		var serviceConf = new ServiceConf();
		serviceConf.addAcceptor(new AcceptorConf(19399, "127.0.0.1"));
		config.getServiceConfMap().put("Zeze.Dbh2.Commit", serviceConf);
		return config;
	}

	private static BPrepareBatches.Data singleBucketBatches() {
		var batches = new BPrepareBatches.Data();
		var batch = new BPrepareBatch.Data("", "database", "table1", 1L, 1L, null);
		batch.getBatch().getPuts().put(Zeze.Net.Binary.Empty, Zeze.Net.Binary.Empty);
		batches.getDatas().put(RAFT_STUB, batch);
		return batches;
	}

	/** 应答绑定投递：decide 后同步等待 commitBatch 投递完成才应答，投递完成后清理持久化记录。 */
	@Test
	public void testReplySentOnceCommitDeliveryCompletes(@TempDir Path tempDir) throws Exception {
		Zeze.Util.Task.tryInitThreadPool();
		var stub = new StubBucketAgent();
		var host = new Dbh2AgentStubSupport.SequencedCoordinatorHost() {
			@Override
			public Dbh2Agent openBucket(String raftConfig) {
				return stub;
			}
		};
		var priorHome = System.getProperty(COMMIT_ROCKS_HOME_PROPERTY);
		System.setProperty(COMMIT_ROCKS_HOME_PROPERTY, tempDir.resolve("rocksReply").toString());
		Commit commit;
		try {
			commit = new Commit(host, commitServiceConfig());
		} finally {
			if (null != priorHome)
				System.setProperty(COMMIT_ROCKS_HOME_PROPERTY, priorHome);
			else
				System.clearProperty(COMMIT_ROCKS_HOME_PROPERTY);
		}
		try {
			var rocks = commit.getRocks();

			var handlerDone = new CountDownLatch(1);
			var handlerError = new AtomicReference<@Nullable Throwable>();
			var replies = new AtomicInteger();
			var earlyReply = new AtomicBoolean();
			var r = new Zeze.Builtin.Dbh2.Commit.Commit() {
				@Override
				public void SendResult(Zeze.Net.@Nullable Binary result) {
					var delivery = stub.commitFuture;
					if (delivery == null || !delivery.isDone())
						earlyReply.set(true);
					replies.incrementAndGet();
				}
			};
			r.Argument = singleBucketBatches();
			Thread.ofPlatform().daemon().start(() -> {
				try {
					commit.ProcessCommitRequest(r);
				} catch (Throwable t) {
					handlerError.set(t);
				}
				handlerDone.countDown();
			});

			Assertions.assertTrue(stub.deliveryWaiting.await(10, TimeUnit.SECONDS), "delivery not awaited");
			Assertions.assertEquals(Commit.eCommitting, requireNonNull(rocks.queryForTest(1L)).getState());
			Assertions.assertEquals(1L, handlerDone.getCount());
			Assertions.assertEquals(0, replies.get());
			var future = stub.commitFuture;
			Assertions.assertNotNull(future, "commitBatch 投递必须已发起");

			future.setResult(new CommitBatch());
			Assertions.assertTrue(handlerDone.await(10, TimeUnit.SECONDS), "投递完成后处理器必须返回");
			Assertions.assertNull(handlerError.get(), "处理器必须正常完成");
			Assertions.assertEquals(1, replies.get());
			Assertions.assertFalse(earlyReply.get(), "reply preceded delivery");
			Assertions.assertNull(rocks.queryForTest(1L), "投递成功后事务记录必须清理");
		} finally {
			var future = stub.commitFuture;
			if (null != future)
				future.setResult(new CommitBatch());
			commit.stop();
			host.close();
			stub.close();
		}
	}

	/** 客户端超时派生：Commit rpc 超时必须 = prepareMaxTime + 2*rpcTimeout + SendForWaitGraceMs + 5000。 */
	@Test
	public void testRemoteCommitTimeoutDerived(@TempDir Path tempDir) throws Exception {
		var xml = tempDir.resolve("remoteCommit.xml");
		Files.writeString(xml, """
				<?xml version="1.0" encoding="utf-8"?>
				<zeze>
					<CustomizeConf Name="Dbh2Config" CommitServerAddress="127.0.0.1:1"/>
				</zeze>
				""");
		var manager = new Dbh2AgentManager(Config.load(xml.toString()));
		var capturing = new CapturingCommitAgent();
		Field field = Dbh2AgentManager.class.getDeclaredField("commitAgent");
		field.setAccessible(true);
		field.set(manager, capturing);
		try {
			manager.commit(singleBucketBatches());
			var conf = manager.getDbh2Config();
			var expected = conf.getPrepareMaxTime() + 2L * conf.getRpcTimeout() + Dbh2Agent.SendForWaitGraceMs + 5_000L;
			Assertions.assertEquals(expected, capturing.capturedTimeout,
					"远程 Commit 超时必须覆盖服务端同步全流程");
			Assertions.assertEquals(expected, conf.getCommitRpcTimeout(), "派生 getter 必须等于公式值");
		} finally {
			manager.stop();
		}
	}

	private static final class CapturingCommitAgent extends CommitAgent {
		volatile long capturedTimeout = -1;

		@Override
		public void commit(String host, int port, BPrepareBatches.Data batches, int rpcTimeout) {
			capturedTimeout = rpcTimeout;
		}
	}
}
