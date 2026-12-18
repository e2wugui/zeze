package Zeze.Arch.Gen;

import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import Zeze.AppBase;
import Zeze.Application;
import Zeze.Arch.RedirectAll;
import Zeze.Arch.RedirectAllFuture;
import Zeze.Arch.RedirectFuture;
import Zeze.Arch.RedirectResult;
import Zeze.Arch.RedirectToServer;
import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import Zeze.Transaction.Bean;
import Zeze.Util.StringBuilderCs;
import harness.Fast;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * FND8-84回归：结果类抽象集合/映射字段未初始化时decode NPE——genDecode对isField的
 * 抽象容器跳过new分配、直接add/put，"赋值式填充"结果类即触发：processResult在ctx锁内
 * NPE冲出循环，同报文后续hash丢失；Hash/ToServer应答回调走同一genDecode，await永久挂死。
 * 修复：decode对抽象容器字段生成"判空后new"兜底（已初始化不覆盖）；孪生T1（抽象
 * Serializable字段无法new兜底）改为探测初始化器、未初始化生成期拒绝。
 */
@Fast
public class TestRedirectAllResultFieldInit {

	public static class ResultWithFields extends RedirectResult {
		public java.util.@Nullable List<Long> xs; // 主缺陷：未初始化抽象集合字段
		public java.util.List<Long> ys = new java.util.LinkedList<>(); // 已初始化：保留用户实现选择
		public java.util.@Nullable ArrayList<Long> zs; // 具体类型：原有无条件new路径
		public java.util.@Nullable Map<Long, String> m0; // 未初始化抽象映射字段
	}

	public abstract static class AbstractResultBean extends Bean {
	}

	public static class ConcreteResultBean extends AbstractResultBean {
		@Override
		public void encode(ByteBuffer bb) {
		}

		@Override
		public void decode(IByteBuffer bb) {
		}
	}

	/** T1：抽象Serializable结果字段未初始化——生成期拒绝。 */
	@SuppressWarnings("unused")
	public static class ResultAbstractFieldNotInit extends RedirectResult {
		public @Nullable AbstractResultBean bad;
	}

	/** T1护栏：声明处初始化的抽象Serializable字段——允许，decode原位decode。 */
	@SuppressWarnings("unused")
	public static class ResultAbstractFieldInit extends RedirectResult {
		public AbstractResultBean good = new ConcreteResultBean();
	}

	public static class ResultWithAbstractKey extends RedirectResult {
		public Zeze.Transaction.BeanKey key = Zeze.Util.Id128.Zero;
	}

	public static class AllModule {
		public static final int ModuleId = 8841;
		public static final String ModuleFullName = "TestRedirectAllResultFieldInit.AllModule";

		@RedirectAll
		public RedirectAllFuture<ResultWithFields> collect(int hash) {
			throw new UnsupportedOperationException();
		}

		@RedirectToServer
		public RedirectFuture<ResultWithFields> fetch(int hash, long arg) {
			throw new UnsupportedOperationException();
		}
	}

	@TempDir
	Path tempDir;

	/** 抽象容器字段decode必须判空后new兜底；具体类型保持无条件new；已初始化不覆盖。 */
	@Test
	public void testAbstractContainerFieldNullGuard() throws Exception {
		var fields = fieldsOf(ResultWithFields.class);
		var encode = new StringBuilderCs();
		var decode = new StringBuilderCs();
		Gen.instance.genEncode(encode, "", "bb", "mask", "input.", fields, null);
		Gen.instance.genDecode(decode, "", "bb", "mask", "out.", fields);
		var codec = GeneratedCodecSupport.compile("GeneratedContainerCodec",
				"public static void copy(ByteBuffer bb, TestRedirectAllResultFieldInit.ResultWithFields input,"
				+ "TestRedirectAllResultFieldInit.ResultWithFields out) { {" + encode + "} " + decode + "}");
		var input = new ResultWithFields();
		input.xs = List.of(11L, 12L);
		input.ys.add(23L);
		input.zs = new java.util.ArrayList<>(List.of(34L));
		input.m0 = java.util.Map.of(45L, "value");
		var out = new ResultWithFields();
		var initialized = out.ys;
		initialized.add(-1L);
		var buffer = ByteBuffer.Allocate();
		codec.getMethod("copy", ByteBuffer.class, ResultWithFields.class, ResultWithFields.class)
				.invoke(null, buffer, input, out);
		Assertions.assertSame(initialized, out.ys);
		Assertions.assertEquals(input.xs, out.xs);
		Assertions.assertEquals(input.ys, out.ys);
		Assertions.assertEquals(input.zs, out.zs);
		Assertions.assertEquals(input.m0, out.m0);
		Assertions.assertEquals(0, buffer.size());
	}

	/** T1：抽象Serializable结果字段未初始化生成期拒绝；声明处初始化的允许。 */
	@Test
	public void testAbstractSerializableFieldFailFast() throws Exception {
		var ex = Assertions.assertThrows(UnsupportedOperationException.class,
				() -> Gen.instance.genDecode(new StringBuilderCs(), "", "_b_", "_m_", "_r_.",
						fieldsOf(ResultAbstractFieldNotInit.class)));
		Assertions.assertTrue(ex.getMessage().contains("not initialized"), ex.getMessage());
		Assertions.assertTrue(ex.getMessage().contains("bad"), "报错须指明字段: " + ex.getMessage());

		var sb = new StringBuilderCs();
		Gen.instance.genDecode(sb, "", "_b_", "_m_", "_r_.", fieldsOf(ResultAbstractFieldInit.class));
		var dec = sb.toString();
		Assertions.assertTrue(dec.contains("_r_.good.decode(_b_);"), "已初始化抽象字段原位decode");
		Assertions.assertFalse(dec.contains("new Zeze.Arch.Gen.TestRedirectAllResultFieldInit.AbstractResultBean"),
				"不得对抽象字段生成new");
	}

	/** RedirectAll结果解码与RedirectHash/ToServer应答回调共用同一genDecode：生成产物内均须带守卫。 */
	@Test
	public void abstractBeanKeyFieldRequiresConcreteType() throws Exception {
		var fields = fieldsOf(ResultWithAbstractKey.class);
		var encodeError = Assertions.assertThrows(UnsupportedOperationException.class,
				() -> Gen.instance.genEncode(new StringBuilderCs(), "", "_b_", "_m_", "_r_.", fields, null));
		var decodeError = Assertions.assertThrows(UnsupportedOperationException.class,
				() -> Gen.instance.genDecode(new StringBuilderCs(), "", "_b_", "_m_", "_r_.", fields));
		Assertions.assertTrue(decodeError.getMessage().contains("concrete BeanKey type"));
		Assertions.assertTrue(decodeError.getMessage().contains("field 'key'"));
		Assertions.assertTrue(encodeError.getMessage().contains("BeanKey"));
		Assertions.assertTrue(encodeError.getMessage().contains("key"));
	}

	@Test
	public void testGeneratedModuleDecoderHasGuard() throws Exception {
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
		for (var method : List.of("collect", "fetch")) {
			var start = content.indexOf(" " + method + "(");
			Assertions.assertTrue(start >= 0, method);
			var end = content.indexOf("\n    }", start);
			var body = content.substring(start, end);
			Assertions.assertTrue(body.matches("(?s).*if\\s*\\(\\s*\\w+\\.xs\\s*==\\s*null\\s*\\).*"),
					method + " 的解码分支必须处理未初始化的 xs");
		}
	}

	private static List<Field> fieldsOf(Class<?> cls) {
		return List.of(cls.getFields());
	}
}
