package Zeze.Util;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import harness.Fast;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Fast
public class TestAtomicOutputAtomicMove {

	@Test
	public void unsupportedAtomicMoveKeepsTheOldVersionAndEndsTheHandle(@TempDir Path dir) throws Exception {
		var target = dir.resolve("state.bin");
		Files.writeString(target, "OLD");
		var provider = new AtomicFileFaults.NonAtomicProvider();
		try (var output = new AtomicOutputFile(provider.wrap(target))) {
			output.outputStream().write("NEW".getBytes(java.nio.charset.StandardCharsets.UTF_8));
			assertThrows(AtomicMoveNotSupportedException.class, output::commit);
			assertEquals("OLD", Files.readString(target));
			assertThrows(IOException.class, output::commit);
			assertThrows(IOException.class, () -> output.outputStream().write(1));
		}
		assertEquals(1, provider.atomicMoves);
		assertEquals(0, provider.nonAtomicMoves, "An atomic write cannot fall back to a weaker operation");
		try (var files = Files.list(dir)) {
			assertEquals(1, files.count(), "The failed write must discard its temporary file");
		}
	}

	@Test
	public void commitClosesChannelBeforeMovingTempToTarget(@TempDir Path dir) throws Exception {
		var target = dir.resolve("state.bin");
		Files.writeString(target, "OLD");
		var provider = new AtomicFileFaults.NonAtomicProvider(true, false);
		try (var output = new AtomicOutputFile(provider.wrap(target))) {
			output.outputStream().write("NEW".getBytes(StandardCharsets.UTF_8));
			output.commit();
		}
		assertEquals(1, provider.atomicMoves);
		assertTrue(provider.sawReplaceExisting, "commit should pass REPLACE_EXISTING alongside ATOMIC_MOVE");
		org.junit.jupiter.api.Assertions.assertNotNull(provider.lastWriteChannel);
		assertFalse(provider.channelOpenDuringMove, "temp FileChannel must be closed before Files.move executes");
		assertEquals("NEW", Files.readString(target));
		try (var files = Files.list(dir)) {
			assertEquals(1, files.count(), "No temporary file should remain after commit");
		}
	}

	@Test
	public void channelCloseFailurePreventsMoveAndKeepsOldVersion(@TempDir Path dir) throws Exception {
		var target = dir.resolve("state.bin");
		Files.writeString(target, "OLD");
		var provider = new AtomicFileFaults.NonAtomicProvider(true, true);
		try (var output = new AtomicOutputFile(provider.wrap(target))) {
			output.outputStream().write("NEW".getBytes(StandardCharsets.UTF_8));
			var ex = assertThrows(IOException.class, output::commit);
			assertEquals("simulated channel close failure", ex.getMessage());
			assertEquals(0, provider.atomicMoves, "Files.move must not execute when channel.close() fails");
			assertEquals(0, provider.nonAtomicMoves);
			assertEquals("OLD", Files.readString(target), "target must keep OLD content when commit throws");
			assertThrows(IOException.class, output::commit);
		}
		try (var files = Files.list(dir)) {
			assertEquals(1, files.count(), "Failed commit must clean up its temporary file");
		}
	}
}
