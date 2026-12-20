package Zeze.Net;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.concurrent.TimeUnit;
import harness.ForkedJvmExtension;
import org.junit.jupiter.api.io.TempDir;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import Zeze.Net.Service;
import harness.Fast;
import harness.Regression;

/**
 * FND7-19（R3迁移后）：默认sessionId发号流原从1起号，跨JVM/leader代必撞。修复：
 * 基址随机化（nanoTime ^ SecureRandom，取正63位）。R3发号下沉到Service实例后，
 * 默认流为全JVM共享的Service.staticSessionIdAtomicLong（共享保证同JVM多App不撞号，
 * 随机基址保证跨JVM不撞号），socket构造时经所属Service.nextSessionId()取号。
 * 随机基址可能合法地很小。这里保护同进程共享默认发号流，并对比两个无历史流量的 JVM 的初始会话号。
 */
@Fast
public class TestSessionIdEpoch {
	@Test
	public void defaultSessionIdsAreDistinctAcrossServices() throws Exception {
		var first = new Service("epoch.first");
		var second = new Service("epoch.second");
		try {
			var ids = new HashSet<Long>();
			for (int i = 0; i < 64; i++) {
				Assertions.assertTrue(ids.add(first.nextSessionId()), "first round=" + i);
				Assertions.assertTrue(ids.add(second.nextSessionId()), "second round=" + i);
			}
		} finally {
			Assertions.assertAll(first::stop, second::stop);
		}
	}

	// 测试进程已发过多少号不确定。两个干净进程才能稳定检出“固定基址 + 全局自增”。
	public static void main(String[] args) throws Exception {
		var service = new Service("epoch.probe");
		try {
			Files.writeString(Path.of("first.id"), Long.toString(service.nextSessionId()));
		} finally {
			service.stop();
		}
	}

	private static long firstInFreshJvm(Path dir) throws Exception {
		Files.createDirectory(dir);
		var executable = Path.of(System.getProperty("java.home"), "bin", java.io.File.separatorChar == '\\' ? "java.exe" : "java");
		var args = harness.proc.Procs.shortLivedJavaArgs("-DZezeCounter=null", "-Dzeze.test.env=off", "-cp",
				ForkedJvmExtension.frameworkClasspath(TestSessionIdEpoch.class), TestSessionIdEpoch.class.getName());
		Files.write(dir.resolve("java.args"), args.stream().map(s -> '"' + s.replace("\\", "\\\\").replace("\"", "\\\"") + '"').toList(),
				java.nio.charset.Charset.forName(System.getProperty("native.encoding", "UTF-8")));
		var output = dir.resolve("probe.log");
		var child = new ProcessBuilder(executable.toString(), "@java.args").directory(dir.toFile())
				.redirectErrorStream(true).redirectOutput(output.toFile()).start();
		try {
			Assertions.assertTrue(child.waitFor(15, TimeUnit.SECONDS), "session ID probe timeout");
			var transcript = Files.readString(output);
			ForkedJvmExtension.checkLinkage(transcript);
			Assertions.assertEquals(0, child.exitValue(), transcript);
			return Long.parseLong(Files.readString(dir.resolve("first.id")));
		} finally {
			if (child.isAlive())
				Assertions.assertTrue(child.destroyForcibly().waitFor(5, TimeUnit.SECONDS));
		}
	}

	@Regression
	@Test
	public void freshJvmDoesNotRestartAtTheSameId(@TempDir Path root) throws Exception {
		Assertions.assertNotEquals(firstInFreshJvm(root.resolve("a")), firstInFreshJvm(root.resolve("b")));
	}
}
