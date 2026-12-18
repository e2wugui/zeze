package Zeze.Util;

import org.jspecify.annotations.Nullable;
import harness.Fast;
import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.Test;

import Zeze.Util.Json;

/**
 * 非有限 double（Infinity/NaN）必须能被框架自身写出的文本还原（见 FND-U1-4）：
 * JsonWriter 对非有限 double 输出 Infinity/-Infinity/NaN（类头声明支持 JSON5 词法），
 * 修复前 typed 的 double/float 字段读回全部变成 0.0。
 */
@Fast
public final class TestJsonNonFinite {
	static class B {
		double d;
		float f;
		@Nullable Double dd;
		@Nullable Float ff;
		int i;
	}

	@Test
	public void testParseInfinity() throws ReflectiveOperationException {
		checkParsed("Infinity", Double.POSITIVE_INFINITY);
		checkParsed("-Infinity", Double.NEGATIVE_INFINITY);
		checkParsed("+Infinity", Double.POSITIVE_INFINITY);
	}

	@Test
	public void testParseNaN() throws ReflectiveOperationException {
		checkParsed("NaN", Double.NaN);
	}

	private static void checkParsed(String literal, double expected) throws ReflectiveOperationException {
		var bean = Json.parse("{\"d\":" + literal + "}", B.class);
		assertNotNull(bean, literal);
		assertEquals(expected, bean.d, literal);
	}

	@Test
	public void testFloatAndWrapFields() throws ReflectiveOperationException {
		B b = Json.parse("{\"f\":Infinity,\"ff\":-Infinity,\"dd\":NaN}", B.class);
		assertNotNull(b);
		assertEquals(Float.POSITIVE_INFINITY, b.f);
		assertNotNull(b.ff);
		assertEquals(Float.NEGATIVE_INFINITY, (float)b.ff);
		assertNotNull(b.dd);
		assertTrue(b.dd.isNaN());
	}

	@Test
	public void testNextFieldKept() throws ReflectiveOperationException {
		// 非有限词法后 pos 必须停在词尾，后继字段不受影响
		B b = Json.parse("{\"d\":NaN,\"i\":5,\"f\":Infinity}", B.class);
		assertNotNull(b);
		assertTrue(Double.isNaN(b.d));
		assertEquals(5, b.i);
		assertEquals(Float.POSITIVE_INFINITY, b.f);
	}

	@Test
	public void testRoundTrip() throws ReflectiveOperationException {
		checkRoundTrip(Double.POSITIVE_INFINITY, "Infinity");
		checkRoundTrip(Double.NEGATIVE_INFINITY, "-Infinity");
		checkRoundTrip(Double.NaN, "NaN");
	}

	private static void checkRoundTrip(double value, String literal) throws ReflectiveOperationException {
		var bean = new B();
		bean.d = value;
		var json = Json.toCompactString(bean);
		assertEquals("{\"d\":" + literal + ",\"f\":0.0,\"i\":0}", json);
		var restored = Json.parse(json, B.class);
		assertNotNull(restored);
		assertEquals(value, restored.d, literal);
	}

	@Test
	public void testFiniteUnaffected() throws ReflectiveOperationException {
		B b = Json.parse("{\"d\":-1.5e10,\"i\":7}", B.class);
		assertNotNull(b);
		assertEquals(-1.5e10, b.d);
		assertEquals(7, b.i);
	}

	public static void main(String[] args) throws ReflectiveOperationException {
		var t = new TestJsonNonFinite();
		t.testParseInfinity();
		t.testParseNaN();
		t.testFloatAndWrapFields();
		t.testNextFieldKept();
		t.testRoundTrip();
		t.testFiniteUnaffected();
		System.out.println(t.getClass().getSimpleName() + ": 6 tests OK!");
	}
}
