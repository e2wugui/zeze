package Zeze.Arch.Gen;

import java.util.Map;

import Zeze.Collections.BeanFactory;
import Zeze.Util.InMemoryJavaCompiler;
import demo.Module1.BValue;

public final class GeneratedCodecSupport {
	private GeneratedCodecSupport() {
	}

	public static BeanFactory factory() {
		var factory = new BeanFactory();
		factory.register(BValue.class);
		factory.register(BValue.Data.class);
		return factory;
	}

	static Class<?> compile(String name, String body) throws Exception {
		String source = "package Zeze.Arch.Gen; import Zeze.Serialize.ByteBuffer; "
				+ "public class " + name + " {\n"
				+ "private static final Zeze.Collections.BeanFactory beanFactory = GeneratedCodecSupport.factory();\n"
				+ body + "\n}";
		var classpath = harness.ForkedJvmExtension.classpath(GeneratedCodecSupport.class);
		var compiler = new InMemoryJavaCompiler(GeneratedCodecSupport.class.getClassLoader()).ignoreWarnings()
				.useOptions("-classpath", classpath);
		var fullName = "Zeze.Arch.Gen." + name;
		compiler.compileAllToByteCode(Map.of(fullName, source));
		return compiler.defineCompiled(fullName);
	}
}
