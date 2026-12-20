package Zeze.Dbh2.Master;

import harness.Extra;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.parallel.ResourceLock;
import java.util.ArrayDeque;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import Zeze.Builtin.Dbh2.BBucketMeta;
import Zeze.Builtin.Dbh2.Master.EndSplit;
import Zeze.Config;
import Zeze.IModule;
import Zeze.Net.Acceptor;
import Zeze.Net.Binary;
import Zeze.Net.Connector;
import Zeze.Net.ServiceConf;
import Zeze.Transaction.DispatchMode;
import Zeze.Transaction.TransactionLevel;
import Zeze.Util.Task;
import harness.Fast;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

/** 真实RPC响应决定是否重试，只有终局才能结算。 */
@ResourceLock("MasterAgent.endRetryDelayMs")
@Fast
@Extra
public class TestEndSplitTerminalCodeStopsRetry {

	// 桩master服务：注册EndSplit协议，按脚本回码（脚本耗尽回0=成功），统计请求数。
	private static final class StubMasterService extends Zeze.Net.Service {
		final AtomicInteger requests = new AtomicInteger();
		final CountDownLatch unexpected = new CountDownLatch(1);
		final int expected;
		private final ArrayDeque<Integer> script;

		StubMasterService(Acceptor acceptor, List<Integer> replyCodes, int expected) {
			super("stubMasterTerminalCode", stubServerConfig(acceptor));
			setNoProcedure(true);
			script = new ArrayDeque<>(replyCodes);
			this.expected = expected;

			var fh = new Zeze.Net.Service.ProtocolFactoryHandle<>(EndSplit.class, EndSplit.TypeId_);
			fh.Factory = EndSplit::new;
			fh.Handle = this::onEndSplit;
			fh.Level = TransactionLevel.None;
			fh.Mode = DispatchMode.Normal;
			AddFactoryHandle(EndSplit.TypeId_, fh);
		}

		private long onEndSplit(EndSplit r) {
			if (requests.incrementAndGet() > expected)
				unexpected.countDown();
			var rc = script.poll();
			r.SendResultCode(rc != null ? IModule.errorCode(AbstractMasterAgent.ModuleId, rc) : 0);
			return 0;
		}

		private static Config stubServerConfig(Acceptor acceptor) {
			var conf = new ServiceConf();
			conf.addAcceptor(acceptor);
			var config = new Config();
			config.getServiceConfMap().put("stubMasterTerminalCode", conf);
			return config;
		}
	}

	private static Config stubClientConfig(int port) {
		var conf = new ServiceConf();
		conf.addConnector(new Connector("127.0.0.1", port, true));
		var config = new Config();
		config.getServiceConfMap().put(MasterAgent.eServiceName, conf);
		return config;
	}

	private static BBucketMeta.Data meta(Binary keyFirst, Binary keyLast) {
		var m = new BBucketMeta.Data();
		m.setDatabaseName("db1");
		m.setTableName("t1");
		m.setRaftConfig("");
		m.setKeyFirst(keyFirst);
		m.setKeyLast(keyLast);
		return m;
	}

	@Test
	public void testAlreadySettledStopsRetry() throws Exception {
		checkReplies(List.of(AbstractMasterAgent.eSplittingBucketNotFound), 1);
	}

	@Test
	public void testOtherErrorRetriesUntilSuccess() throws Exception {
		checkReplies(List.of(AbstractMasterAgent.eTableNotFound, AbstractMasterAgent.eTableNotFound), 3);
	}

	private static void checkReplies(List<Integer> replies, int expected) throws Exception {
		Task.tryInitThreadPool();
		var acceptor = new Acceptor(0, "127.0.0.1");
		var server = new StubMasterService(acceptor, replies, expected);
		var savedDelay = MasterAgent.endRetryDelayMs;
		try {
			MasterAgent.endRetryDelayMs = 250;
			server.start();
			var socket = (Zeze.Net.TcpSocket)acceptor.getSocket();
			int port = java.util.Objects.requireNonNull(socket.getLocalInet()).getPort();
			var agent = new MasterAgent(stubClientConfig(port));
			try {
				agent.startAndWaitConnectionReady();
				var done = new CountDownLatch(1);
				var settled = new AtomicInteger();
				agent.endSplitWithRetryAsync(meta(new Binary(new byte[]{2}), new Binary(new byte[]{5})),
						meta(new Binary(new byte[]{5}), Binary.Empty), () -> {
							settled.incrementAndGet();
							done.countDown();
						});
				Assertions.assertTrue(done.await(5, TimeUnit.SECONDS), "missing settlement");
				Assertions.assertEquals(expected, server.requests.get(), "settled too early");
				// 负向观察覆盖两个完整退避周期；额外请求到达立即失败。
				Assertions.assertFalse(server.unexpected.await(2 * MasterAgent.endRetryDelayMs, TimeUnit.MILLISECONDS),
						"retry after settlement");
				Assertions.assertEquals(1, settled.get());
			} finally {
				agent.stop();
			}
		} finally {
			MasterAgent.endRetryDelayMs = savedDelay;
			server.stop();
		}
	}
}
