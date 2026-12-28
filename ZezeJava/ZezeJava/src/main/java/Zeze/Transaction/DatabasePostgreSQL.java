package Zeze.Transaction;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.SQLWarning;
import java.sql.Types;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import java.util.function.Supplier;
import Zeze.Application;
import Zeze.Config.DatabaseConf;
import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.SQLStatement;
import Zeze.Util.Action1;
import Zeze.Util.KV;
import Zeze.Util.Task;
import Zeze.Util.ZezeCounter;
import com.alibaba.druid.pool.DruidDataSource;
import org.jspecify.annotations.Nullable;

/**
 * PostgreSQL 数据库后端：提供 KV 表与关系映射表的 JDBC 实现，
 * 以及存储过程（FUNCTION）版 Operates 与带租期的全局启动锁。
 */
public final class DatabasePostgreSQL extends DatabaseJdbc implements DatabaseRelationalMapping {
	public static final byte[] keyOfLock =
			("Zeze.AtomicOpenDatabase.Flag." + 5284111301429717881L).getBytes(StandardCharsets.UTF_8);

	// 未覆写getKeyStringType()时string key列取默认"VARCHAR(256)"（DatabaseRelationalMapping）。
	private static final int eMaxKeyStringLength = 256;

	// 驱动异常消息可能为 null，统一做空安全子串匹配。
	private static boolean sqlMessageContains(SQLException e, String token) {
		var msg = e.getMessage();
		return msg != null && msg.contains(token);
	}

	// 并发 CREATE TABLE IF NOT EXISTS 竞态（42P07 / 23505 / 并发 DDL 冲突）视为表已存在。
	private static boolean isConcurrentCreateTableExists(SQLException e) {
		var state = e.getSQLState();
		return "42P07".equals(state) || "23505".equals(state)
				|| sqlMessageContains(e, "tuple concurrently updated");
	}

	// 事务内 setFetchSize 启用游标分批防大表 OOM，并局部关闭 idle_in_transaction_session_timeout 避免慢回调断连。
	private long walkCursor(String sql, JdbcWalkRow row) throws Exception {
		try (var conn = dataSource.getConnection()) {
			conn.setAutoCommit(false);
			try (var ps = conn.prepareStatement(sql)) {
				try (var st = conn.createStatement()) {
					st.execute("SET LOCAL idle_in_transaction_session_timeout=0");
				}
				ps.setFetchSize(1000);
				var count = 0L;
				try (var rs = ps.executeQuery()) {
					while (rs.next()) {
						count++;
						if (!row.handle(rs)) // walk契约：回调返回false中断
							break;
					}
				}
				conn.commit();
				return count;
			} finally {
				conn.setAutoCommit(true);
			}
		} catch (SQLException e) {
			throw Task.forceThrow(e);
		}
	}

	private static final ZezeCounter.LabeledObserverCreator postgreObserverCreator
			= ZezeCounter.instance.allocRunTimeObserverCreator("postgre_operation", "operation");

	private static final ZezeCounter.LongObserver postgreSelectCounter = postgreObserverCreator.labelValues("select");
	private static final ZezeCounter.LongObserver postgreDeleteCounter = postgreObserverCreator.labelValues("delete");
	private static final ZezeCounter.LongObserver postgreReplaceCounter = postgreObserverCreator.labelValues("replace");

	public DatabasePostgreSQL(@Nullable Application zeze, DatabaseConf conf) {
		super(zeze, conf);
		initializeDirectOperates(() -> conf.isDisableOperates() ? new NullOperates() : new OperatesPostgreSQL());
	}

	private static final Map<String, String> sqlTypeTable = new HashMap<>();

	static {
		sqlTypeTable.put("bool", "boolean");
		sqlTypeTable.put("byte", "smallint");
		sqlTypeTable.put("short", "smallint");
		sqlTypeTable.put("int", "integer");
		sqlTypeTable.put("long", "bigint");
		sqlTypeTable.put("float", "real");
		sqlTypeTable.put("double", "double precision");
		sqlTypeTable.put("binary", "bytea");
		sqlTypeTable.put("string", "text");
		// json
		sqlTypeTable.put("dynamic", "text");
		sqlTypeTable.put("list", "text");
		sqlTypeTable.put("array", "text");
		sqlTypeTable.put("set", "text");
		sqlTypeTable.put("map", "text");
		sqlTypeTable.put("sortedmap", "text");
		sqlTypeTable.put("gtable", "text");
		// 下面的类型会被展开，这里的类型展开后的实际类型。
		sqlTypeTable.put("vector2", "real");
		sqlTypeTable.put("vector2int", "integer");
		sqlTypeTable.put("vector3", "real");
		sqlTypeTable.put("vector3int", "integer");
		sqlTypeTable.put("vector4", "real");
		sqlTypeTable.put("quaternion", "real");
	}

	@Override
	public Map<String, String> getSqlTypeMap() {
		return sqlTypeTable;
	}

	@Override
	public String getDecimalValueSqlType() {
		return "text";
	}

	@Override
	public Database.Table openTable(String name, int id) {
		return new TablePostgreSQL(name);
	}

	@Override
	public Database.Table openRelationalTable(String name) {
		return new TablePostgreSQLRelational(name);
	}

	@Override
	public void dropTable(String name) {
		assertGlobalLeaseValid();
		var table = getTable(name);
		if (table != null) {
			var storage = table.getStorage();
			if (storage != null)
				storage.getDatabaseTable().drop();
		}
	}

	@Override
	public void renameTable(String tableOldName, String tableNewName) throws Exception {
		assertGlobalLeaseValid();
		// 支持幂等重跑：源不存在而目标已存在视为已完成，均不存在则报错。
		try (var conn = dataSource.getConnection()) {
			conn.setAutoCommit(true);
			if (!tableExists(conn, tableOldName)) {
				if (tableExists(conn, tableNewName))
					return;
				throw new IllegalStateException("renameTable: source table not found: " + tableOldName);
			}
			String sql = "ALTER TABLE " + tableOldName + " RENAME TO " + tableNewName;
			try (var ps = conn.prepareStatement(sql)) {
				ps.executeUpdate();
			}
		}
	}

	// renameTable幂等重跑的判定：to_regclass按search_path解析，与无schema限定的RENAME同名作用域一致。
	private static boolean tableExists(Connection conn, String name) throws SQLException {
		try (var ps = conn.prepareStatement("SELECT to_regclass(?)")) {
			ps.setString(1, name);
			try (var rs = ps.executeQuery()) {
				return rs.next() && rs.getString(1) != null;
			}
		}
	}

	@Override
	public void relationalSql(String sql, Action1<ResultSet> handle) throws Exception {
		assertGlobalLeaseValid();
		try (var conn = dataSource.getConnection()) {
			conn.setAutoCommit(true);
			try (var ps = conn.prepareStatement(sql)) {
				try (var rs = ps.executeQuery()) {
					while (rs.next()) {
						assertGlobalLeaseValid();
						handle.run(rs);
					}
				}
			}
		}
		assertGlobalLeaseValid();
	}

	public void dropOperatesProcedures() {
		// PG 端定义为 FUNCTION，须按参数签名 DROP FUNCTION。
		String[] drops = {
				"DROP FUNCTION IF EXISTS _ZezeSaveDataWithSameVersion_(BYTEA, BYTEA, BIGINT, INTEGER)",
				"DROP FUNCTION IF EXISTS _ZezeSetInUse_(INTEGER, BYTEA, INTEGER)",
				"DROP FUNCTION IF EXISTS _ZezeClearInUse_(INTEGER, BYTEA, INTEGER)",
		};
		try (var conn = dataSource.getConnection()) {
			conn.setAutoCommit(false);
			for (var sql : drops) {
				try (var ps = conn.prepareStatement(sql)) {
					ps.executeUpdate();
				}
			}
			conn.commit();
		} catch (SQLException e) {
			throw Task.forceThrow(e);
		}
	}

	// 启动时 CREATE OR REPLACE 下发；内部以 RAISE EXCEPTION 'ROLLBACK' 触发子事务回滚，真实错误由 WHEN OTHERS 重抛。
	static final String PROC_SAVE_DATA_WITH_SAME_VERSION_SQL = """
			CREATE OR REPLACE FUNCTION _ZezeSaveDataWithSameVersion_(
			    IN    in_id BYTEA,
			    IN    in_data BYTEA,
			    INOUT inout_version BIGINT,
			    OUT   ret_value INTEGER
			)
			LANGUAGE plpgsql
			AS $$
			DECLARE\s
			  old_ver BIGINT;
			  row_count INTEGER;
			BEGIN
			    ret_value := 1;
			    SELECT version INTO old_ver FROM _ZezeDataWithVersion_ WHERE id=in_id;
			    GET DIAGNOSTICS row_count = ROW_COUNT;
			    IF row_count > 0 THEN
			        IF old_ver <> inout_version THEN
			            ret_value := 2;
			            RAISE EXCEPTION 'ROLLBACK';
			            RETURN;
			        END IF;
			        old_ver := old_ver + 1;
			        -- 更新带版本条件：并发写者双双通过前置校验时，无条件UPDATE丢失更新
			        UPDATE _ZezeDataWithVersion_ SET data=in_data, version=old_ver
			            WHERE id=in_id AND version=inout_version;
			        GET DIAGNOSTICS row_count = ROW_COUNT;
			        IF row_count = 1 THEN
			            inout_version := old_ver;
			            ret_value := 0;
			            RETURN;
			        END IF;
			        ret_value := 3;
			        RAISE EXCEPTION 'ROLLBACK';
			        RETURN;
			    END IF;
			    INSERT INTO _ZezeDataWithVersion_ VALUES(in_id,in_data,inout_version) ON CONFLICT (id) DO NOTHING;
			    GET DIAGNOSTICS row_count = ROW_COUNT;
			    IF row_count = 1 THEN
			      ret_value := 0;
			      RETURN;
			    END IF;
			    ret_value := 4;
			    RAISE EXCEPTION 'ROLLBACK';
			    RETURN;
			EXCEPTION WHEN OTHERS THEN
			    IF SQLERRM <> 'ROLLBACK' THEN
			        RAISE;
			    END IF;
			END;
			$$;
			""";

	static final String PROC_SET_IN_USE_SQL = """
			CREATE OR REPLACE FUNCTION _ZezeSetInUse_(
			    IN  in_local_id INTEGER,
			    IN  in_global BYTEA,
			    OUT ret_value INTEGER
			)
			LANGUAGE plpgsql
			AS $$
			DECLARE
			    cur_global BYTEA;
			    empty_bin BYTEA := E'\\\\x'::bytea;
			    instance_count INTEGER;
			    row_count INTEGER;
			BEGIN
			    ret_value := 1;
			    -- 登记和退出互斥，避免读取即将被末实例删除的 global。
			    LOCK TABLE _ZezeInstances_ IN SHARE UPDATE EXCLUSIVE MODE;
			    IF exists (SELECT 1 FROM _ZezeInstances_ WHERE localid=in_local_id) THEN
			        ret_value := 2;
			        RAISE EXCEPTION 'ROLLBACK';
			        RETURN;
			    END IF;
			    INSERT INTO _ZezeInstances_ VALUES(in_local_id) ON CONFLICT (localid) DO NOTHING;
			    GET DIAGNOSTICS row_count = ROW_COUNT;
			    IF row_count = 0 THEN
			        ret_value := 3;
			        RAISE EXCEPTION 'ROLLBACK';
			        RETURN;
			    END IF;
			    SELECT data INTO cur_global FROM _ZezeDataWithVersion_ WHERE id=empty_bin;
			    GET DIAGNOSTICS row_count = ROW_COUNT;
			    IF row_count > 0 THEN
			        IF cur_global IS DISTINCT FROM in_global THEN
			            ret_value := 4;
			            RAISE EXCEPTION 'ROLLBACK';
			            RETURN;
			        END IF;
			    ELSE
			        INSERT INTO _ZezeDataWithVersion_ VALUES(empty_bin, in_global, 0) ON CONFLICT (id) DO NOTHING;
			        GET DIAGNOSTICS row_count = ROW_COUNT;
			        IF row_count = 0 THEN
			            -- 并发首启动：快照读看不到对方未提交的行，插入被DO NOTHING静默丢弃。
			            -- 必须重读已提交的global并比较，否则不同global的两个实例双双启动成功
			            --（READ COMMITTED下新语句取新快照，能读到已提交行）。
			            SELECT data INTO cur_global FROM _ZezeDataWithVersion_ WHERE id=empty_bin;
			            GET DIAGNOSTICS row_count = ROW_COUNT;
			            IF row_count > 0 AND cur_global IS DISTINCT FROM in_global THEN
			                ret_value := 4;
			                RAISE EXCEPTION 'ROLLBACK';
			                RETURN;
			            END IF;
			            IF row_count = 0 THEN
			                ret_value := 5;
			                RAISE EXCEPTION 'ROLLBACK';
			                RETURN;
			            END IF;
			        END IF;
			    END IF;
			    SELECT count(*) INTO instance_count FROM _ZezeInstances_;
			    IF instance_count = 1 THEN
			        ret_value := 0;
			        RETURN;
			    END IF;
			    IF LENGTH(in_global)=0 THEN
			        ret_value := 6;
			        RAISE EXCEPTION 'ROLLBACK';
			        RETURN;
			    END IF;
			    ret_value := 0;
			    RETURN;
			EXCEPTION WHEN OTHERS THEN
			    IF SQLERRM <> 'ROLLBACK' THEN
			        RAISE;
			    END IF;
			END;
			$$
			""";

	static final String PROC_CLEAR_IN_USE_SQL = """
			CREATE OR REPLACE FUNCTION _ZezeClearInUse_(
			    IN  in_local_id INTEGER,
			    IN  in_global BYTEA,
			    OUT ret_value INTEGER
			)
			LANGUAGE plpgsql
			AS $$
			DECLARE
			    instance_count INTEGER;
			    empty_bin BYTEA := E'\\\\x'::bytea;
			    row_count INTEGER;
			BEGIN
			    ret_value := 1;
			    LOCK TABLE _ZezeInstances_ IN SHARE UPDATE EXCLUSIVE MODE;
			    DELETE FROM _ZezeInstances_ WHERE localid=in_local_id;
			    SELECT count(*) INTO instance_count FROM _ZezeInstances_;
			    IF instance_count = 0 THEN
			        DELETE FROM _ZezeDataWithVersion_ WHERE id=empty_bin;
			    END IF;
			    ret_value := 0;
			    RETURN;
			EXCEPTION WHEN OTHERS THEN
			    IF SQLERRM <> 'ROLLBACK' THEN
			        RAISE;
			    END IF;
			END;
			$$;
			""";

	// 函数内部取得互斥锁后须能读取最新提交。只改变本次事务，避免影响连接池下一个借用者。
	static int callInUse(Connection conn, String function, int localId, String global) throws SQLException {
		conn.setAutoCommit(false);
		try (var sql = conn.createStatement()) {
			sql.execute("SET TRANSACTION ISOLATION LEVEL READ COMMITTED");
			try (var ps = conn.prepareStatement("SELECT " + function + "(?,?)")) {
				ps.setInt(1, localId);
				ps.setBytes(2, global.getBytes(StandardCharsets.UTF_8));
				try (var result = ps.executeQuery()) {
					if (!result.next())
						throw new SQLException("missing result from " + function);
					int code = result.getInt(1);
					conn.commit();
					return code;
				}
			}
		} catch (SQLException e) {
			conn.rollback();
			throw e;
		}
	}

	private final class OperatesPostgreSQL implements Operates {
		// 全局启动锁租期（秒），到期自动可接管。
		private static final int LOCK_LEASE_SECONDS = 600;

		@Override
		public void setInUse(int localId, String global) {
			for (int i = 0; i < 64; ++i) {
				try (var conn = dataSource.getConnection()) {
					switch (callInUse(conn, "_ZezeSetInUse_", localId, global)) {
						case 0:
							return;
						case 1:
							throw new IllegalStateException("Unknown Error");
						case 2:
							throw new IllegalStateException("Instance Exist");
						case 3:
							throw new IllegalStateException("Insert LocalId Failed");
						case 4:
							throw new IllegalStateException("Global Not Equals");
						case 5:
							throw new IllegalStateException("Insert Global Failed");
						case 6:
							throw new IllegalStateException("Instance Greater Than One But No Global");
						default:
							throw new IllegalStateException("Unknown Return Value");
					}
				} catch (SQLException e) {
					if (!sqlMessageContains(e, "deadlock detected"))
						throw Task.forceThrow(e);
				}
			}
			throw new IllegalStateException("setInUse deadlock");
		}

		@Override
		public int clearInUse(int localId, String global) {
			try (var conn = dataSource.getConnection()) {
				return callInUse(conn, "_ZezeClearInUse_", localId, global);
			} catch (SQLException e) {
				throw Task.forceThrow(e);
			}
		}

		@Override
		public @Nullable DataWithVersion getDataWithVersion(ByteBuffer key) {
			try (var conn = dataSource.getConnection()) {
				conn.setAutoCommit(true);
				try (var ps = conn.prepareStatement("SELECT data,version FROM _ZezeDataWithVersion_ WHERE id=?")) {
					ps.setBytes(1, key.CopyIf());
					try (ResultSet rs = ps.executeQuery()) {
						if (rs.next()) {
							var result = new DataWithVersion();
							result.data = ByteBuffer.Wrap(rs.getBytes(1));
							result.version = rs.getLong(2);
							return result;
						}
						return null;
					}
				}
			} catch (SQLException e) {
				throw Task.forceThrow(e);
			}
		}

		@Override
		public KV<Long, Boolean> saveDataWithSameVersion(ByteBuffer key,
																  ByteBuffer data, long version) {
			if (key.isEmpty())
				throw new IllegalArgumentException("key is empty");

			try (var conn = dataSource.getConnection()) {
				conn.setAutoCommit(true);
				try (var ps = conn.prepareCall("{CALL _ZezeSaveDataWithSameVersion_(?,?,?,?)}")) {
					ps.setBytes(1, key.CopyIf()); // in_id
					ps.setBytes(2, data.CopyIf()); // in_data
					ps.registerOutParameter(3, Types.BIGINT); // inout_version
					ps.setLong(3, version);
					ps.registerOutParameter(4, Types.INTEGER); // ret_value
					ps.executeUpdate();
					return switch (ps.getInt(4)) {
						case 0 -> KV.create(ps.getLong(3), true);
						case 2 -> KV.create(0L, false);
						// 3=并发更新版本未命中，4=并发首插重复键，均返回 false 供上层 CAS 重试
						case 3 -> KV.create(0L, false);
						case 4 -> KV.create(0L, false);
						default -> throw new IllegalStateException("Procedure SaveDataWithSameVersion Exec Error");
					};
				}
			} catch (SQLException e) {
				if (isTransientWriteConflict(e))
					return KV.create(0L, false);
				throw Task.forceThrow(e);
			}
		}

		public OperatesPostgreSQL() {
			try (var conn = dataSource.getConnection()) {
				conn.setAutoCommit(true);
				var tableDataWithVersionSql = "CREATE TABLE IF NOT EXISTS _ZezeDataWithVersion_(" +
						"id BYTEA NOT NULL PRIMARY KEY, " +
						"data BYTEA NOT NULL, version BIGINT NOT NULL)";
				try (var ps = conn.prepareStatement(tableDataWithVersionSql)) {
					ps.executeUpdate();
				} catch (SQLException ex) {
					if (!isConcurrentCreateTableExists(ex))
						throw ex;
				}
				try (var ps = conn.prepareStatement(PROC_SAVE_DATA_WITH_SAME_VERSION_SQL)) {
					ps.executeUpdate();
				} catch (SQLException ex) {
					if (!sqlMessageContains(ex, "tuple concurrently updated") && !"23505".equals(ex.getSQLState()))
						throw ex;
				}
				var tableInstancesSql = "CREATE TABLE IF NOT EXISTS _ZezeInstances_(localid int NOT NULL PRIMARY KEY);";
				try (var ps = conn.prepareStatement(tableInstancesSql)) {
					ps.executeUpdate();
				} catch (SQLException ex) {
					if (!isConcurrentCreateTableExists(ex))
						throw ex;
				}
				try (var ps = conn.prepareStatement(PROC_SET_IN_USE_SQL)) {
					ps.executeUpdate();
				} catch (SQLException ex) {
					if (!sqlMessageContains(ex, "tuple concurrently updated") && !"23505".equals(ex.getSQLState()))
						throw ex;
				}
				try (var ps = conn.prepareStatement(PROC_CLEAR_IN_USE_SQL)) {
					ps.executeUpdate();
				} catch (SQLException ex) {
					if (!sqlMessageContains(ex, "tuple concurrently updated") && !"23505".equals(ex.getSQLState()))
						throw ex;
				}
			} catch (SQLException e) {
				throw Task.forceThrow(e);
			}
		}

		@Override
		public boolean tryLock() {
			// 锁行 version 存租期到期 Unix 秒数（DB 服务器时钟：0=空闲，>0=持锁至该时刻），到期即可接管。
			var createRecordSql = "INSERT INTO _ZezeDataWithVersion_ VALUES(?,?,?) ON CONFLICT(id) DO NOTHING;";
			var lockSql = "UPDATE _ZezeDataWithVersion_ SET version=EXTRACT(EPOCH FROM NOW())::bigint+" + LOCK_LEASE_SECONDS
					+ " WHERE id=? AND version<=EXTRACT(EPOCH FROM NOW())::bigint;";
			try (var conn = dataSource.getConnection()) {
				conn.setAutoCommit(true);
				try (var ps = conn.prepareStatement(createRecordSql)) {
					ps.setBytes(1, keyOfLock);
					ps.setBytes(2, ByteBuffer.Empty);
					ps.setLong(3, 0);
					ps.executeUpdate();
				}
				try (var ps = conn.prepareStatement(lockSql)) {
					ps.setBytes(1, keyOfLock);
					return ps.executeUpdate() == 1;
				}
			} catch (SQLException e) {
				throw Task.forceThrow(e);
			}
		}

		@Override
		public void unlock() {
			var unlockSql = "UPDATE _ZezeDataWithVersion_ SET version=0 WHERE id=?";
			try (var conn = dataSource.getConnection()) {
				conn.setAutoCommit(true);
				try (var ps = conn.prepareStatement(unlockSql)) {
					ps.setBytes(1, keyOfLock);
					ps.executeUpdate();
				}
			} catch (SQLException e) {
				throw Task.forceThrow(e);
			}
		}
	}

	public static boolean tableAlreadyExistsWarning(@Nullable SQLWarning warning) {
		for (; warning != null; warning = warning.getNextWarning()) {
			var msg = warning.getMessage();
			if (msg.startsWith("relation") && msg.contains("already exists, skipping"))
				return true;
		}
		return false;
	}

	private static void parseSqlStatement(SQLStatement st, ArrayList<String> columns,
										  StringBuilder values) {
		var sql = st.getSql().toString();
		var kvs = sql.split(",");
		for (var kv : kvs) {
			var nv2 = kv.split("=");
			columns.add(nv2[0]);
			if (!values.isEmpty())
				values.append(",");
			values.append(nv2[1]);
		}
	}

	private static void appendStringBuilder(StringBuilder sb, ArrayList<String> columns) {
		for (var i = 0; i < columns.size(); ++i) {
			if (i > 0)
				sb.append(",");
			sb.append(columns.get(i));
		}
	}

	// 与DDL及tableExists共用PostgreSQL的relation解析，保留search_path、限定名和引号语义。
	// current_schema只是search_path中首个现存schema，实际表可能位于后面的schema。
	static final String SQL_PHYSICAL_COLUMNS =
			"SELECT attname FROM pg_catalog.pg_attribute"
					+ " WHERE attrelid = pg_catalog.to_regclass(?) AND attnum > 0 AND NOT attisdropped ORDER BY attnum";
	static final String SQL_PK_CONSTRAINT =
			"SELECT conname FROM pg_catalog.pg_constraint"
					+ " WHERE conrelid = pg_catalog.to_regclass(?) AND contype = 'p'";

	public final class TablePostgreSQLRelational implements Table {
		private final String name;
		private final String keyColumns;
		private boolean isNew;
		// volatile：flush线程与drop调用线程可能不同，可见性不得依赖锁外的巧合调度
		private volatile boolean dropped;

		public TablePostgreSQLRelational(String name) {
			this.name = name; // pg 表名被统一转换成小写的了。
			var table = getDatabase().getTable(name);
			if (table == null)
				throw new IllegalStateException("not found table: " + name);
			var r = table.getRelationalTable();
			if (r == null)
				throw new IllegalStateException("relational table metadata missing: " + name);
			keyColumns = r.currentKeyColumns;
			try (var conn = dataSource.getConnection()) {
				conn.setAutoCommit(true);
				// 不依赖可关闭或本地化的警告。只有本次 CREATE 成功才允许跳过物理列核对。
				try (var ps = conn.prepareStatement(r.createTableSql(false))) {
					ps.executeUpdate();
					isNew = true;
				} catch (SQLException e) {
					if (!isConcurrentCreateTableExists(e) || !tableExists(conn, name))
						throw e;
				}
			} catch (SQLException e) {
				throw Task.forceThrow(e);
			}
		}

		@Override
		public DatabasePostgreSQL getDatabase() {
			return DatabasePostgreSQL.this;
		}

		public String getName() {
			return name;
		}

		@Override
		public boolean isNew() {
			return isNew;
		}

		@Override
		public long getSize() {
			return dropped ? -1 : queryLong1(dataSource, "SELECT count(*) FROM " + name);
		}

		@Override
		public long getSizeApproximation() {
			return dropped ? -1 : queryEstimatedSize(name);
		}

		@Override
		public void close() {
		}

		@Override
		public boolean isDropped() {
			return dropped;
		}

		@Override
		public void drop() {
			assertGlobalLeaseValid();
			if (dropped)
				return;

			var sql = "DROP TABLE IF EXISTS " + name;
			try (var conn = dataSource.getConnection()) {
				conn.setAutoCommit(true);
				try (var ps = conn.prepareStatement(sql)) {
					dropped = true; // set flag before real drop.
					ps.executeUpdate();
				}
			} catch (SQLException e) {
				dropped = false; // rollback
				throw Task.forceThrow(e);
			}
		}

		// 实际存在的物理列（幂等重放的判定目录）。表名由PG按DDL的同一规则解析。
		private java.util.HashSet<String> getPhysicalColumns() throws SQLException {
			var columns = new java.util.HashSet<String>();
			try (var conn = dataSource.getConnection()) {
				try (var ps = conn.prepareStatement(SQL_PHYSICAL_COLUMNS)) {
					ps.setString(1, name);
					try (var rs = ps.executeQuery()) {
						while (rs.next())
							columns.add(rs.getString(1).toLowerCase(java.util.Locale.ROOT));
					}
				}
			}
			return columns;
		}

		@Override
		public void tryAlter() {
			if (isNew) {
				logger.info("tryAlter isNew {}", name);
				return; // 已经是最新的表。不需要alter。
			}
			var table = getDatabase().getTable(name);
			if (table == null)
				throw new IllegalStateException("not found table: " + name);
			var r = table.getRelationalTable();
			if (r == null)
				throw new IllegalStateException("relational table metadata missing: " + name);
			if (r.add.isEmpty() && r.remove.isEmpty() && r.change.isEmpty()) {
				// 元数据无差分时仍与物理列对账，补齐物理缺失列。
				try {
					var physical = getPhysicalColumns();
					for (var c : r.current)
						if (!physical.contains(c.name.toLowerCase(java.util.Locale.ROOT)))
							r.add.add(c);
				} catch (SQLException e) {
					throw Task.forceThrow(e);
				}
				if (r.add.isEmpty()) {
					logger.info("tryAlter no change {}", name);
					return; // do nothing
				}
				logger.info("tryAlter heal {} : {} column(s) missing physically", name, r.add.size());
			}
			// 按物理列过滤已应用的 DDL 变更，保证崩溃重启后幂等重放。
			try {
				var physical = getPhysicalColumns();
				r.add.removeIf(c -> physical.contains(c.name.toLowerCase(java.util.Locale.ROOT)));
				r.remove.removeIf(c -> !physical.contains(c.name.toLowerCase(java.util.Locale.ROOT)));
				r.change.removeIf(c -> {
					var prev = c.change;
					if (prev == null)
						throw new IllegalStateException("changed column missing previous metadata: " + name + "." + c.name);
					return !physical.contains(prev.name.toLowerCase(java.util.Locale.ROOT));
				});
			} catch (SQLException e) {
				throw Task.forceThrow(e);
			}
			if (r.add.isEmpty() && r.remove.isEmpty() && r.change.isEmpty()) {
				logger.info("tryAlter no change {} (physical already migrated)", name);
				return;
			}

			var sb = new StringBuilder();
			var renames = new ArrayList<StringBuilder>();

			sb.append("ALTER TABLE ").append(name);
			var first = true;
			for (var c : r.add) {
				if (first)
					first = false;
				else
					sb.append(", ");
				sb.append(" ADD COLUMN ").append(c.name).append(' ').append(c.sqlType);
			}
			for (var c : r.remove) {
				if (first)
					first = false;
				else
					sb.append(", ");
				sb.append(" DROP COLUMN ").append(c.name);
			}
			for (var c : r.change) {
				if (first)
					first = false;
				else
					sb.append(", ");
				// 先改类型
				var prev = c.change;
				if (prev == null)
					throw new IllegalStateException("changed column missing previous metadata: " + name + "." + c.name);
				sb.append(" ALTER COLUMN ").append(prev.name).append(" TYPE ").append(c.sqlType);
				// 再rename（mysql可以一起修改）
				if (!prev.name.equals(c.name)) {
					var rename = new StringBuilder();
					renames.add(rename);
					rename.append("ALTER TABLE ").append(name)
							.append(" RENAME COLUMN ").append(prev.name).append(" TO ").append(c.name);
				}
			}
			// 需要独立语句。
			var sql = sb.toString();
			logger.info("tryAlter {}", sql);

			try (var conn = dataSource.getConnection()) {
				conn.setAutoCommit(false);
				try (var ps = conn.prepareStatement(sql)) {
					ps.executeUpdate();
				}
				for (var rename : renames) {
					var renameSql = rename.toString();
					logger.info("tryAlter {}", renameSql);
					try (var psRename = conn.prepareStatement(renameSql)) {
						psRename.executeUpdate();
					}
				}
				// primary key TODO 优化：确实发生了变化才重建。
				// 查询同一实际relation的主键约束名。
				String pkName = null;
				try (var stPkName = conn.prepareStatement(SQL_PK_CONSTRAINT)) {
					stPkName.setString(1, name);
					try (var rs = stPkName.executeQuery()) {
						if (rs.next())
							pkName = rs.getString(1);
					}
				}
				// 主键列序未变且已有主键时不重建，避免整表重写；缺失主键时补建以支持 ON CONFLICT upsert。
				if (pkName == null || !r.currentKeyColumns.equals(r.getPreviousKeyColumns())) {
					if (pkName != null) {
						try (var stDropPk = conn.prepareStatement("ALTER TABLE " + name + " DROP CONSTRAINT " + pkName)) {
							stDropPk.executeUpdate();
						}
					} else
						logger.warn("tryAlter {}: no primary key constraint found, will add one", name);
					var sqlMakePk = "ALTER TABLE " + name + " ADD PRIMARY KEY (" + r.currentKeyColumns + ")";
					logger.info("tryAlter {}", sqlMakePk);
					try (var stMakePk = conn.prepareStatement(sqlMakePk)) {
						stMakePk.executeUpdate();
					}
				}
				conn.commit();
			} catch (SQLException e) {
				throw Task.forceThrow(e);
			}
		}

		@Override
		public boolean find(Object key, TableFindHandle callback) {
			return !dropped && findRelational(name, (SQLStatement)key, callback, postgreSelectCounter);
		}

		@Override
		public boolean containsKey(Object key) {
			return !dropped && containsRelationalKey(name, (SQLStatement)key, postgreSelectCounter);
		}

		@Override
		public void replace(Transaction t, Object key, Object value) {
			if (dropped)
				return;

			var timeBegin = ZezeCounter.ENABLE ? System.nanoTime() : 0;
			var stKey = (SQLStatement)key;
			var stValue = (SQLStatement)value;
			// 写入期前置校验 string key 长度与非空 value 段，提前暴露带表名的错误。
			for (var p : stKey.getParams())
				if (p instanceof String s && s.length() > eMaxKeyStringLength)
					throw new IllegalArgumentException("key string too long for postgresql relational table '" + name
							+ "': " + s.length() + " > " + eMaxKeyStringLength);
			if (stValue.getSql().isEmpty())
				throw new IllegalStateException("postgresql relational table '" + name
						+ "' replace with empty value statement");
			var keyColumns = new ArrayList<String>();
			var sbKeyValues = new StringBuilder();
			parseSqlStatement(stKey, keyColumns, sbKeyValues);
			var valueColumns = new ArrayList<String>();
			var sbValueValues = new StringBuilder();
			parseSqlStatement(stValue, valueColumns, sbValueValues);

			var sqlSb = new StringBuilder();
			sqlSb.append("INSERT INTO ").append(name).append("(");
			appendStringBuilder(sqlSb, keyColumns);
			sqlSb.append(", ");
			appendStringBuilder(sqlSb, valueColumns);
			sqlSb.append(") VALUES (").append(sbKeyValues).append(",").append(sbValueValues);
			sqlSb.append(") ON CONFLICT (");
			appendStringBuilder(sqlSb, keyColumns);
			sqlSb.append(") DO UPDATE SET ");
			for (var i = 0; i < valueColumns.size(); ++i) {
				if (i > 0)
					sqlSb.append(", ");
				var col = valueColumns.get(i);
				sqlSb.append(col).append(" = EXCLUDED.").append(col);
			}

			var sql = sqlSb.toString();
			try (var ps = ((JdbcTrans)t).conn.prepareStatement(sql)) {
				setParams(ps, 1, stKey.getParams());
				setParams(ps, stKey.getParams().size() + 1, stValue.getParams());
				ps.executeUpdate();
			} catch (SQLException e) {
				throw Task.forceThrow(e);
			} finally {
				if (timeBegin != 0) // 统计禁用时零开销
					postgreReplaceCounter.observe(System.nanoTime() - timeBegin);
			}
		}

		@Override
		public void remove(Transaction t, Object key) {
			if (dropped)
				return;

			var timeBegin = ZezeCounter.ENABLE ? System.nanoTime() : 0;
			var stKey = (SQLStatement)key;
			var sql = "DELETE FROM " + name + " WHERE " + buildKeyWhere(stKey);
			try (var ps = ((JdbcTrans)t).conn.prepareStatement(sql)) {
				setParams(ps, 1, stKey.getParams());
				ps.executeUpdate();
			} catch (SQLException e) {
				throw Task.forceThrow(e);
			} finally {
				if (timeBegin != 0) // 统计禁用时零开销
					postgreDeleteCounter.observe(System.nanoTime() - timeBegin);
			}
		}

		@Override
		public long walkDatabase(WalkMode mode, TableWalkDatabaseHandle callback) throws Exception {
			if (dropped)
				return 0;
			return walkCursor(relationalWalkSql(name, keyColumns, mode, null), callback::handleRelationRS);
		}

		@Override
		public WalkPage walkDatabase(WalkMode mode, Supplier<@Nullable Object> startKey, int proposeLimit,
									 TableWalkDatabaseHandle callback) throws Exception {
			if (dropped || proposeLimit <= 0)
				return new WalkPage(null, 0);
			return walkRelationalPage(name, keyColumns, mode, (SQLStatement)startKey.get(), proposeLimit, callback);
		}
	}

	public final class TablePostgreSQL extends AbstractKVTable {
		private final String name;
		private final String sqlFind, sqlRemove, sqlReplace;
		private final boolean isNew;
		// volatile：flush线程与drop调用线程可能不同，可见性不得依赖锁外的巧合调度
		private volatile boolean dropped;

		public TablePostgreSQL(String name) {
			this.name = name;
			// isNew 仅用来在Schemas比较的时候可选的忽略被删除的表，这里没有跟Create原子化。
			// create table if not exists 在表已存在时返回warning，由此检测isNew（原子性由数据库保证）。
			var isNew = true;
			try (var conn = dataSource.getConnection()) {
				conn.setAutoCommit(true);
				var sql = "CREATE TABLE IF NOT EXISTS " + name
						+ "(id BYTEA NOT NULL PRIMARY KEY, value BYTEA NOT NULL)";
				try (var ps = conn.prepareStatement(sql)) {
					ps.executeUpdate();
					isNew = !tableAlreadyExistsWarning(ps.getWarnings());
				}
			} catch (SQLException e) {
				if (!isConcurrentCreateTableExists(e))
					throw Task.forceThrow(e);
				isNew = false;
			}

			sqlFind = "SELECT value FROM " + name + " WHERE id=?";
			sqlRemove = "DELETE FROM " + name + " WHERE id=?";
			sqlReplace = "INSERT INTO " + name + " VALUES(?,?) ON CONFLICT(id) DO UPDATE SET value=EXCLUDED.value;";
			this.isNew = isNew;
		}

		@Override
		public DatabasePostgreSQL getDatabase() {
			return DatabasePostgreSQL.this;
		}

		public String getName() {
			return name;
		}

		@Override
		public boolean isNew() {
			return isNew;
		}

		@Override
		public long getSize() {
			return dropped ? -1 : queryLong1(dataSource, "SELECT count(*) FROM " + name);
		}

		@Override
		public long getSizeApproximation() {
			return dropped ? -1 : queryEstimatedSize(name);
		}

		@Override
		public void close() {
		}

		@Override
		public boolean isDropped() {
			return dropped;
		}

		@Override
		public void drop() {
			assertGlobalLeaseValid();
			if (dropped)
				return;

			var sql = "DROP TABLE IF EXISTS " + name;
			try (var conn = dataSource.getConnection()) {
				conn.setAutoCommit(true);
				try (var ps = conn.prepareStatement(sql)) {
					dropped = true; // set flag before real drop.
					ps.executeUpdate();
				}
			} catch (SQLException e) {
				dropped = false; // rollback
				throw Task.forceThrow(e);
			}
		}

		@Override
		public @Nullable ByteBuffer find(ByteBuffer key) {
			if (dropped)
				return null;

			var timeBegin = ZezeCounter.ENABLE ? System.nanoTime() : 0;
			var k = key.CopyIf();
			byte[] v = null;
			try (var conn = dataSource.getConnection(); var ps = conn.prepareStatement(sqlFind)) {
				ps.setBytes(1, k);
				try (var rs = ps.executeQuery()) {
					if (rs.next())
						v = rs.getBytes(1);
				}
			} catch (SQLException e) {
				throw Task.forceThrow(e);
			} finally {
				if (timeBegin != 0) // 统计禁用时零开销
					postgreSelectCounter.observe(System.nanoTime() - timeBegin);
			}
			return v != null ? ByteBuffer.Wrap(v) : null;
		}

		@Override
		public void remove(Transaction t, ByteBuffer key) {
			if (dropped)
				return;

			var timeBegin = ZezeCounter.ENABLE ? System.nanoTime() : 0;
			var k = key.CopyIf();
			try (var ps = ((JdbcTrans)t).conn.prepareStatement(sqlRemove)) {
				ps.setBytes(1, k);
				ps.executeUpdate();
			} catch (SQLException e) {
				throw Task.forceThrow(e);
			} finally {
				if (timeBegin != 0) // 统计禁用时零开销
					postgreDeleteCounter.observe(System.nanoTime() - timeBegin);
			}
		}

		@Override
		public void replace(Transaction t, ByteBuffer key, ByteBuffer value) {
			if (dropped)
				return;

			checkKvKeyLength(name, key);
			var timeBegin = ZezeCounter.ENABLE ? System.nanoTime() : 0;
			var k = key.CopyIf();
			var v = value.CopyIf();
			try (var ps = ((JdbcTrans)t).conn.prepareStatement(sqlReplace)) {
				ps.setBytes(1, k);
				ps.setBytes(2, v);
				ps.executeUpdate();
			} catch (SQLException e) {
				throw Task.forceThrow(e);
			} finally {
				if (timeBegin != 0) // 统计禁用时零开销
					postgreReplaceCounter.observe(System.nanoTime() - timeBegin);
			}
		}

		@Override
		public long walk(TableWalkHandleRaw callback) throws Exception {
			return walk(callback, true);
		}

		@Override
		public long walkKey(TableWalkKeyRaw callback) throws Exception {
			return walkKey(callback, true);
		}

		@Override
		public long walkDesc(TableWalkHandleRaw callback) throws Exception {
			return walk(callback, false);
		}

		@Override
		public long walkKeyDesc(TableWalkKeyRaw callback) throws Exception {
			return walkKey(callback, false);
		}

		private long walk(TableWalkHandleRaw callback, boolean asc) throws Exception {
			if (dropped)
				return 0;

			var s = "SELECT * FROM " + name + (asc ? " ORDER BY id" : " ORDER BY id DESC");
			return walkCursor(s, rs -> callback.handle(rs.getBytes(1), rs.getBytes(2)));
		}

		private long walkKey(TableWalkKeyRaw callback, boolean asc) throws Exception {
			if (dropped)
				return 0;

			var s = "SELECT id FROM " + name + (asc ? " ORDER BY id" : " ORDER BY id DESC");
			return walkCursor(s, rs -> callback.handle(rs.getBytes(1)));
		}

		@Override
		public @Nullable ByteBuffer walk(@Nullable ByteBuffer exclusiveStartKey, int proposeLimit,
										 TableWalkHandleRaw callback) throws Exception {
			if (dropped || proposeLimit <= 0)
				return null;

			var sql = "SELECT * FROM " + name + (exclusiveStartKey != null ? " WHERE id>?" : "")
					+ " ORDER BY id LIMIT ?";
			byte[] lastKey = null;
			try (var conn = dataSource.getConnection(); var ps = conn.prepareStatement(sql)) {
				var index = 1;
				if (exclusiveStartKey != null)
					ps.setBytes(index++, exclusiveStartKey.CopyIf());
				ps.setInt(index, proposeLimit);
				try (var rs = ps.executeQuery()) {
					while (rs.next()) {
						lastKey = rs.getBytes(1);
						if (!callback.handle(lastKey, rs.getBytes(2)))
							break;
					}
				}
			} catch (SQLException e) {
				throw Task.forceThrow(e);
			}
			return lastKey != null ? ByteBuffer.Wrap(lastKey) : null;
		}

		@Override
		public @Nullable ByteBuffer walkKey(@Nullable ByteBuffer exclusiveStartKey, int proposeLimit,
											TableWalkKeyRaw callback) throws Exception {
			if (dropped || proposeLimit <= 0)
				return null;

			var sql = "SELECT id FROM " + name + (exclusiveStartKey != null ? " WHERE id>?" : "")
					+ " ORDER BY id LIMIT ?";
			byte[] lastKey = null;
			try (var conn = dataSource.getConnection(); var ps = conn.prepareStatement(sql)) {
				var index = 1;
				if (exclusiveStartKey != null)
					ps.setBytes(index++, exclusiveStartKey.CopyIf());
				ps.setInt(index, proposeLimit);
				try (var rs = ps.executeQuery()) {
					while (rs.next()) {
						lastKey = rs.getBytes(1);
						if (!callback.handle(lastKey))
							break;
					}
				}
			} catch (SQLException e) {
				throw Task.forceThrow(e);
			}
			return lastKey != null ? ByteBuffer.Wrap(lastKey) : null;
		}

		@Override
		public @Nullable ByteBuffer walkDesc(@Nullable ByteBuffer exclusiveStartKey, int proposeLimit,
											 TableWalkHandleRaw callback) throws Exception {
			if (dropped || proposeLimit <= 0)
				return null;

			var sql = "SELECT * FROM " + name + (exclusiveStartKey != null ? " WHERE id<?" : "")
					+ " ORDER BY id DESC LIMIT ?";
			byte[] lastKey = null;
			try (var conn = dataSource.getConnection(); var ps = conn.prepareStatement(sql)) {
				var index = 1;
				if (exclusiveStartKey != null)
					ps.setBytes(index++, exclusiveStartKey.CopyIf());
				ps.setInt(index, proposeLimit);
				try (var rs = ps.executeQuery()) {
					while (rs.next()) {
						lastKey = rs.getBytes(1);
						if (!callback.handle(lastKey, rs.getBytes(2)))
							break;
					}
				}
			} catch (SQLException e) {
				throw Task.forceThrow(e);
			}
			return lastKey != null ? ByteBuffer.Wrap(lastKey) : null;
		}

		@Override
		public @Nullable ByteBuffer walkKeyDesc(@Nullable ByteBuffer exclusiveStartKey, int proposeLimit,
												TableWalkKeyRaw callback) throws Exception {
			if (dropped || proposeLimit <= 0)
				return null;

			var sql = "SELECT id FROM " + name + (exclusiveStartKey != null ? " WHERE id<?" : "")
					+ " ORDER BY id DESC LIMIT ?";
			byte[] lastKey = null;
			try (var conn = dataSource.getConnection(); var ps = conn.prepareStatement(sql)) {
				var index = 1;
				if (exclusiveStartKey != null)
					ps.setBytes(index++, exclusiveStartKey.CopyIf());
				ps.setInt(index, proposeLimit);
				try (var rs = ps.executeQuery()) {
					while (rs.next()) {
						lastKey = rs.getBytes(1);
						if (!callback.handle(lastKey))
							break;
					}
				}
			} catch (SQLException e) {
				throw Task.forceThrow(e);
			}
			return lastKey != null ? ByteBuffer.Wrap(lastKey) : null;
		}
	}

	private volatile boolean leaseFenceTableReady;

	@Override
	public boolean isTransientWriteConflict(Throwable e) {
		return hasSqlConflict(e, se -> {
			var state = se.getSQLState();
			return "40P01".equals(state) || "40001".equals(state) || "55P03".equals(state);
		});
	}

	@Override
	public void ensureLeaseFenceTable() {
		if (leaseFenceTableReady)
			return;
		var ddl = "CREATE TABLE IF NOT EXISTS " + LeaseFence.TABLE_NAME + "("
				+ "deployment_id VARCHAR(128) NOT NULL, "
				+ "permission_epoch BIGINT NOT NULL, "
				+ "slot_id INTEGER NOT NULL, "
				+ "state SMALLINT NOT NULL, "
				+ "seq BIGINT NOT NULL, "
				+ "PRIMARY KEY (deployment_id, permission_epoch, slot_id))";
		try (var conn = dataSource.getConnection()) {
			conn.setAutoCommit(true);
			try (var ps = conn.prepareStatement(ddl)) {
				ps.executeUpdate();
			} catch (SQLException e) {
				if (!isConcurrentCreateTableExists(e))
					throw e;
			}
			leaseFenceTableReady = true;
		} catch (SQLException e) {
			throw Task.forceThrow(e);
		}
	}

	@Override
	protected void ensureFloorSentinelRowImpl(String deploymentId) {
		var sql = "INSERT INTO " + LeaseFence.TABLE_NAME
				+ " (deployment_id, permission_epoch, slot_id, state, seq) VALUES (?, "
				+ LeaseFence.FLOOR_SENTINEL_EPOCH + ", " + LeaseFence.FLOOR_SENTINEL_SLOT_ID + ", "
				+ LeaseFence.STATE_FLOOR + ", 0) ON CONFLICT (deployment_id, permission_epoch, slot_id) DO NOTHING";
		for (int attempt = 1; attempt <= 16; attempt++) {
			try (var conn = dataSource.getConnection()) {
				conn.setAutoCommit(true);
				try (var ps = conn.prepareStatement(sql)) {
					ps.setString(1, deploymentId);
					ps.executeUpdate();
					return;
				}
			} catch (SQLException e) {
				if (attempt < 16 && isTransientWriteConflict(e)) {
					sleepBeforeDeadlockRetry(attempt, e);
					continue;
				}
				throw Task.forceThrow(e);
			}
		}
	}

	@Override
	protected void advanceFloorSentinel(Connection conn, String deploymentId, long minActiveEpoch) throws SQLException {
		var sql = "INSERT INTO " + LeaseFence.TABLE_NAME
				+ " (deployment_id, permission_epoch, slot_id, state, seq) VALUES (?, "
				+ LeaseFence.FLOOR_SENTINEL_EPOCH + ", " + LeaseFence.FLOOR_SENTINEL_SLOT_ID + ", "
				+ LeaseFence.STATE_FLOOR + ", ?) ON CONFLICT (deployment_id, permission_epoch, slot_id) "
				+ "DO UPDATE SET seq = GREATEST(" + LeaseFence.TABLE_NAME + ".seq, EXCLUDED.seq)";
		try (var ps = conn.prepareStatement(sql)) {
			ps.setString(1, deploymentId);
			ps.setLong(2, minActiveEpoch);
			ps.executeUpdate();
		}
	}

	@Override
	protected String sqlGcRevokedFencesChunk() {
		return "DELETE FROM " + LeaseFence.TABLE_NAME
				+ " WHERE ctid IN (SELECT ctid FROM " + LeaseFence.TABLE_NAME
				+ " WHERE deployment_id=? AND permission_epoch>? AND permission_epoch<? LIMIT "
				+ GC_REVOKED_FENCES_BATCH_SIZE + ")";
	}

	@Override
	public void activateFenceSlot(String deploymentId, long permissionEpoch, int slotId) {
		var sql = "INSERT INTO " + LeaseFence.TABLE_NAME
				+ " (deployment_id, permission_epoch, slot_id, state, seq) VALUES (?, ?, ?, "
				+ LeaseFence.STATE_ACTIVE + ", 0) ON CONFLICT (deployment_id, permission_epoch, slot_id) DO NOTHING";
		activateFenceSlotWithFloorGuard(deploymentId, permissionEpoch, slotId, sql);
	}

	@Override
	public void revokeFenceEpoch(String deploymentId, long permissionEpoch, int maxSlots) {
		ensureLeaseFenceTable();
		var sql = "INSERT INTO " + LeaseFence.TABLE_NAME
				+ " (deployment_id, permission_epoch, slot_id, state, seq) VALUES (?, ?, ?, "
				+ LeaseFence.STATE_REVOKED + ", 0) ON CONFLICT (deployment_id, permission_epoch, slot_id) "
				+ "DO UPDATE SET state=" + LeaseFence.STATE_REVOKED;
		for (int attempt = 1; attempt <= 16; attempt++) {
			try (var conn = dataSource.getConnection()) {
				conn.setAutoCommit(false);
				try (var ps = conn.prepareStatement(sql)) {
					for (int slot = 0; slot < maxSlots; slot++) {
						ps.setString(1, deploymentId);
						ps.setLong(2, permissionEpoch);
						ps.setInt(3, slot);
						ps.addBatch();
					}
					ps.executeBatch();
					conn.commit();
					return;
				} catch (Throwable ex) {
					try {
						conn.rollback();
					} catch (SQLException re) {
						ex.addSuppressed(re);
					}
					if (attempt < 16 && isTransientWriteConflict(ex)) {
						sleepBeforeDeadlockRetry(attempt, ex);
						continue;
					}
					throw ex;
				}
			} catch (SQLException e) {
				if (attempt < 16 && isTransientWriteConflict(e)) {
					sleepBeforeDeadlockRetry(attempt, e);
					continue;
				}
				throw Task.forceThrow(e);
			}
		}
	}

	private long queryEstimatedSize(String name) {
		// 与实际查询按同一 search_path、限定名和引号规则解析物理表。
		return queryLong1(dataSource, "SELECT reltuples FROM pg_catalog.pg_class WHERE oid = pg_catalog.to_regclass(?)", name);
	}

	public static long queryLong1(DruidDataSource dataSource, String sql) {
		return queryLong1(dataSource, sql, null);
	}

	private static long queryLong1(DruidDataSource dataSource, String sql, @Nullable String parameter) {
		var timeBegin = ZezeCounter.ENABLE ? System.nanoTime() : 0;
		try (var conn = dataSource.getConnection(); var ps = conn.prepareStatement(sql)) {
			if (parameter != null)
				ps.setString(1, parameter);
			try (var rs = ps.executeQuery()) {
				return rs.next() ? rs.getLong(1) : -1;
			}
		} catch (SQLException e) {
			throw Task.forceThrow(e);
		} finally {
			if (timeBegin != 0)
				postgreSelectCounter.observe(System.nanoTime() - timeBegin);
		}
	}
}
