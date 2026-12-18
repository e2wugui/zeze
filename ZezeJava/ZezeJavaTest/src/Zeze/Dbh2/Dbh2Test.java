package Zeze.Dbh2;

import static java.util.Objects.requireNonNull;

import java.io.File;
import java.nio.file.Path;
import java.util.ArrayList;
import Zeze.Application;
import Zeze.Builtin.Dbh2.BBucketMeta;
import Zeze.Builtin.Dbh2.BPrepareBatch;
import Zeze.Config;
import Zeze.Dbh2.Dbh2Agent;
import Zeze.Dbh2.Dbh2AgentManager;
import Zeze.Net.Acceptor;
import Zeze.Net.Binary;
import Zeze.Net.ServiceConf;
import Zeze.Raft.LogSequence;
import Zeze.Raft.RaftConfig;
import Zeze.Util.RocksDatabase;
import Zeze.Util.Task;
import Zeze.Util.TaskOneByOneByKey;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

// 测试桶(raft)，在同一个进程内构建3个桶，通过Dbh2Agent访问。
public class Dbh2Test {
	private static void await(String stage,
			Zeze.Util.TaskCompletionSource<? extends Zeze.Raft.RaftRpc<?, ?>> pending) {
		var response = Assertions.assertDoesNotThrow(() -> pending.get(30, java.util.concurrent.TimeUnit.SECONDS), stage);
		var rc = response.getResultCode();
		Assertions.assertTrue(!response.isTimeout() && (rc == 0 || rc == Zeze.Transaction.Procedure.RaftApplied),
				stage + " rc=" + rc + " timeout=" + response.isTimeout());
	}

	private final static TaskOneByOneByKey taskOneByOne = new TaskOneByOneByKey();

	public static class Bucket implements AutoCloseable {
		private final ArrayList<Zeze.Dbh2.Dbh2> raftNodes = new ArrayList<>();
		private final Dbh2Agent agent;

		public Bucket(String raftConfigString, RocksDatabase database, Path tempDir) throws Exception {
			var raftConfig = RaftConfig.loadFromString(raftConfigString);
			try {
				for (var config : raftConfig.getNodes().values())
					raftNodes.add(start(raftConfigString, config.getName(), database, tempDir));
				agent = new Dbh2Agent(raftConfigString);
			} catch (Exception failure) {
				for (var node : raftNodes)
					node.close();
				throw failure;
			}
		}

		public Dbh2Agent agent() {
			return agent;
		}

		public void close() {
			for (var dbh2 : raftNodes) {
				dbh2.close();
				// 这个测试不持久化，为了不影响其他测试（可能使用相同的配置），运行结束删除持久化的目录。
				LogSequence.deleteDirectory(new File(requireNonNull(dbh2.getRaft().getRaftConfig().getDbHome())));
			}
			try {
				agent.close();
			} catch (Exception e) {
				throw new RuntimeException(e);
			}
		}
	}

	@Test
	public void testDbh2(@TempDir Path tempDir) throws Exception {
		Task.tryInitThreadPool();
		try (var database = new RocksDatabase(tempDir.resolve("dbh2TestSimple").toString());
			var bucket1 = new Bucket("""
					<?xml version="1.0" encoding="utf-8"?>
					<raft Name="">
						<node Host="127.0.0.1" Port="19000"/>
						<node Host="127.0.0.1" Port="19001"/>
						<node Host="127.0.0.1" Port="19002"/>
					</raft>
					""", database, tempDir);
			var bucket2 = new Bucket("""
					<?xml version="1.0" encoding="utf-8"?>
					<raft Name="">
						<node Host="127.0.0.1" Port="19003"/>
						<node Host="127.0.0.1" Port="19004"/>
						<node Host="127.0.0.1" Port="19005"/>
					</raft>
					""", database, tempDir);
			var serviceManager = requireNonNull(Application.createServiceManager(Config.load(), "Dbh2ServiceManager"))) {
			serviceManager.start();
			serviceManager.waitReady();
			// CommitRocks home 重定向到临时目录（默认会落在cwd下CommitRocks{serverId}）。
			var previous = System.setProperty("Dbh2CommitRocksHome", tempDir.resolve("CommitRocks").toString());
			try {
				// 让出7788给环境CommitServer（zeze.test.database=Dbh2 时 TestEnvLauncherListener 在进程内
				// 先占7788，本测试自带的localCommit协调者再绑即确定性冲突，soak-20261111-1513批实锤）：
				// 改绑独立口（Zezex server.xml本地Commit=7789同因先例，本测试顺延7791）。桶侧悬挂事务
				// 查询地址由commitServiceAcceptor()从同一config的acceptor派生，随端口自动跟随，无第二处。
				var managerConfig = Config.load();
				var commitConf = new ServiceConf();
				commitConf.addAcceptor(new Acceptor(7791, "127.0.0.1"));
				managerConfig.getServiceConfMap().put("Zeze.Dbh2.Commit", commitConf);
				var dbh2AgentManager = new Dbh2AgentManager(serviceManager, managerConfig, 101);
				try {
					final var db = "database";
					final var tb1 = "table1";
					final var tb2 = "table2";

					var meta1 = new BBucketMeta.Data();
					meta1.setDatabaseName(db);
					meta1.setTableName(tb1);
					meta1.setRaftConfig("");
					meta1.setKeyFirst(Binary.Empty);
					meta1.setKeyLast(Binary.Empty);
					bucket1.agent().setBucketMeta(meta1); // 这个meta必须第一个设置。由于测试的meta一样，第二次运行重复设置是可以的。

					var meta2 = new BBucketMeta.Data();
					meta2.setDatabaseName(db);
					meta2.setTableName(tb2);
					meta2.setRaftConfig("");
					meta2.setKeyFirst(Binary.Empty);
					meta2.setKeyLast(Binary.Empty);
					bucket2.agent().setBucketMeta(meta2); // 这个meta必须第一个设置。由于测试的meta一样，第二次运行重复设置是可以的。

					var key = new Binary(new byte[]{1});
					var value = new Binary(new byte[]{1});

					dbh2AgentManager.start();
					{
						var batch = new BPrepareBatch.Data("", db, tb1, null);
						batch.getBatch().getPuts().put(key, value);
						batch.getBatch().setTid(dbh2AgentManager.nextTransactionId());
						await("bucket1 prepareBatch", bucket1.agent().prepareBatch(batch));
						await("bucket1 commitBatch", bucket1.agent().commitBatch(batch.getBatch().getTid()));
					}
					{
						var kv = bucket1.agent().get(db, tb1, key);
						Assertions.assertTrue(kv.getKey());
						Assertions.assertNotNull(kv.getValue());
						Assertions.assertEquals(value, new Binary(kv.getValue().Bytes, kv.getValue().ReadIndex, kv.getValue().size()));
					}
					{
						var batch = new BPrepareBatch.Data("", db, tb1, null);
						batch.getBatch().getPuts().put(key, Binary.Empty);
						batch.getBatch().setTid(dbh2AgentManager.nextTransactionId());
						await("bucket1 prepareBatch", bucket1.agent().prepareBatch(batch));
						await("bucket1 undoBatch", bucket1.agent().undoBatch(batch.getBatch().getTid()));
					}
					{
						var kv = bucket1.agent().get(db, tb1, key);
						Assertions.assertTrue(kv.getKey());
						Assertions.assertNotNull(kv.getValue());
						Assertions.assertEquals(value, new Binary(kv.getValue().Bytes, kv.getValue().ReadIndex, kv.getValue().size()));
					}
					{
						var batch = new BPrepareBatch.Data("", db, tb1, null);
						batch.getBatch().getDeletes().add(key);
						batch.getBatch().setTid(dbh2AgentManager.nextTransactionId());
						await("bucket1 prepareBatch", bucket1.agent().prepareBatch(batch));
						await("bucket1 commitBatch", bucket1.agent().commitBatch(batch.getBatch().getTid()));
					}
					{
						var kv = bucket1.agent().get(db, tb1, key);
						Assertions.assertTrue(kv.getKey());
						Assertions.assertNull(kv.getValue());
					}

					// multi-bucket transaction
					{
						var batch1 = new BPrepareBatch.Data("", db, tb1, null);
						var batch2 = new BPrepareBatch.Data("", db, tb2, null);

						batch1.getBatch().setTid(dbh2AgentManager.nextTransactionId());
						batch2.getBatch().setTid(batch1.getBatch().getTid());

						batch1.getBatch().getPuts().put(key, value);
						batch2.getBatch().getPuts().put(key, value);

						await("bucket1 prepareBatch", bucket1.agent().prepareBatch(batch1));
						await("bucket2 prepareBatch", bucket2.agent().prepareBatch(batch2));

						await("bucket1 commitBatch", bucket1.agent().commitBatch(batch1.getBatch().getTid()));
						await("bucket2 commitBatch", bucket2.agent().commitBatch(batch2.getBatch().getTid()));
					}
					{
						var kv = bucket1.agent().get(db, tb1, key);
						Assertions.assertTrue(kv.getKey());
						Assertions.assertNotNull(kv.getValue());
						Assertions.assertEquals(value, new Binary(kv.getValue().Bytes, kv.getValue().ReadIndex, kv.getValue().size()));
					}
					{
						var kv = bucket2.agent().get(db, tb2, key);
						Assertions.assertTrue(kv.getKey());
						Assertions.assertNotNull(kv.getValue());
						Assertions.assertEquals(value, new Binary(kv.getValue().Bytes, kv.getValue().ReadIndex, kv.getValue().size()));
					}
				} finally {
					dbh2AgentManager.stop();
				}
			} finally {
				if (previous == null)
					System.clearProperty("Dbh2CommitRocksHome");
				else
					System.setProperty("Dbh2CommitRocksHome", previous);
			}
		}
	}

	// 每个节点独立loadFromString一份RaftConfig（Raft构造会改写配置对象，共享会导致节点身份错乱）；
	// 显式设置DbHome后Raft不再按节点名改写目录，所有节点目录落在tempDir下，由@TempDir统一清理。
	private static Zeze.Dbh2.Dbh2 start(String config, String raftName, RocksDatabase database, Path tempDir) {
		var nodeConfig = config.replaceFirst("<raft ",
				"<raft DbHome=\"" + java.util.regex.Matcher.quoteReplacement(String.valueOf(tempDir.resolve(raftName.replace(':', '_')))) + "\" ");
		var raftConfig = RaftConfig.loadFromString(nodeConfig);
		return new Zeze.Dbh2.Dbh2(null, raftName, database, raftConfig, null, taskOneByOne);
	}
}
