package Zeze.Dbh2.Master;

import harness.Extra;
import java.nio.file.Path;
import org.junit.jupiter.api.io.TempDir;
import Zeze.Util.RocksDatabase;
import static org.mockito.Mockito.*;
import Zeze.Builtin.Dbh2.Master.BClearInUse;
import Zeze.Builtin.Dbh2.Master.BGetDataWithVersion;
import Zeze.Builtin.Dbh2.Master.BSaveDataWithSameVersion;
import Zeze.Builtin.Dbh2.Master.BSetInUse;
import Zeze.Builtin.Dbh2.Master.ClearInUse;
import Zeze.Builtin.Dbh2.Master.GetDataWithVersion;
import Zeze.Builtin.Dbh2.Master.SaveDataWithSameVersion;
import Zeze.Builtin.Dbh2.Master.SetInUse;
import Zeze.IModule;
import Zeze.Net.Binary;
import harness.Fast;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

/**
 * FND19 GA-C06回归：SetInUse/ClearInUse/SaveDataWithSameVersion的eSuccess必须在
 * trans.commit()之后置位（预置在前时commit抛出会让finally向客户端发送假成功，
 * 破坏CAS与单实例护栏契约）。
 * 保留真实 Rocks 成功路径；另在事务 commit 入口注入失败，观察 SendResult 的实际结果码。
 * （放本包以直接调用protected的Process*Request。）
 */
@Fast
@Extra
public class TestMasterGlobalDataSuccessAfterCommit {
	@Test
	void emptyVersionKeySurvivesInstanceCleanupAndRestart(@TempDir Path home) throws Exception {
		var master = new Master(home.toString(), new Zeze.Config());
		var value = new Binary(new byte[]{42});
		try {
			var write = new SaveDataWithSameVersion();
			write.Argument.setKey(Binary.Empty);
			write.Argument.setData(value);
			write.Argument.setVersion(7);
			Assertions.assertEquals(0, master.ProcessSaveDataWithSameVersionRequest(write));
			var clear = new ClearInUse();
			clear.Argument.setLocalId(123);
			Assertions.assertEquals(0, master.ProcessClearInUseRequest(clear));
			var set = new SetInUse();
			set.Argument.setLocalId(7);
			set.Argument.setGlobal("group");
			Assertions.assertEquals(0, master.ProcessSetInUseRequest(set));
		} finally {
			master.close();
		}
		master = new Master(home.toString(), new Zeze.Config());
		try {
			var clear = new ClearInUse();
			clear.Argument.setLocalId(7);
			Assertions.assertEquals(0, master.ProcessClearInUseRequest(clear));
			var read = new GetDataWithVersion();
			read.Argument.setKey(Binary.Empty);
			Assertions.assertEquals(0, master.ProcessGetDataWithVersionRequest(read));
			Assertions.assertEquals(value, read.Result.getData());
			Assertions.assertEquals(7, read.Result.getVersion());
		} finally {
			master.close();
		}
	}

	@Test
	void upgradesRegisteredLegacyGlobalWithoutExposingItAsVersionData(@TempDir Path home) throws Exception {
		try (var db = new RocksDatabase(home.resolve(Master.MasterDbName).toString(),
				RocksDatabase.DbType.eOptimisticTransactionDb)) {
			var key = Zeze.Serialize.ByteBuffer.Allocate();
			key.WriteInt(7);
			db.getOrAddTable("instance").put(key.Copy(), new byte[0]);
			db.getOrAddTable("data").put(new byte[0], new byte[]{'g'});
		}
		var master = new Master(home.toString(), new Zeze.Config());
		try {
			var other = new SetInUse();
			other.Argument.setLocalId(8);
			other.Argument.setGlobal("other");
			Assertions.assertEquals(BSetInUse.eGlobalNotSame, IModule.getErrorCode(master.ProcessSetInUseRequest(other)));
			Assertions.assertEquals(BGetDataWithVersion.eDataNotExists,
					IModule.getErrorCode(master.ProcessGetDataWithVersionRequest(new GetDataWithVersion())));
			var same = new SetInUse();
			same.Argument.setLocalId(8);
			same.Argument.setGlobal("g");
			Assertions.assertEquals(0, master.ProcessSetInUseRequest(same));
		} finally {
			master.close();
		}
	}
	private static void failReply(Master master, Zeze.Net.Rpc<?, ?> request,
			org.junit.jupiter.api.function.Executable invoke) {
		var socket = mock(Zeze.Net.AsyncSocket.class);
		request.setSender(socket);
		var failure = new IllegalStateException("send failure");
		when(socket.Send(request)).thenAnswer(call -> {
			var lockField = Master.class.getDeclaredField("stateLock");
			lockField.setAccessible(true);
			Assertions.assertFalse(((java.util.concurrent.locks.ReentrantLock)lockField.get(master)).isHeldByCurrentThread());
			throw failure;
		});
		Assertions.assertSame(failure, Assertions.assertThrows(IllegalStateException.class, invoke));
	}

	@Test
	void releasesMasterBeforeSendingWriteReplies(@TempDir Path home) throws Exception {
		var master = new Master(home.toString(), new Zeze.Config());
		try {
			var set = new SetInUse();
			set.Argument.setLocalId(7);
			failReply(master, set, () -> master.ProcessSetInUseRequest(set));
			var clear = new ClearInUse();
			clear.Argument.setLocalId(7);
			failReply(master, clear, () -> master.ProcessClearInUseRequest(clear));
			var save = new SaveDataWithSameVersion();
			save.Argument.setKey(new Binary(new byte[]{1}));
			failReply(master, save, () -> master.ProcessSaveDataWithSameVersionRequest(save));
			var read = new GetDataWithVersion();
			read.Argument.setKey(save.Argument.getKey());
			Assertions.assertEquals(0, master.ProcessGetDataWithVersionRequest(read));
		} finally {
			master.close();
		}
	}
	private static void assertBeginFailure(Zeze.Net.Rpc<?, ?> request, int expected,
			org.junit.jupiter.api.function.Executable invoke) {
		var socket = mock(Zeze.Net.AsyncSocket.class);
		request.setSender(socket);
		var replies = new java.util.ArrayList<Integer>();
		when(socket.Send(request)).thenAnswer(call -> {
			replies.add(IModule.getErrorCode(request.getResultCode()));
			return true;
		});
		Assertions.assertThrows(IllegalStateException.class, invoke);
		Assertions.assertEquals(java.util.List.of(expected), replies);
		Assertions.assertFalse(request.trySendResultCode(-1));
	}

	@Test
	void beginFailureNeverRepliesSuccess(@TempDir Path home) throws Exception {
		var master = new Master(home.toString(), new Zeze.Config());
		var field = Master.class.getDeclaredField("masterDb");
		field.setAccessible(true);
		var real = field.get(master);
		try {
			var unavailable = mock(RocksDatabase.class);
			when(unavailable.beginOptimisticTransaction(RocksDatabase.getSyncWriteOptions()))
					.thenThrow(new IllegalStateException("begin failure"));
			field.set(master, unavailable);
			var set = new SetInUse();
			assertBeginFailure(set, BSetInUse.eDefaultError, () -> master.ProcessSetInUseRequest(set));
			var clear = new ClearInUse();
			assertBeginFailure(clear, BClearInUse.eDefaultError, () -> master.ProcessClearInUseRequest(clear));
			var save = new SaveDataWithSameVersion();
			assertBeginFailure(save, BSaveDataWithSameVersion.eDefaultError,
					() -> master.ProcessSaveDataWithSameVersionRequest(save));
		} finally {
			field.set(master, real);
			master.close();
		}
	}

	// 仅替换产生事务的数据库引用，现有表和校验读取仍走真实 Rocks。同步提交入口即观测点。
	private static void rejectCommit(Master master, Zeze.Net.Rpc<?, ?> request, int success,
			org.junit.jupiter.api.function.Executable invoke) throws Exception {
		var field = Master.class.getDeclaredField("masterDb");
		field.setAccessible(true);
		var original = field.get(master);
		var db = mock(RocksDatabase.class);
		var txn = mock(org.rocksdb.Transaction.class);
		when(db.beginOptimisticTransaction(RocksDatabase.getSyncWriteOptions())).thenReturn(txn);
		var replies = new java.util.ArrayList<Long>();
		doAnswer(call -> {
			replies.add(request.getResultCode());
			return null;
		}).when(request).SendResult(nullable(Binary.class));
		var failed = new org.rocksdb.RocksDBException("commit injection");
		doAnswer(call -> {
			Assertions.assertTrue(replies.isEmpty(), "premature reply");
			Assertions.assertNotEquals(success, IModule.getErrorCode(request.getResultCode()));
			throw failed;
		}).when(txn).commit();
		field.set(master, db);
		try {
			Assertions.assertSame(failed, Assertions.assertThrows(org.rocksdb.RocksDBException.class, invoke));
			Assertions.assertEquals(1, replies.size());
			Assertions.assertNotEquals(success, IModule.getErrorCode(replies.get(0)));
		} finally {
			field.set(master, original);
		}
	}

	@Test
	public void testSaveDataWithSameVersion(@TempDir Path home) throws Exception {
		var master = new Master(home.toString(), new Zeze.Config());
		try {
			var key = new Binary(new byte[]{1});

			// 首次插入：version以参数值落盘。
			var insert = new SaveDataWithSameVersion();
			insert.Argument.setKey(key);
			insert.Argument.setData(new Binary(new byte[]{1}));
			insert.Argument.setVersion(0);
			Assertions.assertEquals(0, master.ProcessSaveDataWithSameVersionRequest(insert));
			Assertions.assertEquals(BSaveDataWithSameVersion.eSuccess, IModule.getErrorCode(insert.getResultCode()));
			Assertions.assertEquals(0, insert.Result.getVersion());

			// CAS成功：版本+1。
			var update = new SaveDataWithSameVersion();
			update.Argument.setKey(key);
			update.Argument.setData(new Binary(new byte[]{2}));
			update.Argument.setVersion(0);
			Assertions.assertEquals(0, master.ProcessSaveDataWithSameVersionRequest(update));
			Assertions.assertEquals(BSaveDataWithSameVersion.eSuccess, IModule.getErrorCode(update.getResultCode()));
			Assertions.assertEquals(1, update.Result.getVersion());

			// 过期版本被拒绝：数据不变。
			// （直接调用不经派发层，handler返回值不会写入resultCode，断言用返回值；
			// 成功路径的eSuccess是显式预置，resultCode断言有效。）
			var stale = new SaveDataWithSameVersion();
			stale.Argument.setKey(key);
			stale.Argument.setData(new Binary(new byte[]{3}));
			stale.Argument.setVersion(0);
			var staleRc = master.ProcessSaveDataWithSameVersionRequest(stale);
			Assertions.assertEquals(BSaveDataWithSameVersion.eVersionMismatch, IModule.getErrorCode(staleRc));

			var rejected = spy(new SaveDataWithSameVersion());
			rejected.Argument.setKey(key);
			rejected.Argument.setData(new Binary(new byte[]{4}));
			rejected.Argument.setVersion(1);
			rejectCommit(master, rejected, BSaveDataWithSameVersion.eSuccess,
					() -> master.ProcessSaveDataWithSameVersionRequest(rejected));

			// 数据未被 stale 或失败提交覆盖。
			var get = new GetDataWithVersion();
			get.Argument.setKey(key);
			Assertions.assertEquals(0, master.ProcessGetDataWithVersionRequest(get));
			Assertions.assertEquals(1, get.Result.getVersion());
			Assertions.assertEquals(new Binary(new byte[]{2}), get.Result.getData());
		} finally {
			master.close();
		}
	}

	@Test
	public void testSetAndClearInUse(@TempDir Path home) throws Exception {
		var master = new Master(home.toString(), new Zeze.Config());
		try {
			var failedSet = spy(new SetInUse());
			failedSet.Argument.setLocalId(7);
			failedSet.Argument.setGlobal("g");
			rejectCommit(master, failedSet, BSetInUse.eSuccess, () -> master.ProcessSetInUseRequest(failedSet));
			var set = new SetInUse();
			set.Argument.setLocalId(7);
			set.Argument.setGlobal("g");
			Assertions.assertEquals(0, master.ProcessSetInUseRequest(set));
			Assertions.assertEquals(BSetInUse.eSuccess, IModule.getErrorCode(set.getResultCode()));

			var failedClear = spy(new ClearInUse());
			failedClear.Argument.setLocalId(7);
			failedClear.Argument.setGlobal("g");
			rejectCommit(master, failedClear, BClearInUse.eSuccess, () -> master.ProcessClearInUseRequest(failedClear));

			// 重复localId被拒（单实例护栏）。返回值断言（同上，不经派发层）。
			var dup = new SetInUse();
			dup.Argument.setLocalId(7);
			dup.Argument.setGlobal("g");
			var dupRc = master.ProcessSetInUseRequest(dup);
			Assertions.assertEquals(BSetInUse.eInstanceAlreadyExists, IModule.getErrorCode(dupRc));

			// clear后可重新set。
			var clear = new ClearInUse();
			clear.Argument.setLocalId(7);
			clear.Argument.setGlobal("g");
			Assertions.assertEquals(0, master.ProcessClearInUseRequest(clear));
			Assertions.assertEquals(BClearInUse.eSuccess, IModule.getErrorCode(clear.getResultCode()));

			var again = new SetInUse();
			again.Argument.setLocalId(7);
			again.Argument.setGlobal("g");
			Assertions.assertEquals(0, master.ProcessSetInUseRequest(again));
			Assertions.assertEquals(BSetInUse.eSuccess, IModule.getErrorCode(again.getResultCode()));
		} finally {
			master.close();
		}
	}
}
