package Zeze.Util;
import harness.Fast;
import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.Test;

import Zeze.Util.Json;
import Zeze.Util.JsonWriter;
import Zeze.Util.LongConcurrentHashMap;
import Zeze.Util.LongHashMap;

/**
 * 块边界回归：LongHashMap/LongConcurrentHashMap 的 key writer 在 4096 字节块边界上对
 * 19~20 位 long key 的 ensure 预留不足（原 12~15，实际最多需要 24），触发 AIOOBE。
 * 每条定长记录使 pos 以固定步长扫过整个块周期，覆盖全部 [ensure值,实际需要值) 危险窗口，
 * 保证确定性命中（见 FND-U1-1 分析）。
 */
@Fast
public final class TestJsonLongKey {
	static class BeanL {
		final LongHashMap<String> m = new LongHashMap<>();
	}

	static class BeanC {
		final LongConcurrentHashMap<String> m = new LongConcurrentHashMap<>();
	}

	// 19 位十进制的 key（1000000000000000000..1000000000000002099），分别使用单字符及五字符等宽值，保证每条记录等长
	private static final int COUNT = 2100;
	private static final long KEY_BASE = 1_000_000_000_000_000_000L;

	private static String value(int i, boolean single) {
		// 单字节保持原来4096字节块的步长；另一组逐键唯一，防止错配。
		return single ? "x" : Integer.toString(10_000 + i);
	}

	private static void fill(LongHashMap<String> m, boolean single) {
		for (int i = 0; i < COUNT; i++)
			m.put(KEY_BASE + i, value(i, single));
	}

	private static void fill(LongConcurrentHashMap<String> m, boolean single) {
		for (int i = 0; i < COUNT; i++)
			m.put(KEY_BASE + i, value(i, single));
	}

	private static void check(String json, boolean single) throws ReflectiveOperationException {
		BeanL l = Json.parse(json, BeanL.class);
		assertNotNull(l);
		assertEquals(COUNT, l.m.size());
		for (int i = 0; i < COUNT; i++)
			assertEquals(value(i, single), l.m.get(KEY_BASE + i), "key " + (KEY_BASE + i));
	}

	@Test
	public void testLongHashMapCompact() throws ReflectiveOperationException {
		for (boolean single : new boolean[]{true, false}) {
			var b = new BeanL();
			fill(b.m, single);
			// 修复前：单字符值约 26 字节/条扫过 4096 字节块时，某条 key 的 pos 落入 [14,23) 窗口 → AIOOBE
			check(Json.toCompactString(b), single);
		}
	}

	@Test
	public void testLongHashMapNoQuote() throws ReflectiveOperationException {
		for (boolean single : new boolean[]{true, false}) {
			var b = new BeanL();
			fill(b.m, single);
			String json = new JsonWriter().setFlags(JsonWriter.FLAG_NO_QUOTE_KEY).write(b).toString();
			check(json, single);
		}
	}

	@Test
	public void testLongHashMapPretty() throws ReflectiveOperationException {
		for (boolean single : new boolean[]{true, false}) {
			var b = new BeanL();
			fill(b.m, single);
			String json = new JsonWriter().setFlags(JsonWriter.FLAG_PRETTY_FORMAT).write(b).toString();
			check(json, single);
			// pretty+noQuote：危险窗口为 [13,22)
			json = new JsonWriter()
					.setFlags(JsonWriter.FLAG_PRETTY_FORMAT | JsonWriter.FLAG_NO_QUOTE_KEY).write(b).toString();
			check(json, single);
		}
	}

	@Test
	public void testLongConcurrentHashMap() throws ReflectiveOperationException {
		for (boolean single : new boolean[]{true, false}) {
			var b = new BeanC();
			fill(b.m, single);
			BeanC c = Json.parse(Json.toCompactString(b), BeanC.class);
			assertNotNull(c);
			assertEquals(COUNT, c.m.size());
			for (int i = 0; i < COUNT; i++)
				assertEquals(value(i, single), c.m.get(KEY_BASE + i), "key " + (KEY_BASE + i));

			String json = new JsonWriter()
					.setFlags(JsonWriter.FLAG_PRETTY_FORMAT | JsonWriter.FLAG_NO_QUOTE_KEY).write(b).toString();
			c = Json.parse(json, BeanC.class);
			assertNotNull(c);
			assertEquals(COUNT, c.m.size());
			for (int i = 0; i < COUNT; i++)
				assertEquals(value(i, single), c.m.get(KEY_BASE + i), "key " + (KEY_BASE + i));
		}
	}

	public static void main(String[] args) throws ReflectiveOperationException {
		var t = new TestJsonLongKey();
		t.testLongHashMapCompact();
		t.testLongHashMapNoQuote();
		t.testLongHashMapPretty();
		t.testLongConcurrentHashMap();
		System.out.println(t.getClass().getSimpleName() + ": 4 tests OK!");
	}
}
