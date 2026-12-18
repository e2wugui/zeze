package Zeze.Util;
import harness.Fast;
import org.junit.jupiter.api.Test;

import org.junit.jupiter.api.Assertions;
import Zeze.Util.PersistentAtomicLong;
import Zeze.Util.Task;
import Zeze.Util.TaskSpec;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;

@Fast
public class TestPersistentAtomicLong {
	private final ArrayList<String> names = new ArrayList<>();

	private String newName() throws Exception {
		// PAL 会替换冒号，Windows 盘符不能出现在计数器名称中。
		var name = Files.createTempDirectory(Path.of("."), "pal-").resolve("counter").toString();
		names.add(name);
		return name;
	}

	@AfterEach
	public void releaseFiles() throws Exception {
		for (var name : names) {
			PalTestFiles.closePal(name);
			Files.deleteIfExists(Path.of(name + ".zeze.pal"));
			Files.deleteIfExists(Path.of(name).getParent());
		}
	}

	@Test
	public void testConcurrent() throws Exception {
		Task.tryInitThreadPool();

		var name = newName();
		var p1 = PersistentAtomicLong.getOrAdd(name);
		var p2 = PersistentAtomicLong.getOrAdd(name);
		var jobs = new ArrayList<Future<?>>();
		jobs.add(TaskSpec.ofAction(() -> allocate(p1)).name("Alloc1").submitNow());
		jobs.add(TaskSpec.ofAction(() -> allocate(p2)).name("Alloc2").submitNow());
		for (var job : jobs)
			job.get(10, TimeUnit.SECONDS);
		Assertions.assertEquals(2000, allocs.size());
	}

	final ConcurrentHashMap<Long, Long> allocs = new ConcurrentHashMap<>();

	private void allocate(PersistentAtomicLong counter) {
		for (int i = 0; i < 1000; ++i) {
			var n = counter.next();
			Assertions.assertNull(allocs.put(n, n), "duplicate id=" + n);
		}
	}

	@Test
	public void testNextCountNotExceedAllocatedEnd() throws Exception {
		Task.tryInitThreadPool();

		var name = newName();
		var path = Path.of(name + ".zeze.pal");
		Files.writeString(path, "100");
		var pal = PersistentAtomicLong.getOrAdd(name);
		Assertions.assertEquals(101, pal.next());
		var end = Long.parseLong(Files.readString(path).trim());
		// 真实消耗至旧水位前2个号，再请求整批5个号，避免耦合内存字段布局。
		Assertions.assertEquals(end - 2, pal.next((int)(end - 103)));
		var returned = pal.next(5);
		var endAfter = Long.parseLong(Files.readString(path).trim());
		Assertions.assertEquals(end + 3, returned);
		Assertions.assertTrue(returned <= endAfter, "整个号段必须位于已持久化水位以内");
		Assertions.assertEquals(returned + 1, pal.next());
	}

	@Test
	public void testOldFormatMigrateToFixedWidth() throws Exception {
		var name = newName();
		var path = Path.of(name + ".zeze.pal");
		Files.writeString(path, "12345"); // 旧格式：变长数字，无补齐

		var pal = PersistentAtomicLong.getOrAdd(name);
		var n = pal.next();
		Assertions.assertEquals(12346, n, "旧水位12345之上继续发号，不得重发");

		var bytes = Files.readAllBytes(path);
		Assertions.assertEquals(20, bytes.length, "迁移后必须定宽20字节，之后写入不再改变文件长度");
		var watermark = Long.parseLong(new String(bytes).trim());
		Assertions.assertTrue(watermark >= 12345 + 16, "定宽内容必须>=旧值+最小分配量: " + watermark);
	}

	@Test
	public void testReadCompatStates() throws Exception {
		// 旧格式（变长数字）
		Assertions.assertEquals(12345, watermarkOf("12345"));
		// 新格式（右对齐空格补齐到20字节）
		Assertions.assertEquals(12345, watermarkOf("               12345"));
		// 迁移中间态：旧值+任意截断点的已追加空格，解析值必须仍是完整旧值
		Assertions.assertEquals(12345, watermarkOf("12345   "));
		Assertions.assertEquals(12345, watermarkOf("12345" + " ".repeat(15)));
		// 新文件定宽写未完成的纯空格前缀 / 空文件，解析为0
		Assertions.assertEquals(0, watermarkOf("     "));
		Assertions.assertEquals(0, watermarkOf(""));
	}

	/**
	 * 写入给定文件内容，构造PAL读一次，返回解析出的水位（watermark+1 == first next()）。
	 * 模拟重启后各种磁盘状态下的读取语义。
	 */
	private long watermarkOf(String content) throws Exception {
		var name = newName();
		var path = Path.of(name + ".zeze.pal");
		Files.writeString(path, content);
		return PersistentAtomicLong.getOrAdd(name).next() - 1;
	}
}
