package Zeze.Transaction;

import java.sql.CallableStatement;
import java.sql.Connection;
import java.sql.Statement;
import java.sql.Types;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import Zeze.Config;
import harness.JdbcTestBackend;
import harness.TestDatabaseConfig;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import static org.junit.jupiter.api.Assertions.*;

/** 不初始化应用元数据。用独立表名和过程名运行生产 SQL，观察第二连接在唯一键上等待。 */
@Tag("jdbc")
public class TestJdbcSetInUseRace {
	@ParameterizedTest
	@EnumSource(value = Config.DbType.class, names = {"MySql", "PostgreSQL"})
	@Timeout(60)
	void registrationMustCheckGlobalAcrossFirstInsertAndLastExit(Config.DbType backend) throws Exception {
		var conf = TestDatabaseConfig.jdbcTestConf(backend);
		Assumptions.assumeTrue(conf != null, "未选择 " + backend);
		conf.setDisableOperates(true);
		boolean mysql = backend == Config.DbType.MySql;
		var db = JdbcTestBackend.of(backend).create(conf);
		var name = "race_" + UUID.randomUUID().toString().replace("-", "");
		String data = name + "_data", instances = name + "_instances";
		String clear = name + "_clear";
		var ddl = (mysql ? DatabaseMySql.PROC_SET_IN_USE_SQL : DatabasePostgreSQL.PROC_SET_IN_USE_SQL)
				.replace("_ZezeSetInUse_", name).replace("_ZezeDataWithVersion_", data)
				.replace("_ZezeInstances_", instances);
		try (var owner = db.dataSource.getConnection(); var other = db.dataSource.getConnection();
				var sql = owner.createStatement(); var probe = other.createStatement()) {
			owner.setAutoCommit(true);
			other.setAutoCommit(true);
			other.setTransactionIsolation(mysql ? Connection.TRANSACTION_REPEATABLE_READ
					: Connection.TRANSACTION_READ_COMMITTED);
			long peer = scalar(probe, mysql ? "SELECT CONNECTION_ID()" : "SELECT pg_backend_pid()");
			// MySQL 8.4 将未提交 INSERT 的隐式锁转成显式行锁时，会把行锁的 blocking_thread_id 记成发起转化的
			// 等待线程而非持锁连接；经 blocking_engine_transaction_id 关联 data_locks（owner 持有的表级 IX 锁
			// 恒归属 owner 线程）可稳定定位真实阻塞事务所属连接。
			String waitQuery = mysql
					? "SELECT count(*) FROM performance_schema.data_lock_waits w "
						+ "JOIN performance_schema.threads t ON t.thread_id=w.requesting_thread_id "
						+ "JOIN performance_schema.data_locks bl ON bl.engine_transaction_id=w.blocking_engine_transaction_id "
						+ "JOIN performance_schema.threads b ON b.thread_id=bl.thread_id "
						+ "WHERE b.processlist_id=CONNECTION_ID() AND t.processlist_id=" + peer
					: "SELECT count(*) FROM unnest(pg_blocking_pids(" + peer + ")) AS p(pid) WHERE pid=pg_backend_pid()";
			scalar(sql, waitQuery); // 提前报告监控权限或服务器版本不匹配。
			try {
				sql.execute("CREATE TABLE " + instances + " (localid INTEGER PRIMARY KEY)"
						+ (mysql ? " ENGINE=InnoDB" : ""));
				sql.execute("CREATE TABLE " + data + (mysql
						? " (id VARBINARY(64) PRIMARY KEY, data LONGBLOB, version BIGINT) ENGINE=InnoDB"
						: " (id BYTEA PRIMARY KEY, data BYTEA, version BIGINT)"));
				sql.execute(ddl);
				if (!mysql)
					sql.execute(DatabasePostgreSQL.PROC_CLEAR_IN_USE_SQL.replace("_ZezeClearInUse_", clear)
							.replace("_ZezeDataWithVersion_", data).replace("_ZezeInstances_", instances));
				for (boolean same : new boolean[]{false, true}) {
					owner.setAutoCommit(false);
					var registration = new FutureTask<>(() -> register(other, name, mysql, same));
					var worker = Thread.ofVirtual().unstarted(registration);
					try {
						sql.execute("INSERT INTO " + instances + " VALUES(1)");
						try (var insert = owner.prepareStatement("INSERT INTO " + data + " VALUES(?, ?, 0)")) {
							insert.setBytes(1, new byte[0]);
							insert.setBytes(2, new byte[]{1});
							assertEquals(1, insert.executeUpdate());
						}
						worker.start();
						long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
						while (scalar(sql, waitQuery) == 0) {
							if (registration.isDone())
								fail("未等待未提交的 global 行便返回 " + registration.get());
							assertTrue(System.nanoTime() < deadline, "没有观察到唯一键冲突");
							Thread.sleep(10);
						}
						owner.commit();
						assertEquals(same ? 0 : 4, registration.get(10, TimeUnit.SECONDS));
						assertEquals(same ? 1 : 0, scalar(sql, "SELECT count(*) FROM " + instances + " WHERE localid=2"));
						assertEquals(1, scalar(sql, "SELECT count(*) FROM " + instances + " WHERE localid=1"));
						try (var query = owner.prepareStatement("SELECT data, version FROM " + data + " WHERE id=?")) {
							query.setBytes(1, new byte[0]);
							try (var rows = query.executeQuery()) {
								assertTrue(rows.next(), "global 行丢失");
								assertArrayEquals(new byte[]{1}, rows.getBytes(1));
								assertEquals(0L, rows.getLong(2));
								assertFalse(rows.wasNull());
								assertFalse(rows.next());
							}
						}
					} finally {
						owner.rollback();
						owner.setAutoCommit(true);
						if (worker.isAlive())
							assertTrue(worker.join(Duration.ofSeconds(16)), "注册连接在释放锁后未退出");
					}
					sql.execute("DELETE FROM " + instances);
					sql.execute("DELETE FROM " + data);
				}
				if (!mysql) {
					assertEquals(0, scalar(sql, "SELECT " + name + "(1, decode('01', 'hex'))"));
					owner.setAutoCommit(false);
					other.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);
					var registration = new FutureTask<>(() -> DatabasePostgreSQL.callInUse(other, name, 2, "\1"));
					var worker = Thread.ofVirtual().unstarted(registration);
					try {
						assertEquals(0, scalar(sql, "SELECT " + clear + "(1, ''::bytea)"));
						worker.start();
						long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
						while (scalar(sql, waitQuery) == 0) {
							if (registration.isDone())
								fail("末实例退出尚未提交便完成登记 " + registration.get());
							assertTrue(System.nanoTime() < deadline);
						}
						owner.commit();
						assertEquals(0, registration.get(10, TimeUnit.SECONDS));
						assertEquals(Connection.TRANSACTION_REPEATABLE_READ, other.getTransactionIsolation());
						assertEquals(1, scalar(sql, "SELECT count(*) FROM " + data + " WHERE id=''::bytea"));
						assertEquals(4, scalar(sql, "SELECT " + name + "(3, decode('02', 'hex'))"));
						assertEquals(0, scalar(sql, "SELECT " + clear + "(2, ''::bytea)"));
						assertEquals(0, scalar(sql, "SELECT count(*) FROM " + data));
						owner.commit();
					} finally {
						owner.rollback();
						owner.setAutoCommit(true);
						if (worker.isAlive())
							assertTrue(worker.join(Duration.ofSeconds(16)));
					}
				}
			} finally {
				if (!mysql)
					sql.execute("DROP FUNCTION IF EXISTS " + clear + "(integer, bytea)");
				assertAll(() -> sql.execute((mysql ? "DROP PROCEDURE IF EXISTS " : "DROP FUNCTION IF EXISTS ")
								+ name + (mysql ? "" : "(integer, bytea)")),
						() -> sql.execute("DROP TABLE IF EXISTS " + instances),
						() -> sql.execute("DROP TABLE IF EXISTS " + data));
			}
		} finally {
			db.close();
		}
	}

	private static int register(Connection connection, String name, boolean mysql, boolean same) throws Exception {
		try (var call = mysql ? connection.prepareCall("{call " + name + "(?,?,?)}")
				: connection.prepareStatement("SELECT " + name + "(?,?)")) {
			call.setQueryTimeout(15);
			call.setInt(1, 2);
			call.setBytes(2, new byte[]{(byte)(same ? 1 : 2)});
			if (mysql) {
				var proc = (CallableStatement)call;
				proc.registerOutParameter(3, Types.INTEGER);
				call.execute();
				int result = proc.getInt(3);
				assertFalse(proc.wasNull());
				return result;
			}
			try (var rows = call.executeQuery()) {
				assertTrue(rows.next());
				int result = rows.getInt(1);
				assertFalse(rows.wasNull());
				return result;
			}
		}
	}

	private static long scalar(Statement sql, String query) throws Exception {
		try (var rows = sql.executeQuery(query)) {
			assertTrue(rows.next(), query);
			return rows.getLong(1);
		}
	}
}
