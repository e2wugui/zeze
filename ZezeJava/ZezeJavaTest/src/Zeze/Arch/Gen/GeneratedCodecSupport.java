package Zeze.Arch.Gen;

import java.io.File;
import java.net.URISyntaxException;
import java.util.Map;
import java.util.StringJoiner;
import org.jspecify.annotations.NullMarked;

import Zeze.Metadata.DynamicRegistry;
import Zeze.Util.InMemoryJavaCompiler;
import demo.Module1.BValue;

public final class GeneratedCodecSupport {
	private static final DynamicRegistry VALUES = new Zeze.Metadata.DynamicRegistry(Zeze.Metadata.Schema.dynamic("test").bean().data()
			.candidate(BValue.TYPEID, BValue.class)
			.build());

	private GeneratedCodecSupport() {
	}

	public static DynamicRegistry values() {
		return VALUES;
	}

	// 只解析生成源码直接依赖的测试、框架及注解，避免扫描整个 Gradle worker 类路径。
	private static void configure(InMemoryJavaCompiler compiler) throws URISyntaxException {
		var path = new StringJoiner(File.pathSeparator);
		for (var type : new Class<?>[]{GeneratedCodecSupport.class, GenModule.class, NullMarked.class})
			path.add(new File(type.getProtectionDomain().getCodeSource().getLocation().toURI()).getPath());
		compiler.useOptions("-proc:none", "-classpath", path.toString());
	}

	public static InMemoryJavaCompiler newCompiler() throws URISyntaxException {
		var compiler = new InMemoryJavaCompiler(GeneratedCodecSupport.class.getClassLoader()).ignoreWarnings();
		configure(compiler);
		return compiler;
	}

	// 独立缓存和装载器，不修改 GenModule.instance 的编译参数，也不跨测试持有生成类。
	public static GenModule newGenerator() throws ReflectiveOperationException, URISyntaxException {
		var ctor = GenModule.class.getDeclaredConstructor();
		ctor.setAccessible(true);
		var generator = ctor.newInstance();
		configure(generator.getCompiler().useParentClassLoader(GeneratedCodecSupport.class.getClassLoader()));
		return generator;
	}

	static Class<?> compile(String name, String body) throws Exception {
		String source = "package Zeze.Arch.Gen; import Zeze.Serialize.ByteBuffer; "
				+ "public class " + name + " {\n"
				+ "private static final Zeze.Metadata.DynamicRegistry beanRegistry = GeneratedCodecSupport.values();\n"
				+ "private static final Zeze.Metadata.DynamicRegistry dataRegistry = GeneratedCodecSupport.values();\n"
				+ body + "\n}";
		var compiler = newCompiler();
		var fullName = "Zeze.Arch.Gen." + name;
		compiler.compileAllToByteCode(Map.of(fullName, source));
		return compiler.defineCompiled(fullName);
	}
}
