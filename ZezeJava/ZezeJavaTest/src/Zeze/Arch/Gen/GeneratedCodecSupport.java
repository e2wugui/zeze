package Zeze.Arch.Gen;

import java.util.Map;

import Zeze.Util.InMemoryJavaCompiler;

final class GeneratedCodecSupport {
	private GeneratedCodecSupport() {
	}

	static Class<?> compile(String name, String body) throws Exception {
		String source = "package Zeze.Arch.Gen; import Zeze.Serialize.ByteBuffer; "
				+ "import static Zeze.Arch.Online.beanFactory; public class " + name + " {\n" + body + "\n}";
		var classpath = harness.ForkedJvmExtension.classpath(GeneratedCodecSupport.class);
		var compiler = new InMemoryJavaCompiler(GeneratedCodecSupport.class.getClassLoader()).ignoreWarnings()
				.useOptions("-classpath", classpath);
		var fullName = "Zeze.Arch.Gen." + name;
		compiler.compileAllToByteCode(Map.of(fullName, source));
		return compiler.defineCompiled(fullName);
	}
}
