package Zeze.Dbh2;

import static org.junit.jupiter.api.Assertions.*;

import harness.Fast;
import java.net.SocketAddress;
import java.nio.file.Path;
import java.util.List;
import Zeze.Builtin.Dbh2.Master.CreateDatabase;
import Zeze.Builtin.Dbh2.Master.CreateTable;
import Zeze.Builtin.Dbh2.Master.GetBuckets;
import Zeze.Builtin.Dbh2.Master.Register;
import Zeze.Builtin.Dbh2.Master.TryLock;
import Zeze.Builtin.Dbh2.Master.UnLock;
import Zeze.Config;
import Zeze.Dbh2.Master.Master;
import Zeze.Net.AsyncSocket;
import Zeze.Net.Service;
import Zeze.Serialize.ByteBuffer;
import Zeze.Transaction.Database;
import Zeze.Transaction.DatabaseMySql;
import Zeze.Transaction.Procedure;
import Zeze.Util.RocksDatabase;
import Zeze.Util.TimeThrottle;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Master 控制面加固回归测试：
 * 1) TryLock 租期到期可接管（避免持锁进程崩溃永久死锁）与 UnLock 正常释放；
 * 2) CreateTable 表名路径穿越拦截与 Manager 不足返回 eTooFewManager；
 * 3) Register 校验合法性并清理全部同身份重复连接；
 * 4) nextBucketPortId 使用独立命名空间前缀，不与 __bucket_id__ / __migration_id__ 冲突。
 */
@Fast
public class TestMasterControlPlaneHardening {

	private static AsyncSocket stubSocket(Service service) {
		return new AsyncSocket(service) {
			@Override
			public Type getType() {
				return Type.eServerSocket;
			}

			@Override
			protected void doClose(@Nullable Throwable ex, boolean gracefully) {
			}

			@Override
			public boolean Send(byte[] bytes, int offset, int length) {
				return !isClosed();
			}

			@Override
			public @Nullable TimeThrottle getTimeThrottle() {
				return null;
			}

			@Override
			public @Nullable SocketAddress getRemoteAddress() {
				return null;
			}
		};
	}

	@Test
	void testTryLockLeaseExpiryAndUnlock(@TempDir Path tempDir) throws Exception {
		var lockHome = tempDir.resolve("master-lock").toString();
		var master = new Master(lockHome, new Config());
		try {
			var procTryLock = Master.class.getDeclaredMethod("ProcessTryLockRequest", TryLock.class);
			procTryLock.setAccessible(true);
			var procUnLock = Master.class.getDeclaredMethod("ProcessUnLockRequest", UnLock.class);
			procUnLock.setAccessible(true);

			// 1. 首次 TryLock 成功，二次立即 TryLock 被拒
			assertEquals(0L, procTryLock.invoke(master, new TryLock()));
			assertEquals(master.errorCode(TryLock.eLockNotExists), procTryLock.invoke(master, new TryLock()));

			// 2. 运行期单调时钟到期即可接管（即使墙钟不变）
			var expireNanosField = Master.class.getDeclaredField("lockExpireNanos");
			expireNanosField.setAccessible(true);
			expireNanosField.setLong(master, System.nanoTime() - 1L);
			assertEquals(0L, procTryLock.invoke(master, new TryLock()),
					"单调租期到期后必须允许接管，避免永久死锁");

			// 3. UnLock 释放后可立即再次 TryLock
			assertEquals(0L, procUnLock.invoke(master, new UnLock()));
			assertEquals(0L, procTryLock.invoke(master, new TryLock()));

			// 4. 写入已过期持久化租期（模拟前任持锁节点崩溃后 Master 重启）：重启加载后必须可立即接管
			var dataTableField = Master.class.getDeclaredField("zezeDataTable");
			dataTableField.setAccessible(true);
			var dataTable = (RocksDatabase.Table)dataTableField.get(master);
			var expired = new Database.DataWithVersion();
			expired.data = ByteBuffer.Allocate();
			expired.version = (System.currentTimeMillis() / 1000L) - 5L;
			var bb = ByteBuffer.Allocate();
			expired.encode(bb);
			dataTable.put(RocksDatabase.getSyncWriteOptions(), DatabaseMySql.keyOfLock, 0,
					DatabaseMySql.keyOfLock.length, bb.Bytes, 0, bb.size());
		} finally {
			master.close();
		}

		var restarted = new Master(lockHome, new Config());
		try {
			var procTryLock = Master.class.getDeclaredMethod("ProcessTryLockRequest", TryLock.class);
			procTryLock.setAccessible(true);
			assertEquals(0L, procTryLock.invoke(restarted, new TryLock()),
					"重启加载已过期租期后必须允许接管");
		} finally {
			restarted.close();
		}
	}

	@Test
	void testHalfOpenOlderSocketCannotRevertNewerDrainingCommitServer(@TempDir Path tempDir) throws Exception {
		var master = new Master(tempDir.resolve("master-half-open").toString(), new Config());
		try {
			var procReg = Master.class.getDeclaredMethod("ProcessRegisterCommitServerRequest",
					Zeze.Builtin.Dbh2.Master.RegisterCommitServer.class);
			procReg.setAccessible(true);
			var service = new Service("test-half-open");
			var olderSock = stubSocket(service);
			var newerSock = stubSocket(service);
			assertTrue(newerSock.getSessionId() > olderSock.getSessionId());

			// 新连接先注册 draining=true
			var rNew = new Zeze.Builtin.Dbh2.Master.RegisterCommitServer();
			rNew.setSender(newerSock);
			rNew.Argument.setHost("127.0.0.1");
			rNew.Argument.setPort(24001);
			rNew.Argument.setDraining(true);
			assertEquals(0L, procReg.invoke(master, rNew));

			// 半开旧连接迟到发送 draining=false 必须被拦截，不得复活该节点
			var rOld = new Zeze.Builtin.Dbh2.Master.RegisterCommitServer();
			rOld.setSender(olderSock);
			rOld.Argument.setHost("127.0.0.1");
			rOld.Argument.setPort(24001);
			rOld.Argument.setDraining(false);
			assertEquals(0L, procReg.invoke(master, rOld));

			var csField = Master.class.getDeclaredField("commitServers");
			csField.setAccessible(true);
			@SuppressWarnings("unchecked")
			var map = (java.util.Map<AsyncSocket, Zeze.Builtin.Dbh2.Master.BCommitServerInfo.Data>)csField.get(master);
			assertEquals(1, map.size());
			assertTrue(map.containsKey(newerSock), "半开旧连接不得驱逐更新的 socket 条目");
			assertTrue(map.get(newerSock).isDraining(), "已排空节点不得被半开旧连接复活");

			// 即使较新连接已正常关闭被 onSocketClose 移除，滞留的半开旧连接依然必须被单调 sessionId 高水位拦截
			master.onSocketClose(newerSock);
			assertTrue(map.isEmpty());
			var rOldAfterClose = new Zeze.Builtin.Dbh2.Master.RegisterCommitServer();
			rOldAfterClose.setSender(olderSock);
			rOldAfterClose.Argument.setHost("127.0.0.1");
			rOldAfterClose.Argument.setPort(24001);
			rOldAfterClose.Argument.setDraining(false);
			assertEquals(0L, procReg.invoke(master, rOldAfterClose));
			assertTrue(map.isEmpty(), "新连接关闭后，半开旧连接仍不得复活已下线 CommitServer");

			// Manager Register 同样按单调 sessionId 高水位拦截半开旧连接
			var procMgrReg = Master.class.getDeclaredMethod("ProcessRegisterRequest", Register.class);
			procMgrReg.setAccessible(true);
			var mOld = stubSocket(service);
			var mNew = stubSocket(service);
			var regNew = new Register();
			regNew.setSender(mNew);
			regNew.Argument.setDbh2RaftAcceptorName("127.0.0.1");
			regNew.Argument.setPort(25001);
			assertEquals(0L, procMgrReg.invoke(master, regNew));
			var regOld = new Register();
			regOld.setSender(mOld);
			regOld.Argument.setDbh2RaftAcceptorName("127.0.0.1");
			regOld.Argument.setPort(25001);
			assertEquals(master.errorCode(Master.eManagerNotFound), procMgrReg.invoke(master, regOld),
					"半开旧 Manager 连接必须返回明确错误码 eManagerNotFound，不得静默返回 0 致对端超时挂起");
			var mgrsField = Master.class.getDeclaredField("managers");
			mgrsField.setAccessible(true);
			@SuppressWarnings("unchecked")
			var mgrs = (List<Master.Manager>)mgrsField.get(master);
			assertEquals(1, mgrs.size());
			assertSame(mNew, mgrs.get(0).socket, "半开旧 Manager 连接不得覆盖更新连接");
		} finally {
			master.close();
		}
	}

	@Test
	void testCreateTablePathValidationTooFewManagerAndSeedNamespace(@TempDir Path tempDir) throws Exception {
		var master = new Master(tempDir.resolve("master-table").toString(), new Config());
		try {
			var procCreateDb = Master.class.getDeclaredMethod("ProcessCreateDatabaseRequest", CreateDatabase.class);
			procCreateDb.setAccessible(true);
			var procCreateTable = Master.class.getDeclaredMethod("ProcessCreateTableRequest", CreateTable.class);
			procCreateTable.setAccessible(true);
			var procGetBuckets = Master.class.getDeclaredMethod("ProcessGetBucketsRequest", GetBuckets.class);
			procGetBuckets.setAccessible(true);
			var procRegister = Master.class.getDeclaredMethod("ProcessRegisterRequest", Register.class);
			procRegister.setAccessible(true);

			var createDb = new CreateDatabase();
			createDb.Argument.setDatabase("appdb");
			assertEquals(0L, procCreateDb.invoke(master, createDb));

			// 1. 路径穿越与非法表名必须被拦截
			for (var badName : List.of("", ".", "..", "../evil", "a/b", "a\\b", "a:b", "a\0b")) {
				var ct = new CreateTable();
				ct.Argument.setDatabase("appdb");
				ct.Argument.setTable(badName);
				assertEquals(master.errorCode(Master.eTableNotFound), procCreateTable.invoke(master, ct),
						"非法表名必须被拒绝: " + badName);
			}

			// 2. 合法表名但无可用 Manager -> 返回 eTooFewManager，且不泄漏半成品到 GetBuckets
			var ctValid = new CreateTable();
			ctValid.Argument.setDatabase("appdb");
			ctValid.Argument.setTable("users");
			assertEquals(master.errorCode(Master.eTooFewManager), procCreateTable.invoke(master, ctValid),
					"可用 Manager 不足时必须返回 eTooFewManager 而非 eTableNotFound");

			var gb = new GetBuckets();
			gb.Argument.setDatabase("appdb");
			gb.Argument.setTable("users");
			assertEquals(master.errorCode(Master.eTableNotFound), procGetBuckets.invoke(master, gb));

			// 3. Register 参数校验与同身份重复条目全量去重
			var service = new Service("test-reg");
			var badReg = new Register();
			badReg.setSender(stubSocket(service));
			badReg.Argument.setDbh2RaftAcceptorName("");
			badReg.Argument.setPort(0);
			assertEquals(Procedure.LogicError, procRegister.invoke(master, badReg));

			var overflowReg = new Register();
			overflowReg.setSender(stubSocket(service));
			overflowReg.Argument.setDbh2RaftAcceptorName("127.0.0.1");
			overflowReg.Argument.setPort(70000);
			assertEquals(Procedure.LogicError, procRegister.invoke(master, overflowReg),
					"端口超过 65535 的 Manager Register 必须拒绝");
			assertThrows(RuntimeException.class, () -> Dbh2Config.parseCommitServerAddresses("127.0.0.1:70000"),
					"Dbh2Config 必须拒绝超过 65535 的 CommitServer 端口");

			var s1 = stubSocket(service);
			var s2 = stubSocket(service);
			var r1 = new Register();
			r1.setSender(s1);
			r1.Argument.setDbh2RaftAcceptorName("127.0.0.1");
			r1.Argument.setPort(15001);
			assertEquals(0L, procRegister.invoke(master, r1));
			var r2 = new Register();
			r2.setSender(s2);
			r2.Argument.setDbh2RaftAcceptorName("127.0.0.1");
			r2.Argument.setPort(15001);
			assertEquals(0L, procRegister.invoke(master, r2));

			var mgrsField = Master.class.getDeclaredField("managers");
			mgrsField.setAccessible(true);
			assertEquals(1, ((List<?>)mgrsField.get(master)).size());

			// 4. nextBucketPortId 与 nextBucketId 命名空间严格隔离
			long b1 = master.nextBucketId();
			master.nextBucketPortId("__bucket_id__");
			long b2 = master.nextBucketId();
			assertEquals(b1 + 1, b2, "port seed 命名空间不得污染 __bucket_id__ 序列");
		} finally {
			master.close();
		}
	}
}
