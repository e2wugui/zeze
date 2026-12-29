package Zeze.Arch.Gen;

import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;

import Zeze.AppBase;
import Zeze.Application;
import Zeze.Arch.RedirectAll;
import Zeze.Arch.RedirectAllFuture;
import Zeze.Arch.RedirectResult;
import Zeze.Arch.RedirectToServer;
import Zeze.IModule;
import Zeze.Transaction.Data;
import Zeze.Transaction.Bean;
import harness.Fast;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * FND8-85回归：Bean/Data形参的decode生成引用未限定的beanRegistry，按"模块类父类链
 * 自带可访问的静态beanRegistry"惯例解析——纯字符串拼接零校验，模块类没定义、或定义为
 * private/package-private（生成子类默认包跨包继承不可达）时生成文件编译失败。
 * 修复：生成期沿父类链校验静态beanRegistry的类型与可见性，不满足抛带修复提示的
 * UnsupportedOperationException；孪生——RedirectAll结果类补public默认构造器校验。
 */
@Fast
public class TestGenRegistrySymbolCheck implements IModule {
	public static final int ModuleId = 8856;
	public static final String ModuleFullName = "TestGenRegistrySymbolCheck";

	protected static final Zeze.Metadata.DynamicRegistry dataRegistry = demo.Module1.ValuePayload.REGISTRY;

	@Override public String getFullName() { return ModuleFullName; }
	@Override public String getName() { return ModuleFullName; }
	@Override public int getId() { return ModuleId; }

	@RedirectToServer
	public void updateData(int hash, Data value) {
	}

	/** 无beanRegistry的模块：原先生成引用不存在符号的不可编译源码。 */
	public static class NoFactoryModule {
		public static final int ModuleId = 8851;
		public static final String ModuleFullName = "TestGenRegistrySymbolCheck.NoFactoryModule";

		@RedirectToServer
		public void update(int hash, Bean value) {
		}
	}

	/** private beanRegistry（Component.Timer形态）：生成子类跨包继承不可达。 */
	public static class PrivateFactoryModule {
		public static final int ModuleId = 8852;
		public static final String ModuleFullName = "TestGenRegistrySymbolCheck.PrivateFactoryModule";

		@SuppressWarnings("unused")
		private static final Zeze.Metadata.DynamicRegistry beanRegistry = demo.Module1.ValuePayload.REGISTRY;

		@RedirectToServer
		public void update(int hash, Bean value) {
		}
	}

	/** protected beanRegistry（Rank/Game.Online形态）：合法惯例，照常生成。 */
	public static class ProtectedFactoryModule {
		public static final int ModuleId = 8853;
		public static final String ModuleFullName = "TestGenRegistrySymbolCheck.ProtectedFactoryModule";

		protected static final Zeze.Metadata.DynamicRegistry beanRegistry = demo.Module1.ValuePayload.REGISTRY;

		@RedirectToServer
		public void update(int hash, Bean value) {
		}
	}

	/** 缺dataRegistry的模块：生成期拒绝并提示dataRegistry和DynamicRegistry。 */
	public static class MissingDataRegistryModule {
		public static final int ModuleId = 8855;
		public static final String ModuleFullName = "TestGenRegistrySymbolCheck.MissingDataRegistryModule";

		@RedirectToServer
		public void updateData(int hash, Data value) {
		}
	}

	/** 无Bean/Data形参的模块：不触发校验（护栏，Timer.redirectCancel形态）。 */
	public static class PlainModule {
		public static final int ModuleId = 8854;
		public static final String ModuleFullName = "TestGenRegistrySymbolCheck.PlainModule";

		@RedirectToServer
		public void cancel(int hash, String id) {
		}
	}

	/** 孪生：RedirectAll结果类仅有私有构造器——原先该分支不做构造器校验。 */
	public static class NoCtorResult extends RedirectResult {
		private NoCtorResult() {
		}
	}

	@SuppressWarnings("unused")
	public static class AllNoCtorModule {
		@RedirectAll
		public RedirectAllFuture<NoCtorResult> collect(int hash) {
			throw new UnsupportedOperationException();
		}
	}

	@TempDir
	Path tempDir;

	private final AppBase dummyApp = new AppBase() {
		@Override
		public @Nullable Application getZeze() {
			return null; // 文件模式只读app.getClass()匹配构造器，不触碰zeze
		}
	};

	/** 无beanRegistry：生成期拒绝，带模块名/方法名/修复提示，且不落盘。 */
	@Test
	public void testMissingRegistryRejected() {
		var ex = Assertions.assertThrows(IllegalStateException.class,
				() -> GenModule.instance.generateRedirectSources(tempDir.toString(), dummyApp, new Class<?>[]{NoFactoryModule.class}, false));
		var cause = ex.getCause();
		Assertions.assertTrue(cause instanceof UnsupportedOperationException, "根因必须是生成期校验异常");
		Assertions.assertTrue(cause.getMessage().contains(NoFactoryModule.class.getName()), "须含模块类名");
		Assertions.assertTrue(cause.getMessage().contains("update"), "须含方法名");
		Assertions.assertTrue(cause.getMessage().contains("beanRegistry"),
				"须含修复提示（声明beanRegistry的模板）: " + cause.getMessage());
		Assertions.assertFalse(genFileExists(NoFactoryModule.class), "不可编译产物不得写盘");
	}

	/** private beanRegistry：生成子类默认包跨包继承不可达，生成期拒绝。 */
	@Test
	public void testPrivateRegistryRejected() {
		var ex = Assertions.assertThrows(IllegalStateException.class,
				() -> GenModule.instance.generateRedirectSources(tempDir.toString(), dummyApp, new Class<?>[]{PrivateFactoryModule.class}, false));
		var cause = ex.getCause();
		Assertions.assertTrue(cause instanceof UnsupportedOperationException, cause.toString());
		Assertions.assertTrue(cause.getMessage().contains("beanRegistry") && cause.getMessage().contains(PrivateFactoryModule.class.getName()),
				"须指出可见性要求: " + cause.getMessage());
		Assertions.assertFalse(genFileExists(PrivateFactoryModule.class));
	}

	/** protected beanRegistry与无Bean形参的模块：照常生成不误伤。 */
	@Test
	public void testValidModulesStillGenerate() {
		GenModule.instance.generateRedirectSources(tempDir.toString(), dummyApp,
				new Class<?>[]{ProtectedFactoryModule.class, PlainModule.class}, false);
		Assertions.assertTrue(genFileExists(ProtectedFactoryModule.class), "合法模块必须照常生成");
		Assertions.assertTrue(genFileExists(PlainModule.class), "无Bean形参模块不触发校验");
	}

	/** 缺dataRegistry：生成期拒绝，提示dataRegistry与DynamicRegistry，且不落盘。 */
	@Test
	public void testMissingDataRegistryRejected() {
		var ex = Assertions.assertThrows(IllegalStateException.class,
				() -> GenModule.instance.generateRedirectSources(tempDir.toString(), dummyApp,
						new Class<?>[]{MissingDataRegistryModule.class}, false));
		var cause = ex.getCause();
		Assertions.assertTrue(cause instanceof UnsupportedOperationException, cause.toString());
		Assertions.assertTrue(cause.getMessage().contains("dataRegistry")
				&& cause.getMessage().contains("DynamicRegistry")
				&& cause.getMessage().contains(MissingDataRegistryModule.class.getName()), cause.getMessage());
		Assertions.assertFalse(genFileExists(MissingDataRegistryModule.class));
	}

	/** DynamicRegistry作为dataRegistry：生成requireData调用并通过内存编译。 */
	@Test
	public void testDynamicRegistryDataRegistryGeneratesAndCompiles() throws Exception {
		GenModule.instance.generateRedirectSources(tempDir.toString(), dummyApp,
				new Class<?>[]{TestGenRegistrySymbolCheck.class}, false);
		var className = GenModule.REDIRECT_PREFIX + TestGenRegistrySymbolCheck.class.getName().replace('.', '_');
		var genFile = tempDir.resolve(className + ".java");
		Assertions.assertTrue(Files.exists(genFile), "DynamicRegistry dataRegistry 模块必须照常生成");
		var source = Files.readString(genFile);
		Assertions.assertTrue(source.contains("dataRegistry.requireData("), source);
		var compiler = GeneratedCodecSupport.newCompiler();
		compiler.compileAllToByteCode(java.util.Map.of(className, source));
		Assertions.assertNotNull(compiler.defineCompiled(className));
	}

	/** 孪生：RedirectAll结果类缺public默认构造器，生成期拒绝（对齐RedirectFuture分支）。 */
	@Test
	public void testRedirectAllResultCtorChecked() throws Exception {
		Method m = AllNoCtorModule.class.getMethod("collect", int.class);
		var ex = Assertions.assertThrows(IllegalStateException.class,
				() -> new MethodOverride(m, m.getAnnotation(RedirectAll.class)));
		Assertions.assertTrue(ex.getMessage().contains("constructor") && ex.getMessage().contains(m.getName()), ex.getMessage());
	}

	private boolean genFileExists(Class<?> moduleClass) {
		return Files.exists(tempDir.resolve(GenModule.REDIRECT_PREFIX
				+ moduleClass.getName().replace('.', '_') + ".java"));
	}
}
