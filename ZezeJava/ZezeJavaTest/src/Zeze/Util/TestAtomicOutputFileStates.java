package Zeze.Util;

import harness.Fast;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * RFD1-03：真实替换失败下旧文件须完好。进程死亡由TestAtomicOutputFileCrash覆盖。
 */
@Fast
public class TestAtomicOutputFileStates {

	/** 失败路径（非崩溃）：move失败可见、目标原样、temp即清（Windows只读目标必失败，POSIX跳过）。 */
	@Test
	@EnabledOnOs(OS.WINDOWS)
	public void testMoveFailureThrowsAndNoTmpResidue(@TempDir Path dir) throws Exception {
		var target = dir.resolve("ro.conf");
		AtomicOutputFile.writeAtomically(target, "old".getBytes());
		assertTrue(target.toFile().setReadOnly(), "置目标只读");
		try {
			assertThrows(IOException.class, () -> AtomicOutputFile.writeAtomically(target, "new".getBytes()),
					"目标不可替换时必须失败（不得静默）");
			assertArrayEquals("old".getBytes(), Files.readAllBytes(target));
			assertEquals(0, countSuffix(dir, ".tmp"), "失败路径不得残留*.tmp");
		} finally {
			assertTrue(target.toFile().setWritable(true));
		}
	}

	private static int countSuffix(Path dir, String suffix) throws IOException {
		try (var list = Files.list(dir)) {
			return (int) list.filter(p -> p.getFileName().toString().contains(suffix)).count();
		}
	}
}
