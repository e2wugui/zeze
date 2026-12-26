package Zeze.Transaction;

import java.util.UUID;
import Zeze.Config;
import harness.JdbcTestBackend;
import harness.TestDatabaseConfig;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import static org.junit.jupiter.api.Assertions.*;

@Tag("jdbc")
public class TestJdbcRelationalReopen {
	@ParameterizedTest
	@EnumSource(value = Config.DbType.class, names = {"MySql", "PostgreSQL"})
	@Timeout(45)
	void missingColumnsAreRepairedWithoutServerNotices(Config.DbType backend) throws Exception {
		var conf = TestDatabaseConfig.jdbcTestConf(backend);
		Assumptions.assumeTrue(conf != null, "未选择 " + backend);
		conf.setDisableOperates(true);
		conf.getDruidConf().maxActive = 1; // 复用关闭通知的会话
		var db = JdbcTestBackend.of(backend).create(conf);
		var name = "reopen_" + UUID.randomUUID().toString().replace("-", "");
		try {
			var mapping = (DatabaseRelationalMapping)db;
			try (var conn = db.dataSource.getConnection(); var sql = conn.createStatement()) {
				sql.execute(backend == Config.DbType.MySql ? "SET sql_notes=0" : "SET client_min_messages=warning");
			}
			var first = TestRelationalTableWalkGuardsAndStreaming.openRawJdbcTable(db, name);
			try {
				assertTrue(first.isNew());
				try (var conn = db.dataSource.getConnection(); var sql = conn.createStatement()) {
					sql.execute("ALTER TABLE " + name + " DROP COLUMN val");
				}
				var reopened = mapping.openRelationalTable(name);
				assertFalse(reopened.isNew());
				reopened.tryAlter();
				try (var conn = db.dataSource.getConnection(); var sql = conn.createStatement()) {
					sql.execute("INSERT INTO " + name + " (__key,val) VALUES(1,42)");
				}
				mapping.openRelationalTable(name).tryAlter();
				try (var conn = db.dataSource.getConnection(); var sql = conn.createStatement();
						var rs = sql.executeQuery("SELECT val FROM " + name + " WHERE __key=1")) {
					assertTrue(rs.next());
					assertEquals(42, rs.getLong(1));
				}
			} finally {
				first.drop();
			}
		} finally {
			db.close();
		}
	}
}
