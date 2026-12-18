package Zeze;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.function.Predicate;
import javax.tools.Diagnostic;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaFileObject;
import javax.tools.ToolProvider;

import com.sun.source.tree.ExpressionTree;
import com.sun.source.tree.IdentifierTree;
import com.sun.source.tree.MemberSelectTree;
import com.sun.source.tree.MethodInvocationTree;
import com.sun.source.tree.NewClassTree;
import com.sun.source.util.JavacTask;
import com.sun.source.util.TreeScanner;
import harness.Fast;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** RFD1-03 I1：只解析候选源码的语法树，不解析依赖、不生成字节码。 */
@Fast
public class TestAtomicWriteSourceGuard {
	// 例外精确到文件和调用，新增其他写入仍需审查。
	private static final Set<String> ALLOWLIST = Set.of(
			"Zeze/Util/AtomicOutputFile.java: FileChannel.open(temp, StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING)", // 临时文件
			"Zeze/Raft/LogSequence.java: FileChannel.open(path, StandardOpenOption.WRITE)", // 快照 fsync
			"Zeze/Raft/ReceiveSnapshotting.java: new RandomAccessFile(path.toFile(), \"rw\")", // 分块接收
			"Zeze/Util/FileMutex.java: new RandomAccessFile(lockPath, \"rw\")", // 互斥锁
			"Zeze/Util/FileBin.java: new RandomAccessFile(canonicalFile, \"rw\")", // 断点续传
			"Zeze/Util/FileBin.java: new FileOutputStream(openRandFile.getFD())",
			"Zeze/Arch/LinkdProvider.java: new FileOutputStream(dumpFilename)", // 诊断 dump
			"Zeze/Arch/LinkdProviderService.java: new FileOutputStream(Objects.requireNonNull(dumpFilename))",
			"Zeze/Util/DumpRocksDb.java: new FileOutputStream(outputTxtFile)",
			"Zeze/Util/ClassReloader.java: new FileOutputStream(agentJar)" // attach 临时 jar
	);

	@Test
	public void noRawWriteOutsideAllowlist() throws IOException {
		// fnd7_*redo等测试临时目录可能在遍历中被同JVM其他测试并发清理（30轮压测1/30撞上）：
		// Files.walk懒迭代抛UncheckedIOException(NoSuchFileException)是扫描竞争非违例，重扫即可。
		// bench-results内是历史基准源码快照，不属于当前源码守门范围。
		var roots = walkExisting(Path.of(".."),
						p -> p.endsWith("src/main/java") && Files.isDirectory(p)
								&& !p.toString().contains("build")
								&& !p.toString().contains("bench-results"));
		assertTrue(!roots.isEmpty(), "必须找到至少一个src/main/java（ZezeJava/ZezeJavaTest同仓布局）");

		var violations = new ArrayList<String>();
		for (var root : roots) {
			var candidates = new ArrayList<Path>();
			for (var file : walkExisting(root, f -> f.toString().endsWith(".java"))) {
				var source = Files.readString(file, StandardCharsets.UTF_8);
				if (source.contains("FileOutputStream") || source.contains("RandomAccessFile")
						|| source.contains("Files") || source.contains("FileChannel"))
					candidates.add(file);
			}
			if (!candidates.isEmpty())
				violations.addAll(findWrites(root, candidates));
		}
		assertTrue(violations.isEmpty(), () -> "I1违例（白名单外截断式写，须经Zeze.Util.AtomicOutputFile）：\n"
				+ String.join("\n", violations));
	}

	/** NoSuchFileException（并发删除）最多重扫3次，仍失败则透传；IOException照旧包装。 */
	private static List<Path> walkExisting(Path start, Predicate<Path> filter) {
		for (var attempt = 0; ; attempt++) {
			try (var walk = Files.walk(start)) {
				return walk.filter(filter).toList();
			} catch (IOException e) {
				throw new UncheckedIOException(e);
			} catch (UncheckedIOException e) {
				if (e.getCause() instanceof NoSuchFileException && attempt < 3)
					continue;
				throw e;
			}
		}
	}

	private static List<String> findWrites(Path root, List<Path> files) throws IOException {
		var compiler = ToolProvider.getSystemJavaCompiler();
		var diagnostics = new DiagnosticCollector<JavaFileObject>();
		var writes = new ArrayList<String>();
		try (var manager = compiler.getStandardFileManager(diagnostics, null, StandardCharsets.UTF_8)) {
			var task = (JavacTask)compiler.getTask(null, manager, diagnostics, List.of("-proc:none"), null,
					manager.getJavaFileObjectsFromPaths(files));
			for (var unit : task.parse()) {
				var relative = root.toAbsolutePath().normalize().relativize(Path.of(unit.getSourceFile().toUri()).normalize());
				var prefix = relative.toString().replace('\\', '/') + ": ";
				new TreeScanner<Void, Void>() {
					@Override
					public Void visitNewClass(NewClassTree node, Void unused) {
						var type = node.getIdentifier().toString();
						var args = node.getArguments();
						if (type.matches("(java\\.io\\.)?FileOutputStream")
								&& !(args.size() == 2 && args.get(1).toString().equals("true"))
								|| type.matches("(java\\.io\\.)?RandomAccessFile")
								&& !(args.size() == 2 && args.get(1).toString().equals("\"r\"")))
							writes.add(prefix + node);
						return super.visitNewClass(node, unused);
					}

					@Override
					public Void visitMethodInvocation(MethodInvocationTree node, Void unused) {
						var method = node.getMethodSelect().toString();
						var args = node.getArguments();
						if (method.matches("(java\\.nio\\.file\\.)?Files\\.(newOutputStream|write|writeString)")) {
							int firstOption = method.endsWith(".newOutputStream") ? 1 : 2;
							if (args.stream().skip(firstOption).noneMatch(a -> option(a, "APPEND") || option(a, "CREATE_NEW")))
								writes.add(prefix + node);
						} else if (method.matches("(java\\.nio\\.channels\\.)?FileChannel\\.open")
								&& args.stream().skip(1).anyMatch(TestAtomicWriteSourceGuard::containsWriteOption))
							writes.add(prefix + node);
						return super.visitMethodInvocation(node, unused);
					}
				}.scan(unit, null);
			}
		}
		assertTrue(diagnostics.getDiagnostics().stream().noneMatch(d -> d.getKind() == Diagnostic.Kind.ERROR),
				() -> diagnostics.getDiagnostics().toString());
		writes.removeIf(ALLOWLIST::contains);
		return writes;
	}

	// FileChannel.open 同时接受可变参数和 Set，嵌套的选项也要检查。
	private static boolean containsWriteOption(ExpressionTree arg) {
		class Options extends TreeScanner<Void, Void> {
			boolean write;

			@Override
			public Void visitIdentifier(IdentifierTree node, Void unused) {
				write |= option(node, "WRITE") || option(node, "TRUNCATE_EXISTING");
				return null;
			}

			@Override
			public Void visitMemberSelect(MemberSelectTree node, Void unused) {
				write |= option(node, "WRITE") || option(node, "TRUNCATE_EXISTING");
				return super.visitMemberSelect(node, unused);
			}
		}
		var options = new Options();
		options.scan(arg, null);
		return options.write;
	}

	private static boolean option(ExpressionTree arg, String name) {
		var value = arg.toString();
		return value.equals(name) || value.endsWith("." + name);
	}

	@Test
	void distinguishArgumentsFromCommentsAndStringContents(@TempDir Path dir) throws IOException {
		var file = dir.resolve("Example.java");
		Files.writeString(file, """
				class Example {
					void run() {
						// new FileOutputStream(path);
						FileChannel.open(path, Set.of(READ));
						FileChannel.open(path, Set.of(WRITE, TRUNCATE_EXISTING));
						FileChannel.open(path, EnumSet.of(StandardOpenOption.WRITE));
						new FileOutputStream(path,true);
						Files.writeString(path, "ok", StandardOpenOption.CREATE_NEW);
						Files.writeString(path, "//; APPEND");
						new java.io.FileOutputStream(path /* , true */);
					}
				}
				""");
		assertEquals(List.of("Example.java: FileChannel.open(path, Set.of(WRITE, TRUNCATE_EXISTING))",
				"Example.java: FileChannel.open(path, EnumSet.of(StandardOpenOption.WRITE))",
				"Example.java: Files.writeString(path, \"//; APPEND\")",
				"Example.java: new java.io.FileOutputStream(path)"), findWrites(dir, List.of(file)));
	}
}
