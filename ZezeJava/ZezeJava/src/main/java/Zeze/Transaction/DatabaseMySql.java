package Zeze.Transaction;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.SQLWarning;
import java.sql.Types;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import Zeze.Application;
import Zeze.Config.DatabaseConf;
import Zeze.Metadata.Schemas;
import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.SQLStatement;
import Zeze.Util.Action1;
import Zeze.Util.KV;
import Zeze.Util.Str;
import Zeze.Util.Task;
import Zeze.Util.ZezeCounter;
import com.alibaba.druid.pool.DruidDataSource;
import com.alibaba.druid.pool.DruidPooledConnection;
import org.jspecify.annotations.Nullable;

/**
 * MySQL 数据库后端：提供 KV 表与关系映射表的 JDBC 实现，
 * 以及存储过程版 Operates（setInUse/clearInUse/同版本保存）与带租期的全局启动锁。
 */
public final class DatabaseMySql extends DatabaseJdbc implements DatabaseRelationalMapping {
	public static final byte[] keyOfLock =
			("Zeze.AtomicOpenDatabase.Flag." + 5284111301429717881L).getBytes(StandardCharsets.UTF_8);

	// 三个 Operates 存储过程 SQL 文本的 SHA-256 版本戳行 key，戳一致时跳过重建。
	static final byte[] keyOfOperatesProceduresStamp =
			("Zeze.OperatesMySql.Procedures.Stamp." + 7362541089214536742L).getBytes(StandardCharsets.UTF_8);

	// 全表流式 walk 期间临时调大会话 net_write_timeout，防止慢回调期间服务端断连，结束后恢复默认。
	private static final int WALK_NET_WRITE_TIMEOUT_SECONDS = 600;

	private long walkStreamed(String sql, JdbcWalkRow row) throws Exception {
		try (var conn = dataSource.getConnection(); var ps = conn.prepareStatement(sql)) {
			var connectionId = queryConnectionId(conn); // 须在流式读取开始前获取连接号
			execSql(conn, "SET SESSION net_write_timeout=" + WALK_NET_WRITE_TIMEOUT_SECONDS);
			try {
				ps.setFetchSize(Integer.MIN_VALUE);
				var rs = ps.executeQuery();
				var count = 0L;
				var abandoned = false;
				try {
					while (rs.next()) {
						count++;
						if (!row.handle(rs)) {
							abandoned = true;
							break;
						}
					}
				} catch (Throwable t) {
					abandoned = true;
					throw t;
				} finally {
					if (abandoned && !killQuery(connectionId))
						// 控制通路失败时废弃物理连接并通知 Druid 回收槽位，避免 rs.close() 同步排空剩余结果集或池死锁。
						abortAndDiscardConnection(dataSource, conn, null);
					try {
						rs.close();
					} catch (SQLException e) {
						if (!abandoned)
							//noinspection ThrowFromFinallyBlock
							throw e;
						// 中断路径下 rs.close() 抛错时废弃物理连接并通知 Druid 回收槽位，防止残留流式状态污染连接池。
						abortAndDiscardConnection(dataSource, conn, e);
					}
				}
				return count;
			} finally {
				try {
					execSql(conn, "SET SESSION net_write_timeout=DEFAULT");
				} catch (SQLException e) {
					// 连接已失效时忽略，Druid 校验会逐出坏连接。
				}
			}
		} catch (SQLException e) {
			throw Task.forceThrow(e);
		}
	}

	private static long queryConnectionId(Connection conn) throws SQLException {
		try (var st = conn.createStatement(); var rs = st.executeQuery("SELECT CONNECTION_ID()")) {
			rs.next();
			return rs.getLong(1);
		}
	}

	private static void execSql(Connection conn, String sql) throws SQLException {
		try (var st = conn.createStatement()) {
			st.execute(sql);
		}
	}

	/**
	 * 中断物理连接并显式通知 Druid {@code discardConnection(holder)}：
	 * 规避 Druid 1.2.28 {@code recycle()} 见到 {@code physicalConnection.isClosed() && !holder.discard}
	 * 时直接递减 {@code activeCount} 却漏发 {@code emptySignal()} 导致 {@code maxWait=-1} 等待线程永久死锁。
	 */
	private static void abortAndDiscardConnection(DruidDataSource ds, Connection conn, @Nullable Throwable cause) {
		try {
			conn.abort(Runnable::run);
		} catch (Throwable abortEx) {
			if (cause != null)
				cause.addSuppressed(abortEx);
			else
				logger.warn("abortAndDiscardConnection abort failed", abortEx);
		}
		if (conn instanceof DruidPooledConnection dpc) {
			var holder = dpc.getConnectionHolder();
			if (holder != null) {
				try {
					holder.clearStatementCache();
				} catch (Throwable ignored) {
				}
				try {
					ds.discardConnection(holder);
				} catch (Throwable discardEx) {
					if (cause != null)
						cause.addSuppressed(discardEx);
					else
						logger.warn("abortAndDiscardConnection discardConnection failed", discardEx);
				}
			}
		}
	}

	// 中断流式查询使用独立的懒初始化控制连接池发送 KILL QUERY，避免业务池被并发 walk 占满时互等死锁。
	private static final int KILL_CONTROL_MAX_ACTIVE = 2;
	private static final long KILL_CONTROL_MAX_WAIT_MILLIS = 10_000;
	private volatile @Nullable DruidDataSource killControlDataSource;

	private DruidDataSource getKillControlDataSource() {
		var ds = killControlDataSource;
		if (ds != null)
			return ds;
		synchronized (this) {
			ds = killControlDataSource;
			if (ds == null) {
				var dc = getConf().getDruidConf();
				if (dc == null)
					throw new IllegalStateException("druidConf is not configured: " + getConf().getDatabaseUrl());
				var control = new DruidDataSource();
				control.setUrl(getConf().getDatabaseUrl());
				control.setDriverClassName(dc.driverClassName);
				control.setUsername(dc.userName);
				control.setPassword(dc.password);
				control.setInitialSize(0);
				control.setMinIdle(0);
				control.setMaxActive(KILL_CONTROL_MAX_ACTIVE);
				control.setMaxWait(KILL_CONTROL_MAX_WAIT_MILLIS);
				killControlDataSource = ds = control;
			}
			return ds;
		}
	}

	private boolean killQuery(long connectionId) {
		try (var conn = getKillControlDataSource().getConnection(); var st = conn.createStatement()) {
			st.execute("KILL QUERY " + connectionId);
			return true;
		} catch (SQLException e) {
			logger.warn("walkStreamed killQuery {} failed, fallback to drain-on-close", connectionId, e);
			return false;
		}
	}

	@Override
	public void close() {
		super.close();
		var control = killControlDataSource;
		if (control != null)
			control.close();
	}

	// 过程体修复（重读校验、错误传播等）通过版本戳变化触发DROP+CREATE下发到存量库（见OperatesMySql构造器）。
	static final String PROC_SET_IN_USE_SQL = """
			CREATE PROCEDURE _ZezeSetInUse_(
			    IN  in_local_id INT,
			    IN  in_global LONGBLOB,
			    OUT ret_value INT
			)
			return_label:BEGIN
			    DECLARE cur_global LONGBLOB;
			    DECLARE empty_bin LONGBLOB;
			    DECLARE instance_count INT;
			    DECLARE row_count INT;
			    DECLARE EXIT HANDLER FOR SQLEXCEPTION BEGIN
			        ROLLBACK;
			        RESIGNAL;
			    END;

			    START TRANSACTION;
			    SET ret_value=1;
			    -- 与清理共用稳定的版本戳行，在首次快照读之前串行化。
			    SELECT COUNT(*) INTO row_count FROM _ZezeDataWithVersion_ WHERE id=X'%s' FOR UPDATE;
			    IF exists (SELECT localid FROM _ZezeInstances_ WHERE localid=in_local_id) THEN
			        SET ret_value=2;
			        ROLLBACK;
			        LEAVE return_label;
			    END IF;
			    INSERT IGNORE INTO _ZezeInstances_ VALUES(in_local_id);
			    SELECT ROW_COUNT() INTO row_count;
			    IF row_count = 0 THEN
			        SET ret_value=3;
			        ROLLBACK;
			        LEAVE return_label;
			    END IF;
			    SET empty_bin = BINARY '';
			    SELECT data INTO cur_global FROM _ZezeDataWithVersion_ WHERE id=empty_bin;
			    SELECT COUNT(*) INTO row_count FROM _ZezeDataWithVersion_ WHERE id=empty_bin;
			    IF row_count > 0 THEN
			        IF cur_global <> in_global THEN
			            SET ret_value=4;
			            ROLLBACK;
			            LEAVE return_label;
			        END IF;
			    ELSE
			        INSERT IGNORE INTO _ZezeDataWithVersion_ VALUES(empty_bin, in_global, 0);
			        SELECT ROW_COUNT() INTO row_count;
			        IF row_count = 0 THEN
			            -- 并发首启动：事务快照看不到对方未提交的行，INSERT IGNORE被静默忽略。
			            -- 锁定读取最新已提交版本比较（REPEATABLE READ下普通读仍是旧快照，
			            -- 检不出对方提交的global，不同global的两实例会双双启动成功）。
			            SELECT data INTO cur_global FROM _ZezeDataWithVersion_ WHERE id=empty_bin FOR UPDATE;
			            SELECT COUNT(*) INTO row_count FROM _ZezeDataWithVersion_ WHERE id=empty_bin FOR UPDATE;
			            IF row_count > 0 THEN
			                IF cur_global <> in_global THEN
			                    SET ret_value=4;
			                    ROLLBACK;
			                    LEAVE return_label;
			                END IF;
			            ELSE
			                SET ret_value=5;
			                ROLLBACK;
			                LEAVE return_label;
			            END IF;
			        END IF;
			    END IF;
			    SET instance_count=0;
			    -- 锁定读取最新已提交实例数：REPEATABLE READ下普通读沿用事务初建的旧快照，
			    -- 并发首启的无GlobalCoordinator两实例彼此不可见，会双双读到instance_count=1而通过校验。
			    SELECT count(*) INTO instance_count FROM _ZezeInstances_ FOR UPDATE;
			    IF instance_count = 1 THEN
			        SET ret_value=0;
			        COMMIT;
			        LEAVE return_label;
			    END IF;
			    IF LENGTH(in_global)=0 THEN
			        SET ret_value=6;
			        ROLLBACK;
			        LEAVE return_label;
			    END IF;
			    SET ret_value=0;
			    IF 1=1 THEN
			        COMMIT;
			    END IF;
			    LEAVE return_label;
			END;""".formatted(HexFormat.of().formatHex(keyOfOperatesProceduresStamp));

	// 驱动异常消息可能为 null，统一做空安全子串匹配。
	private static boolean sqlMessageContains(SQLException e, String token) {
		var msg = e.getMessage();
		return msg != null && msg.contains(token);
	}

	private static final ZezeCounter.LabeledObserverCreator mysqlObserverCreator
			= ZezeCounter.instance.allocRunTimeObserverCreator("mysql_operation", "operation");

	private static final ZezeCounter.LongObserver mysqlSelectCounter = mysqlObserverCreator.labelValues("select");
	private static final ZezeCounter.LongObserver mysqlDeleteCounter = mysqlObserverCreator.labelValues("delete");
	private static final ZezeCounter.LongObserver mysqlReplaceCounter = mysqlObserverCreator.labelValues("replace");

	private static final int eMaxKeyStringLength = 256;
	// utf8mb4_bin 是 PAD SPACE，会把 "A" 和 "A " 当作同一主键。
	private static final String KEY_COLLATION = "utf8mb4_0900_bin";
	private static final String KEY_STRING_TYPE = "VARCHAR(" + eMaxKeyStringLength
			+ ") CHARACTER SET utf8mb4 COLLATE " + KEY_COLLATION;
	private static final String MIN_STRING_KEY_VERSION = "8.0.17";
	private static final Pattern MYSQL_VERSION_PREFIX = Pattern.compile("\\d+\\.\\d+\\.\\d+");

	// 另两个过程体SQL文本常量（_ZezeSetInUse_是PROC_SET_IN_USE_SQL），三者一起参与版本戳计算。
	private static final String PROC_SAVE_DATA_WITH_SAME_VERSION_SQL = """
			CREATE PROCEDURE _ZezeSaveDataWithSameVersion_(
			    IN    in_id VARBINARY(%d),
			    IN    in_data LONGBLOB,
			    INOUT inout_version BIGINT,
			    OUT   ret_value INT
			)
			return_label:BEGIN
			    DECLARE old_ver BIGINT;
			    DECLARE row_count INT;
			    DECLARE EXIT HANDLER FOR SQLEXCEPTION BEGIN
			        ROLLBACK;
			        RESIGNAL;
			    END;

			    START TRANSACTION;
			    SET ret_value=1;
			    SET old_ver=NULL;
			    SELECT version INTO old_ver FROM _ZezeDataWithVersion_ WHERE id=in_id;
			    IF old_ver IS NOT NULL THEN
			        IF old_ver <> inout_version THEN
			            SET ret_value=2;
			            ROLLBACK;
			            LEAVE return_label;
			        END IF;
			        SET old_ver = old_ver + 1;
			        -- 更新带版本条件：快照读到更新的窗口内并发写者可双双通过前置校验，
			        -- 无条件UPDATE让后者覆盖前者且双双报成功（丢失更新）。
			        UPDATE _ZezeDataWithVersion_ SET data=in_data, version=old_ver
			            WHERE id=in_id AND version=inout_version;
			        SELECT ROW_COUNT() INTO row_count;
			        IF row_count = 1 THEN
			            SET inout_version = old_ver;
			            SET ret_value=0;
			            COMMIT;
			            LEAVE return_label;
			        END IF;
			        SET ret_value=3;
			        ROLLBACK;
			        LEAVE return_label;
			    END IF;

			    INSERT IGNORE INTO _ZezeDataWithVersion_ VALUES(in_id,in_data,inout_version);
			    SELECT ROW_COUNT() INTO row_count;
			    IF row_count = 1 THEN
			        SET ret_value=0;
			        COMMIT;
			        LEAVE return_label;
			    END IF;
			    SET ret_value=4;
			    IF 1=1 THEN
			        ROLLBACK;
			    END IF;
			    LEAVE return_label;
			END;""".formatted(eMaxKeyLength);

	static final String PROC_CLEAR_IN_USE_SQL = """
			CREATE PROCEDURE _ZezeClearInUse_(
			    IN  in_local_id int,
			    IN  in_global LONGBLOB,
			    OUT ret_value int
			)
			return_label:BEGIN
			    DECLARE instance_count INT;
			    DECLARE empty_bin LONGBLOB;
			    DECLARE row_count INT;
			    DECLARE EXIT HANDLER FOR SQLEXCEPTION BEGIN
			        ROLLBACK;
			        RESIGNAL;
			    END;

			    START TRANSACTION;
			    SET ret_value=1;
			    SELECT COUNT(*) INTO row_count FROM _ZezeDataWithVersion_ WHERE id=X'%s' FOR UPDATE;
			    SET empty_bin = BINARY '';
			    -- 先锁定 empty_bin 行串行化并发 clearInUse，并锁定计数 _ZezeInstances_，
			    -- 避免最后两个实例在 REPEATABLE READ 快照读下各看到 instance_count=1 而残留 empty_bin。
			    SELECT COUNT(*) INTO row_count FROM _ZezeDataWithVersion_ WHERE id=empty_bin FOR UPDATE;
			    DELETE FROM _ZezeInstances_ WHERE localid=in_local_id;
			    SET instance_count=0;
			    SELECT count(*) INTO instance_count FROM _ZezeInstances_ FOR UPDATE;
			    IF instance_count = 0 THEN
			        DELETE FROM _ZezeDataWithVersion_ WHERE id=empty_bin;
			    END IF;
			    SET ret_value=0;
			    IF 1=1 THEN
			        COMMIT;
			    END IF;
			    LEAVE return_label;
			END;""".formatted(HexFormat.of().formatHex(keyOfOperatesProceduresStamp));

	// 版本戳=三个过程体SQL文本的SHA-256（hex）。过程体任何修改都改变戳，从而触发一次DROP+CREATE。
	static String calcOperatesProceduresStamp() {
		var text = PROC_SAVE_DATA_WITH_SAME_VERSION_SQL + "\0" + PROC_SET_IN_USE_SQL + "\0" + PROC_CLEAR_IN_USE_SQL;
		try {
			return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
					.digest(text.getBytes(StandardCharsets.UTF_8)));
		} catch (NoSuchAlgorithmException e) {
			throw new IllegalStateException("SHA-256 unavailable", e); // JVM规范保证存在，不可达
		}
	}

	// 戳的存取走直连SQL而非存储过程：首启/升级时过程可能尚不存在（鸡生蛋）。
	private static @Nullable String getOperatesProceduresStamp(Connection conn) throws SQLException {
		try (var ps = conn.prepareStatement("SELECT data FROM _ZezeDataWithVersion_ WHERE id=?")) {
			ps.setBytes(1, keyOfOperatesProceduresStamp);
			try (var rs = ps.executeQuery()) {
				return rs.next() ? new String(rs.getBytes(1), StandardCharsets.UTF_8) : null;
			}
		}
	}

	private static void writeOperatesProceduresStamp(Connection conn, String stamp) throws SQLException {
		try (var ps = conn.prepareStatement("REPLACE INTO _ZezeDataWithVersion_ VALUES(?,?,?)")) {
			ps.setBytes(1, keyOfOperatesProceduresStamp);
			ps.setBytes(2, stamp.getBytes(StandardCharsets.UTF_8));
			ps.setLong(3, 0);
			ps.executeUpdate();
		}
	}

	public DatabaseMySql(@Nullable Application zeze, DatabaseConf conf) {
		super(zeze, conf);
		initializeDirectOperates(() -> conf.isDisableOperates() ? new NullOperates() : new OperatesMySql());
	}

	private static final Map<String, String> sqlTypeTable = new HashMap<>();

	static {
		sqlTypeTable.put("bool", "BOOL");
		sqlTypeTable.put("byte", "TINYINT");
		sqlTypeTable.put("short", "SMALLINT");
		sqlTypeTable.put("int", "INT");
		sqlTypeTable.put("long", "BIGINT");
		sqlTypeTable.put("float", "FLOAT");
		sqlTypeTable.put("double", "DOUBLE");
		sqlTypeTable.put("binary", "BLOB");
		sqlTypeTable.put("string", "TEXT");
		// json
		sqlTypeTable.put("dynamic", "TEXT");
		sqlTypeTable.put("list", "TEXT");
		sqlTypeTable.put("array", "TEXT");
		sqlTypeTable.put("set", "TEXT");
		sqlTypeTable.put("map", "TEXT");
		sqlTypeTable.put("sortedmap", "TEXT");
		sqlTypeTable.put("gtable", "TEXT");
		// 下面的类型会被展开，这里的类型展开后的实际类型。
		sqlTypeTable.put("vector2", "FLOAT");
		sqlTypeTable.put("vector2int", "INT");
		sqlTypeTable.put("vector3", "FLOAT");
		sqlTypeTable.put("vector3int", "INT");
		sqlTypeTable.put("vector4", "FLOAT");
		sqlTypeTable.put("quaternion", "FLOAT");
	}

	@Override
	public Map<String, String> getSqlTypeMap() {
		return sqlTypeTable;
	}

	@Override
	public String getDecimalValueSqlType() {
		return "LONGTEXT";
	}

	@Override
	public String getKeyStringType() {
		return KEY_STRING_TYPE;
	}

	@Override
	public Database.Table openTable(String name, int id) {
		return new TableMysql(name);
	}

	@Override
	public Database.Table openRelationalTable(String name) {
		return new TableMysqlRelational(name);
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
			String sql = "RENAME TABLE " + tableOldName + " TO " + tableNewName;
			try (var ps = conn.prepareStatement(sql)) {
				ps.executeUpdate();
			}
		}
	}

	// renameTable幂等重跑的判定：查当前schema下表是否存在。
	private static boolean tableExists(Connection conn, String name) throws SQLException {
		try (var ps = conn.prepareStatement(
				"SELECT 1 FROM information_schema.tables WHERE table_schema = DATABASE() AND table_name = ?")) {
			ps.setString(1, name);
			try (var rs = ps.executeQuery()) {
				return rs.next();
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
		try (var conn = dataSource.getConnection()) {
			conn.setAutoCommit(false);
			dropOperatesProcedures(conn);
			conn.commit();
		} catch (SQLException e) {
			throw Task.forceThrow(e);
		}
	}

	// 复用调用方连接删除三个过程并清版本戳，避免在 maxActive=1 时嵌套借连接死锁。
	private static void dropOperatesProcedures(Connection conn) throws SQLException {
		try (var ps = conn.prepareStatement("DROP PROCEDURE IF EXISTS _ZezeSaveDataWithSameVersion_")) {
			ps.executeUpdate();
		}
		try (var ps = conn.prepareStatement("DROP PROCEDURE IF EXISTS _ZezeSetInUse_")) {
			ps.executeUpdate();
		}
		try (var ps = conn.prepareStatement("DROP PROCEDURE IF EXISTS _ZezeClearInUse_")) {
			ps.executeUpdate();
		}
		// 同步清除版本戳，确保下次启动重新创建过程。
		if (tableExists(conn, "_ZezeDataWithVersion_")) {
			try (var ps = conn.prepareStatement("DELETE FROM _ZezeDataWithVersion_ WHERE id=?")) {
				ps.setBytes(1, keyOfOperatesProceduresStamp);
				ps.executeUpdate();
			}
		}
	}

	private final class OperatesMySql implements Operates {
		// 全局启动锁租期（秒），到期自动可接管。
		private static final int LOCK_LEASE_SECONDS = 600;

		/** 纵深兜底：存储过程抛异常（如 1205 锁超时且 innodb_rollback_on_timeout=OFF）时显式回滚，防止泄漏未关闭事务进 Druid 池。 */
		private void rollbackSessionOnProcedureError(Connection conn, SQLException cause) {
			try (var st = conn.createStatement()) {
				st.execute("ROLLBACK");
			} catch (SQLException rollbackEx) {
				cause.addSuppressed(rollbackEx);
				abortAndDiscardConnection(dataSource, conn, cause);
			}
		}

		@Override
		public void setInUse(int localId, String global) {
			for (int i = 0; i < 64; ++i) {
				try (var conn = dataSource.getConnection()) {
					conn.setAutoCommit(true);
					try (var ps = conn.prepareCall("{CALL _ZezeSetInUse_(?,?,?)}")) {
						ps.setInt(1, localId); // in_local_id
						ps.setBytes(2, global.getBytes(StandardCharsets.UTF_8)); // in_global
						ps.registerOutParameter(3, Types.INTEGER); // ret_value
						ps.executeUpdate();
						switch (ps.getInt(3)) {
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
						rollbackSessionOnProcedureError(conn, e);
						throw e;
					}
				} catch (SQLException e) {
					if (!sqlMessageContains(e, "Deadlock"))
						throw Task.forceThrow(e);
				}
			}
			throw new IllegalStateException("setInUse Deadlock");
		}

		@Override
		public int clearInUse(int localId, String global) {
			for (int i = 0; i < 64; ++i) {
				try (var conn = dataSource.getConnection()) {
					conn.setAutoCommit(true);
					try (var ps = conn.prepareCall("{CALL _ZezeClearInUse_(?,?,?)}")) {
						ps.setInt(1, localId); // in_local_id
						ps.setBytes(2, global.getBytes(StandardCharsets.UTF_8)); // in_global
						ps.registerOutParameter(3, Types.INTEGER); // ret_value
						ps.executeUpdate();
						return ps.getInt(3); // Clear 不报告错误，直接返回。
					} catch (SQLException e) {
						rollbackSessionOnProcedureError(conn, e);
						throw e;
					}
				} catch (SQLException e) {
					if (!sqlMessageContains(e, "Deadlock"))
						throw Task.forceThrow(e);
				}
			}
			throw new IllegalStateException("clearInUse Deadlock");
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
				} catch (SQLException e) {
					rollbackSessionOnProcedureError(conn, e);
					throw e;
				}
			} catch (SQLException e) {
				if (isTransientWriteConflict(e))
					return KV.create(0L, false);
				throw Task.forceThrow(e);
			}
		}

		public OperatesMySql() {
			// MySQL 无 CREATE OR REPLACE PROCEDURE，以三个过程体 SHA-256 版本戳门控，仅变化时重建。
			try (var conn = dataSource.getConnection()) {
				conn.setAutoCommit(true);
				var tableDataWithVersionSql = "CREATE TABLE IF NOT EXISTS _ZezeDataWithVersion_(" +
						"id VARBINARY(" + eMaxKeyLength + ") NOT NULL PRIMARY KEY, " +
						"data LONGBLOB NOT NULL, version BIGINT NOT NULL)";
				try (var ps = conn.prepareStatement(tableDataWithVersionSql)) {
					ps.executeUpdate();
				}
				var tableInstancesSql = "CREATE TABLE IF NOT EXISTS _ZezeInstances_(localid int NOT NULL PRIMARY KEY)";
				try (var ps = conn.prepareStatement(tableInstancesSql)) {
					ps.executeUpdate();
				}
				var stamp = calcOperatesProceduresStamp();
				if (stamp.equals(getOperatesProceduresStamp(conn)))
					return;
				// 多节点并发冷启动/升级存储过程时用 MySQL 会话咨询锁串行化 DROP+CREATE，避免节点2 DROP 掉节点1 刚建好的过程。
				boolean locked = false;
				try (var lockPs = conn.prepareStatement("SELECT GET_LOCK('zeze_operates_init', 30)")) {
					try (var rs = lockPs.executeQuery()) {
						locked = rs.next() && rs.getInt(1) == 1;
					}
				}
				try {
					if (stamp.equals(getOperatesProceduresStamp(conn)))
						return;
					// 复用当前连接完成重建与写戳，避免 maxActive=1 时嵌套借连接死锁。
					dropOperatesProcedures(conn);
					// 并发首启撞 "already exist" 视为对方已建同版本，忽略继续。
					try (var ps = conn.prepareStatement(PROC_SAVE_DATA_WITH_SAME_VERSION_SQL)) {
						ps.executeUpdate();
					} catch (SQLException ex) {
						if (!sqlMessageContains(ex, "already exist"))
							throw ex;
					}
					try (var ps = conn.prepareStatement(PROC_SET_IN_USE_SQL)) {
						ps.executeUpdate();
					} catch (SQLException ex) {
						if (!sqlMessageContains(ex, "already exist"))
							throw ex;
					}
					try (var ps = conn.prepareStatement(PROC_CLEAR_IN_USE_SQL)) {
						ps.executeUpdate();
					} catch (SQLException ex) {
						if (!sqlMessageContains(ex, "already exist"))
							throw ex;
					}
					writeOperatesProceduresStamp(conn, stamp);
				} finally {
					if (locked) {
						try (var unlockPs = conn.prepareStatement("SELECT RELEASE_LOCK('zeze_operates_init')")) {
							unlockPs.executeQuery().close();
						} catch (SQLException ignored) {
						}
					}
				}
			} catch (SQLException e) {
				throw Task.forceThrow(e);
			}
		}

		@Override
		public boolean tryLock() {
			// 锁行 version 存租期到期 Unix 秒数（DB 服务器时钟：0=空闲，>0=持锁至该时刻），到期即可接管。
			var createRecordSql = "INSERT IGNORE INTO _ZezeDataWithVersion_ VALUES(?,?,?)";
			var lockSql = "UPDATE _ZezeDataWithVersion_ SET version=UNIX_TIMESTAMP()+" + LOCK_LEASE_SECONDS
					+ " WHERE id=? AND version<=UNIX_TIMESTAMP()";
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
			if (msg.startsWith("Table") && msg.contains("already exists"))
				return true;
		}
		return false;
	}

	public final class TableMysqlRelational implements Database.Table {
		private final String name;
		private final String keyColumns;
		private boolean isNew;
		// volatile：flush线程与drop调用线程可能不同，可见性不得依赖锁外的巧合调度
		private volatile boolean dropped;

		public TableMysqlRelational(String name) {
			this.name = name;
			var table = getDatabase().getTable(name);
			if (table == null)
				throw new IllegalStateException("not found table: " + name);
			var r = table.getRelationalTable();
			if (r == null)
				throw new IllegalStateException("relational table metadata missing: " + name);
			keyColumns = r.currentKeyColumns;
			// Schemas 仅为主键中的 string 分量选择 getKeyStringType()，普通 string 值列为 TEXT。
			var stringKeys = r.current.stream().filter(c -> KEY_STRING_TYPE.equals(c.sqlType)).toList();
			try (var conn = dataSource.getConnection()) {
				if (!stringKeys.isEmpty())
					checkStringKeyVersion(conn.getMetaData().getDatabaseProductVersion());
				conn.setAutoCommit(true);
				// 不依赖可关闭或本地化的警告。只有本次 CREATE 成功才允许跳过物理列核对。
				try (var ps = conn.prepareStatement(r.createTableSql(false))) {
					ps.executeUpdate();
					isNew = true;
				} catch (SQLException e) {
					if (e.getErrorCode() != 1050 || !tableExists(conn, name))
						throw e;
				}
				if (!stringKeys.isEmpty())
					checkStringKeys(conn, r, stringKeys);
			} catch (SQLException e) {
				throw Task.forceThrow(e);
			}
		}

		private void checkStringKeyVersion(String version) {
			// 只比较前三段，允许发行版后缀，例如 8.0.36-0ubuntu0.22.04.1。
			var prefix = MYSQL_VERSION_PREFIX.matcher(version);
			if (!prefix.lookingAt() || Str.parseVersion(prefix.group()) < Str.parseVersion(MIN_STRING_KEY_VERSION))
				throw new IllegalStateException("MySQL relational table " + name + " with string keys requires MySQL "
						+ MIN_STRING_KEY_VERSION + " or later, found " + version);
		}

		private void checkStringKeys(Connection conn, Schemas.RelationalTable r, List<Schemas.Column> keys)
				throws SQLException {
			record Column(String type, @Nullable String collation, boolean primary) {}
			var columns = new TreeMap<String, Column>(String.CASE_INSENSITIVE_ORDER);
			try (var st = conn.createStatement(); var rs = st.executeQuery("SHOW FULL COLUMNS FROM " + name)) {
				while (rs.next())
					columns.put(rs.getString("Field"), new Column(rs.getString("Type"),
							rs.getString("Collation"), "PRI".equals(rs.getString("Key"))));
			}
			for (var key : keys) {
				// tryAlter 尚未执行。重命名可能尚未发生，也可能已执行但尚未发布 Schemas。
				var columnName = key.name;
				if (!columns.containsKey(columnName) && key.change != null)
					columnName = key.change.name;
				var column = columns.get(columnName);
				if (column == null && !isNew && r.add.contains(key))
					continue; // 新增的键分量将由 tryAlter 按新类型创建。
				if (column == null || !column.primary())
					throw new IllegalStateException("Missing MySQL string primary key " + name + "." + columnName
							+ ", check the table definition before opening");
				if (!column.type().startsWith("varchar(") || !KEY_COLLATION.equals(column.collation()))
					throw new IllegalStateException("Incompatible MySQL string primary key " + name + "." + columnName
							+ " (" + column.type() + " COLLATE " + column.collation() + "). Migrate manually: ALTER TABLE "
							+ name + " MODIFY COLUMN " + columnName + " " + KEY_STRING_TYPE + " NOT NULL");
			}
		}

		@Override
		public DatabaseMySql getDatabase() {
			return DatabaseMySql.this;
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
			return dropped ? -1 :
					queryLong1(dataSource, "SELECT TABLE_ROWS FROM information_schema.tables WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='"
							+ name + "'");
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

		// 实际存在的物理列（幂等重放的判定目录）。
		private java.util.HashSet<String> getPhysicalColumns() throws SQLException {
			var columns = new java.util.HashSet<String>();
			try (var conn = dataSource.getConnection()) {
				try (var ps = conn.prepareStatement(
						"SELECT column_name FROM information_schema.columns WHERE table_schema = DATABASE() AND table_name = ?")) {
					ps.setString(1, name);
					try (var rs = ps.executeQuery()) {
						while (rs.next())
							columns.add(rs.getString(1));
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
						if (!physical.contains(c.name))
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
				r.add.removeIf(c -> physical.contains(c.name));
				r.remove.removeIf(c -> !physical.contains(c.name));
				r.change.removeIf(c -> {
					var prev = c.change;
					if (prev == null)
						throw new IllegalStateException("changed column missing previous metadata: " + name + "." + c.name);
					return !physical.contains(prev.name);
				});
			} catch (SQLException e) {
				throw Task.forceThrow(e);
			}
			if (r.add.isEmpty() && r.remove.isEmpty() && r.change.isEmpty()) {
				logger.info("tryAlter no change {} (physical already migrated)", name);
				return;
			}

			var sb = new StringBuilder();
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
				var prev = c.change;
				if (prev == null)
					throw new IllegalStateException("changed column missing previous metadata: " + name + "." + c.name);
				sb.append(" CHANGE COLUMN ").append(prev.name).append(' ')
						.append(c.name).append(' ').append(c.sqlType);
			}
			// 主键列序未变时不重建主键，避免 InnoDB 整表拷贝。
			if (!r.currentKeyColumns.equals(r.getPreviousKeyColumns()))
				sb.append(", DROP PRIMARY KEY, ADD PRIMARY KEY (").append(r.currentKeyColumns).append(')');
			var sql = sb.toString();
			logger.info("tryAlter {} {}", table.getName(), sql);

			try (var conn = dataSource.getConnection()) {
				conn.setAutoCommit(true);
				try (var ps = conn.prepareStatement(sql)) {
					ps.executeUpdate();
				}
			} catch (SQLException e) {
				throw Task.forceThrow(e);
			}
		}

		@Override
		public boolean find(Object key, TableFindHandle callback) {
			return !dropped && findRelational(name, (SQLStatement)key, callback, mysqlSelectCounter);
		}

		@Override
		public boolean containsKey(Object key) {
			return !dropped && containsRelationalKey(name, (SQLStatement)key, mysqlSelectCounter);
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
					throw new IllegalArgumentException("key string too long for mysql relational table '" + name
							+ "': " + s.length() + " > " + eMaxKeyStringLength);
			if (stValue.getSql().isEmpty())
				throw new IllegalStateException("mysql relational table '" + name + "' replace with empty value statement");
			var sql = "REPLACE " + name + " SET " + stKey.getSql() + ", " + stValue.getSql();
			try (var ps = ((JdbcTrans)t).conn.prepareStatement(sql)) {
				setParams(ps, 1, stKey.getParams());
				setParams(ps, stKey.getParams().size() + 1, stValue.getParams());
				ps.executeUpdate();
			} catch (SQLException e) {
				throw Task.forceThrow(e);
			} finally {
				if (timeBegin != 0) // 统计禁用时零开销
					mysqlReplaceCounter.observe(System.nanoTime() - timeBegin);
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
					mysqlDeleteCounter.observe(System.nanoTime() - timeBegin);
			}
		}

		@Override
		public long walkDatabase(WalkMode mode, TableWalkDatabaseHandle callback) throws Exception {
			if (dropped)
				return 0;
			return walkStreamed(relationalWalkSql(name, keyColumns, mode, null), callback::handleRelationRS);
		}

		@Override
		public WalkPage walkDatabase(WalkMode mode, Supplier<@Nullable Object> startKey, int proposeLimit,
									 TableWalkDatabaseHandle callback) throws Exception {
			if (dropped || proposeLimit <= 0)
				return new WalkPage(null, 0);
			return walkRelationalPage(name, keyColumns, mode, (SQLStatement)startKey.get(), proposeLimit, callback);
		}
	}

	public final class TableMysql extends Database.AbstractKVTable {
		private final String name;
		private final String sqlFind, sqlRemove, sqlReplace;
		private final boolean isNew;
		// volatile：flush线程与drop调用线程可能不同，可见性不得依赖锁外的巧合调度
		private volatile boolean dropped;

		public TableMysql(String name) {
			this.name = name;
			// isNew 仅用来在Schemas比较的时候可选的忽略被删除的表，这里没有跟Create原子化。
			// create table if not exists 在表已存在时返回warning，由此检测isNew（原子性由数据库保证）。
			var isNew = true;
			try (var conn = dataSource.getConnection()) {
				conn.setAutoCommit(true);
				var sql = "CREATE TABLE IF NOT EXISTS " + name
						+ "(id VARBINARY(" + eMaxKeyLength + ") NOT NULL PRIMARY KEY, value LONGBLOB NOT NULL)";
				try (var ps = conn.prepareStatement(sql)) {
					ps.executeUpdate();
					isNew = !tableAlreadyExistsWarning(ps.getWarnings());
				}
			} catch (SQLException e) {
				if (!sqlMessageContains(e, "already exist"))
					throw Task.forceThrow(e);
				isNew = false;
			}

			sqlFind = "SELECT value FROM " + name + " WHERE id=?";
			sqlRemove = "DELETE FROM " + name + " WHERE id=?";
			sqlReplace = "REPLACE " + name + " VALUE(?,?)";
			this.isNew = isNew;
		}

		@Override
		public DatabaseMySql getDatabase() {
			return DatabaseMySql.this;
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
			return dropped ? -1 :
					queryLong1(dataSource, "SELECT TABLE_ROWS FROM information_schema.tables WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='"
							+ name + "'");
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
					mysqlSelectCounter.observe(System.nanoTime() - timeBegin);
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
					mysqlDeleteCounter.observe(System.nanoTime() - timeBegin);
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
					mysqlReplaceCounter.observe(System.nanoTime() - timeBegin);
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
			return walkStreamed(s, rs -> callback.handle(rs.getBytes(1), rs.getBytes(2)));
		}

		private long walkKey(TableWalkKeyRaw callback, boolean asc) throws Exception {
			if (dropped)
				return 0;

			var s = "SELECT id FROM " + name + (asc ? " ORDER BY id" : " ORDER BY id DESC");
			return walkStreamed(s, rs -> callback.handle(rs.getBytes(1)));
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
			int code = se.getErrorCode();
			return code == 1213 || code == 1205 || "40001".equals(se.getSQLState());
		});
	}

	@Override
	public void ensureLeaseFenceTable() {
		if (leaseFenceTableReady)
			return;
		var ddl = "CREATE TABLE IF NOT EXISTS " + LeaseFence.TABLE_NAME + "("
				+ "deployment_id VARCHAR(128) CHARACTER SET utf8mb4 COLLATE " + KEY_COLLATION + " NOT NULL, "
				+ "permission_epoch BIGINT NOT NULL, "
				+ "slot_id INT NOT NULL, "
				+ "state TINYINT NOT NULL, "
				+ "seq BIGINT NOT NULL, "
				+ "PRIMARY KEY (deployment_id, permission_epoch, slot_id)) ENGINE=InnoDB";
		try (var conn = dataSource.getConnection()) {
			conn.setAutoCommit(true);
			try (var ps = conn.prepareStatement(ddl)) {
				ps.executeUpdate();
			}
			leaseFenceTableReady = true;
		} catch (SQLException e) {
			throw Task.forceThrow(e);
		}
	}

	@Override
	protected void ensureFloorSentinelRowImpl(String deploymentId) {
		var sql = "INSERT IGNORE INTO " + LeaseFence.TABLE_NAME
				+ " (deployment_id, permission_epoch, slot_id, state, seq) VALUES (?, "
				+ LeaseFence.FLOOR_SENTINEL_EPOCH + ", " + LeaseFence.FLOOR_SENTINEL_SLOT_ID + ", "
				+ LeaseFence.STATE_FLOOR + ", 0)";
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
				+ LeaseFence.STATE_FLOOR + ", ?) ON DUPLICATE KEY UPDATE seq = GREATEST(seq, ?)";
		try (var ps = conn.prepareStatement(sql)) {
			ps.setString(1, deploymentId);
			ps.setLong(2, minActiveEpoch);
			ps.setLong(3, minActiveEpoch);
			ps.executeUpdate();
		}
	}

	@Override
	protected String sqlGcRevokedFencesChunk() {
		return "DELETE FROM " + LeaseFence.TABLE_NAME
				+ " WHERE deployment_id=? AND permission_epoch>? AND permission_epoch<? LIMIT "
				+ GC_REVOKED_FENCES_BATCH_SIZE;
	}

	@Override
	public void activateFenceSlot(String deploymentId, long permissionEpoch, int slotId) {
		var sql = "INSERT IGNORE INTO " + LeaseFence.TABLE_NAME
				+ " (deployment_id, permission_epoch, slot_id, state, seq) VALUES (?, ?, ?, "
				+ LeaseFence.STATE_ACTIVE + ", 0)";
		activateFenceSlotWithFloorGuard(deploymentId, permissionEpoch, slotId, sql);
	}

	@Override
	public void revokeFenceEpoch(String deploymentId, long permissionEpoch, int maxSlots) {
		ensureLeaseFenceTable();
		var sql = "INSERT INTO " + LeaseFence.TABLE_NAME
				+ " (deployment_id, permission_epoch, slot_id, state, seq) VALUES (?, ?, ?, "
				+ LeaseFence.STATE_REVOKED + ", 0) ON DUPLICATE KEY UPDATE state=" + LeaseFence.STATE_REVOKED;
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

	public static long queryLong1(DruidDataSource dataSource, String sql) {
		var timeBegin = ZezeCounter.ENABLE ? System.nanoTime() : 0;
		try (var conn = dataSource.getConnection(); var ps = conn.prepareStatement(sql); var rs = ps.executeQuery()) {
			return rs.next() ? rs.getLong(1) : -1;
		} catch (SQLException e) {
			throw Task.forceThrow(e);
		} finally {
			if (timeBegin != 0) // 统计禁用时零开销
				mysqlSelectCounter.observe(System.nanoTime() - timeBegin);
		}
	}
}
