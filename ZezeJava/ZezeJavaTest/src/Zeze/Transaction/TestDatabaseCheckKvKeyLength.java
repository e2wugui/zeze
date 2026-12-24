package Zeze.Transaction;

import Zeze.Builtin.AutoKey.BSeedKey;
import Zeze.Builtin.AutoKey.tAutoKeys;
import Zeze.Builtin.Collections.DepartmentTree.tDepartment;
import Zeze.Builtin.Game.Online.tOnline;
import Zeze.Builtin.Timer.BAccountClientId;
import Zeze.Builtin.Timer.tAccountOfflineTimers;
import Zeze.Net.Binary;
import Zeze.Serialize.ByteBuffer;
import demo.Module1.tAutoKeyRandom;
import harness.Fast;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

/**
 * Database.checkKvKeyLength 及其 fast-path 变体、ByteBuffer.encodeString/encodeBinary
 * 与生成表 checkKeyLength/encodeKey 预分配的边界回归。
 * eMaxKeyLength 是全后端统一的 KV key 预算，超限在入口抛含表名与长度的 IllegalArgumentException，等长放行。
 */
@Fast
public class TestDatabaseCheckKvKeyLength {
	private static void assertTooLarge(String tableName, long expectedLen, Runnable action) {
		var ex = Assertions.assertThrows(IllegalArgumentException.class, action::run);
		var msg = ex.getMessage();
		Assertions.assertNotNull(msg);
		Assertions.assertTrue(msg.contains(tableName), msg);
		Assertions.assertTrue(msg.contains(String.valueOf(expectedLen)), msg);
		Assertions.assertTrue(msg.contains(String.valueOf(Database.eMaxKeyLength)), msg);
	}

	private static void assertExactEncodeString(String s) {
		var expected = ByteBuffer.Allocate();
		expected.WriteString(s);
		var actual = ByteBuffer.encodeString(s);
		Assertions.assertEquals(expected, actual);
		Assertions.assertEquals(actual.WriteIndex, actual.Bytes.length, "encodeString should allocate exact size");
	}

	private static void assertExactEncodeBinary(Binary b) {
		var expected = ByteBuffer.Allocate();
		expected.WriteBinary(b);
		var actual = ByteBuffer.encodeBinary(b);
		Assertions.assertEquals(expected, actual);
		Assertions.assertEquals(actual.WriteIndex, actual.Bytes.length, "encodeBinary should allocate exact size");
	}

	private static void assertExactEncodeBool(boolean b) {
		var expected = ByteBuffer.Allocate();
		expected.WriteBool(b);
		var actual = ByteBuffer.encodeBool(b);
		Assertions.assertEquals(expected, actual);
		Assertions.assertEquals(actual.WriteIndex, actual.Bytes.length, "encodeBool should allocate exact size");
	}

	private static void assertExactEncodeInt(int v) {
		var expected = ByteBuffer.Allocate();
		expected.WriteInt(v);
		var actual = ByteBuffer.encodeInt(v);
		Assertions.assertEquals(expected, actual);
		Assertions.assertEquals(actual.WriteIndex, actual.Bytes.length, "encodeInt should allocate exact size for " + v);
	}

	private static void assertExactEncodeLong(long v) {
		var expected = ByteBuffer.Allocate();
		expected.WriteLong(v);
		var actual = ByteBuffer.encodeLong(v);
		Assertions.assertEquals(expected, actual);
		Assertions.assertEquals(actual.WriteIndex, actual.Bytes.length, "encodeLong should allocate exact size for " + v);
	}

	@Test
	public void testBoundary() {
		Database.checkKvKeyLength("t1", ByteBuffer.Wrap(new byte[Database.eMaxKeyLength]));
		assertTooLarge("t1", Database.eMaxKeyLength + 1L,
				() -> Database.checkKvKeyLength("t1", ByteBuffer.Wrap(new byte[Database.eMaxKeyLength + 1])));

		Database.checkKvKeyLength("t1", (long)Database.eMaxKeyLength);
		assertTooLarge("t1", Database.eMaxKeyLength + 1L,
				() -> Database.checkKvKeyLength("t1", Database.eMaxKeyLength + 1L));
		assertTooLarge("t1", Integer.MAX_VALUE + 5L,
				() -> Database.checkKvKeyLength("t1", Integer.MAX_VALUE + 5L));
	}

	@Test
	public void testStringKeyBoundary() {
		Database.checkKvStringKeyLength("ts", "");
		Database.checkKvStringKeyLength("ts", "a".repeat(299));
		Database.checkKvStringKeyLength("ts", "a".repeat(300));
		Database.checkKvStringKeyLength("ts", "a".repeat(898)); // 2 + 898 = 900
		assertTooLarge("ts", 901L, () -> Database.checkKvStringKeyLength("ts", "a".repeat(899)));

		// 3 字节 UTF-8 字符
		Database.checkKvStringKeyLength("ts", "\u4e2d".repeat(299)); // 2 + 897 = 899
		assertTooLarge("ts", 902L, () -> Database.checkKvStringKeyLength("ts", "\u4e2d".repeat(300)));

		// 4 字节 UTF-8 代理对
		String emoji = "\uD83D\uDE00";
		Database.checkKvStringKeyLength("ts", emoji.repeat(224)); // 2 + 896 = 898
		assertTooLarge("ts", 902L, () -> Database.checkKvStringKeyLength("ts", emoji.repeat(225)));

		// 孤立代理（按 U+FFFD = 3 字节计）
		Database.checkKvStringKeyLength("ts", "\uD800".repeat(299)); // 2 + 897 = 899
		assertTooLarge("ts", 902L, () -> Database.checkKvStringKeyLength("ts", "\uD800".repeat(300)));
	}

	@Test
	public void testBinaryKeyBoundary() {
		Database.checkKvBinaryKeyLength("tb", Binary.Empty);
		Database.checkKvBinaryKeyLength("tb", new Binary(new byte[898])); // 2 + 898 = 900
		assertTooLarge("tb", 901L, () -> Database.checkKvBinaryKeyLength("tb", new Binary(new byte[899])));
	}

	@Test
	public void testExactEncodeHelpers() {
		assertExactEncodeString(null);
		assertExactEncodeString("");
		assertExactEncodeString("hello");
		assertExactEncodeString("a".repeat(127));
		assertExactEncodeString("a".repeat(128));
		assertExactEncodeString("\u4e2d\uD83D\uDE00\uD800");

		assertExactEncodeBinary(Binary.Empty);
		assertExactEncodeBinary(new Binary(new byte[1]));
		assertExactEncodeBinary(new Binary(new byte[127]));
		assertExactEncodeBinary(new Binary(new byte[128]));
		assertExactEncodeBinary(new Binary(new byte[898]));

		assertExactEncodeBool(false);
		assertExactEncodeBool(true);

		int[] intBoundaries = {
			0, 1, -1, 0x3f, 0x40, -0x40, -0x41,
			0x1fff, 0x2000, -0x2000, -0x2001,
			0xf_ffff, 0x10_0000, -0x10_0000, -0x10_0001,
			0x7ff_ffff, 0x800_0000, -0x800_0000, -0x800_0001,
			Integer.MIN_VALUE, Integer.MAX_VALUE
		};
		for (int v : intBoundaries)
			assertExactEncodeInt(v);

		long[] longBoundaries = {
			0L, 1L, -1L, 0x3fL, 0x40L, -0x40L, -0x41L,
			0x1fffL, 0x2000L, -0x2000L, -0x2001L,
			0xf_ffffL, 0x10_0000L, -0x10_0000L, -0x10_0001L,
			0x7ff_ffffL, 0x800_0000L, -0x800_0000L, -0x800_0001L,
			0x3_ffff_ffffL, 0x4_0000_0000L, -0x4_0000_0000L, -0x4_0000_0001L,
			0x1ff_ffff_ffffL, 0x200_0000_0000L, -0x200_0000_0000L, -0x200_0000_0001L,
			0xffff_ffff_ffffL, 0x1_0000_0000_0000L, -0x1_0000_0000_0000L, -0x1_0000_0000_0001L,
			0x7f_ffff_ffff_ffffL, 0x80_0000_0000_0000L, -0x80_0000_0000_0000L, -0x80_0000_0000_0001L,
			Long.MIN_VALUE, Long.MAX_VALUE
		};
		for (long v : longBoundaries)
			assertExactEncodeLong(v);
	}

	private static <K extends Comparable<K>> void checkTableKey(TableX<K, ?> table, String tableName, K key) {
		table.checkKeyLength(tableName, key);
	}

	private static int keyCheckMode(TableX<?, ?> table) {
		return table.getKeyCheckMode();
	}

	@Test
	public void testGeneratedTablesKeyCheckAndPreAlloc() {
		var longTable = new tOnline();
		Assertions.assertEquals(TableX.KEY_CHECK_SAFE, keyCheckMode(longTable));
		checkTableKey(longTable, "dyn_online", Long.MIN_VALUE);
		checkTableKey(longTable, "dyn_online", Long.MAX_VALUE);
		var encodedLong = longTable.encodeKey(1234567890123L);
		Assertions.assertEquals(encodedLong.WriteIndex, encodedLong.Bytes.length);

		var strTable = new tDepartment();
		Assertions.assertEquals(TableX.KEY_CHECK_STRING, keyCheckMode(strTable));
		checkTableKey(strTable, "dyn_dept", "a".repeat(898));
		assertTooLarge("dyn_dept", 901L, () -> checkTableKey(strTable, "dyn_dept", "a".repeat(899)));
		var encodedStr = strTable.encodeKey("dept-\u4e2d");
		Assertions.assertEquals(encodedStr.WriteIndex, encodedStr.Bytes.length);

		var binTable = new tAutoKeyRandom();
		Assertions.assertEquals(TableX.KEY_CHECK_BINARY, keyCheckMode(binTable));
		checkTableKey(binTable, "dyn_bin", new Binary(new byte[898]));
		assertTooLarge("dyn_bin", 901L, () -> checkTableKey(binTable, "dyn_bin", new Binary(new byte[899])));
		var encodedBin = binTable.encodeKey(new Binary(new byte[20]));
		Assertions.assertEquals(encodedBin.WriteIndex, encodedBin.Bytes.length);

		var seedTable = new tAutoKeys();
		Assertions.assertEquals(TableX.KEY_CHECK_CUSTOM, keyCheckMode(seedTable));
		var seedKey = new BSeedKey(42, "order");
		checkTableKey(seedTable, "dyn_seed", seedKey);
		var encodedSeed = seedTable.encodeKey(seedKey);
		Assertions.assertEquals(seedKey, seedTable.decodeKey(encodedSeed));

		// 反序列化构造绕过 BeanKey 带参构造的 256 限制：验证双 String BeanKey 不会被误放行。
		var raw = ByteBuffer.Allocate();
		raw.WriteTag(0, 1, ByteBuffer.BYTES);
		raw.WriteString("a".repeat(450));
		raw.WriteTag(1, 2, ByteBuffer.BYTES);
		raw.WriteString("b".repeat(450));
		raw.WriteByte(0);
		var decodedSize = raw.size();
		var overlongBeanKey = BAccountClientId.readFrom(raw);
		var acctTable = new tAccountOfflineTimers();
		Assertions.assertEquals(TableX.KEY_CHECK_CUSTOM, keyCheckMode(acctTable));
		assertTooLarge("dyn_acct", decodedSize, () -> checkTableKey(acctTable, "dyn_acct", overlongBeanKey));
	}
}
