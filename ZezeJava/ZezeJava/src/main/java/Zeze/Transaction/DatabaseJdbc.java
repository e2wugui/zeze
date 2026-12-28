package Zeze.Transaction;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Objects;
import java.util.StringJoiner;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import Zeze.Application;
import Zeze.Config.DatabaseConf;
import Zeze.Net.Binary;
import Zeze.Serialize.SQLStatement;
import Zeze.Util.Task;
import Zeze.Util.ZezeCounter;
import com.alibaba.druid.pool.DruidDataSource;
import org.jspecify.annotations.Nullable;

/** JDBC 数据库公共基类：统一 Druid 连接池配置与 JdbcTrans 连接事务的借还管理。 */
public abstract class DatabaseJdbc extends Database {
	protected final DruidDataSource dataSource = new DruidDataSource();

	// JDBC walk流式抓取的逐行回调（MySQL walkStreamed与PG walkCursor共用）：
	// 返回false中断walk，计数语义遵循Database.AbstractKVTable.walk契约。
	@FunctionalInterface
	public interface JdbcWalkRow {
		boolean handle(ResultSet rs) throws Exception; // false=中断walk
	}

	public DatabaseJdbc(@Nullable Application zeze, DatabaseConf conf) {
		super(zeze, conf);

		var dc = conf.getDruidConf();
		if (dc == null)
			throw new IllegalStateException("druidConf is not configured: " + conf.getDatabaseUrl());
		var ds = dataSource;

		// 数据库连接的URL: jdbc:mysql://localhost:3306/dbname?user=root&password=xxxx&useSSL=false&serverTimezone=UTC
		ds.setUrl(conf.getDatabaseUrl());

		// 数据库驱动类名, null表示根据url前缀自动设置, 默认:null
		ds.setDriverClassName(dc.driverClassName);

		// 连接的用户名, 如果URL有用户名则可以不设置或设置为null, 默认:null
		ds.setUsername(dc.userName);

		// 连接的密码, 如果URL有密码则可以不设置或设置为null, 默认:null
		ds.setPassword(dc.password);

		// 总是开启PreparedStatement缓存, 默认:false
		ds.setPoolPreparedStatements(true);

		// 总是设置,防止错误连接的结果被下一个查询得到, 默认:false
		ds.setKillWhenSocketReadTimeout(true);

		// 初始连接数, 默认:0
		ds.setInitialSize(Objects.requireNonNullElse(dc.initialSize, 4));

		// 最小空闲连接数, 默认:0
		ds.setMinIdle(Objects.requireNonNullElse(dc.minIdle, 4));

		// 最大连接数(MySQL服务器连接数上限默认151), 默认:8
		ds.setMaxActive(Objects.requireNonNullElse(dc.maxActive, 4));

		// 等待可用连接的超时时间, <=0表示没有超时, 默认:-1
		ds.setMaxWait(Objects.requireNonNullElse(dc.maxWait, -1L));

		// 闲置连接最小存活时间, null用Druid默认(30分钟)。
		if (dc.minEvictableIdleTimeMillis != null)
			ds.setMinEvictableIdleTimeMillis(dc.minEvictableIdleTimeMillis);

		// 每个连接的PreparedStatement缓存数量上限(MySQL服务器总量上限默认16K), 开启缓存时默认:10
		ds.setMaxOpenPreparedStatements(Objects.requireNonNullElse(dc.maxOpenPreparedStatements, 256));

		// 通常无需配置, 默认:-1
		ds.setPhyMaxUseCount(Objects.requireNonNullElse(dc.phyMaxUseCount, -1));

		// 通常无需配置, 默认:-1
		ds.setPhyTimeoutMillis(Objects.requireNonNullElse(dc.phyTimeoutMillis, -1L));
	}

	private static final Pattern PATTERN_COMMA = Pattern.compile(", ");

	protected static void setParams(PreparedStatement ps, int start, ArrayList<Object> params) throws SQLException {
		for (int i = 0; i < params.size(); ++i) {
			var p = params.get(i);
			if (p instanceof String str)
				ps.setString(i + start, str);
			else
				ps.setBytes(i + start, ((Binary)p).toBytes());
		}
	}

	protected static String buildKeyWhere(SQLStatement key) {
		return key.getSql().toString().replace(",", " AND ");
	}

	private static @Nullable AutoCloseable selectTimer(ZezeCounter.LongObserver counter) {
		if (!ZezeCounter.ENABLE)
			return null;
		var start = System.nanoTime();
		return () -> counter.observe(System.nanoTime() - start);
	}

	protected final boolean findRelational(String name, SQLStatement key, TableFindHandle callback,
										   ZezeCounter.LongObserver counter) {
		var sql = "SELECT * FROM " + name + " WHERE " + buildKeyWhere(key);
		return queryRelationalKey(sql, key, callback, counter);
	}

	protected final boolean containsRelationalKey(String name, SQLStatement key, ZezeCounter.LongObserver counter) {
		var sql = "SELECT 1 FROM " + name + " WHERE " + buildKeyWhere(key) + " LIMIT 1";
		return queryRelationalKey(sql, key, null, counter);
	}

	private boolean queryRelationalKey(String sql, SQLStatement key, @Nullable TableFindHandle callback,
									   ZezeCounter.LongObserver counter) {
		// 统计最后执行，保证连接先归还，查询或回调异常优先于统计异常。
		try (var ignored = selectTimer(counter);
			 var conn = dataSource.getConnection(); var ps = conn.prepareStatement(sql)) {
			setParams(ps, 1, key.getParams());
			try (var rs = ps.executeQuery()) {
				if (!rs.next())
					return false;
				if (callback != null)
					callback.handle(rs);
				return true;
			}
		} catch (Exception e) {
			throw Task.forceThrow(e);
		}
	}

	static String pagedKeyWhere(String sql, boolean asc) {
		// 复合 key 使用行值比较 (col1,col2) > (v1,v2)，与 ORDER BY 元组字典序一致。
		if (!sql.contains(", "))
			return " WHERE " + sql.replace('=', asc ? '>' : '<'); // 单列保持原样
		var columns = new StringJoiner(", ");
		var values = new StringJoiner(", ");
		for (var pair : PATTERN_COMMA.split(sql)) {
			var eq = pair.indexOf('=');
			columns.add(pair.substring(0, eq));
			values.add(pair.substring(eq + 1));
		}
		return " WHERE (" + columns + ") " + (asc ? '>' : '<') + " (" + values + ")";
	}

	protected static String relationalWalkSql(String name, String keyColumns, WalkMode mode,
											  @Nullable SQLStatement start) {
		var columns = mode.keyOnly ? keyColumns : "*";
		var where = start != null ? pagedKeyWhere(start.getSql().toString(), !mode.desc) : "";
		var order = mode.desc ? keyColumns.replace(",", " DESC,") + " DESC" : keyColumns;
		return "SELECT " + columns + " FROM " + name + where + " ORDER BY " + order;
	}

	protected final WalkPage walkRelationalPage(String name, String keyColumns, WalkMode mode,
												@Nullable SQLStatement start, int proposeLimit,
												TableWalkDatabaseHandle callback) throws Exception {
		var sql = relationalWalkSql(name, keyColumns, mode, start) + " LIMIT ?";
		try (var conn = dataSource.getConnection(); var ps = conn.prepareStatement(sql)) {
			int limitIndex = 1;
			if (start != null) {
				setParams(ps, 1, start.getParams());
				limitIndex += start.getParams().size();
			}
			ps.setInt(limitIndex, proposeLimit);
			try (var rs = ps.executeQuery()) {
				while (rs.next()) {
					if (!callback.handleRelationRS(rs))
						break;
				}
			}
		}
		return new WalkPage(null, proposeLimit);
	}

	/** 构造期元数据初始化成功后才交付连接池，失败则释放尚无外部属主的池。 */
	protected final void initializeDirectOperates(Supplier<Operates> factory) {
		try {
			setDirectOperates(factory.get());
		} catch (Throwable failure) {
			try {
				dataSource.close();
			} catch (Throwable closeFailure) {
				failure.addSuppressed(closeFailure);
			}
			throw Task.forceThrow(failure);
		}
	}

	@Override
	public void close() {
		try {
			super.close();
		} catch (Throwable e) { // logger.error
			logger.error("Database.close exception:", e);
		}
		try {
			dataSource.close();
		} catch (Throwable e) { // logger.error
			logger.error("DruidDataSource.close exception:", e);
		}
	}

	@Override
	public Transaction beginTransaction() {
		Connection conn = null;
		try {
			conn = dataSource.getConnection();
			return new JdbcTrans(conn);
		} catch (SQLException e) {
			// JdbcTrans 构造失败时归还已借连接，防止连接池泄漏。
			if (conn != null) {
				try {
					conn.close();
				} catch (SQLException ce) {
					e.addSuppressed(ce);
				}
			}
			throw Task.forceThrow(e);
		}
	}

	private static final String SQL_CHECK_AND_ADVANCE_FENCE =
			"UPDATE " + LeaseFence.TABLE_NAME
					+ " SET seq=? WHERE deployment_id=? AND permission_epoch=? AND slot_id=? AND state="
					+ LeaseFence.STATE_ACTIVE + " AND seq<?";
	protected static final int GC_REVOKED_FENCES_BATCH_SIZE = 1000;
	private static final String SQL_GC_REVOKED_FENCES =
			"DELETE FROM " + LeaseFence.TABLE_NAME
					+ " WHERE deployment_id=? AND permission_epoch>? AND permission_epoch<?";
	protected static final String SQL_SELECT_FLOOR_FOR_SHARE_STANDARD =
			"SELECT seq FROM " + LeaseFence.TABLE_NAME
					+ " WHERE deployment_id=? AND permission_epoch=" + LeaseFence.FLOOR_SENTINEL_EPOCH
					+ " AND slot_id=" + LeaseFence.FLOOR_SENTINEL_SLOT_ID + " FOR SHARE";

	private final java.util.Set<String> initializedFloorDeployments =
			java.util.concurrent.ConcurrentHashMap.newKeySet();

	@Override
	public boolean supportsLeaseFence() {
		return true;
	}

	/** 幂等预置每部署的 GC 水位哨兵行 (epoch=0, slot=-1, state=0, seq=0)，确保后续 FOR SHARE 命中行锁零间隙锁。 */
	protected void ensureFloorSentinelRow(String deploymentId) {
		if (initializedFloorDeployments.contains(deploymentId))
			return;
		ensureLeaseFenceTable();
		ensureFloorSentinelRowImpl(deploymentId);
		initializedFloorDeployments.add(deploymentId);
	}

	protected void ensureFloorSentinelRowImpl(String deploymentId) {
		// 子类按各自 SQL 方言覆盖
	}

	protected void advanceFloorSentinel(Connection conn, String deploymentId, long minActiveEpoch) throws SQLException {
		// 子类按各自 SQL 方言覆盖
	}

	/** 子类按 SQL 方言覆盖为有界单批删除（<= GC_REVOKED_FENCES_BATCH_SIZE），避免 SQL Server 表锁升级与长事务阻塞。 */
	protected String sqlGcRevokedFencesChunk() {
		return SQL_GC_REVOKED_FENCES;
	}

	protected String sqlSelectFloorForShare() {
		return SQL_SELECT_FLOOR_FOR_SHARE_STANDARD;
	}

	/** 遍历异常因果链及 BatchUpdateException 的 SQLException.getNextException 链，防止批量死锁漏判。 */
	protected static boolean hasSqlConflict(Throwable e, java.util.function.Predicate<SQLException> predicate) {
		int causeHops = 0;
		for (Throwable t = e; t != null && causeHops++ < 32; t = t.getCause()) {
			if (t instanceof SQLException se) {
				int nextHops = 0;
				for (SQLException cur = se; cur != null && nextHops++ < 64; cur = cur.getNextException()) {
					if (predicate.test(cur))
						return true;
				}
			}
		}
		return false;
	}

	protected final void activateFenceSlotWithFloorGuard(String deploymentId, long permissionEpoch, int slotId,
														 String insertSql) {
		ensureFloorSentinelRow(deploymentId);
		for (int attempt = 1; attempt <= 16; attempt++) {
			boolean sentinelMissing = false;
			try (var conn = dataSource.getConnection()) {
				conn.setAutoCommit(false);
				try {
					try (var qps = conn.prepareStatement(sqlSelectFloorForShare())) {
						qps.setString(1, deploymentId);
						try (var rs = qps.executeQuery()) {
							if (rs.next()) {
								long floor = rs.getLong(1);
								if (permissionEpoch < floor) {
									conn.rollback();
									throw new LeaseFence.FenceRejectedException(permissionEpoch, slotId, 0L,
											"jdbc lease fence activate rejected below GC floor: deployment="
													+ deploymentId + ", epoch=" + permissionEpoch + ", floor=" + floor);
								}
							} else {
								sentinelMissing = true;
							}
						}
					}
					if (sentinelMissing) {
						conn.rollback();
					} else {
						try (var ips = conn.prepareStatement(insertSql)) {
							ips.setString(1, deploymentId);
							ips.setLong(2, permissionEpoch);
							ips.setInt(3, slotId);
							ips.executeUpdate();
						}
						conn.commit();
						return;
					}
				} catch (LeaseFence.FenceRejectedException fre) {
					throw fre;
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
			} catch (LeaseFence.FenceRejectedException fre) {
				throw fre;
			} catch (SQLException e) {
				if (attempt < 16 && isTransientWriteConflict(e)) {
					sleepBeforeDeadlockRetry(attempt, e);
					continue;
				}
				throw Task.forceThrow(e);
			}
			// 必须在关闭 conn 归还连接池之后再重建哨兵行，严防连接池 maxActive==1 / 满载自死锁
			if (sentinelMissing) {
				initializedFloorDeployments.remove(deploymentId);
				ensureFloorSentinelRow(deploymentId);
			}
		}
		throw new IllegalStateException("jdbc lease fence activate failed after 16 attempts (floor sentinel missing): "
				+ "deployment=" + deploymentId + ", epoch=" + permissionEpoch + ", slot=" + slotId);
	}

	@Override
	public void checkAndAdvanceFence(Transaction tx, String deploymentId, long permissionEpoch, int slotId, long nextSeq) {
		var conn = ((JdbcTrans)tx).conn;
		try (var ps = conn.prepareStatement(SQL_CHECK_AND_ADVANCE_FENCE)) {
			ps.setLong(1, nextSeq);
			ps.setString(2, deploymentId);
			ps.setLong(3, permissionEpoch);
			ps.setInt(4, slotId);
			ps.setLong(5, nextSeq);
			int updated = ps.executeUpdate();
			if (updated != 1) {
				throw new LeaseFence.FenceRejectedException(permissionEpoch, slotId, nextSeq,
						"jdbc lease fence rejected (updated=" + updated + "): deployment=" + deploymentId
								+ ", epoch=" + permissionEpoch + ", slot=" + slotId + ", seq=" + nextSeq);
			}
		} catch (SQLException e) {
			throw Task.forceThrow(e);
		}
	}

	@Override
	public void gcRevokedFences(String deploymentId, long minActiveEpoch) {
		try {
			ensureLeaseFenceTable();
		} catch (Throwable e) {
			logger.warn("gcRevokedFences ensureLeaseFenceTable failed: deployment={}", deploymentId, e);
			return;
		}
		// 阶段一（短事务）：原子推进单调底线哨兵并立即提交释放行 X 锁，与并发 activateFenceSlot 严格串行且不跨 DELETE 持锁。
		boolean floorAdvanced = false;
		for (int attempt = 1; attempt <= 16; attempt++) {
			try (var conn = dataSource.getConnection()) {
				conn.setAutoCommit(false);
				try {
					advanceFloorSentinel(conn, deploymentId, minActiveEpoch);
					conn.commit();
					initializedFloorDeployments.add(deploymentId);
					floorAdvanced = true;
					break;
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
			} catch (Throwable e) {
				if (attempt < 16 && isTransientWriteConflict(e)) {
					sleepBeforeDeadlockRetry(attempt, e);
					continue;
				}
				logger.warn("gcRevokedFences advanceFloorSentinel failed: deployment={}, minActiveEpoch={}",
						deploymentId, minActiveEpoch, e);
				return;
			}
		}
		if (!floorAdvanced)
			return;

		// 阶段二（分批短事务）：每批至多删 GC_REVOKED_FENCES_BATCH_SIZE 行（远低于 SQL Server 5000 锁升级阈值），
		// 既不持有 floor 哨兵锁，也不阻塞活跃 GS 的 checkAndAdvanceFence。
		String chunkSql = sqlGcRevokedFencesChunk();
		boolean bounded = !SQL_GC_REVOKED_FENCES.equals(chunkSql);
		for (int batch = 0; batch < 10_000; batch++) {
			int deleted = -1;
			for (int attempt = 1; attempt <= 16; attempt++) {
				try (var conn = dataSource.getConnection()) {
					conn.setAutoCommit(true);
					try (var ps = conn.prepareStatement(chunkSql)) {
						ps.setString(1, deploymentId);
						ps.setLong(2, LeaseFence.FLOOR_SENTINEL_EPOCH);
						ps.setLong(3, minActiveEpoch);
						deleted = ps.executeUpdate();
						break;
					}
				} catch (Throwable e) {
					if (attempt < 16 && isTransientWriteConflict(e)) {
						sleepBeforeDeadlockRetry(attempt, e);
						continue;
					}
					logger.warn("gcRevokedFences chunk delete failed: deployment={}, minActiveEpoch={}, batch={}",
							deploymentId, minActiveEpoch, batch, e);
					return;
				}
			}
			if (!bounded || deleted < GC_REVOKED_FENCES_BATCH_SIZE)
				return;
		}
	}

	protected static void sleepBeforeDeadlockRetry(int attempt, Throwable cause) {
		try {
			Thread.sleep(Math.min(200L, 10L * attempt));
		} catch (InterruptedException ie) {
			Thread.currentThread().interrupt();
			throw Task.forceThrow(cause);
		}
	}

	public static class JdbcTrans implements Transaction {
		final Connection conn;

		public JdbcTrans(Connection conn) throws SQLException {
			conn.setAutoCommit(false);
			this.conn = conn;
		}

		@Override
		public void commit() {
			try {
				conn.commit();
			} catch (SQLException e) {
				throw Task.forceThrow(e);
			}
		}

		@Override
		public void rollback() {
			try {
				conn.rollback();
			} catch (SQLException e) {
				throw Task.forceThrow(e);
			}
		}

		@Override
		public void close() {
			try {
				conn.close();
			} catch (Throwable e) { // logger.error
				logger.error("JdbcTrans.close exception:", e);
			}
		}
	}
}
