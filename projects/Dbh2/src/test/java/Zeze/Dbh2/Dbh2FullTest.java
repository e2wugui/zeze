package Zeze.Dbh2;

import static java.util.Objects.requireNonNull;

import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import Zeze.Builtin.Dbh2.Commit.BPrepareBatches;
import Zeze.Config;
import Zeze.Net.AcceptorConf;
import Zeze.Net.ServiceConf;
import Zeze.Raft.RaftConfig;
import Zeze.Serialize.ByteBuffer;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

// 测试整体结构(Dbh2Manager, Master, CommitServer, Dbh2AgentManager)与全事务路径。
public class Dbh2FullTest {
	private static BPrepareBatches.Data batchesOf(Database.Dbh2Transaction transaction) throws ReflectiveOperationException {
		var batchesField = Database.Dbh2Transaction.class.getDeclaredField("batches");
		batchesField.setAccessible(true);
		return (BPrepareBatches.Data)batchesField.get(transaction);
	}

	@Test
	public void remoteCoordinatorObtainsIdsWithoutOpeningDatabase() throws Exception {
		var env = new Dbh2TestEnv();
		env.prepareNewEnvironment();
		try {
			var config = new Config();
			config.setServiceManager("disable");
			var service = new ServiceConf();
			service.addAcceptor(new AcceptorConf(0, "127.0.0.1"));
			config.getServiceConfMap().put("Zeze.Dbh2.Commit", service);
			try (var coordinator = new CommitServer(config, 102)) {
				var endpoint = coordinator.getAcceptorAddress();
				var table = env.tables.getFirst();
				var key = ByteBuffer.Wrap(new byte[]{9});
				var client = new CommitAgent();
				try (var tx = (Database.Dbh2Transaction)requireNonNull(env.database).beginTransaction()) {
					client.start();
					table.replace(tx, key, env.value);
					client.commit(endpoint.getKey(), endpoint.getValue(), batchesOf(tx), 60_000);
				} finally {
					client.stop();
				}
				Assertions.assertEquals(env.value, table.find(key));
				var masterName = "127.0.0.1_11000";
				Assertions.assertTrue(coordinator.nextTransactionId(masterName) > 0);
				Assertions.assertNotEquals(
						coordinator.nextTransactionId(masterName),
						requireNonNull(env.commitServer).nextTransactionId(masterName));
			}
		} finally {
			env.stopAll();
		}
	}

	@Test
	public void redoConfirmsMovedBucketAfterCoordinatorRestart() throws Exception {
		var env = new Dbh2TestEnv();
		env.prepareNewEnvironment();
		try {
			var server = requireNonNull(env.commitServer);
			var address = server.getAcceptorAddress();
			var table = env.tables.getFirst();
			var key = ByteBuffer.Wrap(new byte[]{7});
			String oldRaft;
			long oldId;
			try (var tx = (Database.Dbh2Transaction)requireNonNull(env.database).beginTransaction()) {
				table.replace(tx, key, env.value);
				var batches = batchesOf(tx);
				var participant = batches.getDatas().entrySet().iterator().next();
				oldRaft = participant.getKey();
				oldId = participant.getValue().getExpectedBucketId();
				var decision = requireNonNull(server.getRocks()).commitDecide(address.getKey(), address.getValue(), batches);
				// 真实提交到源桶，但不将 ACK 交给协调器，保留未裁剪的提交点。
				var ack = server.openBucket(oldRaft).commitBatch(decision.tid).getNonNull(30, TimeUnit.SECONDS);
				Assertions.assertEquals(0, ack.getResultCode());
				Assertions.assertEquals(1, server.countPendingCommits());
			}
			server.close();

			var names = RaftConfig.loadFromString(oldRaft).getSortedNames();
			var field = Dbh2Manager.class.getDeclaredField("dbh2s");
			field.setAccessible(true);
			for (var manager : env.managers) {
				@SuppressWarnings("unchecked")
				var buckets = (Map<String, Dbh2>)field.get(manager);
				var source = requireNonNull(buckets.get(names));
				if (source.getRaft().isLeaderReady())
					source.tryStartMigration(true);
			}
			var master = env.managers.getFirst().getMasterAgent();
			long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
			while (master.getBuckets("dbh2TestDb", "table0").findByBucketId(oldId) != null) {
				Assertions.assertTrue(System.nanoTime() < deadline, "Move did not publish the new bucket");
				Thread.sleep(100);
			}
			var config = new Config();
			config.setServiceManager("disable");
			var service = new ServiceConf();
			service.addAcceptor(new AcceptorConf(address.getValue(), address.getKey()));
			config.getServiceConfMap().put("Zeze.Dbh2.Commit", service);
			var attempts = new AtomicInteger();
			// 复用原地址和 CommitRocks。只模拟旧桶已回收，避免等待 30 分钟宽限期。
			try (var restarted = new CommitServer(config, 100) {
				@Override
				public Dbh2Agent openBucket(String raftConfig) {
					if (raftConfig.equals(oldRaft))
						attempts.incrementAndGet();
					throw new IllegalStateException("retired bucket unavailable");
				}
			}) {
				Assertions.assertTrue(restarted.drain(15_000));
				Assertions.assertTrue(attempts.get() > 0);
				Assertions.assertEquals(0, restarted.countPendingCommits());
				Assertions.assertEquals(env.value, table.find(key));
			}
		} finally {
			env.stopAll();
		}
	}

	@Test
	public void testFull() throws Exception {
		var env = new Dbh2TestEnv();
		env.prepareNewEnvironment();
		try {
			var table1 = env.tables.getFirst();
			var table2 = env.tables.get(1);

			var key = ByteBuffer.Wrap(ByteBuffer.Empty);
			var key1 = ByteBuffer.Wrap(new byte[]{1});

			try (var trans = requireNonNull(env.database).beginTransaction()) {
				table1.replace(trans, key, env.value);
				table1.replace(trans, key1, env.value);
				table2.replace(trans, key, env.value);
				table2.replace(trans, key1, env.value);
				trans.commit();
			}
			Assertions.assertEquals(env.value, table1.find(key));
			Assertions.assertEquals(env.value, table1.find(key1));
			Assertions.assertEquals(env.value, table2.find(key));
			Assertions.assertEquals(env.value, table2.find(key1));

			// 删除键并验证读回为 null
			try (var trans = env.database.beginTransaction()) {
				table1.remove(trans, key1);
				trans.commit();
			}
			Assertions.assertNull(table1.find(key1));
			Assertions.assertEquals(env.value, table1.find(key));
		} finally {
			env.stopAll();
		}
	}

	@Test
	public void testFullSecondCycleProbe() throws Exception {
		var env = new Dbh2TestEnv();
		env.prepareNewEnvironment();
		try {
			var table1 = env.tables.getFirst();
			var key = ByteBuffer.Wrap(ByteBuffer.Empty);
			try (var trans = requireNonNull(env.database).beginTransaction()) {
				table1.replace(trans, key, env.value);
				trans.commit();
			}
			Assertions.assertEquals(env.value, table1.find(key));
		} finally {
			env.stopAll();
		}
	}
}
