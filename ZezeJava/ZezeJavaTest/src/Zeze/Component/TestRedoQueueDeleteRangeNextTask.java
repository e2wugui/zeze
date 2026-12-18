package Zeze.Component;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import Zeze.Builtin.RedoQueue.BTaskId;
import Zeze.Component.RedoQueue;
import Zeze.Config;
import Zeze.Serialize.ByteBuffer;
import Zeze.Util.RocksDatabase;
import harness.Fast;
import org.junit.jupiter.api.Test;

/**
 * kimi-audit01 C-12 回归：deleteDoneTasks把"未截断的填充数组"传给deleteRange，
 * 误删下一个待发送任务。
 * 任务key是WriteLong变长编码（首字节带长度前缀，1字节的id只有1字节），add()落盘按
 * WriteIndex截断；而deleteDoneTasks传的是Allocate(8)的整个后备数组：enc(N+1)恰是
 * end.Bytes的真前缀，字节序下排在前⇒任务N+1落入[enc(0)填充, enc(N+1)填充)被一并删除。
 * 触发面：重启时队列有积压，start()恢复水位后立即deleteDoneTasks()——积压的第一个
 * 待发任务被抹掉，泵读key(N+1)命中hole fatal停摆。
 * 测试：构造"水位已持久化但任务行未删（崩溃窗口残留）+积压"的落盘状态，重启触发
 * deleteDoneTasks，断言水位之下的行被清、水位的下一跳任务仍在（修复前：下一跳被误删）。
 */
@Fast
public class TestRedoQueueDeleteRangeNextTask {

	@Test
	public void testRestartBacklogKeepsNextPendingTaskSingleByteKey(@org.junit.jupiter.api.io.TempDir Path dir)
			throws Exception {
		checkBoundary(dir, 1);
	}

	@Test
	public void testRestartBacklogKeepsNextPendingTaskTwoByteKey(@org.junit.jupiter.api.io.TempDir Path dir)
			throws Exception {
		checkBoundary(dir, 100);
	}

	private static void checkBoundary(Path dir, long done) throws Exception {
		var config = new Config();
		config.setServiceManager("disable");
		var queue = new RedoQueue(dir.resolve("queue").toString(), config);
		try {
			queue.start();
			for (int i = 0; i <= done; i++)
				queue.add(1, new BTaskId());
			writeWatermark(queue, done);
			assertTrue(hasTaskRow(queue, done));
			assertTrue(hasTaskRow(queue, done + 1));
			queue.stop();
			queue.start();
			assertFalse(hasTaskRow(queue, done), "应清理已完成任务 " + done);
			assertTrue(hasTaskRow(queue, done + 1), "不得误删下一跳 " + (done + 1));
		} finally {
			queue.stop();
		}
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

	/** 按生产路径的截断key读行，判定任务行是否存在。 */
	private static boolean hasTaskRow(RedoQueue queue, long taskId) throws Exception {
		var tableField = RedoQueue.class.getDeclaredField("tableTaskQueue");
		tableField.setAccessible(true);
		var table = (RocksDatabase.Table)tableField.get(queue);
		var key = ByteBuffer.Allocate(9);
		key.WriteLong(taskId);
		return null != table.get(key.Bytes, 0, key.WriteIndex);
	}
}
