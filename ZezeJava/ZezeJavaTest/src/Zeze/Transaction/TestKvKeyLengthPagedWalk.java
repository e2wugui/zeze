package Zeze.Transaction;

import org.jspecify.annotations.NullMarked;

import Zeze.Config;
import Zeze.Net.Binary;
import Zeze.Serialize.ByteBuffer;
import demo.Bean1;
import demo.Module1.tAutoKeyRandom;
import harness.Fast;
import harness.FastServerIds;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

/**
 * 带游标（exclusiveStartKey）的遍历在统一入口按存量预算 2712 护栏（挡应用侧垃圾游标，
 * 存量键全放行）；typed 读写执法在 TableX 入口按 900（见 Database.eMaxKeyLength 契约）。
 * 检查收敛在 Storage 的类型化分页入口与 TableX.walkDatabaseRaw，使用 Memory 后端验证。
 */
@Fast
@NullMarked
public class TestKvKeyLengthPagedWalk {

	private static Storage<Binary, Bean1> storage(tAutoKeyRandom table) {
		var conf = new Config.DatabaseConf();
		conf.setDatabaseUrl(FastServerIds.URL_TEST_KV_KEY_LENGTH_PAGED_WALK);
		return new Storage<>(table, new DatabaseMemory(null, conf), "test_kv_key_length");
	}

	@Test
	public void testTypedPagedWalks() throws Exception {
		var t = new tAutoKeyRandom();
		var storage = storage(t);
		var bigKey = new Binary(new byte[Database.eMaxLegacyKeyLength - 1]); // 编码含 2 字节长度头。

		Assertions.assertThrows(IllegalArgumentException.class,
				() -> storage.walk(bigKey, 1, (k, v) -> true), "walk");
		Assertions.assertThrows(IllegalArgumentException.class,
				() -> storage.walkDesc(bigKey, 1, (k, v) -> true), "walkDesc");
		Assertions.assertThrows(IllegalArgumentException.class,
				() -> storage.walkKey(bigKey, 1, k -> true), "walkKey");
		Assertions.assertThrows(IllegalArgumentException.class,
				() -> storage.walkKeyDesc(bigKey, 1, k -> true), "walkKeyDesc");

		Assertions.assertThrows(IllegalArgumentException.class,
				() -> storage.walkDatabase(bigKey, 1, (k, v) -> true), "walkDatabase");
		Assertions.assertThrows(IllegalArgumentException.class,
				() -> storage.walkDatabaseDesc(bigKey, 1, (k, v) -> true), "walkDatabaseDesc");
		Assertions.assertThrows(IllegalArgumentException.class,
				() -> storage.walkDatabaseKey(bigKey, 1, k -> true), "walkDatabaseKey");
		Assertions.assertThrows(IllegalArgumentException.class,
				() -> storage.walkDatabaseKeyDesc(bigKey, 1, k -> true), "walkDatabaseKeyDesc");
	}

	@Test
	public void testRawPagedWalks() {
		var t = new tAutoKeyRandom();
		var bigKey = ByteBuffer.Wrap(new byte[Database.eMaxLegacyKeyLength + 1]); // 读路径按存量预算执法

		Assertions.assertThrows(IllegalArgumentException.class,
				() -> t.walkDatabaseRaw(bigKey, 1, (k, v) -> true), "walkDatabaseRaw");
		Assertions.assertThrows(IllegalArgumentException.class,
				() -> t.walkDatabaseRawDesc(bigKey, 1, (k, v) -> true), "walkDatabaseRawDesc");
		Assertions.assertThrows(IllegalArgumentException.class,
				() -> t.walkDatabaseRawKey(bigKey, 1, k -> true), "walkDatabaseRawKey");
		Assertions.assertThrows(IllegalArgumentException.class,
				() -> t.walkDatabaseRawKeyDesc(bigKey, 1, k -> true), "walkDatabaseRawKeyDesc");
	}

	@Test
	public void testBoundaryKeyAllowed() throws Exception {
		var t = new tAutoKeyRandom();
		var storage = storage(t);
		// 预算按编码后的 key 长度计算；Binary 编码带 2 字节长度头。
		var maxKey = new Binary(new byte[Database.eMaxLegacyKeyLength - 2]);
		Assertions.assertEquals(Database.eMaxLegacyKeyLength, t.encodeKey(maxKey).size());

		Assertions.assertNull(storage.walk(maxKey, 1, (k, v) -> true));
		Assertions.assertNull(storage.walkKey(maxKey, 1, k -> true));
		Assertions.assertNull(storage.walkDatabase(maxKey, 1, (k, v) -> true));
		Assertions.assertNull(storage.walkDatabaseKey(maxKey, 1, k -> true));
		Assertions.assertNull(storage.find(maxKey));
	}

	@Test
	public void testFindReplaceRemove() throws Exception {
		// 执法分层（Database.eMaxKeyLength 契约）：typed 读写入口在 TableX 按 900；
		// 后端 raw 的 find/remove 不检查（删除管线必须畅通），replace 保留 900 作为
		// flush 兜底断言。这里直接打 raw 层，钉分层行为。
		var dbConf = new Config.DatabaseConf();
		dbConf.setDatabaseUrl(FastServerIds.URL_TEST_KV_KEY_LENGTH_PAGED_WALK);
		var db = new DatabaseMemory(null, dbConf);
		var name = "legacy_find_remove";
		var rawTable = db.openTable(name, 1);
		var t = new tAutoKeyRandom();
		var legacyKey = new Binary(new byte[Database.eMaxKeyLength + 1]); // 901：存量预算内
		var tooBigKey = new Binary(new byte[Database.eMaxLegacyKeyLength + 1]);
		// 直接从后端事务预置历史记录，避开当前 Table.replace 的长度检查。
		try (var seed = db.new MemTrans()) {
			seed.replace(name, t.encodeKey(legacyKey), ByteBuffer.Wrap(new byte[]{42}));
			seed.commit();
		}
		TableFindHandle unexpected = value -> Assertions.fail("未命中不应回调");
		try (var txn = db.beginTransaction()) {
			Assertions.assertTrue(rawTable.find(t.encodeKey(legacyKey), value ->
					Assertions.assertEquals(42, ((ByteBuffer)value).ReadByte())));
			rawTable.remove(txn, t.encodeKey(legacyKey));
			Assertions.assertThrows(IllegalArgumentException.class,
					() -> rawTable.replace(txn, t.encodeKey(legacyKey), t.encodeKey(legacyKey)));
			Assertions.assertFalse(rawTable.find(t.encodeKey(tooBigKey), unexpected));
			rawTable.remove(txn, t.encodeKey(tooBigKey));
			txn.commit();
		}
		Assertions.assertFalse(rawTable.find(t.encodeKey(legacyKey), unexpected));
		Assertions.assertFalse(rawTable.find(t.encodeKey(tooBigKey), unexpected));
	}
}
