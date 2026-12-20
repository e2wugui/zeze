package Zeze.Util;

import harness.Fast;
import harness.Regression;
import java.util.SplittableRandom;
import Zeze.Util.JsonReader;
import Zeze.Util.JsonWriter;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;

@SuppressWarnings("JavaPrintToLogpoint")
@Fast
// 方法级并发：使用局部随机源或固定输入的测试（自包含）与实例字段的 testAll 互不接触，无竞态
@Execution(ExecutionMode.CONCURRENT)
public class TestJsonWriter {
	final JsonWriter jw = new JsonWriter();
	final JsonReader Json = new JsonReader();
	int count;

	void testInt(int d) {
		jw.free().ensure(11);
		jw.write(d);
		String ss = jw.toString();
		Json.buf(jw.toBytes());
		long d2 = Json.parseInt();
		if (d != d2)
			throw new IllegalStateException("check err: " + d + " => '" + ss + "' => " + d2);
		if (jw.size() > 11)
			throw new IllegalStateException("too long size: " + d + " => '" + ss + "' => " + d2);
		count++;
	}

	@SuppressWarnings("unused")
	void testInt(int d, String s) {
		jw.free().ensure(11);
		jw.write(d);
		String ss = jw.toString();
		Json.buf(jw.toBytes());
		long d2 = Json.parseInt();
		if (d != d2)
			throw new IllegalStateException("check err: " + d + " => '" + ss + "' => " + d2);
		if (jw.size() > 11)
			throw new IllegalStateException("too long size: " + d + " => '" + ss + "' => " + d2);
		if (!ss.equals(s))
			throw new IllegalStateException("check err: " + d + " => '" + ss + "' != '" + s + "'");
		count++;
	}

	void testLong(long d) {
		if (d >= Integer.MIN_VALUE && d <= Integer.MAX_VALUE)
			testInt((int)d);
		jw.free().ensure(20);
		jw.write(d);
		String ss = jw.toString();
		Json.buf(jw.toBytes());
		long d2 = Json.parseLong();
		if (d != d2)
			throw new IllegalStateException("check err: " + d + " => '" + ss + "' => " + d2);
		if (jw.size() > 20)
			throw new IllegalStateException("too long size: " + d + " => '" + ss + "' => " + d2);
		count++;
	}

	@SuppressWarnings("unused")
	void testLong(long d, String s) {
		if (d >= Integer.MIN_VALUE && d <= Integer.MAX_VALUE)
			testInt((int)d);
		jw.free().ensure(20);
		jw.write(d);
		String ss = jw.toString();
		Json.buf(jw.toBytes());
		long d2 = Json.parseLong();
		if (d != d2)
			throw new IllegalStateException("check err: " + d + " => '" + ss + "' => " + d2);
		if (jw.size() > 20)
			throw new IllegalStateException("too long size: " + d + " => '" + ss + "' => " + d2);
		if (!ss.equals(s))
			throw new IllegalStateException("check err: " + d + " => '" + ss + "' != '" + s + "'");
		count++;
	}

	void testDouble(double d) {
		jw.free().ensure(25);
		jw.write(d);
		String ss = jw.toString();
		Json.buf(jw.toBytes());
		double d2 = Json.parseDouble();
		if (d != d2)
			throw new IllegalStateException("check err: " + d + " => '" + ss + "' => " + d2);
		if (jw.size() > 25)
			throw new IllegalStateException("too long size: " + d + " => '" + ss + "' => " + d2);
		count++;
	}

	void testDouble(double d, String s) {
		jw.free().ensure(25);
		jw.write(d);
		String ss = jw.toString();
		Json.buf(jw.toBytes());
		double d2 = Json.parseDouble();
		if (d != d2)
			throw new IllegalStateException("check err: " + d + " => '" + ss + "' => " + d2);
		if (jw.size() > 25)
			throw new IllegalStateException("too long size: " + d + " => '" + ss + "' => " + d2);
		if (!ss.equals(s))
			throw new IllegalStateException("check err: " + d + " => '" + ss + "' != '" + s + "'");
		count++;
	}

	void testDouble(int maxDecimalPlaces, double d, String s) {
		testDouble(d);
		jw.free().ensure(25);
		jw.write(d, maxDecimalPlaces);
		String ss = jw.toString();
		if (!ss.equals(s))
			throw new IllegalStateException("check err: " + d + " => '" + ss + "' != '" + s + "'");
		count++;
	}

	@Test
	public void testDoubleExponentBoundaries() {
		var jw = JsonWriter.local();
		for (long e = 0; e < 2048; e++) {
			long bits = e << 52;
			checkBits(jw, bits);
			checkBits(jw, bits | 1);
			checkBits(jw, bits | Long.MIN_VALUE);
			checkBits(jw, bits | 0x000f_ffff_ffff_ffffL);
		}
	}

	@Regression
	@Test
	public void testDoubleRange() {
		final JsonWriter jw = JsonWriter.local();
		double d = 0.01;
		// 跨距采样（每10个位模式取1，覆盖整个跨度）代替连续百万次全扫，fast 车道不跑 6M 次循环
		for (int j = 0; j < 5; j++, d *= 10) {
			long dd = Double.doubleToRawLongBits(d);
			for (int i = 0; i < 100_000; i++) {
				final double f = Double.longBitsToDouble(dd + (long)i * 10);
				jw.clear().write(f);
				final String s = jw.toString();
				final double f2 = Double.parseDouble(s);
				if (f != f2)
					throw new AssertionError("testDoubleRange[" + j + "," + i + "]: " + f + " != " + f2 + ", " + s);
			}
		}
		for (int i = 0; i < 100_000; i++)
			checkBits(jw, (long)i * 10);
	}

	private static void checkBits(JsonWriter writer, long bits) {
		double value = Double.longBitsToDouble(bits);
		if (!Double.isNaN(value) && Double.doubleToRawLongBits(value) != bits)
			throw new AssertionError("invalid input bits=" + Long.toHexString(bits));
		writer.clear().write(value);
		String text = writer.toString();
		if (Double.compare(value, Double.parseDouble(text)) != 0)
			throw new AssertionError("bits=" + Long.toHexString(bits) + ", value=" + value + ", text=" + text);
	}

	@Regression
	@Test
	public void testDoubleRandom() {
		final JsonWriter jw = JsonWriter.local();
		var random = new SplittableRandom(0x5eed);
		for (int i = 0; i < 100_000; i++)
			checkBits(jw, random.nextLong());
	}

	@Test
	public void testAll() {
		testLong(0);
		testLong(1);
		testLong(-1);
		testLong(9);
		testLong(-9);
		testLong(10);
		testLong(-10);
		testLong(11);
		testLong(-11);
		testLong(Integer.MAX_VALUE);
		testLong(-Integer.MAX_VALUE);
		testLong(Integer.MIN_VALUE);
		testLong(0x8000_0000L);
		testLong(Long.MAX_VALUE);
		testLong(-Long.MAX_VALUE);
		testLong(Long.MIN_VALUE);
		for (int i = 0; i < 32; i++) {
			testLong(0x5a5a_5a5a_5a5a_5a5aL >> i);
			testLong(0xa5a5_a5a5_a5a5_a5a5L >> i);
		}

		testDouble(0.0, "0.0");
		testDouble(-0.0, "-0.0");
		testDouble(1.0, "1.0");
		testDouble(-1.0, "-1.0");
		testDouble(1.2345, "1.2345");
		testDouble(1.2345678, "1.2345678");
		testDouble(0.123456789012, "0.123456789012");
		testDouble(1234567.8, "1234567.8");
		testDouble(-79.39773355813419, "-79.39773355813419");
		testDouble(-36.973846435546875, "-36.973846435546875");
		testDouble(0.000001, "0.000001");
		testDouble(0.0000001, "1e-7");
		testDouble(1e30, "1e30");
		testDouble(1.234567890123456e30, "1.234567890123456e30");
		testDouble(5e-324, "5e-324"); // Min subnormal positive double
		testDouble(2.225073858507201e-308, "2.225073858507201e-308"); // Max subnormal positive double
		testDouble(2.2250738585072014e-308, "2.2250738585072014e-308"); // Min normal positive double
		testDouble(1.7976931348623157e308, "1.7976931348623157e308"); // Max double

		testDouble(3, 0.0, "0.0");
		testDouble(1, 0.0, "0.0");
		testDouble(3, -0.0, "-0.0");
		testDouble(3, 1.0, "1.0");
		testDouble(3, -1.0, "-1.0");
		testDouble(3, 1.2345, "1.234");
		testDouble(2, 1.2345, "1.23");
		testDouble(1, 1.2345, "1.2");
		testDouble(3, 1.2345678, "1.234");
		testDouble(3, 1.0001, "1.0");
		testDouble(2, 1.0001, "1.0");
		testDouble(1, 1.0001, "1.0");
		testDouble(3, 0.123456789012, "0.123");
		testDouble(2, 0.123456789012, "0.12");
		testDouble(1, 0.123456789012, "0.1");
		testDouble(4, 0.0001, "0.0001");
		testDouble(3, 0.0001, "0.0");
		testDouble(2, 0.0001, "0.0");
		testDouble(1, 0.0001, "0.0");
		testDouble(3, 1234567.8, "1234567.8");
		testDouble(3, 1e30, "1e30");
		testDouble(3, 5e-324, "0.0"); // Min subnormal positive double
		testDouble(3, 2.225073858507201e-308, "0.0"); // Max subnormal positive double
		testDouble(3, 2.2250738585072014e-308, "0.0"); // Min normal positive double
		testDouble(3, 1.7976931348623157e308, "1.7976931348623157e308"); // Max double
		testDouble(5, -0.14000000000000001, "-0.14");
		testDouble(4, -0.14000000000000001, "-0.14");
		testDouble(3, -0.14000000000000001, "-0.14");
		testDouble(3, -0.10000000000000001, "-0.1");
		testDouble(2, -0.10000000000000001, "-0.1");
		testDouble(1, -0.10000000000000001, "-0.1");
	}

	public static void main(String[] args) {
		TestJsonWriter t = new TestJsonWriter();
		t.testAll();
		System.out.println(t.getClass().getSimpleName() + ": " + t.count + " tests OK!");
	}
}
