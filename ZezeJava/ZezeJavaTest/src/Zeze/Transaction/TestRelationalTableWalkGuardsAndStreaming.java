package Zeze.Transaction;

import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.Driver;
import java.sql.DriverPropertyInfo;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Logger;

import Zeze.Application;
import Zeze.Config;
import Zeze.Net.Binary;
import Zeze.Metadata.RelationalSchema;
import Zeze.Metadata.SchemaSnapshot;
import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import Zeze.Serialize.SQLStatement;
import Zeze.Services.GlobalCoordinatorConst;
import Zeze.Util.StableHash;
import Zeze.Util.Task;
import Zeze.Util.ZezeCounter;
import harness.Fast;
import harness.FastServerIds;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mockito;

/**
 * 1. TableX 的 8 个 walk* 入口统一校验事务外调用，覆盖不继承 AbstractKVTable 的关系映射表。
 * 2. TableMysqlRelational.walkDatabase 走流式抓取（walkStreamed），
 *    TablePostgreSQLRelational.walkDatabase 走游标分批（walkCursor），避免全表缓冲 OOM。
 */
@Fast
public class TestRelationalTableWalkGuardsAndStreaming {
	private static final class WalkBean extends Bean {
		long val;

		@Override
		public void encode(ByteBuffer bb) {
			bb.WriteLong(val);
		}

		@Override
		public void decode(IByteBuffer bb) {
			val = bb.ReadLong();
		}

		@Override
		public void decodeResultSet(ArrayList<String> parents, ResultSet rs) throws java.sql.SQLException {
			val = rs.getLong("val");
		}

		@Override
		public void encodeSQLStatement(ArrayList<String> parents, SQLStatement st) {
			st.appendLong("val", val);
		}

		@Override
		public WalkBean copy() {
			var c = new WalkBean();
			c.val = val;
			return c;
		}
	}

	private static final class WalkRelTable extends TableX<Long, WalkBean> {
		int keyEncodes;

		WalkRelTable(int id, String name) {
			super(id, name);
		}

		@Override
		public boolean isRelationalMapping() {
			return true;
		}

		@Override
		public Class<Long> getKeyClass() {
			return Long.class;
		}

		@Override
		public Class<WalkBean> getValueClass() {
			return WalkBean.class;
		}

		@Override
		public Long decodeKey(ByteBuffer bb) {
			return bb.ReadLong();
		}

		@Override
		public ByteBuffer encodeKey(Long key) {
			var bb = ByteBuffer.Allocate(8);
			bb.WriteLong(key);
			return bb;
		}

		@Override
		public Long decodeKeyResultSet(ResultSet rs) throws java.sql.SQLException {
			return rs.getLong("__key");
		}

		@Override
		public void encodeKeySQLStatement(SQLStatement st, Long key) {
			++keyEncodes;
			st.appendLong("__key", key);
		}

		@Override
		public WalkBean newValue() {
			return new WalkBean();
		}
	}

	/** 直接实现 Database.Table（不继承 AbstractKVTable），验证门面守卫在 TableX 生效。 */
	private static final class StubRelationalDatabase extends Database implements DatabaseRelationalMapping {
		final AtomicInteger walkCalls = new AtomicInteger();
		@Nullable ResultSet pointResult;

		StubRelationalDatabase(Config.DatabaseConf conf) {
			super(null, conf);
		}

		@Override
		public Map<String, String> getSqlTypeMap() {
			return Map.of("long", "BIGINT");
		}

		@Override
		public Database.Table openTable(String name, int id) {
			throw new UnsupportedOperationException();
		}

		@Override
		public Database.Table openRelationalTable(String name) {
			return (Database.Table)Proxy.newProxyInstance(Database.Table.class.getClassLoader(),
					new Class<?>[]{Database.Table.class}, (proxy, method, args) -> switch (method.getName()) {
						case "getDatabase" -> this;
						case "close" -> null;
						case "isNew" -> true;
						case "isDropped" -> false;
						case "find" -> {
							try (var rs = pointResult) {
								if (rs == null)
									yield false;
								((TableFindHandle)args[1]).handle(rs);
								yield true;
							}
						}
						case "walkDatabase" -> {
							walkCalls.incrementAndGet();
							yield method.getReturnType() == long.class ? 0L : new WalkPage(null, (int)args[2]);
						}
						default -> throw new UnsupportedOperationException(method.getName());
					});
		}

		@Override
		public Database.Transaction beginTransaction() {
			return new Database.Transaction() {
				@Override
				public void commit() {
				}

				@Override
				public void rollback() {
				}

				@Override
				public void close() {
				}
			};
		}
	}

	private static RelationalSchema.RelationalTable buildRelationalMeta(DatabaseRelationalMapping mapping, String tableName,
			String keyType, String fieldType) {
		var schemas = buildSchemas(tableName, keyType, fieldType);
		return RelationalSchema.build(schemas, null, mapping, tableName);
	}

	private static SchemaSnapshot buildSchemas(String tableName, String keyType, String fieldType) {
		return buildSchemas(tableName, keyType, fieldType, "val");
	}

	private static SchemaSnapshot buildSchemas(String tableName, String keyType, String fieldType, String fieldName) {
		var schemas = new SchemaSnapshot.Builder();
		var bean = new SchemaSnapshot.Bean("WalkBean", false, new SchemaSnapshot.Field(1, fieldName, fieldType));
		schemas.addBean(bean);
		var st = new SchemaSnapshot.Table(tableName, keyType, "WalkBean");
		schemas.addTable(st);
		return schemas.build();
	}

	@Test
	public void decimalValueUsesTextWithoutEnablingDecimalKeys() {
		for (var mysql : new boolean[]{true, false}) {
			var conf = new Config.DatabaseConf();
			conf.setDisableOperates(true);
			conf.setDruidConf(new Config.DruidConf());
			conf.setDatabaseUrl("jdbc:" + (mysql ? "mysql" : "postgresql") + "://rel-walk-test.invalid/decimal");
			DatabaseJdbc database = mysql ? new DatabaseMySql(null, conf) : new DatabasePostgreSQL(null, conf);
			database.start();
			try {
				var mapping = (DatabaseRelationalMapping)database;
				var ddl = buildRelationalMeta(mapping, "decimal_value", "long", "decimal").createTableSql();
				Assertions.assertTrue(ddl.contains(mysql ? "val LONGTEXT" : "val text"), ddl);
				Assertions.assertThrows(UnsupportedOperationException.class,
						() -> buildRelationalMeta(mapping, "decimal_key", "decimal", "long"));

				var previous = buildSchemas("amount", "long", "decimal");
				var current = buildSchemas("amount", "long", "decimal");
				var reopened = RelationalSchema.build(current, previous, mapping, "amount");
				Assertions.assertTrue(reopened.add.isEmpty() && reopened.remove.isEmpty() && reopened.change.isEmpty());

				current = buildSchemas("amount", "long", "decimal", "renamed");
				var renamed = RelationalSchema.build(current, previous, mapping, "amount");
				Assertions.assertEquals(1, renamed.change.size());
				Assertions.assertEquals("renamed", renamed.change.getFirst().current().name);
				var text = buildSchemas("amount", "long", "string");
				Assertions.assertThrows(IllegalStateException.class, () -> RelationalSchema.build(text, previous, mapping, "amount"));
			} finally {
				database.close();
			}
		}
	}

	static Database.Table openRawJdbcTable(DatabaseJdbc db, String name) throws Exception {
		var table = openJdbcTable(db, StableHash.hash32(name), name);
		return java.util.Objects.requireNonNull(table.getStorage()).getDatabaseTable();
	}

	private static WalkRelTable openJdbcTable(DatabaseJdbc db, int id, String name) throws Exception {
		var conf = new Config();
		conf.setNoDatabase(true);
		conf.setServiceManager("disable");
		conf.setServerId(FastServerIds.TEST_RELATIONAL_TABLE_WALK_GUARDS);
		conf.setDefaultTableConf(new Config.TableConf());
		var app = new Application("RelationalWalk", conf);
		var table = new WalkRelTable(id, name);
		db.addTable(table);
		table.open(app, db, buildSchemas(name, "long", "long"));
		return table;
	}

	@Test
	public void testAllEightRelationalWalkEntryPointsRejectActiveTransaction() throws Exception {
		var conf = new Config();
		conf.setServiceManager("disable");
		conf.setServerId(FastServerIds.TEST_RELATIONAL_TABLE_WALK_GUARDS);
		conf.setCheckpointMode(CheckpointMode.Table);
		conf.setDefaultTableConf(new Config.TableConf());
		var dbConf = new Config.DatabaseConf();
		dbConf.setDatabaseUrl("rel_walk_guards_" + conf.getServerId());
		conf.getDatabaseConfMap().put("", dbConf);

		var app = new Application("TestRelationalTableWalkGuardsAndStreaming", conf);
		var table = new WalkRelTable(9919101, "UnitTest_WalkRelGuard");
		var relConf = new Config.DatabaseConf();
		relConf.setName("rel");
		relConf.setDatabaseUrl("rel_walk_stub_" + conf.getServerId());
		var relDb = new StubRelationalDatabase(relConf);

		app.start();
		try {
			table.open(app, relDb, buildSchemas(table.getName(), "long", "long"));

			List<Executable> allEight = List.of(
					() -> table.walk((k, v) -> true),
					() -> table.walkDesc((k, v) -> true),
					() -> table.walkKey(k -> true),
					() -> table.walkKeyDesc(k -> true),
					() -> table.walk(null, 10, (k, v) -> true),
					() -> table.walkDesc(null, 10, (k, v) -> true),
					() -> table.walkKey(null, 10, k -> true),
					() -> table.walkKeyDesc(null, 10, k -> true)
			);

			var rc = app.newProcedure(() -> {
				var names = List.of("walk", "walkDesc", "walkKey", "walkKeyDesc",
						"walk page", "walkDesc page", "walkKey page", "walkKeyDesc page");
				for (int i = 0; i < allEight.size(); i++) {
					var ex = Assertions.assertThrows(IllegalStateException.class, allEight.get(i), names.get(i));
					Assertions.assertTrue(ex.getMessage().contains("without transaction"), names.get(i));
				}
				return Procedure.Success;
			}, "walkInsideTxn").call();
			Assertions.assertEquals(Procedure.Success, rc);
			Assertions.assertEquals(0, relDb.walkCalls.get(), "事务内调用必须在 TableX 门面被拦截，不得到达底层关系表");

			// 事务外调用正常放行
			table.walk((k, v) -> true);
			table.walkKey(null, 10, k -> true);
			Assertions.assertEquals(2, relDb.walkCalls.get(), "事务外调用必须正常委托到底层关系表");
		} finally {
			table.close();
			app.stop();
		}
	}

	// -------------------------------------------------------------------------
	// Stub JDBC 驱动：验证 MySQL walkStreamed 与 PostgreSQL walkCursor
	// -------------------------------------------------------------------------

	private static final ConcurrentHashMap<String, JdbcRecorder> RECORDERS = new ConcurrentHashMap<>();

	private record Binding(String method, int index, Object value) {
	}

	private static final class JdbcRecorder {
		final String productName;
		final List<Binding> bindings = Collections.synchronizedList(new ArrayList<>());
		final List<String> sqlLog = Collections.synchronizedList(new ArrayList<>());
		final List<Integer> fetchSizes = Collections.synchronizedList(new ArrayList<>());
		final List<Boolean> autoCommitLog = Collections.synchronizedList(new ArrayList<>());
		final AtomicInteger commitCount = new AtomicInteger();
		final AtomicInteger closedRows = new AtomicInteger();
		int rowCount = 3;
		@Nullable String failOn;

		JdbcRecorder(String productName) {
			this.productName = productName;
		}
	}

	private static @Nullable Object defaultValue(Class<?> type) {
		if (!type.isPrimitive() || type == void.class)
			return null;
		if (type == boolean.class)
			return false;
		if (type == byte.class)
			return (byte)0;
		if (type == short.class)
			return (short)0;
		if (type == int.class)
			return 0;
		if (type == long.class)
			return 0L;
		if (type == float.class)
			return 0f;
		if (type == double.class)
			return 0d;
		return (char)0;
	}

	private static ResultSet rowsResultSet(JdbcRecorder rec, String sql, int limit) {
		final boolean isConnId = sql.contains("CONNECTION_ID()");
		final int[] cursor = {0};
		final int maxRows = isConnId ? 1 : Math.min(rec.rowCount, limit);
		return (ResultSet)Proxy.newProxyInstance(
				TestRelationalTableWalkGuardsAndStreaming.class.getClassLoader(),
				new Class<?>[]{ResultSet.class}, (p, m, a) -> switch (m.getName()) {
					case "next" -> {
						if ("next".equals(rec.failOn))
							throw new SQLException("next");
						yield ++cursor[0] <= maxRows;
					}
					case "getLong" -> {
						if ("getLong".equals(rec.failOn))
							throw new SQLException("getLong");
						if (isConnId)
							yield 42L;
						long key = sql.contains(" DESC") ? 4 - cursor[0] : cursor[0];
						if ("val".equals(a[0])) {
							Assertions.assertFalse(sql.startsWith("SELECT __key "), "仅扫键时不能读取值列");
							yield key * 10;
						}
						yield key;
					}
					case "close" -> {
						rec.closedRows.incrementAndGet();
						if ("close".equals(rec.failOn))
							throw new SQLException("close");
						yield null;
					}
					case "wasNull" -> false;
					default -> defaultValue(m.getReturnType());
				});
	}

	private static PreparedStatement preparedStatement(JdbcRecorder rec, String sql) {
		int[] limit = {Integer.MAX_VALUE};
		return (PreparedStatement)Proxy.newProxyInstance(
				TestRelationalTableWalkGuardsAndStreaming.class.getClassLoader(),
				new Class<?>[]{PreparedStatement.class}, (p, m, a) -> switch (m.getName()) {
					case "setString", "setBytes", "setInt" -> {
						var value = a[1] instanceof byte[] bytes ? new Binary(bytes) : a[1];
						rec.bindings.add(new Binding(m.getName(), (int)a[0], value));
						if ("setInt".equals(m.getName()) && sql.endsWith(" LIMIT ?"))
							limit[0] = (int)value;
						yield null;
					}
					case "setFetchSize" -> {
						rec.fetchSizes.add((Integer)a[0]);
						yield null;
					}
					case "executeQuery" -> {
						rec.sqlLog.add(sql);
						if ("executeQuery".equals(rec.failOn))
							throw new SQLException("executeQuery");
						yield rowsResultSet(rec, sql, limit[0]);
					}
					case "executeUpdate" -> {
						rec.sqlLog.add(sql);
						yield 0;
					}
					default -> defaultValue(m.getReturnType());
				});
	}

	private static Statement statement(JdbcRecorder rec) {
		return (Statement)Proxy.newProxyInstance(
				TestRelationalTableWalkGuardsAndStreaming.class.getClassLoader(),
				new Class<?>[]{Statement.class}, (p, m, a) -> switch (m.getName()) {
					case "execute" -> {
						rec.sqlLog.add((String)a[0]);
						yield false;
					}
					case "executeQuery" -> {
						var sql = (String)a[0];
						rec.sqlLog.add(sql);
						yield rowsResultSet(rec, sql, Integer.MAX_VALUE);
					}
					default -> defaultValue(m.getReturnType());
				});
	}

	private static Connection connection(JdbcRecorder rec) {
		final boolean[] autoCommit = {true};
		return (Connection)Proxy.newProxyInstance(
				TestRelationalTableWalkGuardsAndStreaming.class.getClassLoader(),
				new Class<?>[]{Connection.class}, (p, m, a) -> switch (m.getName()) {
					case "getAutoCommit" -> autoCommit[0];
					case "setAutoCommit" -> {
						autoCommit[0] = (Boolean)a[0];
						rec.autoCommitLog.add(autoCommit[0]);
						yield null;
					}
					case "commit" -> {
						rec.commitCount.incrementAndGet();
						yield null;
					}
					case "isValid" -> true;
					case "isClosed" -> false;
					case "getTransactionIsolation" -> Connection.TRANSACTION_READ_COMMITTED;
					case "getHoldability" -> ResultSet.CLOSE_CURSORS_AT_COMMIT;
					case "prepareStatement" -> preparedStatement(rec, (String)a[0]);
					case "createStatement" -> statement(rec);
					case "getMetaData" -> Proxy.newProxyInstance(
							TestRelationalTableWalkGuardsAndStreaming.class.getClassLoader(),
							new Class<?>[]{DatabaseMetaData.class},
							(p2, m2, a2) -> "getDatabaseProductName".equals(m2.getName())
									? rec.productName : defaultValue(m2.getReturnType()));
					default -> defaultValue(m.getReturnType());
				});
	}

	public static final class RecordingJdbcDriver implements Driver {
		@Override
		public Connection connect(String url, Properties info) {
			var rec = RECORDERS.get(url);
			if (rec == null)
				throw new IllegalStateException("no recorder for url=" + url);
			return connection(rec);
		}

		@Override
		public boolean acceptsURL(String url) {
			return RECORDERS.containsKey(url);
		}

		@Override
		public DriverPropertyInfo[] getPropertyInfo(String url, Properties info) {
			return new DriverPropertyInfo[0];
		}

		@Override
		public int getMajorVersion() {
			return 1;
		}

		@Override
		public int getMinorVersion() {
			return 0;
		}

		@Override
		public boolean jdbcCompliant() {
			return false;
		}

		@Override
		public Logger getParentLogger() {
			return Logger.getGlobal();
		}
	}

	private static Config.DatabaseConf jdbcConfig(String url) {
		var conf = new Config.DatabaseConf();
		conf.setDisableOperates(true);
		conf.setDatabaseUrl(url);
		conf.setDruidConf(new Config.DruidConf());
		conf.getDruidConf().initialSize = 0;
		conf.getDruidConf().minIdle = 0;
		conf.getDruidConf().maxActive = 1;
		conf.getDruidConf().maxWait = 2000L;
		conf.getDruidConf().driverClassName = RecordingJdbcDriver.class.getName();
		return conf;
	}

	@ParameterizedTest
	@ValueSource(strings = {"mysql", "postgresql"})
	void observerFailureDoesNotLeakPointRead(String backend) throws Exception {
		var url = "jdbc:" + backend + "://rel-walk-test.invalid/point_observer";
		var rec = new JdbcRecorder(backend);
		RECORDERS.put(url, rec);
		var conf = jdbcConfig(url);
		DatabaseJdbc db = backend.equals("mysql") ? new DatabaseMySql(null, conf) : new DatabasePostgreSQL(null, conf);
		db.start();
		try {
			var table = openJdbcTable(db, 9919108, "rel_point_observer");
			var key = table.encodeSqlKey(1L);
			var failure = new IllegalStateException("observer");
			ZezeCounter.LongObserver observer = elapsed -> {
				Assertions.assertEquals(0, db.dataSource.getActiveCount(), "统计前应已归还连接");
				throw failure;
			};
			var calls = new AtomicInteger();
			TableFindHandle callback = value -> calls.incrementAndGet();
			rec.closedRows.set(0);
			if (ZezeCounter.ENABLE) {
				var thrown = Assertions.assertThrows(IllegalStateException.class,
						() -> db.findRelational(table.getName(), key, callback, observer));
				Assertions.assertSame(failure, thrown);
			} else
				Assertions.assertTrue(db.findRelational(table.getName(), key, callback, observer));
			Assertions.assertEquals(1, calls.get());
			Assertions.assertEquals(0, db.dataSource.getActiveCount());
			Assertions.assertEquals(1, rec.closedRows.get());

			rec.failOn = "next";
			var sqlError = Assertions.assertThrows(SQLException.class,
					() -> db.findRelational(table.getName(), key, callback, observer));
			Assertions.assertEquals(1, calls.get());
			Assertions.assertEquals("next", sqlError.getMessage());
			if (ZezeCounter.ENABLE)
				Assertions.assertArrayEquals(new Throwable[]{failure}, sqlError.getSuppressed());
			Assertions.assertEquals(0, db.dataSource.getActiveCount());
			Assertions.assertEquals(2, rec.closedRows.get());
			rec.failOn = null;
			var callbackError = new SQLException("callback");
			Assertions.assertSame(callbackError, Assertions.assertThrows(SQLException.class,
					() -> db.findRelational(table.getName(), key, row -> {
						throw callbackError;
					}, observer)));
			if (ZezeCounter.ENABLE)
				Assertions.assertArrayEquals(new Throwable[]{failure}, callbackError.getSuppressed());
			Assertions.assertEquals(0, db.dataSource.getActiveCount());
			Assertions.assertEquals(3, rec.closedRows.get());
			Assertions.assertNotNull(table.selectFromDatabase(1L));
			Assertions.assertEquals(0, db.dataSource.getActiveCount());
		} finally {
			db.close();
			RECORDERS.remove(url);
		}
	}

	@ParameterizedTest
	@ValueSource(strings = {"getStatement", "getConnection"})
	void storageReadsWithoutLookingUpJdbcOwners(String failure) throws Exception {
		var db = new StubRelationalDatabase(new Config.DatabaseConf());
		var table = new WalkRelTable(9919109, "rel_owned_row");
		var storage = new Storage<>(table, db, table.getName());
		try {
			var rs = Mockito.mock(ResultSet.class);
			db.pointResult = rs;
			Mockito.when(rs.getLong("val")).thenReturn(37L);
			if (failure.equals("getStatement"))
				Mockito.when(rs.getStatement()).thenThrow(new SQLException(failure));
			else {
				var statement = Mockito.mock(Statement.class);
				Mockito.when(rs.getStatement()).thenReturn(statement);
				Mockito.when(statement.getConnection()).thenThrow(new SQLException(failure));
			}
			var value = storage.find(1L);
			Assertions.assertNotNull(value);
			Assertions.assertEquals(37L, value.val);
			Mockito.verify(rs, Mockito.never()).getStatement();
			Mockito.verify(rs).close();
		} finally {
			storage.close();
			db.close();
		}
	}

	@ParameterizedTest
	@ValueSource(strings = {"mysql", "postgresql"})
	void callbackFailureSurvivesResultSetCloseFailure(String backend) throws Exception {
		var url = "jdbc:" + backend + "://rel-walk-test.invalid/point_callback";
		var rec = new JdbcRecorder(backend);
		RECORDERS.put(url, rec);
		var conf = jdbcConfig(url);
		DatabaseJdbc db = backend.equals("mysql") ? new DatabaseMySql(null, conf) : new DatabasePostgreSQL(null, conf);
		db.start();
		try {
			var table = openJdbcTable(db, 9919110, "rel_point_callback");
			var storage = table.getStorage();
			Assertions.assertNotNull(storage);
			var raw = storage.getDatabaseTable();
			var failure = new IllegalStateException("callback");
			rec.closedRows.set(0);
			rec.failOn = "close";
			var thrown = Assertions.assertThrows(IllegalStateException.class,
					() -> raw.find(table.encodeSqlKey(1L), row -> {
						throw failure;
					}));
			Assertions.assertSame(failure, thrown);
			Assertions.assertEquals(1, thrown.getSuppressed().length);
			Assertions.assertEquals("close", thrown.getSuppressed()[0].getMessage());
			Assertions.assertEquals(1, rec.closedRows.get());
			Assertions.assertEquals(0, db.dataSource.getActiveCount());
			rec.failOn = null;
			Assertions.assertNotNull(storage.find(1L));
		} finally {
			db.close();
			RECORDERS.remove(url);
		}
	}

	@ParameterizedTest
	@ValueSource(strings = {"mysql", "postgresql"})
	void pointReadsReturnRowsAndReleaseJdbcResources(String backend) throws Exception {
		var url = "jdbc:" + backend + "://rel-walk-test.invalid/point_reads";
		var rec = new JdbcRecorder(backend);
		RECORDERS.put(url, rec);
		var conf = jdbcConfig(url);
		DatabaseJdbc db = backend.equals("mysql") ? new DatabaseMySql(null, conf) : new DatabasePostgreSQL(null, conf);
		db.start();
		try {
			var table = openJdbcTable(db, 9919105, "rel_point_reads");
			var storage = table.getStorage();
			Assertions.assertNotNull(storage);
			rec.sqlLog.clear();
			rec.closedRows.set(0);
			rec.rowCount = 1;
			var value = table.selectFromDatabase(1L);
			Assertions.assertNotNull(value);
			Assertions.assertEquals(10L, value.val);
			Assertions.assertEquals(0, db.dataSource.getActiveCount());
			rec.failOn = "getLong"; // 存在性查询不得读取值列。
			Assertions.assertTrue(storage.containsKey(1L));
			Assertions.assertEquals(List.of("SELECT * FROM rel_point_reads WHERE __key=1",
					"SELECT 1 FROM rel_point_reads WHERE __key=1 LIMIT 1"), rec.sqlLog);
			Assertions.assertEquals(2, table.keyEncodes);
			Assertions.assertEquals(2, rec.closedRows.get());
			Assertions.assertEquals(0, db.dataSource.getActiveCount());

			rec.rowCount = 0;
			Assertions.assertNull(storage.find(2L));
			Assertions.assertFalse(storage.containsKey(2L));
			Assertions.assertEquals(4, rec.closedRows.get());
			Assertions.assertEquals(0, db.dataSource.getActiveCount());

			// 在执行、首行定位、Bean 解码或结果集关闭时失败，都要归还连接。
			rec.rowCount = 1;
			for (var step : List.of("executeQuery", "next", "getLong", "close")) {
				int closedBefore = rec.closedRows.get();
				rec.failOn = step;
				var e = Assertions.assertThrows(SQLException.class, () -> storage.find(1L));
				Assertions.assertEquals(step, e.getMessage());
				Assertions.assertEquals(0, db.dataSource.getActiveCount(), step);
				Assertions.assertEquals(closedBefore + (step.equals("executeQuery") ? 0 : 1), rec.closedRows.get(), step);
			}
			rec.failOn = null;
			Assertions.assertNotNull(storage.find(1L));

			var raw = storage.getDatabaseTable();
			var encoded = table.encodeSqlKey(1L);
			raw.drop();
			rec.sqlLog.clear();
			int encodes = table.keyEncodes;
			Assertions.assertFalse(raw.find(encoded, row -> Assertions.fail("删表后不应回调")));
			Assertions.assertNull(storage.find(1L));
			Assertions.assertFalse(storage.containsKey(1L));
			Assertions.assertEquals(encodes, table.keyEncodes, "删表后点查不得再编码键");
			Assertions.assertTrue(rec.sqlLog.isEmpty());
		} finally {
			db.close();
			RECORDERS.remove(url);
		}
	}

	@ParameterizedTest
	@ValueSource(strings = {"mysql", "postgresql"})
	void rawPointReadsBindCompositeKeyInColumnOrder(String backend) throws Exception {
		var url = "jdbc:" + backend + "://rel-walk-test.invalid/composite_point_reads";
		var rec = new JdbcRecorder(backend);
		RECORDERS.put(url, rec);
		var conf = jdbcConfig(url);
		DatabaseJdbc db = backend.equals("mysql") ? new DatabaseMySql(null, conf) : new DatabasePostgreSQL(null, conf);
		db.start();
		try {
			var table = openJdbcTable(db, 9919107, "rel_composite_point_reads");
			var storage = table.getStorage();
			Assertions.assertNotNull(storage);
			var raw = storage.getDatabaseTable();
			var key = new SQLStatement();
			key.appendString("tenant", "a, b=?");
			key.appendLong("seq", 17);
			key.appendBinary("suffix", new Binary(new byte[]{42, 0, -1, 42}, 1, 2));
			var expected = List.of(new Binding("setString", 1, "a, b=?"),
					new Binding("setBytes", 2, new Binary(new byte[]{0, -1})));
			rec.bindings.clear();
			rec.sqlLog.clear();
			rec.closedRows.set(0);
			var seen = new ArrayList<Long>();
			var caller = Thread.currentThread();
			Assertions.assertTrue(raw.find(key, row -> {
				Assertions.assertSame(caller, Thread.currentThread());
				var rs = Assertions.assertInstanceOf(ResultSet.class, row);
				Assertions.assertEquals(1, db.dataSource.getActiveCount());
				Assertions.assertEquals(0, rec.closedRows.get());
				seen.add(rs.getLong("val"));
			}));
			Assertions.assertEquals(List.of(10L), seen, "只回调已定位到的第一行");
			Assertions.assertEquals(0, db.dataSource.getActiveCount());
			Assertions.assertEquals(1, rec.closedRows.get());
			Assertions.assertEquals(expected, rec.bindings);
			rec.bindings.clear();
			Assertions.assertTrue(raw.containsKey(key));
			Assertions.assertEquals(expected, rec.bindings);
			Assertions.assertFalse(rec.sqlLog.isEmpty(), "必须下发带复合键条件的查询");
			for (var sql : rec.sqlLog)
				Assertions.assertTrue(sql.replaceAll(" +", " ").contains("WHERE tenant=? AND seq=17 AND suffix=?"));

			rec.rowCount = 0;
			Assertions.assertFalse(raw.find(key, row -> Assertions.fail("未命中不应回调")));
			Assertions.assertEquals(0, db.dataSource.getActiveCount());
			Assertions.assertEquals(3, rec.closedRows.get());
		} finally {
			db.close();
			RECORDERS.remove(url);
		}
	}

	@Test
	void relationalTableOnKvBackendUsesBinaryPointReads() throws Exception {
		var table = new WalkRelTable(9919106, "kv_point_reads");
		var conf = new Config.DatabaseConf();
		conf.setDatabaseUrl("rel_walk_guards_" + FastServerIds.TEST_RELATIONAL_TABLE_WALK_GUARDS);
		var db = new DatabaseMemory(null, conf);
		var storage = new Storage<>(table, db, table.getName());
		try {
			var raw = storage.getDatabaseTable();
			var value = new WalkBean();
			value.val = 37;
			try (var txn = db.beginTransaction()) {
				raw.replace(txn, table.encodeKey(1L), ByteBuffer.encode(value));
				raw.replace(txn, table.encodeKey(2L), ByteBuffer.Wrap(ByteBuffer.Empty)); // 不可解码，仍然存在。
				txn.commit();
			}
			var seen = new ArrayList<Long>();
			var caller = Thread.currentThread();
			Assertions.assertTrue(raw.find(table.encodeKey(1L), bytes -> {
				Assertions.assertSame(caller, Thread.currentThread());
				seen.add(Assertions.assertInstanceOf(ByteBuffer.class, bytes).ReadLong());
			}));
			Assertions.assertEquals(List.of(37L), seen);
			Assertions.assertTrue(raw.find(table.encodeKey(2L), bytes ->
					seen.add((long)Assertions.assertInstanceOf(ByteBuffer.class, bytes).size())));
			Assertions.assertEquals(List.of(37L, 0L), seen);
			Assertions.assertFalse(raw.find(table.encodeKey(3L), bytes -> Assertions.fail("未命中不应回调")));
			var failure = new SQLException("callback");
			Assertions.assertSame(failure, Assertions.assertThrows(SQLException.class,
					() -> raw.find(table.encodeKey(1L), bytes -> {
						throw failure;
					})));
			var stored = storage.find(1L);
			Assertions.assertNotNull(stored);
			Assertions.assertEquals(37, stored.val);
			Assertions.assertTrue(storage.containsKey(2L));
			Assertions.assertFalse(storage.containsKey(3L));
			Assertions.assertNull(storage.find(3L));
			Assertions.assertEquals(0, table.keyEncodes);
		} finally {
			storage.close();
			db.close();
		}
	}

	@ParameterizedTest
	@ValueSource(strings = {"mysql", "postgresql"})
	void skippedPagesDoNotEncodeCursor(String backend) throws Exception {
		var url = "jdbc:" + backend + "://rel-walk-test.invalid/skipped_pages";
		var rec = new JdbcRecorder(backend);
		RECORDERS.put(url, rec);
		var conf = jdbcConfig(url);
		DatabaseJdbc db = backend.equals("mysql") ? new DatabaseMySql(null, conf) : new DatabasePostgreSQL(null, conf);
		db.start();
		try {
			var table = openJdbcTable(db, 9919104, "rel_skipped_pages");
			var ends = new ArrayList<Long>();
			var keys = new TableWalkKey<Long>() {
				@Override
				public boolean handle(Long key) {
					return Assertions.fail("跳过的分页不应返回记录");
				}

				@Override
				public long endWalk(long count) {
					ends.add(count);
					return count;
				}
			};

			// 必须用非空起始键，才能发现后端跳过查询前已经触发了编码。
			rec.sqlLog.clear();
			Assertions.assertNull(table.walkKey(1L, 0, keys));
			Assertions.assertNull(table.walkDatabaseKeyDesc(4L, -1, keys));
			Assertions.assertTrue(rec.sqlLog.isEmpty());
			Assertions.assertEquals(0, table.keyEncodes);
			Assertions.assertEquals(List.of(0L, 0L), ends);

			var storage = table.getStorage();
			Assertions.assertNotNull(storage);
			storage.getDatabaseTable().drop();
			rec.sqlLog.clear();
			Assertions.assertNull(table.walkDatabaseKey(1L, 2, keys));
			Assertions.assertNull(table.walkKeyDesc(4L, 2, keys));
			Assertions.assertTrue(rec.sqlLog.isEmpty());
			Assertions.assertEquals(0, table.keyEncodes);
			Assertions.assertEquals(List.of(0L, 0L, 0L, 0L), ends);
		} finally {
			db.close();
			RECORDERS.remove(url);
		}
	}

	@ParameterizedTest
	@ValueSource(strings = {"mysql", "postgresql"})
	void compositeCursorBindsStringAndBinaryBeforeLimit(String backend) throws Exception {
		var url = "jdbc:" + backend + "://rel-walk-test.invalid/composite_pages";
		var rec = new JdbcRecorder(backend);
		RECORDERS.put(url, rec);
		var conf = jdbcConfig(url);
		DatabaseJdbc db = backend.equals("mysql") ? new DatabaseMySql(null, conf) : new DatabasePostgreSQL(null, conf);
		db.start();
		try {
			var start = new SQLStatement();
			start.appendString("tenant", "a, b=?");
			start.appendLong("seq", 17); // 数字内联，不占 JDBC 参数位置。
			start.appendBinary("suffix", new Binary(new byte[]{42, 0, -1, 42}, 1, 2));
			var seen = new ArrayList<Long>();
			var callback = new TableWalkDatabaseHandle() {
				@Override
				public boolean handleKV(byte[] key, byte @Nullable [] value) {
					return Assertions.fail("关系表必须通过 ResultSet 回调");
				}

				@Override
				public boolean handleRelationRS(ResultSet rs) throws Exception {
					return seen.add(rs.getLong("val"));
				}
			};
			for (var mode : List.of(Database.WalkMode.ROWS, Database.WalkMode.ROWS_DESC)) {
				rec.sqlLog.clear();
				rec.bindings.clear();
				seen.clear();
				db.walkRelationalPage("pages", "tenant,seq,suffix", mode, start, 2, callback);
				var predicate = mode.desc ? "<" : ">";
				var order = mode.desc ? "tenant DESC,seq DESC,suffix DESC" : "tenant,seq,suffix";
				Assertions.assertEquals(List.of("SELECT * FROM pages WHERE (tenant, seq, suffix) "
						+ predicate + " (?, 17, ?) ORDER BY " + order + " LIMIT ?"), rec.sqlLog);
				Assertions.assertEquals(List.of(
						new Binding("setString", 1, "a, b=?"),
						new Binding("setBytes", 2, new Binary(new byte[]{0, -1})),
						new Binding("setInt", 3, 2)), rec.bindings);
				Assertions.assertEquals(mode.desc ? List.of(30L, 20L) : List.of(10L, 20L), seen);
			}
		} finally {
			db.close();
			RECORDERS.remove(url);
		}
	}

	@ParameterizedTest
	@ValueSource(strings = {"mysql", "postgresql"})
	void relationalPagesRespectCachedDeletesAndEarlyStop(String backend) throws Exception {
		Task.tryInitThreadPool();
		var url = "jdbc:" + backend + "://rel-walk-test.invalid/pages";
		var rec = new JdbcRecorder(backend);
		RECORDERS.put(url, rec);
		try {
			DatabaseJdbc db = backend.equals("mysql") ? new DatabaseMySql(null, jdbcConfig(url))
					: new DatabasePostgreSQL(null, jdbcConfig(url));
			db.start();
			try {
				checkRelationalPages(openJdbcTable(db, 9919199, "rel_pages"), rec);
			} finally {
				db.close();
			}
		} finally {
			RECORDERS.remove(url);
		}
	}

	private static void checkRelationalPages(WalkRelTable table, JdbcRecorder rec) throws Exception {
		// 模拟三个已删除但尚未落库的键。即使业务回调一次也没收到，续扫键仍是最后扫描的主键。
		var cache = table.requireCache();
		for (long k : List.of(1L, 2L, 3L)) {
			var r = cache.getOrAdd(k, () -> new Record1<>(table, k, null));
			r.setState(GlobalCoordinatorConst.StateModify);
			r.setSoftValue(null);
		}
		var seen = new ArrayList<Long>();
		var ends = new ArrayList<Long>();
		var keys = new TableWalkKey<Long>() {
			@Override
			public boolean handle(Long key) {
				seen.add(key);
				return false;
			}

			@Override
			public long endWalk(long count) {
				ends.add(count);
				return count;
			}
		};
		rec.sqlLog.clear();
		Assertions.assertEquals(1L, table.walkKeyDesc(4L, 5, keys));
		Assertions.assertEquals(1, table.keyEncodes);
		Assertions.assertTrue(seen.isEmpty());
		Assertions.assertEquals(List.of("SELECT __key FROM " + table.getName()
				+ " WHERE __key<4 ORDER BY __key DESC LIMIT ?"), rec.sqlLog);
		Assertions.assertEquals(3L, table.walkDatabaseKeyDesc(4L, 5, keys));
		Assertions.assertEquals(List.of(3L), seen);
		Assertions.assertNull(table.walkDatabaseKey(null, 0, keys));
		Assertions.assertEquals(List.of(5L, 5L, 0L), ends);

		// 缓存中的更新只影响 walk，原始数据库行由 walkDatabase 解码。
		var cached = new WalkBean();
		cached.val = 99;
		var record = cache.get(1L);
		Assertions.assertNotNull(record);
		record.setSoftValue(cached);
		rec.sqlLog.clear();
		seen.clear();
		Assertions.assertEquals(3L, table.walk(0L, 5, (k, v) -> {
			Assertions.assertFalse(record.isHeldByCurrentThread());
			Assertions.assertNotSame(cached, v);
			seen.add(v.val);
			return true;
		}));
		Assertions.assertEquals(List.of(99L), seen);
		Assertions.assertEquals(List.of("SELECT * FROM " + table.getName()
				+ " WHERE __key>0 ORDER BY __key LIMIT ?"), rec.sqlLog);
		seen.clear();
		Assertions.assertEquals(2L, table.walkDatabase(null, 5, (k, v) -> {
			seen.add(v.val);
			return k < 2;
		}));
		Assertions.assertEquals(List.of(10L, 20L), seen);
	}

	@Test
	public void testMysqlRelationalWalkDatabaseUsesStreamingAndKillsOnEarlyStop() throws Exception {
		Task.tryInitThreadPool();
		var url = "jdbc:mysql://rel-walk-test.invalid/mysql_streaming_walk";
		var rec = new JdbcRecorder("MySQL");
		RECORDERS.put(url, rec);
		var db = new DatabaseMySql(null, jdbcConfig(url));
		db.start();
		try {
			var table = openJdbcTable(db, 9919102, "rel_mysql_walk");

			// 1. walkDatabase 提前返回 false：必须启用 Integer.MIN_VALUE 流式并发送 KILL QUERY
			var seen = new ArrayList<Long>();
			var count = table.walkDatabase((k, v) -> {
				seen.add(k);
				Assertions.assertEquals(k * 10L, v.val);
				return false;
			});
			Assertions.assertEquals(1L, count);
			Assertions.assertEquals(List.of(1L), seen);
			Assertions.assertTrue(rec.fetchSizes.contains(Integer.MIN_VALUE),
					"MySQL 关系表 walkDatabase 必须走 walkStreamed(Integer.MIN_VALUE)");
			Assertions.assertTrue(rec.sqlLog.contains("SET SESSION net_write_timeout=600"));
			Assertions.assertTrue(rec.sqlLog.contains("KILL QUERY 42"),
					"流式提前中断必须发送 KILL QUERY 中止服务端推送");
			Assertions.assertTrue(rec.sqlLog.contains("SET SESSION net_write_timeout=DEFAULT"));

			// 2. walkDatabaseKey 全量走完：同样走 walkStreamed
			rec.fetchSizes.clear();
			rec.sqlLog.clear();
			var keys = new ArrayList<Long>();
			var keyCount = table.walkDatabaseKey(k -> {
				keys.add(k);
				return true;
			});
			Assertions.assertEquals(3L, keyCount);
			Assertions.assertEquals(List.of(1L, 2L, 3L), keys);
			Assertions.assertTrue(rec.fetchSizes.contains(Integer.MIN_VALUE),
					"MySQL 关系表 walkDatabaseKey 必须走 walkStreamed(Integer.MIN_VALUE)");
			Assertions.assertEquals(0, db.dataSource.getActiveCount());
		} finally {
			db.close();
			RECORDERS.remove(url);
		}
	}

	@Test
	public void testPostgresqlRelationalWalkDatabaseUsesCursorBatching() throws Exception {
		Task.tryInitThreadPool();
		var url = "jdbc:postgresql://rel-walk-test.invalid/pg_cursor_walk";
		var rec = new JdbcRecorder("PostgreSQL");
		RECORDERS.put(url, rec);
		var db = new DatabasePostgreSQL(null, jdbcConfig(url));
		db.start();
		try {
			var table = openJdbcTable(db, 9919103, "rel_pg_walk");

			// 1. walkDatabase 提前返回 false：必须走 walkCursor（autoCommit=false + fetchSize>0 + commit）
			var seen = new ArrayList<Long>();
			var count = table.walkDatabase((k, v) -> {
				seen.add(k);
				Assertions.assertEquals(k * 10L, v.val);
				return false;
			});
			Assertions.assertEquals(1L, count);
			Assertions.assertEquals(List.of(1L), seen);
			Assertions.assertTrue(rec.fetchSizes.stream().anyMatch(size -> size > 0),
					"PostgreSQL 关系表 walkDatabase 必须走 walkCursor(fetchSize>0)");
			Assertions.assertTrue(rec.sqlLog.contains("SET LOCAL idle_in_transaction_session_timeout=0"));
			Assertions.assertTrue(rec.autoCommitLog.contains(false));
			Assertions.assertTrue(rec.commitCount.get() >= 1);

			// 2. walkDatabaseKey 全量走完：同样走 walkCursor
			rec.fetchSizes.clear();
			rec.sqlLog.clear();
			var keys = new ArrayList<Long>();
			var keyCount = table.walkDatabaseKey(k -> {
				keys.add(k);
				return true;
			});
			Assertions.assertEquals(3L, keyCount);
			Assertions.assertEquals(List.of(1L, 2L, 3L), keys);
			Assertions.assertTrue(rec.fetchSizes.stream().anyMatch(size -> size > 0),
					"PostgreSQL 关系表 walkDatabaseKey 必须走 walkCursor(fetchSize>0)");
			Assertions.assertEquals(0, db.dataSource.getActiveCount());
		} finally {
			db.close();
			RECORDERS.remove(url);
		}
	}
}
