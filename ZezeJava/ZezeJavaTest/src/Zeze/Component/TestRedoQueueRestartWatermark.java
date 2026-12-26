package Zeze.Component;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import Zeze.Builtin.RedoQueue.BQueueTask;
import Zeze.Builtin.RedoQueue.BTaskId;
import Zeze.Config;
import Zeze.Net.Connector;
import Zeze.Serialize.ByteBuffer;
import Zeze.Util.RocksDatabase;
import harness.Fast;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * CP1-F1 回归（P0）：排空队列重启后水位回绕。
 * 队列排空时tableTaskQueue已无条目，重启后lastTaskId从空表恢复为0，而lastDoneTaskId=N
 * （水位表独立持久化）——泵条件lastDoneTaskId&lt;lastTaskId永假，新增任务被静默丢弃；
 * 且新任务从id=1重新分配，落入水位之下的已删区间（下一次水位推进会连带误删）。
 * 修复：start()以水位为下界钳制lastTaskId。
 * 测试：构造"任务1已完成、队列已排空"的落盘状态（水位=1且任务行已删），重启后
 * 断言lastTaskId钳制到1，新增任务分配id=2（修复前：lastTaskId=0、新任务id=1）。
 */
@Fast
public class TestRedoQueueRestartWatermark {
	@Test
	public void retryAfterTailReadFailurePreservesPendingTask(@TempDir Path dir) throws Exception {
		var name = dir.resolve("queue").toString();
		var original = new RedoQueue(name, new Config());
		try {
			original.start();
			original.add(11, new BTaskId());
		} finally {
			original.stop();
		}
		byte[] truncated = {0x7f}; // 排在任务 1 之后的截断变长键
		try (var db = new RocksDatabase(name)) {
			db.getOrAddTable("FamilyTaskQueue").put(truncated, new byte[0]);
		}
		var queue = new RedoQueue(name, new Config());
		try {
			var error = assertThrows(IllegalStateException.class, queue::start);
			assertTrue(error.getMessage().contains("ensureRead"));
			assertThrows(IllegalStateException.class, () -> queue.add(22, new BTaskId()));
			try (var db = new RocksDatabase(name)) {
				db.getOrAddTable("FamilyTaskQueue").delete(truncated);
			}
			queue.start();
			queue.add(22, new BTaskId());
		} finally {
			queue.stop();
		}
		try (var db = new RocksDatabase(name)) {
			var table = db.getOrAddTable("FamilyTaskQueue");
			assertTask(table, 1, 11);
			assertTask(table, 2, 22);
		}
	}

	private static void assertTask(RocksDatabase.Table table, long id, int type) throws Exception {
		var key = ByteBuffer.Allocate(9);
		key.WriteLong(id);
		var task = new BQueueTask();
		task.decode(ByteBuffer.Wrap(table.get(key.Copy())));
		assertEquals(id, task.getTaskId());
		assertEquals(type, task.getTaskType());
	}

	@Test
	public void retryAfterConnectorFailureRestartsService(@TempDir Path dir) throws Exception {
		var queue = new RedoQueue(dir.resolve("queue").toString(), new Config());
		var connector = new Connector("localhost", 0) {
			int starts;
			int stops;

			@Override
			public void start() {
				if (++starts == 1)
					throw new IllegalStateException("connector failed");
			}

			@Override
			public void stop() {
				stops++;
			}
		};
		queue.getConfig().addConnector(connector);
		try {
			assertEquals("connector failed", assertThrows(IllegalStateException.class, queue::start).getMessage());
			assertEquals(1, connector.stops);
			assertThrows(IllegalStateException.class, () -> queue.add(11, new BTaskId()));
			queue.start();
			assertEquals(2, connector.starts);
			queue.add(11, new BTaskId());
			assertEquals(1, maxTaskKey(queue));
		} finally {
			queue.stop();
		}
	}

	@Test
	public void testDrainedQueueRestartClampsLastTaskIdToWatermark(@TempDir Path dir) throws Exception {
		var queueName = dir.resolve("queue").toString(); // 唯一rocksdb目录
		var config = new Config();
		config.setServiceManager("disable");
		var queue = new RedoQueue(queueName, config);
		try {
			queue.start();
			queue.add(1, new BTaskId()); // taskId=1落盘（无socket，泵发送前返回，任务留存）

			// 构造排空态：任务1已完成（水位推进到1）且deleteDoneTasks已清任务行。
			writeWatermark(queue, 1L);
			deleteTaskKey(queue, 1L);

			assertEquals(0L, maxTaskKey(queue), "任务队列必须已排空");
			queue.stop();
			// 同一个对象的 lastTaskId 会残留为 1，即使删除水位钳制也可能通过。
			queue = new RedoQueue(queueName, new Config());
			queue.start();
			assertEquals(1L, fieldOf(queue, "lastDoneTaskId"));

			// 新增任务必须从id=2继续：修复前id=1落回水位之下的已删区间（会被下一次
			// deleteDoneTasks连带误删），且泵条件(1<0)永假、任务永不发送
			queue.add(1, new BTaskId());
			assertEquals(2L, maxTaskKey(queue), "排空重启后新增任务必须分配到水位之上的新id");
		} finally {
			queue.stop();
		}
	}

	private static long fieldOf(RedoQueue queue, String name) throws Exception {
		var field = RedoQueue.class.getDeclaredField(name);
		field.setAccessible(true);
		return field.getLong(queue);
	}

	/** 写水位表：模拟processRunTaskResult成功路径的tableLastDoneTaskId.put。 */
	private static void writeWatermark(RedoQueue queue, long taskId) throws Exception {
		var tableField = RedoQueue.class.getDeclaredField("tableLastDoneTaskId");
		tableField.setAccessible(true);
		var table = (RocksDatabase.Table)tableField.get(queue);
		var keyField = RedoQueue.class.getDeclaredField("lastDoneTaskIdKey");
		keyField.setAccessible(true);
		var key = (byte[])keyField.get(queue);
		var value = ByteBuffer.Allocate(9);
		value.WriteLong(taskId);
		table.put(key, 0, key.length, value.Bytes, 0, value.WriteIndex);
	}

	private static void deleteTaskKey(RedoQueue queue, long taskId) throws Exception {
		var tableField = RedoQueue.class.getDeclaredField("tableTaskQueue");
		tableField.setAccessible(true);
		var table = (RocksDatabase.Table)tableField.get(queue);
		var key = ByteBuffer.Allocate(9);
		key.WriteLong(taskId);
		table.delete(key.Bytes, 0, key.WriteIndex);
	}

	private static long maxTaskKey(RedoQueue queue) throws Exception {
		var tableField = RedoQueue.class.getDeclaredField("tableTaskQueue");
		tableField.setAccessible(true);
		var table = (RocksDatabase.Table)tableField.get(queue);
		try (var it = table.iterator()) {
			it.seekToLast();
			if (!it.isValid())
				return 0;
			return ByteBuffer.Wrap(it.key()).ReadLong();
		}
	}
}
