package Zeze.Dbh2;

import static java.util.Objects.requireNonNull;

import Zeze.Builtin.Dbh2.Commit.BPrepareBatches;
import Zeze.Config;
import Zeze.Net.Acceptor;
import Zeze.Net.ServiceConf;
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
			service.addAcceptor(new Acceptor(0, "127.0.0.1"));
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
