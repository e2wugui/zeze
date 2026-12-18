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
import Zeze.Transaction.Bean;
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
			var table = (Database.AbstractKVTable)db.openTable("test_1", Bean.hash32("test_1"));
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
			assertRows((Database.AbstractKVTable)reopened.openTable("test_1", Bean.hash32("test_1")));
		} finally {
			reopened.close();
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

		return new DatabaseRocksDb(null, databaseConf);
	}
}
