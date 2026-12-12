package Zeze.Component;

import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;
import Zeze.Application;
import Zeze.Builtin.RedoQueue.RunTask;
import Zeze.Config;
import Zeze.Net.Acceptor;
import Zeze.Net.Connector;
import Zeze.Net.Service;
import Zeze.Net.ServiceConf;
import Zeze.Serialize.ByteBuffer;
import Zeze.Transaction.DispatchMode;
import Zeze.Transaction.EmptyBean;
import Zeze.Transaction.Transaction;
import Zeze.Transaction.TransactionLevel;
import Zeze.Util.RocksDatabase;
import Zeze.Util.Task;
import harness.DualStackPortAllocator;
import harness.Fast;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.rocksdb.ColumnFamilyHandle;
import org.rocksdb.RocksDB;
import org.rocksdb.RocksDBException;
import org.rocksdb.WriteOptions;
import static org.junit.jupiter.api.Assertions.*;

@Fast
public class TestRedoQueueCompletionPersistence {
	@TempDir
	Path directory;

	@ParameterizedTest
	@ValueSource(booleans = {false, true})
	void nativeClientPersistsRepliesAndDrainsQueue(boolean disconnect) throws Exception {
		Task.tryInitThreadPool();
		var port = DualStackPortAllocator.probe(InetAddress.getByName("127.0.0.1"));
		var config = TakeoverTestEnv.newConf("off", 60_000, 60_000);
		var service = new ServiceConf();
		service.addAcceptor(new Acceptor(port, "127.0.0.1"));
		config.getServiceConfMap().put("RedoQueueServer", service);
		var app = new Application("RedoQueueCompletion", config);
		var server = new RedoQueueServer(app);
		var queue = new RedoQueue(directory.resolve("queue").toString(), new Config());
		var connector = new Connector("127.0.0.1", port);
		queue.getConfig().addConnector(connector);
		var applied = new CopyOnWriteArrayList<Integer>();
		var committed = new CountDownLatch(2);
		for (int type : List.of(1, 2)) {
			server.register(queue.getName(), type, param -> {
				Transaction.whileCommit(() -> {
					applied.add(type);
					if (disconnect && type == 1) {
						// 在服务端提交后、发送应答前断开，客户端重投须按服务端水位继续。
						var socket = connector.getSocket();
						assertNotNull(socket);
						socket.close();
					}
					committed.countDown();
				});
				return true;
			});
		}
		try {
			app.start();
			server.start();
			queue.start();
			connector.WaitReady();
			queue.add(1, EmptyBean.instance);
			queue.add(2, EmptyBean.instance);
			assertTrue(committed.await(20, TimeUnit.SECONDS), () -> "已提交任务 " + applied);
			assertEquals(List.of(1, 2), applied);
			awaitCompletion(queue);
			var factory = queue.findProtocolFactoryHandle(RunTask.TypeId_);
			assertNotNull(factory);
			assertEquals(TransactionLevel.None, factory.Level);
			assertEquals(DispatchMode.Normal, factory.Mode);
			queue.stop();
			try (var db = new RocksDatabase(queue.getName())) {
				var value = db.getOrAddTable("FamilyLastDoneTaskId").get("LastDoneTaskId".getBytes(StandardCharsets.UTF_8));
				assertNotNull(value);
				assertEquals(2, ByteBuffer.Wrap(value).ReadLong());
				try (var tasks = db.getOrAddTable("FamilyTaskQueue").iterator()) {
					tasks.seekToFirst();
					assertFalse(RocksDatabase.isValidOrThrow(tasks));
				}
			}
			queue.start();
			assertSame(factory, queue.findProtocolFactoryHandle(RunTask.TypeId_));
		} finally {
			queue.stop();
			server.stop();
			app.stop();
			server.UnRegister();
		}
	}

	private static void awaitCompletion(RedoQueue queue) throws Exception {
		var done = field("lastDoneTaskId");
		var deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
		do {
			queue.lock();
			try {
				if (done.getLong(queue) == 2) {
					assertNull(field("pending").get(queue));
					return;
				}
			} finally {
				queue.unlock();
			}
			LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(1));
		} while (System.nanoTime() < deadline);
		fail("客户端未确认第二个任务");
	}

	@Test
	void rejectsIncompleteFactoryBeforeOpeningDatabase() throws Exception {
		var queue = new RedoQueue(directory.resolve("incomplete").toString(), new Config());
		queue.AddFactoryHandle(RunTask.TypeId_, new Service.ProtocolFactoryHandle<>(RunTask.class, RunTask.TypeId_));
		try {
			assertThrows(IllegalStateException.class, queue::start);
			assertNull(field("db").get(queue));
		} finally {
			queue.stop();
		}
	}

	@Test
	void keepsPreconfiguredRunTaskFactory() throws Exception {
		var queue = new RedoQueue(directory.resolve("configured").toString(), new Config());
		var factory = new Service.ProtocolFactoryHandle<>(RunTask::new, null, TransactionLevel.None);
		queue.AddFactoryHandle(RunTask.TypeId_, factory);
		try {
			queue.start();
			assertSame(factory, queue.findProtocolFactoryHandle(RunTask.TypeId_));
		} finally {
			queue.stop();
		}
	}

	// 只在本测试持锁的回包处理期间替换native调用边界，其他资源仍由真实RocksDatabase持有。
	private static final class FailingRocks extends RocksDB {
		final RocksDB delegate;
		final boolean failPut;

		FailingRocks(RocksDB delegate, boolean failPut) {
			super(delegate.getNativeHandle());
			this.delegate = delegate;
			this.failPut = failPut;
		}

		void releaseBorrowedHandle() {
			disOwnNativeHandle();
		}

		@Override
		public void put(ColumnFamilyHandle cf, WriteOptions options, byte[] key, int keyOff, int keyLen,
				byte[] value, int valueOff, int valueLen) throws RocksDBException {
			if (failPut)
				throw new RocksDBException("completion put failed");
			delegate.put(cf, options, key, keyOff, keyLen, value, valueOff, valueLen);
		}

		@Override
		public void deleteRange(ColumnFamilyHandle cf, WriteOptions options, byte[] begin, byte[] end)
				throws RocksDBException {
			throw new RocksDBException("completion delete failed");
		}
	}

	@Test
	void failedWatermarkWriteRetainsProgressAndRetry() throws Exception {
		checkFailure(true);
	}

	@Test
	void failedTaskDeletionRetainsProgressAndRetry() throws Exception {
		checkFailure(false);
	}

	private void checkFailure(boolean failPut) throws Exception {
		Task.tryInitThreadPool();
		var queue = new RedoQueue(directory.resolve("queue").toString(), new Config());
		try {
			queue.start();
			queue.add(1, EmptyBean.instance);
			var rpc = new RunTask();
			rpc.Argument.setTaskId(1);
			rpc.Result.setTaskId(1);
			field("pending").set(queue, rpc);
			var db = (RocksDatabase)field("db").get(queue);
			var nativeField = RocksDatabase.class.getDeclaredField("rocksDb");
			nativeField.setAccessible(true);
			var original = db.getRocksDb();
			var failing = new FailingRocks(original, failPut);
			var callback = RedoQueue.class.getDeclaredMethod("processRunTaskResult", Zeze.Net.Rpc.class);
			callback.setAccessible(true);
			nativeField.set(db, failing);
			try {
				var thrown = assertThrows(InvocationTargetException.class, () -> callback.invoke(queue, rpc));
				assertInstanceOf(RocksDBException.class, thrown.getCause());
			} finally {
				nativeField.set(db, original);
				failing.releaseBorrowedHandle();
			}
			assertEquals(0L, field("lastDoneTaskId").getLong(queue), "失败不能发布未完整持久化的完成状态");
			assertNotNull(field("retryTask").get(queue), "pending清除后必须留有推进驱动");
			// 恢复I/O后同一任务的幂等成功应答推进水位、清除队列正文。
			field("pending").set(queue, rpc);
			assertEquals(0L, callback.invoke(queue, rpc));
			assertEquals(1L, field("lastDoneTaskId").getLong(queue));
			var key = ByteBuffer.Allocate();
			key.WriteLong(1);
			assertNull(((RocksDatabase.Table)field("tableTaskQueue").get(queue))
					.get(key.Bytes, 0, key.WriteIndex));
		} finally {
			queue.stop();
		}
	}

	private static Field field(String name) throws Exception {
		var field = RedoQueue.class.getDeclaredField(name);
		field.setAccessible(true);
		return field;
	}
}
