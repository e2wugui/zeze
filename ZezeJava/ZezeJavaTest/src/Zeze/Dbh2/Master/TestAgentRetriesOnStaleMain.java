package Zeze.Dbh2.Master;

import harness.Extra;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.parallel.ResourceLock;
import java.util.ArrayDeque;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import Zeze.Builtin.Dbh2.BBucketMeta;
import Zeze.Builtin.Dbh2.Master.EndMove;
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
public class TestAgentRetriesOnStaleMain {

	// 修复码eSplittingStaleMain=8（不静态引用：未修基线无此常量，桩按值回码即可——agent侧
	// 只区分终局4/非终局其余，值本身由master侧用例钉死）。
	private static final int eStaleMainForScript = 8;

	private static final class StubMasterService extends Zeze.Net.Service {
		final AtomicInteger requests = new AtomicInteger();
		final CountDownLatch unexpected = new CountDownLatch(1);
		final int expected;
		private final ArrayDeque<Integer> script;

		StubMasterService(Acceptor acceptor, List<Integer> replyCodes, int expected) {
			super("stubMasterStaleMain", stubServerConfig(acceptor));
			setNoProcedure(true);
			script = new ArrayDeque<>(replyCodes);
			this.expected = expected;

			var fh = new Zeze.Net.Service.ProtocolFactoryHandle<>(EndMove.class, EndMove.TypeId_);
			fh.Factory = EndMove::new;
			fh.Handle = this::onEndMove;
			fh.Level = TransactionLevel.None;
			fh.Mode = DispatchMode.Normal;
			AddFactoryHandle(EndMove.TypeId_, fh);
		}

		private long onEndMove(EndMove r) {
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
			config.getServiceConfMap().put("stubMasterStaleMain", conf);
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
	public void testStaleMainRetriesUntilSuccessAndSettlesOnce() throws Exception {
		var replies = List.of(eStaleMainForScript, eStaleMainForScript);
		int expected = 3;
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
				agent.endMoveWithRetryAsync(meta(new Binary(new byte[]{2}), new Binary(new byte[]{5})),
						() -> {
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
