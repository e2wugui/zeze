package Zeze.Arch.Gen;

import java.nio.file.Files;
import java.nio.file.Path;

import Zeze.AppBase;
import Zeze.Application;
import Zeze.Arch.RedirectAll;
import Zeze.Arch.RedirectAllFuture;
import Zeze.Arch.RedirectResult;
import Zeze.Net.Binary;
import Zeze.Serialize.ByteBuffer;
import harness.Fast;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * AG1-F1回归：RedirectAll空结果编解码不对称——encoder把null映射为Binary.Empty，
 * 发起端工厂守卫只判!=null，空缓冲decode读掩码抛异常冲出processResult的per-hash
 * 循环，同消息后续分组全部丢失。修复：工厂守卫改为
 * `if (_params_ != null && _params_.size() > 0)`（跳过decode但必须继续返回非null
 * 空对象——processResult对返回值直接setHash）。
 * 编译实际生成的结果工厂，分别验证失败、空载荷与有值应答。
 */
@Fast
public class TestRedirectAllEmptyParamsGuard {

	public static class EmptyAbleResult extends RedirectResult {
		public long value;
	}

	public static class AllModule {
		public static final int ModuleId = 8711;
		public static final String ModuleFullName = "TestRedirectAllEmptyParamsGuard.AllModule";

		@RedirectAll
		public RedirectAllFuture<EmptyAbleResult> collect(int hash) {
			throw new UnsupportedOperationException();
		}
	}

	@TempDir
	Path tempDir;

	@Test
	public void testGeneratedFactoryGuardsEmptyParams() throws Exception {
		var dummyApp = new AppBase() {
			@Override
			public @Nullable Application getZeze() {
				return null; // 离线生成只读app.getClass()匹配构造器，不触碰zeze
			}
		};
		GenModule.instance.generateRedirectSources(tempDir.toString(), dummyApp, new Class<?>[]{AllModule.class}, false);
		var file = tempDir.resolve(GenModule.REDIRECT_PREFIX + AllModule.class.getName().replace('.', '_') + ".java");
		Assertions.assertTrue(Files.exists(file), "生成文件必须存在");
		var content = Files.readString(file);

		// 嵌套模块的二进制名不能用作 Java 源码的 extends 目标，只取生成的工厂表达式。
		int context = content.indexOf("new Zeze.Arch.RedirectAllContext<>(");
		Assertions.assertTrue(context >= 0, "缺少 RedirectAll 结果上下文");
		int start = content.indexOf(',', context);
		int end = content.indexOf("});", start);
		Assertions.assertTrue(start > context && end > start, "缺少结果工厂");
		var factory = content.substring(start + 1, end + 1);
		var codec = GeneratedCodecSupport.compile("GeneratedEmptyResult",
				"public static Object decode(Zeze.Net.Binary data) {"
				+ "java.util.function.Function<Zeze.Net.Binary,TestRedirectAllEmptyParamsGuard.EmptyAbleResult> f = "
				+ factory + "; return f.apply(data); }");
		var decode = codec.getMethod("decode", Binary.class);
		for (var payload : new @Nullable Binary[]{null, Binary.Empty})
			Assertions.assertEquals(0L, Assertions.assertInstanceOf(EmptyAbleResult.class,
					decode.invoke(null, payload)).value);
		var encoded = ByteBuffer.Allocate();
		encoded.WriteULong(0);
		encoded.WriteLong(91);
		Assertions.assertEquals(91L, Assertions.assertInstanceOf(EmptyAbleResult.class,
				decode.invoke(null, new Binary(encoded))).value);
	}
}
