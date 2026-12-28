package Zeze.Dbh2;

import static java.util.Objects.requireNonNull;
import static org.junit.jupiter.api.Assertions.*;

import harness.Fast;
import java.nio.file.Path;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import Zeze.Builtin.Dbh2.BBatchTid;
import Zeze.Builtin.Dbh2.BPrepareBatch;
import Zeze.Builtin.Dbh2.Commit.BPrepareBatches;
import Zeze.Builtin.Dbh2.CommitBatch;
import Zeze.Builtin.Dbh2.PrepareBatch;
import Zeze.Builtin.Dbh2.UndoBatch;
import Zeze.Config;
import Zeze.Net.Acceptor;
import Zeze.Net.Binary;
import Zeze.Net.ServiceConf;
import Zeze.Raft.RaftRpc;
import Zeze.Transaction.EmptyBean;
import Zeze.Util.Task;
import Zeze.Util.TaskCompletionSource;
import Zeze.Util.TaskCompletionSourceX;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/**
 * 多实例 CommitServer 负载均衡与故障切换 + CommitRocks.resolve(tid) 原子裁决互斥测试。
 */
@Fast
@Timeout(60)
public class TestMultiCommitServerAndResolve {
	private static final String COMMIT_ROCKS_HOME_PROPERTY = "Dbh2CommitRocksHome";

	private static final String RAFT_STUB = """
			<?xml version="1.0" encoding="utf-8"?>
			<raft Name="">
				<node Host="127.0.0.1" Port="19510"/>
				<node Host="127.0.0.1" Port="19511"/>
				<node Host="127.0.0.1" Port="19512"/>
			</raft>
			""";

	private static CommitRocks newRocks(Path home, CommitRocks.CoordinatorHost host, int serverId) throws Exception {
		var prior = System.getProperty(COMMIT_ROCKS_HOME_PROPERTY);
		System.setProperty(COMMIT_ROCKS_HOME_PROPERTY, home.toString());
		try {
			return new CommitRocks(host, serverId);
		} finally {
			if (prior != null)
				System.setProperty(COMMIT_ROCKS_HOME_PROPERTY, prior);
			else
				System.clearProperty(COMMIT_ROCKS_HOME_PROPERTY);
		}
	}

	private static CommitServer newCommitServer(Path home, int serverId) throws Exception {
		var cfg = new Config();
		cfg.setServiceManager("disable");
		var sc = new ServiceConf();
		sc.addAcceptor(new Acceptor(0, "127.0.0.1"));
		cfg.getServiceConfMap().put("Zeze.Dbh2.Commit", sc);
		var prior = System.getProperty(COMMIT_ROCKS_HOME_PROPERTY);
		System.setProperty(COMMIT_ROCKS_HOME_PROPERTY, home.toString());
		try {
			return new CommitServer(cfg, serverId);
		} finally {
			if (prior != null)
				System.setProperty(COMMIT_ROCKS_HOME_PROPERTY, prior);
			else
				System.clearProperty(COMMIT_ROCKS_HOME_PROPERTY);
		}
	}

	@Test
	void testResolveAtomicallyFencesConcurrentCommitDecideAndHealsCommitted(@TempDir Path tempDir) throws Exception {
		Task.tryInitThreadPool();
		var prepareEntered = new CountDownLatch(1);
		var releasePrepare = new CountDownLatch(1);
		var undoCount = new AtomicInteger();

		var stubAgent = new Dbh2Agent(RAFT_STUB) {
			@Override
			public TaskCompletionSourceX<RaftRpc<BPrepareBatch.Data, EmptyBean.Data>> prepareBatch(BPrepareBatch.Data batch) {
				var tcs = new TaskCompletionSourceX<RaftRpc<BPrepareBatch.Data, EmptyBean.Data>>();
				new Thread(() -> {
					prepareEntered.countDown();
					try {
						releasePrepare.await(10, TimeUnit.SECONDS);
					} catch (InterruptedException ignored) {
						Thread.currentThread().interrupt();
					}
					tcs.setResult(new PrepareBatch(batch));
				}, "resolve-race-prepare").start();
				return tcs;
			}

			@Override
			public TaskCompletionSource<RaftRpc<BBatchTid.Data, EmptyBean.Data>> commitBatch(long tid) {
				var tcs = new TaskCompletionSourceX<RaftRpc<BBatchTid.Data, EmptyBean.Data>>();
				tcs.setResult(new CommitBatch());
				return tcs;
			}

			@Override
			public TaskCompletionSource<RaftRpc<BBatchTid.Data, EmptyBean.Data>> undoBatch(long tid) {
				undoCount.incrementAndGet();
				var tcs = new TaskCompletionSourceX<RaftRpc<BBatchTid.Data, EmptyBean.Data>>();
				tcs.setResult(new UndoBatch());
				return tcs;
			}
		};

		try (var host = new Dbh2AgentStubSupport.SequencedCoordinatorHost() {
			@Override
			public Dbh2Agent openBucket(String raftConfig) {
				return stubAgent;
			}
		}) {
			var rocks = newRocks(tempDir.resolve("rocksResolve"), host, 920);
			try {
				var batches = new BPrepareBatches.Data();
				var pb = new BPrepareBatch.Data("", "db", "t1", 1L, 1L, null);
				pb.getBatch().getPuts().put(new Binary(new byte[]{1}), new Binary(new byte[]{2}));
				batches.getDatas().put(RAFT_STUB, pb);

				// 1. 未知 tid -> eResolveAbort
				assertEquals(Commit.eResolveAbort, rocks.resolve(999L));

				// 2. 并发竞态：tid=1 正在 ePreparing 中，桶侧提前发起 resolve(1) -> 原子翻转为 eAborted 并返回 eResolveAbort
				var decideError = new AtomicReference<Throwable>();
				var decideDone = new CountDownLatch(1);
				new Thread(() -> {
					try {
						rocks.commitDecide("127.0.0.1", 1, batches);
					} catch (Throwable ex) {
						decideError.set(ex);
					} finally {
						decideDone.countDown();
					}
				}, "commit-decide-race").start();

				assertTrue(prepareEntered.await(5, TimeUnit.SECONDS));
				assertEquals(Commit.eResolveAbort, rocks.resolve(1L),
						"resolve(tid) during ePreparing must atomically flip to eAborted and return eResolveAbort");
				assertEquals(Commit.eAborted, requireNonNull(rocks.queryForTest(1L)).getState());

				releasePrepare.countDown();
				assertTrue(decideDone.await(5, TimeUnit.SECONDS));
				assertNotNull(decideError.get(), "commitDecide MUST fail once Resolve flipped state to eAborted");
				assertTrue(undoCount.get() >= 1, "Aborted commitDecide must send undoBatch");

				// 3. 已进入 eCommitting 的 tid=2 -> resolve(2) 必须返回 eResolveCommit（供桶自愈提交）
				var decision = rocks.commitDecide("127.0.0.1", 1, batches);
				assertEquals(2L, decision.tid);
				assertEquals(Commit.eCommitting, requireNonNull(rocks.queryForTest(2L)).getState());
				assertEquals(Commit.eResolveCommit, rocks.resolve(2L),
						"resolve(tid) after eCommitting must return eResolveCommit");
				rocks.commitDeliver(decision);
				assertNull(rocks.queryForTest(2L));
			} finally {
				rocks.close();
				stubAgent.close();
			}
		}
	}

	@Test
	void testMultiInstanceCommitServerLoadBalancingAndFailover(@TempDir Path tempDir) throws Exception {
		Task.tryInitThreadPool();
		try (var server1 = newCommitServer(tempDir.resolve("cs1"), 921);
			 var server2 = newCommitServer(tempDir.resolve("cs2"), 922)) {
			var ep1 = server1.getAcceptorAddress();
			var ep2 = server2.getAcceptorAddress();
			var addrList = ep1.getKey() + ":" + ep1.getValue() + "," + ep2.getKey() + ":" + ep2.getValue();
			var cfgXml = Dbh2AgentStubSupport.writeRemoteCommitConfig(tempDir, addrList);

			var manager = new Dbh2AgentManager(Config.load(cfgXml.toString()));
			try {
				manager.start();
				// 等待双连接握手完成
				long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
				var commitAgentField = Dbh2AgentManager.class.getDeclaredField("commitAgent");
				commitAgentField.setAccessible(true);
				var commitAgent = (CommitAgent)commitAgentField.get(manager);
				while ((!commitAgent.isConnected(ep1.getKey(), ep1.getValue())
						|| !commitAgent.isConnected(ep2.getKey(), ep2.getValue()))
						&& System.nanoTime() < deadline) {
					Thread.sleep(20);
				}
				assertTrue(commitAgent.isConnected(ep1.getKey(), ep1.getValue()));
				assertTrue(commitAgent.isConnected(ep2.getKey(), ep2.getValue()));

				// 健康双实例轮询分布
				int hit1 = 0, hit2 = 0;
				for (int i = 0; i < 10; ++i) {
					var chosen = manager.chooseCommitServer();
					if (chosen.getValue().equals(ep1.getValue()))
						hit1++;
					else if (chosen.getValue().equals(ep2.getValue()))
						hit2++;
				}
				assertEquals(5, hit1, "Round-robin must distribute evenly to instance 1");
				assertEquals(5, hit2, "Round-robin must distribute evenly to instance 2");

				// 停止实例 1：健康优先轮询自动跳过失联实例 1，全部切至存活实例 2
				server1.close();
				long downDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
				while (commitAgent.isConnected(ep1.getKey(), ep1.getValue()) && System.nanoTime() < downDeadline)
					Thread.sleep(20);
				assertFalse(commitAgent.isConnected(ep1.getKey(), ep1.getValue()));
				for (int i = 0; i < 6; ++i) {
					var chosen = manager.chooseCommitServer();
					assertEquals(ep2.getValue(), chosen.getValue(),
							"Health-aware selection must route around stopped CommitServer instance");
				}
			} finally {
				manager.stop();
			}
		}
	}
}
