package Zeze.Transaction;

import org.jspecify.annotations.NullMarked;

import org.junit.jupiter.api.Test;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import Zeze.Config.DatabaseConf;
import Zeze.Config.DbType;
import Zeze.Serialize.ByteBuffer;
import Zeze.Transaction.Bean;
import Zeze.Transaction.Database;
import Zeze.Transaction.DatabaseMongoDb;
import org.junit.jupiter.api.Assertions;

@NullMarked
public class TestDatabaseMongoDb {
	// 固定本机url；服务不在由serverReachable守卫跳过（原个人电脑主机名门已随之退役）
	private static final String DB_URL = "mongodb://127.0.0.1:27017/?replicaSet=rs0";

	// 守卫：mongo 服务不在（如 WSL 未启动）时 assumeTrue 跳过（报 SKIPPED），
	// 不再弹 30s MongoTimeoutException 环境红（soak-20261116-1329 R1 实锤，mongo/pg 未启动）。
	// 兄弟类形态：Tikv/RocketMQ 静态 @Disabled、TestPostgreSqlResolvedRelation 系统属性门；
	// 本类在个人机器上应保持服务在时自动真跑，故选可用性探针。
	private static boolean serverReachable(String url) {
		try {
			var uri = new URI(url);
			var host = uri.getHost() != null ? uri.getHost() : "127.0.0.1";
			var port = uri.getPort() != -1 ? uri.getPort() : 27017;
			try (var socket = new Socket()) {
				socket.connect(new InetSocketAddress(host, port), 500);
			}
			return true;
		} catch (Exception e) {
			return false;
		}
	}

	@Test
	public final void test1() throws Exception {
		assumeTrue(serverReachable(DB_URL), "mongodb server not running: " + DB_URL);
		DatabaseConf databaseConf = new DatabaseConf();
		databaseConf.setDatabaseType(DbType.MongoDb);
		databaseConf.setDatabaseUrl(DB_URL);
		databaseConf.setName("mongodb");
		var db = new DatabaseMongoDb(null, databaseConf);
		try {
			var name = "test_walk_" + java.util.UUID.randomUUID().toString().replace("-", "");
			var table = Assertions.assertInstanceOf(Database.AbstractKVTable.class, db.openTable(name, Bean.hash32(name)));
			try {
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
				for (int key = 1; key <= 2; key++) {
					var value = table.find(integer(key));
					Assertions.assertNotNull(value);
					Assertions.assertEquals(key, value.ReadInt());
					Assertions.assertTrue(value.isEmpty());
				}
				var rows = new java.util.HashMap<Integer, Integer>();
				Assertions.assertEquals(2, table.walk((key, value) -> {
					rows.put(ByteBuffer.Wrap(key).ReadInt(), ByteBuffer.Wrap(value).ReadInt());
					return true;
				}));
				Assertions.assertEquals(java.util.Map.of(1, 1, 2, 2), rows);
			} finally {
				table.drop();
			}
		} finally {
			db.close();
		}
	}

	private static ByteBuffer integer(int value) {
		var bb = ByteBuffer.Allocate();
		bb.WriteInt(value);
		return bb;
	}
}
