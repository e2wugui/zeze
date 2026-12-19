package Zeze.Util;

import java.lang.invoke.MethodHandles;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import harness.Fast;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import static org.junit.jupiter.api.Assertions.*;

@Fast
public class TestClassReloadPreservesInitialization {
	private static String source(String className, String key, int version) {
		return "package Zeze.Util; public class " + className.substring(className.lastIndexOf('.') + 1)
				+ " { public static int version; static { version = " + version
				+ "; System.setProperty(\"" + key + "\", \"" + version
				+ "\"); } public static int read() { return version; } }";
	}

	private static final String RUN = UUID.randomUUID().toString().replace("-", "");
	private static Map<String, byte[]> originals = Map.of();
	private static Map<String, byte[]> replacements = Map.of();

	private static String name(boolean batch, boolean defaultLoader, int i) {
		return "Zeze.Util.ColdReloadTarget" + RUN + batch + defaultLoader + i;
	}

	@org.junit.jupiter.api.BeforeAll
	static void compileVersions() {
		var oldSources = new LinkedHashMap<String, String>();
		var newSources = new LinkedHashMap<String, String>();
		for (boolean batch : new boolean[]{false, true}) {
			for (boolean defaultLoader : new boolean[]{false, true}) {
				for (int i = 0; i < (batch ? 2 : 1); i++) {
					var name = name(batch, defaultLoader, i);
					oldSources.put(name, source(name, name, 1));
					newSources.put(name, source(name, name, 2));
				}
			}
		}
		originals = new InMemoryJavaCompiler().useOptions("-proc:none", "-classpath", "").compileAllToByteCode(oldSources);
		replacements = new InMemoryJavaCompiler().useOptions("-proc:none", "-classpath", "").compileAllToByteCode(newSources);
	}

	@ParameterizedTest
	@CsvSource({"false,false", "true,false", "false,true", "true,true"})
	public void firstActiveUseInitializesTheRedefinedVersion(boolean batch, boolean defaultLoader) throws Exception {
		var classes = new LinkedHashMap<String, Class<?>>();
		var replacementBytes = new LinkedHashMap<String, byte[]>();
		var explicit = new ClassLoader(ClassReloader.class.getClassLoader()) {
			Class<?> define(String name, byte[] bytes) {
				return defineClass(name, bytes, 0, bytes.length);
			}
		};
		try {
			var lookup = MethodHandles.privateLookupIn(ClassReloader.class, MethodHandles.lookup());
			for (int i = 0; i < (batch ? 2 : 1); i++) {
				var name = name(batch, defaultLoader, i);
				var bytes = originals.get(name);
				classes.put(name, defaultLoader ? lookup.defineClass(bytes) : explicit.define(name, bytes));
				replacementBytes.put(name, replacements.get(name));
				assertNull(System.getProperty(name), "defining a class must not initialize it: " + name);
			}
			@Nullable ClassLoader loader = defaultLoader ? null : explicit;
			if (batch)
				ClassReloader.reloadClasses(replacementBytes.values(), loader);
			else
				ClassReloader.reloadClass(replacementBytes.values().iterator().next(), loader);
			assertAll(classes.keySet().stream().map(key -> () ->
					assertNull(System.getProperty(key), "reloading must not run the old initializer")));
			for (Map.Entry<String, Class<?>> entry : classes.entrySet()) {
				assertEquals(2, entry.getValue().getMethod("read").invoke(null));
				assertEquals("2", System.getProperty(entry.getKey()));
			}
		} finally {
			for (var key : classes.keySet())
				System.clearProperty(key);
		}
	}
}
