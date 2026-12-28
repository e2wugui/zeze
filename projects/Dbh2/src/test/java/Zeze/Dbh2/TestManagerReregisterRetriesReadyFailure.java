package Zeze.Dbh2;

import harness.Extra;
import java.nio.file.Files;
import java.nio.file.Path;
import Zeze.Builtin.Dbh2.Master.BRegisterResult;
import Zeze.Config;
import Zeze.Dbh2.Master.MasterAgent;
import harness.Fast;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Fast
@Extra
public class TestManagerReregisterRetriesReadyFailure {
	private static final class RegistrationAgent extends MasterAgent {
		int registrations;
		boolean failReady;
		boolean readyAtMaster;

		RegistrationAgent() {
			super(new Config());
		}

		@Override
		public BRegisterResult.Data register(String host, int port, int bucketCount) {
			registrations++;
			readyAtMaster = false; // Master.Register replaces the entry with ready=false.
			return new BRegisterResult.Data();
		}

		@Override
		public void setDbh2Ready() {
			if (failReady)
				throw new IllegalStateException("SetDbh2Ready response failed");
			readyAtMaster = true;
		}

		@Override
		public void reportLoad(double load) {
			// The real master accepts load reports even when ready=false.
		}
	}

	@Test
	void monitorRetriesAfterAReadyManagerFailsToReregister(@TempDir Path tempDir) throws Exception {
		var config = tempDir.resolve("manager.xml");
		Files.writeString(config, "<zeze/>");
		var manager = new Dbh2Manager(tempDir.resolve("home").toString(), config.toString());
		var agent = new RegistrationAgent();
		var field = Dbh2Manager.class.getDeclaredField("masterAgent");
		field.setAccessible(true);
		field.set(manager, agent);
		try {
			manager.reRegister();
			assertEquals(true, agent.readyAtMaster);

			agent.failReady = true;
			manager.reRegister();
			assertEquals(false, agent.readyAtMaster);
			assertEquals(2, agent.registrations);

			agent.failReady = false;
			var monitor = Dbh2Manager.class.getDeclaredMethod("loadMonitor");
			monitor.setAccessible(true);
			monitor.invoke(manager);
			assertEquals(3, agent.registrations, "The monitor must retry the incomplete registration");
			assertEquals(true, agent.readyAtMaster, "The recovered manager must become eligible for buckets");
		} finally {
			manager.stop();
		}
	}

	@Test
	void stoppedGuardOnMasterConnectedAndDropOrphanRaftTables(@TempDir Path tempDir) throws Exception {
		var config = tempDir.resolve("manager2.xml");
		Files.writeString(config, "<zeze/>");
		var manager = new Dbh2Manager(tempDir.resolve("home2").toString(), config.toString());
		var agent = new RegistrationAgent();
		var agentField = Dbh2Manager.class.getDeclaredField("masterAgent");
		agentField.setAccessible(true);
		agentField.set(manager, agent);

		var masterServiceField = Dbh2Manager.class.getDeclaredField("masterService");
		masterServiceField.setAccessible(true);
		var masterService = (Dbh2Manager.Service)masterServiceField.get(manager);

		// 1. start() 完成前，OnMasterConnected 不得触发并发重注册
		var onConnected = Dbh2Manager.Service.class.getDeclaredMethod("OnMasterConnected", Zeze.Net.AsyncSocket.class);
		onConnected.setAccessible(true);
		onConnected.invoke(masterService, new Object[]{null});
		Thread.sleep(100);
		assertEquals(0, agent.registrations, "未完成 start() 前 OnMasterConnected 不得触发重复注册");

		// 2. destroyBucket 清理共享 RocksDatabase 中残留的该桶 Raft 列族（.rafts / .logs / .unique.*）
		var dbField = Dbh2Manager.class.getDeclaredField("database");
		dbField.setAccessible(true);
		var db = (Zeze.Util.RocksDatabase)dbField.get(manager);
		var raftName = "127.0.0.1_25501";
		db.getOrAddTable(raftName + ".rafts");
		db.getOrAddTable(raftName + ".logs");
		db.getOrAddTable(raftName + ".unique.2026.1.1");
		db.getOrAddTable("127.0.0.1_25502.logs");
		assertTrue(db.getTableMap().containsKey(raftName + ".logs"));

		var raftXml = """
				<?xml version="1.0" encoding="utf-8"?>
				<raft Name="%s">
					<node Host="127.0.0.1" Port="25501"/>
				</raft>
				""".formatted(raftName);
		manager.destroyBucket("db1", "t1", raftXml);
		assertFalse(db.getTableMap().containsKey(raftName + ".rafts"));
		assertFalse(db.getTableMap().containsKey(raftName + ".logs"));
		assertFalse(db.getTableMap().containsKey(raftName + ".unique.2026.1.1"));
		assertTrue(db.getTableMap().containsKey("127.0.0.1_25502.logs"), "不得误删其他桶的 Raft 列族");

		// 3. stop() 后 reRegister 与 loadMonitor 必须立即跳过
		manager.stop();
		manager.reRegister();
		var monitor = Dbh2Manager.class.getDeclaredMethod("loadMonitor");
		monitor.setAccessible(true);
		monitor.invoke(manager);
		assertEquals(0, agent.registrations, "stop() 后不得继续向 Master 注册");
	}
}
