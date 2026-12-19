package Zeze.Arch.Gen;

import static java.util.Objects.requireNonNull;
import static org.junit.jupiter.api.Assertions.*;

import Zeze.AppBase;
import Zeze.Application;
import Zeze.Arch.ProviderApp;
import Zeze.Config;
import harness.Fast;
import org.junit.jupiter.api.Test;

@Fast
public class TestGenModuleCacheGuard {
	@Test
	public void cacheReusesSameModuleAndRejectsReloadedSuperclass() throws Exception {
		var config = new Config();
		config.setServiceManager("disable");
		config.setNoDatabase(true);
		var app = new Application("modcache", config);
		try {
			new ProviderApp(app);
			var dummyApp = new AppBase() {
				@Override
				public Application getZeze() {
					return app;
				}
			};
			var generator = GeneratedCodecSupport.newGenerator();
			var original = TrialCompileTopModule.class;
			var first = generator.createRedirectModules(dummyApp, new Class<?>[]{original});
			assertNotNull(first);
			var generated = first[0].getClass();
			assertSame(original, generated.getSuperclass());
			assertSame(generator.getCompiler().getClassloader(), generated.getClassLoader());

			var hit = generator.createRedirectModules(dummyApp, new Class<?>[]{original});
			assertNotNull(hit);
			assertSame(generated, hit[0].getClass(), "同一模块必须复用已编译的子类");
			assertSame(original, hit[0].getClass().getSuperclass());

			// 缓存守卫判断 Class 身份。用当前构建的同一份模块字节码重载，排除源码差异。
			try (var in = requireNonNull(original.getResourceAsStream(original.getSimpleName() + ".class"))) {
				var bytes = in.readAllBytes();
				var reloaded = new ClassLoader(original.getClassLoader()) {
					Class<?> reload() {
						return defineClass(original.getName(), bytes, 0, bytes.length);
					}
				}.reload();
				assertNotSame(original, reloaded);
				assertEquals(original.getName(), reloaded.getName());
				var ex = assertThrows(IllegalStateException.class,
						() -> generator.createRedirectModules(dummyApp, new Class<?>[]{reloaded}));
				var cause = assertInstanceOf(IllegalStateException.class, ex.getCause());
				assertTrue(cause.getMessage().contains("redirect class mismatch (cache)"), cause::toString);
			}
		} finally {
			app.stop();
		}
	}
}
