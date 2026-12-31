package Zeze.Transaction;

import org.jspecify.annotations.NullMarked;

import harness.Fast;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import Zeze.Config;
import Zeze.Config.DatabaseConf;
import Zeze.Config.DbType;
import Zeze.Serialize.ByteBuffer;
import Zeze.Util.StableHash;
import Zeze.Transaction.Database;
import Zeze.Transaction.DatabaseRocksDb;
import org.junit.jupiter.api.Assertions;
import java.net.InetAddress;

@Fast
@NullMarked
public class TestDatabaseRocksDB {
	@Test
	public void committedRowsSurviveReopen(@TempDir Path tempDir) throws Exception {
		// 该主机不支持 rocksdbjni 使用的 BMI2 指令。
		org.junit.jupiter.api.Assumptions.assumeFalse(
				InetAddress.getLocalHost().getHostName().equals("DESKTOP-48A4UQ1"), "BMI2 unavailable");
		var db = getDatabaseRocksDb(tempDir);
		try {
			var table = (Database.AbstractKVTable)db.openTable("test_1", StableHash.hash32("test_1"));
			try (var trans = db.beginTransaction()) {
				table.remove(trans, integer(1));
				table.remove(trans, integer(2));
				trans.commit();
			}
			Assertions.assertEquals(0, table.walk((key, value) -> true));
			try (var trans = db.beginTransaction()) {
				table.replace(trans, integer(1), integer(1));
				table.replace(trans, integer(2), integer(2));
				trans.commit();
			}
			assertRows(table);
		} finally {
			db.close();
		}

		var reopened = getDatabaseRocksDb(tempDir);
		try {
			assertRows((Database.AbstractKVTable)reopened.openTable("test_1", StableHash.hash32("test_1")));
		} finally {
			reopened.close();
		}
	}

	@Test
	public void replaceAndRemoveRespectBufferBounds(@TempDir Path tempDir) throws Exception {
		// 该主机不支持 rocksdbjni 使用的 BMI2 指令。
		org.junit.jupiter.api.Assumptions.assumeFalse(
				InetAddress.getLocalHost().getHostName().equals("DESKTOP-48A4UQ1"), "BMI2 unavailable");
		var db = getDatabaseRocksDb(tempDir);
		try {
			var table = (Database.AbstractKVTable)db.openTable("test_bounds", StableHash.hash32("test_bounds"));

			// 1. ReadIndex == 0 且 WriteIndex < Bytes.length（带尾部余量）
			var keyWithTail = ByteBuffer.Allocate(64);
			keyWithTail.WriteInt(10);
			var valWithTail = ByteBuffer.Allocate(64);
			valWithTail.WriteInt(123456);
			int keyLen = keyWithTail.WriteIndex;
			int valLen = valWithTail.WriteIndex;

			// 2. 非零 ReadIndex 切片
			byte[] backing = new byte[]{99, 98, 97, 1, 2, 3, 4, 88, 87, 5, 6, 7, 8, 9, 77};
			var slicedKey = ByteBuffer.Wrap(backing, 3, 4);
			var slicedVal = ByteBuffer.Wrap(backing, 9, 5);

			// 3. 空值
			var emptyKey = integer(30);
			var emptyVal = ByteBuffer.Wrap(ByteBuffer.Empty);

			try (var trans = db.beginTransaction()) {
				table.replace(trans, keyWithTail, valWithTail);
				table.replace(trans, slicedKey, slicedVal);
				table.replace(trans, emptyKey, emptyVal);
				trans.commit();
			}

			var loadedTail = table.find(integer(10));
			Assertions.assertNotNull(loadedTail);
			Assertions.assertEquals(valLen, loadedTail.size());
			Assertions.assertEquals(123456, loadedTail.ReadInt());
			Assertions.assertTrue(loadedTail.isEmpty());
			Assertions.assertEquals(keyLen, integer(10).size());

			var loadedSlice = table.find(ByteBuffer.Wrap(new byte[]{1, 2, 3, 4}));
			Assertions.assertNotNull(loadedSlice);
			Assertions.assertArrayEquals(new byte[]{5, 6, 7, 8, 9}, loadedSlice.Copy());

			var loadedEmpty = table.find(integer(30));
			Assertions.assertNotNull(loadedEmpty);
			Assertions.assertEquals(0, loadedEmpty.size());

			// 通过带余量和非零 ReadIndex 的 key 删除
			try (var trans = db.beginTransaction()) {
				table.remove(trans, keyWithTail);
				table.remove(trans, slicedKey);
				trans.commit();
			}
			Assertions.assertNull(table.find(integer(10)));
			Assertions.assertNull(table.find(ByteBuffer.Wrap(new byte[]{1, 2, 3, 4})));
			Assertions.assertNotNull(table.find(integer(30)));
		} finally {
			db.close();
		}
	}

	private static ByteBuffer integer(int value) {
		var buffer = ByteBuffer.Allocate();
		buffer.WriteInt(value);
		return buffer;
	}

	private static void assertRows(Database.AbstractKVTable table) throws Exception {
		for (int key = 1; key <= 2; key++) {
			var value = table.find(integer(key));
			Assertions.assertNotNull(value, "key=" + key);
			Assertions.assertEquals(key, value.ReadInt());
			Assertions.assertTrue(value.isEmpty());
		}
		var rows = new java.util.HashMap<Integer, Integer>();
		Assertions.assertEquals(2, table.walk((key, value) -> {
			rows.put(ByteBuffer.Wrap(key).ReadInt(), ByteBuffer.Wrap(value).ReadInt());
			return true;
		}));
		Assertions.assertEquals(java.util.Map.of(1, 1, 2, 2), rows);
	}

	private static DatabaseRocksDb getDatabaseRocksDb(Path tempDir) {
		String dbHome = tempDir.resolve("dbhome").toString();
		DatabaseConf databaseConf = new DatabaseConf();
		databaseConf.setDatabaseType(DbType.RocksDb);
		databaseConf.setDatabaseUrl(dbHome);
		databaseConf.setName("RocksDB");
		databaseConf.setDruidConf(new Config.DruidConf());

		var db = new DatabaseRocksDb(null, databaseConf);
		db.start();
		return db;
	}
}
