package Zeze.Transaction;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import Zeze.Config;
import harness.TestDatabaseConfig;
import org.jspecify.annotations.NullMarked;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import static org.junit.jupiter.api.Assertions.*;

@NullMarked
public class TestDatabasePostgreSQL extends JdbcDatabaseContract {
	@Override
	protected Config.DbType backend() {
		return Config.DbType.PostgreSQL;
	}

	@Test
	@Tag("jdbc")
	@Timeout(45)
	void realSqlErrorsReachJdbcAndControlRollbacksRemainLocal() throws Exception {
		var conf = TestDatabaseConfig.jdbcTestConf(backend());
		Assumptions.assumeTrue(conf != null, "需要 PostgreSQL 测试库");
		conf.setDisableOperates(true);
		var db = new DatabasePostgreSQL(null, conf);
		db.start();
		try (var conn = db.dataSource.getConnection(); var sql = conn.createStatement()) {
			conn.setAutoCommit(false);
			try {
				// 只允许解析会话临时表。函数也显式建在 pg_temp，最后回滚全部 DDL。
				sql.execute("SET LOCAL search_path = pg_temp");
				sql.execute("CREATE TEMP TABLE _ZezeDataWithVersion_ (id bytea PRIMARY KEY, "
						+ "data bytea NOT NULL, version bigint NOT NULL)");
				sql.execute("CREATE TEMP TABLE _ZezeInstances_ (localid integer PRIMARY KEY CHECK (localid > 0))");
				sql.execute("CREATE TEMP TABLE in_use_ref (id integer REFERENCES _ZezeInstances_(localid))");
				for (var ddl : new String[]{DatabasePostgreSQL.PROC_SAVE_DATA_WITH_SAME_VERSION_SQL,
						DatabasePostgreSQL.PROC_SET_IN_USE_SQL, DatabasePostgreSQL.PROC_CLEAR_IN_USE_SQL})
					sql.execute(ddl.replace("FUNCTION _Zeze", "FUNCTION pg_temp._Zeze"));

				String save = "SELECT ret_value FROM pg_temp._ZezeSaveDataWithSameVersion_('k', 'v', 1)";
				assertEquals(0, scalar(sql, save));
				assertEquals(2, scalar(sql, save.replace(", 1)", ", 0)")));
				assertSqlState(conn, sql, save.replace("'v'", "NULL"), "23502");
				assertEquals(1, scalar(sql, "SELECT version FROM _ZezeDataWithVersion_ WHERE id='k' AND data='v'"));

				assertSqlState(conn, sql, "SELECT pg_temp._ZezeSetInUse_(-1, 'a')", "23514");
				assertEquals(0, scalar(sql, "SELECT pg_temp._ZezeSetInUse_(1, 'a')"));
				assertEquals(4, scalar(sql, "SELECT pg_temp._ZezeSetInUse_(2, 'b')"));
				assertEquals(0, scalar(sql, "SELECT count(*) FROM _ZezeInstances_ WHERE localid=2"));

				sql.execute("INSERT INTO in_use_ref VALUES (1)");
				String clear = "SELECT pg_temp._ZezeClearInUse_(1, 'a')";
				assertSqlState(conn, sql, clear, "23503");
				assertEquals(1, scalar(sql, "SELECT count(*) FROM _ZezeInstances_ WHERE localid=1"));
				sql.execute("DELETE FROM in_use_ref");
				assertEquals(0, scalar(sql, clear));
				assertEquals(0, scalar(sql, "SELECT count(*) FROM _ZezeInstances_"));
			} finally {
				conn.rollback();
			}
		} finally {
			db.close();
		}
	}

	private static void assertSqlState(Connection conn, Statement sql, String query, String expected) throws Exception {
		var point = conn.setSavepoint();
		try {
			var error = assertThrows(SQLException.class, () -> sql.execute(query), query);
			assertEquals(expected, error.getSQLState(), error::getMessage);
		} finally {
			conn.rollback(point);
			conn.releaseSavepoint(point);
		}
	}

	private static int scalar(Statement sql, String query) throws SQLException {
		try (var rows = sql.executeQuery(query)) {
			assertTrue(rows.next(), query);
			int value = rows.getInt(1);
			assertFalse(rows.wasNull(), query);
			assertFalse(rows.next(), query);
			return value;
		}
	}
}
