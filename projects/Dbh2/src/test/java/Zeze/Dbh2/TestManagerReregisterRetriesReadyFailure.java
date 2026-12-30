package Zeze.Dbh2;

import harness.Extra;
import java.nio.file.Files;
import java.nio.file.Path;
import Zeze.Builtin.Dbh2.Master.BRegisterResult;
import Zeze.Config;
import Zeze.Dbh2.Master.MasterAgent;
import Zeze.Net.AsyncSocket;
import harness.Fast;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.*;

@Fast
@Extra
public class TestManagerReregisterRetriesReadyFailure {
	private static final class RegistrationAgent extends MasterAgent {
		int registrations;
		boolean failReady;
		boolean failReportLoad;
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
			if (failReportLoad)
				throw new RuntimeException("reportLoad error=eManagerNotFound");
		}
	}

	@Test
	@SuppressWarnings("unchecked")
	void reconnectDuringCollectionDiscardsOldSample(@TempDir Path tempDir) throws Exception {
		var config = Files.writeString(tempDir.resolve("manager.xml"), "<zeze/>");
		var manager = new Dbh2Manager(tempDir.resolve("home").toString(), config.toString());
		var original = manager.getMasterAgent();
		var field = Dbh2Manager.class.getDeclaredField("masterAgent");
		field.setAccessible(true);
		try {
			var agent = mock(MasterAgent.class);
			var service = mock(MasterAgent.Service.class);
			var oldSocket = mock(AsyncSocket.class);
			var newSocket = mock(AsyncSocket.class);
			when(agent.getService()).thenReturn(service);
			when(service.GetSocket()).thenReturn(oldSocket);
			field.set(manager, agent);
			var registered = Dbh2Manager.class.getDeclaredField("registeredMasterSocket");
			registered.setAccessible(true);
			registered.set(manager, oldSocket);
			var ready = Dbh2Manager.class.getDeclaredField("masterRegisterReady");
			ready.setAccessible(true);
			ready.setBoolean(manager, true);
			var buckets = Dbh2Manager.class.getDeclaredField("dbh2s");
			buckets.setAccessible(true);
			var replicas = (java.util.Map<String, Dbh2>)buckets.get(manager);
			var replica = mock(Dbh2.class);
			when(replica.getStateMachine()).thenAnswer(call -> {
				registered.set(manager, newSocket);
				when(service.GetSocket()).thenReturn(newSocket);
				return new Dbh2StateMachine(null);
			});
			replicas.put("changing", replica);
			var monitor = Dbh2Manager.class.getDeclaredMethod("loadMonitor");
			monitor.setAccessible(true);
			monitor.invoke(manager);
			verify(agent, never()).reportLoad(any(), anyDouble());
			verify(agent, never()).reportLoad(anyDouble());
			replicas.clear();
			monitor.invoke(manager);
			verify(agent).reportLoad(newSocket, 0);
		} finally {
			field.set(manager, original);
			manager.stop();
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

		// 2b. 引用计数 bucketOpLocks 在操作释放后归零移除（零内存泄漏）
		var locksField = Dbh2Manager.class.getDeclaredField("bucketOpLocks");
		locksField.setAccessible(true);
		assertTrue(((java.util.Map<?, ?>)locksField.get(manager)).isEmpty(),
				"bucketOpLocks 归零后必须自动回收，防止无界泄漏");

		// 2c. reportLoad 报错（如 eManagerNotFound）后复位 masterRegisterReady，下轮巡检自愈重注册
		manager.reRegister();
		assertEquals(1, agent.registrations);
		agent.failReportLoad = true;
		var monitor = Dbh2Manager.class.getDeclaredMethod("loadMonitor");
		monitor.setAccessible(true);
		monitor.invoke(manager);
		agent.failReportLoad = false;
		monitor.invoke(manager);
		assertEquals(2, agent.registrations, "reportLoad 失败后下轮 loadMonitor 必须触发自愈重注册");

		// 3. stop() 幂等且 stop() 后 reRegister 与 loadMonitor 必须立即跳过
		manager.stop();
		manager.stop(); // 幂等不二次关库抛错
		manager.reRegister();
		monitor.invoke(manager);
		assertEquals(2, agent.registrations, "stop() 后不得继续向 Master 注册");

		// 4. resolveSafeDeadBucketDeleteDir 严格限制删除范围，绝不误删 home 或越界父目录
		var homePath = tempDir.resolve("home-safe");
		var meta = new Zeze.Builtin.Dbh2.BBucketMeta.Data();
		meta.setDatabaseName("db1");
		meta.setTableName("t1");
		var stdDbHome = homePath.resolve("db1").resolve("t1").resolve("25501").resolve(raftName);
		assertEquals(homePath.resolve("db1").resolve("t1").resolve("25501").toAbsolutePath().normalize().toFile(),
				Dbh2Manager.resolveSafeDeadBucketDeleteDir(homePath.toString(), stdDbHome.toString(), raftName, meta),
				"标准布局应精确删除 {portId} 目录");

		var flatDbHome = homePath.resolve(raftName);
		assertEquals(flatDbHome.toAbsolutePath().normalize().toFile(),
				Dbh2Manager.resolveSafeDeadBucketDeleteDir(homePath.toString(), flatDbHome.toString(), raftName, meta),
				"非标准扁平布局只允许删除 dbHome 自身，绝不得删除父目录 home");

		assertEquals(null, Dbh2Manager.resolveSafeDeadBucketDeleteDir(homePath.toString(), homePath.toString(), raftName, meta),
				"dbHome 等于 home 自身时不得删除");
		assertEquals(null, Dbh2Manager.resolveSafeDeadBucketDeleteDir(homePath.toString(), tempDir.resolve("outside").toString(), raftName, meta),
				"越出 home 目录时不得删除");

		// 5. 旧连接迟到 OnSocketClose 不得误清已绑定新连接的 masterRegisterReady
		var testService = new Zeze.Net.Service("test-mgr-sock");
		var oldSock = new Zeze.Net.AsyncSocket(testService) {
			@Override
			public Type getType() {
				return Type.eServerSocket;
			}

			@Override
			protected void doClose(@org.jspecify.annotations.Nullable Throwable ex, boolean gracefully) {
			}

			@Override
			public boolean Send(byte[] bytes, int offset, int length) {
				return !isClosed();
			}

			@Override
			public Zeze.Util.@org.jspecify.annotations.Nullable TimeThrottle getTimeThrottle() {
				return null;
			}

			@Override
			public java.net.@org.jspecify.annotations.Nullable SocketAddress getRemoteAddress() {
				return null;
			}
		};
		var newSock = new Zeze.Net.AsyncSocket(testService) {
			@Override
			public Type getType() {
				return Type.eServerSocket;
			}

			@Override
			protected void doClose(@org.jspecify.annotations.Nullable Throwable ex, boolean gracefully) {
			}

			@Override
			public boolean Send(byte[] bytes, int offset, int length) {
				return !isClosed();
			}

			@Override
			public Zeze.Util.@org.jspecify.annotations.Nullable TimeThrottle getTimeThrottle() {
				return null;
			}

			@Override
			public java.net.@org.jspecify.annotations.Nullable SocketAddress getRemoteAddress() {
				return null;
			}
		};
		var regSockField = Dbh2Manager.class.getDeclaredField("registeredMasterSocket");
		regSockField.setAccessible(true);
		var readyField = Dbh2Manager.class.getDeclaredField("masterRegisterReady");
		readyField.setAccessible(true);
		regSockField.set(manager, newSock);
		readyField.setBoolean(manager, true);

		masterService.OnSocketClose(oldSock, null);
		assertTrue(readyField.getBoolean(manager), "旧连接迟到 OnSocketClose 不得误清健康新连接的 masterRegisterReady");
		masterService.OnSocketClose(newSock, null);
		assertFalse(readyField.getBoolean(manager), "当前已注册连接关闭必须准确复位 masterRegisterReady");

		// 6. 配置了真实 Connector 但当前 GetSocket()==null 时，registerToMaster 必须拒绝置就绪（严防生产态 regSocket==null 绕过校验）
		var config2 = tempDir.resolve("manager-with-connector.xml");
		Files.writeString(config2, "<zeze/>");
		var manager2 = new Dbh2Manager(tempDir.resolve("home3").toString(), config2.toString());
		var agentWithConn = new RegistrationAgent();
		agentWithConn.getService().getConfig().tryGetOrAddConnector("127.0.0.1", 19999, false, null);
		agentField.set(manager2, agentWithConn);
		try {
			manager2.reRegister();
			assertEquals(0, agentWithConn.registrations, "配置了 Connector 但 socket 未就绪时不得走无连接回退分支");
			assertFalse(readyField.getBoolean(manager2), "socket 为 null 时不得置 masterRegisterReady=true");

			// 7. loadMonitor 在 reportSocket==null 报错时，不得误清并发已就绪的新连接 registeredMasterSocket
			regSockField.set(manager2, newSock);
			readyField.setBoolean(manager2, true);
			agentWithConn.failReportLoad = true;
			monitor.invoke(manager2);
			assertTrue(readyField.getBoolean(manager2), "reportLoad 失败（reportSocket==null）不得抹除并发已就绪的新连接");
		} finally {
			manager2.stop();
		}
	}
}
