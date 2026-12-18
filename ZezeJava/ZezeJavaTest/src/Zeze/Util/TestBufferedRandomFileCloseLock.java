package Zeze.Util;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.FutureTask;
import org.junit.jupiter.api.io.TempDir;
import java.util.concurrent.TimeUnit;
import Zeze.Util.BufferedRandomFile;
import harness.Fast;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

/**
 * FND7-48回归：BufferedRandomFile的公开方法（getPosition/seek/read/readLine）都以
 * lock()/unlock()串行化，唯独close()直接关RandomAccessFile——并发close与持锁读
 * 竞争，读线程的channel.read抛ClosedChannelException且buffer未消费数据静默作废。
 * 修复：close()同样持自身锁。
 * 测试钉住可观察契约：对象锁被占用期间close()不得完成（必须先获取锁），
 * 释放锁后close正常完成。确定性：ReentrantLock被他人持有时close必然阻塞。
 */
@Fast
public class TestBufferedRandomFileCloseLock {

	@Test
	public void testCloseWaitsForLock(@TempDir Path dir) throws Exception {
		var file = dir.resolve("input.txt");
		Files.writeString(file, "line1\nline2\n", StandardCharsets.UTF_8);
		try (var f = new BufferedRandomFile(file.toFile(), StandardCharsets.UTF_8)) {
			Assertions.assertEquals("line1", f.readLine()); // 正常路径

			var closed = new FutureTask<Void>(() -> {
				f.close();
				return null;
			});
			f.lock();
			try {
				var closer = Thread.ofPlatform().daemon().start(closed);
				long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
				while (!closed.isDone() && !f.hasQueuedThread(closer) && System.nanoTime() < deadline)
					Thread.sleep(1);
				if (closed.isDone())
					closed.get();
				Assertions.assertTrue(f.hasQueuedThread(closer), "close must queue behind current reader");
			} finally {
				f.unlock();
			}
			closed.get(5, TimeUnit.SECONDS);
		}
	}
}
