package Zeze.Util;

import harness.Fast;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * U1-F1：AtomicOutputFile 构造器中 FileChannel.open 失败时已创建的 tmp 不被清理，
 * 按失败次数累积——违反"周期性失败的调用点不得累积tmp"纪律
 * （Rocks.java 快照 zip 等周期调用点反复失败即按次累积）。
 * <p>
 * 修复：构造器内 open 包 try/catch，失败时 best-effort 删除 temp 后重抛。
 */
@Fast
public class TestAtomicOutputFileCtorFailure {

	@Test
	public void testCtorFailureLeavesNoTmp(@org.junit.jupiter.api.io.TempDir Path dir) throws IOException {
		// 可达的构造失败：父目录不存在（createTempFile 即抛 NoSuchFileException）
		var missingParent = dir.resolve("no-such-dir").resolve("target.bin");
		assertThrows(IOException.class, () -> new AtomicOutputFile(missingParent));
		assertEquals(0, countTmp(dir), "构造失败不得留下任何 *.tmp");

		// 正常路径不回归：构造成功 → abort → 目标未动且无 tmp 残留
		var target = dir.resolve("ok.bin");
		var provider = new AtomicFileFaults.NonAtomicProvider();
		provider.rejectWriteOpen = true;
		assertThrows(IOException.class, () -> new AtomicOutputFile(provider.wrap(target)));
		org.junit.jupiter.api.Assertions.assertTrue(provider.tempExisted);
		assertEquals(0, countTmp(dir), "写通道打开失败后必须清理已创建的临时文件");

		try (var out = new AtomicOutputFile(target)) {
			out.outputStream().write("x".getBytes());
			out.abort();
		}
		assertFalse(Files.exists(target));
		assertEquals(0, countTmp(dir));
	}

	private static int countTmp(Path dir) throws IOException {
		try (var list = Files.list(dir)) {
			return (int)list.filter(p -> p.getFileName().toString().endsWith(".tmp")).count();
		}
	}
}
