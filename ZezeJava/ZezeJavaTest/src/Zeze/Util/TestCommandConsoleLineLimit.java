package Zeze.Util;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import Zeze.Util.CommandConsole;
import harness.Fast;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

/**
 * FND7-50回归：控制台行协议按'\n'分帧，未终结行在CommandConsole行缓冲中无界累积——
 * CommandConsoleService.OnSocketProcessInputBuffer总是整块消费（ReadIndex=WriteIndex），
 * TcpSocket.processReceive的残留上限检查永不触发，单条无鉴权连接发送无换行字节流
 * 即可把进程堆耗尽（OOM）。修复：消费完整行后检查残留行缓冲长度，超上限抛
 * IllegalStateException（沿输入处理链关闭连接），且抛错前清空行缓冲。
 */
@Fast
public class TestCommandConsoleLineLimit {

	@Test
	public void testCompleteLinesDoNotAccumulate() {
		var received = new ArrayList<String>();
		var cc = new CommandConsole();
		cc.register("ok", (sender, args) -> received.add(String.join(" ", args)));
		var limit = CommandConsole.MAX_LINE_BUFFER_SIZE;
		// 单次输入总量远超上限，但每行都有换行终结：残留始终为0，不得误杀
		var line = "ok x\n";
		int lines = limit / line.length() + 10;
		Assertions.assertDoesNotThrow(() -> cc.input(null, line.repeat(lines)));
		Assertions.assertEquals(lines, received.size());
	}

	@Test
	public void testConsoleUsableAfterOverflow() {
		var received = new ArrayList<String>();
		var cc = new CommandConsole();
		int limit = CommandConsole.MAX_LINE_BUFFER_SIZE;
		for (int offset = 0; offset < limit; offset += 1024)
			cc.input(null, "x".repeat(Math.min(1024, limit - offset)));
		Assertions.assertThrows(IllegalStateException.class, () -> cc.input(null, "y"));
		cc.register("ok", (sender, args) -> received.add(String.join(" ", args)));
		// 溢出抛错后行缓冲被清空：捕获异常继续使用的调用方不至于永久饱和
		Assertions.assertDoesNotThrow(() -> cc.input(null, "ok 1\n"));
		Assertions.assertEquals(List.of("1"), received);
	}

	/**
	 * R3-U2（D①）：commandConsoleMaxLineSize 是调优旋钮而非安全上限本身——畸形值（非法
	 * 字符）与非正值（0/负数）必须静默回落默认64K并warn，而不是NumberFormatException
	 * 炸掉类初始化（ExceptionInInitializerError使CommandConsole整个类不可用，控制台
	 * 彻底瘫痪，而默认值本身就是安全值）。属性在{@code <clinit>}读取，须子进程验证真实
	 * 初始化路径（同JVM内类已加载，改属性无效）。
	 */
	@Test
	public void testMalformedMaxLineSizePropertyFallsBackToDefault() throws Exception {
		Assertions.assertEquals("65536", runProbe("-DcommandConsoleMaxLineSize=abc"),
				"畸形属性必须回落默认64K（当前实现炸类初始化即红）");
		for (var value : List.of("0", "-8K"))
			Assertions.assertEquals(65536, CommandConsole.resolveMaxLineBufferSize(value, 65536), value);
	}

	@Test
	public void testMaxLineSizePropertyOverrideStillWorks() throws Exception {
		// 合法覆写与max（显式无上限逃生门）不受容错影响
		Assertions.assertEquals("1048576", runProbe("-DcommandConsoleMaxLineSize=1M"));
		Assertions.assertEquals(Integer.MAX_VALUE, CommandConsole.resolveMaxLineBufferSize("max", 65536));
	}

	private static String runProbe(String prop) throws Exception {
		var javaBin = Path.of(System.getProperty("java.home"), "bin",
				System.getProperty("os.name", "").startsWith("Windows") ? "java.exe" : "java").toString();
		var log = Files.createTempFile("line-limit-", ".log");
		try {
			var args = harness.proc.Procs.shortLivedJavaArgs(prop, "-cp",
					harness.ForkedJvmExtension.frameworkClasspath(MaxLineSizeProbe.class),
					MaxLineSizeProbe.class.getName());
			args.addFirst(javaBin);
			var child = new ProcessBuilder(args).redirectErrorStream(true).redirectOutput(log.toFile()).start();
			try {
				Assertions.assertTrue(child.waitFor(60, TimeUnit.SECONDS), "probe timeout: " + prop);
				var out = Files.readString(log, StandardCharsets.ISO_8859_1);
				harness.ForkedJvmExtension.checkLinkage(out);
				Assertions.assertEquals(0, child.exitValue(), () -> prop + ": " + out);
				var results = out.lines().filter(line -> line.startsWith("limit=")).toList();
				Assertions.assertEquals(1, results.size(), () -> prop + ": " + out);
				return results.get(0).substring("limit=".length());
			} finally {
				if (child.isAlive()) {
					child.destroyForcibly();
					Assertions.assertTrue(child.waitFor(5, TimeUnit.SECONDS), "probe still alive: " + prop);
				}
			}
		} finally {
			Files.deleteIfExists(log);
		}
	}

	/** 独立main：仅触碰CommandConsole.MAX_LINE_BUFFER_SIZE触发{@code <clinit>}。 */
	public static final class MaxLineSizeProbe {
		private MaxLineSizeProbe() {
		}

		public static void main(String[] args) {
			System.out.println("limit=" + CommandConsole.MAX_LINE_BUFFER_SIZE);
		}
	}
}
