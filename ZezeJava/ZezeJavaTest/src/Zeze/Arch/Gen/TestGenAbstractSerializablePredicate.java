package Zeze.Arch.Gen;

import java.lang.reflect.Method;
import java.lang.reflect.Parameter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import Zeze.AppBase;
import Zeze.Application;
import Zeze.Arch.RedirectAll;
import Zeze.Arch.RedirectAllFuture;
import Zeze.Arch.RedirectFuture;
import Zeze.Arch.RedirectResult;
import Zeze.Arch.RedirectToServer;
import Zeze.Serialize.ByteBuffer;
import Zeze.Transaction.Bean;
import Zeze.Transaction.Data;
import Zeze.Util.StringBuilderCs;
import demo.Module1.BValue;
import harness.Fast;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.io.TempDir;

/**
 * FND8-83回归：抽象Serializable形参/元素的编解码资格判定原先不对称——decode侧对抽象
 * Zeze Serializable形参无条件生成new 抽象类()（源码不可编译）；容器兜底Java序列化时
 * 元素不是java.io.Serializable，运行时才炸。
 * 修复：encode/decode共用checkGenElement谓词（抽象形参生成期拒绝；容器兜底要求元素
 * java.io.Serializable）；MethodOverride结果类型补!isAbstract与构造器检查；文件模式
 * 写盘前试编译（tryCompile参数开启）。
 */
@Fast
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
public class TestGenAbstractSerializablePredicate {

	/** 抽象Zeze Serializable形参：decode侧无法反建实例（缺陷主体）。 */
	public abstract static class AbstractBeanParam extends Bean {
	}

	/** 具体Zeze Serializable形参：合法形态护栏。 */
	public static class ConcreteBeanParam extends Bean {
		public long value;

		@Override
		public void encode(Zeze.Serialize.ByteBuffer bb) {
			bb.WriteLong(value);
		}

		@Override
		public void decode(Zeze.Serialize.IByteBuffer bb) {
			value = bb.ReadLong();
		}
	}

	/** 既非Zeze Serializable也非java.io.Serializable的元素。 */
	public static class PlainPojo {
	}

	/** 抽象但实现java.io.Serializable的元素：容器可走Java序列化兜底（运行时按实际子类）。 */
	public abstract static class AbstractJavaSer implements java.io.Serializable {
	}

	@SuppressWarnings("unused")
	public static class ModuleSignatures {
		public void mAbstractBean(int hash, AbstractBeanParam p) {
		}

		public void mBeanPoly(int hash, Bean p) {
		}

		public void mData(int hash, Data p) {
		}

		public void mConcreteBean(int hash, ConcreteBeanParam p) {
		}

		public void mString(int hash, String s) {
		}

		public void mListAbstract(int hash, ArrayList<AbstractBeanParam> ps) {
		}

		public void mListPlain(int hash, ArrayList<PlainPojo> ps) {
		}

		public void mListJavaSer(int hash, ArrayList<AbstractJavaSer> ps) {
		}

		public void mListKnownElem(int hash, List<Long> ps) {
		}

		public void mMapAbstractValue(int hash, java.util.HashMap<Long, AbstractBeanParam> ps) {
		}
	}

	private Class<?> codec;

	@BeforeAll
	void compileParameters() throws Exception {
		codec = compileCodec("mBeanPoly", "mData", "mConcreteBean", "mString", "mListKnownElem", "mListJavaSer");
	}

	private static Parameter inputParam(String methodName) {
		for (Method m : ModuleSignatures.class.getDeclaredMethods()) {
			if (m.getName().equals(methodName) && m.getParameterCount() == 2)
				return m.getParameters()[1];
		}
		throw new AssertionError("method not found: " + methodName);
	}

	private static List<Parameter> paramsOf(String methodName) {
		return List.of(inputParam(methodName));
	}

	/** 抽象Zeze Serializable形参：encode与decode两侧都必须生成期拒绝，报错含方法/形参上下文。 */
	@Test
	public void testAbstractSerializableParamRejected() {
		var paramName = inputParam("mAbstractBean").getName();
		for (var useEncode : new boolean[]{true, false}) {
			var ex = Assertions.assertThrows(UnsupportedOperationException.class,
					() -> runGen(useEncode, paramsOf("mAbstractBean")),
					(useEncode ? "encode" : "decode") + "侧必须拒绝抽象Serializable形参");
			Assertions.assertTrue(ex.getMessage().contains(ModuleSignatures.class.getName()), "报错须含模块类名");
			Assertions.assertTrue(ex.getMessage().contains("mAbstractBean"), "报错须含方法名");
			Assertions.assertTrue(ex.getMessage().contains(paramName), "报错须含形参名: " + ex.getMessage());
			Assertions.assertTrue(ex.getMessage().contains("#1"), "报错须含形参序号");
			Assertions.assertTrue(ex.getMessage().contains(AbstractBeanParam.class.getName()), "报错须含类型名");
		}
	}

	/** 合法形态护栏：多态Bean/Data通道、具体Bean、String、已知元素容器全部照常生成。 */
	@Test
	public void testLegalFormsStillGenerate() throws Exception {
		var bean = new BValue();
		bean.setLong2(123);
		var data = new BValue.Data();
		data.setLong2(456);
		var concrete = new ConcreteBeanParam();
		concrete.value = 789;
		Assertions.assertEquals(123, ((BValue)roundTrip(codec, "mBeanPoly", bean)).getLong2());
		Assertions.assertEquals(456, ((BValue.Data)roundTrip(codec, "mData", data)).getLong2());
		Assertions.assertEquals(789, ((ConcreteBeanParam)roundTrip(codec, "mConcreteBean", concrete)).value);
		Assertions.assertEquals("hello", roundTrip(codec, "mString", "hello"));
		var values = List.of(17L, -1L);
		Assertions.assertEquals(values, roundTrip(codec, "mListKnownElem", values));
	}

	private static Class<?> compileCodec(String... names) throws Exception {
		var body = new StringBuilder();
		for (var name : names) {
			var p = inputParam(name);
			var encode = new StringBuilderCs();
			Gen.instance.genEncode(encode, "", "bb", "mask", "", List.of(p), null);
			var decode = new StringBuilderCs();
			Gen.instance.genLocalVariable(decode, "", p);
			Gen.instance.genDecode(decode, "", "bb", "mask", "", List.of(p));
			body.append("public static void write").append(name).append("(ByteBuffer bb, ")
					.append(Gen.instance.getTypeName(p.getParameterizedType())).append(' ').append(p.getName())
					.append(") {").append(encode).append("} public static Object read").append(name)
					.append("(ByteBuffer bb) {").append(decode).append("return ").append(p.getName()).append(";}");
		}
		return GeneratedCodecSupport.compile("GeneratedParameters", body.toString());
	}

	private static Object roundTrip(Class<?> codec, String name, Object value) throws Exception {
		var bb = ByteBuffer.Allocate();
		codec.getMethod("write" + name, ByteBuffer.class, inputParam(name).getType()).invoke(null, bb, value);
		var decoded = codec.getMethod("read" + name, ByteBuffer.class).invoke(null, bb);
		Assertions.assertEquals(0, bb.size(), name);
		return decoded;
	}

	/** 集合/映射的抽象Zeze Serializable或不可序列化元素：生成期拒绝且报错指明元素类型。 */
	@Test
	public void testContainerElementRejected() throws Exception {
		for (var useEncode : new boolean[]{true, false}) {
			for (var methodName : new String[]{"mListAbstract", "mListPlain", "mMapAbstractValue"}) {
				var ex = Assertions.assertThrows(UnsupportedOperationException.class,
						() -> runGen(useEncode, paramsOf(methodName)),
						methodName + (useEncode ? " encode" : " decode") + "侧必须拒绝不可编码元素");
				var elemName = methodName.equals("mMapAbstractValue")
						? AbstractBeanParam.class.getName() : methodName.equals("mListAbstract")
						? AbstractBeanParam.class.getName() : PlainPojo.class.getName();
				Assertions.assertTrue(ex.getMessage().contains(elemName),
						"报错须指明元素类型（原先报容器误导排障）: " + ex.getMessage());
			}
		}
	}

	/** java.io.Serializable元素走Java序列化兜底：允许，且decode不再对抽象元素生成new（不可编译源）。 */
	@Test
	public void testJavaSerializableElementFallback() throws Exception {
		var input = new ArrayList<AbstractJavaSer>();
		input.add(new JavaValue(37));
		var decoded = Assertions.assertInstanceOf(ArrayList.class,
				roundTrip(codec, "mListJavaSer", input));
		Assertions.assertEquals(1, decoded.size());
		var value = Assertions.assertInstanceOf(JavaValue.class, decoded.get(0));
		Assertions.assertNotSame(input.get(0), value);
		Assertions.assertEquals(37, value.number);
	}

	public static final class JavaValue extends AbstractJavaSer {
		final int number;

		JavaValue(int number) {
			this.number = number;
		}
	}

	/** 孪生：MethodOverride结果类型抽象必须fail-fast（RedirectFuture与RedirectAll两分支）。 */
	public abstract static class AbstractResult extends RedirectResult {
		public AbstractResult() {
		}
	}

	public static class ConcreteResult extends RedirectResult {
		public long value;
	}

	@SuppressWarnings("unused")
	public static class ResultSignatures {
		@RedirectToServer
		public RedirectFuture<AbstractResult> futureAbstract(int hash) {
			throw new UnsupportedOperationException();
		}

		@RedirectToServer
		public RedirectFuture<ConcreteResult> futureConcrete(int hash) {
			throw new UnsupportedOperationException();
		}

		@RedirectAll
		public RedirectAllFuture<AbstractResult> allAbstract(int hash) {
			throw new UnsupportedOperationException();
		}

		@RedirectAll
		public RedirectAllFuture<ConcreteResult> allConcrete(int hash) {
			throw new UnsupportedOperationException();
		}
	}

	@Test
	public void testAbstractResultTypeRejected() throws Exception {
		var m1 = ResultSignatures.class.getMethod("futureAbstract", int.class);
		var ex1 = Assertions.assertThrows(IllegalStateException.class,
				() -> new MethodOverride(m1, m1.getAnnotation(RedirectToServer.class)));
		Assertions.assertTrue(ex1.getMessage().split(":", 2)[0].contains("Abstract") && ex1.getMessage().contains(m1.getName()), ex1.getMessage());

		var m2 = ResultSignatures.class.getMethod("allAbstract", int.class);
		var ex2 = Assertions.assertThrows(IllegalStateException.class,
				() -> new MethodOverride(m2, m2.getAnnotation(RedirectAll.class)));
		Assertions.assertTrue(ex2.getMessage().split(":", 2)[0].contains("Abstract") && ex2.getMessage().contains(m2.getName()), ex2.getMessage());
	}

	/** 护栏：具体结果类型两分支照常通过并收集字段。 */
	@Test
	public void testConcreteResultTypeAccepted() throws Exception {
		var m1 = ResultSignatures.class.getMethod("futureConcrete", int.class);
		// >=0 恒真是空断言（2026-09-20审核）：具体类型字段必须真实收集到
		Assertions.assertFalse(new MethodOverride(m1, m1.getAnnotation(RedirectToServer.class)).resultFields.isEmpty(),
				"具体结果类型的字段必须被收集");
		var m2 = ResultSignatures.class.getMethod("allConcrete", int.class);
		Assertions.assertFalse(new MethodOverride(m2, m2.getAnnotation(RedirectAll.class)).resultFields.isEmpty(),
				"具体结果类型的字段必须被收集");
	}

	/** 文件模式试编译（第二道防线）：可编译产物正常写盘；不可编译产物写盘前拦下。 */
	@Test
	public void testFileModeTryCompile(@TempDir Path tempDir) throws Exception {
		var generator = GeneratedCodecSupport.newGenerator();
		var dummyApp = new AppBase() {
			@Override
			public @Nullable Application getZeze() {
				return null; // 文件模式只读app.getClass()匹配构造器，不触碰zeze
			}
		};

		// 正路径：顶层模块类可编译，照常写盘
		generator.generateRedirectSources(tempDir.toString(), dummyApp, new Class<?>[]{TrialCompileTopModule.class}, true);
		var goodFile = tempDir.resolve(GenModule.REDIRECT_PREFIX
				+ TrialCompileTopModule.class.getName().replace('.', '_') + ".java");
		Assertions.assertTrue(Files.exists(goodFile), "可编译产物必须写盘");

		// 负路径：嵌套fixture类的生成源码（extends含$）不可编译——写盘前必须拦下
		var ex = Assertions.assertThrows(IllegalStateException.class,
				() -> generator.generateRedirectSources(tempDir.toString(), dummyApp, new Class<?>[]{NestModule.class}, true));
		Assertions.assertTrue(String.valueOf(ex.getCause()).contains("Unable to compile")
						&& ex.getMessage().contains(NestModule.class.getName()),
				"试编译失败须带编译诊断与模块上下文: " + ex);
		var badFile = tempDir.resolve(GenModule.REDIRECT_PREFIX
				+ NestModule.class.getName().replace('.', '_') + ".java");
		Assertions.assertFalse(Files.exists(badFile), "不可编译产物不得写盘（原先写盘后脚本照样成功退出）");
	}

	/** 嵌套模块fixture：生成源码extends二进制名含$，javac必然解析失败（试编译负路径形态）。 */
	public static class NestModule {
		public static final int ModuleId = 8832;
		public static final String ModuleFullName = "TestGenAbstractSerializablePredicate.NestModule";

		@RedirectToServer
		public void ping(int serverId) {
		}
	}

	private static void runGen(boolean useEncode, List<Parameter> params) throws Exception {
		if (useEncode)
			Gen.instance.genEncode(new StringBuilderCs(), "", "_b_", "_m_", "", params, null);
		else
			Gen.instance.genDecode(new StringBuilderCs(), "", "_b_", "_m_", "", params);
	}
}
