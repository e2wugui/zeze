package Zeze;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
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
			// 根锁和实例所有权标记需要可写通道来获取排他锁，不截断或覆写文件内容。
			"Zeze/Services/GlobalSpillDirectory.java: FileChannel.open(dir.resolveSibling(ROOT_LOCK), "
					+ "StandardOpenOption.CREATE, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS)",
			"Zeze/Services/GlobalSpillDirectory.java: FileChannel.open(ownerFile(dir), "
					+ "StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)",
			"Zeze/Services/GlobalSpillDirectory.java: FileChannel.open(marker, "
					+ "StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS)",
			"Zeze/Util/FileMutex.java: new RandomAccessFile(lockPath, \"rw\")", // 互斥锁
			"Zeze/Util/FileBin.java: new RandomAccessFile(canonicalFile, \"rw\")", // 断点续传
			"Zeze/Util/FileBin.java: new FileOutputStream(openRandFile.getFD())",
			"Zeze/Arch/LinkdProvider.java: new FileOutputStream(dumpFilename)", // 诊断 dump
			"Zeze/Arch/LinkdProviderService.java: new FileOutputStream(file)",
			"Zeze/Util/DumpRocksDb.java: new FileOutputStream(outputTxtFile)",
			"Zeze/Util/ClassReloader.java: new FileOutputStream(agentJar)" // attach 临时 jar
	);

	@Test
	public void noRawWriteOutsideAllowlist() throws IOException {
		var roots = sourceRoots();
		assertTrue(!roots.isEmpty(), "必须找到至少一个src/main/java（ZezeJava/ZezeJavaTest同仓布局）");

		var violations = new ArrayList<String>();
		for (var root : roots) {
			var candidates = new ArrayList<Path>();
			try (var walk = Files.walk(root)) {
				for (var file : walk.filter(f -> f.toString().endsWith(".java")).toList()) {
					var source = Files.readString(file, StandardCharsets.UTF_8);
					if (source.contains("FileOutputStream") || source.contains("RandomAccessFile")
							|| source.contains("Files") || source.contains("FileChannel"))
						candidates.add(file);
				}
			}
			if (!candidates.isEmpty())
				violations.addAll(findWrites(root, candidates));
		}
		assertTrue(violations.isEmpty(), () -> "I1违例（白名单外截断式写，须经Zeze.Util.AtomicOutputFile）：\n"
				+ String.join("\n", violations));
	}

	// 在目录入口排除构建产物和历史基准快照，避免遍历其中全部文件后才过滤。
	private static List<Path> sourceRoots() throws IOException {
		for (var attempt = 0; ; attempt++) {
			var roots = new ArrayList<Path>();
			try {
				Files.walkFileTree(Path.of(".."), new SimpleFileVisitor<>() {
					@Override
					public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
						var name = dir.getFileName().toString();
						if (name.contains("build") || name.contains("bench-results"))
							return FileVisitResult.SKIP_SUBTREE;
						if (dir.endsWith("src/main/java"))
							roots.add(dir);
						return FileVisitResult.CONTINUE;
					}
				});
				return roots;
			} catch (NoSuchFileException e) {
				// 遍历期间其他测试可能正在删除临时目录，最多重扫三次。
				if (attempt >= 3)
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
						if ((type.equals("FileOutputStream") || type.equals("java.io.FileOutputStream"))
								&& !(args.size() == 2 && args.get(1).toString().equals("true"))
								|| (type.equals("RandomAccessFile") || type.equals("java.io.RandomAccessFile"))
								&& !(args.size() == 2 && args.get(1).toString().equals("\"r\"")))
							writes.add(prefix + node);
						return super.visitNewClass(node, unused);
					}

					@Override
					public Void visitMethodInvocation(MethodInvocationTree node, Void unused) {
						if (!(node.getMethodSelect() instanceof MemberSelectTree select))
							return super.visitMethodInvocation(node, unused);
						var method = select.getIdentifier().toString();
						if (!method.equals("open") && !method.equals("write") && !method.equals("writeString")
								&& !method.equals("newOutputStream"))
							return super.visitMethodInvocation(node, unused);
						var owner = select.getExpression().toString();
						var args = node.getArguments();
						if (!method.equals("open") && (owner.equals("Files") || owner.equals("java.nio.file.Files"))) {
							int firstOption = method.equals("newOutputStream") ? 1 : 2;
							if (args.stream().skip(firstOption).noneMatch(a -> option(a, "APPEND") || option(a, "CREATE_NEW")))
								writes.add(prefix + node);
						} else if (method.equals("open") && (owner.equals("FileChannel") || owner.equals("java.nio.channels.FileChannel"))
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
