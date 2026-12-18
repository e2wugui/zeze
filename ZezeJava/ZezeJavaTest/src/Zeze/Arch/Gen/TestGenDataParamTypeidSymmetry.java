package Zeze.Arch.Gen;

import org.jspecify.annotations.Nullable;

import java.lang.reflect.Field;
import java.util.List;

import Zeze.Arch.Online;
import Zeze.Serialize.ByteBuffer;
import Zeze.Transaction.Bean;
import Zeze.Transaction.Data;
import Zeze.Util.StringBuilderCs;
import demo.Module1.BValue;
import harness.Fast;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

/**
 * FND8-82回归：Data形参encode不写typeId、decode却按typeId经工厂反建——非默认Data时
 * 首字节被当typeId消费，查表miss抛误导性异常；全默认Data时typeId读0命中EmptyBean.Data，
 * 吞掉后续参数字节静默乱解。
 * 修复：encode对Data（与Bean同款）先WriteLong(typeId())再写编码体，与decode配对。
 * <p>
 * 双层断言：①运行生成编解码器并独立检查线上字节（Bean与已知类型作护栏）；
 * ②真实Data类按修复后线格式round-trip，覆盖非默认与全默认两种形态。
 */
@Fast
public class TestGenDataParamTypeidSymmetry {

	/** Data与Bean静态类型形参/结果字段的载体：走Serializable分支的两条路径。 */
	@SuppressWarnings("unused")
	public static class Fixture {
		public @Nullable Bean bean; // 既有对称路径护栏
		public @Nullable Data row; // 缺陷路径
		public int plain; // 已知序列化器路径护栏
	}

	/** 生成源码对称性：Data的encode必须补写typeId（修复前只有encode行）。 */
	@Test
	public void testGeneratedSourceSymmetric() throws Exception {
		List<Field> fields = List.of(Fixture.class.getField("bean"), Fixture.class.getField("row"),
				Fixture.class.getField("plain"));

		var sbEnc = new StringBuilderCs();
		Gen.instance.genEncode(sbEnc, "", "_b_", "_m_", "", fields, null);
		var sbDec = new StringBuilderCs();
		Gen.instance.genDecode(sbDec, "", "_b_", "_m_", "out.", fields);
		var codec = GeneratedCodecSupport.compile("GeneratedDataCodec",
				"public static void encode(ByteBuffer _b_, Zeze.Transaction.Bean bean, Zeze.Transaction.Data row, int plain) {"
				+ sbEnc + "} public static void decode(ByteBuffer _b_, TestGenDataParamTypeidSymmetry.Fixture out) {"
				+ sbDec + "}");
		var bean = new BValue();
		bean.setLong2(23);
		var row = new BValue.Data();
		row.setLong2(47);
		var encoded = ByteBuffer.Allocate();
		codec.getMethod("encode", ByteBuffer.class, Bean.class, Data.class, int.class)
				.invoke(null, encoded, bean, row, 91);
		var expected = ByteBuffer.Allocate();
		expected.WriteULong(0);
		expected.WriteLong(bean.typeId());
		bean.encode(expected);
		expected.WriteLong(row.typeId());
		row.encode(expected);
		expected.WriteLong(91);
		Assertions.assertArrayEquals(expected.Copy(), encoded.Copy(), "掩码、Bean 与 Data 的类型前缀、内容及尾参数");
		var out = new Fixture();
		codec.getMethod("decode", ByteBuffer.class, Fixture.class).invoke(null, expected, out);
		Assertions.assertEquals(23, Assertions.assertInstanceOf(BValue.class, out.bean).getLong2());
		Assertions.assertEquals(47, Assertions.assertInstanceOf(BValue.Data.class, out.row).getLong2());
		Assertions.assertEquals(91, out.plain);
		Assertions.assertEquals(0, expected.size());
	}

	/** 修复后线格式round-trip：typeId前缀+编码体，decode工厂反建，非默认与全默认Data均闭合。 */
	@Test
	public void testWireRoundTrip() throws Exception {
		// 非默认Data：修复前该形态decode首字节被当typeId→查表miss→误导性异常
		var data = new BValue.Data();
		data.setInt_1(882);
		data.setLong2(882882L);
		data.setString3("paramsym");
		assertRoundTrip(data);

		// 全默认Data：encode体恰为终止符0x00；修复前typeId读0命中EmptyBean.Data吞掉后续字节
		assertRoundTrip(new BValue.Data());
	}

	private static void assertRoundTrip(Data data) throws Exception {
		// 按修复后生成的encode序列：WriteLong(typeId()) + encode(bb)
		var bb = ByteBuffer.Allocate();
		bb.WriteLong(data.typeId());
		data.encode(bb);

		// 按修复后生成的decode序列：createDataFromSpecialTypeId(ReadLong()) + decode(bb)
		var reader = ByteBuffer.Wrap(bb.Bytes, 0, bb.WriteIndex);
		var decoded = Online.beanFactory.createDataFromSpecialTypeId(reader.ReadLong());
		decoded.decode(reader);
		Assertions.assertEquals(reader.WriteIndex, reader.ReadIndex, "解码后读指针应恰好在编码体末尾");

		var bb2 = ByteBuffer.Allocate();
		bb2.WriteLong(decoded.typeId());
		decoded.encode(bb2);
		Assertions.assertArrayEquals(java.util.Arrays.copyOf(bb.Bytes, bb.WriteIndex),
				java.util.Arrays.copyOf(bb2.Bytes, bb2.WriteIndex), "round-trip字节必须一致");
		Assertions.assertEquals(BValue.Data.class, decoded.getClass(), "必须反建出真实Data类型");
	}
}
